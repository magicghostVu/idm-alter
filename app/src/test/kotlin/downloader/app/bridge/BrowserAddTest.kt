package downloader.app.bridge

import downloader.engine.Auth
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class BrowserAddTest {
    private fun bad(json: String) = assertThrows(IllegalArgumentException::class.java) { BrowserAdd.parse(json) }

    @Test
    fun `parse reads all four fields`() {
        val a = BrowserAdd.parse("""{"v":1,"url":"https://h.example/f.zip","referrer":"https://r.example/p","userAgent":"UA/1","cookie":"a=b; c=d"}""")
        assertEquals(BrowserAdd("https://h.example/f.zip", "https://r.example/p", "UA/1", "a=b; c=d"), a)
    }

    @Test
    fun `parse accepts a body with only url`() {
        assertEquals(BrowserAdd("https://h.example/f", null, null, null), BrowserAdd.parse("""{"v":1,"url":"https://h.example/f"}"""))
    }

    @Test
    fun `parse ignores unknown fields`() {
        assertEquals("https://h.example/f", BrowserAdd.parse("""{"v":1,"url":"https://h.example/f","future":{"x":[1,2]}}""").url)
    }

    @Test fun `parse rejects v 2`() { bad("""{"v":2,"url":"https://h.example/f"}""") }
    @Test fun `parse rejects a missing v`() { bad("""{"url":"https://h.example/f"}""") }
    @Test fun `parse rejects v as a string`() { bad("""{"v":"1","url":"https://h.example/f"}""") }
    @Test fun `parse rejects a missing url`() { bad("""{"v":1}""") }
    @Test fun `parse rejects a non-string url`() { bad("""{"v":1,"url":5}""") }
    @Test fun `parse rejects a non-string optional field`() { bad("""{"v":1,"url":"https://h.example/f","cookie":5}""") }
    @Test fun `parse rejects text that is not JSON`() { bad("not json") }
    @Test fun `parse rejects a JSON array`() { bad("""[1,2]""") }
    @Test fun `parse rejects an empty body`() { bad("") }

    @Test
    fun `parse rejects CR LF in cookie, referrer and userAgent`() {
        for (field in listOf("cookie", "referrer", "userAgent")) {
            bad("""{"v":1,"url":"https://h.example/f","$field":"a=b\r\nX-Evil: 1"}""")
            bad("""{"v":1,"url":"https://h.example/f","$field":"a=b\nX-Evil: 1"}""")
            bad("""{"v":1,"url":"https://h.example/f","$field":"a=b\u0000"}""")
            bad("""{"v":1,"url":"https://h.example/f","$field":"a=b\u007f"}""")
        }
    }

    @Test
    fun `parse rejects characters above U+00FF that the HTTP client cannot send as a header`() {
        for (field in listOf("cookie", "referrer", "userAgent")) {
            bad("""{"v":1,"url":"https://h.example/f","$field":"a=bạ"}""") // Vietnamese letter in a raw UTF-8 cookie
        }
    }

    @Test
    fun `parse keeps Latin-1 characters in a header value`() {
        assertEquals("a=café", BrowserAdd.parse("""{"v":1,"url":"https://h.example/f","cookie":"a=café"}""").cookie)
    }

    @Test
    fun `parse allows a tab in a header value`() {
        assertEquals("a=b\tc", BrowserAdd.parse("""{"v":1,"url":"https://h.example/f","cookie":"a=b\tc"}""").cookie)
    }

    @Test
    fun `toRequestOptions maps referrer and UA to headers and cookie to cookie`() {
        val o = BrowserAdd("https://h.example/f", "https://r.example/p", "UA/1", "a=b").toRequestOptions()
        assertEquals(Auth.None, o.auth)
        assertEquals(mapOf("Referer" to "https://r.example/p", "User-Agent" to "UA/1"), o.headers)
        assertEquals("a=b", o.cookie)
    }

    @Test
    fun `blank optionals produce empty options`() {
        val o = BrowserAdd("https://h.example/f", "", "  ", "").toRequestOptions()
        assertEquals(emptyMap<String, String>(), o.headers)
        assertNull(o.cookie)
    }
}
