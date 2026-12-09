package club.eridani.compose.jwm

import androidx.compose.foundation.LocalContextMenuRepresentation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import club.eridani.compose.jwm.component.LightJWMContextMenuRepresentation
import club.eridani.compose.jwm.skia.*
import io.github.humbleui.jwm.*
import org.jetbrains.skia.Color
import java.awt.Container
import java.awt.GraphicsConfiguration
import java.awt.GraphicsEnvironment
import java.util.function.Consumer
import java.awt.event.KeyEvent as AwtKeyEvent



@OptIn(InternalComposeUiApi::class)
open class ApplicationWindow(
    val onClose: ApplicationWindow.() -> Unit = { windowState?.isMinimized = true },
    val title: String = "JWMWindow",
    val winSize: IntSize = IntSize(800, 600),
    val winPos: IntSize = IntSize(0, 0),
    val content: @Composable () -> Unit
) : Consumer<Event> {

    val windowInfo = JWMWindowInfo()

    private val host = ComposeHost(windowInfo)
    val composeScene get() = host.scene

    val container = object : Container() {
        /*init{
            val toolkit = Toolkit.getDefaultToolkit()
            val appname = toolkit.javaClass
            val name = appname.getDeclaredField("awtAppClassName")
            name.trySetAccessible()
            name.set(toolkit, "Test")
        }*/
        override fun getX(): Int {
            return window.contentRectAbsolute.left
        }

        override fun getY(): Int {
            return window.contentRectAbsolute.top
        }

        override fun getGraphicsConfiguration(): GraphicsConfiguration {
            return GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
        }

    }

    fun getBounds(): IntSize{
       return IntSize(container.graphicsConfiguration.bounds.width, container.graphicsConfiguration.bounds.height)
    }

    val window = App.makeWindow()

    fun setPos(x: Int, y: Int){
        window.setWindowPosition(x,y)
    }
    init {
        window.setTitle(title)
        composeScene.setContent { BasicSetup(this@ApplicationWindow, content) }
    }

    private var lastEventMouseMove = EventMouseMove(0, 0, 0, 0, 0, 0)


    var windowState: WindowState? = null

    init {
        window.eventListener = this

        updateConstrain()
        window.layer = createPlatformLayer()
        window.setVisible(true)
        window.setTextInputEnabled(true)
        window.setWindowSize(winSize.width, winSize.height)
        window.setWindowPosition(winPos.width, winPos.height)
    }


    fun currentMousePos() = Offset(lastEventMouseMove.x.toFloat(), lastEventMouseMove.y.toFloat())

    private fun updateConstrain() {
        windowState?.size = DpSize(window.windowRect.width.dp, window.windowRect.height.dp)
        val size = IntSize(maxOf(0, window.contentRect.width), maxOf(0, window.contentRect.height))
        onEdt { composeScene.size = size }

    }


    override fun accept(e: Event) {
        when (e) {
            is EventWindowFocusIn -> windowInfo.isWindowFocused = true
            is EventWindowFocusOut -> windowInfo.isWindowFocused = false

            is EventFrame -> { window.requestFrame()}
            is EventFrameSkia -> {
                host.renderOnEdt(e.surface.canvas.clear(Color.WHITE), System.nanoTime())
            }
            is EventWindowResize -> {
                updateConstrain()
            }
            is EventWindowCloseRequest -> onClose()

            is EventWindowMove -> windowState?.position = WindowPosition(e.windowLeft.dp, e.windowTop.dp)

            is EventWindowRestore -> {
                windowState?.apply {
                    isMinimized = false
                    placement = WindowPlacement.Floating
                }
            }

            is EventWindowMaximize -> {
                windowState?.apply {
                    isMinimized = false
                    placement = WindowPlacement.Maximized
                }
            }

            is EventWindowMinimize -> {
                windowState?.apply {
                    isMinimized = true
                    placement = WindowPlacement.Floating
                }
            }

            // Compose is only touched on the EDT (see renderOnEdt); positions are read here on the JWM thread.
            is EventMouseButton -> {
                val pos = currentMousePos()
                onEdt {
                    composeScene.sendPointerEvent(
                        eventType = if (e.isPressed) PointerEventType.Press else PointerEventType.Release,
                        position = pos,
                        buttons = if (e.isPressed) PointerButtons(e.button._mask) else null
                    )
                }
            }
            is EventMouseMove -> {
                lastEventMouseMove = e
                onEdt {
                    composeScene.sendPointerEvent(
                        eventType = PointerEventType.Move,
                        position = Offset(e.x.toFloat(), e.y.toFloat()),
                    )
                }
            }
            is EventMouseScroll -> {
                val pos = currentMousePos()
                onEdt {
                    composeScene.sendPointerEvent(
                        eventType = PointerEventType.Scroll,
                        position = pos,
                        scrollDelta = Offset(
                            x = if (e.deltaX != 0f) e.deltaLines else 0f,
                            y = if (e.deltaY != 0f) e.deltaLines else 0f,
                        )
                    )
                }
            }
            is EventTextInput -> onEdt {
                e.text.forEach {
                    composeScene.sendKeyEvent(
                        JWMAWTKeyEvent(
                                container,
                                AwtKeyEvent.KEY_TYPED,
                                System.nanoTime(),
                                0,
                                0,
                                it,
                                AwtKeyEvent.KEY_LOCATION_UNKNOWN
                            ).toCompose()
                    )
                }
            }

            is EventKey -> onEdt {
                composeScene.sendKeyEvent(
                    JWMAWTKeyEvent(
                            container,
                            if (e.isPressed) AwtKeyEvent.KEY_PRESSED else AwtKeyEvent.KEY_RELEASED,
                            System.nanoTime(),
                            jwmModifier2awt(e._modifiers),
                            jwmKeyToAWTKey(e.key),
                            location = AwtKeyEvent.KEY_LOCATION_STANDARD
                        ).toCompose()
                )
            }

        }
    }

}

