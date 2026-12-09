package downloader.app.bridge

import downloader.engine.Auth
import downloader.engine.RequestOptions
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** One download the browser hands over (`POST /add`). */
data class BrowserAdd(val url: String, val referrer: String?, val userAgent: String?, val cookie: String?) {
    /** Referer and User-Agent go as headers, the cookie as the cookie; blank values are left out. */
    fun toRequestOptions(): RequestOptions {
        val headers = buildMap {
            if (!referrer.isNullOrBlank()) put("Referer", referrer)
            if (!userAgent.isNullOrBlank()) put("User-Agent", userAgent)
        }
        return RequestOptions(Auth.None, headers, cookie?.takeIf { it.isNotBlank() })
    }

    companion object {
        /** Throws [IllegalArgumentException] with a readable message (it is sent back to the extension, never logged). */
        fun parse(body: String): BrowserAdd {
            val root = try {
                Json.parseToJsonElement(body)
            } catch (e: SerializationException) {
                throw IllegalArgumentException("The request body is not valid JSON")
            } as? JsonObject ?: throw IllegalArgumentException("The request body must be a JSON object")
            val version = (root["v"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            require(version == BridgeConfig.PROTOCOL_VERSION) { "Unsupported protocol version" }
            val url = root["url"].let { it as? JsonPrimitive }?.takeIf { it.isString }?.content
                ?: throw IllegalArgumentException("Field \"url\" is required and must be a string")
            return BrowserAdd(url, optional(root, "referrer"), optional(root, "userAgent"), optional(root, "cookie"))
        }

        /** Absent or null is null; anything but a string, or a string with control characters, is refused (header injection). */
        private fun optional(root: JsonObject, name: String): String? {
            val e = root[name] ?: return null
            if (e is JsonNull) return null
            val p = e as? JsonPrimitive
            require(p != null && p.isString) { "Field \"$name\" must be a string" }
            val text = p.content
            require(text.none { (it.code < 0x20 && it != '\t') || it.code == 0x7F }) { "Field \"$name\" has control characters" }
            // the JDK HttpClient refuses header values above U+00FF; refusing here keeps the browser's download (400)
            // instead of accepting it and failing later
            require(text.none { it.code > 0xFF }) { "Field \"$name\" has characters that cannot be sent in a header" }
            return text
        }
    }
}

sealed interface AddResult {
    data class Added(val id: String) : AddResult
    data class Rejected(val message: String) : AddResult
}

/** Where the bridge sends accepted requests; the real one is [ManagerAddSink]. May throw IllegalStateException when the app is shutting down. */
fun interface AddSink {
    fun add(req: BrowserAdd): AddResult
}
