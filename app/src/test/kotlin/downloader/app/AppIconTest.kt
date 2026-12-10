package downloader.app

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppIconTest {
    private val resourceBytes get() = javaClass.getResourceAsStream("/icons/app.ico")!!.use { it.readBytes() }

    @Test
    fun `extractToTemp writes a valid ico`(@TempDir dir: Path) {
        val file = assertNotNull(AppIcon.extractToTemp(dir))
        assertTrue(file.isFile)
        val bytes = file.readBytes()
        assertEquals(listOf<Byte>(0, 0, 1, 0), bytes.take(4))
        assertEquals(resourceBytes.size, bytes.size)
    }

    @Test
    fun `extractToTemp returns null when the folder cannot be written`(@TempDir dir: Path) {
        val notAFolder = Files.createFile(dir.resolve("plain-file"))
        assertNull(AppIcon.extractToTemp(notAFolder)) // a file where a folder is expected
        assertNull(AppIcon.extractToTemp(notAFolder.resolve("sub"))) // cannot be created under a file
    }

    @Test
    fun `extractToTemp called twice returns a usable file both times`(@TempDir dir: Path) {
        val first = assertNotNull(AppIcon.extractToTemp(dir))
        val second = assertNotNull(AppIcon.extractToTemp(dir))
        assertEquals(first.length(), second.length())
        assertTrue(second.isFile && second.length() > 0)
    }
}