private fun createPlatformLayer(): Layer {
    return when (Platform.CURRENT ?: return runCatching { LayerGLSkia() }.getOrElse { LayerRasterSkia() }) {
        Platform.WINDOWS -> runCatching { runCatching { LayerD3D12Skia() }.getOrElse { LayerGLSkia() } }.getOrElse { LayerRasterSkia() }
        //Platform.WINDOWS -> { LayerRasterSkia() }
        //Platform.MACOS -> runCatching { runCatching { LayerMetalSkia() }.getOrElse { LayerGLSkia() } }.getOrElse { LayerRasterSkia() }
        Platform.MACOS -> runCatching { LayerMetalSkia() }.getOrElse { LayerGLSkia() }
        Platform.X11 -> runCatching { LayerGLSkia() }.getOrElse { LayerRasterSkia() }
    }
}


@Composable
private fun BasicSetup(window: ApplicationWindow, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalWindowInfo provides window.windowInfo,
        LocalApplicationWindow provides window,
        LocalContextMenuRepresentation provides LightJWMContextMenuRepresentation,
        content = content
    )
}

/** Compose 1.13 wraps its own key event type, so an AWT event is converted by hand (same mapping as Compose's own AWT conversion). */
@OptIn(InternalComposeUiApi::class)
private fun AwtKeyEvent.toCompose(): KeyEvent = KeyEvent(
    key = Key(keyCode, if (keyLocation == AwtKeyEvent.KEY_LOCATION_UNKNOWN) AwtKeyEvent.KEY_LOCATION_STANDARD else keyLocation),
    type = when (id) {
        AwtKeyEvent.KEY_PRESSED -> KeyEventType.KeyDown
        AwtKeyEvent.KEY_RELEASED -> KeyEventType.KeyUp
        else -> KeyEventType.Unknown
    },
    codePoint = keyChar.code,
    isCtrlPressed = isControlDown,
    isMetaPressed = isMetaDown,
    isAltPressed = isAltDown,
    isShiftPressed = isShiftDown,
    nativeEvent = this,
)
