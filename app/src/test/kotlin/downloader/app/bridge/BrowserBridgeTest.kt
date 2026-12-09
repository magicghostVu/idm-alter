package downloader.app.bridge

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

class BrowserBridgeTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val client = HttpClient.newHttpClient()
    private val extId = "abcdefghijklmnopabcdefghijklmnop"
    private val goodOrigin = "chrome-extension://$extId"
    private val started = mutableListOf<BrowserBridge>()

    @AfterEach
    fun stopAll() = started.forEach { it.stop() }

    private val okSink = AddSink { AddResult.Added("id-1") }

    private fun bridge(sink: AddSink = okSink): BrowserBridge =
        BrowserBridge(sink, 0, extId).also { started += it; assertTrue(it.start()) }

    private fun send(
        b: BrowserBridge, method: String, path: String,
        origin: String? = goodOrigin, contentType: String? = null, body: HttpRequest.BodyPublisher = HttpRequest.BodyPublishers.noBody(),
    ): HttpResponse<String> {
        val req = HttpRequest.newBuilder(URI("http://127.0.0.1:${b.boundPort}$path")).method(method, body)
        if (origin != null) req.header("Origin", origin)
        if (contentType != null) req.header("Content-Type", contentType)
        return client.send(req.build(), HttpResponse.BodyHandlers.ofString())
    }

    /** Raw request, because HttpClient cannot set `Host`. Returns the status line's code. */
    private fun rawStatus(b: BrowserBridge, host: String, origin: String? = goodOrigin): Int =
        Socket(loopback, b.boundPort).use { s ->
            val originLine = if (origin != null) "Origin: $origin\r\n" else ""
            s.getOutputStream().write("GET /ping HTTP/1.1\r\nHost: $host\r\n${originLine}Connection: close\r\n\r\n".toByteArray())
            s.getOutputStream().flush()
            s.getInputStream().bufferedReader().readLine().split(" ")[1].toInt()
        }

    @Test
    fun `ping answers app and version`() {
        val b = bridge()
        val res = send(b, "GET", "/ping")
        assertEquals(200, res.statusCode())
        assertEquals("""{"app":"downloader","v":1}""", res.body())
        assertEquals("application/json", res.headers().firstValue("Content-Type").orElse(""))
    }

    @Test
    fun `start returns false when the port is taken`() {
        ServerSocket(0, 0, loopback).use { taken ->
            val bridge = BrowserBridge(okSink, taken.localPort, extId)
            assertFalse(bridge.start())
            bridge.stop() // harmless after a failed start
        }
    }

    @Test
    fun `stop releases the port`() {
        val bridge = BrowserBridge(okSink, 0, extId)
        assertTrue(bridge.start())
        val port = bridge.boundPort
        bridge.stop()
        bridge.stop() // idempotent
        ServerSocket(port, 0, loopback).use { assertEquals(port, it.localPort) }
    }

    // ---- guard: Origin ----

    @Test
    fun `ping without Origin is 403`() {
        assertEquals(403, send(bridge(), "GET", "/ping", origin = null).statusCode())
    }

    @Test
    fun `ping with a web origin is 403`() {
        assertEquals(403, send(bridge(), "GET", "/ping", origin = "https://evil.example").statusCode())
    }

    @Test
    fun `ping with another extension id is 403`() {
        assertEquals(403, send(bridge(), "GET", "/ping", origin = "chrome-extension://ponmlkjihgfedcbaponmlkjihgfedcba").statusCode())
    }

    @Test
    fun `ping with Origin null is 403`() {
        assertEquals(403, send(bridge(), "GET", "/ping", origin = "null").statusCode())
    }

    // ---- guard: Host (DNS rebinding) ----

    @Test
    fun `forged Host is 403`() {
        val b = bridge()
        assertEquals(403, rawStatus(b, "evil.example:${b.boundPort}"))
        assertEquals(403, rawStatus(b, "127.0.0.1")) // no port
        assertEquals(403, rawStatus(b, "127.0.0.1:${b.boundPort + 1}")) // wrong port
    }

    @Test
    fun `Host localhost with the port is accepted`() {
        val b = bridge()
        assertEquals(200, rawStatus(b, "localhost:${b.boundPort}"))
        assertEquals(200, rawStatus(b, "127.0.0.1:${b.boundPort}"))
    }

    // ---- guard: method, path ----

    @Test
    fun `unknown path is 404`() {
        assertEquals(404, send(bridge(), "GET", "/nope").statusCode())
    }

    @Test
    fun `wrong method is 405`() {
        val b = bridge()
        assertEquals(405, send(b, "PUT", "/add", contentType = "application/json").statusCode())
        assertEquals(405, send(b, "POST", "/ping", contentType = "application/json").statusCode())
        assertEquals(405, send(b, "GET", "/add").statusCode())
    }

    // ---- guard: content type, size ----

    @Test
    fun `add without a JSON content type is 415`() {
        val b = bridge()
        val body = HttpRequest.BodyPublishers.ofString("{}")
        assertEquals(415, send(b, "POST", "/add", contentType = "text/plain", body = body).statusCode())
        assertEquals(415, send(b, "POST", "/add", contentType = null, body = body).statusCode())
    }

    @Test
    fun `add with a JSON content type with charset passes the guard`() {
        val res = send(bridge(), "POST", "/add", contentType = "application/json; charset=utf-8", body = HttpRequest.BodyPublishers.ofString(validBody))
        assertEquals(200, res.statusCode())
    }

    @Test
    fun `add body size limit is 65536 bytes`() {
        val b = bridge()
        val ok = ByteArray(BridgeConfig.MAX_BODY_BYTES) { 'a'.code.toByte() }
        val big = ByteArray(BridgeConfig.MAX_BODY_BYTES + 1) { 'a'.code.toByte() }
        assertEquals(400, send(b, "POST", "/add", contentType = "application/json", body = HttpRequest.BodyPublishers.ofByteArray(ok)).statusCode()) // passed the guard, then "not JSON"
        val res = send(b, "POST", "/add", contentType = "application/json", body = HttpRequest.BodyPublishers.ofByteArray(big))
        assertEquals(413, res.statusCode())
        assertEquals("", res.body())
    }

    @Test
    fun `chunked body over the limit is 413 without trusting Content-Length`() {
        val b = bridge()
        val big = ByteArray(BridgeConfig.MAX_BODY_BYTES + 100) { 'a'.code.toByte() }
        // ofInputStream has no known length: the request is sent chunked, there is no Content-Length to check
        val body = HttpRequest.BodyPublishers.ofInputStream { ByteArrayInputStream(big) }
        assertEquals(413, send(b, "POST", "/add", contentType = "application/json", body = body).statusCode())
    }

    @Test
    fun `rejection bodies are empty`() {
        val res = send(bridge(), "GET", "/ping", origin = null)
        assertEquals("", res.body())
    }

    // ---- /add ----

    private val validBody = """{"v":1,"url":"https://h.example/f.zip","referrer":"https://r.example/p","userAgent":"UA/1","cookie":"a=b"}"""

    private fun post(b: BrowserBridge, body: String) =
        send(b, "POST", "/add", contentType = "application/json", body = HttpRequest.BodyPublishers.ofString(body))

    @Test
    fun `add with a valid body reaches the sink and returns the id`() {
        val seen = mutableListOf<BrowserAdd>()
        val b = bridge { req -> seen += req; AddResult.Added("abc-123") }
        val res = post(b, validBody)
        assertEquals(200, res.statusCode())
        assertEquals("""{"ok":true,"id":"abc-123"}""", res.body())
        assertEquals(listOf(BrowserAdd("https://h.example/f.zip", "https://r.example/p", "UA/1", "a=b")), seen)
    }

    @Test
    fun `add with bad JSON is 400 and the sink is not called`() {
        var called = false
        val b = bridge { called = true; AddResult.Added("x") }
        val res = post(b, "{not json")
        assertEquals(400, res.statusCode())
        assertTrue(res.body().startsWith("""{"ok":false,"error":"""), res.body())
        assertFalse(called)
    }

    @Test
    fun `sink Rejected is 400 with its message`() {
        val res = post(bridge { AddResult.Rejected("Only http:// and https:// links are supported") }, validBody)
        assertEquals(400, res.statusCode())
        assertEquals("""{"ok":false,"error":"Only http:// and https:// links are supported"}""", res.body())
    }

    @Test
    fun `sink throwing IllegalStateException is 503`() {
        val res = post(bridge { throw IllegalStateException("shut down") }, validBody)
        assertEquals(503, res.statusCode())
        assertTrue(res.body().startsWith("""{"ok":false"""), res.body())
    }

    @Test
    fun `sink throwing RuntimeException is 500 and the server keeps answering`() {
        val b = bridge { throw RuntimeException("boom SECRET") }
        val res = post(b, validBody)
        assertEquals(500, res.statusCode())
        assertFalse(res.body().contains("SECRET"))
        assertEquals(200, send(b, "GET", "/ping").statusCode())
    }

    @Test
    fun `20 parallel adds all succeed with distinct ids`() {
        val n = java.util.concurrent.atomic.AtomicInteger()
        val b = bridge { AddResult.Added("id-${n.incrementAndGet()}") }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(20)
        try {
            val results = (1..20).map { pool.submit<HttpResponse<String>> { post(b, validBody) } }.map { it.get() }
            assertTrue(results.all { it.statusCode() == 200 }, results.map { it.statusCode() }.toString())
            assertEquals(20, results.map { it.body() }.toSet().size)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a header-injection cookie gives 400 and the sink is not called`() {
        var called = false
        val b = bridge { called = true; AddResult.Added("x") }
        val res = post(b, """{"v":1,"url":"https://h.example/f","cookie":"a=b\r\nX-Evil: 1"}""")
        assertEquals(400, res.statusCode())
        assertFalse(called)
    }

    @Test
    fun `secrets never reach the log`(@org.junit.jupiter.api.io.TempDir logDir: java.nio.file.Path) {
        downloader.engine.AppLog.init(logDir)
        try {
            val b = bridge()
            val res = post(b, """{"v":1,"url":"https://h.example/f?token=SECRETQ","referrer":"https://r.example/?k=SECRETR","cookie":"sid=SECRETC"}""")
            assertEquals(200, res.statusCode())
            // a rejected request and a failing sink must not leak either
            send(b, "GET", "/ping", origin = "https://evil.example/?t=SECRETO")
            post(bridgeThatThrows(), """{"v":1,"url":"https://h.example/g?token=SECRETQ","cookie":"sid=SECRETC"}""")
        } finally {
            downloader.engine.AppLog.shutdown()
        }
        val text = java.nio.file.Files.list(logDir).use { files -> files.toList().joinToString("\n") { java.nio.file.Files.readString(it) } }
        assertTrue(text.contains("host=h.example"), text)
        assertFalse(Regex("SECRET[QCRO]").containsMatchIn(text), text)
    }

    private fun bridgeThatThrows() = bridge { throw RuntimeException("boom SECRETC") }

    // ---- logging ----

    @Test
    fun `rejections log only the reason`() {
        val logger = Logger.getLogger("downloader.app.bridge")
        val seen = mutableListOf<String>()
        val handler = object : Handler() {
            override fun publish(r: LogRecord) { seen += r.message }
            override fun flush() {}
            override fun close() {}
        }
        val oldLevel = logger.level
        logger.level = Level.ALL
        logger.addHandler(handler)
        try {
            val b = bridge()
            send(b, "GET", "/ping", origin = "https://evil.example/secret?token=abc")
            assertTrue(seen.any { it == "bridge: rejected (origin)" }, "log was: $seen")
            assertFalse(seen.any { it.contains("evil") || it.contains("secret") || it.contains("token") }, "log was: $seen")
        } finally {
            logger.removeHandler(handler)
            logger.level = oldLevel
        }
    }
}
