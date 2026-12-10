# App icon and taskbar badge Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give the app an icon (window, exe, Chrome extension) and show the number of running downloads as an overlay badge on the taskbar icon, hidden when there are none.

**Architecture:** The icon is generated once by a PowerShell script (`System.Drawing`) and committed. The badge is split into pure parts (count → label → 16x16 bitmap → controller that dedupes and survives sink failures), tested on the JVM, and one Windows part (`ITaskbarList3::SetOverlayIcon` through Java 25 FFM on a dedicated COM thread) that is checked on the native exe.

**Tech Stack:** Kotlin 2.3.21, Java 25 FFM (`java.lang.foreign`), GraalVM CE 25.0.2 native-image, JWM `Window.setIcon(File)`, MSVC `rc.exe`, PowerShell `System.Drawing`.

**Spec:** `docs/superpowers/specs/2026-12-10-app-icon-and-taskbar-badge-design.md`

## Global Constraints

- Reply to the user in Vietnamese; commit only when the user says so ("ok commit"); never push unless asked; commit trailer `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.
- Tell the user BEFORE driving the real UI (clicks/keys). Prefer checks with no input: unit tests, the smoke test, `PrintWindow`, `SendMessage(WM_GETICON)`, log lines. Screenshots capture the app window only.
- Run Gradle through `gradle-jvm.bat` (PowerShell); from SDD scripts use `cmd //c ".\\gradle-jvm.bat ..."`. Native build: `build-native.bat` by full path via `Start-Process cmd /c`, 1.5–2.5 minutes. Check `byte[]` heap data in the build log stays about 18.6 MB.
- No download URL query, header, cookie or exception message in logs: log ids, numbers (HRESULT), exception class names only.
- Compose and JWM run on JWM's UI thread only; the badge never touches `scene`/`render`. State changes from other threads are fine.
- The badge must never crash or freeze the app: a failed Windows call is logged once (class name or HRESULT) and the app runs on without a badge.
- Icon design (user approved): blue rounded square, white down arrow, white tray bar. Geometry at size S: margin 0.04·S; rounded-corner arc diameter 0.22·S; vertical gradient top RGB(52,152,255) to bottom RGB(20,90,220); arrow shaft x-centred, width 0.17·S, y from 0.18·S, height 0.32·S; arrow head triangle (cx−0.25·S, 0.46·S), (cx+0.25·S, 0.46·S), (cx, 0.70·S); tray bar x from 0.24·S to 0.76·S, y 0.76·S, height max(1, 0.07·S). Sizes: ICO 16/32/48/256 (PNG-compressed entries), extension PNG 16/48/128.
- Count rule: a download is counted when its status is `Probing` or `Downloading`. 0 = no badge. 10 or more = label `9+`.

## Review Focus

- Count flaps 0→3→0 quickly, or the last download finishes while a `show` is in flight: the badge must end up matching the final count (no stale badge). Tested in Task 4.
- An Explorer window titled "Downloader" (a folder with that name) exists: the app must find its own window by process id, not the first title match. Tested in Task 5.
- The window does not exist yet when the first count arrives (startup, app launched by Chrome capture): the badge appears once the window exists, and a never-appearing window does not spin forever or crash. Tested in Task 5.
- COM/GDI/FFM failure on the badge (missing metadata in the native exe, `CoCreateInstance` fails): app keeps running, one log line, no repeated spam. Tested in Task 4 (controller) and checked on the native exe in Task 5.
- The icon file cannot be written to the temp folder (read-only or full temp): the app starts with the default icon. Tested in Task 2.

## File Structure

- `tools/make-icon.ps1` (new): generates `app/src/main/resources/icons/app.ico`, `extension/icons/icon-{16,48,128}.png`.
- `app/src/main/resources/icons/app.ico`, `extension/icons/*.png` (generated, committed).
- `app/script/app.rc` (new): `1 ICON` resource for the exe; `build-native.bat` compiles it to `app/build/app.res`.
- `app/src/main/kotlin/downloader/app/AppIcon.kt` (new): extracts the icon resource to a temp file.
- `app/src/main/kotlin/downloader/app/taskbar/BadgeLabel.kt`, `BadgeBitmap.kt`, `BadgeController.kt` (new, pure, JVM-tested).
- `app/src/main/kotlin/downloader/app/taskbar/WindowsTaskbarBadge.kt` (new): FFM/COM/GDI, native-checked.
- Modify: `AppModel.kt` (`activeCount`), `club/eridani/compose/jwm/ApplicationWindow.kt` (icon parameter), `Main.kt` (wiring), `app/build.gradle.kts` (linker option), `build-native.bat`, `extension/manifest.json`, `extension/scripts/copy-manifest.mjs`, native-image config under `app/src/main/resources/META-INF/native-image/manual/`, `CLAUDE.md`.

