package downloader.engine

import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HttpTest {
    private val content = Random(2).nextBytes(10_000)
    private suspend fun status(r: HttpResponse) = r.status.value

    @Test
    fun `execute sends Basic header`() = runBlocking {
        FakeServer(content).use { s -> Http().use { http ->
            s.requiredAuth = "Basic dTpw"
            assertEquals(200, http.execute(s.url, RequestOptions(Auth.Basic("u", "p")), block = ::status))
            assertEquals(401, http.execute(s.url, RequestOptions(Auth.Basic("u", "wrong")), block = ::status))
        } }
    }

    @Test
    fun `execute sends Bearer, custom headers and cookie`() = runBlocking {
        FakeServer(content).use { s -> Http().use { http ->
            val o = RequestOptions(Auth.Bearer("t"), mapOf("X-Custom" to "v"), "a=b")
            http.execute(s.url, o, block = ::status)
            val h = s.requests.single().headers
            assertEquals("Bearer t", h["authorization"])
            assertEquals("v", h["x-custom"])
            assertEquals("a=b", h["cookie"])
        } }
    }

    @Test
    fun `redirect to other host does not leak credentials`() = runBlocking {
        FakeServer(content).use { s -> Http().use { http ->
            s.redirectFrom = "/redir"
            val o = RequestOptions(Auth.Bearer("t"), mapOf("X-Custom" to "v"), "a=b")
            val code = http.execute(s.url.replace("/file.bin", "/redir"), o, mapOf("Range" to "bytes=0-9"), ::status)
            assertEquals(206, code)
            val (first, second) = s.requests
            assertEquals("localhost", first.host)
            assertEquals("Bearer t", first.headers["authorization"])
            assertEquals("127.0.0.1", second.host)
            assertNull(second.headers["authorization"])
            assertNull(second.headers["cookie"])
            assertNull(second.headers["x-custom"])
            assertEquals("bytes=0-9", second.headers["range"]) // extra headers always apply
        } }
    }

    @Test
    fun `redirect on the same host keeps credentials`() = runBlocking {
        FakeServer(content).use { s -> Http().use { http ->
            s.redirectFrom = "/redir"
            s.redirectSameHost = true
            http.execute(s.url.replace("/file.bin", "/redir"), RequestOptions(Auth.Bearer("t"), cookie = "a=b"), block = ::status)
            val (first, second) = s.requests
            assertEquals("Bearer t", second.headers["authorization"])
            assertEquals("a=b", second.headers["cookie"])
            assertEquals(first.host, second.host)
        } }
    }

    @Test
    fun `redirect loop gives IOException`() = runBlocking {
        FakeServer(content).use { s -> Http().use { http ->
            val e = assertFailsWith<IOException> {
                http.execute(s.url.replace("/file.bin", "/loop"), RequestOptions(), block = ::status)
            }
            assertTrue(e.message!!.contains("redirect"))
        } }
    }

    @Test
    fun `block sees the final response while body is open`() = runBlocking {
        FakeServer(content).use { s -> Http().use { http ->
            val n = http.execute(s.url, RequestOptions()) { r ->
                r.headers[HttpHeaders.ContentLength]!!.toInt()
            }
            assertEquals(content.size, n)
        } }
    }
}
