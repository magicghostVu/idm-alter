package downloader.app.bridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

class BrowserBridgeTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val client = HttpClient.newHttpClient()

    @Test
    fun `ping answers app and version`() {
        val bridge = BrowserBridge(0)
        assertTrue(bridge.start())
        try {
            val res = client.send(
                HttpRequest.newBuilder(URI("http://127.0.0.1:${bridge.boundPort}/ping")).GET().build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            assertEquals(200, res.statusCode())
            assertEquals("""{"app":"downloader","v":1}""", res.body())
            assertEquals("application/json", res.headers().firstValue("Content-Type").orElse(""))
        } finally {
            bridge.stop()
        }
    }

    @Test
    fun `start returns false when the port is taken`() {
        ServerSocket(0, 0, loopback).use { taken ->
            val bridge = BrowserBridge(taken.localPort)
            assertFalse(bridge.start())
            bridge.stop() // harmless after a failed start
        }
    }

    @Test
    fun `stop releases the port`() {
        val bridge = BrowserBridge(0)
        assertTrue(bridge.start())
        val port = bridge.boundPort
        bridge.stop()
        bridge.stop() // idempotent
        ServerSocket(port, 0, loopback).use { assertEquals(port, it.localPort) }
    }
}
