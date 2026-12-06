package downloader.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Findings of the final whole-branch review (each test failed before its fix). */
class FinalReviewFixesTest {
    private class Env(val server: FakeServer, val dir: Path, val md: Path, val http: Http = Http()) {
        val store = MetaStore(md)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dest: Path get() = dir.resolve("file.bin")

        fun task(maxRetries: Int = 5) = DownloadTask(
            DownloadMeta(
                id = "t1", url = server.url, fileName = "file.bin", destPath = dest.toString(),
                status = DownloadStatus.Paused, createdAt = 0,
            ), http, store, scope, checkpointMs = 100, maxRetries = maxRetries, retryDelayMs = { 5L },
        )

        fun fromDisk() = DownloadTask(store.loadAll().single(), http, store, scope, checkpointMs = 100, retryDelayMs = { 5L })

        /** From now on every meta write fails (the meta directory turns into a plain file). */
        fun breakMetaStore() {
            Files.list(md).use { s -> s.forEach { Files.deleteIfExists(it) } }
            Files.delete(md)
            Files.writeString(md, "not a directory")
        }

        fun close() { scope.cancel(); http.close(); server.close() }
    }

    private fun run(e: Env, body: suspend () -> Unit) = try {
        runBlocking { withTimeout(60_000) { body() } }
    } finally {
        e.close()
    }

    // 1. a single-stream (no Range) server that drops every connection must end Failed, not loop forever
    @Test
    fun `single stream download that keeps getting cut ends Failed instead of retrying forever`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(70).nextBytes(2 * MIB)
        val server = FakeServer(content).also { it.supportsRange = false; it.dropAfterBytes = 512L * 1024; it.dropTimes = 10_000 }
        val e = Env(server, dir, md)
        run(e) {
            val t = e.task(maxRetries = 3)
            t.start()
            withTimeout(20_000) { t.join() }
            assertEquals(DownloadStatus.Failed, t.state.value.status)
        }
    }

    // 2. a meta write that fails (disk full, antivirus lock) must not kill or hang the download
    @Test
    fun `download still completes when the meta store becomes unwritable midway`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(71).nextBytes(6 * MIB)
        val server = FakeServer(content).also { it.throttleBytesPerSec = 2L * MIB }
        val e = Env(server, dir, md)
        run(e) {
            val t = e.task()
            t.start()
            withTimeout(20_000) { t.state.first { it.downloaded >= MIB } }
            e.breakMetaStore()
            withTimeout(40_000) { t.join() }
            assertEquals(DownloadStatus.Completed, t.state.value.status, t.state.value.error)
            assertEquals(sha256(content), sha256(Files.readAllBytes(e.dest)))
        }
    }

    @Test
    fun `pause with an unwritable meta store still ends Paused and does not throw`(@TempDir dir: Path, @TempDir md: Path) {
        val content = Random(72).nextBytes(6 * MIB)
        val server = FakeServer(content).also { it.throttleBytesPerSec = 1L * MIB }
        val e = Env(server, dir, md)
        run(e) {
            val t = e.task()
            t.start()
            withTimeout(20_000) { t.state.first { it.downloaded >= 256L * 1024 } }
            e.breakMetaStore()
            t.pause()
            assertEquals(DownloadStatus.Paused, t.state.value.status)
        }
    }

    @Test
    fun `failure with an unwritable meta store still ends Failed with a message`(@TempDir dir: Path, @TempDir md: Path) {
        val server = FakeServer(ByteArray(1024)).also { it.failStatus = 404 }
        val e = Env(server, dir, md)
        e.breakMetaStore()
        run(e) {
            val t = e.task()
            t.start()
            withTimeout(20_000) { t.join() }
            assertEquals(DownloadStatus.Failed, t.state.value.status)
            assertTrue(!t.state.value.error.isNullOrBlank())
        }
    }

    // 3. a server that accepts the connection and never answers must time out and fail, not hang in "probing"
    @Test
    fun `server that never sends response headers ends Failed`(@TempDir dir: Path, @TempDir md: Path) {
        val server = FakeServer(ByteArray(1024)).also { it.responseDelayMs = 120_000 }
        val e = Env(server, dir, md, http = Http(headerTimeoutMs = 300))
        run(e) {
            val t = e.task(maxRetries = 1)
            t.start()
            withTimeout(20_000) { t.join() }
            assertEquals(DownloadStatus.Failed, t.state.value.status)
        }
    }

    // 4. resume without validators (no ETag / Last-Modified) when the file on the server got a different size
    @Test
    fun `resume with a different total size on the server restarts instead of mixing the two files`(@TempDir dir: Path, @TempDir md: Path) {
        val old = Random(73).nextBytes(6 * MIB)
        val new = Random(74).nextBytes(7 * MIB)
        val server = FakeServer(old).also { it.etag = null; it.lastModified = null; it.throttleBytesPerSec = 1L * MIB }
        val e = Env(server, dir, md)
        run(e) {
            val t1 = e.task()
            t1.start()
            withTimeout(30_000) { t1.state.first { it.downloaded >= old.size * 3L / 10 } }
            t1.pause()
            server.content = new
            server.throttleBytesPerSec = null
            val t2 = e.fromDisk()
            t2.start(); t2.join()
            assertEquals(DownloadStatus.Completed, t2.state.value.status, t2.state.value.error)
            assertEquals(sha256(new), sha256(Files.readAllBytes(e.dest)))
        }
    }
}
