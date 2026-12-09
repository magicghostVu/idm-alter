# Browser integration (Chrome) — design

Status: draft, waiting for the user's approval (2026-12-09). Size: a project (app server + Chrome extension + protocol).

## Intent
IDM-style capture: the user clicks a download link in Chrome, the app takes the download over, adds it and starts it at once,
and the browser's own download is dropped. The user wants it simple: no dialog, no queue, no per-site rules.

## Goals
- Chrome (Manifest V3) extension that hands every http/https download to the app.
- The app adds it with the browser's cookies, `Referer` and `User-Agent` (many hosts need them) and starts it, in the default
  Downloads folder, 4 connections, no speed limit.
- **Never worse than no extension:** if the app is not running, refuses, or errors, the browser downloads the file itself.
- Only our extension can talk to the app. A web page cannot make the app download anything.

## Non-goals (for now)
- Single instance and tray/background mode. They are a separate piece ("we do it later"). This design assumes the app is
  running when the user clicks; it only needs the listening port. See "Link to single instance".
- Firefox, Edge as a supported target (an unpacked extension with a fixed `key` should load in Edge, but is not tested), Chrome Web Store
  publishing, auto-update of the extension.
- Video/stream capture (HLS/DASH, "download this video" button), batch/"download all links", a threshold by file size,
  per-site allow/block lists, file-type filters.
- Downloads started by a `POST` form or by a `blob:`/`data:`/`file:` URL: Chrome does not expose the method or body, and those
  URLs mean nothing to another process. `blob:`/`data:`/`file:` stay with the browser (the extension skips them). A POST form's
  URL cannot be told apart in the extension, so the app protects the user instead: `/add` waits up to 2 s for the engine's first
  request and answers `ok:false` if it already failed (405, 403, 404, an expired link), so Chrome keeps its download. Not caught:
  a POST target that answers a GET with `200 text/html` (found in the final review, 2026-12-09).
- A UI in the app for the bridge (no settings, no "last captured" list). The new download simply appears in the list.

## Anti-goals (would be a failure even if it works)
- A web page (or a link on it) that can add downloads, read the app's list, or probe it.
- Chrome showing "download failed" or silently losing a file because the app was off.
- The app stealing focus when a download arrives.
- Cookies, `Referer`, URLs with query, or tokens in the log (existing rule: ids, hosts, sizes, exception class names only).

## Constraints
- Native exe (GraalVM 25), no new dependencies if avoidable; code runs on JWM's UI thread only for Compose, the server uses its own threads.
- Engine already sends user-supplied headers/cookie only to the original host, never after a cross-host redirect. The bridge
  relies on that and does not weaken it.
- Credentials land in the meta file in plain text (known v1 limit in the main spec): browser cookies do too.
- Headless mode (`--download`) does not start the server.

## Approaches considered
Transport from extension to app (the user chose in conversation):
1. **HTTP on localhost, JDK `com.sun.net.httpserver.HttpServer` (chosen).** Simple, no registry, no new dependency, reusable later as
   the single-instance lock. Needs origin checks. Risk: not yet proven in the native exe → spike first.
2. Native messaging: browser-verified caller, no open port; needs registry keys and an 88 MB exe started per call, and the
   Windows-subsystem exe may not have usable stdin/stdout. Rejected for now.
3. `downloader://` protocol: cannot carry cookies safely, one process per click. Rejected.

Server library (the user chose the JDK server in conversation):
- JDK `HttpServer` (chosen; verify on native with a spike).
- Ktor server CIO: fallback if the spike fails. Ktor server Netty: rejected (reflection/Unsafe/JNI, size).
The request handling sits behind a small interface (`AddSink`), so swapping the server library does not touch the logic.

## Design

### Protocol (all JSON, UTF-8)
Server binds `127.0.0.1` only, fixed port `49321` (my call: dynamic range, shared constant in app and extension).

- `GET /ping` → `200 {"app":"downloader","v":1}`. Used by the extension to know the app is up. Same Origin/Host checks as `/add`.
- `POST /add`, `Content-Type: application/json`:
  ```json
  {"v":1,"url":"https://...","referrer":"https://...","userAgent":"...","cookie":"a=b; c=d"}
  ```
  `url` is required, the others optional. Reply `200 {"ok":true,"id":"<download id>"}`, or `4xx {"ok":false,"error":"<short text>"}`.
  The file name is not sent: the engine names the file from `Content-Disposition`/URL as it does today (my call).

### Who may call (checked on every request, in this order)
1. `Host` is exactly `127.0.0.1:49321` or `localhost:49321` (stops DNS rebinding).
2. `Origin` equals `chrome-extension://<ID>` where `<ID>` is our extension's id. The id is fixed by a `key` in
   `manifest.json` (public key committed) and written as a constant in the app. Web pages cannot forge `Origin`.
