package downloader.engine

import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicLongArray

data class DownloadState(
    val status: DownloadStatus,
    val fileName: String,
    val totalSize: Long?,
    val downloaded: Long,
    val bytesPerSec: Long,
    val error: String?,
    val connections: Int,
)

/** The file on the server is not the one we started (200 to a Range request, or a different total size). */
class ChangedOnServerException(message: String) : IOException(message)

/**
 * One download: probe, allocate, N ranged workers writing into one shared channel, retries, periodic checkpoints.
 * `pause()` and `start()` may be called repeatedly; the meta store is the only thing that survives a crash.
 */
class DownloadTask(
    initial: DownloadMeta,
    private val http: Http,
    private val store: MetaStore,
    private val scope: CoroutineScope,
    private val freeSpace: (Path) -> Long = { Files.getFileStore(it.toAbsolutePath().parent).usableSpace },
    private val checkpointMs: Long = 2000,
    private val maxRetries: Int = 5,
    private val retryDelayMs: (attempt: Int) -> Long = { 500L * it },
    private val stallTimeoutMs: Long = 30_000,
) {
    val id: String = initial.id

    @Volatile private var meta: DownloadMeta = initial
    private val speed = SpeedMeter()
    private val _state = MutableStateFlow(stateOf(initial, downloaded = initial.chunks.sumOf { it.pos - it.start }.coerceAtLeast(0)))
    val state: StateFlow<DownloadState> = _state

    @Volatile private var job: Job? = null

    // runtime layout of the current transfer
    @Volatile private var starts = LongArray(0)
    @Volatile private var ends = LongArray(0)
    @Volatile private var pos = AtomicLongArray(0)
    @Volatile private var channel: FileChannel? = null
    @Volatile private var ranged = false
    @Volatile private var unknownLength = false
    @Volatile private var resumed = false

    private fun stateOf(m: DownloadMeta, downloaded: Long = 0, bps: Long = 0) = DownloadState(
        m.status, m.fileName, m.totalSize, downloaded, bps, m.error, m.chunks.size.coerceAtLeast(if (m.status == DownloadStatus.Completed) 1 else 0),
    )

    /** Current meta including live chunk positions (what a checkpoint would write). */
    fun snapshotMeta(): DownloadMeta = if (starts.isNotEmpty()) meta.copy(chunks = snapshot()) else meta

    @Synchronized
    fun start() {
        val j = job
        if (j != null && j.isActive) return
        if (meta.status == DownloadStatus.Completed) return
        job = scope.launch(Dispatchers.IO) { run() }
    }

    suspend fun pause() {
        val j = job
        j?.cancelAndJoin()
        withContext(NonCancellable) {
            if (meta.status != DownloadStatus.Completed && meta.status != DownloadStatus.Failed) {
                persist(DownloadStatus.Paused, null)
                _state.update { it.copy(status = DownloadStatus.Paused, bytesPerSec = 0) }
            }
        }
    }

    suspend fun join() {
        job?.join()
    }

    // ---------------------------------------------------------------- lifecycle

    private suspend fun run() {
        // NOTE: no suspension point inside any catch block in this class. GraalVM native-image 22.3 fails to parse
        // coroutine state machines that suspend inside a handler ("Frame states being merged are incompatible").
        var restarted = false
        while (true) {
            val failure = attempt() ?: return
            if (failure is ChangedOnServerException && resumed && !restarted) {
                // the file on the server is not the one we were resuming: start over once, otherwise give up
                restarted = true
                withContext(NonCancellable) { wipe() }
                continue
            }
            fail(failure)
            return
        }
    }

    /** One probe/allocate/transfer/complete pass. Returns null on success, the failure otherwise; cancellation propagates. */
    private suspend fun attempt(): Throwable? {
        try {
            setStatus(DownloadStatus.Probing)
            prepare()
            setStatus(DownloadStatus.Downloading)
            transfer()
            complete()
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return e
        }
    }

    private fun setStatus(s: DownloadStatus) {
        meta = meta.copy(status = s, error = null)
        _state.update { it.copy(status = s, error = null) }
    }

    private suspend fun fail(e: Throwable) {
        val msg = describe(e)
        withContext(NonCancellable) {
            closeChannel()
            persist(DownloadStatus.Failed, msg)
            _state.update { it.copy(status = DownloadStatus.Failed, error = msg, bytesPerSec = 0) }
        }
    }

    /** Message safe to show and to store: no credentials embedded in URLs. */
    private fun describe(e: Throwable): String {
        val raw = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
        return raw.replace(Regex("(?<=://)[^/@\\s]+@"), "***@")
    }

    // ---------------------------------------------------------------- probe + allocate

    private suspend fun prepare() {
        resumed = false
        if (meta.chunks.isNotEmpty()) {
            if (tryResume()) return
            withContext(NonCancellable) { wipe() }
        }
        val p = withRetry { probe(http, meta.url, meta.request) }
        val dir = Path.of(meta.destPath).toAbsolutePath().parent
        withContext(NonCancellable) {
            val name = FileNames.suggest(p.fileNameHint, p.finalUrl)
            val total = p.totalSize
            val canRange = p.rangeSupported && total != null && total > 0
            ranged = canRange
            unknownLength = total == null
            val chunks: List<Chunk> = when {
                total == null -> listOf(Chunk(0, Long.MAX_VALUE, 0))
                total == 0L -> emptyList()
                canRange -> ChunkPlanner.plan(total, meta.connections)
                else -> listOf(Chunk(0, total - 1, 0))
            }
            val (dest, fc) = createFile(dir, name, total)
            channel = fc
            meta = meta.copy(
                finalUrl = p.finalUrl, fileName = dest.fileName.toString(), destPath = dest.toString(),
                totalSize = total, etag = p.etag, lastModified = p.lastModified,
                rangeSupported = canRange, chunks = chunks,
            )
            layout(chunks)
            persist(DownloadStatus.Probing, null)
            _state.update { it.copy(fileName = meta.fileName, totalSize = total, connections = chunks.size) }
        }
    }

    /** Reopens the partial file and continues from the saved positions; false when that is not possible (start over). */
    private fun tryResume(): Boolean {
        val total = meta.totalSize
        if (!meta.rangeSupported || total == null || total <= 0) return false // single stream: cannot resume
        val fc = try {
            FileAllocator.openExisting(Path.of(meta.destPath), total)
        } catch (_: IOException) {
            return false
        }
        channel = fc
        ranged = true
        unknownLength = false
        layout(meta.chunks)
        resumed = true
        _state.update {
            it.copy(fileName = meta.fileName, totalSize = total, connections = meta.chunks.size, downloaded = downloaded(), error = null)
        }
        return true
    }

    /** Forget the partial download: delete the file and every saved validator/chunk. */
    private fun wipe() {
        closeChannel()
        try { Files.deleteIfExists(Path.of(meta.destPath)) } catch (_: IOException) {}
        meta = meta.copy(chunks = emptyList(), etag = null, lastModified = null, totalSize = null, finalUrl = null, rangeSupported = false)
        layout(emptyList())
        resumed = false
    }

    /** Picks a free name and creates the file; another download may take the name between the check and the create, so retry. */
    private fun createFile(dir: Path, name: String, total: Long?): Pair<Path, FileChannel> {
        while (true) {
            val dest = FileNames.uniqueIn(dir, name)
            try {
                val fc = if (total == null) FileChannel.open(dest, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
                else FileAllocator.allocate(dest, total, freeSpace)
                return dest to fc
            } catch (_: java.nio.file.FileAlreadyExistsException) {
                // lost the race for this name: pick the next one
            }
        }
    }

    private fun layout(chunks: List<Chunk>) {
        starts = LongArray(chunks.size) { chunks[it].start }
        ends = LongArray(chunks.size) { chunks[it].end }
        pos = AtomicLongArray(LongArray(chunks.size) { chunks[it].pos })
    }

    private fun snapshot(): List<Chunk> = List(starts.size) { Chunk(starts[it], ends[it], pos.get(it)) }

    private fun downloaded(): Long {
        var sum = 0L
        for (i in starts.indices) {
            val d = pos.get(i) - starts[i]
            val last = ends[i] - starts[i] // Long.MAX_VALUE-safe: unknown-length chunks have end = Long.MAX_VALUE
            sum += if (d > last) last + 1 else d
        }
        return sum
    }

    private suspend fun persist(status: DownloadStatus, error: String?) {
        val chunks = if (starts.isNotEmpty()) snapshot() else meta.chunks
        meta = meta.copy(status = status, error = error, chunks = chunks)
        saveMeta(meta)
    }

    /**
     * Best effort: a meta write that fails (disk full, a file locked by an antivirus or sync tool) must not stop the
     * download or leave the row showing a stale status; the next checkpoint tries again. No suspension in the handler.
     */
    private suspend fun saveMeta(m: DownloadMeta): Boolean {
        try {
            withContext(Dispatchers.IO) { store.save(m) }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            System.err.println("meta ${m.id}: save failed (${e.javaClass.simpleName})") // never print the message: it may hold paths/credentials
            return false
        }
    }

    private fun closeChannel() {
        try { channel?.close() } catch (_: IOException) {}
        channel = null
    }

    // ---------------------------------------------------------------- transfer

    private suspend fun transfer() {
        val fc = channel
        if (fc == null || starts.isEmpty()) return // zero-byte file: nothing to fetch
        try {
            coroutineScope {
                val ticker = launch {
                    while (true) {
                        delay(200)
                        _state.update { it.copy(downloaded = downloaded(), bytesPerSec = speed.bytesPerSec()) }
                    }
                }
                val checkpoint = launch {
                    while (true) {
                        delay(checkpointMs)
                        val snap = snapshot() // positions first, then force: everything in the snapshot is durable
                        withContext(Dispatchers.IO) { fc.force(false) }
                        meta = meta.copy(chunks = snap)
                        saveMeta(meta)
                    }
                }
                val workers = starts.indices.map { i -> launch(Dispatchers.IO) { worker(i, fc) } }
                workers.joinAll()
                ticker.cancel()
                checkpoint.cancel()
            }
        } catch (t: Throwable) {
            closeChannel() // pause/cancel/failure; on success complete() forces and closes
            throw t
        }
    }

    private suspend fun worker(i: Int, fc: FileChannel) {
        var failures = 0
        while (true) {
            if (!unknownLength && pos.get(i) > ends[i]) return
            val before = pos.get(i)
            var err: Exception = tryFetch(i, fc) ?: return
            if (err is CancellationException) {
                currentCoroutineContext().ensureActive() // our own cancellation: propagate; otherwise a channel/timeout cancel
                err = IOException("connection closed: ${err.message}", err)
            }
            failures = retryOrThrow(err, failures, ranged && pos.get(i) > before) // a single stream restarts from byte 0, so partial progress is not progress
            if (!ranged) { // single stream cannot continue: start over from byte 0
                pos.set(i, starts[i])
                if (unknownLength) fc.truncate(0)
            }
        }
    }

    /** Runs one request for chunk [i]; null when the chunk is complete, otherwise the exception (no suspension in the handler). */
    private suspend fun tryFetch(i: Int, fc: FileChannel): Exception? {
        try {
            fetch(i, fc)
            return null
        } catch (e: Exception) {
            return e
        }
    }

    /** Returns the new consecutive-failure count after waiting, or throws when this error is fatal or retries are used up. */
    private suspend fun retryOrThrow(e: Exception, failures: Int, progressed: Boolean): Int {
        if (!isRetryable(e)) throw e
        val n = if (progressed) 1 else failures + 1
        if (n > maxRetries) throw IOException("Incomplete download: ${describe(e)}", e)
        delay(retryDelayMs(n))
        return n
    }

    private fun isRetryable(e: Throwable): Boolean = when (e) {
        is HttpStatusException -> e.status >= 500 || e.status == 408 || e.status == 429
        is ChangedOnServerException, is InsufficientSpaceException -> false
        is IOException -> true
        else -> false
    }

    private suspend fun fetch(i: Int, fc: FileChannel) {
        val start = pos.get(i)
        val extra = LinkedHashMap<String, String>()
        if (ranged) {
            extra[HttpHeaders.Range] = "bytes=$start-${ends[i]}"
            (meta.etag?.takeIf { !it.startsWith("W/") } ?: meta.lastModified)?.let { extra[HttpHeaders.IfRange] = it }
        }
        // always the ORIGINAL url: credentials are scoped to its host and redirects are re-followed
        http.execute(meta.url, meta.request, extra) { resp ->
            val status = resp.status.value
            if (ranged) {
                if (status == 200) throw ChangedOnServerException("Server ignored the byte range (unexpected HTTP 200)")
                if (status != 206) throw HttpStatusException(status, "HTTP $status ${resp.status.description}")
                val from = resp.headers[HttpHeaders.ContentRange]?.removePrefix("bytes ")?.substringBefore('-')?.trim()?.toLongOrNull()
                if (from != start) throw HttpStatusException(status, "Server returned an unexpected byte range (unexpected HTTP $status)")
                val serverTotal = resp.headers[HttpHeaders.ContentRange]?.substringAfter('/', "")?.trim()?.toLongOrNull()
                val known = meta.totalSize
                if (serverTotal != null && known != null && serverTotal != known) {
                    throw ChangedOnServerException("The file on the server changed size ($known -> $serverTotal bytes)")
                }
            } else if (status !in 200..299) {
                throw HttpStatusException(status, "HTTP $status ${resp.status.description}")
            }
            val body = resp.bodyAsChannel()
            val buf = ByteArray(64 * 1024)
            var p = start
            while (unknownLength || p <= ends[i]) {
                val want = if (unknownLength) buf.size else minOf(buf.size.toLong(), ends[i] - p + 1).toInt()
                val n = withTimeout(stallTimeoutMs) { body.readAvailable(buf, 0, want) }
                if (n < 0) break
                if (n == 0) continue
                val bb = ByteBuffer.wrap(buf, 0, n)
                var w = p
                while (bb.hasRemaining()) w += fc.write(bb, w)
                p += n
                pos.set(i, p)
                speed.add(n.toLong())
            }
            if (unknownLength) {
                fc.truncate(p)
                ends[i] = p - 1
                meta = meta.copy(totalSize = p)
                _state.update { it.copy(totalSize = p) }
            } else if (p <= ends[i]) {
                throw IOException("Incomplete download: body ended at ${p - starts[i]} of ${ends[i] - starts[i] + 1} bytes")
            }
        }
    }

    // ---------------------------------------------------------------- completion

    private suspend fun complete() {
        val total = meta.totalSize ?: 0L
        val fc = channel
        withContext(NonCancellable + Dispatchers.IO) {
            if (starts.isNotEmpty() && snapshot().any { !it.isDone }) throw IOException("Incomplete download: not every chunk finished")
            fc?.force(true)
            closeChannel()
            val actual = Files.size(Path.of(meta.destPath))
            if (actual != total) throw IOException("Incomplete download: file is $actual bytes, expected $total")
            meta = meta.copy(status = DownloadStatus.Completed, error = null, completedAt = System.currentTimeMillis(), chunks = snapshot())
            saveMeta(meta) // the file is complete and verified even if the meta cannot be written
            _state.update { it.copy(status = DownloadStatus.Completed, downloaded = total, bytesPerSec = 0, error = null, totalSize = total) }
        }
    }

    // ---------------------------------------------------------------- helpers

    private class Outcome<T>(val value: T?, val error: Exception?)

    private suspend fun <T> attemptCall(block: suspend () -> T): Outcome<T> {
        try {
            return Outcome(block(), null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Outcome(null, e)
        }
    }

    private suspend fun <T> withRetry(block: suspend () -> T): T {
        var failures = 0
        while (true) {
            val outcome = attemptCall(block)
            if (outcome.error == null) {
                @Suppress("UNCHECKED_CAST")
                return outcome.value as T
            }
            val err = outcome.error
            if (!isRetryable(err)) throw err
            failures++
            if (failures > maxRetries) throw IOException("Incomplete download: ${describe(err)}", err)
            delay(retryDelayMs(failures))
        }
    }
}
