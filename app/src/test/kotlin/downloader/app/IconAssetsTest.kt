package downloader.app

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class IconAssetsTest {
    private val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    /** Width and height from the IHDR chunk of a PNG. */
    private fun pngSize(png: ByteArray): Pair<Int, Int> {
        assertTrue(png.copyOfRange(0, 8).contentEquals(pngSignature), "not a PNG")
        val b = ByteBuffer.wrap(png).order(ByteOrder.BIG_ENDIAN)
        return b.getInt(16) to b.getInt(20)
    }

    @Test
    fun `app ico holds PNG images of 16, 32, 48 and 256 pixels`() {
        val ico = assertNotNull(javaClass.getResourceAsStream("/icons/app.ico"), "resource /icons/app.ico is missing").use { it.readBytes() }
        val b = ByteBuffer.wrap(ico).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, b.getShort(0).toInt())
        assertEquals(1, b.getShort(2).toInt())
        val count = b.getShort(4).toInt()
        assertEquals(4, count)
        val sizes = mutableSetOf<Int>()
        for (i in 0 until count) {
            val e = 6 + i * 16
            val size = (b.get(e).toInt() and 0xFF).let { if (it == 0) 256 else it }
            assertEquals(size, (b.get(e + 1).toInt() and 0xFF).let { if (it == 0) 256 else it })
            assertEquals(1, b.getShort(e + 4).toInt())
            assertEquals(32, b.getShort(e + 6).toInt())
            val length = b.getInt(e + 8)
            val offset = b.getInt(e + 12)
            val png = ico.copyOfRange(offset, offset + length)
            assertEquals(size to size, pngSize(png))
            sizes += size
        }
        assertEquals(setOf(16, 32, 48, 256), sizes)
    }

    @Test
    fun `extension manifest declares icons that exist at the declared size`() {
        val ext = Path.of("..", "extension") // gradle runs the app tests with app/ as working directory
        val manifest = Json.parseToJsonElement(Files.readString(ext.resolve("manifest.json"))).jsonObject
        val icons = manifest["icons"]?.jsonObject ?: error("manifest has no icons")
        val actionIcons = manifest["action"]!!.jsonObject["default_icon"]?.jsonObject ?: error("action has no default_icon")
        assertEquals(setOf("16", "48", "128"), icons.keys)
        assertEquals(icons.mapValues { it.value.jsonPrimitive.content }, actionIcons.mapValues { it.value.jsonPrimitive.content })
        for ((size, path) in icons) {
            val file = ext.resolve(path.jsonPrimitive.content)
            assertTrue(Files.isRegularFile(file), "missing $file")
            assertEquals(size.toInt() to size.toInt(), pngSize(Files.readAllBytes(file)))
        }
    }
}
