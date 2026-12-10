package downloader.app.taskbar

/** Text on the taskbar badge for a number of running downloads. */
object BadgeLabel {
    /** Null = no badge (nothing running). 1..9 as is, 10 or more as "9+" so it fits a 16 pixel icon. */
    fun of(count: Int): String? = when {
        count <= 0 -> null
        count <= 9 -> count.toString()
        else -> "9+"
    }
}
