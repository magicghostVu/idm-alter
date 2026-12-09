# Browser integration (Chrome) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A Chrome extension hands browser downloads to the running app over `127.0.0.1`; the app adds and starts them with the browser's cookies, `Referer` and `User-Agent`.

**Architecture:** The app (UI mode only) runs a JDK `HttpServer` (`BrowserBridge`) with a strict guard (Host, Origin, method, content type, size) and a thin `AddSink` seam to `DownloadManager.add`. The extension (MV3, fixed `key` so its id is fixed) reads the cookies, POSTs `/add`, and cancels the browser download only when the app answers `ok:true`.

**Tech Stack:** Kotlin/JVM 25, `com.sun.net.httpserver`, kotlinx-serialization-json (`JsonObject` parsing, no serialization plugin in `app`), JUnit 5, plain JS ES modules + `node:test` (Node 20), GraalVM CE 25 native-image.

**Spec:** `docs/superpowers/specs/2026-12-09-browser-integration-design.md`

## Global Constraints
- Server binds `127.0.0.1` only, port `49321` (`BridgeConfig.PORT`, same value in the extension). Never started in headless mode (`--download`).
- Request guard order: (1) `Host` is `127.0.0.1:<port>` or `localhost:<port>`; (2) `Origin` equals `chrome-extension://<EXTENSION_ID>`; (3) `GET /ping` or `POST /add`; (4) `Content-Type: application/json`; (5) body ≤ 64 KB (`65536` bytes).
- Rejections answer a bare status with no body detail and log only the reason word (`host|origin|method|content-type|size|body|url`), never header values.
- Logs hold ids, hosts, sizes and exception class names only: never a URL with its query, `Referer`, cookie or exception message (CLAUDE.md rule).
- "Port taken" is a normal, logged outcome: the app runs without the bridge.
- The extension never cancels a browser download unless the app replied HTTP 200 with `ok:true`; only http/https URLs are captured; I send `item.url` (original), not `finalUrl`.
- Engine behavior unchanged: headers/cookie go only to the original host (existing rule).
- Run tests with `gradle-jvm.bat <task>` (no quotes around `--tests` args under cmd). Commit messages end with the attribution line from the session reminder.

## Review Focus
1. App off, slow, or answering `ok:false` → browser download must stay untouched (Task 5 tests: reject, timeout, `ok:false`, cancel throws → no erase).
2. A web page / missing `Origin` / forged `Host` must not add anything (Task 2 tests, incl. no `Origin` at all).
3. CR/LF or control characters in `referrer`/`userAgent`/`cookie` must give a 400, not a 500 or a crash in the HTTP client (Task 3).
4. Port already taken (another program or a second app) → app starts, logs a warning, no crash (Task 1).
5. Secrets (query string, cookie, referrer) never reach the log file (Task 3).

---

### Task 1: Server skeleton, `/ping`, and the native go/no-go

This is the spike from the spec: it decides the JDK `HttpServer` vs the Ktor CIO fallback. Everything else builds on it.

**Files:**
- Create: `app/src/main/kotlin/downloader/app/bridge/BridgeConfig.kt`, `app/src/main/kotlin/downloader/app/bridge/BrowserBridge.kt`
- Create: `app/src/test/kotlin/downloader/app/bridge/BrowserBridgeTest.kt`
- Modify: `app/src/main/kotlin/Main.kt` (start/stop)

**Interfaces:**
- Produces:
  ```kotlin
  object BridgeConfig { const val PORT = 49321; const val MAX_BODY_BYTES = 65536; const val PROTOCOL_VERSION = 1
                        const val EXTENSION_ID = "<set in Task 4>" }
  class BrowserBridge(private val port: Int = BridgeConfig.PORT) {
      fun start(): Boolean      // false (and a log warning) when the port is taken or bind fails
      fun stop()                // idempotent
      val boundPort: Int        // actual port after start (tests use port 0)
  }
  ```
  `GET /ping` → `200 {"app":"downloader","v":1}` (`Content-Type: application/json`). No guard yet (Task 2). Task 3 adds the `sink` constructor parameter.

