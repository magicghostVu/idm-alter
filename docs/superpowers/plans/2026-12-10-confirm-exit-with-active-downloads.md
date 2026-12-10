# Confirm exit while downloads are running Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans (inline). Steps use checkbox syntax.

**Goal:** X on the window asks before exiting when at least one download is running.

**Architecture:** `AppModel` decides (`requestClose`) and exposes the overlay flag (`closeConfirmation`); `MainScreen` shows `ConfirmExitDialog`; `Main.kt` turns its exit sequence into `exitApp()`.

**Tech Stack:** Kotlin, Compose on JWM, JUnit 5 (`gradle-jvm.bat :app:test`).

**Spec:** `docs/superpowers/specs/2026-12-10-confirm-exit-with-active-downloads-design.md`

## Global Constraints
- Reply and UI text in Vietnamese; the existing exit path stays as it is (`bridge.stop(); badge.close(); runBlocking { manager.shutdown() }`, then log, `AppLog.shutdown()`, `exitProcess(0)`).
- Compose is touched only on JWM's thread; `AppModel` state flows are safe from any thread.
- Gradle only through `gradle-jvm.bat`. Do not run the app without telling the owner first.

## Review Focus
- The last running download finishes while the overlay is open: the overlay must disappear by itself (test in Task 1).
- X pressed twice: the second press must not exit and must keep the overlay (test in Task 1).
- Nothing is running (all Paused, Completed or Failed): exit at once (test in Task 1).

### Task 1: Close decision in `AppModel`

**Files:**
- Modify: `app/src/main/kotlin/downloader/app/AppModel.kt` (after `activeCount`)
- Test: `app/src/test/kotlin/downloader/app/AppModelTest.kt` (append, same helpers `withEnv`, `withHeldServer`, `form`)

**Interfaces:**
- Produces: `fun requestClose(): Boolean`, `fun cancelClose()`, `val closeConfirmation: StateFlow<Boolean>`.

- [ ] **Step 1: Write the failing tests** (names and assertions):
  - `requestClose exits at once when nothing is running`: no downloads; `assertTrue(e.model.requestClose())`; `assertFalse(e.model.closeConfirmation.value)`.
  - `requestClose asks while a download runs, twice in a row, and cancelClose clears it`: add a download via `withHeldServer`, wait `activeCount == 1`; `assertFalse(requestClose())`; wait `closeConfirmation.first { it }`; `assertFalse(requestClose())` again and `closeConfirmation.value` still true; `cancelClose()`; `closeConfirmation.value` false.
  - `the confirmation goes away by itself when the last running download stops`: as above until the flag is true, then `pause` the download; `withTimeout(10_000) { closeConfirmation.first { !it } }`; then `requestClose()` is true.
- [ ] **Step 2: Run** `cmd //c ".\\gradle-jvm.bat :app:test --tests downloader.app.AppModelTest"`. Expected: FAIL to compile (`requestClose` unresolved).
- [ ] **Step 3: Implement** in `AppModel`: a private `MutableStateFlow<Boolean>` asked flag; `requestClose()` returns true when `activeCount.value == 0`, else sets the flag and returns false; `cancelClose()` clears it; `closeConfirmation = combine(asked, activeCount) { a, n -> a && n > 0 }.stateIn(scope, SharingStarted.Eagerly, false)`. `requestClose` also clears a stale flag when it returns true.
- [ ] **Step 4: Run** the same command. Expected: PASS (all `AppModelTest` tests).

### Task 2: Overlay, wiring, build

**Files:**
- Create: `app/src/main/kotlin/downloader/app/ui/ConfirmExitDialog.kt`
- Modify: `app/src/main/kotlin/downloader/app/ui/MainScreen.kt`, `app/src/main/kotlin/Main.kt`, `CLAUDE.md` (one bullet in the `app/` description or "Rules": X asks when downloads run)

**Interfaces:**
- Consumes: Task 1.
- Produces: `fun ConfirmExitDialog(count: Int, onStay: () -> Unit, onExit: () -> Unit)`; `MainScreen(model, scope, onExit: () -> Unit)`.

- [ ] **Step 1:** `ConfirmExitDialog`: scrim and `Card` like `SettingsDialog`; title "Đang tải $count file"; text "Thoát sẽ tạm dừng chúng. Mở lại app rồi bấm Tiếp tục để tải tiếp."; `OutlinedButton("Ở lại")` calls `onStay`, `Button("Thoát")` calls `onExit`.
- [ ] **Step 2:** `MainScreen` takes `onExit`; collects `model.closeConfirmation` and `model.activeCount`; when true shows `ConfirmExitDialog(count, onStay = model::cancelClose, onExit = onExit)` last in the `Box`.
- [ ] **Step 3:** `Main.kt`: local `fun exitApp()` holds the current `try { ... } finally { ... }` body; `onClose = { if (model.requestClose()) exitApp() }`; `MainScreen(model, scope, ::exitApp)`.
- [ ] **Step 4: Run** `cmd //c ".\\gradle-jvm.bat test"`. Expected: all tests pass, none failing.
- [ ] **Step 5:** Build native (`build-native.bat`, about 1.5 min). Expected: exe produced. Check by eye on the exe only after telling the owner (start a slow download from `tools/server.js` on 8099, press X, see the overlay; "Ở lại" keeps the window; "Thoát" exits; X with nothing running exits at once).
