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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadManagerTest {
    private class Env(val data: Path, val dest: Path) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = Http()
        fun manager() = DownloadManager(data, http, scope, checkpointMs = 100)
        fun close() { scope.cancel(); http.close() }
    }

    private fun run(env: Env, vararg servers: FakeServer, body: suspend () -> Unit) = try {
        runBlocking { withTimeout(90_000) { body() } }
    } finally {
        env.close(); servers.forEach { it.close() }
    }

    private suspend fun DownloadManager.status(id: String, want: DownloadStatus): DownloadState =
        withTimeout(60_000) {
            downloads.value.first { it.id == id }.state.first { it.status == want || it.status == DownloadStatus.Failed && want != DownloadStatus.Failed }
        }

    private suspend fun DownloadManager.progress(id: String, bytes: Long) {
        withTimeout(60_000) { downloads.value.first { it.id == id }.state.first { it.downloaded >= bytes } }
    }

    @Test
    fun `add rejects bad urls and creates nothing`(@TempDir data: Path, @TempDir dest: Path) {
        val env = Env(data.resolve("meta"), dest)
        run(env) {
            val m = env.manager()
            for (bad in listOf("ftp://x/y", "file:///c:/x.bin", "", "   ", "not a url", "http://", "http:///path", "javascript:alert(1)")) {
                val e = assertFailsWith<IllegalArgumentException>(bad) { m.add(bad, dest) }
                assertTrue(e.message!!.isNotBlank())
            }
            assertTrue(m.downloads.value.isEmpty())
            assertFalse(Files.exists(env.data), "no meta dir created")
            Files.list(dest).use { assertEquals(0, it.count()) }
        }
    }

    @Test
    fun `add rejects connections outside 1 to 16`(@TempDir data: Path, @TempDir dest: Path) {
        val env = Env(data, dest)
        run(env) {
            val m = env.manager()
            assertFailsWith<IllegalArgumentException> { m.add("http://localhost/x", dest, connections = 0) }
            assertFailsWith<IllegalArgumentException> { m.add("http://localhost/x", dest, connections = 17) }
            assertTrue(m.downloads.value.isEmpty())
        }
    }

    @Test
    fun `add downloads a file named from Content-Disposition into destDir`(@TempDir data: Path, @TempDir dest: Path) {
        val content = Random(50).nextBytes(3 * MIB)
        val s = FakeServer(content).also { it.contentDisposition = "attachment; filename=\"report ü.bin\"" }
        val env = Env(data, dest)
        run(env, s) {
            val m = env.manager()
            val id = m.add(s.url, dest)
            val st = m.status(id, DownloadStatus.Completed)
            assertEquals(DownloadStatus.Completed, st.status, st.error)
            assertEquals("report ü.bin", st.fileName)
            assertEquals(sha256(content), sha256(Files.readAllBytes(dest.resolve("report ü.bin"))))
            assertEquals(DownloadStatus.Completed, MetaStore(data).loadAll().single().status)
            assertEquals(dest.resolve("report ü.bin"), m.destPath(id))
        }
    }

    @Test
    fun `second add of the same name gets a counter suffix`(@TempDir data: Path, @TempDir dest: Path) {
        val content = Random(51).nextBytes(MIB)
        val s = FakeServer(content)
        val env = Env(data, dest)
        run(env, s) {
            val m = env.manager()
            val a = m.add(s.url, dest); m.status(a, DownloadStatus.Completed)
            val b = m.add(s.url, dest)
            val st = m.status(b, DownloadStatus.Completed)
            assertEquals("file (1).bin", st.fileName)
            assertTrue(Files.exists(dest.resolve("file.bin")) && Files.exists(dest.resolve("file (1).bin")))
        }
    }

    @Test
    fun `two simultaneous adds of the same name both complete with different names`(@TempDir data: Path, @TempDir dest: Path) {
        val content = Random(52).nextBytes(2 * MIB)
        val s = FakeServer(content)
        val env = Env(data, dest)
        run(env, s) {
            val m = env.manager()
            val a = m.add(s.url, dest)
            val b = m.add(s.url, dest)
            val sa = m.status(a, DownloadStatus.Completed)
            val sb = m.status(b, DownloadStatus.Completed)
            assertEquals(DownloadStatus.Completed, sa.status, sa.error)
            assertEquals(DownloadStatus.Completed, sb.status, sb.error)
            assertTrue(sa.fileName != sb.fileName)
        }
    }

    @Test
    fun `load marks interrupted downloads as Paused and does not start them`(@TempDir data: Path, @TempDir dest: Path) {
        val s = FakeServer(Random(53).nextBytes(MIB))
        val env = Env(data, dest)
        run(env, s) {
            val store = MetaStore(data)
            for ((id, st) in listOf("a" to DownloadStatus.Downloading, "b" to DownloadStatus.Probing, "c" to DownloadStatus.Failed, "d" to DownloadStatus.Completed)) {
                store.save(DownloadMeta(id = id, url = s.url, fileName = "$id.bin", destPath = dest.resolve("$id.bin").toString(), status = st, createdAt = id[0].code.toLong()))
            }
            val m = env.manager()
            m.load()
            delay(300)
            val byId = m.downloads.value.associate { it.id to it.state.value.status }
            assertEquals(
                mapOf("a" to DownloadStatus.Paused, "b" to DownloadStatus.Paused, "c" to DownloadStatus.Failed, "d" to DownloadStatus.Completed),
                byId,
            )
            assertEquals(listOf("d", "c", "b", "a"), m.downloads.value.map { it.id }, "newest first")
            assertTrue(s.requests.isEmpty(), "nothing started by itself")
        }
    }

    @Test
    fun `resume of a loaded Paused download completes`(@TempDir data: Path, @TempDir dest: Path) {
        val content = Random(54).nextBytes(8 * MIB)
        val s = FakeServer(content).also { it.throttleBytesPerSec = 1L * MIB }
        val env = Env(data, dest)
        run(env, s) {
            val m1 = env.manager()
            val id = m1.add(s.url, dest)
            m1.progress(id, content.size * 3L / 10)
            m1.pause(id)
            s.throttleBytesPerSec = null
            val m2 = env.manager()
            m2.load()
            assertEquals(DownloadStatus.Paused, m2.downloads.value.single().state.value.status)
            m2.resume(id)
            val st = m2.status(id, DownloadStatus.Completed)
            assertEquals(DownloadStatus.Completed, st.status, st.error)
            assertEquals(sha256(content), sha256(Files.readAllBytes(dest.resolve("file.bin"))))
        }
    }

    @Test
    fun `shutdown while downloading leaves a valid meta that resumes to a correct hash`(@TempDir data: Path, @TempDir dest: Path) {
        val content = Random(55).nextBytes(8 * MIB)
        val s = FakeServer(content).also { it.throttleBytesPerSec = 1L * MIB }
        val env = Env(data, dest)
        run(env, s) {
            val m1 = env.manager()
            val id = m1.add(s.url, dest)
            m1.progress(id, content.size * 3L / 10)
            m1.shutdown()
            assertFailsWith<IllegalStateException> { m1.add(s.url, dest) }
            val saved = MetaStore(data).loadAll().single()
            assertEquals(DownloadStatus.Paused, saved.status)
            s.throttleBytesPerSec = null
            val m2 = env.manager()
            m2.load(); m2.resume(id)
            m2.status(id, DownloadStatus.Completed)
            assertEquals(sha256(content), sha256(Files.readAllBytes(dest.resolve("file.bin"))))
        }
    }

    @Test
    fun `cancel deletes partial file and meta`(@TempDir data: Path, @TempDir dest: Path) {
        val content = Random(56).nextBytes(8 * MIB)
        val s = FakeServer(content).also { it.throttleBytesPerSec = 1L * MIB }
        val env = Env(data, dest)
        run(env, s) {
            val m = env.manager()
            val id = m.add(s.url, dest)
            m.progress(id, content.size * 2L / 10)
            m.cancel(id)
            assertTrue(m.downloads.value.isEmpty())
            assertFalse(Files.exists(dest.resolve("file.bin")))
            assertTrue(MetaStore(data).loadAll().isEmpty())
        }
    }

    @Test
    fun `cancel while probing never deletes a pre-existing file`(@TempDir data: Path, @TempDir dest: Path) {
        val s = FakeServer(Random(57).nextBytes(MIB)).also { it.responseDelayMs = 1500 }
        val env = Env(data, dest)
        run(env, s) {
            Files.writeString(dest.resolve("file.bin"), "precious")
            val m = env.manager()
            val id = m.add(s.url, dest)
            withTimeout(10_000) { m.downloads.value.first { it.id == id }.state.first { it.status == DownloadStatus.Probing } }
            m.cancel(id)
            assertEquals("precious", Files.readString(dest.resolve("file.bin")))
            assertTrue(MetaStore(data).loadAll().isEmpty())
        }
    }

    @Test
    fun `remove keeps the downloaded file but deletes meta`(@TempDir data: Path, @TempDir dest: Path) {
        val content = Random(58).nextBytes(MIB)
        val s = FakeServer(content)
        val env = Env(data, dest)
        run(env, s) {
            val m = env.manager()
            val id = m.add(s.url, dest)
            m.status(id, DownloadStatus.Completed)
            m.remove(id)
            assertTrue(m.downloads.value.isEmpty())
            assertTrue(MetaStore(data).loadAll().isEmpty())
            assertEquals(sha256(content), sha256(Files.readAllBytes(dest.resolve("file.bin"))))
        }
    }

    @Test
    fun `two downloads run independently`(@TempDir data: Path, @TempDir dest: Path, @TempDir dest2: Path) {
        val c1 = Random(59).nextBytes(3 * MIB)
        val c2 = Random(60).nextBytes(4 * MIB)
        val s1 = FakeServer(c1)
        val s2 = FakeServer(c2)
        val env = Env(data, dest)
        run(env, s1, s2) {
            val m = env.manager()
            val a = m.add(s1.url, dest)
            val b = m.add(s2.url, dest2)
            m.status(a, DownloadStatus.Completed); m.status(b, DownloadStatus.Completed)
            assertEquals(sha256(c1), sha256(Files.readAllBytes(dest.resolve("file.bin"))))
            assertEquals(sha256(c2), sha256(Files.readAllBytes(dest2.resolve("file.bin"))))
        }
    }

    @Test
    fun `add rejects a speed limit below the minimum and creates nothing`(@TempDir data: Path, @TempDir dest: Path) {
        val env = Env(data, dest)
        run(env) {
            val m = env.manager()
            val e = assertFailsWith<IllegalArgumentException> { m.add("http://localhost/x", dest, speedLimit = 100) }
            assertTrue(e.message!!.contains("1 KB/s"), e.message)
            assertTrue(m.downloads.value.isEmpty())
            assertTrue(MetaStore(data).loadAll().isEmpty())
        }
    }

    @Test
    fun `add with a limit stores it and the download is limited`(@TempDir data: Path, @TempDir dest: Path) {
        val content = Random(60).nextBytes(1 * MIB)
        val s = FakeServer(content)
        val env = Env(data, dest)
        run(env, s) {
            val m = env.manager()
            val t0 = System.nanoTime()
            val id = m.add(s.url, dest, speedLimit = 512L * 1024)
            assertEquals(512L * 1024, m.speedLimit(id))
            assertEquals(512L * 1024, MetaStore(data).loadAll().single().speedLimit)
            val st = m.status(id, DownloadStatus.Completed)
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertEquals(DownloadStatus.Completed, st.status, st.error)
            assertTrue(ms >= 1000, "took only $ms ms")
            assertEquals(sha256(content), sha256(Files.readAllBytes(dest.resolve("file.bin"))))
        }
    }

    @Test
    fun `setSpeedLimit changes a running download and persists`(@TempDir data: Path, @TempDir dest: Path) {
        val content = Random(61).nextBytes(4 * MIB)
        val s = FakeServer(content)
        val env = Env(data, dest)
        run(env, s) {
            val m = env.manager()
            val id = m.add(s.url, dest, speedLimit = 256L * 1024)
            m.progress(id, 1)
            delay(500)
            m.setSpeedLimit(id, null)
            assertEquals(null, m.speedLimit(id))
            m.status(id, DownloadStatus.Completed)
            assertEquals(null, MetaStore(data).loadAll().single().speedLimit)
            assertEquals(sha256(content), sha256(Files.readAllBytes(dest.resolve("file.bin"))))
        }
    }

    @Test
    fun `speed limit of an unknown id is ignored`(@TempDir data: Path, @TempDir dest: Path) {
        val env = Env(data, dest)
        run(env) {
            val m = env.manager()
            m.setSpeedLimit("nope", 5000)
            assertEquals(null, m.speedLimit("nope"))
        }
    }

    @Test
    fun `limit survives restart`(@TempDir data: Path, @TempDir dest: Path) {
        val content = Random(62).nextBytes(1 * MIB)
        val s = FakeServer(content)
        val env = Env(data, dest)
        run(env, s) {
            val m1 = env.manager()
            val id = m1.add(s.url, dest, speedLimit = 200_000)
            m1.progress(id, 1)
            m1.pause(id)
            m1.shutdown()
            val m2 = env.manager()
            m2.load()
            assertEquals(200_000L, m2.speedLimit(id))
            m2.setSpeedLimit(id, null) // do not wait 5 s for the rest
            m2.resume(id)
            m2.status(id, DownloadStatus.Completed)
            assertEquals(sha256(content), sha256(Files.readAllBytes(dest.resolve("file.bin"))))
        }
    }
}
