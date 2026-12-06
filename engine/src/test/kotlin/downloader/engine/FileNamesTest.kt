package downloader.engine

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class FileNamesTest {
    @Test
    fun `suggest prefers content disposition`() {
        assertEquals("a b.zip", FileNames.suggest("attachment; filename=\"a b.zip\"", "http://x/y/z.bin"))
        assertEquals("đại.zip", FileNames.suggest("attachment; filename*=UTF-8''%C4%91%E1%BA%A1i.zip", "http://x/y/z.bin"))
    }

    @Test
    fun `filename star wins over filename`() {
        assertEquals(
            "real.zip",
            FileNames.suggest("attachment; filename=\"fallback.zip\"; filename*=UTF-8''real.zip", "http://x/z.bin"),
        )
    }

    @Test
    fun `suggest falls back to last url segment, decoded`() {
        assertEquals("f g.iso", FileNames.suggest(null, "http://x/dir/f%20g.iso?token=1"))
        assertEquals("download", FileNames.suggest(null, "http://x/dir/"))
        assertEquals("download", FileNames.suggest(null, "http://x"))
    }

    @Test
    fun `hostile content disposition is sanitised`() {
        assertEquals("x", FileNames.suggest("attachment; filename=\"..\\..\\x\"", "http://x/y"))
    }

    @Test
    fun `sanitize strips path parts and illegal chars`() {
        assertEquals("evil.exe", FileNames.sanitize("..\\..\\evil.exe"))
        assertEquals("evil.exe", FileNames.sanitize("../../evil.exe"))
        assertEquals("x.dll", FileNames.sanitize("C:\\Windows\\x.dll"))
        assertEquals("a_b__c_d_.txt", FileNames.sanitize("a<b>:c|d?.txt"))
        assertEquals("file", FileNames.sanitize("file. . "))
        assertEquals("download", FileNames.sanitize(""))
        assertEquals("download", FileNames.sanitize("..."))
    }

    @Test
    fun `sanitize avoids reserved names`() {
        assertEquals("_CON", FileNames.sanitize("CON"))
        assertEquals("_nul.txt", FileNames.sanitize("nul.txt"))
        assertEquals("_COM1.log", FileNames.sanitize("COM1.log"))
    }

    @Test
    fun `unicode kept`() {
        assertEquals("tệp Việt.pdf", FileNames.sanitize("tệp Việt.pdf"))
    }

    @Test
    fun `uniqueIn adds counter`(@TempDir dir: Path) {
        assertEquals(dir.resolve("f.zip"), FileNames.uniqueIn(dir, "f.zip"))
        Files.createFile(dir.resolve("f.zip"))
        assertEquals(dir.resolve("f (1).zip"), FileNames.uniqueIn(dir, "f.zip"))
        Files.createFile(dir.resolve("f (1).zip"))
        assertEquals(dir.resolve("f (2).zip"), FileNames.uniqueIn(dir, "f.zip"))
    }

    @Test
    fun `uniqueIn handles extensionless names`(@TempDir dir: Path) {
        Files.createFile(dir.resolve("f"))
        assertEquals(dir.resolve("f (1)"), FileNames.uniqueIn(dir, "f"))
    }
}
