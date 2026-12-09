package downloader.app.bridge

import downloader.engine.DownloadManager
import java.nio.file.Path

/** Adds browser downloads to the manager: default folder, 4 connections, no speed limit, started at once. */
class ManagerAddSink(private val manager: DownloadManager, private val destDir: Path) : AddSink {
    override fun add(req: BrowserAdd): AddResult = try {
        AddResult.Added(manager.add(req.url, destDir, req.toRequestOptions()))
    } catch (e: IllegalArgumentException) {
        AddResult.Rejected(e.message ?: "The download was refused")
    } // IllegalStateException (manager shut down) is left for the bridge to turn into 503
}
