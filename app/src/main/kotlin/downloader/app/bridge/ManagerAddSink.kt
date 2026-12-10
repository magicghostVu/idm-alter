package downloader.app.bridge

import downloader.engine.DownloadManager
import downloader.engine.DownloadStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Path

/**
 * Adds browser downloads to the manager: the current default folder (asked for at every add), 4 connections, no speed limit, started at once.
 *
 * The extension erases the browser's own download once we answer ok, so a link that cannot work must not be accepted:
 * a POST-form target, an expired or one-time link, a 403/404. [add] therefore waits up to [probeWaitMs] for the engine's
 * first request; if that already failed, the row is removed and the link is Rejected, and the browser keeps its download.
 * A server that is merely slow is accepted after the wait (the extension gives up after 3 s).
 */
class ManagerAddSink(
    private val manager: DownloadManager,
    private val destDir: () -> Path,
    private val probeWaitMs: Long = 2000,
) : AddSink {
    override fun add(req: BrowserAdd): AddResult {
        val id = try {
            // read at each add, inside the try: an invalid saved path (InvalidPathException) or one the manager cannot use is a Rejected, not a crash
            manager.add(req.url, destDir(), req.toRequestOptions())
        } catch (e: IllegalArgumentException) {
            return AddResult.Rejected(e.message ?: "The download was refused")
        } // IllegalStateException (manager shut down) is left for the bridge to turn into 503

        val settled = runBlocking {
            withTimeoutOrNull(probeWaitMs) {
                val item = manager.downloads.value.first { it.id == id }
                // a new task is saved as Paused for an instant before start() makes it Probing: wait for a real outcome
                item.state.first { it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Completed || it.status == DownloadStatus.Failed }
            }
        }
        if (settled != null && settled.status == DownloadStatus.Failed) {
            manager.remove(id)
            return AddResult.Rejected(settled.error ?: "The server refused the download")
        }
        return AddResult.Added(id)
    }
}
