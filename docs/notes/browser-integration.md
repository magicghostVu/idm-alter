# Browser integration: check results (2026-12-09)

Design and plan: `docs/superpowers/specs/2026-12-09-browser-integration-design.md`, `docs/superpowers/plans/2026-12-09-browser-integration.md`.

## Done and checked by Claude (no Chrome involved)
- **Native go/no-go:** the JDK `HttpServer` runs inside the native exe with no extra `native-image` flag and no agent re-record. Exe 88,784,896 B (baseline 88.4 MB). The Ktor CIO fallback was not needed.
- **Native exe, by hand with `curl.exe`** (the PowerShell execution policy blocks `tools/native-smoke.ps1`, so its bridge checks were run one by one; the script itself was not run):
  - `GET /ping` with `Origin: chrome-extension://nkaadhpibomhcikfdagcnmlalimkhood` → 200 `{"app":"downloader","v":1}`.
  - `/ping` without `Origin`, with `Origin: https://evil.example`, and with `Host: evil.example:49321` → 403 each.
  - `POST /add` with `ftp://x/y` → 400 `{"ok":false,"error":"Only http:// and https:// links are supported"}`.
  - `POST /add` with a real link, referrer, user agent and cookie `a=b; sid=1`, against `tools/server.js` with `REQUIRE_COOKIE="sid=1"` → 200 with an id; the server saw the cookie on every request (probe and both chunks); the 3,000,000-byte file landed in `%USERPROFILE%\Downloads` with the same SHA-256 as the source; the log had `bridge: add accepted id=… host=127.0.0.1` and no cookie, referrer, user agent or file name (grep found none). The test file and its meta file were removed afterwards.
- **After the review fixes, on the rebuilt exe (88,793,088 B):** a link whose server answers 401 → `/add` 400 `{"ok":false,"error":"HTTP 401 Unauthorized"}` in 19 ms and no row left (so Chrome would keep its download); a good link → 200 and the file arrives; a cookie with `U+1EA1` → 400. A link whose host refuses the connection (`127.0.0.1:1`) is *accepted* after the 2 s wait, because the engine retries connection errors (5 times); Chrome's own attempt would have failed the same way, but the row then ends up Failed in the app. A POST form whose GET answers `200 text/html` is not detected.
- JVM tests: guard, `/add`, parallel adds, header injection, secrets not in the log, manifest id drift. Extension: `node --test` (16 tests).
- Ktor's Java engine passes a custom `User-Agent` (engine test), so `Http.kt` needed no change.

## First run in real Chrome (the user, 2026-12-09)
- The extension's service worker does send `Origin: chrome-extension://<id>`: the app log shows `bridge: add accepted … host=files.workercdn.com` for downloads clicked in Chrome, and no `rejected (origin)` from it. The open assumption is confirmed.
- With `chrome://settings/downloads` → "Ask where to save each file before downloading" **on**, the app took the download but Chrome still showed its Save As dialog and downloaded the file too. After turning that setting off, it worked. Not fixable from the extension (no API closes that dialog), so it is a documented requirement (`extension/README.md`).
- Cases a–e below were not each recorded; only "app takes the download and Chrome stays quiet" was confirmed.

## Still to check in Chrome

Setup: `cd extension && npm install && npm run build` (Node 22.18+), `chrome://extensions` → Developer mode → Load unpacked → `extension/dist`; check that the id shown is `nkaadhpibomhcikfdagcnmlalimkhood`. Serve a file: `node tools/server.js <file> 8099`, and open a page with a link to `http://localhost:8099/f`.

| Case | Expected | Result |
|---|---|---|
| a. app closed, click the link | Chrome downloads it itself | not run |
| b. app open, click the link | a row appears in the app and downloads; Chrome shows no download entry | not run |
| c. `REQUIRE_COOKIE="sid=1" node tools/server.js <file> 8099`, set cookie `sid=1` on `localhost` in DevTools, click | the app downloads the file (its request carries the cookie) | not run |
| d. toolbar button → badge `OFF`, click the link | Chrome downloads it itself | not run |
| e. on any web page, DevTools: `fetch("http://127.0.0.1:49321/add",{method:"POST",body:"{}"})` | blocked or 403, nothing added | not run |
