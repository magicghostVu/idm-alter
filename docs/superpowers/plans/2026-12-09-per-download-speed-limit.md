# Per-download speed limit Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let each download have its own speed cap (bytes/second, `null` = unlimited) that can be set when adding and changed while it runs.

**Architecture:** One `SpeedLimiter` per `DownloadTask`, shared by that task's workers, called in the `fetch()` read loop (virtual-clock token bucket, `delay`-based so pause/cancel stay instant). The limit is stored in `DownloadMeta.speedLimit` and exposed through `DownloadManager.add(..., speedLimit)` / `setSpeedLimit`. The app layer adds a KB/s field to `AddDialog` and `--limit` to headless mode.

**Tech Stack:** Kotlin 2.3.21 / Java 25, kotlinx.coroutines, Ktor Java client, kotlinx.serialization, JUnit 5 via `kotlin.test`, `FakeServer` (JDK `HttpServer`) for engine tests.

**Spec:** `docs/superpowers/specs/2026-12-09-per-download-speed-limit-design.md`

## Global Constraints

- JVM first: `gradle-jvm.bat :engine:test`, `gradle-jvm.bat test`. Never use other JDKs for Gradle (run through PowerShell; Bash `cmd //c` does not find the bat).
- Limit unit is **bytes/second** in the engine; **KB/s = 1024 bytes/s** in the UI and `--limit` (same convention as `Format.size`/`Format.speed`).
- Minimum limit `MIN_SPEED_LIMIT = 1024L` (1 KB/s); `null` = unlimited; anything below the minimum is `IllegalArgumentException("Speed limit must be at least 1 KB/s")`.
- The limit covers the whole download (all connections), not each connection.
- `DownloadMeta.speedLimit` has a default (`null`) so old meta files still load; no `schemaVersion` bump.
- No global limit, no queue, no `Queued` status, no per-row UI editing (non-goals).
- Native-image: add no new reflection or resources. `fetch()` is the hot path, so rebuild the exe and smoke-test it (Task 5).
- UI text is Vietnamese like the rest of `AddDialog`; engine/validation messages are English like the existing ones.
- Test hygiene: capture only the app window in screenshots; manual checks use `tools/server.js` on ports 8099 / 8100.
- **Commits:** the user commits only on explicit request. Do not commit or push; leave the tree ready and report. (Steps below say "checkpoint" where a commit would normally go.)

## Review Focus

1. Limit removed (set to `null`) while workers are sleeping in `acquire`: speed must jump up within a fraction of a second (Task 2 test `limit changed to unlimited mid-download speeds up`).
2. Pause while heavily limited must return promptly, not wait out a sleep (Task 2 test `pause returns promptly while limited`).
3. Very low limit (4 KB/s) must not trip `stallTimeoutMs` or look frozen: read size is capped by the limit (Task 1 `maxChunk`, Task 2 test `low limit does not trip the stall timeout`).
4. Single-stream servers (no `Range`, one connection) are limited too, and the total across 4 connections is limited, not 4× (Task 2 tests).
5. Garbage input: `abc`, `0`, `-5`, `0.5`, `99999999999999999999` (overflow when ×1024), whitespace-only (= unlimited): clear message, no crash (Task 4 parser tests); a meta file written before this feature loads with `speedLimit == null` (Task 2 test).

---

### Task 1: `SpeedLimiter`

**Files:**
- Create: `engine/src/main/kotlin/downloader/engine/SpeedLimiter.kt`
- Test: `engine/src/test/kotlin/downloader/engine/SpeedLimiterTest.kt`

**Interfaces:**
- Produces:
  - `const val MIN_SPEED_LIMIT: Long = 1024L` (top level in `SpeedLimiter.kt`)
  - `fun requireValidSpeedLimit(bps: Long?)` — throws `IllegalArgumentException("Speed limit must be at least 1 KB/s")` when `bps != null && bps < MIN_SPEED_LIMIT`
  - `class SpeedLimiter(initial: Long? = null, nanoTime: () -> Long = System::nanoTime)` with
    `@Volatile var bytesPerSec: Long?`, `fun maxChunk(bufferSize: Int): Int`, `suspend fun acquire(n: Int)`

