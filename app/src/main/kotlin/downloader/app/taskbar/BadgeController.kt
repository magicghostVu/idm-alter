package downloader.app.taskbar

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Where the badge is shown. [show] must return quickly (it runs in the collecting coroutine) and may throw; null removes the badge. */
interface BadgeSink {
    fun show(label: String?)
}

/**
 * Follows the number of running downloads and tells [sink] only when the label changes. Nothing is sent while nothing is
 * shown and the count is 0. The first failure of the sink is reported once through [log] (class name only: an exception
 * message can hold paths) and the sink is not called again, so a broken Windows call costs the badge, never the app.
 */
class BadgeController(
    private val counts: Flow<Int>,
    private val sink: BadgeSink,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
) {
    fun start(): Job = scope.launch {
        var shown: String? = null
        var broken = false
        counts.collect { count ->
            val label = BadgeLabel.of(count)
            if (broken || label == shown) return@collect
            try {
                sink.show(label)
                shown = label
            } catch (e: Exception) {
                broken = true
                log(e.javaClass.simpleName)
            }
        }
    }
}