---

### Task 1: Icon assets and extension icons

**Files:**
- Create: `tools/make-icon.ps1`, `app/src/main/resources/icons/app.ico`, `extension/icons/icon-16.png`, `icon-48.png`, `icon-128.png`
- Modify: `extension/manifest.json`, `extension/scripts/copy-manifest.mjs`
- Test: `app/src/test/kotlin/downloader/app/IconAssetsTest.kt`

**Interfaces:**
- Consumes: nothing.
- Produces: classpath resource `/icons/app.ico`; files `extension/icons/icon-{16,48,128}.png`.

- [ ] **Step 1: Write the failing tests** in `IconAssetsTest`:
  - `app ico holds PNG images of 16, 32, 48 and 256 pixels`: read `/icons/app.ico`; header is reserved 0, type 1, count 4; each directory entry's width/height byte (0 = 256) gives sizes {16,32,48,256}, planes 1, bit count 32; the bytes at the entry's offset start with the PNG signature `89 50 4E 47 0D 0A 1A 0A` and the entry's size field equals the real PNG length; the PNG IHDR width equals the entry's size.
  - `extension manifest declares icons that exist at the declared size`: parse `../extension/manifest.json` (same way `ExtensionManifestTest` does); `icons` has keys "16","48","128" and `action.default_icon` has the same paths; each path exists under `../extension/` and its PNG IHDR width/height equal the key.
- [ ] **Step 2: Run** `gradle-jvm.bat :app:test --tests "downloader.app.IconAssetsTest"`. Expected: FAIL (resource missing, manifest has no `icons`).
- [ ] **Step 3: Write `tools/make-icon.ps1`**: draws the icon from the Global Constraints geometry at each size with `System.Drawing` (AntiAlias, transparent background), writes the PNGs, and assembles `app.ico` by hand (ICONDIR + 4 ICONDIRENTRY + PNG blobs; width/height byte 0 for 256). Output paths relative to the repo root; creates folders. Run it with Windows PowerShell and look at the 256 PNG once (Read tool) to confirm it matches the approved preview (blue square, white arrow, bar).
- [ ] **Step 4: Edit `extension/manifest.json`**: add `"icons": {"16": "icons/icon-16.png", "48": "icons/icon-48.png", "128": "icons/icon-128.png"}` and `"default_icon"` with the same map inside `action`. Edit `copy-manifest.mjs` to also copy the `icons` folder to `dist/icons` (`cpSync(..., { recursive: true })`).
- [ ] **Step 5: Run the tests again**, plus `ExtensionManifestTest`. Expected: PASS.
- [ ] **Step 6: Rebuild the extension** with `D:\tool_dev\node-v22.17.1-win-x64` first on `PATH`: `npm run build` in `extension/`. Expected: `extension/dist/icons/icon-16.png` etc. exist. (`npm test` is not expected to work on Node 22.17.)

### Task 2: Window icon and exe icon

**Files:**
- Create: `app/src/main/kotlin/downloader/app/AppIcon.kt`, `app/script/app.rc`, `app/src/main/resources/META-INF/native-image/manual/resource-config.json`
- Modify: `app/src/main/kotlin/club/eridani/compose/jwm/ApplicationWindow.kt`, `app/src/main/kotlin/Main.kt`, `app/build.gradle.kts`, `build-native.bat`
- Test: `app/src/test/kotlin/downloader/app/AppIconTest.kt`

**Interfaces:**
- Consumes: resource `/icons/app.ico` from Task 1.
- Produces: `object AppIcon { fun extractToTemp(dir: Path = Path.of(System.getProperty("java.io.tmpdir"))): java.io.File? }` (null on any failure, never throws); `ApplicationWindow(..., iconFile: java.io.File? = null, ...)`.

