package downloader.engine

import kotlinx.serialization.Serializable

/** One byte range of the file. [pos] is the next byte to write; the chunk is done when pos > end. */
@Serializable
data class Chunk(val start: Long, val end: Long, val pos: Long) {
    val isDone: Boolean get() = pos > end
    val remaining: Long get() = if (pos > end) 0L else end - pos + 1
}

@Serializable
sealed interface Auth {
    @Serializable
    object None : Auth

    @Serializable
    data class Basic(val user: String, val password: String) : Auth {
        override fun toString() = "Basic(user=$user, password=***)"
    }

    @Serializable
    data class Bearer(val token: String) : Auth {
        override fun toString() = "Bearer(token=***)"
    }
}

@Serializable
data class RequestOptions(
    val auth: Auth = Auth.None,
    val headers: Map<String, String> = emptyMap(),
    val cookie: String? = null,
)

/** Probing and Downloading are runtime-only; they are never meaningful on disk (loaded as Paused). */
@Serializable
enum class DownloadStatus { Probing, Downloading, Paused, Completed, Failed }

@Serializable
data class DownloadMeta(
    val schemaVersion: Int = 1,
    val id: String,
    val url: String,
    val finalUrl: String? = null,
    val fileName: String,
    val destPath: String,
    val totalSize: Long? = null,
    val etag: String? = null,
    val lastModified: String? = null,
    val rangeSupported: Boolean = false,
    val connections: Int = 4,
    val chunks: List<Chunk> = emptyList(),
    val status: DownloadStatus,
    val error: String? = null,
    val createdAt: Long,
    val completedAt: Long? = null,
    val request: RequestOptions = RequestOptions(),
    /** Bytes per second for the whole download; null = unlimited. */
    val speedLimit: Long? = null,
)
