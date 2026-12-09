# Downloader (IDM-like download manager)

Compose Desktop on JWM (not AWT) compiled to a native Windows exe with GraalVM. Spec and plan:
`docs/superpowers/specs/2026-12-06-download-manager-design.md`, `docs/superpowers/plans/2026-12-06-download-manager.md`.

## Layout
- `engine/`: pure Kotlin/JVM download engine (Ktor Java client, segmented `Range` download, sparse files, meta checkpoints, resume). Tests use a JDK `HttpServer` (`FakeServer`).
- `app/`: Compose UI on JWM, native-image config, headless mode (`--download <url> --out <dir> [--auth-bearer ..] [--cookie ..] [--connections N] [--result <file>]`). `club/eridani/compose/jwm/` and `androidx/` are the JWM glue copied from a template (see "Third-party sources").
- `tools/server.js`: Range test server (`node tools/server.js <file> [port] [MB/s]`, env `REQUIRE_AUTH="Bearer x"`). `tools/native-smoke.ps1 -Exe <exe>`: native smoke test.

## Daily workflow: JVM first
Develop and test on the JVM; build native only when you need it.
- `gradle-jvm.bat :engine:test` (engine), `gradle-jvm.bat test` (everything), `gradle-jvm.bat :app:run` (UI on the JVM).
- `gradle-jvm.bat` runs the Gradle wrapper on the GraalVM JDK 17 (the only JDK this project builds with). Do not use other JDKs.
- Bash tool quirk on this machine: `\\` is collapsed in heredocs, so use forward slashes or the Edit tool for Windows paths.

## Native build
- `build-native.bat` = MSVC env + Windows SDK paths (set by hand, `vcvars64` does not find the SDK on D:) + `gradlew --no-daemon :app:nativeCompile`. Output: `app/build/native/nativeCompile/downloader.exe`.
- Takes several minutes and peaks around 5 GB RAM: run `gradle-jvm.bat --stop` first and close the IDE if memory is tight.
- The 9 DLLs next to the exe (`awt.dll`, `jvm.dll`, `java.dll`, `fontmanager.dll`, ...) must ship with it; the exe does not run without them.
- `disableWindowsTerminal=true`: the exe is a Windows-subsystem program and has no console, so headless mode writes its result to the `--result` file instead of stdout.
- Check a build with `powershell -File tools\native-smoke.ps1 -Exe app\build\native\nativeCompile\downloader.exe` (64 MiB headless download, SHA-256, sparse flag, window alive 5 s).

## Native-image configuration
- Collected with the agent: `gradle-jvm.bat -Pagent :app:run`, use the app (add, pause, resume, cancel, remove), **close the window with the X button** so the agent flushes, then `gradle-jvm.bat :app:metaDataCopy` (merges into `app/src/main/resources/META-INF/native-image/`).
- If the agent run was killed, its `session-*/.lock` under `app/build/native/agent-output/run/` makes the merge fail ("agent lock files were found"): delete that session directory, then merge with `native-image-configure generate --input-dir=<run> --input-dir=<session> --output-dir=<tmp>`, copy the result over `run/`, and run `:app:metaDataCopy`.
- `-Pagent` only instruments `run`. If only env vars change, add `--rerun`.
- `META-INF/native-image/manual/reflect-config.json` holds hand-written entries the agent never records: `io.ktor.utils.io.pool.DefaultPool` field `top` (used through Unsafe field-offset lookup). It is in `manual/` so `metaDataCopy` never overwrites it.
- Pinned versions (do not bump casually): GraalVM Liberica NIK 22.3.5 (JDK 17.0.10), Gradle 8.13, Kotlin 1.8.10, Compose Desktop 1.3.1, JWM 0.4.13, graalvm buildtools 0.9.20, Ktor 2.3.0 (Java engine, HTTP/1.1 forced), kotlinx-coroutines 1.6.4, kotlinx-serialization-json 1.5.0 (works with Kotlin 1.8.10), JUnit 5.9.3.

## Rules that look odd but have reasons
- **No suspension inside `catch` (empirical).** Graal 22.3.5 failed the native build ("Frame states being merged are incompatible: mismatch in rethrowException flag") on Kotlin suspend state machines that suspend inside a `catch` block or use `try` as an expression around a suspend call. The engine keeps catch blocks suspension-free (helpers `attempt()`, `tryFetch()`, `attemptCall()` in `DownloadTask`). The rule is empirical: the cause is an inference from `FrameStateBuilder.checkCompatibleWith` in Graal `release/graal-vm/22.3`, and the related non-reducible-loop issue is oracle/graal#366. No matching issue was found. If a native build fails like this, look for a suspend call inside a `catch`.
- **Compose runs on the Swing EDT only.** JWM delivers events and frames on its own thread, but Compose Desktop 1.3.1 applies snapshot changes on the EDT (`Dispatchers.Main`). Rendering from the JWM thread deadlocked the window (thread dump: render thread held the `BroadcastFrameClock` lock and waited for the `SnapshotStateObserver` lock, the EDT held them the other way round). So `ApplicationWindow` renders with `renderOnEdt` (`invokeAndWait`) and sends input/constraints with `onEdt` (`invokeLater`). Test: `RenderDeadlockTest`. Alternative left for later: make `Dispatchers.Main` the JWM UI thread (`App.runOnUIThread`) and drop the EDT.
- **Sparse files:** the destination is allocated up front with `StandardOpenOption.SPARSE`, so a crashed or paused download costs no disk until written; `fsutil sparse queryflag` shows the flag (checked by the smoke test). Free space is checked before allocating.
- **Resume:** meta (`%APPDATA%\downloader\downloads\<id>.json`, atomic temp+rename) is checkpointed every 2 s after `force(false)`; unfinished downloads load as Paused; resume sends `If-Range` (strong ETag, else Last-Modified); a 200 while resuming wipes and restarts once. Credentials go only to the original host and are dropped after a cross-host redirect.
- **JWM input:** typing works on the native exe; results and caveats in `docs/notes/jwm-input.md`.

## Third-party sources
- `app/src/main/kotlin/club/eridani/compose/jwm/`, `app/src/main/kotlin/androidx/`, `app/script/disableTerminal.bat`, the initial `META-INF/native-image/` config and the Gradle wrapper setup come from https://github.com/esp-er/compose-graal-hello (branch `main`). Its README credits the Compose-on-JWM glue code to GitHub user `@smallshen`. That repo has no LICENSE file (checked via GitHub API on 2026-12-09), so the glue has no stated license: confirm one with the authors before distributing the exe or publishing the repo. The glue files carry no copyright header; `RenderOnEdt.kt` and the EDT rendering in `ApplicationWindow.kt` are this project's own changes.
- JWM itself is a normal dependency (`io.github.humbleui:jwm:0.4.13`, Apache-2.0): https://github.com/HumbleUI/JWM. It does not contain the glue.

## Test hygiene
- Never take full-screen screenshots while working: capture the app window only.
- Manual UI checks use `tools/server.js` on ports 8099 (no auth) and 8100 (`REQUIRE_AUTH="Bearer secret"`).
