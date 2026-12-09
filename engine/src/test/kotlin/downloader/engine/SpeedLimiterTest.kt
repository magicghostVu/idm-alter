package downloader.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SpeedLimiterTest {
    private fun elapsedMs(block: suspend CoroutineScope.() -> Unit): Long {
        val t0 = System.nanoTime()
        runBlocking { block() }
        return (System.nanoTime() - t0) / 1_000_000
    }

    @Test
    fun `unlimited never waits`() {
        val l = SpeedLimiter(null)
        val ms = elapsedMs { repeat(10) { l.acquire(10 * MIB) } }
        assertTrue(ms < 200, "took $ms ms")
        assertEquals(65536, l.maxChunk(65536))
    }

    @Test
    fun `acquiring at the limit takes about size over rate`() {
        val l = SpeedLimiter(1L * MIB)
        val ms = elapsedMs { repeat(24) { l.acquire(64 * 1024) } } // 1.5 MiB
        assertTrue(ms in 1000..2500, "took $ms ms")
    }

    @Test
    fun `concurrent callers share one budget`() {
        val l = SpeedLimiter(1L * MIB)
        val ms = elapsedMs {
            (1..4).map { async(Dispatchers.Default) { repeat(8) { l.acquire(64 * 1024) } } }.awaitAll() // 4 x 512 KiB
        }
        assertTrue(ms in 1500..3500, "took $ms ms")
    }

    @Test
    fun `maxChunk shrinks with the limit`() {
        assertTrue(SpeedLimiter(1024).maxChunk(65536) in 128..1024)
        assertEquals(65536, SpeedLimiter(100L * MIB).maxChunk(65536))
        assertTrue(SpeedLimiter(MIN_SPEED_LIMIT).maxChunk(65536) > 0)
    }

    @Test
    fun `changing the limit applies to a caller that is already waiting`() {
        val l = SpeedLimiter(64L * 1024)
        var waited = 0L
        runBlocking {
            val blocked = launch(Dispatchers.Default) {
                val t0 = System.nanoTime()
                l.acquire(512 * 1024) // 8 s at 64 KiB/s
                waited = (System.nanoTime() - t0) / 1_000_000
            }
            delay(100)
            l.bytesPerSec = null
            blocked.join()
        }
        assertTrue(waited < 600, "waited $waited ms after the limit was removed")
    }

    @Test
    fun `raising the limit releases a waiter that was waiting at the old rate`() {
        val l = SpeedLimiter(64L * 1024)
        var waited = 0L
        runBlocking {
            val blocked = launch(Dispatchers.Default) {
                val t0 = System.nanoTime()
                l.acquire(512 * 1024) // 8 s at 64 KiB/s
                waited = (System.nanoTime() - t0) / 1_000_000
            }
            delay(100)
            l.bytesPerSec = 10L * MIB
            blocked.join()
        }
        assertTrue(waited < 600, "waited $waited ms after the limit was raised")
    }

    @Test
    fun `reservations made at a very low rate do not outlive a raised limit`() {
        val l = SpeedLimiter(4096)
        var waited = 0L
        runBlocking {
            val t0 = System.nanoTime()
            val jobs = (1..4).map { launch(Dispatchers.Default) { l.acquire(65536) } } // 16, 32, 48, 64 s of debt
            delay(100)
            l.bytesPerSec = 10L * MIB
            jobs.forEach { it.join() }
            waited = (System.nanoTime() - t0) / 1_000_000
        }
        assertTrue(waited < 800, "took $waited ms")
    }

    @Test
    fun `debt from before an unlimited phase is not charged when the limit comes back`() {
        val l = SpeedLimiter(4096)
        var waited = 0L
        runBlocking {
            val blocked = launch(Dispatchers.Default) { l.acquire(65536) } // 16 s of debt
            delay(100)
            l.bytesPerSec = null
            blocked.join()
            l.bytesPerSec = 4096
            val t0 = System.nanoTime()
            l.acquire(512)
            waited = (System.nanoTime() - t0) / 1_000_000
        }
        assertTrue(waited < 1000, "first acquire after the limit came back waited $waited ms")
    }

    @Test
    fun `requireValidSpeedLimit accepts null and the minimum, rejects below it`() {
        requireValidSpeedLimit(null)
        requireValidSpeedLimit(1024)
        for (bad in listOf(0L, -1L, 1023L)) {
            val e = assertFailsWith<IllegalArgumentException>("$bad") { requireValidSpeedLimit(bad) }
            assertEquals("Speed limit must be at least 1 KB/s", e.message)
        }
    }
}
