package downloader.engine

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

class InsufficientSpaceException(val needed: Long, val available: Long) :
    IOException("Not enough free disk space: need $needed bytes, have $available")

object FileAllocator {
    /**
     * Creates [path] as a sparse file of exactly [size] bytes (the whole size is checked against free space first).
     * SPARSE is a hint: NTFS then keeps holes instead of zero-filling up to the first far write.
     */
    fun allocate(
        path: Path,
        size: Long,
        freeSpace: (Path) -> Long = { Files.getFileStore(it.toAbsolutePath().parent).usableSpace },
    ): FileChannel {
        val available = freeSpace(path)
        if (available < size) throw InsufficientSpaceException(size, available)
        val fc = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SPARSE)
        try {
            if (size > 0) fc.write(ByteBuffer.wrap(ByteArray(1)), size - 1) // extends to full length
            return fc
        } catch (e: Throwable) {
            try { fc.close() } catch (_: IOException) {}
            try { Files.deleteIfExists(path) } catch (_: IOException) {}
            throw e
        }
    }

    fun openExisting(path: Path, expectedSize: Long): FileChannel {
        if (!Files.isRegularFile(path)) throw IOException("Partial file is missing: $path")
        val fc = FileChannel.open(path, StandardOpenOption.WRITE)
        if (fc.size() != expectedSize) {
            val actual = fc.size()
            fc.close()
            throw IOException("Partial file has wrong size ($actual, expected $expectedSize): $path")
        }
        return fc
    }
}
