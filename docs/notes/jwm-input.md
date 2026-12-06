# JWM text input check (plan Task 2, spec §7 risk 1)

Date: 2026-12-06. Checked by the user by hand on the native exe (`downloader.exe --input-check`, a temporary Material
`TextField` with an echo line; the temporary code has been removed again).

| Case | Native exe | JVM (`:app:run`) |
|---|---|---|
| Typing ASCII | pass | not checked |
| Paste (Ctrl+V) of a URL copied from a browser | reported as pass ("gõ chữ đã ok") | used for the URL in the Task 14 walkthrough, downloads started fine |
| Vietnamese IME (`đường dẫn tải về`) | reported as pass | not checked |
| Ctrl+A, Backspace | reported as pass | not checked |

Caveat: the user's report was the single sentence "gõ chữ đã ok" (typing is ok), not an itemised list. Paste and the
Vietnamese IME are taken as passing under that sentence; the manual verification in Task 14 pastes a URL and types a
Vietnamese label again, so a gap would show up there.
