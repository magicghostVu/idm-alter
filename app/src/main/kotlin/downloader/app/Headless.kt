package downloader.app

import downloader.engine.Auth
import downloader.engine.DownloadManager
import downloader.engine.DownloadStatus
import downloader.engine.Http
import downloader.engine.RequestOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path

/** Arguments of the windowless `--download <url> --out <dir>` mode (used by the native smoke test). */
class HeadlessArgs(
    val url: String,
    val outDir: String,
    val options: RequestOptions,
    val connections: Int,
    val resultFile: String?,
    /** Bytes per second (`--limit` is in KB/s); null = unlimited. */
    val speedLimit: Long? = null,
) {
    companion object {
        fun parse(args: Array<String>): Result<HeadlessArgs> = runCatching {
            fun value(flag: String): String? {
                val i = args.indexOf(flag)
                if (i < 0) return null
                return args.getOrNull(i + 1)?.takeIf { !it.startsWith("--") } ?: error("$flag needs a value")
            }
            val url = value("--download") ?: error("--download <url> is required")
            val out = value("--out") ?: error("--out <dir> is required")
            val conns = value("--connections")?.let { it.toIntOrNull() ?: error("--connections must be a number") } ?: 4
            val auth = value("--auth-bearer")?.let { Auth.Bearer(it) } ?: Auth.None
            val limit = value("--limit")?.let { AddRequestParser.parseSpeedLimit(it).getOrThrow() }
            HeadlessArgs(url, out, RequestOptions(auth = auth, cookie = value("--cookie")), conns, value("--result"), limit)
        }
    }
}

/** Downloads one file without any window. Prints and returns `OK <path> <bytes> <ms>` (exit code 0) or `FAILED <error>` (1). */
fun runHeadless(args: Array<String>): Int {
    val parsed = HeadlessArgs.parse(args)
    val a = parsed.getOrElse { return report(null, "FAILED ${it.message}", 1) }
    val dataDir = Files.createTempDirectory("downloader-headless")
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val t0 = System.currentTimeMillis()
    try {
        return runBlocking {
            Http().use { http ->
                val manager = DownloadManager(dataDir, http, scope)
                val id = try {
                    manager.add(a.url, Path.of(a.outDir), a.options, a.connections, a.speedLimit)
                } catch (e: IllegalArgumentException) {
                    return@runBlocking report(a.resultFile, "FAILED ${e.message}", 1)
                }
                val st = manager.downloads.value.first { it.id == id }.state
                    .first { it.status == DownloadStatus.Completed || it.status == DownloadStatus.Failed }
                manager.shutdown()
                if (st.status == DownloadStatus.Completed) {
                    val path = Path.of(a.outDir).resolve(st.fileName)
                    report(a.resultFile, "OK $path ${Files.size(path)} ${System.currentTimeMillis() - t0}", 0)
                } else {
                    report(a.resultFile, "FAILED ${st.error}", 1)
                }
            }
        }
    } finally {
        scope.cancel()
        dataDir.toFile().deleteRecursively()
    }
}

private fun report(resultFile: String?, line: String, code: Int): Int {
    println(line)
    if (resultFile != null) Files.writeString(Path.of(resultFile), line + "\n")
    return code
}
