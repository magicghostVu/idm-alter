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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Button
import androidx.compose.material.Card
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedButton
import androidx.compose.material.RadioButton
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import downloader.app.AddRequest
import downloader.app.AppModel
import downloader.app.AuthKind

/** In-window overlay (no native dialog): link, save folder and the collapsible advanced options. */
@Composable
fun AddDialog(model: AppModel, onClose: () -> Unit) {
    var url by remember { mutableStateOf("") }
    var dir by remember { mutableStateOf(model.settings.value.downloadDir) }
    var advanced by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf(AuthKind.None) }
    var user by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var headers by remember { mutableStateOf("") }
    var cookie by remember { mutableStateOf("") }
    var connections by remember { mutableStateOf("4") }
    var speedLimit by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val req = AddRequest(url, dir, kind, user, secret, headers, cookie, connections, speedLimit)
        error = model.add(req)
        if (error == null) onClose()
    }

    // scrim; swallows clicks so the list underneath is inert
    Box(
        Modifier.fillMaxSize().background(Color(0x99000000))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        contentAlignment = Alignment.Center,
    ) {
        Card(Modifier.width(620.dp).padding(16.dp), elevation = 8.dp) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Thêm liên kết tải về", style = MaterialTheme.typography.h6)
                TextField(url, { url = it; error = null }, label = { Text("Liên kết (http/https)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                TextField(dir, { dir = it }, label = { Text("Thư mục lưu") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Nâng cao ▲" else "Nâng cao ▼") }
                if (advanced) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        for ((k, label) in listOf(AuthKind.None to "Không xác thực", AuthKind.Basic to "Basic", AuthKind.Bearer to "Bearer")) {
                            RadioButton(selected = kind == k, onClick = { kind = k })
                            Text(label, Modifier.padding(end = 12.dp))
                        }
                    }
                    if (kind == AuthKind.Basic) {
                        TextField(user, { user = it }, label = { Text("Tên đăng nhập") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                    if (kind != AuthKind.None) {
                        TextField(
                            secret, { secret = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            label = { Text(if (kind == AuthKind.Basic) "Mật khẩu" else "Token") },
                            visualTransformation = PasswordVisualTransformation(),
                        )
                    }
                    TextField(
                        headers, { headers = it }, modifier = Modifier.fillMaxWidth(), maxLines = 4,
                        label = { Text("Header tuỳ chỉnh (mỗi dòng một cái, dạng Tên: giá trị)") },
                        visualTransformation = VisualTransformation.None,
                    )
                    TextField(cookie, { cookie = it }, label = { Text("Cookie") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    TextField(connections, { connections = it }, label = { Text("Số kết nối (1–16, mặc định 4)") }, singleLine = true, modifier = Modifier.width(260.dp))
                    TextField(
                        speedLimit, { speedLimit = it; error = null }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Giới hạn tốc độ (KB/s, để trống = không giới hạn)") },
                    )
                }
                error?.let { Text(it, color = MaterialTheme.colors.error) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    OutlinedButton(onClick = onClose) { Text("Đóng") }
                    Button(onClick = { submit() }) { Text("Tải về") }
                }
            }
        }
    }
}
