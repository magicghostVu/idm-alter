# Download Manager v1 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An IDM-like Windows download manager (Compose/JWM UI, GraalVM native exe): segmented parallel download into a pre-sized sparse file, resumable after a crash, with auth/cookie/header options.

**Architecture:** Two Gradle modules. `engine` is pure Kotlin/JVM (Ktor client + Java engine, coroutines, kotlinx.serialization) and is tested on the JVM against a fake HTTP server. `app` holds the Compose/JWM UI, a headless `--download` mode, and the native-image build. UI observes `StateFlow`s from the engine.

**Tech Stack:** Kotlin 1.8.10, Gradle 8.13, Compose Desktop 1.3.1 + JWM 0.4.13, Ktor client 2.3.0 (Java engine), kotlinx-coroutines 1.6.4, kotlinx-serialization-json 1.5.0, GraalVM Liberica NIK 22.3.5 (JDK 17), graalvm buildtools 0.9.20.

**Spec:** `docs/superpowers/specs/2026-12-06-download-manager-design.md` (read it first; section numbers below refer to it). Evidence for the choices lives in `D:\project_dev\alt_idm\spike-ktor` (throwaway; do not build on its code, but `tools\server.js` and `tools\jvm-run.bat` are reused).

## Global Constraints

- Versions pinned (spec §3): Kotlin 1.8.10, Compose 1.3.1, graalvm buildtools 0.9.20, JWM 0.4.13, Ktor 2.3.0, coroutines **1.6.4** (do not let a dependency raise it), kotlinx-serialization-json 1.5.0 (check it resolves with Kotlin 1.8.10; if not, use the newest 1.5.x that does).
- Gradle must run on the GraalVM JDK 17 (`D:\tool_dev\graalvm_nik_22.3.5\bellsoft-liberica-vm-core-openjdk17-22.3.5`); never put `java { toolchain { languageVersion } }` in a build file (fails on Gradle 8.x + Kotlin 1.8.10). `jvmTarget = "17"`.
- Defaults (spec §5.1): 4 connections; minimum chunk 2 MiB; chunk count = `min(N, ceil(total / 2 MiB))`, at least 1; HTTP/1.1 for every request; meta checkpoint every 2 s (configurable in constructors for tests); `fc.force(false)` before each meta write; meta written to temp file then atomic rename.
- Probe is `GET` with `Range: bytes=0-0` (not HEAD). Resume sends `If-Range` (ETag, else Last-Modified).
- `Authorization` and `Cookie` (all user-supplied headers) are sent only to the original URL's host, never to another host after a redirect. Credentials never appear in logs.
- Unfinished downloads load as `Paused`; they never start by themselves.
- Meta dir: `%APPDATA%\downloader\downloads\<id>.json`; `schemaVersion = 1`.
- Native needs `src/main/resources/META-INF/native-image/manual/reflect-config.json` with `io.ktor.utils.io.pool.DefaultPool` field `top` (`allowUnsafeAccess: true`); all 9 DLLs stay next to the exe.
- Windows paths: names must be sanitised (reserved chars, `CON`/`NUL`/…).
- Commit messages end with the line `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.
- Package root: `downloader.engine` (engine), `downloader.app` (app). Gradle wrapper command on this machine: `gradle-jvm.bat <args>` (created in Task 1; run from `D:\project_dev\alt_idm\downloader`).

## Review Focus

Failure modes the spec implies but a straight reading would not test; each has a test in the named task.
1. URL that is not http/https (`ftp:`, `file:`, garbage, empty) → rejected with a message, nothing created, no crash (Task 10).
2. Server lies or truncates: body shorter than the requested range, or `200` where `206` was requested → never `Completed`; retried, then `Failed` (Task 8).
3. Sizes: zero-byte file, unknown length, and files above 4 GiB (no `Int` overflow in chunk math) (Tasks 4, 5, 7, 8).
4. Hostile/odd names: `Content-Disposition` with `..\..\x`, drive letters, trailing dots/spaces, Unicode (Vietnamese), name already exists on disk (Task 3).
5. Rapid pause/resume/pause, and app shutdown while downloading → no corrupt meta, no lost progress beyond one checkpoint, no leaked threads (Tasks 9, 10).

## File Structure

```
downloader/
  settings.gradle.kts            include(":engine", ":app")
  build.gradle.kts               (empty root; plugin versions declared here with apply false)
  gradle-jvm.bat                 sets JAVA_HOME to GraalVM, runs gradlew.bat
  build-native.bat               from compose-graal-hello, runs :app:nativeCompile
  CLAUDE.md                      build/test workflow + native gotchas (Task 14)
  tools/server.js                copied from spike-ktor/tools (Range test server for native smoke)
  tools/native-smoke.ps1         native smoke test (Task 13)
  engine/src/main/kotlin/downloader/engine/
    Model.kt          Chunk, Auth, RequestOptions, DownloadStatus, DownloadMeta
    MetaStore.kt      JSON persistence
    FileNames.kt      name suggestion / sanitising / uniqueness
    FileAllocator.kt  sparse allocation, free-space check
    ChunkPlanner.kt   chunk split
    Http.kt           client factory + manual redirect following + auth scoping
    Probe.kt          probe request
    DownloadTask.kt   one download: segments, retry, checkpoint, pause/resume
    SpeedMeter.kt     sliding-window speed
    DownloadManager.kt  list, add/pause/resume/cancel/remove, load, shutdown
  engine/src/test/kotlin/downloader/engine/   one *Test.kt per file above + FakeServer.kt
  app/src/main/kotlin/             JWM glue (copied), Main.kt, downloader/app/*
  app/src/main/resources/META-INF/native-image/   agent output + manual/reflect-config.json
```

---

### Task 1: Scaffold two modules, JVM wrapper, window opens

**Files:**
- Create: `settings.gradle.kts`, `build.gradle.kts`, `engine/build.gradle.kts`, `app/build.gradle.kts`, `gradle-jvm.bat`, `build-native.bat`, `.gitignore`, `app/src/main/kotlin/Main.kt`
- Copy from `D:\project_dev\alt_idm\compose-graal-hello`: `gradlew`, `gradlew.bat`, `gradle/wrapper/*` (Gradle 8.13), `gradle.properties`, `script/disableTerminal.bat`, `src/main/kotlin/club` and `src/main/kotlin/androidx` → `app/src/main/kotlin/`, `src/main/resources/META-INF/native-image` → `app/src/main/resources/META-INF/native-image`

**Interfaces:**
- Produces: modules `:engine` (`kotlin("jvm")`, `kotlin("plugin.serialization")`, Ktor core+java 2.3.0, serialization-json, coroutines-core 1.6.4, test: `kotlin("test")`, JUnit 5, `kotlinx-coroutines-test:1.6.4`) and `:app` (Compose + JWM + graalvm plugin, `implementation(project(":engine"))`, `mainClass = "MainKt"`, imageName `downloader`, `buildArgs("-Djava.awt.headless=false")`, `disableWindowsTerminal = true`). `gradle-jvm.bat` is the only way later tasks run Gradle.

- [ ] **Step 1:** `git init` in `downloader/`; create the files above. `Main.kt` is the sample's `JWMApp.kt` renamed (window title "Downloader"). `build-native.bat` is the sample's script with the Gradle task `:app:nativeCompile` and `cd /d "%~dp0"`.
- [ ] **Step 2:** Add a placeholder test `engine/src/test/kotlin/downloader/engine/SmokeTest.kt` asserting `assertEquals(4, 2 + 2)` with `kotlin.test`.
- [ ] **Step 3: Verify** `gradle-jvm.bat :engine:test` → BUILD SUCCESSFUL, 1 test passed. `gradle-jvm.bat :app:compileKotlin` → success. `gradle-jvm.bat :app:dependencies --configuration runtimeClasspath` shows `kotlinx-coroutines-core-jvm:1.6.4` (not higher).
- [ ] **Step 4: Verify window** `gradle-jvm.bat :app:run` opens a window titled "Downloader"; close it.
- [ ] **Step 5: Verify native with two modules (spec §7 risk 3).** Run `build-native.bat` in the background (2.5–3 min, ~5 GB RAM; stop any Gradle daemon first). Expected: `app\build\native\nativeCompile\downloader.exe` plus 9 DLLs; launching it opens the window. **If the two-module native build cannot be made to work, fall back to one module** (move `engine` sources under `app` as a separate package, keep tests in `src/test`), and note the change at the top of the spec §4.
- [ ] **Step 6: Commit** `chore: scaffold engine and app modules`.

### Task 2: Check text input in JWM (spec §7 risk 1)

**Files:** Modify `app/src/main/kotlin/Main.kt` (temporary `TextField`), Create `docs/notes/jwm-input.md`

- [ ] **Step 1:** Temporarily put a Material `TextField` (single line) and a `Text` echoing its value in the window.
- [ ] **Step 2: Human check (ask the user to do it; it needs a keyboard).** On `:app:run` (JVM) and then on the native exe: type ASCII; paste with Ctrl+V a URL copied from a browser; type Vietnamese with their IME ("đường dẫn tải về"); select-all/backspace. Record pass/fail per case for JVM and native in `docs/notes/jwm-input.md`.
- [ ] **Step 3:** If paste or Vietnamese fails, stop and report to the user with the failing cases before going on; options (command-line URL argument, fixing the JWM glue) are the user's decision. If everything passes, revert the temporary UI.
- [ ] **Step 4: Commit** `docs: record JWM text input findings`.

### Task 3: FileNames

**Files:** Create `engine/.../FileNames.kt`; Test `FileNamesTest.kt`

**Interfaces:**
- Produces: `object FileNames { fun suggest(contentDisposition: String?, url: String): String; fun sanitize(name: String): String; fun uniqueIn(dir: java.nio.file.Path, name: String): java.nio.file.Path }`

- [ ] **Step 1: Failing tests** (names → assertions):
  - `suggest prefers content disposition`: `suggest("attachment; filename=\"a b.zip\"", "http://x/y/z.bin") == "a b.zip"`; RFC 5987 `filename*=UTF-8''%C4%91%E1%BA%A1i.zip` → `"đại.zip"`.
  - `suggest falls back to last url segment, decoded`: `suggest(null, "http://x/dir/f%20g.iso?token=1") == "f g.iso"`; URL ending in `/` or no path → `"download"`.
  - `sanitize strips path parts and illegal chars` (review focus 4): `sanitize("..\\..\\evil.exe") == "evil.exe"`; `sanitize("C:\\Windows\\x.dll") == "x.dll"`; `sanitize("a<b>:c|d?.txt") == "a_b__c_d_.txt"`; trailing dots/spaces trimmed; empty → `"download"`.
  - `sanitize avoids reserved names`: `"CON"`, `"nul.txt"`, `"COM1.log"` → prefixed with `_`.
  - `uniqueIn adds counter` (use `@TempDir`): existing `f.zip` → `f (1).zip`; with `f (1).zip` also present → `f (2).zip`; extension-less names → `f (1)`.
  - `unicode kept`: `sanitize("tệp Việt.pdf") == "tệp Việt.pdf"`.
- [ ] **Step 2:** `gradle-jvm.bat :engine:test --tests "downloader.engine.FileNamesTest"` → FAIL (unresolved reference).
- [ ] **Step 3:** Implement per signatures. Content-Disposition: `filename*` wins over `filename`. Always run results through `sanitize`.
- [ ] **Step 4:** same command → PASS. **Step 5: Commit** `feat(engine): file name suggestion and sanitising`.

### Task 4: Model + MetaStore

**Files:** Create `Model.kt`, `MetaStore.kt`; Test `MetaStoreTest.kt`

**Interfaces:**
- Produces (`@Serializable` unless noted):
  ```kotlin
  data class Chunk(val start: Long, val end: Long, val pos: Long) { val isDone: Boolean; val remaining: Long } // pos = next byte to write; done when pos > end
  sealed interface Auth { object None : Auth; data class Basic(val user: String, val password: String) : Auth; data class Bearer(val token: String) : Auth }
  data class RequestOptions(val auth: Auth = Auth.None, val headers: Map<String, String> = emptyMap(), val cookie: String? = null)
  enum class DownloadStatus { Probing, Downloading, Paused, Completed, Failed }  // Probing and Downloading are never meaningful on disk
  data class DownloadMeta(val schemaVersion: Int = 1, val id: String, val url: String, val finalUrl: String? = null,
      val fileName: String, val destPath: String, val totalSize: Long? = null, val etag: String? = null,
      val lastModified: String? = null, val rangeSupported: Boolean = false, val connections: Int = 4,
      val chunks: List<Chunk> = emptyList(), val status: DownloadStatus, val error: String? = null,
      val createdAt: Long, val completedAt: Long? = null, val request: RequestOptions = RequestOptions())
  class MetaStore(val dir: java.nio.file.Path) { fun save(meta: DownloadMeta); fun loadAll(): List<DownloadMeta>; fun delete(id: String) }
  ```

- [ ] **Step 1: Failing tests:** `save then loadAll round-trips every field incl. Auth subtypes and chunks`; `save overwrites atomically (no .tmp left behind, file parses after 50 rapid saves)`; `loadAll skips a corrupt json file and a file with an unknown schemaVersion, returns the rest` (review: meta corrupt); `delete removes file, deleting a missing id does not throw`; `loadAll on a missing dir returns empty list`; `Chunk.isDone/remaining` for a 0-length-remaining chunk and for `start=5_000_000_000` (Long math).
- [ ] **Step 2:** Run `--tests "downloader.engine.MetaStoreTest"` → FAIL. **Step 3:** Implement; JSON via `Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }`; write `<id>.json.tmp` then `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)`; corrupt/unknown files are skipped and logged (no credentials in the log line).
- [ ] **Step 4:** PASS. **Step 5: Commit** `feat(engine): meta model and json store`.

### Task 5: FileAllocator and ChunkPlanner

**Files:** Create `FileAllocator.kt`, `ChunkPlanner.kt`; Test `FileAllocatorTest.kt`, `ChunkPlannerTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  class InsufficientSpaceException(val needed: Long, val available: Long) : java.io.IOException()
  object FileAllocator {
      fun allocate(path: Path, size: Long, freeSpace: (Path) -> Long = { Files.getFileStore(it).usableSpace }): FileChannel // CREATE_NEW, WRITE, SPARSE; length == size
      fun openExisting(path: Path, expectedSize: Long): FileChannel // WRITE; throws IOException if missing or length != expectedSize
  }
  object ChunkPlanner { const val MIN_CHUNK = 2L * 1024 * 1024; fun plan(total: Long, connections: Int, minChunk: Long = MIN_CHUNK): List<Chunk> }
  ```

- [ ] **Step 1: Failing tests:** allocator — `allocate creates file of exact size (1 MiB and 0 bytes)`, `allocate throws InsufficientSpaceException when freeSpace < size and creates no file`, `allocate refuses to overwrite an existing file`, `openExisting rejects wrong size and missing file`, `positional writes at far offset then read back identical`. Planner — `plan(10 MiB, 4)` → 4 chunks `[0..2621439]…` contiguous, covering exactly `0..total-1`, `pos == start`; `plan(3 MiB, 4)` → 2 chunks (ceil(3/2)); `plan(100, 4)` → 1 chunk `0..99`; `plan(0, 4)` → empty list; `plan(10L * 1024*1024*1024, 4)` → 4 chunks, last `end == total-1`, no negative values (review: >4 GiB); property: for totals 1..5000 and connections 1..16 chunks are contiguous, non-overlapping, sum == total.
- [ ] **Step 2:** Run both test classes → FAIL. **Step 3:** Implement. `SPARSE` is a hint; if the filesystem ignores it that is acceptable.
- [ ] **Step 4:** PASS. **Step 5: Commit** `feat(engine): sparse file allocation and chunk planning`.

### Task 6: FakeServer (test support)

**Files:** Create `engine/src/test/kotlin/downloader/engine/FakeServer.kt`, `FakeServerTest.kt`

**Interfaces:**
- Produces: `class FakeServer(val content: ByteArray, port: Int = 0) : AutoCloseable` built on `com.sun.net.httpserver.HttpServer`, with `val url: String` (`http://localhost:<port>/file.bin`), `val altUrl` (same server, host `127.0.0.1`), and mutable knobs (all `@Volatile var`):
  `supportsRange = true`, `etag: String? = "\"v1\""`, `lastModified: String? = null`, `sendContentLength = true`, `contentDisposition: String? = null`, `requiredAuth: String? = null` (expected `Authorization` value, else 401), `redirectFrom: String? = null` (path `/redir` → 302 to `/file.bin` on the *other* host name), `failStatus: Int? = null` (every request), `dropAfterBytes: Long? = null` (close connection after N body bytes, once per request counter `dropTimes`), `lieShortBytes: Long = 0` (send that many fewer bytes than promised), `ignoreRangeAnd200 = false` (answer `200` full body even to Range), `ignoreRangeAfterFirst = false` (first request honors Range, every later one answers `200`), `throttleBytesPerSec: Long? = null`; observation: `val requests: List<RecordedRequest>` (`method, path, headers (lower-cased names), host`), `val maxConcurrent: Int`.
  Behaviour: honors `Range: bytes=a-b|a-`, `If-Range` (ETag mismatch → `200` full body), `416` for out-of-range, `HEAD`.

- [ ] **Step 1: Failing tests** in `FakeServerTest` using `java.net.http.HttpClient`: `serves full body with 200`, `serves 206 with correct Content-Range for bytes=10-19`, `If-Range with wrong etag returns 200 full`, `records Authorization header and host`, `dropAfterBytes closes early`, `requiredAuth gives 401 without header`.
- [ ] **Step 2:** FAIL → **Step 3:** implement → **Step 4:** PASS. **Step 5: Commit** `test(engine): fake range server`.

### Task 7: Http (client, redirects, auth scoping) and Probe

**Files:** Create `Http.kt`, `Probe.kt`; Test `HttpTest.kt`, `ProbeTest.kt`

**Interfaces:**
- Consumes: `RequestOptions`, `FakeServer`.
- Produces:
  ```kotlin
  class HttpStatusException(val status: Int, message: String) : java.io.IOException(message)
  class Http(val client: io.ktor.client.HttpClient = newClient()) : AutoCloseable {
      suspend fun <T> execute(url: String, options: RequestOptions, extraHeaders: Map<String, String> = emptyMap(),
                              block: suspend (io.ktor.client.statement.HttpResponse) -> T): T // follows ≤10 redirects manually; throws IOException("too many redirects")
      companion object { fun newClient(): io.ktor.client.HttpClient } // Java engine, protocolVersion HTTP_1_1, followRedirects = false, expectSuccess = false
  }
  data class ProbeResult(val totalSize: Long?, val rangeSupported: Boolean, val etag: String?, val lastModified: String?,
                         val finalUrl: String, val fileNameHint: String?)
  suspend fun probe(http: Http, url: String, options: RequestOptions): ProbeResult
  ```
  `execute` applies `options` (Authorization from `auth`, `headers`, `Cookie`) only when the hop's host equals the original URL's host (case-insensitive); `extraHeaders` (Range, If-Range) always apply. The block runs on the final non-redirect response while its body is still open.

- [ ] **Step 1: Failing tests:**
  - `execute sends Basic header`: server `requiredAuth = "Basic dTpw"`, options `Basic("u","p")` → 200; Bearer → `Authorization: Bearer t`; custom headers and `Cookie: a=b` arrive (via `server.requests`).
  - `redirect to other host does not leak credentials`: request `…/redir` on `localhost` that redirects to `127.0.0.1` → the recorded request with `host=127.0.0.1` has no `authorization`, no `cookie`, no custom header; the first hop has them.
  - `redirect on the same host keeps credentials`; `redirect loop gives IOException`.
  - Probe: `206 → rangeSupported, totalSize from Content-Range, etag, lastModified`; `server ignores range (200) → rangeSupported=false, totalSize from Content-Length`; `no Content-Length and no range → totalSize=null`; `finalUrl is the post-redirect url`; `fileNameHint from Content-Disposition`; `401 → HttpStatusException(401)`; `404 → HttpStatusException(404)`; `zero-byte file → totalSize=0` (review: zero-byte; `Content-Range: bytes */0` or `416` handled as total 0, rangeSupported=false).
- [ ] **Step 2:** FAIL → **Step 3:** implement. Probe: `GET` with `Range: bytes=0-0`, read nothing from the body of a `200`; for `206` parse `Content-Range` total (`bytes 0-0/TOTAL`, `*` → null). **Step 4:** PASS. **Step 5: Commit** `feat(engine): http layer with scoped credentials, probe`.

### Task 8: DownloadTask — segmented download, single stream, retries, integrity

**Files:** Create `DownloadTask.kt`, `SpeedMeter.kt`; Test `DownloadTaskTest.kt`, `SpeedMeterTest.kt`

**Interfaces:**
- Consumes: `Http`, `probe`, `FileAllocator`, `ChunkPlanner`, `MetaStore`, `DownloadMeta`.
- Produces:
  ```kotlin
  data class DownloadState(val status: DownloadStatus, val fileName: String, val totalSize: Long?, val downloaded: Long,
                           val bytesPerSec: Long, val error: String?, val connections: Int)
  class SpeedMeter(val windowMs: Long = 3000, val now: () -> Long = System::currentTimeMillis) { fun add(bytes: Long); fun bytesPerSec(): Long }
  class DownloadTask(initial: DownloadMeta, private val http: Http, private val store: MetaStore, private val scope: CoroutineScope,
                     private val freeSpace: (Path) -> Long = { Files.getFileStore(it).usableSpace },
                     private val checkpointMs: Long = 2000, private val maxRetries: Int = 5, private val retryDelayMs: (attempt: Int) -> Long = { 500L * it }) {
      val id: String; val state: StateFlow<DownloadState>
      fun start()                       // idempotent; no-op if Downloading/Completed
      suspend fun pause()               // cancel workers, force + checkpoint, status Paused
      suspend fun join()                // wait until Completed/Failed/Paused
  }
  ```
  Behaviour: `start()` → `Probing` → if `meta.chunks` empty: probe, update `totalSize/etag/lastModified/rangeSupported/finalUrl`, check free space, allocate (sparse), plan chunks; else resume path (Task 9). `rangeSupported && totalSize>0` → one coroutine per chunk on `Dispatchers.IO`, `Range: bytes=pos-end`, shared `FileChannel`, positional writes with a 64 KiB buffer, check `206` and `Content-Range` start equals `pos`. Otherwise single stream (`chunks` = one chunk, `rangeSupported=false`, no resume). Zero-byte file → create empty file, `Completed` immediately. Retry per chunk from its current `pos` for `IOException`/timeouts with `retryDelayMs`; `HttpStatusException` 401/403/404/410 or `200` to a Range request → no retry, `Failed`. Completion requires every chunk `isDone`, `fc.force`, file length == total; otherwise `Failed("incomplete")`. A body that ends before the chunk is done counts as an `IOException` (retry), never as success (review: lying server).

- [ ] **Step 1: Failing tests** (`runBlocking` + real `FakeServer` on 8 MiB random content; compare SHA-256 to `content`; `@TempDir` for dest/meta):
  - `downloads in 4 chunks and hash matches`: `server.maxConcurrent == 4`, final status `Completed`, `downloaded == total`, dest file hash equals, meta on disk has status `Completed`.
  - `small file uses fewer connections` (3 MiB → `connections` effective 2).
  - `server without range falls back to single stream`: `supportsRange=false` → `Completed`, hash equals, `maxConcurrent == 1`, meta `rangeSupported=false`.
  - `unknown length single stream`: `sendContentLength=false`, hash equals.
  - `zero-byte file completes` (review: sizes).
  - `connection dropped mid-chunk is retried from pos`: `dropAfterBytes=500_000`, `dropTimes=3` → `Completed`, hash equals.
  - `short body (lying server) is never Completed` (review: lying): `lieShortBytes=1000`, `maxRetries=1` → `Failed`, error mentions incomplete.
  - `200 to a chunk Range request fails`: server answers the probe with 206 but later chunk requests with 200 (add a knob `ignoreRangeAfterFirst = true` to FakeServer in Task 6) → status `Failed`, error mentions the unexpected status, no retry loop.
  - `401 fails without retry` (`requests.size` small), `404 fails`; meta status `Failed` with error text, no credentials in the error text.
  - `insufficient space fails before any request body is read` (inject a `freeSpace` lambda that returns 1).
  - `state.downloaded increases monotonically and bytesPerSec > 0 while running` (throttled server).
  - SpeedMeter: `bytesPerSec over fake clock is total/window; drops to 0 after window passes`.
- [ ] **Step 2:** FAIL → **Step 3:** implement. **Step 4:** run `--tests "downloader.engine.DownloadTaskTest" --tests "downloader.engine.SpeedMeterTest"` → PASS. **Step 5: Commit** `feat(engine): segmented download task`.

### Task 9: Pause, resume, crash recovery, validators

**Files:** Modify `DownloadTask.kt`; Test `DownloadTaskResumeTest.kt`

**Interfaces:**
- Consumes: Task 8's `DownloadTask`. Produces: resume behaviour — a `DownloadTask` built from a meta with non-empty `chunks` skips probing and allocation, opens `FileAllocator.openExisting(dest, totalSize)`, and sends `Range: bytes=pos-end` plus `If-Range: <etag or lastModified>`.

- [ ] **Step 1: Failing tests** (throttled server, `checkpointMs = 100`):
  - `pause then resume completes with correct hash`: pause at ≥30% (`downloaded` observed), status `Paused`, meta chunks `pos` > start; new `DownloadTask` from `store.loadAll().single()` → `Completed`, hash equal; total bytes the server served ≤ total + one chunk's in-flight tolerance (assert `bytesServed < total * 1.2`).
  - `crash recovery`: start, wait until a checkpoint with progress exists, **cancel the whole scope without calling pause** (simulates process death), build a new task from the stored meta → hash equal at the end.
  - `etag changed → restarts from scratch`: change `server.content`/`etag` between pause and resume → final file equals the NEW content; status `Completed`; old partial data not mixed in.
  - `missing or wrong-sized dest file on resume → restarts from scratch` (delete / truncate file).
  - `If-Range header is sent on resume` (`server.requests`).
  - `rapid pause/resume/pause 20 times` (review 5): no exception, meta file parses at the end, final `resume` completes with correct hash.
  - `pause during Probing` leaves status `Paused` with no chunks and no dest file.
  - `single-stream download is not resumable`: after pause + resume it restarts from 0 and still ends with the correct hash.
- [ ] **Step 2:** FAIL → **Step 3:** implement (pause = cancel children + `join`, then `force`, checkpoint, set `Paused`; checkpoint loop writes `chunks` snapshot from `AtomicLongArray` positions). Restart-from-scratch path deletes the old dest file, clears chunks/validators, re-probes. **Step 4:** PASS (run the whole engine suite: `gradle-jvm.bat :engine:test`). **Step 5: Commit** `feat(engine): pause, resume and crash recovery`.

### Task 10: DownloadManager

**Files:** Create `DownloadManager.kt`; Test `DownloadManagerTest.kt`

**Interfaces:**
- Consumes: `DownloadTask`, `MetaStore`, `FileNames`, `Http`.
- Produces:
  ```kotlin
  class DownloadItem(val id: String, val state: StateFlow<DownloadState>)
  class DownloadManager(dataDir: Path, private val http: Http, private val scope: CoroutineScope, checkpointMs: Long = 2000) {
      val downloads: StateFlow<List<DownloadItem>>        // newest first
      fun load()                                          // reads MetaStore; Downloading/Probing on disk → Paused
      fun add(url: String, destDir: Path, options: RequestOptions = RequestOptions(), connections: Int = 4): String // returns id; starts at once
      fun resume(id: String); suspend fun pause(id: String)
      suspend fun cancel(id: String)                      // stops, deletes partial file and meta
      fun remove(id: String)                              // only Completed/Failed/Paused entries: deletes meta, keeps the file
      suspend fun shutdown()                              // pause all, flush, no new work
      companion object { fun defaultDataDir(): Path }     // %APPDATA%\downloader\downloads
  }
  ```
  `add` throws `IllegalArgumentException` with a user-readable message for non-`http`/`https` or unparsable URLs and for `connections !in 1..16`. File name: placeholder from `FileNames.suggest(null, url)` then replaced after probe by `suggest(contentDisposition, url)`, made unique in `destDir` at allocation time.

- [ ] **Step 1: Failing tests:** `add rejects ftp:, file:, empty, "not a url", http:// without host` (review 1) — `downloads` stays empty, nothing on disk; `connections 0 and 17 rejected`; `add downloads file named from Content-Disposition into destDir`; `second add of same name gets (1) suffix`; `load marks interrupted downloads as Paused and does not start them` (server `requests` empty after 300 ms); `resume(id) of a loaded Paused download completes`; `cancel deletes partial file and meta`; `remove keeps the downloaded file but deletes meta`; `shutdown while downloading leaves a valid meta that resumes to a correct hash` (review 5); `two downloads run independently`.
- [ ] **Step 2:** FAIL → **Step 3:** implement. **Step 4:** `gradle-jvm.bat :engine:test` → all PASS. **Step 5: Commit** `feat(engine): download manager`.

