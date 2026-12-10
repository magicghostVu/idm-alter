# Default Download Location Setting Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A "Cài đặt" screen that sets and persists the default download folder; the Add dialog and browser (bridge) downloads use it, read at each add.

**Architecture:** `Settings` + `SettingsStore` (JSON file, atomic write) live in the `engine` module (only `engine` has the `plugin.serialization`; `app` does not, and `AppLog`/`MetaStore` already set the precedent for app-level infra there). `AppModel` owns a `StateFlow<Settings>` and validates input; `ManagerAddSink` takes a folder provider; a new `SettingsDialog` overlay in the style of `AddDialog`.

**Tech Stack:** Kotlin 2.3.21, kotlinx-serialization-json 1.5.0, Compose Desktop 1.13 on JWM, JUnit 5 (`kotlin.test` in `AppModelTest`, plain JUnit in the bridge tests).

**Spec:** `docs/superpowers/specs/2026-12-10-default-download-location-design.md`

## Global Constraints

- Commit only when the user says so explicitly ("ok commit"); never push. This overrides any commit step a template would add: the last task ends by asking the user. Commit trailer: `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.
- Run Gradle only through `gradle-jvm.bat` (from PowerShell): `gradle-jvm.bat :engine:test`, `gradle-jvm.bat :app:test`, `gradle-jvm.bat test`.
- Settings file: `%APPDATA%\downloader\settings.json` (fallback `~/.downloader/settings.json`), sibling of `downloads`. Default folder: `%USERPROFILE%\Downloads`, else `user.home`.
- Error messages from `AppModel` are English (like the existing ones); UI labels are Vietnamese.
- No folder-picker button, no change to existing downloads, headless mode untouched.
- Tests must never touch the real `%APPDATA%`: always a `@TempDir` store. Manual UI checks use ports 8099/8100 and capture only the app window; after the real-window check, restore the user's real `%APPDATA%\downloader\settings.json` to what it was (delete it if it did not exist before).

## Review Focus

- A hand-edited or corrupt `settings.json` (garbage, empty `downloadDir`, relative path) must give the default folder, not a crash or a relative save path. (Task 1)
- A folder with spaces and non-ASCII characters (`D:\Tải về\my files`) must survive save and reload. (Task 1)
- Pasting from Explorer "Copy as path" gives `"C:\x"` with quotes, possibly with spaces around it: strip them. (Task 2)
- A path that is an existing file, or sits under a file, must be rejected and nothing saved. (Task 2)
- If saving the settings file fails, the in-memory setting must stay unchanged and an error returned. (Task 2)
- The saved folder may become unusable later (path now under a file): the browser add must be Rejected (so Chrome keeps its download), not crash the bridge. (Task 3)

---

### Task 1: `Settings` and `SettingsStore` (engine)

**Files:**
- Create: `engine/src/main/kotlin/downloader/engine/Settings.kt`
- Test: `engine/src/test/kotlin/downloader/engine/SettingsStoreTest.kt`

**Interfaces:**
- Produces:
  - `@Serializable data class Settings(val downloadDir: String = SettingsStore.defaultDownloadDir())`
  - `class SettingsStore(private val file: Path)` with `fun load(): Settings` (never throws) and `fun save(settings: Settings)` (writes temp file + atomic move like `MetaStore.save`; `IOException` propagates).
  - `SettingsStore.Companion`: `fun defaultFile(): Path`, `fun defaultDownloadDir(): String`.

- [ ] **Step 1: Write the failing tests** in `SettingsStoreTest` (JUnit 5, `@TempDir dir: Path`; `store = SettingsStore(dir.resolve("settings.json"))`):
  - `missing file loads the default folder`: `assertEquals(SettingsStore.defaultDownloadDir(), store.load().downloadDir)`.
  - `save then load round-trips a path with spaces and non-ASCII characters`: save `Settings(dir.resolve("Tải về").resolve("my files").toString())`, a new `SettingsStore` on the same file loads an equal value; also assert no `settings.json.tmp` is left.
  - `corrupt file, blank dir and relative dir all load the default`: write `"not json {"`, then `{"downloadDir":""}`, then `{"downloadDir":"relative\\x"}`, then `{}`; each `load()` equals the default. (`{}` must not throw: the field has a default.)
  - `unknown keys in the file are ignored`: `{"downloadDir":"<abs temp path>","future":1}` loads the path.
  - `save creates the parent directory`: store on `dir.resolve("a").resolve("settings.json")` saves and the file exists.

- [ ] **Step 2: Run to verify it fails**
  Run: `gradle-jvm.bat :engine:test --tests "downloader.engine.SettingsStoreTest"`
  Expected: compile error (`SettingsStore`, `Settings` not defined).

- [ ] **Step 3: Implement** `Settings.kt`. Same `Json` options as `MetaStore` (`ignoreUnknownKeys`, `encodeDefaults`, `prettyPrint`). `load()` catches any `Exception` (log one warning with `Logger.getLogger("downloader.engine.SettingsStore")`, class name only, like `MetaStore`) and also falls back to the default when `downloadDir` is blank, is not a valid path (`InvalidPathException`) or is not absolute. `defaultDownloadDir()`: `USERPROFILE` + `\Downloads` when the variable is set and non-blank, else `System.getProperty("user.home")` (the logic now in `Main.kt:34`). `defaultFile()`: same pattern as `DownloadManager.defaultDataDir()` with `settings.json`.

- [ ] **Step 4: Run to verify it passes**
  Run: `gradle-jvm.bat :engine:test --tests "downloader.engine.SettingsStoreTest"`
  Expected: 5 tests, 0 failures.

---

### Task 2: `AppModel.settings` and `setDownloadDir`

**Files:**
- Modify: `app/src/main/kotlin/downloader/app/AppModel.kt:91` (constructor, new members)
- Modify: `app/src/test/kotlin/downloader/app/AppModelTest.kt:95` (the one existing `AppModel(manager, scope)` call)
- Test: `app/src/test/kotlin/downloader/app/AppModelTest.kt` (new tests in `AppModelTest`)

**Interfaces:**
- Consumes: `Settings`, `SettingsStore` from Task 1.
- Produces:
  - `class AppModel(private val manager: DownloadManager, scope: CoroutineScope, private val settingsStore: SettingsStore)` (third parameter required, no default, so a test can never fall back to the real `%APPDATA%`).
  - `val settings: StateFlow<Settings>`, initial value `settingsStore.load()`.
  - `fun setDownloadDir(text: String): String?`: error message, or `null` when saved.

- [ ] **Step 1: Write the failing tests** in `AppModelTest` (reuse its existing helper for building a model if one exists, passing `SettingsStore(tempDir.resolve("settings.json"))`):
  - `setDownloadDir saves a valid folder, creates it and persists`: input `dir.resolve("new").resolve("sub").toString()` → returns `null`, `model.settings.value.downloadDir` equals it, the folder exists, and a new `SettingsStore` on the same file loads it.
  - `setDownloadDir strips Explorer quotes and surrounding spaces`: `"  \"" + path + "\"  "` stores `path`.
  - `blank resets to the default folder`: after setting a custom folder, `setDownloadDir("   ")` → `null` and `settings.value.downloadDir == SettingsStore.defaultDownloadDir()`. (The default folder may not exist in CI: it is created by the same validation, which is fine.)
  - `a relative path is rejected and nothing is saved`: `setDownloadDir("relative\\x")` returns `"Enter an absolute path, for example C:\\Downloads"`; settings value and file unchanged.
  - `an invalid path is rejected`: `setDownloadDir("C:\\a|b")` returns `"The folder path is not valid"`.
  - `a path that is an existing file, or under one, is rejected`: create `file.txt`; both `file.txt` and `file.txt\\sub` return `"Cannot create or write to this folder"`; settings unchanged.
  - `a failing save keeps the old setting and returns an error`: build the store on `blocker.resolve("settings.json")` where `blocker` is a regular file (so `save` throws `IOException`); `setDownloadDir(<valid temp folder>)` returns `"Cannot save the settings"` and `settings.value` equals the value from before.

- [ ] **Step 2: Run to verify it fails**
  Run: `gradle-jvm.bat :app:test --tests "downloader.app.AppModelTest"`
  Expected: compile errors (new constructor parameter, `settings`, `setDownloadDir`).

- [ ] **Step 3: Implement** in `AppModel`. `setDownloadDir`: trim, then remove one pair of surrounding `"`, trim again; blank → `SettingsStore.defaultDownloadDir()`. `Path.of` failing → `"The folder path is not valid"`; `!isAbsolute` → `"Enter an absolute path, for example C:\\Downloads"`; `Files.createDirectories` failing (any `IOException`) or a probe write failing (`Files.createTempFile(dir, ".downloader-check", null)` then delete; `IOException`) → `"Cannot create or write to this folder"` (use the probe, not `Files.isWritable`, which ignores Windows ACLs on folders); `settingsStore.save` throwing `IOException` → `"Cannot save the settings"` without touching the `MutableStateFlow`. On success set the flow value and return `null`. Update the existing test call at `AppModelTest.kt:95` to pass a temp store.

