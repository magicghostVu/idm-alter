package downloader.engine

import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.Path

/** Picks, cleans and de-duplicates file names. Everything that reaches the disk goes through [sanitize]. */
object FileNames {
    private const val FALLBACK = "download"
    private val RESERVED = Regex("^(CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9])(\\..*)?$", RegexOption.IGNORE_CASE)
    private val ILLEGAL = Regex("[<>:\"/\\\\|?*\\u0000-\\u001f]")

    fun suggest(contentDisposition: String?, url: String): String {
        val fromHeader = contentDisposition?.let { parseContentDisposition(it) }
        if (!fromHeader.isNullOrBlank()) return sanitize(fromHeader)
        val path = try { URI(url).rawPath } catch (_: Exception) { null }
            ?: url.substringBefore('?').substringBefore('#')
        val last = path.substringAfterLast('/')
        val decoded = try { URLDecoder.decode(last.replace("+", "%2B"), "UTF-8") } catch (_: Exception) { last }
        return sanitize(decoded)
    }

    private fun parseContentDisposition(value: String): String? {
        val params = value.split(';').drop(1).map { it.trim() }
        fun find(key: String): String? = params.firstOrNull { it.startsWith("$key=", ignoreCase = true) }
            ?.substringAfter('=')?.trim()
        find("filename*")?.let { ext ->
            // RFC 5987: charset'lang'percent-encoded
            val parts = ext.split("'", limit = 3)
            if (parts.size == 3) {
                val charset = try { charset(parts[0].ifBlank { "UTF-8" }) } catch (_: Exception) { Charsets.UTF_8 }
                try { return URLDecoder.decode(parts[2].replace("+", "%2B"), charset.name()) } catch (_: Exception) {}
            }
        }
        return find("filename")?.removeSurrounding("\"")
    }

    fun sanitize(name: String): String {
        // keep only the last path component, whichever separator was used
        var n = name.substringAfterLast('\\').substringAfterLast('/')
        n = ILLEGAL.replace(n, "_")
        n = n.trimEnd('.', ' ').trimStart(' ')
        if (n.isEmpty()) return FALLBACK
        if (RESERVED.matches(n)) n = "_$n"
        return n
    }

    fun uniqueIn(dir: Path, name: String): Path {
        var candidate = dir.resolve(name)
        if (!Files.exists(candidate)) return candidate
        val dot = name.lastIndexOf('.')
        val (stem, ext) = if (dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
        var i = 1
        while (true) {
            candidate = dir.resolve("$stem ($i)$ext")
            if (!Files.exists(candidate)) return candidate
            i++
        }
    }
}
