package downloader.app

import downloader.engine.Auth
import downloader.engine.DownloadManager
import downloader.engine.DownloadMeta
import downloader.engine.DownloadStatus
import downloader.engine.Http
import downloader.engine.MetaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AddRequestParserTest {
    private fun req(
        url: String = "http://h/f", dir: String = "C:/dl", kind: AuthKind = AuthKind.None, user: String = "", secret: String = "",
        headers: String = "", cookie: String = "", connections: String = "",
    ) = AddRequest(url, dir, kind, user, secret, headers, cookie, connections)

    @Test
    fun `speed limit text is KB per second converted to bytes, empty means unlimited`() {
        assertNull(AddRequestParser.parseSpeedLimit("").getOrThrow())
        assertNull(AddRequestParser.parseSpeedLimit("   ").getOrThrow())
        assertEquals(524288L, AddRequestParser.parseSpeedLimit("512").getOrThrow())
        assertEquals(1024L, AddRequestParser.parseSpeedLimit(" 1 ").getOrThrow())
    }

    @Test
    fun `bad speed limit text fails with a clear message`() {
        fun msg(t: String) = AddRequestParser.parseSpeedLimit(t).exceptionOrNull()!!.message
        for (t in listOf("abc", "0.5", "1e3")) assertEquals("Speed limit must be a whole number of KB/s", msg(t), t)
        for (t in listOf("0", "-5")) assertEquals("Speed limit must be at least 1 KB/s", msg(t), t)
        for (t in listOf("99999999999999999999", "9007199254740993")) assertEquals("Speed limit is too large", msg(t), t)
    }

    @Test
    fun `headers text one per line blank lines ignored values trimmed`() {
        val (opts, conns) = AddRequestParser.parse(req(headers = "X-A: 1\n\nX-B:  two \r\nX-C: a:b")).getOrThrow()
        assertEquals(mapOf("X-A" to "1", "X-B" to "two", "X-C" to "a:b"), opts.headers)
        assertEquals(4, conns)
    }

    @Test
    fun `line without colon fails naming the line`() {
        val e = AddRequestParser.parse(req(headers = "X-A: 1\nnot a header")).exceptionOrNull()!!
        assertTrue(e.message!!.contains("not a header"))
    }

    @Test
    fun `restricted header names are rejected`() {
        for (n in listOf("Host", "content-length", "Connection", "Transfer-Encoding", "Upgrade", "Expect")) {
            assertTrue(AddRequestParser.parse(req(headers = "$n: x")).isFailure, n)
        }
    }

    @Test
    fun `connections`() {
        for (bad in listOf("abc", "0", "17", "-1")) assertTrue(AddRequestParser.parse(req(connections = bad)).isFailure, bad)
        assertEquals(4, AddRequestParser.parse(req(connections = "")).getOrThrow().second)
        assertEquals(16, AddRequestParser.parse(req(connections = " 16 ")).getOrThrow().second)
    }

    @Test
    fun `auth kinds`() {
        assertTrue(AddRequestParser.parse(req(kind = AuthKind.Basic, user = "", secret = "p")).isFailure)
        assertTrue(AddRequestParser.parse(req(kind = AuthKind.Bearer, secret = " ")).isFailure)
        assertEquals(Auth.Basic("u", "p"), AddRequestParser.parse(req(kind = AuthKind.Basic, user = "u", secret = "p")).getOrThrow().first.auth)
        assertEquals(Auth.Bearer("t"), AddRequestParser.parse(req(kind = AuthKind.Bearer, secret = " t ")).getOrThrow().first.auth)
        assertEquals(Auth.None, AddRequestParser.parse(req(kind = AuthKind.None, user = "ignored")).getOrThrow().first.auth)
    }

    @Test
    fun `cookie trimmed and blank becomes null`() {
        assertEquals("a=b", AddRequestParser.parse(req(cookie = "  a=b ")).getOrThrow().first.cookie)
        assertNull(AddRequestParser.parse(req(cookie = "   ")).getOrThrow().first.cookie)
    }
}

class AppModelTest {
    private class Env(val data: Path) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = Http()
        val manager = DownloadManager(data, http, scope)
        val model = AppModel(manager, scope)
        fun close() { scope.cancel(); http.close() }
    }

    private fun <T> withEnv(data: Path, body: suspend (Env) -> T): T {
        val env = Env(data)
        try { return runBlocking { withTimeout(30_000) { body(env) } } } finally { env.close() }
    }

    private fun saved(id: String, status: DownloadStatus, total: Long? = 2048, error: String? = null) = DownloadMeta(
        id = id, url = "http://h/$id", fileName = "$id.bin", destPath = "C:/dl/$id.bin", totalSize = total, status = status,
        error = error, createdAt = id.hashCode().toLong().let { if (id == "a") 1L else 2L },
    )

    @Test
    fun `add with a bad link returns the managers message and adds nothing`(@TempDir data: Path, @TempDir dest: Path) = withEnv(data) { e ->
        val msg = e.model.add(AddRequest("ftp://x/y", dest.toString(), AuthKind.None, "", "", "", "", ""))
        assertNotNull(msg)
        assertTrue(msg.contains("http"))
        assertTrue(e.model.rows.value.isEmpty())
    }

    @Test
    fun `add with bad form values returns a message`(@TempDir data: Path, @TempDir dest: Path) = withEnv(data) { e ->
        assertNotNull(e.model.add(AddRequest("http://h/f", dest.toString(), AuthKind.None, "", "", "bad header", "", "")))
        assertNotNull(e.model.add(AddRequest("http://h/f", "  ", AuthKind.None, "", "", "", "", "")))
        assertTrue(e.manager.downloads.value.isEmpty())
    }

    @Test
    fun `add with a bad speed limit returns the message and adds nothing`(@TempDir data: Path, @TempDir dest: Path) = withEnv(data) { e ->
        val msg = e.model.add(AddRequest("http://localhost:1/f", dest.toString(), AuthKind.None, "", "", "", "", "", speedLimitKb = "abc"))
        assertEquals("Speed limit must be a whole number of KB/s", msg)
        assertTrue(e.manager.downloads.value.isEmpty())
    }

    @Test
    fun `add with a speed limit passes it to the manager`(@TempDir data: Path, @TempDir dest: Path) = withEnv(data) { e ->
        assertNull(e.model.add(AddRequest("http://localhost:1/f", dest.toString(), AuthKind.None, "", "", "", "", "", speedLimitKb = "512")))
        assertEquals(524288L, e.manager.speedLimit(e.manager.downloads.value.single().id))
    }

    @Test
    fun `rows reflect saved downloads with the right buttons`(@TempDir data: Path) {
        val store = MetaStore(data)
        store.save(saved("a", DownloadStatus.Completed))
        store.save(saved("b", DownloadStatus.Failed, total = null, error = "HTTP 404 Not Found"))
        withEnv(data) { e ->
            e.manager.load()
            val rows = withTimeout(10_000) { e.model.rows.first { it.size == 2 } }.associateBy { it.id }
            val done = rows.getValue("a")
            assertEquals(100, done.progressPercent)
            assertFalse(done.canPause); assertFalse(done.canResume); assertFalse(done.canCancel); assertTrue(done.canRemove)
            val failed = rows.getValue("b")
            assertNull(failed.progressPercent)
            assertEquals("HTTP 404 Not Found", failed.error)
            assertTrue(failed.canResume); assertTrue(failed.canRemove); assertFalse(failed.canPause)
        }
    }
}
