package downloader.engine

import io.ktor.http.HttpHeaders

data class ProbeResult(
    val totalSize: Long?,
    val rangeSupported: Boolean,
    val etag: String?,
    val lastModified: String?,
    val finalUrl: String,
    val fileNameHint: String?,
)

/** `GET` with `Range: bytes=0-0`: a 206 + Content-Range proves range support and gives the total size. */
suspend fun probe(http: Http, url: String, options: RequestOptions): ProbeResult =
    http.execute(url, options, mapOf(HttpHeaders.Range to "bytes=0-0")) { resp ->
        val status = resp.status.value
        val h = resp.headers
        val common = Triple(h[HttpHeaders.ETag], h[HttpHeaders.LastModified], h[HttpHeaders.ContentDisposition])
        val finalUrl = resp.call.request.url.toString()
        fun result(total: Long?, ranges: Boolean) =
            ProbeResult(total, ranges, common.first, common.second, finalUrl, common.third)
        when {
            status == 206 -> {
                val total = h[HttpHeaders.ContentRange]?.substringAfterLast('/')?.trim()?.toLongOrNull()
                result(total, true)
            }
            status == 416 && h[HttpHeaders.ContentRange]?.trim() == "bytes */0" -> result(0L, false)
            status in 200..299 -> result(h[HttpHeaders.ContentLength]?.toLongOrNull(), false)
            else -> throw HttpStatusException(status, "HTTP $status ${resp.status.description}")
        }
    }
