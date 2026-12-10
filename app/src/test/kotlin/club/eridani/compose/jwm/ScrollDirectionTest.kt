package club.eridani.compose.jwm

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Surface
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * JWM on Windows reports a wheel turned away from the user (scroll up) as a positive `deltaY`/`deltaLines`, and toward the
 * user (scroll down) as negative (source: JWM WindowWin32.cc, no negation). Compose's `scrollDelta` is the other way round
 * (positive y = content moves up = scroll down). The window used to forward JWM's value unchanged, so the list scrolled backwards.
 */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class)
class ScrollDirectionTest {
    private val ui = Executors.newSingleThreadExecutor { r -> Thread(r, "fake-jwm-main").also { it.isDaemon = true } }
    private fun <T> onUi(body: () -> T): T = ui.submit<T> { body() }.get()

    /** A 200x200 window with a column far taller than the window. */
    private inner class Fixture {
        val surface = Surface.makeRasterN32Premul(200, 200)
        lateinit var state: ScrollState
        val host: ComposeHost = onUi {
            ComposeHost(JWMWindowInfo(), Executor { ui.execute(it) }).also { h ->
                h.scene.size = IntSize(200, 200)
                h.scene.setContent {
                    state = rememberScrollState()
                    Column(Modifier.verticalScroll(state)) { repeat(40) { Column(Modifier.fillMaxWidth().height(50.dp)) {} } }
                }
            }
        }
        fun frames(n: Int = 6) = repeat(n) { onUi { host.render(surface.canvas, System.nanoTime()) }; Thread.sleep(5) }
        /** What the window does for a JWM wheel event with these values. */
        fun wheel(jwmDeltaLines: Float) {
            onUi {
                host.scene.sendPointerEvent(
                    eventType = PointerEventType.Scroll,
                    position = Offset(100f, 100f),
                    scrollDelta = composeScrollDelta(deltaX = 0f, deltaY = jwmDeltaLines * 33f, deltaLines = jwmDeltaLines),
                )
            }
            frames()
        }
        fun position(): Int = onUi { state.value }
    }

    @Test
    fun `wheel toward the user scrolls the list down`() {
        val f = Fixture(); f.frames()
        assertEquals(0, f.position())
        f.wheel(jwmDeltaLines = -3f) // one notch toward the user: JWM sends negative lines
        assertTrue(f.position() > 0, "the list must move down, position=${f.position()}")
    }

    @Test
    fun `wheel away from the user scrolls the list back up`() {
        val f = Fixture(); f.frames()
        f.wheel(-3f); f.wheel(-3f)
        val down = f.position()
        assertTrue(down > 0)
        f.wheel(jwmDeltaLines = 3f) // one notch away from the user
        assertTrue(f.position() < down, "the list must move up, was $down now ${f.position()}")
    }

    @Test
    fun `wheel away from the user at the top does not move the list`() {
        val f = Fixture(); f.frames()
        f.wheel(jwmDeltaLines = 3f)
        assertEquals(0, f.position())
    }
}
