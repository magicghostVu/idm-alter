package downloader.engine

import kotlinx.coroutines.delay

/** Smallest speed limit that can be set, in bytes per second (1 KB/s). */
const val MIN_SPEED_LIMIT: Long = 1024L

/** `null` means unlimited. */
fun requireValidSpeedLimit(bps: Long?) {
    require(bps == null || bps >= MIN_SPEED_LIMIT) { "Speed limit must be at least 1 KB/s" }
}

/**
 * Caps the throughput of everything that calls [acquire] (all workers of one download share one instance).
 * A virtual clock tracks when the bytes handed out so far are "paid for"; a caller that is ahead of it sleeps.
 *
 * Changing [bytesPerSec] (to another value or to null) takes effect within one sleep slice: callers that are waiting
 * on a reservation made at the old limit stop waiting, and debt reserved at the old limit is not charged to the new one.
 */
class SpeedLimiter(initial: Long? = null, private val nanoTime: () -> Long = System::nanoTime) {
    @Volatile private var rate: Long? = initial

    private var next = 0L // guarded by this: virtual time at which the bytes acquired so far are paid for

    var bytesPerSec: Long?
        get() = rate
        set(value) {
            synchronized(this) {
                rate = value
                // debt reserved at the old limit must not carry over to the new one (also across an unlimited phase)
                next = minOf(next, nanoTime() + BURST_NANOS)
            }
        }

    /** Largest single read that keeps pacing smooth: about 125 ms of budget, never more than [bufferSize] nor less than 128. */
    fun maxChunk(bufferSize: Int): Int {
        val r = rate ?: return bufferSize
        return (r / 8).coerceIn(128L, bufferSize.toLong()).toInt()
    }

    /** Suspends until [n] more bytes fit in the budget. Returns at once when there is no limit. */
    suspend fun acquire(n: Int) {
        val r = rate ?: return
        val until = synchronized(this) {
            val now = nanoTime()
            // idle time earns credit, up to BURST_NANOS
            next = maxOf(next, now - BURST_NANOS) + n.toLong() * 1_000_000_000L / r
            next
        }
        while (true) {
            if (rate != r) return // the limit changed: this reservation was made at a limit that no longer applies
            val remaining = until - nanoTime()
            if (remaining <= 0) return
            delay((remaining / 1_000_000L).coerceIn(1L, SLICE_MS))
        }
    }

    private companion object {
        const val BURST_NANOS = 250_000_000L
        const val SLICE_MS = 200L
    }
}