### Task 11: Credentials end to end through the manager

**Files:** Test `DownloadAuthTest.kt` (no production change expected; fix what the tests expose)

- [ ] **Step 1: Failing/confirming tests** via `DownloadManager.add`: `Basic auth download succeeds only with correct credentials`; `wrong Bearer → Failed with 401 text`, and `error text and meta do not echo the password in the error field`; `custom header and cookie reach the server on every chunk request (all recorded range requests carry them)`; `credentials survive restart: load(), resume() sends the same Authorization`; `cross-host redirect on a ranged chunk request does not leak credentials` (probe redirected host A→B, chunks must still not carry auth to B).
- [ ] **Step 2:** run; fix gaps in `Http`/`DownloadTask` until PASS. **Step 3: Commit** `test(engine): credentials end to end`.

### Task 12: Headless mode and native smoke test (also checks sparse in native, spec §7 risk 2)

**Files:** Modify `app/src/main/kotlin/Main.kt`; Create `app/src/main/kotlin/downloader/app/Headless.kt`, `tools/server.js` (copy), `tools/native-smoke.ps1`, `app/src/main/resources/META-INF/native-image/manual/reflect-config.json`; Modify `app/build.gradle.kts` only if needed.

**Interfaces:**
- Produces: `fun runHeadless(args: Array<String>): Int` — `Main` calls it when `args` contains `--download <url> --out <dir>` (optional `--auth-bearer <token>`, `--cookie <string>`, `--connections <n>`), before starting JWM; it uses `DownloadManager` with a temp data dir, waits for `Completed`, prints `OK <path> <bytes>` (or `FAILED <error>`), returns `0`/`1`. `native-smoke.ps1 -Exe <path>`: writes a 64 MiB random file, starts `node tools\server.js <file> 8099 20`, runs the exe in `--download` mode, compares SHA-256, then checks the exe in normal mode keeps a window alive for 5 s (process still running with a main window), stops everything, exits non-zero on any mismatch.

