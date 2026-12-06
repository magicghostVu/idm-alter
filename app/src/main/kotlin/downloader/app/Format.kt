package downloader.app

import java.util.Locale

object Format {
    private val units = listOf("KB", "MB", "GB", "TB")

    fun size(bytes: Long): String {
        if (bytes < 1024) return "${maxOf(bytes, 0)} B"
        var v = bytes / 1024.0
        var i = 0
        while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
        return String.format(Locale.ROOT, "%.1f %s", v, units[i])
    }

    fun speed(bps: Long): String = size(bps) + "/s"

    fun eta(remainingBytes: Long, bps: Long): String {
        if (bps <= 0) return "--"
        val s = remainingBytes.coerceAtLeast(0) / bps
        return when {
            s >= 3600 -> String.format(Locale.ROOT, "%dh %02dm", s / 3600, s % 3600 / 60)
            s >= 60 -> String.format(Locale.ROOT, "%dm %02ds", s / 60, s % 60)
            else -> "${s}s"
        }
    }

    fun percent(done: Long, total: Long?): Int? {
        if (total == null) return null
        if (total <= 0) return 100
        return (done.coerceAtLeast(0) * 100 / total).coerceIn(0, 100).toInt()
    }
}