- [ ] **Step 1: Write the failing tests** in `AppIconTest`: `extractToTemp writes a valid ico` (returned file exists, starts with bytes `00 00 01 00`, length equals the resource length); `extractToTemp returns null when the folder cannot be written` (pass a path that is a regular file, or a non-existing deep path that cannot be created); `extractToTemp called twice returns a usable file both times`.
- [ ] **Step 2: Run** `gradle-jvm.bat :app:test --tests "downloader.app.AppIconTest"`. Expected: FAIL to compile.
- [ ] **Step 3: Implement `AppIcon.extractToTemp`**: copy the resource to `<dir>/downloader-icon.ico` (replace existing), `deleteOnExit`, return the `File`; catch `Exception` and return null (log the class name only via the project's JUL logger).
- [ ] **Step 4: Add `iconFile: File?` to `ApplicationWindow`** (default null) and, in its `init` next to `window.setTitle(title)`, call `window.setIcon(it)` inside try/catch (log the class name only). In `Main.kt` pass `iconFile = AppIcon.extractToTemp()`.
- [ ] **Step 5: Exe icon.** `app/script/app.rc` = `1 ICON "..\\src\\main\\resources\\icons\\app.ico"`. In `build-native.bat`, after `vcvars64` succeeds, run `rc /nologo /fo "%~dp0app\build\app.res" "%~dp0app\script\app.rc"` (create `app\build` if missing; abort on error). In `app/build.gradle.kts` add `-H:NativeLinkerOption=<absolute path of app/build/app.res>` to `buildArgs` only when that file exists (so JVM-only builds are unaffected). Add `icons/app.ico` as a resource glob in `manual/resource-config.json` (same format the existing `resource-config.json` uses; the `manual/` folder keeps `metadataCopy` from overwriting it).
- [ ] **Step 6: Run the whole app test suite** `gradle-jvm.bat :app:test`. Expected: PASS.
- [ ] **Step 7: Native build and check (no UI driving).** `build-native.bat`. Expected: success, `byte[]` heap data about 18.6 MB (+ the ico). Then: (a) the exe has an icon: with PowerShell `[System.Drawing.Icon]::ExtractAssociatedIcon("<exe>")`, save to PNG in the scratchpad and look at it; it must be the blue arrow icon, not the generic one. (b) Start the exe, wait for the window, then `SendMessage(hwnd, WM_GETICON, ICON_BIG=1, 0)` through P/Invoke and `GetClassLongPtr(GCLP_HICON)`: at least one must be non-zero; then stop only the process you started by its id. If `-H:NativeLinkerOption` does not give the exe an icon, rule on the smallest alternative (a post-build step that stamps the `.res`/icon into the exe) and record the ruling.
- [ ] **Step 8: Smoke test** `powershell -File tools\native-smoke.ps1 -Exe app\build\native\nativeCompile\downloader.exe`. Expected: `SMOKE OK`.

### Task 3: Badge label and bitmap (pure)

**Files:**
- Create: `app/src/main/kotlin/downloader/app/taskbar/BadgeLabel.kt`, `app/src/main/kotlin/downloader/app/taskbar/BadgeBitmap.kt`
- Test: `app/src/test/kotlin/downloader/app/taskbar/BadgeTest.kt`

**Interfaces:**
- Consumes: nothing.
- Produces: `object BadgeLabel { fun of(count: Int): String? }`; `object BadgeBitmap { const val SIZE = 16; fun render(label: String): IntArray }` (row-major ARGB, 16×16, non-premultiplied; `label` must be 1 digit or `9+`, otherwise `IllegalArgumentException`).

- [ ] **Step 1: Write the failing tests** in `BadgeTest`:
  - `label is null for zero and negative counts`; `label is the number from 1 to 9`; `label is 9+ from 10 up, including Int.MAX_VALUE`.
  - `bitmap has size 256 and transparent corners` (pixels (0,0), (15,0), (0,15), (15,15) have alpha 0).
  - `bitmap draws a red disc with white glyph pixels` (the pixel at (1,8) or the nearest on the left edge inside the disc is opaque red, for every label at least 8 pixels are opaque white, none of the non-white opaque pixels is white-ish).
  - `different labels give different bitmaps` (all of 1..9 and `9+` pairwise distinct).
  - `glyph pixels stay inside the disc` (every opaque pixel is within distance 8 of the centre (7.5, 7.5)).
  - `render rejects labels outside the domain` ("", "10", "a", "+").
- [ ] **Step 2: Run** `gradle-jvm.bat :app:test --tests "downloader.app.taskbar.BadgeTest"`. Expected: FAIL to compile.
- [ ] **Step 3: Implement** `BadgeLabel.of` (≤0 → null, 1..9 → digit, ≥10 → `"9+"`) and `BadgeBitmap.render`: red disc RGB(220,38,38) of radius 8 centred at (7.5, 7.5) with one-pixel soft edge allowed; glyphs from a 5-wide × 7-high pixel font for `0-9` and `+` (a `+` is a 5×5 cross), white, centred horizontally and vertically, one blank column between glyphs.
- [ ] **Step 4: Run the tests.** Expected: PASS.

### Task 4: Running-download count and the badge controller

**Files:**
- Create: `app/src/main/kotlin/downloader/app/taskbar/BadgeController.kt`
- Modify: `app/src/main/kotlin/downloader/app/AppModel.kt`
- Test: `app/src/test/kotlin/downloader/app/AppModelTest.kt` (add), `app/src/test/kotlin/downloader/app/taskbar/BadgeControllerTest.kt`

**Interfaces:**
- Consumes: `BadgeLabel.of` (Task 3); `AppModel.rows`.
- Produces: `AppModel.activeCount: StateFlow<Int>` (rows with status `Probing` or `Downloading`); `interface BadgeSink { fun show(label: String?) }` (null = remove the badge; may throw); `class BadgeController(counts: Flow<Int>, sink: BadgeSink, scope: CoroutineScope, log: (String) -> Unit)` with `fun start(): Job`.

- [ ] **Step 1: Write the failing tests.** In `AppModelTest` (same fake-server setup its existing tests use): `activeCount is 0 with no downloads`; `activeCount is 1 while a slow download runs and 0 after it is paused`; `activeCount returns to 0 when the download completes`. In `BadgeControllerTest` with a recording fake sink and a `MutableStateFlow<Int>`: `shows the label for a count and null for zero`; `equal consecutive labels reach the sink once` (counts 10, 11, 12 → one `9+`); `a quick 0 to 3 to 0 ends with null as the last call`; `a sink that throws is logged once and not called again, the controller keeps collecting without crashing`; `cancelling the scope stops the controller`.
- [ ] **Step 2: Run** the two test classes. Expected: FAIL to compile.
- [ ] **Step 3: Implement** `AppModel.activeCount` as `rows.map { r -> r.count { it.status == Probing || it.status == Downloading } }.stateIn(scope, SharingStarted.Eagerly, 0)`. Implement `BadgeController`: collect `counts.map(BadgeLabel::of).distinctUntilChanged()`, call `sink.show(label)`; on the first exception call `log(exception class name)` once and stop calling the sink (keep consuming or finish quietly, never rethrow).
- [ ] **Step 4: Run both test classes and `gradle-jvm.bat :app:test`.** Expected: PASS.

### Task 5: Windows taskbar overlay (FFM) and wiring

**Files:**
- Create: `app/src/main/kotlin/downloader/app/taskbar/WindowsTaskbarBadge.kt`, `app/src/main/resources/META-INF/native-image/manual/reachability-metadata.json` (if the native build needs hand-written foreign downcall entries)
- Modify: `app/src/main/kotlin/Main.kt`, `app/src/main/kotlin/downloader/app/taskbar/BadgeBitmap.kt` (only if a helper is needed)
- Test: `app/src/test/kotlin/downloader/app/taskbar/WindowsTaskbarBadgeTest.kt`

**Interfaces:**
- Consumes: `BadgeSink`, `BadgeController`, `BadgeBitmap.render`, `AppModel.activeCount`.
- Produces: `fun findOwnWindow(next: (previous: Long) -> Long, pidOf: (Long) -> Int, ownPid: Int): Long?` (walks the windows titled "Downloader" with `next(0)`, `next(prev)`, … until `pidOf(hwnd) == ownPid`; null when none or when `next` returns 0; at most 64 steps); `fun toBgra(argb: IntArray): ByteArray` (ARGB ints to BGRA bytes, 4 bytes per pixel, alpha kept); `class WindowsTaskbarBadge(...) : BadgeSink, AutoCloseable` that does all COM work on ONE dedicated thread and waits (poll every 200 ms, up to 10 s) for the window before the first `show`.

- [ ] **Step 1: Write the failing tests** (pure parts only): `findOwnWindow skips a foreign window with the same title` (fake windows [Explorer pid 5, ours pid 9], ownPid 9 → ours); `findOwnWindow returns null when only foreign windows exist or there are none`; `findOwnWindow gives up after 64 steps on a cycling next`; `toBgra swaps red and blue and keeps alpha`.
- [ ] **Step 2: Run** `gradle-jvm.bat :app:test --tests "downloader.app.taskbar.WindowsTaskbarBadgeTest"`. Expected: FAIL to compile.
- [ ] **Step 3: Implement the pure functions**, run the tests. Expected: PASS.
- [ ] **Step 4: Implement `WindowsTaskbarBadge`** with `java.lang.foreign` (`Linker.nativeLinker()`, `SymbolLookup.libraryLookup("user32"/"gdi32"/"ole32", arena)`). Calls: `CoInitializeEx(NULL, COINIT_APARTMENTTHREADED)` on the dedicated thread; `CoCreateInstance` with CLSID_TaskbarList `{56FDF344-FD6D-11d0-958A-006097C9A090}` and IID_ITaskbarList3 `{EA1AFB91-9E28-4B86-90E9-9E9F8A5EEFAF}` (CLSCTX_INPROC_SERVER); `HrInit` is vtable slot 3 and `SetOverlayIcon(HWND, HICON, LPCWSTR)` is slot 18; window by `FindWindowExW(NULL, prev, NULL, L"Downloader")` + `GetWindowThreadProcessId` through `findOwnWindow` with `ProcessHandle.current().pid()`; icon from `BadgeBitmap.render` → `toBgra` → `CreateBitmap(16,16,1,32,bits)` colour + `CreateBitmap(16,16,1,1,NULL)` mask → `CreateIconIndirect`; `show(null)` calls `SetOverlayIcon(hwnd, NULL, NULL)`; `DestroyIcon` the previous icon after a replacement; description text = the label. Every HRESULT is checked: a failure throws `IllegalStateException("HRESULT 0x...")` so the controller logs it once. `close()` removes the overlay and ends the thread.
- [ ] **Step 5: Wire in `Main.kt`**: before `App.start`, create `WindowsTaskbarBadge`, build `BadgeController(model.activeCount, badge, scope, log)` and `start()`; in the `onClose` finally block (before `exitProcess`) close the badge. Do not touch the UI thread.
- [ ] **Step 6: Spike on the native exe first, before relying on the wiring** (no UI driving): temporarily make `Main.kt` call `badge.show("3")` once after the window exists, then `show(null)` after 5 s, logging each HRESULT as a number. `build-native.bat`; start the exe; read `%APPDATA%\downloader\logs\downloader.0.log`: both calls must report HRESULT 0. If native-image fails or the call throws because foreign downcalls are not registered, add the downcall descriptors to `manual/reachability-metadata.json` (new-format `foreign.downcalls` entries for every distinct function descriptor used), rebuild, and repeat; if FFM cannot be made to work on the exe, stop and tell the user (fallback agreed in the spec: a small C DLL over JNI). Then remove the temporary calls.
- [ ] **Step 7: Run `gradle-jvm.bat test`** (all suites). Expected: 0 failures. Then rebuild native, run the smoke test (`SMOKE OK`), and start the exe once more to confirm the log has no badge failure line while idle.
- [ ] **Step 8: Ask the user to look at the real taskbar.** Tell them first, then, with their go-ahead, start `tools/server.js` on port 8099 with a slow rate and add a download through `POST /add` on the bridge (HTTP only, no clicks): the user should see `1` on the taskbar icon, then no badge after the download completes or is removed. Stop only the processes you started, by id.

### Task 6: Docs and final verification

**Files:**
- Modify: `CLAUDE.md`

- [ ] **Step 1: Update `CLAUDE.md`**: Layout line for `app/` (icon, taskbar badge), a short "Icon and taskbar badge" section (how the icon is generated and committed, `app.rc` → `app.res` in `build-native.bat`, the linker option, the exact FFM/COM facts that were learned, the "9+" rule, the foreign metadata file if one was needed, what was and was not checked on the real taskbar), and the extension icons line. Keep verified facts apart from unchecked ones.
- [ ] **Step 2: Full run.** `gradle-jvm.bat test` (expected 0 failures), `build-native.bat`, smoke test `SMOKE OK`, extension `npm run build`.
- [ ] **Step 3: Do not commit.** Tell the user what changed and what was not checked, and wait for "ok commit".
