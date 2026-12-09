package downloader.engine

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppLogTest {
    @AfterEach
    fun tearDown() = AppLog.shutdown()

    private fun logText(dir: Path): String {
        AppLog.shutdown() // closing the handler flushes the file
        val f = dir.resolve("downloader.0.log")
        return if (Files.exists(f)) Files.readString(f) else ""
    }

    @Test
    fun `java util logging records reach the log file with level and logger name`(@TempDir dir: Path) {
        AppLog.init(dir)
        Logger.getLogger("downloader.engine.test").info("hello log")
        val text = logText(dir)
        assertTrue("hello log" in text, text)
        assertTrue("INFO" in text, text)
        assertTrue("downloader.engine.test" in text, text)
    }

    @Test
    fun `slf4j records from libraries such as ktor reach the same file`(@TempDir dir: Path) {
        AppLog.init(dir)
        org.slf4j.LoggerFactory.getLogger("io.ktor.client.test").warn("via slf4j")
        val text = logText(dir)
        assertTrue("via slf4j" in text, text)
        assertTrue("WARN" in text, text)
    }

    @Test
    fun `records below the level are dropped`(@TempDir dir: Path) {
        AppLog.init(dir, Level.WARNING)
        Logger.getLogger("downloader.engine.test").info("too quiet")
        Logger.getLogger("downloader.engine.test").warning("loud enough")
        val text = logText(dir)
        assertFalse("too quiet" in text, text)
        assertTrue("loud enough" in text, text)
    }

    @Test
    fun `a throwable is logged by class name only, never its message or stack`(@TempDir dir: Path) {
        AppLog.init(dir)
        Logger.getLogger("downloader.engine.test")
            .log(Level.WARNING, "request failed", java.io.IOException("https://host/f?token=SECRET"))
        val text = logText(dir)
        assertTrue("IOException" in text, text)
        assertFalse("SECRET" in text, text)
        assertFalse("\tat " in text, text)
    }

    @Test
    fun `init twice does not duplicate lines`(@TempDir dir: Path) {
        AppLog.init(dir)
        AppLog.init(dir)
        Logger.getLogger("downloader.engine.test").info("once")
        val text = logText(dir)
        assertEquals(1, Regex("once").findAll(text).count(), text)
    }

    @Test
    fun `an unreadable meta file is logged and its content is not`(@TempDir dir: Path) {
        val logs = dir.resolve("logs")
        val metas = dir.resolve("metas")
        Files.createDirectories(metas)
        Files.writeString(metas.resolve("bad.json"), "{ \"cookie\": \"SECRET\" not json")
        AppLog.init(logs)
        assertTrue(MetaStore(metas).loadAll().isEmpty())
        val text = logText(logs)
        assertTrue("bad.json" in text, text)
        assertFalse("SECRET" in text, text)
    }
}
