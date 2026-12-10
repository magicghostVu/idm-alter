package downloader.app.taskbar

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The pure parts of the Windows badge. The COM/GDI calls themselves are checked on the native exe. */
class WindowsTaskbarBadgeTest {
    // windows titled "Downloader", in Z order: 100 (Explorer, pid 5), 200 (ours, pid 9), 300 (another program, pid 7)
    private val order = listOf(100L, 200L, 300L)
    private val pids = mapOf(100L to 5, 200L to 9, 300L to 7)
    private fun nextIn(list: List<Long>): (Long) -> Long = { prev -> if (prev == 0L) list.firstOrNull() ?: 0L else list.getOrNull(list.indexOf(prev) + 1) ?: 0L }

    @Test
    fun `findOwnWindow skips a foreign window with the same title`() {
        assertEquals(200L, findOwnWindow(nextIn(order), { pids.getValue(it) }, ownPid = 9))
    }

    @Test
    fun `findOwnWindow returns null when only foreign windows exist or there are none`() {
        assertNull(findOwnWindow(nextIn(order), { pids.getValue(it) }, ownPid = 42))
        assertNull(findOwnWindow(nextIn(emptyList()), { error("no windows") }, ownPid = 9))
    }

    @Test
    fun `findOwnWindow gives up after 64 steps on a cycling next`() {
        var calls = 0
        val result = findOwnWindow({ calls++; 1L }, { 5 }, ownPid = 9)
        assertNull(result)
        assertTrue(calls <= 64, "next was called $calls times")
    }

    @Test
    fun `toBgra swaps red and blue and keeps alpha`() {
        val argb = intArrayOf(0x80112233.toInt(), 0xFFAABBCC.toInt())
        val bgra = toBgra(argb)
        assertEquals(listOf(0x33, 0x22, 0x11, 0x80, 0xCC, 0xBB, 0xAA, 0xFF), bgra.map { it.toInt() and 0xFF })
    }
}
