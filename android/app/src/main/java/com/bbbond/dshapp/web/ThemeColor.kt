package com.bbbond.dshapp.web

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface

/**
 * 网页主题色桥。
 *
 * 网页用标准的 `<meta name="theme-color" content="#RRGGBB">` 声明状态栏底色（Chrome 与
 * 各家 ROM 的主题色约定），WebView 自己不会把这条元信息交给系统状态栏，所以这里在页面
 * 加载完成后注入一段观察脚本，把当前值通过 [BRIDGE_NAME] 回传给原生。
 *
 * 约定：网页没有声明、声明了无法解析的值、或页面把标签删掉时，回调 null，
 * 由调用方回退到应用自己的页面底色。
 */
internal class ThemeColorBridge(private val onColor: (Int?) -> Unit) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun setColor(value: String?) {
        val parsed = ThemeColor.parse(value)
        // 桥方法运行在 WebView 的 JavaBridge 线程，Compose 状态必须在主线程写入。
        main.post { onColor(parsed) }
    }

    companion object {
        const val BRIDGE_NAME = "DshTheme"

        /**
         * 注入到页面的观察脚本：读取并持续跟踪 `meta[name=theme-color]` 的变化，
         * 单页应用切换路由时会替换该标签，这里用 MutationObserver 跟随。
         */
        val SCRIPT: String = """
            (function () {
              try {
                if (window.__dshThemeWatching) { return; }
                window.__dshThemeWatching = true;
                var last = null;
                function read() {
                  var meta = document.querySelector('meta[name="theme-color"]');
                  var value = meta && meta.getAttribute('content') ? meta.getAttribute('content').trim() : '';
                  if (value === last) { return; }
                  last = value;
                  try { window.$BRIDGE_NAME.setColor(value); } catch (e) { /* Ignore until the bridge is ready */ }
                }
                read();
                var head = document.head || document.documentElement;
                if (head) {
                  new MutationObserver(read).observe(head, {
                    childList: true,
                    subtree: true,
                    attributes: true,
                    attributeFilter: ['content', 'name']
                  });
                }
              } catch (e) { /* Keep the default surface when scripts are blocked */ }
            })();
        """.trimIndent()
    }
}

/** 把网页给出的颜色字符串解析成 ARGB；无法识别时返回 null。 */
internal object ThemeColor {

    fun parse(raw: String?): Int? {
        val value = raw?.trim()?.lowercase()
        if (value.isNullOrEmpty()) return null
        return when {
            value.startsWith("#") -> parseHex(value.substring(1))
            value.startsWith("rgb(") && value.endsWith(")") ->
                parseRgb(value.substring(4, value.length - 1), alphaSeparate = false)
            value.startsWith("rgba(") && value.endsWith(")") ->
                parseRgb(value.substring(5, value.length - 1), alphaSeparate = true)
            else -> null
        }
    }

    private fun parseHex(hex: String): Int? {
        if (hex.any { it !in "0123456789abcdef" }) return null
        return when (hex.length) {
            3 -> {
                val r = hex[0].digit() * 17
                val g = hex[1].digit() * 17
                val b = hex[2].digit() * 17
                argb(0xFF, r, g, b)
            }
            4 -> {
                val r = hex[0].digit() * 17
                val g = hex[1].digit() * 17
                val b = hex[2].digit() * 17
                val a = hex[3].digit() * 17
                argb(a, r, g, b)
            }
            6 -> argb(
                0xFF,
                hex.substring(0, 2).toInt(16),
                hex.substring(2, 4).toInt(16),
                hex.substring(4, 6).toInt(16),
            )
            8 -> argb(
                hex.substring(6, 8).toInt(16),
                hex.substring(0, 2).toInt(16),
                hex.substring(2, 4).toInt(16),
                hex.substring(4, 6).toInt(16),
            )
            else -> null
        }
    }

    private fun parseRgb(body: String, alphaSeparate: Boolean): Int? {
        val parts = body.split(',').map { it.trim() }
        if (parts.size != if (alphaSeparate) 4 else 3) return null
        val channels = parts.take(3).map { it.toChannel() } 
        if (channels.any { it == null }) return null
        val alpha = if (alphaSeparate) parts[3].toAlpha() else 255
        if (alpha == null) return null
        return argb(alpha, channels[0]!!, channels[1]!!, channels[2]!!)
    }

    private fun Char.digit(): Int = (this - '0').let { if (it in 0..9) it else (this - 'a' + 10) }

    private fun String.toChannel(): Int? = when {
        endsWith("%") -> removeSuffix("%").trim().toFloatOrNull()?.let { (it * 255f / 100f).roundToIntClamped() }
        else -> toFloatOrNull()?.roundToIntClamped()
    }

    private fun String.toAlpha(): Int? = when {
        endsWith("%") -> removeSuffix("%").trim().toFloatOrNull()?.let { (it * 255f / 100f).roundToIntClamped() }
        else -> toFloatOrNull()?.let { if (it <= 1f) (it * 255f).roundToIntClamped() else it.roundToIntClamped() }
    }

    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    private fun Float.roundToIntClamped(): Int = kotlin.math.round(this).toInt().coerceIn(0, 255)
}
