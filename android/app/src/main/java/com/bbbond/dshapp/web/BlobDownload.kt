package com.bbbond.dshapp.web

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import java.util.Base64
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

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
 * 只接受同源页面注入的脚本（`inject` 传入当前连接的 Origin）。
 */
object BlobDownload {
    const val BRIDGE_NAME = "DSHBridge"

    /** 单次保存上限，避免 base64 解码时占用过多内存。 */
    const val MAX_BYTES = 64 * 1024 * 1024

    val SCRIPT: String = """
(function () {
  if (window.__dshBlobDownloadHook) { return; }
  window.__dshBlobDownloadHook = true;
  var MAX = $MAX_BYTES;

  function fail(message) {
    try { window.$BRIDGE_NAME && window.$BRIDGE_NAME.downloadError(String(message).slice(0, 200)); } catch (e) {}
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
        if (blob.size > MAX) { fail('文件超过 64 MB，暂不支持在应用内保存'); return; }
        var bytes = new Uint8Array(await blob.arrayBuffer());
        if (!window.$BRIDGE_NAME) { fail('下载通道未就绪，请重新打开工作台'); return; }
        window.$BRIDGE_NAME.saveBase64(toBase64(bytes), name, blob.type || declared || '');
      } catch (error) {
        fail(error && error.message ? error.message : '下载失败');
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

    /** 尽量在文档开始执行时注入；老内核退回加载时注入。返回是否使用了文档级注入。 */
    fun inject(webView: WebView, pageOrigin: String?): Boolean {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val rules = setOf(pageOrigin?.takeIf { it.isNotBlank() } ?: "*")
            val injected = runCatching { WebViewCompat.addDocumentStartJavaScript(webView, SCRIPT, rules) }.isSuccess
            if (injected) return true
        }
        webView.evaluateJavascript(SCRIPT, null)
        return false
    }
}

/**
 * JS 桥：解码后切回主线程交给 Compose 启动 SAF。
 * 页面侧只能在可信 Origin 里执行（导航与脚本注入都按连接 Origin 放行）。
 */
internal class BlobDownloadBridge(
    private val onReady: (PendingBlobDownload) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun saveBase64(base64: String?, fileName: String?, mimeType: String?) {
        val pending = BlobDownload.decode(base64, fileName, mimeType)
        main.post {
            if (pending == null) onError("无法读取网页生成的文件") else onReady(pending)
        }
    }

    @JavascriptInterface
    fun downloadError(message: String?) {
        main.post { onError(message?.takeIf { it.isNotBlank() } ?: "下载失败") }
    }
}