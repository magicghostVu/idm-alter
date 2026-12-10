package downloader.app.taskbar

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.logging.Logger

/**
 * Walks the top-level windows with [title] (`next(0)` is the first one, `next(previous)` the one after it, 0 = no more)
 * and returns the first that belongs to our process. Matching the title alone is not enough: an Explorer window of a
 * folder called "Downloader" has the same title. Stops after 64 calls to [next].
 */
fun findOwnWindow(next: (previous: Long) -> Long, pidOf: (window: Long) -> Int, ownPid: Int): Long? {
    var window = next(0L)
    var calls = 1
    while (window != 0L && calls < 64) {
        if (pidOf(window) == ownPid) return window
        window = next(window)
        calls++
    }
    return if (window != 0L && pidOf(window) == ownPid) window else null
}

/** ARGB ints to the BGRA byte order Windows bitmaps use (alpha kept, red and blue swapped). */
fun toBgra(argb: IntArray): ByteArray {
    val out = ByteArray(argb.size * 4)
    for ((i, p) in argb.withIndex()) {
        out[i * 4] = p.toByte()               // blue
        out[i * 4 + 1] = (p shr 8).toByte()   // green
        out[i * 4 + 2] = (p shr 16).toByte()  // red
        out[i * 4 + 3] = (p ushr 24).toByte() // alpha
    }
    return out
}

/** A Windows call returned a failure HRESULT or a null handle. Only the number is kept: it is safe for the log. */
class BadgeCallException(val hresult: Int, what: String) : RuntimeException(what)

/**
 * The taskbar overlay badge, through `ITaskbarList3::SetOverlayIcon`. COM is called with Java's FFM API (no JNI, no extra DLL)
 * from one dedicated thread that owns everything COM-related (apartment, interface pointer, icon handles). [show] only queues
 * the work, so the caller never waits; the first call waits (up to [windowWaitMs]) for our window to exist. A failure is
 * logged once and turns the badge off for the rest of the run.
 */
