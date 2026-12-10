package downloader.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.Button
import androidx.compose.material.Card
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedButton
import androidx.compose.material.Text
import androidx.compose.material.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import downloader.app.AppModel

/** In-window overlay (no native dialog) like [AddDialog]: the default download folder, typed as a path. */
@Composable
fun SettingsDialog(model: AppModel, onClose: () -> Unit) {
    var dir by remember { mutableStateOf(model.settings.value.downloadDir) }
    var error by remember { mutableStateOf<String?>(null) }

    fun save() {
        error = model.setDownloadDir(dir)
        if (error == null) onClose()
    }

    // scrim; swallows clicks so the list underneath is inert
    Box(
        Modifier.fillMaxSize().background(Color(0x99000000))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        contentAlignment = Alignment.Center,
    ) {
        Card(Modifier.width(620.dp).padding(16.dp), elevation = 8.dp) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Cài đặt", style = MaterialTheme.typography.h6)
                TextField(
                    dir, { dir = it; error = null }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Thư mục tải về mặc định (để trống = Downloads)") },
                )
                error?.let { Text(it, color = MaterialTheme.colors.error) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    OutlinedButton(onClick = onClose) { Text("Đóng") }
                    Button(onClick = { save() }) { Text("Lưu") }
                }
            }
        }
    }
}
