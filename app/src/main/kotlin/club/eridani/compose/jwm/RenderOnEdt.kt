package club.eridani.compose.jwm

import java.lang.reflect.InvocationTargetException
import javax.swing.SwingUtilities

/**
 * Renders one frame on the Swing EDT and waits for it.
 *
 * JWM calls us on its own UI thread, but Compose Desktop applies snapshot changes (GlobalSnapshotManager,
 * Dispatchers.Main = Swing EDT) on the EDT. Rendering on a different thread lets the two take the BroadcastFrameClock
 * lock and the SnapshotStateObserver lock in opposite orders, which deadlocks the window (seen as a frozen app after
 * a state change from a background thread). Compose Desktop itself renders on the EDT, so we do the same.
 */
fun runOnEdtAndWait(block: () -> Unit) {
    if (SwingUtilities.isEventDispatchThread()) return block()
    try {
        SwingUtilities.invokeAndWait(block)
    } catch (e: InvocationTargetException) {
        throw e.cause ?: e
    }
}

/** Runs [block] on the EDT without waiting (input events and size changes arriving on the JWM thread). Keeps order with [runOnEdtAndWait]. */
fun onEdt(block: () -> Unit) {
    if (SwingUtilities.isEventDispatchThread()) block() else SwingUtilities.invokeLater(block)
}
