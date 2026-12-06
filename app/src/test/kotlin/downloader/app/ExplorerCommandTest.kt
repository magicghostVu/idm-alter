package downloader.app

import kotlin.test.Test
import kotlin.test.assertEquals

class ExplorerCommandTest {
    // Measured on Windows 11 (probe of the real explorer.exe): `/select,"path"` or `/select,path` as ONE argument made
    // Explorer open Documents when the path had a space; `/select,` and the path as TWO arguments selected the file.
    @Test
    fun `explorer gets the comma and the path as two arguments so paths with spaces still select the file`() {
        val path = "C:/Users/a b/Downloads/f (1)"
        assertEquals(listOf("explorer.exe", "/select,", path), explorerSelectCommand(path))
    }
}
