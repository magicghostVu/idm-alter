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
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadTaskResumeTest {
    private class Env(val server: FakeServer, val dir: Path, val md: Path) {
        val store = MetaStore(md)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = Http()
        val dest: Path get() = dir.resolve("file.bin")

        fun fresh(options: RequestOptions = RequestOptions()) = DownloadTask(
            DownloadMeta(
                id = "t1", url = server.url, fileName = "file.bin", destPath = dest.toString(),
                status = DownloadStatus.Paused, createdAt = 0, request = options,
            ), http, store, scope, checkpointMs = 100, retryDelayMs = { 5L },
        )

        fun fromDisk(sc: CoroutineScope = scope) =
            DownloadTask(store.loadAll().single(), http, store, sc, checkpointMs = 100, retryDelayMs = { 5L })

        fun close() { scope.cancel(); http.close(); server.close() }
    }

    private fun env(content: ByteArray, dir: Path, md: Path, throttle: Long? = 1L * MIB) =
        Env(FakeServer(content).also { it.throttleBytesPerSec = throttle }, dir, md)

    private suspend fun DownloadTask.untilDownloaded(bytes: Long) {
        withTimeout(30_000) { state.first { it.downloaded >= bytes || it.status == DownloadStatus.Failed } }
    }

    private fun run(e: Env, body: suspend () -> Unit) = try {
        runBlocking { withTimeout(90_000) { body() } }
    } finally {
        e.close()
    }

    @Test
    fun `pause then resume completes with correct hash and little re-download`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(30).nextBytes(8 * MIB)
        val e = env(content, dir, md)
        run(e) {
            val t1 = e.fresh()
            t1.start()
            t1.untilDownloaded(content.size * 3L / 10)
            t1.pause()
            assertEquals(DownloadStatus.Paused, t1.state.value.status)
            val m = e.store.loadAll().single()
            assertEquals(DownloadStatus.Paused, m.status)
            assertTrue(m.chunks.any { it.pos > it.start }, "progress was saved")

            val t2 = e.fromDisk()
            t2.start(); t2.join()
            assertEquals(DownloadStatus.Completed, t2.state.value.status, t2.state.value.error)
            assertEquals(sha256(content), sha256(Files.readAllBytes(e.dest)))
            assertTrue(e.server.bytesServed < content.size * 1.2, "served ${e.server.bytesServed}")
        }
    }

    @Test
    fun `crash recovery from the last checkpoint without calling pause`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(31).nextBytes(8 * MIB)
        val e = env(content, dir, md)
        run(e) {
            val crashScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val t1 = DownloadTask(freshMeta(e), e.http, e.store, crashScope,
                checkpointMs = 100, retryDelayMs = { 5L })
            t1.start()
            withTimeout(30_000) {
                while (e.store.loadAll().firstOrNull()?.chunks?.any { it.pos > it.start } != true) delay(50)
            }
            crashScope.cancel() // process death: no pause(), no final flush
            delay(300)
            val t2 = e.fromDisk()
            t2.start(); t2.join()
            assertEquals(DownloadStatus.Completed, t2.state.value.status, t2.state.value.error)
            assertEquals(sha256(content), sha256(Files.readAllBytes(e.dest)))
        }
    }

    private fun freshMeta(e: Env) = DownloadMeta(
        id = "t1", url = e.server.url, fileName = "file.bin", destPath = e.dest.toString(),
        status = DownloadStatus.Paused, createdAt = 0,
    )

    @Test
    fun `changed etag restarts from scratch and the file is the new content`(@TempDir dir: Path, @TempDir md: Path) {
        val a = Random(32).nextBytes(8 * MIB)
        val b = Random(33).nextBytes(7 * MIB + 123)
        val e = env(a, dir, md)
        run(e) {
            val t1 = e.fresh()
            t1.start(); t1.untilDownloaded(a.size * 3L / 10); t1.pause()
            e.server.content = b
            e.server.etag = "\"v2\""
            e.server.throttleBytesPerSec = null
            val t2 = e.fromDisk()
            t2.start(); t2.join()
            assertEquals(DownloadStatus.Completed, t2.state.value.status, t2.state.value.error)
            assertEquals(sha256(b), sha256(Files.readAllBytes(e.dest)))
            assertEquals(b.size.toLong(), t2.state.value.totalSize)
        }
    }

    @Test
    fun `missing dest file on resume restarts from scratch`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(34).nextBytes(8 * MIB)
        val e = env(content, dir, md)
        run(e) {
            val t1 = e.fresh()
            t1.start(); t1.untilDownloaded(content.size * 3L / 10); t1.pause()
            Files.delete(e.dest)
            e.server.throttleBytesPerSec = null
            val t2 = e.fromDisk()
            t2.start(); t2.join()
            assertEquals(DownloadStatus.Completed, t2.state.value.status, t2.state.value.error)
            assertEquals(sha256(content), sha256(Files.readAllBytes(e.dest)))
        }
    }

    @Test
    fun `wrong-sized dest file on resume restarts from scratch`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(35).nextBytes(8 * MIB)
        val e = env(content, dir, md)
        run(e) {
            val t1 = e.fresh()
            t1.start(); t1.untilDownloaded(content.size * 3L / 10); t1.pause()
            RandomAccessFile(e.dest.toFile(), "rw").use { it.setLength(1000) }
            e.server.throttleBytesPerSec = null
            val t2 = e.fromDisk()
            t2.start(); t2.join()
            assertEquals(DownloadStatus.Completed, t2.state.value.status, t2.state.value.error)
            assertEquals(sha256(content), sha256(Files.readAllBytes(e.dest)))
        }
    }

    @Test
    fun `If-Range is sent on resume together with a Range that starts past the chunk start`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(36).nextBytes(8 * MIB)
        val e = env(content, dir, md)
        run(e) {
            val t1 = e.fresh()
            t1.start(); t1.untilDownloaded(content.size * 3L / 10); t1.pause()
            val before = e.server.requests.size
            e.server.throttleBytesPerSec = null
            val t2 = e.fromDisk()
            t2.start(); t2.join()
            assertEquals(DownloadStatus.Completed, t2.state.value.status, t2.state.value.error)
            val after = e.server.requests.drop(before)
            assertTrue(after.isNotEmpty())
            assertTrue(after.all { it.headers["if-range"] == "\"v1\"" }, "all resume requests carry If-Range")
            assertFalse(after.any { it.headers["range"] == "bytes=0-0" }, "no re-probe on resume")
        }
    }

    @Test
    fun `rapid pause resume pause twenty times then finish`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(37).nextBytes(8 * MIB)
        val e = env(content, dir, md, throttle = 2L * MIB)
        run(e) {
            val t = e.fresh()
            repeat(20) { i ->
                t.start()
                delay(10L + (i % 5) * 15)
                t.pause()
                assertEquals(DownloadStatus.Paused, t.state.value.status)
            }
            assertEquals(1, e.store.loadAll().size, "meta file parses")
            e.server.throttleBytesPerSec = null
            t.start(); t.join()
            assertEquals(DownloadStatus.Completed, t.state.value.status, t.state.value.error)
            assertEquals(sha256(content), sha256(Files.readAllBytes(e.dest)))
        }
    }

    @Test
    fun `pause during probing leaves no chunks and no file`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(38).nextBytes(2 * MIB)
        val e = env(content, dir, md, throttle = null)
        run(e) {
            e.server.responseDelayMs = 1500
            val t = e.fresh()
            t.start()
            withTimeout(10_000) { t.state.first { it.status == DownloadStatus.Probing } }
            t.pause()
            assertEquals(DownloadStatus.Paused, t.state.value.status)
            val m = e.store.loadAll().single()
            assertEquals(DownloadStatus.Paused, m.status)
            assertTrue(m.chunks.isEmpty())
            assertFalse(Files.exists(e.dest))
        }
    }

    @Test
    fun `single-stream download is not resumable and restarts from zero`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(39).nextBytes(5 * MIB)
        val e = env(content, dir, md, throttle = 1L * MIB)
        e.server.supportsRange = false
        run(e) {
            val t1 = e.fresh()
            t1.start(); t1.untilDownloaded(content.size * 2L / 10); t1.pause()
            val before = e.server.requests.size
            e.server.throttleBytesPerSec = null
            val t2 = e.fromDisk()
            t2.start(); t2.join()
            assertEquals(DownloadStatus.Completed, t2.state.value.status, t2.state.value.error)
            assertEquals(sha256(content), sha256(Files.readAllBytes(e.dest)))
            val dl = e.server.requests.drop(before).last()
            assertFalse(dl.headers.containsKey("range"))
        }
    }
}
