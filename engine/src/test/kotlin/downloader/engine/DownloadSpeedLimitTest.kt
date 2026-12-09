package downloader.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadSpeedLimitTest {
    private fun meta(url: String, dir: Path, connections: Int, speedLimit: Long?) = DownloadMeta(
        id = "t1", url = url, fileName = "file.bin", destPath = dir.resolve("file.bin").toString(),
        connections = connections, status = DownloadStatus.Paused, createdAt = 0, speedLimit = speedLimit,
    )

    private fun <T> withTask(
        server: FakeServer, dir: Path, store: MetaStore, speedLimit: Long?, connections: Int = 4,
        stallTimeoutMs: Long = 30_000, body: suspend (DownloadTask) -> T,
    ): T = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        Http().use { http ->
            val task = DownloadTask(
                meta(server.url, dir, connections, speedLimit), http, store, scope,
                freeSpace = { Long.MAX_VALUE }, checkpointMs = 100, retryDelayMs = { 5L }, stallTimeoutMs = stallTimeoutMs,
            )
            try {
                withTimeout(60_000) { body(task) }
            } finally {
                scope.cancel()
            }
        }
    }

    private suspend fun runToEnd(task: DownloadTask): Long {
        val t0 = System.nanoTime()
        task.start(); task.join()
        return (System.nanoTime() - t0) / 1_000_000
    }

    private fun assertCompleted(task: DownloadTask, dir: Path, content: ByteArray) {
        val st = task.state.value
        assertEquals(DownloadStatus.Completed, st.status, st.error)
        assertEquals(sha256(content), sha256(Files.readAllBytes(dir.resolve("file.bin"))))
    }

    @Test
    fun `limited download takes about size over limit and hash matches`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(1).nextBytes(2 * MIB)
        FakeServer(content).use { s ->
            withTask(s, dir, MetaStore(md), speedLimit = 1L * MIB) { task ->
                val ms = runToEnd(task)
                assertCompleted(task, dir, content)
                assertTrue(ms in 1200..4500, "took $ms ms")
            }
        }
    }

    @Test
    fun `limit applies to the whole download not to each connection`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(2).nextBytes(2 * MIB)
        FakeServer(content).use { s ->
            for (c in listOf(4, 1)) {
                val d = Files.createDirectories(dir.resolve("c$c"))
                withTask(s, d, MetaStore(md.resolve("c$c")), speedLimit = 1L * MIB, connections = c) { task ->
                    val ms = runToEnd(task)
                    assertCompleted(task, d, content)
                    assertTrue(ms >= 1200, "$c connections took only $ms ms")
                }
            }
        }
    }

    @Test
    fun `single stream server is limited too`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(3).nextBytes(1 * MIB)
        FakeServer(content).use { s ->
            s.supportsRange = false
            withTask(s, dir, MetaStore(md), speedLimit = 512L * 1024) { task ->
                val ms = runToEnd(task)
                assertCompleted(task, dir, content)
                assertTrue(ms >= 1200, "took only $ms ms")
            }
        }
    }

    @Test
    fun `limit changed to unlimited mid-download speeds up`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(4).nextBytes(4 * MIB)
        FakeServer(content).use { s ->
            withTask(s, dir, MetaStore(md), speedLimit = 512L * 1024) { task ->
                task.start()
                delay(1000)
                val t0 = System.nanoTime()
                task.setSpeedLimit(null)
                task.join()
                val ms = (System.nanoTime() - t0) / 1_000_000
                assertCompleted(task, dir, content)
                assertTrue(ms < 4000, "took $ms ms after the limit was removed (alone it would need ~7 s)")
            }
        }
    }

    @Test
    fun `limit changed to a lower value mid-download slows down`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(5).nextBytes(8 * MIB)
        FakeServer(content).use { s ->
            withTask(s, dir, MetaStore(md), speedLimit = 2L * MIB) { task ->
                task.start()
                delay(500)
                task.setSpeedLimit(256L * 1024)
                delay(300) // let the budget already handed out drain
                val a = task.state.value.downloaded
                delay(1000)
                val b = task.state.value.downloaded
                assertTrue(b - a <= 600 * 1024, "downloaded ${(b - a) / 1024} KiB in 1 s with a 256 KiB/s limit")
                task.pause()
            }
        }
    }

    @Test
    fun `lowering the limit after big reads keeps progress steady`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(8).nextBytes(64 * MIB)
        FakeServer(content).use { s ->
            withTask(s, dir, MetaStore(md), speedLimit = 20L * MIB) { task ->
                task.start()
                delay(500)
                task.setSpeedLimit(4096)
                delay(1000)
                val a = task.state.value.downloaded
                delay(1000)
                val b = task.state.value.downloaded
                assertTrue(b - a in 1024..16384, "downloaded ${b - a} bytes in 1 s with a 4 KB/s limit")
                task.pause()
            }
        }
    }

    @Test
    fun `pause returns promptly while limited`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(6).nextBytes(64 * 1024)
        FakeServer(content).use { s ->
            withTask(s, dir, MetaStore(md), speedLimit = 4096) { task ->
                task.start()
                task.state.first { it.status == DownloadStatus.Downloading }
                delay(500)
                val t0 = System.nanoTime()
                task.pause()
                val ms = (System.nanoTime() - t0) / 1_000_000
                assertTrue(ms < 1000, "pause took $ms ms")
                assertEquals(DownloadStatus.Paused, task.state.value.status)
                task.start()
                task.setSpeedLimit(null)
                task.join()
                assertCompleted(task, dir, content)
            }
        }
    }

    @Test
    fun `low limit makes steady progress and does not trip the stall timeout`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(7).nextBytes(16 * 1024)
        FakeServer(content).use { s ->
            withTask(s, dir, MetaStore(md), speedLimit = 4096, connections = 1, stallTimeoutMs = 1000) { task ->
                task.start()
                delay(1500)
                val early = task.state.value.downloaded
                // one unbounded read would have waited ~4 s before writing anything
                assertTrue(early in 1024..8192, "after 1.5 s at 4 KB/s downloaded $early bytes")
                task.join()
                assertCompleted(task, dir, content)
            }
        }
    }

    @Test
    fun `setSpeedLimit rejects values below the minimum and keeps the old limit`(@TempDir dir: Path, @TempDir md: Path) {
        FakeServer(ByteArray(10)).use { s ->
            withTask(s, dir, MetaStore(md), speedLimit = 5000) { task ->
                assertFailsWith<IllegalArgumentException> { task.setSpeedLimit(100) }
                assertEquals(5000L, task.speedLimit)
            }
        }
    }

    @Test
    fun `speedLimit is saved in the meta and an old meta without it loads as null`(@TempDir dir: Path, @TempDir md: Path, @TempDir old: Path) {
        FakeServer(ByteArray(10)).use { s ->
            val store = MetaStore(md)
            withTask(s, dir, store, speedLimit = null) { task ->
                task.setSpeedLimit(300_000)
                assertEquals(300_000L, store.loadAll().single().speedLimit)
                task.setSpeedLimit(null)
                assertNull(store.loadAll().single().speedLimit)
            }
        }
        Files.writeString(old.resolve("old.json"), """{"id":"old","url":"http://x/y","fileName":"y","destPath":"y","status":"Paused","createdAt":1}""")
        assertNull(MetaStore(old).loadAll().single().speedLimit)
    }
}
