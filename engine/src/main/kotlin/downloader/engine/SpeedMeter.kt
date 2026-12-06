package downloader.engine

/** Bytes per second over a sliding window of [windowMs]; reports total-in-window / window length. */
class SpeedMeter(val windowMs: Long = 3000, val now: () -> Long = System::currentTimeMillis) {
    private val times = ArrayDeque<Long>()
    private val sizes = ArrayDeque<Long>()

    @Synchronized
    fun add(bytes: Long) {
        times.addLast(now())
        sizes.addLast(bytes)
        trim()
    }

    @Synchronized
    fun bytesPerSec(): Long {
        trim()
        return sizes.sum() * 1000 / windowMs
    }

    private fun trim() {
        val limit = now() - windowMs
        while (times.isNotEmpty() && times.first() <= limit) {
            times.removeFirst()
            sizes.removeFirst()
        }
    }
}