- [ ] **Step 1: Write the failing tests** in `SpeedLimiterTest` (real time, `runBlocking`):
  - `unlimited never waits`: `acquire(10 MiB)` ×10 with `bytesPerSec = null` finishes in < 200 ms; `maxChunk(65536) == 65536`.
  - `acquiring at the limit takes about size over rate`: limit 1 MiB/s, acquire 64 KiB chunks until 1.5 MiB total: elapsed ≥ 1000 ms (the budget beyond a ≤ 0.25 s burst is 1.25 MiB → ≥ 1.0 s) and ≤ 2500 ms.
  - `concurrent callers share one budget`: limit 1 MiB/s, 4 coroutines on `Dispatchers.Default` each acquiring 512 KiB in 64 KiB steps (2 MiB total): elapsed ≥ 1500 ms (not 4× faster) and ≤ 3500 ms.
  - `maxChunk shrinks with the limit`: limit 1024 → `maxChunk(65536) in 128..1024`; limit 100 MiB/s → `maxChunk(65536) == 65536`; never 0.
  - `changing the limit applies to the next acquire`: limit 64 KiB/s; first `acquire` call then set `bytesPerSec = null` from another coroutine after 100 ms while a second coroutine is blocked in a large `acquire`; it returns within 500 ms after the change (acquire must wake up and re-read the limit within ≤ 250 ms, so it sleeps in slices, not one long delay).
  - `requireValidSpeedLimit`: `null` and `1024` pass; `0`, `-1`, `1023` throw with the exact message above.

- [ ] **Step 2: Run to verify they fail**
  Run (PowerShell): `.\gradle-jvm.bat :engine:test --tests "downloader.engine.SpeedLimiterTest"`
  Expected: compilation FAIL (`SpeedLimiter` unresolved).

- [ ] **Step 3: Implement `SpeedLimiter`.**
  Approach: a virtual clock `next` (nanos) guarded by `synchronized`; `acquire(n)`: read `rate = bytesPerSec ?: return`; `now = nanoTime()`; `next = max(next, now - burstNanos)` where burst = 250 ms of budget; `next += n * 1e9 / rate`; `wait = next - now`; then sleep `wait` using `delay` in slices of at most 200 ms, **re-reading `bytesPerSec` between slices and returning at once when it became `null`** (this is what makes live changes work). A rate change must not leave a huge debt: when the rate changes, `next` is clamped to `now + burstNanos` at the next call. `maxChunk(buf)`: `null` → `buf`; else `(rate / 8).toInt().coerceIn(128, buf)` (about 125 ms of budget per read).

- [ ] **Step 4: Run to verify they pass**
  Run: `.\gradle-jvm.bat :engine:test --tests "downloader.engine.SpeedLimiterTest"`
  Expected: all PASS (run twice to catch flakiness).

- [ ] **Step 5: Checkpoint** (no commit unless the user asks): files above only.

---

### Task 2: `DownloadMeta.speedLimit` and `DownloadTask` integration

**Files:**
- Modify: `engine/src/main/kotlin/downloader/engine/Model.kt` (add `val speedLimit: Long? = null` as the last field of `DownloadMeta`)
- Modify: `engine/src/main/kotlin/downloader/engine/DownloadTask.kt`
- Test: `engine/src/test/kotlin/downloader/engine/DownloadSpeedLimitTest.kt` (new; reuse `FakeServer`, `MIB`, `sha256`, and a `withTask`-style helper like `DownloadTaskTest` — copy its private helper, do not make it shared)

**Interfaces:**
- Consumes: `SpeedLimiter`, `requireValidSpeedLimit`, `MIN_SPEED_LIMIT` (Task 1).
- Produces on `DownloadTask`:
  - `val speedLimit: Long?` (current limiter value)
  - `suspend fun setSpeedLimit(bps: Long?)` — validates with `requireValidSpeedLimit`, updates the limiter (live) and persists the meta
  - the constructor builds its limiter from `initial.speedLimit`

