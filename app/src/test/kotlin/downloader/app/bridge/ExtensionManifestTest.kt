package downloader.app.bridge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64

/** Guards against drift between `extension/manifest.json` (its `key` fixes the extension id) and [BridgeConfig.EXTENSION_ID]. */
class ExtensionManifestTest {
    // gradle runs the app tests with the module directory (app/) as working directory
    private val manifestPath: Path = Path.of("..", "extension", "manifest.json")
    private val manifest: JsonObject get() = Json.parseToJsonElement(Files.readString(manifestPath)).jsonObject

    /** Chrome's rule: SHA-256 of the DER public key, first 16 bytes, each hex digit 0..f written as a..p. */
    private fun idFromKey(base64Key: String): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(base64Key))
        return hash.take(16).joinToString("") { b ->
            val v = b.toInt() and 0xFF
            "" + ('a' + (v shr 4)) + ('a' + (v and 0x0F))
        }
    }

    @Test
    fun `BridgeConfig EXTENSION_ID matches the key in the manifest`() {
        val derived = idFromKey(manifest["key"]!!.jsonPrimitive.content)
        assertEquals(32, derived.length)
        assertEquals(derived, BridgeConfig.EXTENSION_ID)
    }

    @Test
    fun `manifest is MV3 with the permissions the extension needs`() {
        val m = manifest
        assertEquals(3, m["manifest_version"]!!.jsonPrimitive.content.toInt())
        val permissions = m["permissions"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertTrue(permissions.containsAll(setOf("downloads", "cookies", "storage")), "permissions: $permissions")
        val hosts = (m["host_permissions"] as JsonArray).map { it.jsonPrimitive.content }
        assertTrue("<all_urls>" in hosts, "host_permissions: $hosts")
        val worker = m["background"]!!.jsonObject
        assertEquals("background.js", worker["service_worker"]!!.jsonPrimitive.content)
        assertEquals("module", worker["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `EXTENSION_ID is 32 letters from a to p`() {
        assertTrue(Regex("[a-p]{32}").matches(BridgeConfig.EXTENSION_ID), BridgeConfig.EXTENSION_ID)
    }
}
