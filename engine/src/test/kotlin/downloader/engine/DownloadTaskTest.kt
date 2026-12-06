package downloader.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

const val MIB = 1024 * 1024

fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

class DownloadTaskTest {
    private fun meta(url: String, dir: Path, options: RequestOptions = RequestOptions(), connections: Int = 4) = DownloadMeta(
        id = "t1", url = url, fileName = "file.bin", destPath = dir.resolve("file.bin").toString(),
        connections = connections, status = DownloadStatus.Paused, createdAt = 0, request = options,
    )

    private fun <T> withTask(
        server: FakeServer, dir: Path, store: MetaStore,
        options: RequestOptions = RequestOptions(), url: String = server.url,
        freeSpace: (Path) -> Long = { Long.MAX_VALUE }, maxRetries: Int = 5,
        body: suspend (DownloadTask, CoroutineScope) -> T,
    ): T = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        Http().use { http ->
            val task = DownloadTask(
                meta(url, dir, options), http, store, scope, freeSpace = freeSpace,
                checkpointMs = 100, maxRetries = maxRetries, retryDelayMs = { 5L },
            )
            try {
                withTimeout(60_000) { body(task, scope) }
            } finally {
                scope.cancel()
            }
        }
    }


    @Test
    fun `downloads in 4 chunks and hash matches`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(10).nextBytes(8 * MIB)
        FakeServer(content).use { s ->
            s.throttleBytesPerSec = 4L * MIB
            val store = MetaStore(md)
            withTask(s, dir, store) { task, _ ->
                task.start(); task.join()
                val st = task.state.value
                assertEquals(DownloadStatus.Completed, st.status, st.error)
                assertEquals(content.size.toLong(), st.downloaded)
                assertEquals(content.size.toLong(), st.totalSize)
                assertEquals(4, st.connections)
                assertEquals(4, s.maxConcurrent)
                assertEquals(sha256(content), sha256(Files.readAllBytes(dir.resolve("file.bin"))))
                val m = store.loadAll().single()
                assertEquals(DownloadStatus.Completed, m.status)
                assertNotNull(m.completedAt)
                assertTrue(m.chunks.all { it.isDone })
            }
        }
    }

    @Test
    fun `small file uses fewer connections`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(11).nextBytes(3 * MIB)
        FakeServer(content).use { s ->
            withTask(s, dir, MetaStore(md)) { task, _ ->
                task.start(); task.join()
                assertEquals(DownloadStatus.Completed, task.state.value.status, task.state.value.error)
                assertEquals(2, task.state.value.connections)
                assertContentEquals(content, Files.readAllBytes(dir.resolve("file.bin")))
            }
        }
    }

    @Test
    fun `server without range falls back to single stream`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(12).nextBytes(5 * MIB)
        FakeServer(content).use { s ->
            s.supportsRange = false
            val store = MetaStore(md)
            withTask(s, dir, store) { task, _ ->
                task.start(); task.join()
                assertEquals(DownloadStatus.Completed, task.state.value.status, task.state.value.error)
                assertContentEquals(content, Files.readAllBytes(dir.resolve("file.bin")))
                assertEquals(1, task.state.value.connections)
                assertFalse(store.loadAll().single().rangeSupported)
                // probe + exactly one download request, and the download request has no Range header
                assertEquals(2, s.requests.size)
                assertFalse(s.requests[1].headers.containsKey("range"))
            }
        }
    }

    @Test
    fun `unknown length single stream`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(13).nextBytes(3 * MIB + 17)
        FakeServer(content).use { s ->
            s.supportsRange = false
            s.sendContentLength = false
            val store = MetaStore(md)
            withTask(s, dir, store) { task, _ ->
                task.start(); task.join()
                assertEquals(DownloadStatus.Completed, task.state.value.status, task.state.value.error)
                assertContentEquals(content, Files.readAllBytes(dir.resolve("file.bin")))
                assertEquals(content.size.toLong(), store.loadAll().single().totalSize)
            }
        }
    }

    @Test
    fun `zero-byte file completes`(@TempDir dir: Path, @TempDir md: Path) {
        FakeServer(ByteArray(0)).use { s ->
            withTask(s, dir, MetaStore(md)) { task, _ ->
                task.start(); task.join()
                assertEquals(DownloadStatus.Completed, task.state.value.status, task.state.value.error)
                assertEquals(0L, Files.size(dir.resolve("file.bin")))
            }
        }
    }

    @Test
    fun `connection dropped mid-chunk is retried from pos`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(14).nextBytes(8 * MIB)
        FakeServer(content).use { s ->
            s.dropAfterBytes = 500_000
            s.dropTimes = 3
            withTask(s, dir, MetaStore(md)) { task, _ ->
                task.start(); task.join()
                assertEquals(DownloadStatus.Completed, task.state.value.status, task.state.value.error)
                assertEquals(sha256(content), sha256(Files.readAllBytes(dir.resolve("file.bin"))))
            }
        }
    }

    @Test
    fun `short body from a lying server is never Completed`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(15).nextBytes(8 * MIB)
        FakeServer(content).use { s ->
            s.lieShortBytes = 1000
            val store = MetaStore(md)
            withTask(s, dir, store, maxRetries = 1) { task, _ ->
                task.start(); task.join()
                val st = task.state.value
                assertEquals(DownloadStatus.Failed, st.status)
                assertTrue(st.error!!.contains("ncomplete", ignoreCase = true), st.error)
                assertEquals(DownloadStatus.Failed, store.loadAll().single().status)
            }
        }
    }

    @Test
    fun `200 to a chunk Range request fails without a retry loop`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(16).nextBytes(8 * MIB)
        FakeServer(content).use { s ->
            s.ignoreRangeAfterFirst = true
            withTask(s, dir, MetaStore(md)) { task, _ ->
                task.start(); task.join()
                val st = task.state.value
                assertEquals(DownloadStatus.Failed, st.status)
                assertTrue(st.error!!.contains("200"), st.error)
                assertTrue(s.requests.size <= 5, "requests=${s.requests.size}")
            }
        }
    }

    @Test
    fun `401 fails without retry`(@TempDir dir: Path, @TempDir md: Path) {
        FakeServer(Random(17).nextBytes(MIB)).use { s ->
            s.requiredAuth = "Bearer ok"
            val store = MetaStore(md)
            withTask(s, dir, store, RequestOptions(Auth.Bearer("wrong-secret"))) { task, _ ->
                task.start(); task.join()
                val st = task.state.value
                assertEquals(DownloadStatus.Failed, st.status)
                assertTrue(st.error!!.contains("401"))
                assertFalse(st.error!!.contains("wrong-secret"))
                assertEquals(1, s.requests.size)
                val m = store.loadAll().single()
                assertEquals(DownloadStatus.Failed, m.status)
                assertFalse(m.error!!.contains("wrong-secret"))
            }
        }
    }

    @Test
    fun `404 fails`(@TempDir dir: Path, @TempDir md: Path) {
        FakeServer(Random(18).nextBytes(MIB)).use { s ->
            withTask(s, dir, MetaStore(md), url = s.url.replace("/file.bin", "/missing")) { task, _ ->
                task.start(); task.join()
                assertEquals(DownloadStatus.Failed, task.state.value.status)
                assertTrue(task.state.value.error!!.contains("404"))
                assertEquals(1, s.requests.size)
            }
        }
    }

    @Test
    fun `insufficient space fails before any body is read`(@TempDir dir: Path, @TempDir md: Path) {
        FakeServer(Random(19).nextBytes(8 * MIB)).use { s ->
            withTask(s, dir, MetaStore(md), freeSpace = { 1L }) { task, _ ->
                task.start(); task.join()
                assertEquals(DownloadStatus.Failed, task.state.value.status)
                assertTrue(task.state.value.error!!.contains("space", ignoreCase = true))
                assertEquals(1, s.requests.size) // only the probe
                assertTrue(s.bytesServed <= 1)
                assertFalse(Files.exists(dir.resolve("file.bin")))
            }
        }
    }

    @Test
    fun `downloaded increases monotonically and speed is positive while running`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(20).nextBytes(8 * MIB)
        FakeServer(content).use { s ->
            s.throttleBytesPerSec = 1L * MIB
            withTask(s, dir, MetaStore(md)) { task, scope ->
                val samples = java.util.concurrent.CopyOnWriteArrayList<DownloadState>()
                val collector = scope.launch { task.state.collect { samples += it } }
                task.start(); task.join()
                kotlinx.coroutines.delay(100)
                collector.cancel()
                assertEquals(DownloadStatus.Completed, task.state.value.status, task.state.value.error)
                val d = samples.map { it.downloaded }
                assertEquals(d.sorted(), d, "downloaded must never decrease")
                assertTrue(samples.any { it.bytesPerSec > 0 && it.downloaded < content.size }, "speed seen mid-download")
            }
        }
    }
}