- [ ] **Step 4: Run to verify it passes**
  Run: `gradle-jvm.bat :app:test --tests "downloader.app.AppModelTest"`
  Expected: all `AppModelTest` tests pass (the earlier ones + 7 new). `Main.kt` does not compile yet (fixed in Task 3); that does not affect `:app:test` only if Task 3 is done first, so if `:app:test` fails to compile `Main.kt`, do Task 3's `Main.kt` edit now.

---

### Task 3: `ManagerAddSink` folder provider and `Main.kt` wiring

**Files:**
- Modify: `app/src/main/kotlin/downloader/app/bridge/ManagerAddSink.kt:18-25`
- Modify: `app/src/main/kotlin/Main.kt:29-50`
- Test: `app/src/test/kotlin/downloader/app/bridge/ManagerAddSinkTest.kt`

**Interfaces:**
- Consumes: `AppModel.settings` (Task 2).
- Produces: `class ManagerAddSink(manager: DownloadManager, destDir: () -> Path, probeWaitMs: Long = 2000)`.

- [ ] **Step 1: Write the failing tests** and update the 4 existing constructions `ManagerAddSink(m, dest)` to `ManagerAddSink(m, { dest })` (and the `probeWaitMs = 300` one):
  - `the folder is read at each add, so a changed setting applies at once`: a mutable `var current = destA`; sink `ManagerAddSink(m, { current })`; add the same served link, switch `current = destB`, add again; `m.destPath(id1)!!.parent == destA` and `m.destPath(id2)!!.parent == destB` (use `DownloadManager.destPath(id): Path?`).
  - `a saved folder that has become unusable gives Rejected, not an exception`: provider returns `file.resolve("sub")` where `file` is a regular temp file; `add` returns `AddResult.Rejected` and `m.downloads.value` is empty. Also a provider that throws `InvalidPathException` (`{ Path.of("C:\\a|b") }` evaluated inside the lambda) gives `Rejected`.