- [ ] **Step 1:** Write `Headless.kt` and wire `Main`. Add the manual `reflect-config.json` (spec §5.7 and Global Constraints).
- [ ] **Step 2: JVM check:** start `node tools\server.js` with a 64 MiB file; `gradle-jvm.bat :app:run --args="--download http://localhost:8099/f --out C:\temp\dl"` prints `OK` and the SHA-256 matches.
- [ ] **Step 3: Native build** (`build-native.bat`, background). First run is expected to fail at run time on missing reflection config; run the agent: `gradle-jvm.bat -Pagent :app:run --args="--download …"` then `gradle-jvm.bat :app:metaDataCopy`, rebuild. Verify `native-smoke.ps1 -Exe app\build\native\nativeCompile\downloader.exe` exits 0 (hash equal **in native**, which also proves sparse allocation works there). If the native run stalls on first far writes (≥250 ms first-write times logged), investigate before going on.
- [ ] **Step 4: Commit** `feat(app): headless download mode and native smoke test`.

### Task 13: UI model and formatting

**Files:** Create `app/src/main/kotlin/downloader/app/Format.kt`, `AppModel.kt`; Test `app/src/test/kotlin/downloader/app/FormatTest.kt`, `AppModelTest.kt` (add test dependencies to `app/build.gradle.kts`)

