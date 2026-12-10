# Confirm exit while downloads are running (short design)

## Intent
Pressing X today pauses every download and exits at once. A user who closes the window by habit stops their downloads without noticing. Ask first when something is downloading.

## Goals
- X with at least one download running (status Probing or Downloading, the same set as `AppModel.activeCount`) shows an in-window overlay: "Đang tải N file. Thoát sẽ tạm dừng chúng; mở lại app rồi bấm Tiếp tục để tải tiếp." with buttons "Ở lại" and "Thoát".
- "Thoát" runs the existing exit path (stop bridge, close badge, `manager.shutdown()` which pauses and flushes meta, log, `exitProcess(0)`). "Ở lại" closes the overlay.
- X with nothing running exits at once, as today.

## Non-goals
Esc/Enter keys, a "don't ask again" setting, handling Windows shutdown or session end, auto-resume on the next start (unfinished downloads still load as Paused).

## Approaches
1. **State in `AppModel`, overlay in `MainScreen` (chosen).** `AppModel.requestClose()` decides (true = exit now, false = ask) and `closeConfirmation` is the flag the screen shows. The decision is plain logic, so it is unit-tested on the JVM; the overlay follows the pattern of `AddDialog` and `SettingsDialog`.
2. A native message box through Win32 FFM: needs new downcalls, a native-image registration and a blocking call on JWM's thread; the in-window overlay is how the rest of the app does dialogs.
3. Do the check inside `Main.kt` only: untestable without the window and duplicates what `AppModel` already knows.

## Design
- `AppModel.requestClose(): Boolean`: if `activeCount.value == 0` return true; otherwise set the asked flag and return false.
- `AppModel.cancelClose()` clears the flag.
- `AppModel.closeConfirmation: StateFlow<Boolean>` = asked flag AND `activeCount > 0`, so the overlay disappears by itself if the last download finishes while it is open.
- `Main.kt`: the exit sequence becomes a local `exitApp()`; `onClose = { if (model.requestClose()) exitApp() }`; `MainScreen(model, scope, onExit = ::exitApp)`.
- `ConfirmExitDialog(count, onStay, onExit)` in `ui/`, scrim and card as in `SettingsDialog`.

## Left to the builder
Exact copy of the text (Vietnamese, as above), spacing.
