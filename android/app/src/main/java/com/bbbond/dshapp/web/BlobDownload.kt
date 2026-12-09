package com.bbbond.dshapp.web

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

import android.webkit.WebView
import java.util.Base64
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.ScriptHandler
import com.bbbond.dshapp.token.NavigationPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** 网页用 `URL.createObjectURL` 生成、准备直接交给浏览器下载的文件。 */
class PendingBlobDownload(
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
)

/**
 * DSH Web 的下载不走 http 直链，而是 `URL.createObjectURL(blob)` + `anchor.click()`。
 * Android WebView 的 DownloadListener 不会为 `blob:` 触发，所以这里：
 *
 * 1. 在文档开始执行时注入脚本，拦下 `blob:` / `data:` 的 anchor 点击（含程序化 click）；
 * 2. 脚本把内容读成 base64，通过 `DSHBridge` 交给原生；
 * 3. 原生解码后由调用方用 SAF 保存，全程不经过系统下载器，也不会把 Cookie 带到别处。
 *
 * 只接受与当前连接精确同源的页面消息；消息通道和 document-start 脚本缺一不可。
 */
object BlobDownload {
    const val BRIDGE_NAME = "DSHBridge"
    val UNSUPPORTED_MESSAGE: String get() = AppStrings.get(R.string.blob_download_this_webview_cannot_enable_secure_in_app)
    val BUSY_MESSAGE: String get() = AppStrings.get(R.string.blob_download_another_file_is_being_processed_complete_it)

    /** 单次保存上限，避免 base64 解码时占用过多内存。 */
    const val MAX_BYTES = 64 * 1024 * 1024

    val SCRIPT: String = """
(function () {
  if (window.__dshBlobDownloadHook) { return; }
  window.__dshBlobDownloadHook = true;
  var MAX = $MAX_BYTES;

  function post(payload) {
    if (!window.$BRIDGE_NAME || typeof window.$BRIDGE_NAME.postMessage !== 'function') { return false; }
    window.$BRIDGE_NAME.postMessage(JSON.stringify(payload));
    return true;
  }

  function fail(message) {
    try { post({method: 'downloadError', message: String(message).slice(0, 200)}); } catch (e) {}
  }

  function toBase64(bytes) {
    var text = '';
    var chunk = 0x8000;
    for (var i = 0; i < bytes.length; i += chunk) {
      text += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
    }
    return btoa(text);
  }

  function isBlobLike(href) {
    return typeof href === 'string' && /^(blob|data):/i.test(href);
  }

  function handle(anchor) {
    var href = anchor.getAttribute('href') || '';
    if (!isBlobLike(href)) { return false; }
    var name = anchor.getAttribute('download') || 'download';
    var declared = anchor.getAttribute('type') || '';
    (async function () {
      try {
        var response = await fetch(href);
        var blob = await response.blob();
        if (blob.size > MAX) { fail('FILE_TOO_LARGE'); return; }
        var bytes = new Uint8Array(await blob.arrayBuffer());
        if (!window.$BRIDGE_NAME) { fail('CHANNEL_UNAVAILABLE'); return; }
        post({method: 'saveBase64', base64: toBase64(bytes), name: name, mime: blob.type || declared || ''});
      } catch (error) {
        fail(error && error.message ? error.message : 'DOWNLOAD_FAILED');
      }
    })();
    return true;
  }

  document.addEventListener('click', function (event) {
    var target = event.target;
    var anchor = target && target.closest ? target.closest('a') : null;
    if (!anchor) { return; }
    if (handle(anchor)) {
      event.preventDefault();
      event.stopPropagation();
    }
  }, true);

  var nativeClick = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function () {
    if (handle(this)) { return; }
    return nativeClick.apply(this, arguments);
  };
})();
""".trimIndent()

