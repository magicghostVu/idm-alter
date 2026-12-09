package downloader.app.bridge

/** Constants shared with the Chrome extension (`extension/`): the port and the extension id must match there. */
object BridgeConfig {
    /** Dynamic/private port range; fixed so the extension knows where to look. */
    const val PORT = 49321
    const val MAX_BODY_BYTES = 65536
    const val PROTOCOL_VERSION = 1

    /** Id of our unpacked extension, derived from the `key` in `extension/manifest.json` (checked by a test). */
    const val EXTENSION_ID = "nkaadhpibomhcikfdagcnmlalimkhood"
}
