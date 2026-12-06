package downloader.engine

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MetaStoreTest {
    private fun meta(id: String, auth: Auth = Auth.None, status: DownloadStatus = DownloadStatus.Paused) = DownloadMeta(
        id = id,
        url = "http://example.com/f.bin",
        finalUrl = "http://cdn.example.com/f.bin",
        fileName = "f.bin",
        destPath = "C:\\dl\\f.bin",
        totalSize = 5_000_000_000L,
        etag = "\"abc\"",
        lastModified = "Wed, 21 Oct 2015 07:28:00 GMT",
        rangeSupported = true,
        connections = 4,
        chunks = listOf(Chunk(0, 2_499_999_999L, 1_000L), Chunk(2_500_000_000L, 4_999_999_999L, 2_500_000_000L)),
        status = status,
        error = "boom",
        createdAt = 1_700_000_000_000L,
        completedAt = null,
        request = RequestOptions(auth = auth, headers = mapOf("X-A" to "1"), cookie = "a=b"),
    )

    @Test
    fun `save then loadAll round-trips every field incl Auth subtypes and chunks`(@TempDir dir: Path) {
        val store = MetaStore(dir)
        val all = listOf(
            meta("n", Auth.None),
            meta("b", Auth.Basic("user", "pässwörd")),
            meta("t", Auth.Bearer("tok")),
        )
        all.forEach(store::save)
        val loaded = store.loadAll().associateBy { it.id }
        assertEquals(all.associateBy { it.id }, loaded)
    }

    @Test
    fun `save overwrites atomically and leaves no tmp file`(@TempDir dir: Path) {
        val store = MetaStore(dir)
        repeat(50) { i -> store.save(meta("x").copy(error = "e$i")) }
        assertEquals("e49", store.loadAll().single().error)
        Files.list(dir).use { s -> assertEquals(listOf("x.json"), s.map { it.fileName.toString() }.toList()) }
    }

    @Test
    fun `loadAll skips a corrupt json file and an unknown schemaVersion and returns the rest`(@TempDir dir: Path) {
        val store = MetaStore(dir)
        store.save(meta("good"))
        Files.writeString(dir.resolve("corrupt.json"), "{ not json")
        Files.writeString(dir.resolve("empty.json"), "")
        val future = meta("future").copy(schemaVersion = 99)
        store.save(future)
        assertEquals(listOf("good"), store.loadAll().map { it.id })
    }

    @Test
    fun `delete removes file and deleting a missing id does not throw`(@TempDir dir: Path) {
        val store = MetaStore(dir)
        store.save(meta("a"))
        store.delete("a")
        assertTrue(store.loadAll().isEmpty())
        store.delete("never-existed")
    }

    @Test
    fun `loadAll on a missing dir returns empty list`(@TempDir dir: Path) {
        assertTrue(MetaStore(dir.resolve("nope")).loadAll().isEmpty())
    }

    @Test
    fun `save creates the directory`(@TempDir dir: Path) {
        val store = MetaStore(dir.resolve("a/b"))
        store.save(meta("z"))
        assertEquals(1, store.loadAll().size)
    }

    @Test
    fun `chunk isDone and remaining use long math`() {
        val done = Chunk(start = 5_000_000_000L, end = 5_000_000_099L, pos = 5_000_000_100L)
        assertTrue(done.isDone)
        assertEquals(0L, done.remaining)
        val partial = Chunk(5_000_000_000L, 5_000_000_099L, 5_000_000_040L)
        assertFalse(partial.isDone)
        assertEquals(60L, partial.remaining)
    }
}
