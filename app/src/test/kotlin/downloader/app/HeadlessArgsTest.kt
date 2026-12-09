package downloader.app

import downloader.engine.Auth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HeadlessArgsTest {
    @Test
    fun `parses url out and optional flags`() {
        val a = HeadlessArgs.parse(
            arrayOf("--download", "http://h/f", "--out", "C:/dl", "--auth-bearer", "tok", "--cookie", "a=b", "--connections", "3", "--result", "r.txt"),
        ).getOrThrow()
        assertEquals("http://h/f", a.url)
        assertEquals("C:/dl", a.outDir)
        assertEquals(Auth.Bearer("tok"), a.options.auth)
        assertEquals("a=b", a.options.cookie)
        assertEquals(3, a.connections)
        assertEquals("r.txt", a.resultFile)
    }

    @Test
    fun `defaults are four connections and no auth`() {
        val a = HeadlessArgs.parse(arrayOf("--download", "http://h/f", "--out", "d")).getOrThrow()
        assertEquals(4, a.connections)
        assertEquals(Auth.None, a.options.auth)
        assertNull(a.options.cookie)
        assertNull(a.resultFile)
    }

    @Test
    fun `limit is KB per second converted to bytes and optional`() {
        assertEquals(524288L, HeadlessArgs.parse(arrayOf("--download", "http://h/f", "--out", "d", "--limit", "512")).getOrThrow().speedLimit)
        assertNull(HeadlessArgs.parse(arrayOf("--download", "http://h/f", "--out", "d")).getOrThrow().speedLimit)
        assertTrue(HeadlessArgs.parse(arrayOf("--download", "http://h/f", "--out", "d", "--limit", "x")).isFailure)
        assertTrue(HeadlessArgs.parse(arrayOf("--download", "http://h/f", "--out", "d", "--limit", "0")).isFailure)
    }

    @Test
    fun `missing out or bad connections is a failure with a message`() {
        assertTrue(HeadlessArgs.parse(arrayOf("--download", "http://h/f")).exceptionOrNull()!!.message!!.contains("--out"))
        assertTrue(HeadlessArgs.parse(arrayOf("--download", "http://h/f", "--out", "d", "--connections", "x")).isFailure)
        assertTrue(HeadlessArgs.parse(arrayOf("--download")).isFailure)
    }
}
