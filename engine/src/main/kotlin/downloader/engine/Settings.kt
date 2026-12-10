package downloader.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.logging.Logger

/** User settings. Every field has a default so older or partial files still load. */
@Serializable
data class Settings(val downloadDir: String = SettingsStore.defaultDownloadDir())

/** `settings.json`, written to a temp file and then atomically renamed (like `MetaStore`). */
class SettingsStore(private val file: Path) {
    private val log = Logger.getLogger("downloader.engine.SettingsStore")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    /** Never throws: a missing or unreadable file, or a folder that is blank, not a valid path or not absolute, gives the defaults. */
    fun load(): Settings {
        if (!Files.exists(file)) return Settings()
        return try {
            val s = json.decodeFromString<Settings>(Files.readString(file))
            if (isUsablePath(s.downloadDir)) s else Settings()
        } catch (e: Exception) {
            log.warning("settings: unreadable (${e.javaClass.simpleName}), using defaults")
            Settings()
        }
    }

    @Synchronized
    fun save(settings: Settings) {
        val dir = file.toAbsolutePath().parent
        Files.createDirectories(dir)
        val tmp = dir.resolve("${file.fileName}.tmp")
        Files.writeString(tmp, json.encodeToString(settings))
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun isUsablePath(text: String): Boolean =
        text.isNotBlank() && try { Path.of(text).isAbsolute } catch (_: InvalidPathException) { false }

    companion object {
        fun defaultFile(): Path {
            val appData = System.getenv("APPDATA")
            return if (!appData.isNullOrBlank()) Path.of(appData, "downloader", "settings.json")
            else Path.of(System.getProperty("user.home"), ".downloader", "settings.json")
        }

        fun defaultDownloadDir(): String =
            System.getenv("USERPROFILE")?.takeIf { it.isNotBlank() }?.let { "$it\\Downloads" } ?: System.getProperty("user.home")
    }
}
