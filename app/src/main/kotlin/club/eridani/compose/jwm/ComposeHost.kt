package club.eridani.compose.jwm

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScene
import io.github.humbleui.jwm.App
import kotlinx.coroutines.asCoroutineDispatcher
import org.jetbrains.skia.Canvas
import java.util.concurrent.Executor

/**
 * The Compose scene and the frame loop that drives it. Compose runs on JWM's UI thread only, with no Swing EDT:
 * JWM delivers input and frames on that thread, and [uiExecutor] (default `App.runOnUIThread`) runs recomposition and
 * effects on it too. Everything that touches [scene] or calls [render] must already be on that thread; state changes
 * from other threads are fine (they are applied through the recomposer's dispatcher).
 *
 * [uiExecutor] is a parameter so tests can stand in a plain thread for JWM's.
 */
@OptIn(InternalComposeUiApi::class)
class ComposeHost(
    private val windowInfo: WindowInfo,
    uiExecutor: Executor = Executor { App.runOnUIThread(it) },
) {
    private val frameRecomposer = FrameRecomposer(uiExecutor.asCoroutineDispatcher())

    private val platformContext = object : PlatformContext by PlatformContext.Empty() {
        override val windowInfo: WindowInfo get() = this@ComposeHost.windowInfo
    }

    init {
        registerSkikoComposeImplementation()
    }

    val scene: ComposeScene = CanvasLayersComposeScene(frameRecomposer = frameRecomposer, platformContext = platformContext)

    /** One frame (recompose, measure/layout, draw), on the calling thread, which must be JWM's UI thread. */
    fun render(canvas: Canvas, nanoTime: Long) {
        frameRecomposer.performFrame(nanoTime)
        scene.measureAndLayout()
        scene.draw(canvas.asComposeCanvas())
    }
}
