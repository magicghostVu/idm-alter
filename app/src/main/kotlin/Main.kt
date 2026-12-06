import androidx.compose.ui.unit.IntSize
import club.eridani.compose.jwm.ApplicationWindow
import downloader.app.AppModel
import downloader.app.runHeadless
import downloader.app.ui.MainScreen
import downloader.engine.DownloadManager
import downloader.engine.Http
import io.github.humbleui.jwm.App
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    if (args.contains("--download")) exitProcess(runHeadless(args))

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val http = Http()
    val manager = DownloadManager(DownloadManager.defaultDataDir(), http, scope)
    manager.load()
    val model = AppModel(manager, scope)
    val defaultDir = System.getenv("USERPROFILE")?.let { "$it\\Downloads" } ?: System.getProperty("user.home")

    App.start {
        ApplicationWindow(
            onClose = {
                // pause everything and flush meta before the process ends; the window must close even if that throws
                try { runBlocking { manager.shutdown() } } finally { exitProcess(0) }
            },
            title = "Downloader",
            winSize = IntSize(900, 600),
            winPos = IntSize(200, 100),
        ) {
            MainScreen(model, scope, defaultDir)
        }
    }
}
