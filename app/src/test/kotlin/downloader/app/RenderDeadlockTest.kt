package downloader.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import club.eridani.compose.jwm.ComposeHost
import club.eridani.compose.jwm.JWMWindowInfo
import org.jetbrains.skia.Surface
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertNull

/**
 * Reproduces the "window freezes after Pause" hang: JWM renders on its own thread while the state a download updates
 * changes on background threads. Without renderOnEdt the render thread and the EDT deadlock inside Compose.
 */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class)
class RenderDeadlockTest {
    @Test
    fun `rendering from a non-EDT thread while state changes in the background does not deadlock`() {
        var counter by mutableStateOf(0)
        val host = ComposeHost(JWMWindowInfo())
        val scene = host.scene
        scene.size = IntSize(200, 200)
        scene.setContent {
            val n = counter
            androidx.compose.runtime.key(n) {
            val d by remember { derivedStateOf { n % 7 + counter } }
            Canvas(Modifier.fillMaxSize()) { d.hashCode(); counter.hashCode() }
            }
        }
        val surface = Surface.makeRasterN32Premul(200, 200)

        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val writer = Thread { while (!stop.get()) counter++ }.apply { isDaemon = true; start() }
        val renderer = Thread {
            while (!stop.get()) host.renderOnEdt(surface.canvas, System.nanoTime())
        }.apply { name = "fake-jwm-main"; isDaemon = true; start() }

        val mx = ManagementFactory.getThreadMXBean()
        var deadlocked: String? = null
        val end = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < end && deadlocked == null) {
            Thread.sleep(100)
            mx.findDeadlockedThreads()?.let { ids -> deadlocked = mx.getThreadInfo(ids).joinToString { it.threadName } }
        }
        stop.set(true)
        assertNull(deadlocked, "deadlocked threads: $deadlocked")
    }
}
