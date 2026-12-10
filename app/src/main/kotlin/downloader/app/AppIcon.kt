package downloader.app

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.logging.Logger

/** The window icon: JWM's `Window.setIcon` wants a real .ico file, so the icon resource is written to the temp folder at start. */
object AppIcon {
    private val log = Logger.getLogger("downloader.app.icon")

    /** Writes `/icons/app.ico` to `<dir>/downloader-icon.ico`. Null on any failure (the window then keeps the default icon); never throws. */
    fun extractToTemp(dir: Path = Path.of(System.getProperty("java.io.tmpdir"))): File? = try {
        val target = dir.resolve("downloader-icon.ico")
        val stream = AppIcon::class.java.getResourceAsStream("/icons/app.ico") ?: error("icon resource missing")
        stream.use { Files.copy(it, target, StandardCopyOption.REPLACE_EXISTING) }
        target.toFile().also { it.deleteOnExit() }
    } catch (e: Exception) {
        log.warning("icon not available: ${e.javaClass.simpleName}") // class name only, never the message (it can hold a path)
        null
    }
}
