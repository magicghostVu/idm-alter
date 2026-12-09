package downloader.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import club.eridani.compose.jwm.ComposeHost
import club.eridani.compose.jwm.JWMWindowInfo
import org.jetbrains.skia.Surface
import java.lang.management.ManagementFactory
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Compose runs on JWM's UI thread only (no Swing EDT). A plain thread stands in for JWM's: it runs the frames, and its
 * queue is the ComposeHost executor (`App.runOnUIThread` in the app). State changes come from background threads, as
 * download progress does. Guards against the old hang ("window freezes after Pause": two threads taking the Compose
 * locks in opposite orders) and against any composition or draw leaving the UI thread.
 */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class)
class SingleUiThreadTest {
    @Test
    fun `compose stays on one UI thread while state changes in the background`() {
        val queue = LinkedBlockingQueue<Runnable>()
        val running = AtomicBoolean(true)
        val ui = Thread { while (running.get()) queue.poll(50, TimeUnit.MILLISECONDS)?.run() }
            .apply { name = "fake-jwm-main"; isDaemon = true; start() }

        var counter by mutableStateOf(0)
        val seenByDraw = AtomicInteger(-1)
        val frames = AtomicInteger(0)
        val failure = AtomicReference<Throwable?>(null)
        val drawThreads = CopyOnWriteArraySet<Thread>()
        val surface = Surface.makeRasterN32Premul(200, 200)

        lateinit var host: ComposeHost
        val ready = CountDownLatch(1)
        queue.put(Runnable {
            try {
                host = ComposeHost(JWMWindowInfo(), Executor { queue.put(it) })
                host.scene.size = IntSize(200, 200)
                host.scene.setContent {
                    val n = counter
                    key(n) {
                        val d by remember { derivedStateOf { n % 7 + counter } }
                        Canvas(Modifier.fillMaxSize()) {
                            d.hashCode()
                            seenByDraw.set(counter)
                            drawThreads += Thread.currentThread()
                        }
                    }
                }
            } catch (t: Throwable) { failure.set(t) } finally { ready.countDown() }
        })
        ready.await()
        failure.get()?.let { throw it }

        // JWM-like frame pump: one frame per tick, on the UI thread
        val stopFrames = AtomicBoolean(false)
        fun postFrame() {
            queue.put(Runnable {
                try {
                    host.render(surface.canvas, System.nanoTime())
                    frames.incrementAndGet()
                } catch (t: Throwable) { failure.set(t) }
                if (!stopFrames.get()) { Thread.sleep(1); postFrame() }
            })
        }
        postFrame()

        val stopWriters = AtomicBoolean(false)
        val writers = (1..3).map { Thread { while (!stopWriters.get()) { counter++; Thread.sleep(1) } }.apply { isDaemon = true; start() } }

        val mx = ManagementFactory.getThreadMXBean()
        var deadlocked: String? = null
        val end = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < end && deadlocked == null) {
            Thread.sleep(100)
            mx.findDeadlockedThreads()?.let { ids -> deadlocked = mx.getThreadInfo(ids).joinToString { it.threadName } }
        }
        stopWriters.set(true)
        writers.forEach { it.join(2000) }
        val framesAtStop = frames.get()
        // liveness: once the writers stop, the drawn value must catch up with the final counter
        val final = counter
        val catchUp = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < catchUp && seenByDraw.get() != final) Thread.sleep(20)
        val seen = seenByDraw.get()
        stopFrames.set(true)
        running.set(false)

        assertNull(deadlocked, "deadlocked threads: $deadlocked")
        assertNull(failure.get(), "exception on the UI thread: ${failure.get()}")
        assertTrue(framesAtStop > 20, "UI thread starved: only $framesAtStop frames in 5 s")
        assertEquals(final, seen, "composition did not catch up with the final state")
        assertEquals(setOf(ui), drawThreads.toSet(), "draw ran off the UI thread: ${drawThreads.map { it.name }}")
    }
}
