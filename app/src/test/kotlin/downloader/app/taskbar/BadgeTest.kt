package downloader.app.taskbar

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BadgeTest {
    private val labels = (1..9).map { it.toString() } + "9+"
    private val white = 0xFFFFFFFF.toInt()
    private val red = 0xFFDC2626.toInt() // RGB(220,38,38)

    private fun px(bmp: IntArray, x: Int, y: Int) = bmp[y * BadgeBitmap.SIZE + x]

    @Test
    fun `label is null for zero and negative counts`() {
        assertNull(BadgeLabel.of(0))
        assertNull(BadgeLabel.of(-1))
        assertNull(BadgeLabel.of(Int.MIN_VALUE))
    }

    @Test
    fun `label is the number from 1 to 9`() {
        for (n in 1..9) assertEquals(n.toString(), BadgeLabel.of(n))
    }

    @Test
    fun `label is 9+ from 10 up, including Int MAX_VALUE`() {
        assertEquals("9+", BadgeLabel.of(10))
        assertEquals("9+", BadgeLabel.of(250))
        assertEquals("9+", BadgeLabel.of(Int.MAX_VALUE))
    }

    @Test
    fun `bitmap has 16 by 16 pixels and transparent corners`() {
        val bmp = BadgeBitmap.render("3")
        assertEquals(256, bmp.size)
        for ((x, y) in listOf(0 to 0, 15 to 0, 0 to 15, 15 to 15)) assertEquals(0, px(bmp, x, y) ushr 24, "corner ($x,$y)")
    }

    @Test
    fun `bitmap draws a red disc with white glyph pixels only`() {
        for (label in labels) {
            val bmp = BadgeBitmap.render(label)
            assertEquals(red, px(bmp, 2, 7), "disc colour for $label")
            val opaque = bmp.filter { it ushr 24 == 0xFF }
            assertTrue(opaque.all { it == red || it == white }, "only red and white for $label")
            assertTrue(opaque.count { it == white } >= 8, "glyph pixels for $label")
        }
    }

    @Test
    fun `different labels give different bitmaps`() {
        val seen = labels.map { BadgeBitmap.render(it).toList() }
        assertEquals(seen.size, seen.toSet().size)
    }

    @Test
    fun `opaque pixels stay inside the disc`() {
        for (label in labels) {
            val bmp = BadgeBitmap.render(label)
            for (y in 0 until 16) for (x in 0 until 16) {
                if (px(bmp, x, y) ushr 24 != 0) assertTrue(hypot(x - 7.5, y - 7.5) <= 8.0, "($x,$y) of $label")
            }
        }
    }

    @Test
    fun `glyph does not touch the edge of the disc`() {
        for (label in labels) {
            val bmp = BadgeBitmap.render(label)
            for (y in 0 until 16) for (x in 0 until 16) {
                if (px(bmp, x, y) == white) assertTrue(hypot(x - 7.5, y - 7.5) <= 7.0, "($x,$y) of $label")
            }
        }
    }

    @Test
    fun `render rejects labels outside the domain`() {
        for (bad in listOf("", "10", "a", "+", "0", "9++")) assertFailsWith<IllegalArgumentException>(bad) { BadgeBitmap.render(bad) }
        assertNotEquals(BadgeBitmap.render("1").toList(), BadgeBitmap.render("7").toList())
    }
}
