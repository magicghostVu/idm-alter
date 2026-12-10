# App icon and taskbar badge: short design

Date: 2026-12-10. Size: small-to-medium change, two parts, done in this order.

## Intent
The user replaces IDM with this app for daily use (personal use). Today the app has no icon (window, exe, Chrome extension all show defaults), and there is no way to see from the taskbar that downloads are running. The user wants a number on the taskbar icon, like Telegram Desktop's unread count.

## Goals
1. An app icon: in the window and taskbar, in the exe file (Explorer, shortcuts, Alt-Tab), and in the Chrome extension toolbar.
2. A badge on the taskbar icon with the number of running downloads; no badge when there are none.

## Non-goals / anti-goals
- No progress bar on the taskbar (the user said no).
- No count of completed or unseen downloads, no tray icon, no notifications.
- No copy of IDM artwork or any third-party logo.
- The badge must never crash or freeze the app: if the Windows call fails, log the failure class once and run without a badge.

## Decisions
- **Count** = downloads whose status is `Probing` or `Downloading` (same rule as the "active" row in `AppModel`). Paused, Failed and Completed are not counted. 0 = overlay removed. 10 or more shows "9+".
- **Mechanism (approach A, chosen by the user):** Java 25 FFM downcalls from Kotlin to the COM interface `ITaskbarList3::SetOverlayIcon`, with GDI to build the `HICON`. Rejected: a C DLL over JNI (extra build step and an extra DLL to ship), and a title-only counter (not an icon badge). FFM is on by default in GraalVM 25 and supports Windows x64.
- **Digits** are drawn by our own 5x7 pixel font into a 16x16 ARGB bitmap (red disc, white digits), so nothing depends on AWT fonts inside the native exe.
- **Window handle:** found with `FindWindow` on the title "Downloader" (JWM does not expose the HWND) in the process that owns it; the overlay is set once the window exists.
- **Icon artwork (my call, the user can change it):** a blue rounded square with a white down arrow and a tray line, drawn by `tools/make-icon.ps1` with `System.Drawing` (no external tools), which writes `app/src/main/resources/icons/app.ico` (16, 32, 48, 256; PNG-compressed entries) and the extension PNGs (16, 48, 128). The generated files are committed so a normal build needs no generator.
- **Exe icon:** a `.rc` compiled to a `.res` with `rc.exe` (from the MSVC/Windows SDK environment `build-native.bat` already sets up) and linked into the exe with `-H:NativeLinkerOption`. Window icon: JWM `Window.setIcon(File)` (needs a real file: the icon is written to a temp file at start). Both need checking on the real native exe; if the linker option does not work, fall back to a post-build resource step and say so.
- **Native config:** FFM downcalls need reachability metadata in `META-INF/native-image`; whether the agent records it or it is written by hand is found out in the spike.

## Order and checks
1. Icon (window, exe, extension). Check: build output has the icon (read from the exe's resources), `PrintWindow` screenshot shows it, no clicks.
2. Badge. First a spike on the native exe that only calls the API (set "3", then clear) with no UI driving; then the real wiring: a pure `badgeLabel(count): String?` and a bitmap renderer are unit-tested on the JVM; the COM part is checked on the native exe by reading the overlay through an HTTP-free route (a debug log line and a `PrintWindow` of the taskbar button is not reliable, so the real taskbar is looked at by the user, who is told first).
3. Each part: tests, native build, smoke test, CLAUDE.md update; commit only when the user says so.

## Left to the builder
Exact colours and arrow geometry; COM vtable offsets and GDI call sequence; the exact `-H:` flags.
