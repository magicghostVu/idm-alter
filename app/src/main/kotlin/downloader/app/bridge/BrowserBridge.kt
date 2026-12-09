package downloader.app.bridge

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Logger
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Why a request was refused. [word] is the only thing logged about it. */
enum class Rejection(val status: Int, val word: String) {
    Host(403, "host"),
    Origin(403, "origin"),
    Method(405, "method"),
    NotFound(404, "method"),
    ContentType(415, "content-type"),
    TooLarge(413, "size"),
}

/**
 * Localhost HTTP server the browser extension talks to. Binds 127.0.0.1 only.
 * Never logs URLs, headers, cookies or exception messages (see CLAUDE.md "Logs hold ids, hosts, sizes and class names only").
 */
class BrowserBridge(
    private val sink: AddSink,
    private val port: Int = BridgeConfig.PORT,
    private val extensionId: String = BridgeConfig.EXTENSION_ID,
) {
    private val log = Logger.getLogger("downloader.app.bridge")
    private var server: HttpServer? = null

    /** The actual port after [start] (tests bind port 0). */
    val boundPort: Int get() = server?.address?.port ?: port

    /** False (with a warning in the log) when the port is taken or the bind fails; the app then runs without the bridge. */
    @Synchronized
    fun start(): Boolean {
        if (server != null) return true
        val created = try {
            HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0)
        } catch (e: Exception) {
            log.warning("bridge: cannot listen (${e.javaClass.simpleName})")
            return false
        }
        val counter = AtomicInteger()
        // 4 threads: /add can wait up to 2 s for the engine's first request (see ManagerAddSink)
        created.executor = Executors.newFixedThreadPool(4) { r ->
            Thread(r, "bridge-${counter.incrementAndGet()}").apply { isDaemon = true }
        }
        created.createContext("/") { ex -> handle(ex) }
        created.start()
        server = created
        log.info("bridge listening on 127.0.0.1:${created.address.port}")
        return true
    }

    /** Idempotent. */
    @Synchronized
    fun stop() {
        val s = server ?: return
        server = null
        s.stop(0)
        (s.executor as? java.util.concurrent.ExecutorService)?.shutdownNow()
    }

    private fun handle(ex: HttpExchange) {
        try {
            val refused = guard(ex)
            if (refused != null) return reject(ex, refused)
            when (ex.requestURI.path) {
                "/ping" -> reply(ex, 200, """{"app":"downloader","v":${BridgeConfig.PROTOCOL_VERSION}}""")
                "/add" -> add(ex)
            }
        } catch (e: Exception) {
            log.warning("bridge: handler failed (${e.javaClass.simpleName})")
            runCatching { reply(ex, 500, """{"ok":false}""") }
        } finally {
            ex.close()
        }
    }

    /**
     * The single gate for every request, checked in this order: Host (stops DNS rebinding), Origin (only our extension;
     * a web page cannot forge it), method/path, Content-Type, declared size. The body itself is bounded in [readBounded].
     */
    private fun guard(ex: HttpExchange): Rejection? {
        val h = ex.requestHeaders
        val hosts = h["Host"]
        val p = boundPort
        if (hosts == null || hosts.size != 1 || hosts[0].lowercase() !in setOf("127.0.0.1:$p", "localhost:$p")) return Rejection.Host
        val origins = h["Origin"]
        if (origins == null || origins.size != 1 || origins[0] != "chrome-extension://$extensionId") return Rejection.Origin
        val wanted = when (ex.requestURI.path) {
            "/ping" -> "GET"
            "/add" -> "POST"
            else -> return Rejection.NotFound
        }
        if (ex.requestMethod != wanted) return Rejection.Method
        if (wanted == "POST") {
            val type = h.getFirst("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
            if (type != "application/json") return Rejection.ContentType
            val declared = h.getFirst("Content-Length")?.toLongOrNull()
            if (declared != null && declared > BridgeConfig.MAX_BODY_BYTES) return Rejection.TooLarge
        }
        return null
    }

    /** Reads at most MAX_BODY_BYTES; null when there is more. Never trusts Content-Length (a chunked body has none). */
    private fun readBounded(ex: HttpExchange): ByteArray? {
        val bytes = ex.requestBody.readNBytes(BridgeConfig.MAX_BODY_BYTES + 1)
        return if (bytes.size > BridgeConfig.MAX_BODY_BYTES) null else bytes
    }

    private fun add(ex: HttpExchange) {
        val body = readBounded(ex) ?: return reject(ex, Rejection.TooLarge)
        val req = try {
            BrowserAdd.parse(String(body, Charsets.UTF_8))
        } catch (e: IllegalArgumentException) {
            log.info("bridge: rejected (body)")
            return reply(ex, 400, failure(e.message))
        }
        val result = try {
            sink.add(req)
        } catch (e: IllegalStateException) {
            log.info("bridge: rejected (shutting down)")
            return reply(ex, 503, failure("The app is shutting down"))
        }
        when (result) {
            is AddResult.Added -> {
                // host only: the URL's path and query can hold tokens
                log.info("bridge: add accepted id=${result.id} host=${hostOf(req.url)}")
                reply(ex, 200, buildJsonObject { put("ok", true); put("id", result.id) }.toString())
            }
            is AddResult.Rejected -> {
                log.info("bridge: rejected (url)")
                reply(ex, 400, failure(result.message))
            }
        }
    }

    private fun hostOf(url: String): String = runCatching { URI(url.trim()).host }.getOrNull() ?: "?"

    private fun failure(message: String?): String =
        buildJsonObject { put("ok", false); put("error", message ?: "The request was refused") }.toString()

    private fun reject(ex: HttpExchange, why: Rejection) {
        log.info("bridge: rejected (${why.word})")
        reply(ex, why.status, null)
    }

    private fun reply(ex: HttpExchange, status: Int, json: String?) {
        if (json == null) {
            ex.sendResponseHeaders(status, -1)
            return
        }
        val bytes = json.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.set("Content-Type", "application/json")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }
}