    /**
     * 校验并解码网页送来的内容。文件名与 MIME 复用下载策略里的清洗规则，
     * 空白、损坏的 base64、超出上限的内容都返回 null。
     */
    fun decode(base64: String?, rawName: String?, rawMime: String?): PendingBlobDownload? {
        val encoded = base64?.trim().orEmpty()
        if (encoded.isEmpty()) return null
        // base64 约为原始字节的 4/3，先按长度挡掉明显超限的内容。
        if (encoded.length > MAX_BYTES / 3 * 4 + 8) return null
        val bytes = runCatching { Base64.getMimeDecoder().decode(encoded) }.getOrNull() ?: return null
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) return null
        val mime = DownloadPolicy.normalizeMime(rawMime)
        val name = DownloadPolicy.sanitizeFileName(rawName) ?: "download"
        return PendingBlobDownload(DownloadPolicy.ensureExtension(name, mime), mime, bytes)
    }

    internal fun acceptsOrigin(source: String, expected: String): Boolean =
        NavigationPolicy.origin(expected)?.let { NavigationPolicy.origin(source) == it } == true

    internal fun decodeMessage(raw: String): BlobDownloadMessage? {
        if (raw.length > MAX_BYTES / 3 * 4 + 4096) return null
        val body = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        fun text(key: String) = (body[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return when (text("method")) {
            "saveBase64" -> decode(text("base64"), text("name"), text("mime"))?.let { BlobDownloadMessage(download = it) }
            "downloadError" -> BlobDownloadMessage(error = when (text("message")) {
                "FILE_TOO_LARGE" -> AppStrings.get(R.string.download_file_too_large)
                "CHANNEL_UNAVAILABLE" -> AppStrings.get(R.string.download_channel_unavailable)
                else -> AppStrings.get(R.string.blob_download_download_failed)
            })
            else -> null
        }
    }

    /** 消息桥必须在首次加载前安装；不支持时拒绝下载，不回落到 JavaScriptInterface。 */
    internal fun attach(
        webView: WebView,
        pageOrigin: String?,
        onReady: (PendingBlobDownload) -> Unit,
        onError: (String) -> Unit,
        supportsMessages: Boolean = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER),
        supportsDocumentStart: Boolean = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT),
    ): BlobDownloadBridge? {
        val origin = pageOrigin?.let(NavigationPolicy::origin) ?: return null
        if (!supportsMessages || !supportsDocumentStart) return null
        val bridge = BlobDownloadBridge(webView, origin, onReady, onError)
        return try { bridge.install(); bridge } catch (_: Exception) { bridge.close(); null }
    }
}

internal class BlobDownloadMessage(val download: PendingBlobDownload? = null, val error: String? = null)

/** 来源由 WebView 提供；同源 iframe 可以下载，跨源 iframe 永远拿不到消息入口。 */
internal class BlobDownloadBridge(
    private val webView: WebView,
    private val origin: String,
    private val onReady: (PendingBlobDownload) -> Unit,
    private val onError: (String) -> Unit,
    private val decodeMessage: (String) -> BlobDownloadMessage? = BlobDownload::decodeMessage,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var script: ScriptHandler? = null
    private var active = true
    private var decoding = false

    fun install() {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(webView, BlobDownload.BRIDGE_NAME, setOf(origin)) { _, message, source, _, _ ->
                if (!active || !BlobDownload.acceptsOrigin(source.toString(), origin)) return@addWebMessageListener
                val raw = runCatching { message.data }.getOrNull() ?: return@addWebMessageListener
                if (decoding) {
                    onError(BlobDownload.BUSY_MESSAGE)
                    return@addWebMessageListener
                }
                decoding = true
                scope.launch {
                    val decoded = decodeMessage(raw)
                    withContext(Dispatchers.Main) {
                        decoding = false
                        if (!active) return@withContext
                        decoded?.download?.let(onReady)
                            ?: onError(decoded?.error ?: AppStrings.get(R.string.blob_download_could_not_read_the_file_generated_by))
                    }
                }
            }
        } else {
            throw IllegalStateException(BlobDownload.UNSUPPORTED_MESSAGE)
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            script = WebViewCompat.addDocumentStartJavaScript(webView, BlobDownload.SCRIPT, setOf(origin))
        } else {
            throw IllegalStateException(BlobDownload.UNSUPPORTED_MESSAGE)
        }
    }

    fun close() {
        active = false
        scope.cancel()
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching { script?.remove() }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            runCatching { WebViewCompat.removeWebMessageListener(webView, BlobDownload.BRIDGE_NAME) }
        }
    }
}
