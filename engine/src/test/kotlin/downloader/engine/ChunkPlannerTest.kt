package downloader.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChunkPlannerTest {
    private val mib = 1024L * 1024

    @Test
    fun `plan 10 MiB in 4 is four contiguous equal chunks`() {
        val c = ChunkPlanner.plan(10 * mib, 4)
        assertEquals(4, c.size)
        assertEquals(Chunk(0, 2_621_439, 0), c[0])
        assertEquals(Chunk(2_621_440, 5_242_879, 2_621_440), c[1])
        assertEquals(10 * mib - 1, c.last().end)
    }

    @Test
    fun `plan 3 MiB uses ceil(3 over 2) = 2 chunks`() {
        assertEquals(2, ChunkPlanner.plan(3 * mib, 4).size)
    }

    @Test
    fun `plan 100 bytes is one chunk`() {
        assertEquals(listOf(Chunk(0, 99, 0)), ChunkPlanner.plan(100, 4))
    }

    @Test
    fun `plan zero is empty`() {
        assertTrue(ChunkPlanner.plan(0, 4).isEmpty())
    }

    @Test
    fun `plan above 4 GiB has no overflow`() {
        val total = 10L * 1024 * mib
        val c = ChunkPlanner.plan(total, 4)
        assertEquals(4, c.size)
        assertEquals(total - 1, c.last().end)
        assertTrue(c.all { it.start >= 0 && it.end >= it.start && it.pos == it.start })
        assertEquals(total, c.sumOf { it.end - it.start + 1 })
    }

    @Test
    fun `property chunks are contiguous non overlapping and sum to total`() {
        for (total in 1L..5000L) for (n in 1..16) {
            val c = ChunkPlanner.plan(total, n, minChunk = 1)
            assertEquals(minOf(n.toLong(), total).toInt(), c.size, "total=$total n=$n")
            assertEquals(0L, c.first().start)
            assertEquals(total - 1, c.last().end)
            c.zipWithNext { a, b -> assertEquals(a.end + 1, b.start, "total=$total n=$n") }
            assertEquals(total, c.sumOf { it.end - it.start + 1 })
            assertTrue(c.all { it.end >= it.start })
        }
    }
}