**Interfaces:**
- Produces:
  ```kotlin
  object Format { fun size(bytes: Long): String; fun speed(bps: Long): String; fun eta(remainingBytes: Long, bps: Long): String; fun percent(done: Long, total: Long?): Int? }
  data class AddRequest(val url: String, val dir: String, val authKind: AuthKind, val user: String, val secret: String,
                        val headersText: String, val cookie: String, val connections: String)  // raw text from the form
  enum class AuthKind { None, Basic, Bearer }
  object AddRequestParser { fun parse(r: AddRequest): Result<Pair<RequestOptions, Int>> }   // headers text: one "Name: value" per line; blank lines ignored
  ```
  `AppModel(manager: DownloadManager)` exposes `rows: StateFlow<List<RowUi>>` (`RowUi(id, name, progressPercent: Int?, sizeText, speedText, etaText, status, error, canPause, canResume, canCancel, canRemove)`) and `fun add(r: AddRequest): String?` (returns an error message or null) plus pass-through `pause/resume/cancel/remove`.

- [ ] **Step 1: Failing tests:** `Format.size(0)=="0 B"`, `size(1536)=="1.5 KB"`, `size(5L*1024*1024*1024)=="5.0 GB"`; `speed(2_500_000)=="2.4 MB/s"`; `eta(...)` → `"1h 02m"`, `"45s"`, `"--"` when bps=0; `percent(50,100)==50`, `percent(1,null)==null`, `percent(0,0)==100`. Parser: `"X-A: 1\n\nX-B:  two "` → headers `{X-A:1, X-B:two}`; line without `:` → failure with message naming the line; `connections "abc"`/`"0"`/`"17"` → failure, `""` → 4; Basic with empty user → failure; Bearer with empty token → failure; `cookie` trimmed, blank → null. `AppModel.add` with `"ftp://x"` returns the manager's message and adds nothing.
- [ ] **Step 2:** FAIL → **Step 3:** implement → **Step 4:** `gradle-jvm.bat :app:test` PASS. **Step 5: Commit** `feat(app): ui model, formatting and form parsing`.