class WindowsTaskbarBadge(
    private val windowTitle: String = "Downloader",
    private val windowWaitMs: Long = 10_000,
) : BadgeSink, AutoCloseable {
    private val log = Logger.getLogger("downloader.app.taskbar")
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "taskbar-badge").also { it.isDaemon = true } }

    @Volatile private var broken = false
    private var win: Win? = null // touched on the worker thread only
    private var target: Target? = null // same
    private var icon: MemorySegment? = null // same: the HICON currently shown
    private var reported = false // same

    override fun show(label: String?) {
        if (broken) return
        worker.execute {
            if (broken) return@execute
            try {
                apply(label)
            } catch (e: Throwable) { // includes Errors such as a missing native-image registration for a call
                broken = true
                val hr = (e as? BadgeCallException)?.let { " hresult=0x" + Integer.toHexString(it.hresult) } ?: ""
                log.warning("taskbar badge stopped: ${e.javaClass.simpleName}$hr") // class name and number only, never the message
            }
        }
    }

    private fun apply(label: String?) {
        val w = win ?: Win().also { win = it }
        val t = target ?: w.openTaskbar(windowTitle, windowWaitMs).also { target = it }
        val previous = icon
        if (label == null) {
            w.setOverlay(t, MemorySegment.NULL, "")
            icon = null
        } else {
            val fresh = w.createIcon(BadgeBitmap.render(label))
            try {
                w.setOverlay(t, fresh, "Downloads running: $label")
            } catch (e: Throwable) {
                w.destroyIcon(fresh)
                throw e
            }
            icon = fresh
        }
        previous?.let { w.destroyIcon(it) }
        if (!reported) { reported = true; log.info("taskbar badge: first overlay set (hresult=0x0)") }
    }

    override fun close() {
        worker.shutdown()
        worker.awaitTermination(500, TimeUnit.MILLISECONDS)
    }

    private class Target(val taskbar: MemorySegment, val window: MemorySegment)

    /** The Windows calls. Created and used on the worker thread only. */
    private class Win {
        private val linker = Linker.nativeLinker()
        private val libs = Arena.global()
        private fun fn(lib: String, name: String, d: FunctionDescriptor) =
            linker.downcallHandle(SymbolLookup.libraryLookup(lib, libs).find(name).orElseThrow(), d)

        // every descriptor below is also listed in META-INF/native-image/manual/reachability-metadata.json
        private val coInitializeEx = fn("ole32.dll", "CoInitializeEx", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT))
        private val coCreateInstance = fn("ole32.dll", "CoCreateInstance", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS))
        private val findWindowEx = fn("user32.dll", "FindWindowExW", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS))
        private val getWindowThreadProcessId = fn("user32.dll", "GetWindowThreadProcessId", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS))
        private val destroyIconFn = fn("user32.dll", "DestroyIcon", FunctionDescriptor.of(JAVA_INT, ADDRESS))
        private val createIconIndirect = fn("user32.dll", "CreateIconIndirect", FunctionDescriptor.of(ADDRESS, ADDRESS))
        private val createBitmap = fn("gdi32.dll", "CreateBitmap", FunctionDescriptor.of(ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS))
        private val deleteObject = fn("gdi32.dll", "DeleteObject", FunctionDescriptor.of(JAVA_INT, ADDRESS))
        // COM methods: the first argument of these handles is the function pointer read from the vtable, then `this`
        private val hrInit = linker.downcallHandle(FunctionDescriptor.of(JAVA_INT, ADDRESS))
        private val setOverlayIcon = linker.downcallHandle(FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS))

        private fun check(hr: Int, what: String) { if (hr < 0) throw BadgeCallException(hr, what) }

        private fun guid(arena: Arena, text: String): MemorySegment {
            val p = text.split('-')
            val bytes = ByteArray(16)
            val d1 = p[0].toLong(16); val d2 = p[1].toInt(16); val d3 = p[2].toInt(16)
            for (i in 0 until 4) bytes[i] = (d1 shr (8 * i)).toByte()
            for (i in 0 until 2) { bytes[4 + i] = (d2 shr (8 * i)).toByte(); bytes[6 + i] = (d3 shr (8 * i)).toByte() }
            val tail = p[3] + p[4]
            for (i in 0 until 8) bytes[8 + i] = tail.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            return arena.allocate(16).also { MemorySegment.copy(MemorySegment.ofArray(bytes), 0, it, 0, 16) }
        }

        fun openTaskbar(title: String, waitMs: Long): Target = Arena.ofConfined().use { arena ->
            check(coInitializeEx.invoke(MemorySegment.NULL, 2) as Int, "CoInitializeEx") // 2 = COINIT_APARTMENTTHREADED; S_FALSE (1) = already done
            val clsid = guid(arena, "56FDF344-FD6D-11d0-958A-006097C9A090") // CLSID_TaskbarList
            val iid = guid(arena, "EA1AFB91-9E28-4B86-90E9-9E9F8A5EEFAF") // IID_ITaskbarList3
            val out = arena.allocate(8)
            check(coCreateInstance.invoke(clsid, MemorySegment.NULL, 1, iid, out) as Int, "CoCreateInstance") // 1 = CLSCTX_INPROC_SERVER
            val taskbar = out.get(ADDRESS, 0).reinterpret(8)
            check(hrInit.invoke(vtableSlot(taskbar, 3), taskbar) as Int, "HrInit")
            Target(taskbar, awaitWindow(arena, title, waitMs))
        }

        private fun vtableSlot(obj: MemorySegment, slot: Int): MemorySegment =
            obj.get(ADDRESS, 0).reinterpret(8L * 32).getAtIndex(ADDRESS, slot.toLong())

        private fun awaitWindow(arena: Arena, title: String, waitMs: Long): MemorySegment {
            val titleW = arena.allocateFrom(title, StandardCharsets.UTF_16LE)
            val pidOut = arena.allocate(4)
            val ownPid = ProcessHandle.current().pid().toInt()
            val deadline = System.nanoTime() + waitMs * 1_000_000
            while (true) {
                val found = findOwnWindow(
                    next = { prev -> (findWindowEx.invoke(MemorySegment.NULL, MemorySegment.ofAddress(prev), MemorySegment.NULL, titleW) as MemorySegment).address() },
                    pidOf = { w -> getWindowThreadProcessId.invoke(MemorySegment.ofAddress(w), pidOut) as Int; pidOut.get(JAVA_INT, 0) },
                    ownPid = ownPid,
                )
                if (found != null) return MemorySegment.ofAddress(found)
                if (System.nanoTime() > deadline) throw IllegalStateException("window not found")
                Thread.sleep(200)
            }
        }

        fun setOverlay(t: Target, icon: MemorySegment, description: String) = Arena.ofConfined().use { arena ->
            val text = if (icon == MemorySegment.NULL) MemorySegment.NULL else arena.allocateFrom(description, StandardCharsets.UTF_16LE)
            check(setOverlayIcon.invoke(vtableSlot(t.taskbar, 18), t.taskbar, t.window, icon, text) as Int, "SetOverlayIcon") // slot 18 of ITaskbarList3
        }

        /** An HICON from [argb] (16x16): a 32 bit colour bitmap with alpha plus an empty mask. */
        fun createIcon(argb: IntArray): MemorySegment = Arena.ofConfined().use { arena ->
            val size = BadgeBitmap.SIZE
            val bytes = toBgra(argb)
            val bits = arena.allocate(bytes.size.toLong())
            MemorySegment.copy(MemorySegment.ofArray(bytes), 0, bits, 0, bytes.size.toLong())
            val color = createBitmap.invoke(size, size, 1, 32, bits) as MemorySegment
            val mask = createBitmap.invoke(size, size, 1, 1, MemorySegment.NULL) as MemorySegment
            if (color == MemorySegment.NULL || mask == MemorySegment.NULL) throw BadgeCallException(-1, "CreateBitmap")
            try {
                val info = arena.allocate(32) // ICONINFO: fIcon, xHotspot, yHotspot, (pad), hbmMask, hbmColor
                info.set(JAVA_INT, 0, 1)
                info.set(ADDRESS, 16, mask)
                info.set(ADDRESS, 24, color)
                val hicon = createIconIndirect.invoke(info) as MemorySegment
                if (hicon == MemorySegment.NULL) throw BadgeCallException(-1, "CreateIconIndirect")
                hicon
            } finally {
                deleteObject.invoke(color) as Int
                deleteObject.invoke(mask) as Int
            }
        }

        fun destroyIcon(icon: MemorySegment) { destroyIconFn.invoke(icon) as Int }
    }
}
