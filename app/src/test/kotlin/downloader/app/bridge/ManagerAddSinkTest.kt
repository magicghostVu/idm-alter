package downloader.app.bridge

import com.sun.net.httpserver.HttpServer
import downloader.engine.DownloadManager
import downloader.engine.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Path

class ManagerAddSinkTest {
    private fun withManager(data: Path, body: (DownloadManager) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = Http()
        try {
            body(DownloadManager(data, http, scope))
        } finally {
            scope.cancel(); http.close()
        }
    }

    /** A server whose every answer is made by [handler] (status, body, delay in ms). */
    private fun withServer(handler: () -> Triple<Int, ByteArray, Long>, body: (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.createContext("/") { ex ->
            val (status, bytes, delay) = handler()
            if (delay > 0) Thread.sleep(delay)
            if (bytes.isEmpty()) ex.sendResponseHeaders(status, -1) else {
                ex.sendResponseHeaders(status, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            ex.close()
        }
        server.start()
        try {
            body("http://127.0.0.1:${server.address.port}/f.bin")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `an invalid link is Rejected with the manager's message`(@TempDir data: Path, @TempDir dest: Path) = withManager(data) { m ->
        val r = ManagerAddSink(m, { dest }).add(BrowserAdd("ftp://x/y", null, null, null))
        assertTrue(r is AddResult.Rejected, "got $r")
        assertEquals("Only http:// and https:// links are supported", (r as AddResult.Rejected).message)
        assertTrue(m.downloads.value.isEmpty())
    }

    @Test
    fun `a link the server serves is Added and the manager lists it`(@TempDir data: Path, @TempDir dest: Path) = withManager(data) { m ->
        withServer({ Triple(200, ByteArray(1000) { 7 }, 0L) }) { url ->
            val r = ManagerAddSink(m, { dest }).add(BrowserAdd(url, "http://r.example/p", "UA/1", "a=b"))
            assertTrue(r is AddResult.Added, "got $r")
            assertEquals(listOf((r as AddResult.Added).id), m.downloads.value.map { it.id })
        }
    }

    @Test
    fun `a link the server refuses is Rejected and leaves no row, so the browser keeps its download`(@TempDir data: Path, @TempDir dest: Path) =
        withManager(data) { m ->
            for (status in listOf(404, 405, 403)) { // gone, a POST-only form target, an expired or one-time link
                withServer({ Triple(status, ByteArray(0), 0L) }) { url ->
                    val r = ManagerAddSink(m, { dest }).add(BrowserAdd(url, null, null, null))
                    assertTrue(r is AddResult.Rejected, "status $status gave $r")
                    assertTrue(m.downloads.value.isEmpty(), "the failed row must be removed, status $status")
                }
            }
        }

    @Test
    fun `the folder is read at each add, so a changed setting applies at once`(@TempDir data: Path, @TempDir destA: Path, @TempDir destB: Path) = withManager(data) { m ->
        withServer({ Triple(200, ByteArray(1000) { 7 }, 0L) }) { url ->
            var current = destA
            val sink = ManagerAddSink(m, { current })
            val first = sink.add(BrowserAdd(url, null, null, null)) as AddResult.Added
            current = destB
            val second = sink.add(BrowserAdd(url, null, null, null)) as AddResult.Added
            assertEquals(destA, m.destPath(first.id)!!.parent)
            assertEquals(destB, m.destPath(second.id)!!.parent)
        }
    }

    @Test
    fun `a saved folder that has become unusable gives Rejected, not an exception`(@TempDir data: Path, @TempDir base: Path) = withManager(data) { m ->
        val file = java.nio.file.Files.writeString(base.resolve("file.txt"), "x")
        for (provider in listOf<() -> Path>({ file.resolve("sub") }, { Path.of("C:\\a|b") })) {
            val r = ManagerAddSink(m, provider).add(BrowserAdd("http://127.0.0.1:1/f.bin", null, null, null))
            assertTrue(r is AddResult.Rejected, "got $r")
            assertTrue(m.downloads.value.isEmpty())
        }
    }

    @Test
    fun `a server that is slow to answer is still Added after the probe wait`(@TempDir data: Path, @TempDir dest: Path) = withManager(data) { m ->
        withServer({ Triple(200, ByteArray(1000) { 7 }, 1500L) }) { url ->
            val started = System.currentTimeMillis()
            val r = ManagerAddSink(m, { dest }, probeWaitMs = 300).add(BrowserAdd(url, null, null, null))
            assertTrue(r is AddResult.Added, "got $r")
            assertTrue(System.currentTimeMillis() - started < 1200, "waited too long")
        }
    }
}
