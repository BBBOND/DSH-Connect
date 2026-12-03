package com.bbbond.dshapp.ui

import android.webkit.HttpAuthHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap

internal data class AuthRequest(
    val handler: HttpAuthHandler,
    val host: String,
    val realm: String,
)

/**
 * HTTP Basic Auth 的 P1 支持：凭据只留在本进程内存，不写入 Profile/DataStore/日志。
 * 同一进程内同一 host+realm 可复用；退出进程即清除。需要持久记忆时再做 Keystore 加密区。
 */
class BrowserAuthController {
    internal var pending by mutableStateOf<AuthRequest?>(null)
        private set

    private val session = ConcurrentHashMap<String, Pair<String, String>>()

    fun request(handler: HttpAuthHandler, host: String, realm: String) {
        val key = "$host\u0000$realm"
        val saved = session[key]
        if (saved != null) {
            if (handler.useHttpAuthUsernamePassword()) handler.proceed(saved.first, saved.second)
            else handler.cancel()
            return
        }
        pending = AuthRequest(handler, host, realm)
    }

    fun submit(username: String, password: String) {
        val request = pending ?: return
        pending = null
        session["${request.host}\u0000${request.realm}"] = username to password
        request.handler.proceed(username, password)
    }

    fun cancel() {
        pending?.handler?.cancel()
        pending = null
    }

    fun clearSession() = session.clear()
}

@Composable
fun rememberBrowserAuth(): BrowserAuthController {
    val controller = remember { BrowserAuthController() }
    val request = controller.pending
    if (request != null) {
        var username by remember(request) { mutableStateOf("") }
        var password by remember(request) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { controller.cancel() },
            title = { Text("需要 HTTP 认证") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("服务器要求 Basic Auth。凭据只保存在本次应用会话内，不写入连接配置。")
                    Text("${request.host} · ${request.realm}", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        username, { username = it },
                        label = { Text("用户名") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        password, { password = it },
                        label = { Text("密码") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { controller.submit(username, password) }, enabled = username.isNotBlank()) { Text("继续") }
            },
            dismissButton = { TextButton(onClick = { controller.cancel() }) { Text("取消") } },
        )
    }
    return controller
}