package com.bbbond.dshapp

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.view.WindowCompat
import com.bbbond.dshapp.ui.isAppThemeDark
import com.bbbond.dshapp.ui.DSHAppTheme
import com.bbbond.dshapp.ui.LiquidGlassRoot
import com.bbbond.dshapp.ui.RootNav
import com.bbbond.dshapp.ui.UiPreferences
import com.bbbond.dshapp.ui.UiSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class MainActivity : ComponentActivity() {

    private val sharedUrlHolder = SharedUrlHolder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        sharedUrlHolder.set(extractSharedUrl(intent))
        intent?.removeExtra(Intent.EXTRA_TEXT)
        setContent {
            val settingsFlow = remember { UiPreferences.settings(applicationContext) }
            val settings by settingsFlow.collectAsState(initial = UiSettings())
            val dark = isAppThemeDark(settings)
            LaunchedEffect(dark) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            DSHAppTheme(settings) {
                LiquidGlassRoot(enabled = settings.glassEnabled) {
                    RootNav(sharedUrlHolder = sharedUrlHolder)
                }
            }
            // 最近任务缩略图/截屏保护：仅影响本应用的窗口，不改变 WebView 内容。
            LaunchedEffect(settings.blockScreenshots) {
                if (settings.blockScreenshots) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        }
    }

    /// Activity 被复用时收到的分享链接。
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        sharedUrlHolder.set(extractSharedUrl(intent))
        intent.removeExtra(Intent.EXTRA_TEXT)
    }

    /// ACTION_SEND 分享入口：提取 text/plain 中的 http/https URL。
    /// 仅接受可解析为 http(s) 的内容，其余忽略（按普通启动处理）。
    private fun extractSharedUrl(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_SEND) return null
        if (intent.type != null && intent.type != "text/plain") return null
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return null
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val candidate = Regex("https?://[^\\s<>\\\"]+", RegexOption.IGNORE_CASE).find(trimmed)?.value ?: return null
        val scheme = Uri.parse(candidate)?.scheme?.lowercase()
        return if (scheme == "http" || scheme == "https") candidate else null
    }
}

/// 冷启动和运行期共用的内存分享入口。
class SharedUrlHolder {
    private val _pending = MutableStateFlow<String?>(null)
    val pending: StateFlow<String?> = _pending

    fun set(url: String?) {
        if (url != null) _pending.value = url
    }

    fun consume(url: String): Boolean = _pending.compareAndSet(url, null)
}
