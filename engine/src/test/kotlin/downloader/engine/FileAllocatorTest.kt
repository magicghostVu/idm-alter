package downloader.engine

import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FileAllocatorTest {
    @Test
    fun `allocate creates file of exact size`(@TempDir dir: Path) {
        for (size in listOf(1024L * 1024, 0L)) {
            val p = dir.resolve("f$size")
            FileAllocator.allocate(p, size).use { assertEquals(size, it.size()) }
            assertEquals(size, Files.size(p))
        }
    }

    @Test
    fun `allocate throws InsufficientSpaceException and creates no file`(@TempDir dir: Path) {
        val p = dir.resolve("big")
        val e = assertFailsWith<InsufficientSpaceException> { FileAllocator.allocate(p, 1000) { 10L } }
        assertEquals(1000L, e.needed)
        assertEquals(10L, e.available)
        assertFalse(Files.exists(p))
    }

    @Test
    fun `allocate refuses to overwrite an existing file`(@TempDir dir: Path) {
        val p = dir.resolve("x")
        Files.writeString(p, "keep")
        assertFailsWith<IOException> { FileAllocator.allocate(p, 10) }
        assertEquals("keep", Files.readString(p))
    }

    @Test
    fun `openExisting rejects wrong size and missing file`(@TempDir dir: Path) {
        val p = dir.resolve("x")
        assertFailsWith<IOException> { FileAllocator.openExisting(p, 10) }
        FileAllocator.allocate(p, 10).close()
        assertFailsWith<IOException> { FileAllocator.openExisting(p, 11) }
        FileAllocator.openExisting(p, 10).use { assertEquals(10L, it.size()) }
    }

    @Test
    fun `positional writes at far offset read back identical`(@TempDir dir: Path) {
        val p = dir.resolve("x")
        val size = 8L * 1024 * 1024
        FileAllocator.allocate(p, size).use { fc ->
            fc.write(ByteBuffer.wrap("tail".toByteArray()), size - 4)
            fc.write(ByteBuffer.wrap("head".toByteArray()), 0)
        }
        val bytes = Files.readAllBytes(p)
        assertEquals(size.toInt(), bytes.size)
        assertEquals("head", String(bytes, 0, 4))
        assertEquals("tail", String(bytes, bytes.size - 4, 4))
        assertTrue(bytes.slice(4 until bytes.size - 4).all { it == 0.toByte() })
    }
}
