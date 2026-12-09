package downloader.app.bridge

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

    @Test
    fun `an invalid link is Rejected with the manager's message`(@TempDir data: Path, @TempDir dest: Path) = withManager(data) { m ->
        val r = ManagerAddSink(m, dest).add(BrowserAdd("ftp://x/y", null, null, null))
        assertTrue(r is AddResult.Rejected, "got $r")
        assertEquals("Only http:// and https:// links are supported", (r as AddResult.Rejected).message)
        assertTrue(m.downloads.value.isEmpty())
    }

    @Test
    fun `a valid-looking link is Added and the manager lists it`(@TempDir data: Path, @TempDir dest: Path) = withManager(data) { m ->
        // nothing listens on port 1: the download will fail to connect, which is fine, only the hand-over is asserted
        val r = ManagerAddSink(m, dest).add(BrowserAdd("http://127.0.0.1:1/f.bin", "http://r.example/p", "UA/1", "a=b"))
        assertTrue(r is AddResult.Added, "got $r")
        assertEquals(listOf((r as AddResult.Added).id), m.downloads.value.map { it.id })
    }
}