3. Method/path: `GET /ping`, `POST /add`, anything else `404`/`405`.
4. `Content-Type: application/json` (also forces a CORS preflight for any web page, which fails on 1/2), body ≤ 64 KB.
5. `url` parses, scheme http/https, has a host: reuse `DownloadManager.add`'s own validation.
A failed check answers with a fixed short status and no body detail, and logs only the rejection reason (no header values).
Other processes of the same user can still forge `Origin`; accepted, they can already read the meta files with credentials.

### App side (module `app`, package `downloader.app.bridge`)
- `BrowserBridge(sink: AddSink, port, extensionId)` owns the `HttpServer` (daemon executor, 2 threads). `start()` returns
  false and logs a warning if the port is taken; the app then runs without the bridge (extension falls back to the browser).
  `stop()` is called in `onClose` before `manager.shutdown()`.
- `AddSink` is `fun add(req: BrowserAdd): AddResult`. The production sink calls `manager.add(url, defaultDir, RequestOptions(headers = Referer/User-Agent when present, cookie = cookie))`.
  `manager.add` is already thread-safe (`@Synchronized`), and the UI list updates through the existing `downloads` flow.
- Started from `main` in UI mode only, after `manager.load()`. Headless mode never starts it.
- Log lines: `bridge listening on 127.0.0.1:49321`, `bridge: add accepted id=… host=…`, `bridge: rejected (origin|host|content-type|size|url)`.

### Extension side (folder `extension/`, TypeScript, built to `extension/dist/`, loaded unpacked from there in `chrome://extensions`)
- Language: TypeScript, chosen by the user (2026-12-09) because more features will come. Node 22.22.0 (`D:\tool_dev\node-v22.22.0-win-x64`) runs `.ts` tests directly by stripping types, so tests need no build; `tsc` type-checks and emits `extension/dist/` (no bundler). `manifest.json` stays in `extension/` (the app's drift test reads it) and the build copies it into `dist/`.
- `manifest.json` (MV3): permissions `downloads`, `cookies`, `storage`; `host_permissions` `<all_urls>` (cookies of any site, and
  `http://127.0.0.1:49321/*`); `background.service_worker`; fixed `key`.
- `background.ts` (compiled to `background.js`): on `chrome.downloads.onCreated(item)`:
  1. skip when the extension is switched off, or `item.url` is not http/https.
  2. read cookies with `chrome.cookies.getAll({url: item.url})` and join them as `name=value; …`.
  3. `fetch("http://127.0.0.1:49321/add", POST json)` with a 3 s timeout.
  4. on `ok:true`: `chrome.downloads.cancel(item.id)` then `chrome.downloads.erase({id})` so the history has no ghost entry.
     On any other outcome: do nothing; the browser keeps its download.
  I send `item.url` (original), not `finalUrl`: the engine follows redirects itself with the right credential rules (my call).
- Toolbar button toggles capture on/off (state in `chrome.storage.local`, badge "OFF" when off). Nothing else in the UI.
- The payload builder is a pure function in its own file so it can be tested without Chrome.

### Link to single instance
Not designed here. When it comes, the same port can be the lock (second instance tries to bind, fails, calls `/ping`, hands over its
argument and exits). The bridge is built so that "port taken" is a normal, logged outcome, not a crash.

## Verification plan (shape; the plan will detail it)
1. **Spike first, native:** minimal `HttpServer` inside the native exe, `curl` from outside (`/ping`, `/add`, with and without the right `Origin`).
   Decides JDK server vs Ktor CIO. Also confirms the extension's service worker sends `Origin: chrome-extension://<id>` (assumption to check on a real Chrome).
2. JVM unit tests against a real `HttpServer` on an ephemeral port with a fake `AddSink`: good origin, wrong/missing origin, wrong Host,
   wrong content-type, oversize body, bad JSON, bad URL, cookie/referrer/user-agent reach `RequestOptions`, `/ping`, port-in-use returns false.
3. Node test (`node --test` on the `.ts` sources, Node 22) for the extension logic.
4. Manual end-to-end on Chrome (human step: load unpacked, click a link on a page served by `tools/server.js`; app off → browser downloads; app on → app downloads, browser entry gone; cookie-protected file works).
5. Native smoke script gets a bridge check (`curl` against the exe). Native build + existing smoke test stay green; check exe size and `resource-config.json` globs after any config re-record.

## Left to the builder
Exact port constant location, JSON field parsing helper (kotlinx-serialization is already a dependency), executor/thread naming, the
extension icon, how the extension reports an unexpected app reply in the badge, and the CLAUDE.md "Browser integration" section.
