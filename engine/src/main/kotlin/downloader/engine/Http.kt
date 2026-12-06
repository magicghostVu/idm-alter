package downloader.engine

import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import java.io.IOException
import java.net.URI
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class HttpStatusException(val status: Int, message: String) : IOException(message)

/**
 * Thin layer over the Ktor client: manual redirect following and per-host credential scoping.
 * User-supplied credentials/headers/cookie go only to the host of the ORIGINAL url, never to another host after a redirect.
 */
class Http(val client: HttpClient = newClient(), val headerTimeoutMs: Long = 30_000) : AutoCloseable {

    private sealed interface Hop<out T> {
        class Redirect(val location: String) : Hop<Nothing>
        class Done<T>(val value: T) : Hop<T>
    }

    /** Follows up to [MAX_REDIRECTS] redirects; [block] runs on the final response while its body is still open. */
    suspend fun <T> execute(
        url: String,
        options: RequestOptions,
        extraHeaders: Map<String, String> = emptyMap(),
        block: suspend (HttpResponse) -> T,
    ): T {
        val originHost = hostOf(url)
        var current = url
        repeat(MAX_REDIRECTS + 1) {
            val scoped = hostOf(current).equals(originHost, ignoreCase = true)
            val hop = coroutineScope {
                // the connect timeout does not cover a server that accepts and then never answers: give up on the headers
                val answered = AtomicBoolean(false)
                val watchdog = launch {
                    delay(headerTimeoutMs)
                    if (!answered.get()) throw IOException("The server did not answer within ${headerTimeoutMs / 1000.0} s")
                }
                client.prepareGet(current) {
                    if (scoped) applyOptions(options)
                    extraHeaders.forEach { (k, v) -> header(k, v) }
                }.execute { resp ->
                    answered.set(true)
                    watchdog.cancel()
                    val code = resp.status.value
                    val loc = resp.headers[HttpHeaders.Location]
                    if (code in REDIRECTS && loc != null) Hop.Redirect(loc) else Hop.Done(block(resp))
                }
            }
            when (hop) {
                is Hop.Done -> return hop.value
                is Hop.Redirect -> {
                    val next = try { URI(current).resolve(hop.location) } catch (e: Exception) {
                        throw IOException("Bad redirect target")
                    }
                    if (next.scheme?.lowercase() !in setOf("http", "https")) throw IOException("Redirect to unsupported scheme")
                    current = next.toString()
                }
            }
        }
        throw IOException("too many redirects")
    }

    private fun io.ktor.client.request.HttpRequestBuilder.applyOptions(o: RequestOptions) {
        when (val a = o.auth) {
            Auth.None -> {}
            is Auth.Basic -> header(
                HttpHeaders.Authorization,
                "Basic " + Base64.getEncoder().encodeToString("${a.user}:${a.password}".toByteArray(Charsets.UTF_8)),
            )
            is Auth.Bearer -> header(HttpHeaders.Authorization, "Bearer ${a.token}")
        }
        o.headers.forEach { (k, v) -> header(k, v) }
        o.cookie?.let { header(HttpHeaders.Cookie, it) }
    }

    override fun close() = client.close()

    companion object {
        const val MAX_REDIRECTS = 10
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)

        private fun hostOf(url: String): String =
            try { URI(url).host.orEmpty() } catch (_: Exception) { "" }

        fun newClient(): HttpClient = HttpClient(Java) {
            followRedirects = false
            expectSuccess = false
            engine { protocolVersion = java.net.http.HttpClient.Version.HTTP_1_1 }
            install(HttpTimeout) { connectTimeoutMillis = 15_000 }
        }
    }
}
