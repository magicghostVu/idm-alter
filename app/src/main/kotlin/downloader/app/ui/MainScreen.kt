package downloader.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.Button
import androidx.compose.material.Divider
import androidx.compose.material.LinearProgressIndicator
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedButton
import androidx.compose.material.Text
import androidx.compose.material.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import downloader.app.AppModel
import downloader.app.RowUi
import downloader.engine.DownloadStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
fun MainScreen(model: AppModel, scope: CoroutineScope, onExit: () -> Unit) {
    val rows by model.rows.collectAsState()
    val confirmExit by model.closeConfirmation.collectAsState()
    val running by model.activeCount.collectAsState()
    var showAdd by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    MaterialTheme {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(
                    title = { Text("Downloader") },
                    actions = {
                        OutlinedButton(onClick = { showSettings = true }, modifier = Modifier.padding(end = 8.dp)) { Text("Cài đặt") }
                        Button(onClick = { showAdd = true }, modifier = Modifier.padding(end = 12.dp)) { Text("Thêm") }
                    },
                )
                if (rows.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Chưa có tải xuống nào. Bấm Thêm để dán một liên kết.")
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(rows, key = { it.id }) { row ->
                            RowItem(row, model, scope)
                            Divider()
                        }
                    }
                }
            }
            if (showAdd) AddDialog(model) { showAdd = false }
            if (showSettings) SettingsDialog(model) { showSettings = false }
            if (confirmExit) ConfirmExitDialog(running, onStay = model::cancelClose, onExit = onExit)
        }
    }
}

private fun statusText(s: DownloadStatus) = when (s) {
    DownloadStatus.Probing -> "Đang kiểm tra liên kết"
    DownloadStatus.Downloading -> "Đang tải"
    DownloadStatus.Paused -> "Tạm dừng"
    DownloadStatus.Completed -> "Hoàn tất"
    DownloadStatus.Failed -> "Lỗi"
}

@Composable
private fun RowItem(row: RowUi, model: AppModel, scope: CoroutineScope) {
    var confirmCancel by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(row.name, fontWeight = FontWeight.Bold)
        val p = row.progressPercent
        if (row.status == DownloadStatus.Completed) {
            LinearProgressIndicator(progress = 1f, modifier = Modifier.fillMaxWidth())
        } else if (p != null) {
            LinearProgressIndicator(progress = p / 100f, modifier = Modifier.fillMaxWidth())
        } else if (row.status == DownloadStatus.Downloading || row.status == DownloadStatus.Probing) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        val line = listOfNotNull(
            statusText(row.status),
            p?.let { "$it%" },
            row.sizeText.takeIf { it.isNotEmpty() },
            row.speedText.takeIf { it.isNotEmpty() },
            row.etaText.takeIf { it.isNotEmpty() }?.let { "còn $it" },
        ).joinToString(" · ")
        Text(line, style = MaterialTheme.typography.body2)
        row.error?.let { Text(it, color = MaterialTheme.colors.error, style = MaterialTheme.typography.body2) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (row.canPause) OutlinedButton(onClick = { scope.launch { model.pause(row.id) } }) { Text("Tạm dừng") }
            if (row.canResume) OutlinedButton(onClick = { model.resume(row.id) }) { Text(if (row.status == DownloadStatus.Failed) "Thử lại" else "Tiếp tục") }
            if (row.status == DownloadStatus.Completed) OutlinedButton(onClick = { model.openFolder(row.id) }) { Text("Mở thư mục") }
            if (row.canCancel) {
                OutlinedButton(onClick = {
                    if (confirmCancel) { confirmCancel = false; scope.launch { model.cancel(row.id) } } else confirmCancel = true
                }) { Text(if (confirmCancel) "Xoá file dở dang? Bấm lại để xác nhận" else "Huỷ") }
            }
            if (row.canRemove) OutlinedButton(onClick = { model.remove(row.id) }) { Text("Bỏ khỏi danh sách") }
        }
    }
}