- [ ] **Step 1: Write the failing tests** in `DownloadSpeedLimitTest` (server unthrottled, `checkpointMs = 100`):
  - `limited download takes about size over limit and hash matches`: 2 MiB, limit 1 MiB/s, 4 connections: `Completed`, hash equal, elapsed ≥ 1200 ms and ≤ 4500 ms (unlimited would take well under 1 s).
  - `limit applies to the whole download not to each connection`: same setup with `connections = 4` and `1`: both elapsed ≥ 1200 ms (the 4-connection run is not ~4× faster).
  - `single stream server is limited too`: `FakeServer.supportsRange = false`, 1 MiB at 512 KiB/s: elapsed ≥ 1200 ms, hash equal.
  - `limit changed to unlimited mid-download speeds up`: 4 MiB at 512 KiB/s (≈ 8 s alone); after ~1 s `task.setSpeedLimit(null)`; `Completed` within 4 s of the change.
  - `limit changed to a lower value mid-download slows down`: 8 MiB file at 2 MiB/s; after 500 ms call `setSpeedLimit(256 * 1024)`, wait 300 ms (let in-flight budget drain), sample `state.downloaded`, sample again 1 s later: the delta is ≤ 600 KiB. Then `pause()` to end the test.
  - `pause returns promptly while limited`: 4 MiB at 4 KB/s; `start()`, wait until `Downloading`; `pause()` returns within 1000 ms and the state is `Paused`; `start()` then `setSpeedLimit(null)` completes the file with matching hash (resume works).
  - `low limit does not trip the stall timeout`: `stallTimeoutMs = 1000`, 16 KiB file, limit 4096 B/s (= `MIN` × 4), 1 connection: ends `Completed`, not `Failed`.
  - `setSpeedLimit rejects values below the minimum and keeps the old limit`: `setSpeedLimit(100)` throws `IllegalArgumentException`; `speedLimit` unchanged.
  - `speedLimit is saved in the meta and an old meta without it loads as null`: after `setSpeedLimit(300_000)`, `MetaStore(md).loadAll().single().speedLimit == 300_000L`; and a JSON string of a meta without the `speedLimit` key (take a saved meta file's text and remove the key) decodes through `MetaStore` with `speedLimit == null` (write the file into the store dir by hand, then `loadAll()`).

- [ ] **Step 2: Run to verify they fail**
  Run: `.\gradle-jvm.bat :engine:test --tests "downloader.engine.DownloadSpeedLimitTest"`
  Expected: compilation FAIL (`speedLimit`, `setSpeedLimit` unresolved).

- [ ] **Step 3: Implement**
  - `Model.kt`: the new field.
  - `DownloadTask`: `private val limiter = SpeedLimiter(initial.speedLimit)`; expose `speedLimit`; implement `setSpeedLimit` (validate, set `limiter.bytesPerSec`, then `saveMeta(meta)`).
  - **Keep the meta in sync from one place:** `saveMeta(m)` must write `m.copy(speedLimit = limiter.bytesPerSec)` and `snapshotMeta()` must return the same stamp, so checkpoints and `persist` never overwrite a newer limit with a stale one (no other call site changes).
  - `fetch()`: compute `want` as `minOf(buf.size, <existing remaining-bytes cap>, limiter.maxChunk(buf.size))`; after a successful read of `n` bytes and before writing, `limiter.acquire(n)`. Do not put `acquire` inside `withTimeout(stallTimeoutMs)`.

- [ ] **Step 4: Run to verify they pass**
  Run: `.\gradle-jvm.bat :engine:test`
  Expected: all engine tests PASS (the existing ones prove the unlimited path did not regress).

- [ ] **Step 5: Checkpoint.**

---

### Task 3: `DownloadManager` API

**Files:**
- Modify: `engine/src/main/kotlin/downloader/engine/DownloadManager.kt`
- Test: `engine/src/test/kotlin/downloader/engine/DownloadManagerTest.kt` (add tests, same helpers as the file's existing ones)

**Interfaces:**
- Consumes: `DownloadTask.setSpeedLimit`, `DownloadTask.speedLimit`, `requireValidSpeedLimit`, `DownloadMeta.speedLimit` (Tasks 1–2).
- Produces on `DownloadManager`:
  - `fun add(url: String, destDir: Path, options: RequestOptions = RequestOptions(), connections: Int = 4, speedLimit: Long? = null): String` (new last parameter; existing positional callers keep compiling)
  - `suspend fun setSpeedLimit(id: String, bps: Long?)` (unknown id: no-op)
  - `fun speedLimit(id: String): Long?` (unknown id: `null`)

- [ ] **Step 1: Write the failing tests** (names exact):
  - `add rejects a speed limit below the minimum and creates nothing`: `m.add(..., speedLimit = 100)` throws `IllegalArgumentException` containing `1 KB/s`; no meta file, `m.downloads.value` empty.
  - `add with a limit stores it and the download is limited`: 1 MiB at 512 KiB/s → `speedLimit(id) == 524288L`, meta on disk has it, completion takes ≥ 1000 ms.
  - `setSpeedLimit changes a running download and persists`: 4 MiB at 256 KiB/s; after 500 ms `setSpeedLimit(id, null)`; completes within 5 s; `speedLimit(id) == null`; meta on disk has `null`.
  - `limit survives restart`: `add(..., speedLimit = 200_000)`, `pause`, `shutdown`; a second `DownloadManager(data, ...)` + `load()`: `speedLimit(id) == 200_000L`; `resume(id)` completes with matching hash.

- [ ] **Step 2: Run to verify they fail**
  Run: `.\gradle-jvm.bat :engine:test --tests "downloader.engine.DownloadManagerTest"`
  Expected: compilation FAIL.

- [ ] **Step 3: Implement.** In `add`: call `requireValidSpeedLimit(speedLimit)` with the other validations (before `createDirectories`/`store.save`), put it in the initial `DownloadMeta`. `setSpeedLimit`/`speedLimit` delegate to the task.

- [ ] **Step 4: Run to verify they pass**
  Run: `.\gradle-jvm.bat :engine:test`
  Expected: all PASS.

- [ ] **Step 5: Checkpoint.**

---

### Task 4: App layer (parser, `AddDialog`, headless)

**Files:**
- Modify: `app/src/main/kotlin/downloader/app/AppModel.kt`, `app/src/main/kotlin/downloader/app/ui/AddDialog.kt`, `app/src/main/kotlin/downloader/app/Headless.kt`
- Test: `app/src/test/kotlin/downloader/app/AppModelTest.kt`, `app/src/test/kotlin/downloader/app/HeadlessArgsTest.kt`

**Interfaces:**
- Consumes: `DownloadManager.add(..., speedLimit)`, `MIN_SPEED_LIMIT` (Task 3/1).
- Produces:
  - `AddRequest(..., connections: String, speedLimitKb: String = "")` (new last field with default, so existing constructor calls and tests still compile)
  - `AddRequestParser.parseSpeedLimit(text: String): Result<Long?>` — trims; empty → `Result.success(null)`; otherwise a whole number of KB/s → bytes (`× 1024`); failures carry these messages: not a whole number → `"Speed limit must be a whole number of KB/s"`; below 1 → `"Speed limit must be at least 1 KB/s"`; overflow → `"Speed limit is too large"`. `AddRequestParser.parse` keeps its current return type.
  - `HeadlessArgs.speedLimit: Long?` (bytes/second) filled from `--limit <KB/s>` with the same rules; absent → `null`.

- [ ] **Step 1: Write the failing tests**
  - `AddRequestParserTest`: `parseSpeedLimit("")` and `"   "` → `null`; `"512"` → `524288L`; `" 1 "` → `1024L`; `"abc"`, `"0.5"`, `"1e3"` fail with the not-a-number message; `"0"`, `"-5"` fail with the minimum message; `"99999999999999999999"` and `"9007199254740993"` (would overflow `× 1024`) fail with the too-large message.
  - `AppModel.add` test (follow the existing `e.model.add(...)` tests): a bad limit returns the parser's message as the form error and creates nothing; a good limit (`"512"`) with a valid URL returns `null` and `manager.speedLimit(id) == 524288L` for the created row.
  - `HeadlessArgsTest`: `--limit 512` → `speedLimit == 524288L`; no `--limit` → `null`; `--limit x` and `--limit 0` → `isFailure`.

- [ ] **Step 2: Run to verify they fail**
  Run: `.\gradle-jvm.bat :app:test --tests "downloader.app.*"`
  Expected: compilation FAIL.

- [ ] **Step 3: Implement**
  - `AppModel.add`: parse the limit after the existing parse (`return it.message` on failure) and pass it to `manager.add`.
  - `AddDialog`: a `var speedLimit by remember { mutableStateOf("") }` and a `TextField` in the **advanced** block next to the connections field, label `"Giới hạn tốc độ (KB/s, để trống = không giới hạn)"`, `singleLine = true`, `Modifier.width(260.dp)`; pass it into `AddRequest`. (Use the same non-deprecated-overload situation as the neighbours: copy the neighbouring field's call shape.)
  - `Headless`: parse `--limit` in `HeadlessArgs.parse` via `AddRequestParser.parseSpeedLimit`, pass to `manager.add`.

- [ ] **Step 4: Run to verify they pass**
  Run: `.\gradle-jvm.bat test`
  Expected: all PASS (about 130 tests).

- [ ] **Step 5: Look at it in the real window on the JVM.** `gradle-jvm.bat :app:run`, `node tools/server.js <big file> 8099 2` in another shell. Open "Thêm" → "Nâng cao", type a 512 limit and a URL (paste with Ctrl+V), start: the row's speed column must hover near 512 KB/s. Then a bad value (`abc`) must show the red error and keep the dialog open. Window-only screenshots (`PrintWindow`); close with the X button.

- [ ] **Step 6: Checkpoint.**

---

### Task 5: Native check and docs

**Files:**
- Modify: `tools/native-smoke.ps1` (add step 3, below), `CLAUDE.md` (one bullet)

- [ ] **Step 1: Extend the smoke test.** After the headless download (step 1) and before window mode, add `# --- 3. limited headless download`: run the exe again with `--limit 16384` (16 MiB/s) and a new `--out` directory under `$work`, wall clock measured like step 1. Require: result line starts with `OK `, SHA-256 equals `$want`, wall clock ≥ 3000 ms (64 MiB at 16 MiB/s is ≈ 4 s; unlimited took ≈ 1 s) and ≤ 15000 ms. Print the time. Update the header comment of the script to list the new step.

- [ ] **Step 2: Native build.**
  Run: `.\build-native.bat` (first `.\gradle-jvm.bat --stop`; takes several minutes, ~5 GB RAM).
  Expected: build succeeds, exe stays about 88 MB (check size: a jump means a resource glob came back).

- [ ] **Step 3: Smoke test.**
  Run: `powershell -File tools\native-smoke.ps1 -Exe app\build\native\nativeCompile\downloader.exe`
  Expected: `SMOKE OK`, including the limited download.

- [ ] **Step 4: Real native window.** Repeat Task 4 Step 5 with the exe: add with 512 KB/s, speed column near 512 KB/s, add with an invalid value shows the error, close with X.

- [ ] **Step 5: CLAUDE.md.** In "Layout" or the engine description add one line: the per-download limit lives in `SpeedLimiter` (called from `DownloadTask.fetch`), unit bytes/s in the engine and KB/s (1024) in the UI/`--limit`; `DownloadManager.setSpeedLimit` changes it live; no global limit or queue yet. Update the test count if CLAUDE.md states it.

- [ ] **Step 6: Report** results (test counts, exe size, smoke output) and leave the tree uncommitted for the user's "ok commit".
