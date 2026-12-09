package downloader.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class DownloadItem(val id: String, val state: StateFlow<DownloadState>)

/** Owns every download: add/pause/resume/cancel/remove, restores unfinished ones as Paused on load(). */
class DownloadManager(
    dataDir: Path,
    private val http: Http,
    private val scope: CoroutineScope,
    private val checkpointMs: Long = 2000,
) {
    private val store = MetaStore(dataDir)
    private val tasks = LinkedHashMap<String, DownloadTask>()
    private val created = HashMap<String, Long>()
    private val _downloads = MutableStateFlow<List<DownloadItem>>(emptyList())

    /** Newest first. */
    val downloads: StateFlow<List<DownloadItem>> = _downloads

    @Volatile private var closed = false

    private fun newTask(meta: DownloadMeta): DownloadTask = DownloadTask(meta, http, store, scope, checkpointMs = checkpointMs)

    private fun publish() {
        _downloads.value = tasks.values
            .sortedByDescending { created[it.id] ?: 0L }
            .map { DownloadItem(it.id, it.state) }
    }

    /** Reads saved downloads. Ones that were mid-flight on disk (Downloading/Probing) come back Paused; nothing starts by itself. */
    @Synchronized
    fun load() {
        for (m in store.loadAll()) {
            if (tasks.containsKey(m.id)) continue
            val fixed = if (m.status == DownloadStatus.Downloading || m.status == DownloadStatus.Probing) m.copy(status = DownloadStatus.Paused) else m
            tasks[fixed.id] = newTask(fixed)
            created[fixed.id] = fixed.createdAt
        }
        publish()
    }

    /** Validates, registers and starts a download; returns its id. Throws IllegalArgumentException with a readable message. */
    @Synchronized
    fun add(
        url: String, destDir: Path, options: RequestOptions = RequestOptions(), connections: Int = 4, speedLimit: Long? = null,
    ): String {
        check(!closed) { "The download manager is shut down" }
        val clean = url.trim()
        val uri = try { URI(clean) } catch (_: Exception) { throw IllegalArgumentException("Not a valid link: $clean") }
        val scheme = uri.scheme?.lowercase()
        require(scheme == "http" || scheme == "https") { "Only http:// and https:// links are supported" }
        require(!uri.host.isNullOrBlank()) { "The link has no host name" }
        require(connections in 1..16) { "Connections must be between 1 and 16" }
        requireValidSpeedLimit(speedLimit)
        try {
            Files.createDirectories(destDir)
        } catch (e: Exception) {
            throw IllegalArgumentException("Cannot use the save folder: ${destDir}")
        }
        val id = UUID.randomUUID().toString()
        val placeholder = FileNames.suggest(null, clean)
        val meta = DownloadMeta(
            id = id, url = clean, fileName = placeholder, destPath = destDir.resolve(placeholder).toString(),
            connections = connections, status = DownloadStatus.Paused, createdAt = System.currentTimeMillis(), request = options,
            speedLimit = speedLimit,
        )
        store.save(meta) // so an app crash during probing still leaves a resumable entry
        val task = newTask(meta)
        tasks[id] = task
        created[id] = meta.createdAt
        publish()
        task.start()
        return id
    }

    @Synchronized
    private fun task(id: String): DownloadTask? = tasks[id]

    /** Where the file is (or will be) on disk; only final once the download got past probing. */
    fun destPath(id: String): Path? = task(id)?.snapshotMeta()?.destPath?.let { Path.of(it) }

    /** Speed limit of a download in bytes per second; null = unlimited (or unknown id). */
    fun speedLimit(id: String): Long? = task(id)?.speedLimit

    /** Changes the limit while the download runs (or is idle) and saves it. Throws IllegalArgumentException below 1 KB/s. */
    suspend fun setSpeedLimit(id: String, bps: Long?) {
        requireValidSpeedLimit(bps)
        task(id)?.setSpeedLimit(bps)
    }

    fun resume(id: String) {
        if (closed) return
        task(id)?.start()
    }

    suspend fun pause(id: String) {
        task(id)?.pause()
    }

    /** Stops the download and deletes the partial file and the meta. A finished download is only forgotten (its file stays). */
    suspend fun cancel(id: String) {
        val t = task(id) ?: return
        t.pause()
        val m = t.snapshotMeta()
        // Only delete a file we allocated ourselves: before allocation destPath is just a placeholder name
        // that may belong to an unrelated existing file.
        if (m.status != DownloadStatus.Completed && (m.totalSize != null || m.chunks.isNotEmpty())) {
            try { Files.deleteIfExists(Path.of(m.destPath)) } catch (_: Exception) {}
        }
        forget(id)
    }

    /** Forgets a Completed/Failed/Paused entry (deletes its meta, keeps any file). Active downloads are left alone. */
    fun remove(id: String) {
        val t = task(id) ?: return
        val s = t.state.value.status
        if (s == DownloadStatus.Probing || s == DownloadStatus.Downloading) return
        forget(id)
    }

    @Synchronized
    private fun forget(id: String) {
        tasks.remove(id)
        created.remove(id)
        store.delete(id)
        publish()
    }

    /** Pauses everything (flushing meta) and refuses new work. */
    suspend fun shutdown() {
        closed = true
        val all = synchronized(this) { tasks.values.toList() }
        coroutineScope { all.forEach { t -> launch { t.pause() } } }
    }

    companion object {
        fun defaultDataDir(): Path {
            val appData = System.getenv("APPDATA")
            return if (!appData.isNullOrBlank()) Path.of(appData, "downloader", "downloads")
            else Path.of(System.getProperty("user.home"), ".downloader", "downloads")
        }
    }
}
