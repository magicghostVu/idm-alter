# Per-download speed limit (short design)

Approved by the user in conversation on 2026-12-09.

## Intent
Let the user cap the speed of a single download (so one big file does not eat the whole connection). The user dropped the
queue and the "max concurrent downloads" idea for now: only a per-download limit.

## Goals
- A download can have a speed limit in bytes/second; `null` means unlimited (default).
- The limit covers the whole download (all its connections together), not each connection.
- It can be set when adding and changed while the download runs, without pause/resume.
- It survives an app restart (stored in the meta).

## Non-goals
- No global limit, no queue, no `Queued` status, no cap on concurrent downloads.
- No per-row editing in the UI yet (the engine supports it; the UI control comes later because the right-click menu does
  not work and a row control needs its own design).

## Approaches
1. **Token bucket in `DownloadTask.fetch()` read loop (chosen).** One limiter per task, shared by its workers; a worker
   asks for `n` bytes before writing and `delay`s when over budget. Precise, cancellable (pause/cancel stay instant),
   needs no extra threads.
2. Shrinking the read buffer / TCP window: imprecise, depends on the OS and the server. Rejected.
3. One global limiter in `DownloadManager`: not what the user wants (per-download). Rejected.

## Design
- `DownloadMeta.speedLimit: Long? = null` (default keeps old meta files readable; no schema bump needed).
- A small `SpeedLimiter` class in the engine: `@Volatile var bytesPerSec: Long?`, `suspend fun acquire(n: Int)`.
  Reads the current value on every call, so changes apply live. Small burst (about a quarter of a second of budget).
- Read size is capped by the limit so that very low limits still make steady progress and never trip the 30 s stall timeout.
- `DownloadManager.add(..., speedLimit: Long? = null)` and `setSpeedLimit(id, bps: Long?)` (updates the live limiter and
  persists the meta). Validation: positive, at least 1 KiB/s, otherwise `IllegalArgumentException` with a readable message.
- UI: a "Giới hạn tốc độ (KB/s)" field in `AddDialog`, empty = unlimited. Headless: `--limit <KB/s>`.
- Tests (engine, `FakeServer`, no server throttle): measured speed stays near the limit; changing the limit mid-download
  takes effect; pause/resume while limited; low limit does not stall; hash of the file still matches; limit stored and
  restored from meta.

## Constraints
- `fetch()` is the hot path, so the native exe must be rebuilt and smoke-tested with `--limit` after the change.

## Left to the builder
- Exact burst size, minimum read size, and tolerance values in the tests.
- Wording of the UI field and the validation messages (Vietnamese UI text consistent with the existing dialog).
