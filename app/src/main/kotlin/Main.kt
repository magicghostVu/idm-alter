import androidx.compose.ui.unit.IntSize
import club.eridani.compose.jwm.ApplicationWindow
import downloader.app.AppIcon
import downloader.app.AppModel
import downloader.app.bridge.BrowserBridge
import downloader.app.bridge.ManagerAddSink
import downloader.app.taskbar.BadgeController
import downloader.app.taskbar.WindowsTaskbarBadge
import downloader.app.runHeadless
import downloader.app.ui.MainScreen
import downloader.engine.AppLog
import downloader.engine.DownloadManager
import downloader.engine.Http
import downloader.engine.SettingsStore
import io.github.humbleui.jwm.App
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    // the exe has no console: everything (ours and Ktor's, via slf4j-jdk14) goes to %APPDATA%\downloader\logs
    AppLog.init()
    val crashLog = Logger.getLogger("downloader.app")
    Thread.setDefaultUncaughtExceptionHandler { t, e -> crashLog.log(Level.SEVERE, "uncaught exception in thread ${t.name}", e) }
    crashLog.info("start mode=${if (args.contains("--download")) "headless" else "ui"}")
    if (args.contains("--download")) exitProcess(runHeadless(args))

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val http = Http()
    val manager = DownloadManager(DownloadManager.defaultDataDir(), http, scope)
    manager.load()
    val model = AppModel(manager, scope, SettingsStore(SettingsStore.defaultFile()))
    // browser downloads go to the default folder (read at each add, so a change in Cài đặt applies at once) with 4 connections and no speed limit
    val bridge = BrowserBridge(ManagerAddSink(manager, destDir = { Path.of(model.settings.value.downloadDir) }))
    bridge.start() // false = port taken: the app just runs without the browser bridge (already logged)
    // number of running downloads on the taskbar icon; any failure of the Windows call is logged once and the app runs on without it
    val badge = WindowsTaskbarBadge()
    BadgeController(model.activeCount, badge, scope) { crashLog.warning("taskbar badge: ${it}") }.start()

    fun exitApp() {
        // pause everything and flush meta before the process ends; the window must close even if that throws
        try { bridge.stop(); badge.close(); runBlocking { manager.shutdown() } } finally { crashLog.info("exit"); AppLog.shutdown(); exitProcess(0) }
    }

    App.start {
        ApplicationWindow(
            // X with downloads running asks first (the overlay in MainScreen calls exitApp on "Thoát")
            onClose = { if (model.requestClose()) exitApp() },
            title = "Downloader",
            winSize = IntSize(900, 600),
            winPos = IntSize(200, 100),
            iconFile = AppIcon.extractToTemp(),
        ) {
            MainScreen(model, scope, ::exitApp)
        }
    }
}
