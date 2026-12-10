# Default download location setting (short design)

Approved by the user on 2026-12-10 (message "ok tiến hành").

## Intent and why
The default save folder (`%USERPROFILE%\Downloads`) is hard-coded in `Main.kt`. The user is replacing IDM with this app and wants
browser downloads (extension) and the Add dialog to land in a folder they choose, without opening the Add dialog each time.

## Goals
- A "Cài đặt" screen where the user sets the default download folder, persisted across restarts.
- The Add dialog pre-fills its "Thư mục lưu" field from the setting.
- Browser downloads (`ManagerAddSink`) use the current setting, read at each add (a change applies at once, no restart).

## Non-goals
- No folder-picker button (JWM has no folder dialog; AWT would add native-image config). Path is typed, like the Add dialog field.
- Existing downloads are not moved. No per-file-type folders. Headless mode is unchanged (`--out` is required there).
- No other settings yet; the file format just has room for them.

## Anti-goals
- A bad path must never be saved (the browser would then lose downloads: the extension drops Chrome's own download once the app says ok).
- Saving settings must not be able to crash or freeze the UI.

## Approaches
One sensible way, so no alternatives were put to the user: a small `Settings` data class + `SettingsStore` (JSON file), owned by
`AppModel` as a `StateFlow`, read through a provider by the bridge sink. Rejected: reading the setting once at startup in `Main.kt`
(needs a restart; the bridge would keep the old folder); a native folder dialog (see non-goals).

## Design
- `Settings(downloadDir: String)` lives in `engine` next to `MetaStore`/`AppLog` (only `engine` has the serialization plugin) (kotlinx.serialization, default fields so old/partial files load). `SettingsStore(file)`:
  `load()` returns defaults if the file is missing or corrupt (logged); `save()` writes temp file + atomic rename.
  File: `%APPDATA%\downloader\settings.json` (same base as `DownloadManager.defaultDataDir()`, sibling of `downloads`).
- `AppModel.settings: StateFlow<Settings>`; `AppModel.setDownloadDir(text): String?` returns an error message or null:
  blank = reset to the default folder; otherwise the path must be absolute, `createDirectories` must succeed, and the folder must
  be writable. Only a valid value is stored and saved. (Calls from the UI thread; the I/O is one small directory check and file write.)
- `ManagerAddSink(manager, destDir: () -> Path)`: the provider is called on every add. `Main.kt` passes `{ Path.of(model.settings.value.downloadDir) }`.
- UI: "Cài đặt" `OutlinedButton` next to "Thêm" in `MainScreen`; `SettingsDialog` overlay in the style of `AddDialog` (one text field,
  Lưu, Đóng, red error line). `AddDialog` takes its initial `dir` from `model.settings.value.downloadDir`.
- Default folder stays `%USERPROFILE%\Downloads`, else `user.home` (the current `Main.kt` logic, moved next to `Settings`).

## Calls made by the assistant (not by the user)
- Blank input resets to the default folder; invalid input is rejected with a message and nothing is saved.
- Settings file lives next to `downloads` in `%APPDATA%\downloader`.

## Tests
`SettingsStore` (round trip, missing file, corrupt file, atomic save), `AppModel.setDownloadDir` (valid, blank, relative, unwritable/invalid,
persisted), `ManagerAddSink` (uses the folder returned by the provider at each add, including after it changes). Then a native build,
the smoke test, and a real-window check (set the folder, restart, add through the Add dialog and through the bridge).
