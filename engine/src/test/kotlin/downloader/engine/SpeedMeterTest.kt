package downloader.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class SpeedMeterTest {
    @Test
    fun `bytesPerSec over fake clock is total over window and drops to 0 after window passes`() {
        var t = 0L
        val m = SpeedMeter(windowMs = 3000, now = { t })
        assertEquals(0L, m.bytesPerSec())
        m.add(3000)            // t=0
        t = 1000
        m.add(3000)            // t=1000
        t = 2000
        assertEquals(2000L, m.bytesPerSec())   // 6000 bytes / 3 s
        t = 3500               // the t=0 sample has left the window
        assertEquals(1000L, m.bytesPerSec())
        t = 10_000
        assertEquals(0L, m.bytesPerSec())
    }
}
