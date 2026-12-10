package downloader.app

import downloader.engine.Auth
import downloader.engine.DownloadManager
import downloader.engine.DownloadState
import downloader.engine.DownloadStatus
import downloader.engine.RequestOptions
import downloader.engine.Settings
import downloader.engine.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.io.IOException
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

enum class AuthKind { None, Basic, Bearer }

/** Raw text of the "add download" form. */
data class AddRequest(
    val url: String, val dir: String, val authKind: AuthKind, val user: String, val secret: String,
    val headersText: String, val cookie: String, val connections: String,
    /** Speed limit in KB/s (1 KB = 1024 bytes); empty = unlimited. */
    val speedLimitKb: String = "",
)

object AddRequestParser {
    // Headers the JDK HttpClient refuses to send; rejecting them here gives a clear message instead of a failed download.
    private val restricted = setOf("host", "content-length", "connection", "expect", "upgrade", "transfer-encoding")

    /** KB/s text to bytes per second; blank = null (unlimited). The failure message is meant for the form. */
    fun parseSpeedLimit(text: String): Result<Long?> = runCatching {
        val t = text.trim()
        if (t.isEmpty()) return@runCatching null
        require(Regex("-?[0-9]+").matches(t)) { "Speed limit must be a whole number of KB/s" }
        val kb = BigInteger(t)
        require(kb >= BigInteger.ONE) { "Speed limit must be at least 1 KB/s" }
        require(kb <= BigInteger.valueOf(Long.MAX_VALUE / 1024)) { "Speed limit is too large" }
        kb.toLong() * 1024
    }

    fun parse(r: AddRequest): Result<Pair<RequestOptions, Int>> = runCatching {
        val conns = r.connections.trim().let { c ->
            if (c.isEmpty()) 4 else (c.toIntOrNull() ?: error("Connections must be a number between 1 and 16"))
        }
        require(conns in 1..16) { "Connections must be between 1 and 16" }
        val auth = when (r.authKind) {
            AuthKind.None -> Auth.None
            AuthKind.Basic -> {
                require(r.user.isNotBlank()) { "Enter a user name for Basic authentication" }
                Auth.Basic(r.user, r.secret)
            }
            AuthKind.Bearer -> {
                require(r.secret.isNotBlank()) { "Enter the token for Bearer authentication" }
                Auth.Bearer(r.secret.trim())
            }
        }
        val headers = LinkedHashMap<String, String>()
        for (raw in r.headersText.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val colon = line.indexOf(':')
            require(colon > 0) { "Header line must look like \"Name: value\": $line" }
            val name = line.substring(0, colon).trim()
            require(name.isNotEmpty() && name.none { it.isWhitespace() }) { "Bad header name in line: $line" }
            require(name.lowercase() !in restricted) { "Header \"$name\" cannot be set" }
            headers[name] = line.substring(colon + 1).trim()
        }
        RequestOptions(auth, headers, r.cookie.trim().ifEmpty { null }) to conns
    }
}

data class RowUi(
    val id: String,
    val name: String,
    val progressPercent: Int?,
    val sizeText: String,
    val speedText: String,
    val etaText: String,
    val status: DownloadStatus,
    val error: String?,
    val canPause: Boolean,
    val canResume: Boolean,
    val canCancel: Boolean,
    val canRemove: Boolean,
)

class AppModel(private val manager: DownloadManager, scope: CoroutineScope, private val settingsStore: SettingsStore) {

    private val _settings = MutableStateFlow(settingsStore.load())
    val settings: StateFlow<Settings> = _settings