- [ ] **Step 2: Run to verify it fails**
  Run: `gradle-jvm.bat :app:test --tests "downloader.app.bridge.ManagerAddSinkTest"`
  Expected: compile error (parameter type mismatch).

- [ ] **Step 3: Implement.** Change the parameter to `private val destDir: () -> Path` and call `destDir()` inside the existing `try` in `add`, so the existing `catch (e: IllegalArgumentException)` (which covers `InvalidPathException` and the manager's "Cannot use the save folder") returns `Rejected`. Update the class KDoc ("default folder" → "the current default folder"). In `Main.kt`: build `val settingsStore = SettingsStore(SettingsStore.defaultFile())`, `AppModel(manager, scope, settingsStore)`, delete the `defaultDir` line, `ManagerAddSink(manager) { Path.of(model.settings.value.downloadDir) }`, and call `MainScreen(model, scope)` (the signature change is Task 4; do both edits in the same sitting so `:app` compiles).

- [ ] **Step 4: Run to verify it passes**
  Run: `gradle-jvm.bat :app:test`
  Expected: all app tests pass, including the 6 `ManagerAddSinkTest` tests.

---

### Task 4: Settings screen and Add dialog default (UI)

**Files:**
- Create: `app/src/main/kotlin/downloader/app/ui/SettingsDialog.kt`
- Modify: `app/src/main/kotlin/downloader/app/ui/MainScreen.kt:36-59` (drop the `defaultDir` parameter, add button and dialog)
- Modify: `app/src/main/kotlin/downloader/app/ui/AddDialog.kt:40-42` (initial `dir`)

**Interfaces:**
- Consumes: `AppModel.settings`, `AppModel.setDownloadDir` (Task 2).
- Produces: `@Composable fun SettingsDialog(model: AppModel, onClose: () -> Unit)`; `MainScreen(model: AppModel, scope: CoroutineScope)`; `AddDialog(model: AppModel, onClose: () -> Unit)`.

- [ ] **Step 1: Implement** (Compose UI has no unit test in this repo; it is verified in Task 5). `SettingsDialog`: same scrim `Box` + `Card(width 620.dp)` as `AddDialog`; title "Cài đặt"; one `TextField` labeled "Thư mục tải về mặc định (để trống = Downloads)" initialised from `model.settings.value.downloadDir`; red error `Text` from `model.setDownloadDir(...)`; buttons "Đóng" (`OutlinedButton`) and "Lưu" (`Button`: on `null` result call `onClose()`, else show the message). `MainScreen`: an `OutlinedButton { Text("Cài đặt") }` before "Thêm" in `TopAppBar.actions`, state `showSettings`, `if (showSettings) SettingsDialog(model) { showSettings = false }`. `AddDialog`: `var dir by remember { mutableStateOf(model.settings.value.downloadDir) }`.

- [ ] **Step 2: Compile and run everything**
  Run: `gradle-jvm.bat test`
  Expected: BUILD SUCCESSFUL; engine 127 tests (122 + 5), app tests all green, 0 failures (only the known `TextField` deprecation warnings).

---

### Task 5: Docs, native build and real-window check

**Files:**
- Modify: `CLAUDE.md` (Layout: `engine/` line mentions `Settings`/`SettingsStore`; `app/` line mentions the Cài đặt screen; note that the sink reads the folder at each add)
- Modify: `docs/superpowers/specs/2026-12-10-default-download-location-design.md` (one line: `Settings`/`SettingsStore` are in `engine`, with the reason above; the probe-write check)

- [ ] **Step 1: Update `CLAUDE.md` and the spec** as listed.

- [ ] **Step 2: Native build and smoke test.** Run `D:\project_dev\idm-alter\build-native.bat` (full path, via `Start-Process`, log to the scratchpad), then `powershell -File tools\native-smoke.ps1 -Exe app\build\native\nativeCompile\downloader.exe`. Expected: `SMOKE OK`; exe size about 88.8 MB (a large jump means resources leaked in: read the "Image details" block). No native-config change is expected (the serializer is compiler-generated like `DownloadMeta`'s); if the exe crashes on `settings.json`, re-record the config with the agent.

- [ ] **Step 3: Real-window check on the native exe** (window-only captures, driver `ui.ps1` in the scratchpad). First note whether the real `%APPDATA%\downloader\settings.json` exists. Then: open "Cài đặt", type a folder with a space under a temp dir, Lưu; open "Thêm" and confirm the folder field shows it; type `relative` and confirm the red error and that the dialog stays; close the app with X, restart, reopen "Cài đặt" and confirm the folder persisted; add a link from `tools/server.js` (port 8099) through the bridge with `Invoke-WebRequest` to `http://127.0.0.1:49321/add` using the contract in `docs/notes/browser-integration.md` (read it for the exact request) and confirm the file lands in the chosen folder; set the folder to blank and confirm it shows `...\Downloads`. Restore the user's `settings.json` (delete it if it did not exist before). Expected: all of the above, 0 exceptions in `%APPDATA%\downloader\logs`.

- [ ] **Step 4: Report to the user, do not commit.** Summarize results and ask for "ok commit". The commit (after the user says so) is one commit with the code, tests, spec, plan and `CLAUDE.md`, message `feat: default download location setting (Cài đặt screen, used by Add dialog and browser downloads)`.
