package downloader.app.bridge

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Localhost HTTP server the browser extension talks to. Binds 127.0.0.1 only.
 * Never logs URLs, headers, cookies or exception messages (see CLAUDE.md "Logs hold ids, hosts, sizes and class names only").
 */
class BrowserBridge(private val port: Int = BridgeConfig.PORT) {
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
        created.executor = Executors.newFixedThreadPool(2) { r ->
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
            if (ex.requestMethod == "GET" && ex.requestURI.path == "/ping") {
                reply(ex, 200, """{"app":"downloader","v":${BridgeConfig.PROTOCOL_VERSION}}""")
            } else {
                reply(ex, 404, null)
            }
        } catch (e: Exception) {
            log.log(Level.WARNING, "bridge: handler failed")
            runCatching { reply(ex, 500, null) }
        } finally {
            ex.close()
        }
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
