package downloader.engine

object ChunkPlanner {
    const val MIN_CHUNK = 2L * 1024 * 1024

    /** Splits [total] bytes into `min(connections, ceil(total / minChunk))` (at least 1) contiguous chunks; empty for total <= 0. */
    fun plan(total: Long, connections: Int, minChunk: Long = MIN_CHUNK): List<Chunk> {
        if (total <= 0) return emptyList()
        val byMin = (total + minChunk - 1) / minChunk
        val count = maxOf(1L, minOf(connections.toLong(), byMin))
        val base = total / count
        val extra = total % count // the first `extra` chunks get one more byte
        val out = ArrayList<Chunk>(count.toInt())
        var start = 0L
        for (i in 0 until count) {
            val len = base + if (i < extra) 1 else 0
            out += Chunk(start, start + len - 1, start)
            start += len
        }
        return out
    }
}
