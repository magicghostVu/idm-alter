package downloader.engine

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FakeServerTest {
    private val content = Random(1).nextBytes(100_000)
    private val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
        .followRedirects(HttpClient.Redirect.NEVER).build()

    private fun get(url: String, vararg headers: Pair<String, String>): HttpResponse<ByteArray> {
        val b = HttpRequest.newBuilder(URI(url))
        headers.forEach { (k, v) -> b.header(k, v) }
        return client.send(b.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    @Test
    fun `serves full body with 200`() = FakeServer(content).use { s ->
        val r = get(s.url)
        assertEquals(200, r.statusCode())
        assertContentEquals(content, r.body())
        assertEquals("bytes", r.headers().firstValue("Accept-Ranges").get())
        assertEquals("\"v1\"", r.headers().firstValue("ETag").get())
    }

    @Test
    fun `serves 206 with correct Content-Range for bytes 10-19`() = FakeServer(content).use { s ->
        val r = get(s.url, "Range" to "bytes=10-19")
        assertEquals(206, r.statusCode())
        assertEquals("bytes 10-19/100000", r.headers().firstValue("Content-Range").get())
        assertContentEquals(content.copyOfRange(10, 20), r.body())
    }

    @Test
    fun `open ended range and out of range`() = FakeServer(content).use { s ->
        val r = get(s.url, "Range" to "bytes=99990-")
        assertEquals(206, r.statusCode())
        assertContentEquals(content.copyOfRange(99990, 100000), r.body())
        assertEquals(416, get(s.url, "Range" to "bytes=100000-").statusCode())
    }

    @Test
    fun `If-Range with wrong etag returns 200 full`() = FakeServer(content).use { s ->
        val bad = get(s.url, "Range" to "bytes=10-19", "If-Range" to "\"other\"")
        assertEquals(200, bad.statusCode())
        assertEquals(content.size, bad.body().size)
        val good = get(s.url, "Range" to "bytes=10-19", "If-Range" to "\"v1\"")
        assertEquals(206, good.statusCode())
    }

    @Test
    fun `records Authorization header and host`() = FakeServer(content).use { s ->
        get(s.url, "Authorization" to "Bearer t", "Cookie" to "a=b")
        get(s.altUrl)
        val (a, b) = s.requests
        assertEquals("Bearer t", a.headers["authorization"])
        assertEquals("a=b", a.headers["cookie"])
        assertEquals("localhost", a.host)
        assertEquals("127.0.0.1", b.host)
        assertNull(b.headers["authorization"])
    }

    @Test
    fun `dropAfterBytes closes early then serves normally`() = FakeServer(content).use { s ->
        s.dropAfterBytes = 10_000
        s.dropTimes = 1
        assertFailsWith<IOException> { get(s.url) }
        assertContentEquals(content, get(s.url).body())
    }

    @Test
    fun `lieShortBytes promises more than it sends`() = FakeServer(content).use { s ->
        s.lieShortBytes = 1000
        assertFailsWith<IOException> { get(s.url) }
    }

    @Test
    fun `requiredAuth gives 401 without header`() = FakeServer(content).use { s ->
        s.requiredAuth = "Bearer ok"
        assertEquals(401, get(s.url).statusCode())
        assertEquals(401, get(s.url, "Authorization" to "Bearer no").statusCode())
        assertEquals(200, get(s.url, "Authorization" to "Bearer ok").statusCode())
    }

    @Test
    fun `redirect goes to the other host name`() = FakeServer(content).use { s ->
        s.redirectFrom = "/redir"
        val r = get(s.url.replace("/file.bin", "/redir"))
        assertEquals(302, r.statusCode())
        assertTrue(r.headers().firstValue("Location").get().startsWith("http://127.0.0.1:${s.port}/file.bin"))
    }

    @Test
    fun `supportsRange false answers 200 and no Accept-Ranges`() = FakeServer(content).use { s ->
        s.supportsRange = false
        val r = get(s.url, "Range" to "bytes=0-0")
        assertEquals(200, r.statusCode())
        assertEquals(content.size, r.body().size)
        assertTrue(r.headers().firstValue("Accept-Ranges").isEmpty)
    }

    @Test
    fun `ignoreRangeAfterFirst honours only the first request`() = FakeServer(content).use { s ->
        s.ignoreRangeAfterFirst = true
        assertEquals(206, get(s.url, "Range" to "bytes=0-0").statusCode())
        assertEquals(200, get(s.url, "Range" to "bytes=5-9").statusCode())
    }

    @Test
    fun `failStatus and bytesServed`() = FakeServer(content).use { s ->
        get(s.url)
        assertEquals(content.size.toLong(), s.bytesServed)
        s.failStatus = 503
        assertEquals(503, get(s.url).statusCode())
    }
}
