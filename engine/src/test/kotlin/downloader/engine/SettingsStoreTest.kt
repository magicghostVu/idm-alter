package downloader.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class SettingsStoreTest {
    private fun store(dir: Path) = SettingsStore(dir.resolve("settings.json"))

    @Test
    fun `missing file loads the default folder`(@TempDir dir: Path) {
        assertEquals(SettingsStore.defaultDownloadDir(), store(dir).load().downloadDir)
    }

    @Test
    fun `save then load round-trips a path with spaces and non-ASCII characters`(@TempDir dir: Path) {
        val folder = dir.resolve("Tải về").resolve("my files").toString()
        store(dir).save(Settings(folder))
        assertEquals(folder, store(dir).load().downloadDir)
        assertFalse(Files.exists(dir.resolve("settings.json.tmp")), "temp file must not be left behind")
    }

    @Test
    fun `corrupt file, blank dir, relative dir and empty object all load the default`(@TempDir dir: Path) {
        val file = dir.resolve("settings.json")
        for (content in listOf("not json {", "", """{"downloadDir":""}""", """{"downloadDir":"relative\\x"}""", """{"downloadDir":"C:\\a|b"}""", "{}")) {
            Files.writeString(file, content)
            assertEquals(SettingsStore.defaultDownloadDir(), store(dir).load().downloadDir, "content: $content")
        }
    }

    @Test
    fun `unknown keys in the file are ignored`(@TempDir dir: Path) {
        val folder = dir.resolve("d").toString()
        Files.writeString(dir.resolve("settings.json"), """{"downloadDir":${kotlinx.serialization.json.JsonPrimitive(folder)},"future":1}""")
        assertEquals(folder, store(dir).load().downloadDir)
    }

    @Test
    fun `save creates the parent directory`(@TempDir dir: Path) {
        val file = dir.resolve("a").resolve("settings.json")
        SettingsStore(file).save(Settings(dir.toString()))
        assertTrue(Files.exists(file))
    }
}
