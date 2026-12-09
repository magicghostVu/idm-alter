package downloader.engine

import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.logging.FileHandler
import java.util.logging.Formatter
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

/**
 * File logging on `java.util.logging`. Our code logs with `Logger.getLogger("downloader....")`; libraries that use
 * SLF4J (Ktor) arrive here through the `slf4j-jdk14` binding. Everything goes to `<dir>/downloader.<n>.log`, which
 * rotates at [LIMIT_BYTES] and keeps [FILE_COUNT] files.
 *
 * The configuration is done in code: a native exe has no `java.home/conf/logging.properties` to read.
 * The windows-subsystem exe has no console either, so the console handler is removed rather than left to write nowhere.
 *
 * Rule for callers: log ids, hosts, sizes and exception class names. Never log URLs with a query, headers, cookies
 * or exception messages (they may hold credentials or paths). The formatter drops a throwable's message and stack
 * as a second line of defence.
 */
object AppLog {
    const val LIMIT_BYTES = 1_000_000
    const val FILE_COUNT = 3

    private var handler: FileHandler? = null

    fun defaultLogDir(): Path {
        val appData = System.getenv("APPDATA")
        return if (!appData.isNullOrBlank()) Path.of(appData, "downloader", "logs")
        else Path.of(System.getProperty("user.home"), ".downloader", "logs")
    }

    /** Installs the file handler on the root logger. Safe to call again: the previous handler is replaced. */
    @Synchronized
    fun init(dir: Path = defaultLogDir(), level: Level = Level.INFO) {
        shutdown()
        val root = Logger.getLogger("")
        try {
            Files.createDirectories(dir)
            val pattern = dir.resolve("downloader.%g.log").toString().replace('\\', '/')
            val h = FileHandler(pattern, LIMIT_BYTES, FILE_COUNT, true)
            h.encoding = "UTF-8"
            h.formatter = LineFormatter
            h.level = Level.ALL
            for (old in root.handlers) root.removeHandler(old) // the default console handler
            root.addHandler(h)
            root.level = level
            handler = h
        } catch (e: Exception) {
            // logging must never stop the app; keep whatever handlers were there
            System.err.println("log: cannot open log file (${e.javaClass.simpleName})")
        }
    }

    /** Flushes and closes the file; the next [init] opens it again. */
    @Synchronized
    fun shutdown() {
        val h = handler ?: return
        Logger.getLogger("").removeHandler(h)
        h.close()
        handler = null
    }

    private object LineFormatter : Formatter() {
        private val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault())

        override fun format(r: LogRecord): String {
            val sb = StringBuilder(128)
            sb.append(time.format(Instant.ofEpochMilli(r.millis))).append(' ')
            sb.append(label(r.level)).append(' ')
            sb.append('[').append(r.loggerName ?: "").append("] ")
            sb.append(formatMessage(r))
            r.thrown?.let { sb.append(" (").append(it.javaClass.name).append(')') }
            return sb.append(System.lineSeparator()).toString()
        }

        private fun label(l: Level): String = when {
            l.intValue() >= Level.SEVERE.intValue() -> "ERROR"
            l.intValue() >= Level.WARNING.intValue() -> "WARN "
            l.intValue() >= Level.INFO.intValue() -> "INFO "
            else -> "DEBUG"
        }
    }
}
