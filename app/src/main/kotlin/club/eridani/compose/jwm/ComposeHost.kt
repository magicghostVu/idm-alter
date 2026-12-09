package club.eridani.compose.jwm

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScene
import kotlinx.coroutines.asCoroutineDispatcher
import org.jetbrains.skia.Canvas
import java.util.concurrent.Executor
import javax.swing.SwingUtilities

/**
 * The Compose scene and the frame loop that drives it. Compose runs on the Swing EDT only (see [renderOnEdt]);
 * the frame recomposer dispatches recomposition and effects onto it.
 */
@OptIn(InternalComposeUiApi::class)
class ComposeHost(private val windowInfo: WindowInfo) {
    private val frameRecomposer = FrameRecomposer(Executor { SwingUtilities.invokeLater(it) }.asCoroutineDispatcher())

    private val platformContext = object : PlatformContext by PlatformContext.Empty() {
        override val windowInfo: WindowInfo get() = this@ComposeHost.windowInfo
    }

    init {
        registerSkikoComposeImplementation()
    }

    val scene: ComposeScene = CanvasLayersComposeScene(frameRecomposer = frameRecomposer, platformContext = platformContext)

    /** One frame (recompose, measure/layout, draw) on the EDT; waits for it. Called from JWM's UI thread. */
    fun renderOnEdt(canvas: Canvas, nanoTime: Long) = runOnEdtAndWait {
        frameRecomposer.performFrame(nanoTime)
        scene.measureAndLayout()
        scene.draw(canvas.asComposeCanvas())
    }
}
