package downloader.app.taskbar

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BadgeControllerTest {
    private class RecordingSink(private val failWith: Exception? = null) : BadgeSink {
        val calls = CopyOnWriteArrayList<String?>()
        override fun show(label: String?) {
            calls += label
            failWith?.let { throw it }
        }
    }

    private suspend fun awaitTrue(what: String, cond: () -> Boolean) {
        try { withTimeout(10_000) { while (!cond()) delay(5) } } catch (e: Exception) { throw AssertionError("timed out waiting for: $what") }
    }

    private fun <T> withScope(body: suspend (CoroutineScope) -> T): T {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try { return runBlocking { body(scope) } } finally { scope.cancel() }
    }

    @Test
    fun `shows the label for a count and null for zero`() = withScope { scope ->
        val counts = MutableStateFlow(0)
        val sink = RecordingSink()
        BadgeController(counts, sink, scope) {}.start()
        delay(50)
        assertTrue(sink.calls.isEmpty(), "nothing is shown while nothing runs")
        counts.value = 3
        awaitTrue("label 3") { sink.calls.toList() == listOf<String?>("3") }
        counts.value = 0
        awaitTrue("badge removed") { sink.calls.toList() == listOf("3", null) }
    }

    @Test
    fun `equal consecutive labels reach the sink once`() = withScope { scope ->
        val counts = MutableStateFlow(0)
        val sink = RecordingSink()
        BadgeController(counts, sink, scope) {}.start()
        counts.value = 10
        awaitTrue("first 9+") { sink.calls.isNotEmpty() }
        counts.value = 11; delay(30); counts.value = 12; delay(30)
        counts.value = 0
        awaitTrue("removed") { sink.calls.toList() == listOf("9+", null) }
    }

    @Test
    fun `a quick 0 to 3 to 0 ends with null as the last call`() = withScope { scope ->
        val counts = MutableStateFlow(0)
        val sink = RecordingSink()
        BadgeController(counts, sink, scope) {}.start()
        counts.value = 3
        awaitTrue("label 3") { sink.calls.isNotEmpty() }
        repeat(50) { counts.value = if (it % 2 == 0) 0 else 3 }
        counts.value = 0
        awaitTrue("badge removed") { sink.calls.lastOrNull() == null && sink.calls.isNotEmpty() }
        delay(50)
        assertNull(sink.calls.last(), "no stale badge after the final 0")
    }

    @Test
    fun `a sink that throws is logged once and not called again, the controller keeps running`() = withScope { scope ->
        val counts = MutableStateFlow(0)
        val sink = RecordingSink(failWith = IllegalStateException("HRESULT 0x80004005"))
        val logged = CopyOnWriteArrayList<String>()
        val job: Job = BadgeController(counts, sink, scope) { logged += it }.start()
        counts.value = 2
        awaitTrue("first failure") { logged.isNotEmpty() }
        counts.value = 0; delay(30); counts.value = 5; delay(30)
        assertEquals(listOf("IllegalStateException"), logged.toList(), "class name once, never the message")
        assertEquals(1, sink.calls.size)
        assertTrue(job.isActive)
    }

    @Test
    fun `cancelling the scope stops the controller`() = withScope { scope ->
        val counts = MutableStateFlow(0)
        val sink = RecordingSink()
        val inner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val job = BadgeController(counts, sink, inner) {}.start()
        counts.value = 1
        awaitTrue("label 1") { sink.calls.isNotEmpty() }
        inner.cancel()
        awaitTrue("job cancelled") { job.isCancelled }
        counts.value = 4; delay(50)
        assertEquals(listOf<String?>("1"), sink.calls.toList())
        assertFalse(job.isActive)
    }
}