### Task 14: Compose screens, project docs, final verification

**Files:** Create `app/src/main/kotlin/downloader/app/ui/MainScreen.kt`, `AddDialog.kt`; Modify `Main.kt` (build `Http`, `DownloadManager(defaultDataDir())`, `load()`, window content = `MainScreen(AppModel)`, `shutdown()` on close); Create `CLAUDE.md`

- [ ] **Step 1:** `MainScreen`: top bar with **Thêm** button; `LazyColumn` of rows (name, `LinearProgressIndicator`, `size · speed · ETA`, status text, error text in red, buttons enabled per `RowUi.can*`, "Mở thư mục" calls `explorer.exe /select,"<path>"` via `ProcessBuilder`). `AddDialog` (in-window overlay, not a native dialog): URL, save folder (default `%USERPROFILE%\Downloads`), collapsible **Nâng cao** (auth kind, user/secret, headers text area, cookie, connections); shows `AppModel.add`'s error inline. Only use composables already working under the JWM glue (Task 2 notes: if some input behaviour failed there, follow the user's decision).
- [ ] **Step 2: JVM manual check** (`gradle-jvm.bat :app:run`, with `node tools\server.js` running): add a link → progress moves, speed/ETA shown; Pause/Resume; kill the process from Task Manager mid-download → relaunch shows it **Paused** → Resume → file hash matches; add with wrong Bearer to a server requiring auth → row shows Failed with 401; invalid URL shows an inline error.
- [ ] **Step 3: Native build and smoke** (`build-native.bat`, run agent first if new reflection/resources appear: `-Pagent :app:run`, drive the UI once, `:app:metaDataCopy`), then `tools\native-smoke.ps1` passes and the same manual flow works in the exe (including crash-and-resume).
- [ ] **Step 4:** Write `CLAUDE.md`: the JVM-first workflow (`gradle-jvm.bat :engine:test` for engine work; native only for release checks), how to build native (`build-native.bat`, 2.5–3 min, ~5 GB RAM, stop Gradle daemons first), the `DefaultPool` manual reflect-config and why it lives in `manual/`, the agent + `metaDataCopy` procedure, the 9 DLLs, `run --rerun` when only env changes, pinned versions, the sparse-file rationale (spec §4), and the findings from `docs/notes/jwm-input.md`.
- [ ] **Step 5: Whole-suite run** `gradle-jvm.bat test` → all PASS; commit `feat(app): compose UI and project docs`.

---

## Self-review notes

- **Spec coverage:** §5.1 → Tasks 5, 7, 8; §5.2 → 9; §5.3 → 4; §5.4 → 3, 7, 11; §5.5 → 8–10; §5.6 → 13, 14; §5.7 → 1, 12, 14; §6 testing → 6 plus per-task tests, native smoke in 12 and 14; §7 risks → Tasks 1 (modules), 2 (input), 12 (sparse in native); HTTP/2 untested by design (HTTP/1.1 forced in `Http.newClient`).
- **Order:** native-sparse is verified (Task 12) before any UI is built; the input risk is verified (Task 2) before the engine so a failure can change the UI plan early.
- **Deliberately open (builder's call, spec §8):** layout and colours, UI refresh rate, backoff constants, buffer sizes, app display name.
