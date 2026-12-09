package downloader.engine

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.logging.Logger

/** One JSON file per download: `<dir>/<id>.json`. Writes go to a temp file, then an atomic rename. */
class MetaStore(val dir: Path) {
    private val log = Logger.getLogger("downloader.engine.MetaStore")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    @Synchronized
    fun save(meta: DownloadMeta) {
        Files.createDirectories(dir)
        val target = dir.resolve("${meta.id}.json")
        val tmp = dir.resolve("${meta.id}.json.tmp")
        Files.writeString(tmp, json.encodeToString(meta))
        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun loadAll(): List<DownloadMeta> {
        if (!Files.isDirectory(dir)) return emptyList()
        val files = Files.list(dir).use { s -> s.filter { it.fileName.toString().endsWith(".json") }.toList() }
        return files.mapNotNull { f ->
            try {
                val m = json.decodeFromString<DownloadMeta>(Files.readString(f))
                if (m.schemaVersion != 1) {
                    log.warning("meta ${f.fileName}: unsupported schemaVersion ${m.schemaVersion}, skipped")
                    null
                } else m
            } catch (e: Exception) {
                // never print the content: it may hold credentials
                log.warning("meta ${f.fileName}: unreadable (${e.javaClass.simpleName}), skipped")
                null
            }
        }
    }

    fun delete(id: String) {
        Files.deleteIfExists(dir.resolve("$id.json"))
        Files.deleteIfExists(dir.resolve("$id.json.tmp"))
    }
}