- [ ] **Step 1: Write failing tests** in `BrowserBridgeTest` (use `java.net.http.HttpClient`, bridge on port 0):
  - `ping answers app and version`: `GET http://127.0.0.1:<boundPort>/ping` → 200, body `{"app":"downloader","v":1}`.
  - `start returns false when the port is taken`: hold a `ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))`, `BrowserBridge(thatPort).start()` is `false`, no exception; `stop()` afterwards is harmless.
  - `stop releases the port`: start, stop, `ServerSocket` can bind the same port.
- [ ] **Step 2: Run, expect compile failure/FAIL:** `gradle-jvm.bat :app:test --tests downloader.app.bridge.BrowserBridgeTest`
- [ ] **Step 3: Implement `BrowserBridge`** with `HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0)`, executor = fixed pool of 2 daemon threads named `bridge-N`, logger `Logger.getLogger("downloader.app.bridge")`, log `bridge listening on 127.0.0.1:<port>` on success, `bridge: cannot listen (<exception class>)` on failure.
- [ ] **Step 4: Wire into `Main.kt`:** after `manager.load()`: `val bridge = BrowserBridge(); bridge.start()`; in `onClose` call `bridge.stop()` first inside the `try`. Headless branch stays before it.
- [ ] **Step 5: Run the tests, expect PASS**, then `gradle-jvm.bat test` (full suite green).
- [ ] **Step 6: Commit** `feat: localhost bridge server skeleton with /ping`.
- [ ] **Step 7: Native go/no-go.** Build native (`build-native.bat` with this machine's overrides: `VCVARS=D:\tool_dev\vs_19\VC\Auxiliary\Build\vcvars64.bat`, `WINSDK_DIR=D:\Windows Kits\10`, `WINSDK_VER=10.0.18362.0`, `NATIVE_IMAGE_OPTIONS=-H:-CheckToolchain`). Start `downloader.exe`, then `curl.exe -s -i http://127.0.0.1:49321/ping`. Expected: `200` and `{"app":"downloader","v":1}`; close the window, the log has `bridge listening`. If the build or run fails for a missing module/class, add `buildArgs("--add-modules=jdk.httpserver")` in `app/build.gradle.kts` and retry once; if reflection/resource config is missing, record it with `gradle-jvm.bat -Pagent :app:run` (curl `/ping` while it runs, close with X, `:app:metadataCopy`) and re-check the `resource-config.json` globs and exe size (88.4 MB baseline). **If it still fails, stop and report to the user: the fallback is Ktor server CIO behind the same `BrowserBridge` API.**
- [ ] **Step 8: Commit** any build/config change (`build: ...`).

### Task 2: The request guard

**Files:**
- Modify: `app/src/main/kotlin/downloader/app/bridge/BrowserBridge.kt`
- Test: `app/src/test/kotlin/downloader/app/bridge/BrowserBridgeTest.kt`

**Interfaces:**
- Consumes: Task 1's `BrowserBridge`.
- Produces: constructor `BrowserBridge(port: Int = BridgeConfig.PORT, extensionId: String = BridgeConfig.EXTENSION_ID)`. All paths go through one `guard(exchange): Rejection?` (`enum class Rejection(val status: Int, val word: String)`: `Host 403 "host"`, `Origin 403 "origin"`, `Method 405 "method"`, `NotFound 404 "method"`, `ContentType 415 "content-type"`, `TooLarge 413 "size"`).

- [ ] **Step 1: Write failing tests** (test extension id `abcdefghijklmnopabcdefghijklmnop`; `Origin` is settable in `HttpClient`, `Host` is not, so Host tests use a raw `Socket` writing the request text):
  - `ping with the right origin and host is 200`.
  - `ping without Origin is 403`, `ping with Origin https://evil.example is 403`, `ping with another extension id is 403`, `Origin null is 403`.
  - `forged Host is 403` (raw socket: `Host: evil.example:<port>`, and `Host: 127.0.0.1` without port, with the right Origin) and `Host localhost:<port> is accepted`.
  - `unknown path is 404`, `PUT /add is 405`, `POST /ping is 405`, `GET /add is 405`.
  - `add without JSON content type is 415` (`text/plain`, and none), `add with a body over 65536 bytes is 413` (also when `Content-Length` is missing/chunked: read at most 65537 bytes), rejection bodies are empty.
  - `rejections log only the reason`: with `AppLog`/a JUL handler, logging contains `bridge: rejected (origin)` and not the evil origin string.
- [ ] **Step 2: Run, expect FAIL.**
- [ ] **Step 3: Implement the guard** in the order of Global Constraints; for body size read at most `MAX_BODY_BYTES + 1` bytes from the stream instead of trusting `Content-Length`. `/add` handler body stays `501` until Task 3 (tests above only need the guard to fire first).
- [ ] **Step 4: Run, expect PASS; full `:app:test`.**
- [ ] **Step 5: Commit** `feat: bridge request guard (host, origin, method, type, size)`.

### Task 3: `/add`, payload parsing, sink, engine header check

**Files:**
- Create: `app/src/main/kotlin/downloader/app/bridge/BrowserAdd.kt`, `app/src/main/kotlin/downloader/app/bridge/ManagerAddSink.kt`
- Modify: `app/src/main/kotlin/downloader/app/bridge/BrowserBridge.kt`, `app/src/main/kotlin/Main.kt`
- Test: `app/src/test/kotlin/downloader/app/bridge/BrowserAddTest.kt`, `BrowserBridgeTest.kt`; `engine/src/test/kotlin/downloader/engine/DownloadAuthTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  data class BrowserAdd(val url: String, val referrer: String?, val userAgent: String?, val cookie: String?) {
      fun toRequestOptions(): RequestOptions   // headers "Referer"/"User-Agent" when non-blank; cookie when non-blank; Auth.None
      companion object { fun parse(body: String): BrowserAdd }   // throws IllegalArgumentException(readable message)
  }
  sealed interface AddResult { data class Added(val id: String) : AddResult; data class Rejected(val message: String) : AddResult }
  fun interface AddSink { fun add(req: BrowserAdd): AddResult }
  class ManagerAddSink(private val manager: DownloadManager, private val destDir: Path) : AddSink  // manager.add(url, destDir, options)
  class BrowserBridge(sink: AddSink, port: Int = ..., extensionId: String = ...)   // sink is the new first parameter
  ```
  `parse` rules: valid JSON object; `v` must be `1`; `url` required string; `referrer`/`userAgent`/`cookie` optional strings; any of the three containing a char `< 0x20` (other than tab) or `0x7F` → `IllegalArgumentException`; unknown fields ignored.
  `/add` replies: `200 {"ok":true,"id":"…"}`; parse error or `Rejected` (including `manager.add`'s `IllegalArgumentException` text) → `400 {"ok":false,"error":"…"}`; `IllegalStateException` (manager shut down) → `503`; any other exception → `500 {"ok":false}` and a log of its class name. Success logs `bridge: add accepted id=<id> host=<url host>`.

- [ ] **Step 1: Write failing tests.**
  - `BrowserAddTest`: `parse reads all four fields`; `parse ignores unknown fields`; `parse rejects v 2`, `missing url`, `non-string url`, `not JSON`, `JSON array`; `parse rejects CR LF in cookie`, `in referrer`, `in userAgent`, `NUL`; `toRequestOptions maps referrer and UA to headers and cookie to cookie`; `blank optionals produce empty options`.
  - `BrowserBridgeTest` (fake `AddSink` recording requests): `add with valid body reaches the sink and returns id`; `add with bad JSON is 400`; `sink Rejected is 400 with its message`; `sink throwing IllegalStateException is 503`, `RuntimeException is 500 and the server keeps answering`; `20 parallel adds all succeed with distinct ids`; `a header-injection cookie gives 400 and the sink is not called`; **`secrets never reach the log`**: add `https://h.example/f?token=SECRETQ` with cookie `sid=SECRETC` and referrer `https://r.example/?k=SECRETR`, log file (init `AppLog` in a temp dir) contains `host=h.example` and none of `SECRETQ|SECRETC|SECRETR`.
  - `ManagerAddSinkTest` (in app tests, `DownloadManager` over a temp dir and a dummy `Http()`): invalid URL (`ftp://x/y`) → `Rejected` with the manager's message; a valid-looking URL → `Added(id)` and `manager.downloads` contains it (the download will fail to connect; that is fine, no network call is asserted).
  - Engine `DownloadAuthTest`: `Referer and User-Agent headers reach the server`: `RequestOptions(headers = mapOf("Referer" to "http://ref.example/p", "User-Agent" to "TestBrowser/1.0"))`; every `s.requests` entry has `headers["referer"] == "http://ref.example/p"` and `headers["user-agent"] == "TestBrowser/1.0"` (proves the Ktor Java engine does not replace `User-Agent`).
- [ ] **Step 2: Run, expect FAIL** (`:app:test` and `:engine:test --tests downloader.engine.DownloadAuthTest`).
- [ ] **Step 3: Implement.** `parse` with `Json.parseToJsonElement` and manual `JsonObject` access (no `@Serializable` in `app`). `/add` handler: read body (guard), `parse`, `sink.add`, reply. Update `Main.kt`: `BrowserBridge(ManagerAddSink(manager, Path.of(defaultDir)))`.
- [ ] **Step 4: If the engine header test fails** because Ktor overrides `User-Agent`: fix in `Http.kt` where headers are applied (apply the user's `User-Agent` last / use `userAgent()`), keep the other tests green, and note it in the commit.
- [ ] **Step 5: Run, expect PASS; full `gradle-jvm.bat test`.**
- [ ] **Step 6: Commit** `feat: bridge /add adds browser downloads (cookie, referer, user-agent)`.

### Task 4: Extension id, manifest and the drift guard

**Files:**
- Create: `extension/manifest.json`, `app/src/test/kotlin/downloader/app/bridge/ExtensionManifestTest.kt`
- Modify: `app/src/main/kotlin/downloader/app/bridge/BridgeConfig.kt` (`EXTENSION_ID`)

**Interfaces:**
- Produces: `extension/manifest.json` with `"key"` (base64 DER public key), MV3, `permissions: ["downloads","cookies","storage"]`, `host_permissions: ["<all_urls>"]`, `background: {service_worker: "background.js", type: "module"}`, `action: {default_title: "Downloader capture"}`. `BridgeConfig.EXTENSION_ID` = the id derived from that key.

- [ ] **Step 1: Write failing test** `ExtensionManifestTest`: reads `../extension/manifest.json` (gradle runs `app` tests with the module dir as working directory), derives the id (SHA-256 of the Base64-decoded `key`, first 16 bytes, each hex nibble `0..f` mapped to `a..p`) and `assertEquals(BridgeConfig.EXTENSION_ID, derived)`; also asserts `manifest_version == 3` and that `host_permissions` contains `<all_urls>`.
- [ ] **Step 2: Generate the key once** with a Node one-liner (`crypto.generateKeyPairSync("rsa",{modulusLength:2048})`, export the public key as `spki` DER → base64 for `key`; discard the private key, it is not needed for unpacked loading) and compute the id with the rule above. Write both into the manifest and `BridgeConfig`.
- [ ] **Step 3: Run, expect PASS** (`:app:test --tests downloader.app.bridge.ExtensionManifestTest`).
- [ ] **Step 4: Commit** `feat: extension manifest with fixed key and matching app id`.

### Task 5: Extension logic with tests (TypeScript)

The user chose TypeScript (2026-12-09) because more features will follow. Use the Node 22.22.0 at `D:\tool_dev\node-v22.22.0-win-x64` (the one on `PATH` is 20.14 and cannot run `.ts`). Node 22.18+ strips types by itself (checked here: `node --test` ran a `.test.ts` that imports `./a.ts`), so tests run straight from the sources; `tsc` is needed only to type-check and to emit `dist/` for Chrome.

**Files:**
- Create: `extension/package.json` (`{"private":true,"type":"module"}`, devDependencies `typescript`, `@types/chrome`, `@types/node`; scripts `build`, `test`), `extension/tsconfig.json` (`strict`, `target`/`module` ES2022, `rootDir src`, `outDir dist`, `allowImportingTsExtensions` + `rewriteRelativeImportExtensions` so sources import `./capture.ts` and the emitted JS imports `./capture.js`, `erasableSyntaxOnly` + `verbatimModuleSyntax` so Node can strip the types; excludes `*.test.ts`), `extension/src/capture.ts`, `extension/src/background.ts`, `extension/src/capture.test.ts`, `extension/scripts/copy-manifest.mjs`
- Modify: `.gitignore` (`extension/node_modules/`, `extension/dist/`). Commit `package-lock.json`.

**Interfaces:**
- Scripts: `npm run build` = `tsc -p tsconfig.json`, then copy `extension/manifest.json` into `extension/dist/` (the manifest's `service_worker` is `background.js`, relative to `dist/`). `npm test` = `tsc --noEmit` (type-check sources and tests, via a `tsconfig.check.json` that includes the tests) then `node --test src/`. Both scripts need Node 22.18+; set `"engines": {"node": ">=22.18"}`. Chrome loads **`extension/dist`** unpacked. Task 4's `ExtensionManifestTest` keeps reading the source `extension/manifest.json`.
- Produces (`capture.ts`, no `chrome.*` use inside, everything injected):
  ```ts
  export const APP_URL = "http://127.0.0.1:49321";
  export interface DownloadItem { id: number; url?: string; referrer?: string }
  export interface Payload { v: 1; url: string; referrer?: string; userAgent?: string; cookie?: string }
  export interface Deps {
    enabled: boolean;
    getCookies(url: string): Promise<{ name: string; value: string }[]>;
    fetchFn(url: string, init: { method: string; headers: Record<string, string>; body: string; signal: AbortSignal }):
      Promise<{ status: number; json(): Promise<unknown> }>;
    cancel(id: number): Promise<void>;
    erase(id: number): Promise<void>;
    userAgent: string;
    timeoutMs?: number;            // default 3000
  }
  export function shouldCapture(item: { url?: string }): boolean          // item.url starts with http: or https:
  export function joinCookies(cookies: { name: string; value: string }[]): string   // "a=b; c=d", "" when empty
  export function buildPayload(item: DownloadItem, cookieHeader: string, userAgent: string): Payload   // empty/absent fields omitted
  export function handleDownload(item: DownloadItem, deps: Deps): Promise<boolean>
  //   true only when the download was handed to the app AND cancelled; never throws.
  ```
- `background.ts` wires `chrome.downloads.onCreated`, `chrome.cookies.getAll`, `fetch`, `chrome.downloads.cancel/erase`, `navigator.userAgent`, and the on/off toggle (`chrome.action.onClicked` flips `enabled` in `chrome.storage.local`, badge text `OFF` when off, none when on). The `chrome` types come from `@types/chrome`; `capture.ts` must not reference them.

- [ ] **Step 1: Scaffold:** `npm install` in `extension/`; `npx tsc --version` works and `npm test` runs with zero tests.
- [ ] **Step 2: Write failing tests** (`capture.test.ts`, `node:test` + `node:assert/strict`), with fakes typed as `Deps`:
  - `shouldCapture`: `https://a/b` and `http://a/b` true; `blob:…`, `data:…`, `file:///x`, `ftp://x`, `""`, `undefined` false.
  - `joinCookies`: two cookies → `a=b; c=d`; `[]` → `""`.
  - `buildPayload` omits empty referrer/cookie; `v` is `1`.
  - `handleDownload`:
    - app answers `{ok:true,id:"1"}` (200) → returns `true`, `cancel` then `erase` called once each with `item.id`, fetch called with `POST`, `Content-Type: application/json`, and body containing the cookie and referrer.
    - `fetchFn` rejects (app off) → `false`, `cancel`/`erase` never called.
    - `fetchFn` never resolves, `timeoutMs: 20` → `false` within about 200 ms, nothing cancelled (the fake listens to `signal`).
    - HTTP 403, HTTP 500, and `{ok:false}` with 200 → `false`, nothing cancelled.
    - `enabled: false` → no fetch at all; a `blob:` URL → no fetch.
    - `getCookies` throws → still POSTs, without `cookie`.
    - `cancel` throws → returns `false` and `erase` not called.
- [ ] **Step 3: Run, expect FAIL:** `npm test` in `extension/` (compile error: `capture.ts` has no exports yet).
- [ ] **Step 4: Implement `capture.ts`** (timeout with `AbortController`), then `background.ts`. `npm run build` must succeed and `extension/dist/` must hold `manifest.json`, `background.js`, `capture.js`.
- [ ] **Step 5: Run, expect PASS:** `npm test`, and `npx tsc --noEmit -p tsconfig.json` clean.
- [ ] **Step 6: Commit** `feat: Chrome extension (TypeScript) that hands downloads to the app`.

### Task 6: Smoke check, docs, end-to-end

**Files:**
- Modify: `tools/native-smoke.ps1`, `tools/server.js` (`REQUIRE_COOKIE`), `CLAUDE.md`
- Create: `extension/README.md` (`npm install && npm run build`, load unpacked from `extension/dist`, toggle, what is captured)

- [ ] **Step 1: Extend `tools/native-smoke.ps1`** in the window-mode part (after the "alive" check, before stopping it), using `curl.exe`: `GET /ping` with `Origin: chrome-extension://<EXTENSION_ID>` → 200 and `"app":"downloader"`; same without `Origin` → 403; `POST /add` with the right Origin, JSON content type and body `{"v":1,"url":"ftp://x/y"}` → 400 (no download is created). Read `EXTENSION_ID` from the source `extension/manifest.json` using the same derivation (PowerShell) or pass it as a `-ExtensionId` parameter checked against the Kotlin constant by `ExtensionManifestTest`.
- [ ] **Step 2: Full native build** (as in Task 1 Step 7) and run the smoke script (it may be blocked by the PowerShell execution policy: do not bypass it; run the equivalent `curl` checks by hand and report that).
- [ ] **Step 3: CLAUDE.md:** add a `## Browser integration` section (layout of `extension/`, port/id constants, guard order, "`npm run build`, then load unpacked from `extension/dist`", the fallback rule, native result of Task 1) and a rule under "Rules that look odd": why the id is fixed by `key` and why `/add` never trusts `Content-Length`. Update the Layout bullet for `app/`.
- [ ] **Step 4: Human end-to-end (ask the user to do it; it needs Chrome).** Run `npm install && npm run build` in `extension/`, then load `extension/dist` unpacked. (a) app closed: click a download link on a page served by `node tools/server.js <file> 8099` → Chrome downloads normally. (b) app open: same click → app row appears and downloads, Chrome shows no entry. (c) cookie-protected file: first add `REQUIRE_COOKIE="sid=1"` support to `tools/server.js` (same place as `REQUIRE_AUTH`: 401 unless the `Cookie` header contains it), set that cookie on `localhost` in Chrome DevTools, click the link → the file downloads in the app (the app's own request carries the cookie). (d) toggle OFF → Chrome downloads itself. (e) a page doing `fetch("http://127.0.0.1:49321/add", {method:"POST", body:"{}"})` in DevTools gets blocked/403 and adds nothing. Record the result in `docs/notes/browser-integration.md` (pass/fail per case).
- [ ] **Step 5: Commit** `docs: browser integration notes; native smoke checks the bridge`.