    /**
     * Sets the default download folder. Returns an error message for the form, or null when it was saved.
     * Blank = back to the default folder. The folder is created and a probe file is written to it (`Files.isWritable` ignores
     * Windows ACLs on folders); nothing is stored unless the folder works and the settings file was written.
     */
    fun setDownloadDir(text: String): String? {
        val typed = text.trim().removeSurrounding("\"").trim() // Explorer's "Copy as path" adds the quotes
        val dir = try { Path.of(typed.ifEmpty { SettingsStore.defaultDownloadDir() }) } catch (_: InvalidPathException) { return "The folder path is not valid" }
        if (!dir.isAbsolute) return "Enter an absolute path, for example C:\\Downloads"
        try {
            Files.createDirectories(dir)
            Files.delete(Files.createTempFile(dir, ".downloader-check", null))
        } catch (_: IOException) {
            return "Cannot create or write to this folder"
        }
        val updated = Settings(dir.toString())
        try { settingsStore.save(updated) } catch (_: IOException) { return "Cannot save the settings" }
        _settings.value = updated
        return null
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val rows: StateFlow<List<RowUi>> = manager.downloads
        .flatMapLatest { items ->
            if (items.isEmpty()) flowOf(emptyList())
            else combine(items.map { it.state }) { states -> items.indices.map { rowOf(items[it].id, states[it]) } }
        }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Downloads that are running now (Probing or Downloading); the taskbar badge shows this number. */
    val activeCount: StateFlow<Int> = rows
        .map { list -> list.count { it.status == DownloadStatus.Probing || it.status == DownloadStatus.Downloading } }
        .stateIn(scope, SharingStarted.Eagerly, 0)

    private val closeAsked = MutableStateFlow(false)

    /** True while the window shows "downloads are running, exit anyway?"; drops by itself when the last running download stops. */
    val closeConfirmation: StateFlow<Boolean> = combine(closeAsked, activeCount) { asked, running -> asked && running > 0 }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /** The user pressed X. True = nothing is running, exit now; false = ask first (the screen shows [closeConfirmation]). */
    fun requestClose(): Boolean {
        if (activeCount.value == 0) { closeAsked.value = false; return true }
        closeAsked.value = true
        return false
    }

    fun cancelClose() { closeAsked.value = false }

    /** Returns an error message to show in the form, or null when the download was added. */
    fun add(r: AddRequest): String? {
        val (options, conns) = AddRequestParser.parse(r).getOrElse { return it.message }
        val speedLimit = AddRequestParser.parseSpeedLimit(r.speedLimitKb).getOrElse { return it.message }
        if (r.dir.isBlank()) return "Enter a save folder"
        val dir = try { Path.of(r.dir.trim()) } catch (_: InvalidPathException) { return "The save folder is not a valid path" }
        return try {
            manager.add(r.url, dir, options, conns, speedLimit)
            null
        } catch (e: IllegalArgumentException) {
            e.message ?: "Cannot add this download"
        }
    }

    fun resume(id: String) = manager.resume(id)
    fun remove(id: String) = manager.remove(id)

    /** Opens Explorer with the downloaded file selected. */
    fun openFolder(id: String) {
        val path = manager.destPath(id) ?: return
        try { ProcessBuilder(explorerSelectCommand(path.toString())).start() } catch (_: Exception) {}
    }

    suspend fun pause(id: String) = manager.pause(id)
    suspend fun cancel(id: String) = manager.cancel(id)

    private fun rowOf(id: String, s: DownloadState): RowUi {
        val active = s.status == DownloadStatus.Probing || s.status == DownloadStatus.Downloading
        val total = s.totalSize
        val size = when {
            s.status == DownloadStatus.Completed -> Format.size(total ?: s.downloaded)
            total != null -> "${Format.size(s.downloaded)} / ${Format.size(total)}"
            s.downloaded > 0 -> Format.size(s.downloaded)
            else -> ""
        }
        val percent = if (s.status == DownloadStatus.Completed) 100 else Format.percent(s.downloaded, total)
        return RowUi(
            id = id, name = s.fileName, progressPercent = percent, sizeText = size,
            speedText = if (s.status == DownloadStatus.Downloading) Format.speed(s.bytesPerSec) else "",
            etaText = if (s.status == DownloadStatus.Downloading && total != null) Format.eta(total - s.downloaded, s.bytesPerSec) else "",
            status = s.status, error = s.error,
            canPause = active,
            canResume = s.status == DownloadStatus.Paused || s.status == DownloadStatus.Failed,
            canCancel = s.status != DownloadStatus.Completed,
            canRemove = !active,
        )
    }
}

/**
 * Command that opens Explorer with [path] selected. `/select,` and the path must be two separate arguments:
 * as one argument (`/select,"path"` or `/select,path`) Explorer opens Documents whenever the path has a space.
 */
fun explorerSelectCommand(path: String): List<String> = listOf("explorer.exe", "/select,", path)
