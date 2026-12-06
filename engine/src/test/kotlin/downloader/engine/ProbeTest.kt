package downloader.engine

import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProbeTest {
    private val content = Random(3).nextBytes(50_000)
    private val none = RequestOptions()

    @Test
    fun `206 gives rangeSupported, total from Content-Range, etag and lastModified`() = runBlocking {
        FakeServer(content).use { s -> Http().use { http ->
            s.lastModified = "Wed, 21 Oct 2015 07:28:00 GMT"
            val p = probe(http, s.url, none)
            assertTrue(p.rangeSupported)
            assertEquals(50_000L, p.totalSize)
            assertEquals("\"v1\"", p.etag)
            assertEquals("Wed, 21 Oct 2015 07:28:00 GMT", p.lastModified)
            assertEquals("bytes=0-0", s.requests.single().headers["range"])
            assertEquals("GET", s.requests.single().method)
        } }
    }

    @Test
    fun `server ignoring range gives rangeSupported false and total from Content-Length`() = runBlocking {
        FakeServer(content).use { s -> Http().use { http ->
            s.supportsRange = false
            val p = probe(http, s.url, none)
            assertFalse(p.rangeSupported)
            assertEquals(50_000L, p.totalSize)
        } }
    }

    @Test
    fun `no Content-Length and no range gives unknown total`() = runBlocking {
        FakeServer(content).use { s -> Http().use { http ->
            s.supportsRange = false
            s.sendContentLength = false
            val p = probe(http, s.url, none)
            assertNull(p.totalSize)
            assertFalse(p.rangeSupported)
        } }
    }

    @Test
    fun `finalUrl is the post-redirect url`() = runBlocking {
        FakeServer(content).use { s -> Http().use { http ->
            s.redirectFrom = "/redir"
            val p = probe(http, s.url.replace("/file.bin", "/redir"), none)
            assertEquals(s.altUrl, p.finalUrl)
        } }
    }

    @Test
    fun `fileNameHint comes from Content-Disposition`() = runBlocking {
        FakeServer(content).use { s -> Http().use { http ->
            s.contentDisposition = "attachment; filename=\"a.zip\""
            assertEquals("attachment; filename=\"a.zip\"", probe(http, s.url, none).fileNameHint)
        } }
    }

    @Test
    fun `401 and 404 throw HttpStatusException`() = runBlocking {
        FakeServer(content).use { s -> Http().use { http ->
            s.requiredAuth = "Bearer ok"
            assertEquals(401, assertFailsWith<HttpStatusException> { probe(http, s.url, none) }.status)
            assertEquals(404, assertFailsWith<HttpStatusException> {
                probe(http, s.url.replace("/file.bin", "/missing"), none)
            }.status)
        } }
    }

    @Test
    fun `error text does not echo credentials`() = runBlocking {
        FakeServer(content).use { s -> Http().use { http ->
            s.requiredAuth = "Bearer ok"
            val e = assertFailsWith<HttpStatusException> { probe(http, s.url, RequestOptions(Auth.Bearer("supersecret"))) }
            assertFalse(e.message!!.contains("supersecret"))
        } }
    }

    @Test
    fun `zero-byte file gives total 0 and no range support`() = runBlocking {
        FakeServer(ByteArray(0)).use { s -> Http().use { http ->
            val p = probe(http, s.url, none)
            assertEquals(0L, p.totalSize)
            assertFalse(p.rangeSupported)
        } }
    }
}
