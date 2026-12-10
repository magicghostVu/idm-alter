package downloader.app.taskbar

import kotlin.math.hypot

/**
 * The badge picture: a red disc with the label in a 5x7 pixel font, drawn by hand so nothing depends on AWT fonts
 * (the native exe has no font setup for it) and the result is the same on every machine.
 */
object BadgeBitmap {
    const val SIZE = 16

    private const val RED = 0xFFDC2626.toInt() // RGB(220,38,38)
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val GLYPH_W = 5
    private const val GLYPH_H = 7

    // '#' = white pixel; each glyph is 7 rows of 5 columns ('+' is a 5x5 cross placed one row down).
    private val glyphs: Map<Char, List<String>> = mapOf(
        '0' to listOf(".###.", "#...#", "#..##", "#.#.#", "##..#", "#...#", ".###."),
        '1' to listOf("..#..", ".##..", "..#..", "..#..", "..#..", "..#..", ".###."),
        '2' to listOf(".###.", "#...#", "....#", "...#.", "..#..", ".#...", "#####"),
        '3' to listOf("####.", "....#", "....#", ".###.", "....#", "....#", "####."),
        '4' to listOf("...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#."),
        '5' to listOf("#####", "#....", "####.", "....#", "....#", "#...#", ".###."),
        '6' to listOf("..##.", ".#...", "#....", "####.", "#...#", "#...#", ".###."),
        '7' to listOf("#####", "....#", "...#.", "..#..", ".#...", ".#...", ".#..."),
        '8' to listOf(".###.", "#...#", "#...#", ".###.", "#...#", "#...#", ".###."),
        '9' to listOf(".###.", "#...#", "#...#", ".####", "....#", "...#.", ".##.."),
        '+' to listOf(".....", "..#..", "..#..", "#####", "..#..", "..#..", "....."),
    )

    /** Row-major ARGB (not premultiplied), [SIZE] x [SIZE]. [label] is one digit 1..9 or "9+" (what [BadgeLabel.of] returns). */
    fun render(label: String): IntArray {
        require(label in VALID) { "not a badge label" }
        val pixels = IntArray(SIZE * SIZE)
        val centre = (SIZE - 1) / 2.0
        for (y in 0 until SIZE) for (x in 0 until SIZE) {
            if (hypot(x - centre, y - centre) <= SIZE / 2.0) pixels[y * SIZE + x] = RED
        }
        val width = label.length * GLYPH_W + (label.length - 1)
        var left = (SIZE - width) / 2
        val top = (SIZE - GLYPH_H) / 2
        for (ch in label) {
            val rows = glyphs.getValue(ch)
            for (gy in 0 until GLYPH_H) for (gx in 0 until GLYPH_W) {
                if (rows[gy][gx] == '#') pixels[(top + gy) * SIZE + left + gx] = WHITE
            }
            left += GLYPH_W + 1
        }
        return pixels
    }

    private val VALID = (1..9).map { it.toString() }.toSet() + "9+"
}
