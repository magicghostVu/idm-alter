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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadAuthTest {
    private class Env(val data: Path, val dest: Path) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = Http()
        fun manager() = DownloadManager(data, http, scope, checkpointMs = 100)
        fun close() { scope.cancel(); http.close() }
    }

    private fun run(env: Env, server: FakeServer, body: suspend () -> Unit) = try {
        runBlocking { withTimeout(90_000) { body() } }
    } finally {
        env.close(); server.close()
    }

    private suspend fun DownloadManager.await(id: String, status: DownloadStatus): DownloadState =
        withTimeout(60_000) { downloads.value.first { it.id == id }.state.first { it.status == status || it.status == DownloadStatus.Failed } }

    @Test
    fun `Basic auth download succeeds only with correct credentials`(@TempDir data: Path, @TempDir dest: Path) {
        val content = Random(70).nextBytes(2 * MIB)
        val s = FakeServer(content).also { it.requiredAuth = "Basic dTpw" } // u:p
        val env = Env(data, dest)
        run(env, s) {
            val m = env.manager()
            val bad = m.add(s.url, dest.resolve("bad"), RequestOptions(Auth.Basic("u", "nope")))
            assertEquals(DownloadStatus.Failed, m.await(bad, DownloadStatus.Completed).status)
            val ok = m.add(s.url, dest.resolve("ok"), RequestOptions(Auth.Basic("u", "p")))
            val st = m.await(ok, DownloadStatus.Completed)
            assertEquals(DownloadStatus.Completed, st.status, st.error)
            assertEquals(sha256(content), sha256(Files.readAllBytes(dest.resolve("ok/file.bin"))))
        }
    }

    @Test
    fun `wrong Bearer fails with 401 and the error does not echo the secret`(@TempDir data: Path, @TempDir dest: Path) {
        val s = FakeServer(Random(71).nextBytes(MIB)).also { it.requiredAuth = "Bearer right" }
        val env = Env(data, dest)
        run(env, s) {
            val m = env.manager()
            val id = m.add(s.url, dest, RequestOptions(Auth.Bearer("s3cr3t-token")))
            val st = m.await(id, DownloadStatus.Completed)
            assertEquals(DownloadStatus.Failed, st.status)
            assertTrue(st.error!!.contains("401"))
            assertFalse(st.error!!.contains("s3cr3t-token"))
            assertFalse(MetaStore(data).loadAll().single().error!!.contains("s3cr3t-token"))
        }
    }

    @Test
    fun `custom header and cookie reach the server on every chunk request`(@TempDir data: Path, @TempDir dest: Path) {
        val content = Random(72).nextBytes(8 * MIB)
        val s = FakeServer(content)
        val env = Env(data, dest)
        run(env, s) {
            val m = env.manager()
            val id = m.add(s.url, dest, RequestOptions(Auth.Bearer("t"), mapOf("X-Token" to "abc"), "sid=1"))
            assertEquals(DownloadStatus.Completed, m.await(id, DownloadStatus.Completed).status)
            val ranged = s.requests.filter { it.headers.containsKey("range") }
            assertTrue(ranged.size >= 5, "probe + 4 chunks, got ${ranged.size}")
            assertTrue(s.requests.all { it.headers["x-token"] == "abc" && it.headers["cookie"] == "sid=1" && it.headers["authorization"] == "Bearer t" })
        }
    }

    @Test
    fun `Referer and User-Agent headers reach the server`(@TempDir data: Path, @TempDir dest: Path) {
        val s = FakeServer(Random(74).nextBytes(4 * MIB))
        val env = Env(data, dest)
        run(env, s) {
            val m = env.manager()
            val headers = mapOf("Referer" to "http://ref.example/p", "User-Agent" to "TestBrowser/1.0")
            val id = m.add(s.url, dest, RequestOptions(headers = headers))
            assertEquals(DownloadStatus.Completed, m.await(id, DownloadStatus.Completed).status)
            assertTrue(s.requests.isNotEmpty())
            // the browser bridge relies on this: Ktor's Java engine must not replace the User-Agent we pass
            assertTrue(s.requests.all { it.headers["referer"] == "http://ref.example/p" && it.headers["user-agent"] == "TestBrowser/1.0" },
                s.requests.map { it.headers["user-agent"] }.toString())
        }
    }

    @Test
    fun `credentials survive a restart`(@TempDir data: Path, @TempDir dest: Path) {
        val content = Random(73).nextBytes(8 * MIB)
        val s = FakeServer(content).also { it.requiredAuth = "Bearer keep"; it.throttleBytesPerSec = 1L * MIB }
        val env = Env(data, dest)
        run(env, s) {
            val m1 = env.manager()
            val id = m1.add(s.url, dest, RequestOptions(Auth.Bearer("keep"), cookie = "c=1"))
            withTimeout(60_000) { m1.downloads.value.first().state.first { it.downloaded >= content.size * 3L / 10 } }
            m1.shutdown()
            val before = s.requests.size
            s.throttleBytesPerSec = null
            val m2 = env.manager()
            m2.load(); m2.resume(id)
            val st = m2.await(id, DownloadStatus.Completed)
            assertEquals(DownloadStatus.Completed, st.status, st.error)
            val after = s.requests.drop(before)
            assertTrue(after.isNotEmpty() && after.all { it.headers["authorization"] == "Bearer keep" && it.headers["cookie"] == "c=1" })
            assertEquals(sha256(content), sha256(Files.readAllBytes(dest.resolve("file.bin"))))
        }
    }

    @Test
    fun `cross-host redirect never carries credentials to the other host, probe or chunks`(@TempDir data: Path, @TempDir dest: Path) {
        val content = Random(74).nextBytes(8 * MIB)
        val s = FakeServer(content).also { it.redirectFrom = "/redir" }
        val env = Env(data, dest)
        run(env, s) {
            val m = env.manager()
            val opts = RequestOptions(Auth.Basic("u", "p"), mapOf("X-Token" to "abc"), "sid=1")
            val id = m.add(s.url.replace("/file.bin", "/redir"), dest, opts)
            val st = m.await(id, DownloadStatus.Completed)
            assertEquals(DownloadStatus.Completed, st.status, st.error)
            val other = s.requests.filter { it.host == "127.0.0.1" }
            assertTrue(other.size >= 5, "probe + chunks went through the redirect, got ${other.size}")
            for (r in other) {
                assertNull(r.headers["authorization"]); assertNull(r.headers["cookie"]); assertNull(r.headers["x-token"])
            }
            val origin = s.requests.filter { it.host == "localhost" }
            assertTrue(origin.isNotEmpty() && origin.all { it.headers["authorization"] != null && it.headers["cookie"] == "sid=1" })
            assertEquals(sha256(content), sha256(Files.readAllBytes(dest.resolve("file.bin"))))
        }
    }
}
