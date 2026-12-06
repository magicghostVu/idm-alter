package downloader.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FormatTest {
    @Test
    fun `size`() {
        assertEquals("0 B", Format.size(0))
        assertEquals("1023 B", Format.size(1023))
        assertEquals("1.5 KB", Format.size(1536))
        assertEquals("5.0 GB", Format.size(5L * 1024 * 1024 * 1024))
        assertEquals("2.0 TB", Format.size(2L * 1024 * 1024 * 1024 * 1024))
    }

    @Test
    fun `speed`() {
        assertEquals("2.4 MB/s", Format.speed(2_500_000))
        assertEquals("0 B/s", Format.speed(0))
    }

    @Test
    fun `eta`() {
        assertEquals("1h 02m", Format.eta(remainingBytes = 3720L * 1000, bps = 1000))
        assertEquals("45s", Format.eta(45_000, 1000))
        assertEquals("5m 07s", Format.eta(307_000, 1000))
        assertEquals("--", Format.eta(1000, 0))
        assertEquals("0s", Format.eta(0, 1000))
    }

    @Test
    fun `percent`() {
        assertEquals(50, Format.percent(50, 100))
        assertNull(Format.percent(1, null))
        assertEquals(100, Format.percent(0, 0))
        assertEquals(100, Format.percent(200, 100))
        assertEquals(0, Format.percent(-5, 100))
        assertEquals(33, Format.percent(1, 3))
    }
}
