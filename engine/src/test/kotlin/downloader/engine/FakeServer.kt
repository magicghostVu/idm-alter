package downloader.engine

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class RecordedRequest(val method: String, val path: String, val headers: Map<String, String>, val host: String)

/**
 * Test-only HTTP server on the JDK HttpServer. Honours Range / If-Range, and has knobs to misbehave.
 * `url` uses host `localhost`, `altUrl` uses `127.0.0.1` (same server, a different "host" for credential-scoping tests).
 */
class FakeServer(@Volatile var content: ByteArray, port: Int = 0) : AutoCloseable {
    @Volatile var supportsRange = true
    @Volatile var etag: String? = "\"v1\""
    @Volatile var lastModified: String? = null
    @Volatile var sendContentLength = true
    @Volatile var contentDisposition: String? = null
    @Volatile var requiredAuth: String? = null
    @Volatile var redirectFrom: String? = null
    /** When true, `redirectFrom` redirects to the same host name instead of the other one. `/loop` always redirects to itself. */
    @Volatile var redirectSameHost = false
    @Volatile var failStatus: Int? = null
    @Volatile var dropAfterBytes: Long? = null
    @Volatile var dropTimes: Int = 1
    @Volatile var lieShortBytes: Long = 0
    @Volatile var ignoreRangeAnd200 = false
    @Volatile var ignoreRangeAfterFirst = false
    @Volatile var throttleBytesPerSec: Long? = null
    /** Sleep this long before answering every request (lets a test pause while the probe is in flight). */
    @Volatile var responseDelayMs = 0L

    private val log = CopyOnWriteArrayList<RecordedRequest>()
    val requests: List<RecordedRequest> get() = log.toList()
    private val inFlight = AtomicInteger()
    private val maxInFlight = AtomicInteger()
    val maxConcurrent: Int get() = maxInFlight.get()
    private val served = AtomicLong()
    /** Total body bytes written to clients so far. */
    val bytesServed: Long get() = served.get()
    private val requestCount = AtomicInteger()

    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0)
    val port: Int get() = server.address.port
    val url: String get() = "http://localhost:$port/file.bin"
    val altUrl: String get() = "http://127.0.0.1:$port/file.bin"

    init {
        server.executor = Executors.newCachedThreadPool { r -> Thread(r, "fake-server").also { it.isDaemon = true } }
        server.createContext("/") { ex ->
            val n = inFlight.incrementAndGet()
            maxInFlight.accumulateAndGet(n, ::maxOf)
            try {
                handle(ex)
            } catch (_: IOException) {
                // client went away or we deliberately dropped the connection
            } finally {
                inFlight.decrementAndGet()
                try { ex.close() } catch (_: Exception) {}
            }
        }
        server.start()
    }

    private fun handle(ex: HttpExchange) {
        val host = ex.requestHeaders.getFirst("Host").orEmpty().substringBefore(':')
        val headers = ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.joinToString(", ") }
        val seq = requestCount.incrementAndGet()
        log += RecordedRequest(ex.requestMethod, ex.requestURI.path, headers, host)
        ex.requestBody.readAllBytes()
        if (responseDelayMs > 0) Thread.sleep(responseDelayMs)

        failStatus?.let { return empty(ex, it) }
        if (ex.requestURI.path == "/loop") {
            ex.responseHeaders.add("Location", "/loop")
            return empty(ex, 302)
        }
        if (redirectFrom != null && ex.requestURI.path == redirectFrom) {
            val other = if (redirectSameHost) host else if (host == "localhost") "127.0.0.1" else "localhost"
            ex.responseHeaders.add("Location", "http://$other:$port/file.bin")
            return empty(ex, 302)
        }
        if (ex.requestURI.path != "/file.bin") return empty(ex, 404)
        requiredAuth?.let { if (headers["authorization"] != it) return empty(ex, 401) }

        val data = content
        val size = data.size.toLong()
        etag?.let { ex.responseHeaders.add("ETag", it) }
        lastModified?.let { ex.responseHeaders.add("Last-Modified", it) }
        contentDisposition?.let { ex.responseHeaders.add("Content-Disposition", it) }
        if (supportsRange) ex.responseHeaders.add("Accept-Ranges", "bytes")

        var from = 0L
        var to = size - 1
        var status = 200
        val range = headers["range"]
        val honour = supportsRange && !ignoreRangeAnd200 && !(ignoreRangeAfterFirst && seq > 1)
        if (range != null && honour) {
            val ifRange = headers["if-range"]
            val validatorOk = ifRange == null || ifRange == etag || ifRange == lastModified
            val m = Regex("bytes=(\\d*)-(\\d*)").matchEntire(range.trim())
            if (validatorOk && m != null) {
                val a = m.groupValues[1]
                val b = m.groupValues[2]
                if (a.isEmpty()) { // suffix range
                    val len = b.toLong().coerceAtMost(size)
                    from = size - len
                } else {
                    from = a.toLong()
                    if (b.isNotEmpty()) to = minOf(b.toLong(), size - 1)
                }
                if (from >= size || from > to) {
                    ex.responseHeaders.add("Content-Range", "bytes */$size")
                    return empty(ex, 416)
                }
                status = 206
                ex.responseHeaders.add("Content-Range", "bytes $from-$to/$size")
            }
        }
        val len = if (size == 0L) 0L else to - from + 1

        if (ex.requestMethod == "HEAD") {
            ex.responseHeaders.add("Content-Length", len.toString())
            ex.sendResponseHeaders(status, -1)
            return
        }
        if (len == 0L) {
            ex.sendResponseHeaders(status, -1)
            return
        }
        val promised = len
        // responseLength 0 = chunked (no Content-Length); otherwise exactly `promised` bytes must follow
        ex.sendResponseHeaders(status, if (sendContentLength) promised else 0)
        var toSend = len - lieShortBytes.coerceAtLeast(0)
        val dropAt = dropAfterBytes
        var dropHere = false
        if (dropAt != null && len > dropAt) {
            // claim one of the allowed drops
            synchronized(this) {
                if (dropsDone < dropTimes) { dropsDone++; dropHere = true }
            }
            if (dropHere) toSend = dropAt
        }
        val out = ex.responseBody
        var pos = from
        var sent = 0L
        val slice = 16 * 1024
        while (sent < toSend) {
            val n = minOf(slice.toLong(), toSend - sent).toInt()
            out.write(data, pos.toInt(), n)
            out.flush()
            pos += n
            sent += n
            served.addAndGet(n.toLong())
            throttleBytesPerSec?.let { Thread.sleep(maxOf(1L, n * 1000L / it)) }
        }
        if (dropHere || lieShortBytes > 0) {
            // end without finishing the promised length: the server closes the connection
            throw IOException("deliberately cut short")
        }
    }

    private var dropsDone = 0

    private fun empty(ex: HttpExchange, status: Int) {
        ex.sendResponseHeaders(status, -1)
    }

    override fun close() {
        server.stop(0)
        (server.executor as? java.util.concurrent.ExecutorService)?.shutdownNow()
    }
}
