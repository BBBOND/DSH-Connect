import Foundation
import UIKit
import WebKit

/// 网页用 `URL.createObjectURL` 生成、准备直接交给浏览器下载的文件。
struct PendingBlobDownload: Equatable, Sendable {
    let fileName: String
    let mimeType: String
    let bytes: Data
}

/// DSH Web 的下载不走 http 直链，而是 `URL.createObjectURL(blob)` + `anchor.click()`。
/// WKWebView 不会把 `blob:` 交给导航代理，因此这里：
///
/// 1. 在文档开始时注入脚本，拦下 `blob:` / `data:` 的 anchor 点击（含程序化 click）；
/// 2. 脚本把内容读成 base64，经 `WKScriptMessageHandler` 交回原生；
/// 3. 原生写入临时文件后弹出系统的“存储到文件”选择器。
enum BlobDownload {
    static let handlerName = "dshDownload"
    /// 单次保存上限，避免 base64 解码占满内存。
    static let maxBytes = 64 * 1024 * 1024

    static let script: String = {
        let source = """
        (function () {
          if (window.__dshBlobDownloadHook) { return; }
          window.__dshBlobDownloadHook = true;
          var MAX = \(maxBytes);

          function fail(message) {
            try { window.webkit.messageHandlers.\(handlerName).postMessage({ error: String(message).slice(0, 200) }); } catch (e) {}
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
            if (!isBlobLike(href)) {
              // A cross-origin `download` attribute can be ignored by WebKit. Intercept
              // it before it becomes an ordinary external navigation.
              var absolute = anchor.href || '';
              if (anchor.hasAttribute('download') && /^https?:/i.test(absolute)) {
                try { window.webkit.messageHandlers.\(handlerName).postMessage({method:'downloadHTTP',url:absolute}); } catch (e) {}
                return true;
              }
              return false;
            }
            var name = anchor.getAttribute('download') || 'download';
            var declared = anchor.getAttribute('type') || '';
            (async function () {
              try {
                var response = await fetch(href);
                var blob = await response.blob();
                if (blob.size > MAX) { fail('FILE_TOO_LARGE'); return; }
                var bytes = new Uint8Array(await blob.arrayBuffer());
                window.webkit.messageHandlers.\(handlerName).postMessage({
                  base64: toBase64(bytes),
                  name: name,
                  type: blob.type || declared || ''
                });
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
        """
        return source
    }()

    static func userScript(origin: String) -> WKUserScript {
        let encoded = String(decoding: try! JSONSerialization.data(withJSONObject: [origin]), as: UTF8.self)
        let guarded = "if (location.origin === new URL(\(encoded)[0]).origin) {\n" + script + "\n}"
        return WKUserScript(source: guarded, injectionTime: .atDocumentStart, forMainFrameOnly: false)
    }

    /// 校验并解码网页送来的内容；MIME 与文件名沿用下载策略的清洗规则。
    static func decode(body: [String: Any]) -> PendingBlobDownload? {
        guard let base64 = body["base64"] as? String, !base64.isEmpty,
              base64.utf8.count <= maxBytes / 3 * 4 + 8,
              let data = Data(base64Encoded: base64, options: .ignoreUnknownCharacters),
              !data.isEmpty, data.count <= maxBytes else { return nil }
        let mime = DownloadNaming.normalizeMime(body["type"] as? String)
        let name = DownloadNaming.ensureExtension(
            DownloadNaming.sanitizeFileName(body["name"] as? String) ?? "download",
            mime: mime
        )
        return PendingBlobDownload(fileName: name, mimeType: mime, bytes: data)
    }

    /// 写到临时目录，再交给系统“存储到文件”。返回 nil 表示写盘失败。
    static func stageForExport(_ pending: PendingBlobDownload) -> URL? {
        do {
            let target = try DownloadStaging.destination(fileName: pending.fileName)
            try pending.bytes.write(to: target, options: [.atomic, .completeFileProtection])
            return target
        } catch {
            return nil
        }
    }
}

/// 文件名与 MIME 的清洗规则，与 Android 侧 `DownloadPolicy` 保持一致。
enum DownloadNaming {
    private static let maxNameLength = 120

    static func normalizeMime(_ raw: String?) -> String {
        let candidate = (raw ?? "").split(separator: ";").first.map(String.init)?
            .trimmingCharacters(in: .whitespaces).lowercased() ?? ""
        let pattern = #"^[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*$"#
        return candidate.range(of: pattern, options: .regularExpression) == nil ? "application/octet-stream" : candidate
    }

    static func sanitizeFileName(_ raw: String?) -> String? {
        guard var name = raw, !name.isEmpty else { return nil }
        name = name.components(separatedBy: "/").last ?? name
        name = name.components(separatedBy: "\\").last ?? name
        let forbidden = CharacterSet(charactersIn: ":\"<>|*?").union(.controlCharacters)
        name = name.components(separatedBy: forbidden).joined(separator: "_")
        name = name.trimmingCharacters(in: CharacterSet(charactersIn: " ._"))
        guard !name.isEmpty else { return nil }
        if name.count > maxNameLength {
            let ext = (name as NSString).pathExtension
            let suffix = !ext.isEmpty && ext.count <= 16 ? "." + ext : ""
            let stem = suffix.isEmpty ? name : String(name.dropLast(suffix.count))
            var shortened = String(stem.prefix(maxNameLength - suffix.count))
            while shortened.utf8.count + suffix.utf8.count > 240 && !shortened.isEmpty { shortened.removeLast() }
            name = shortened + suffix
        }
        if name.utf8.count > 240 {
            let ext = (name as NSString).pathExtension
            let suffix = !ext.isEmpty && ext.utf8.count <= 20 ? "." + ext : ""
            var stem = suffix.isEmpty ? name : String(name.dropLast(suffix.count))
            while stem.utf8.count + suffix.utf8.count > 240 && !stem.isEmpty { stem.removeLast() }
            name = stem + suffix
        }
        return name.isEmpty ? nil : name
    }

    static func ensureExtension(_ name: String, mime: String) -> String {
        if name.contains(".") { return name }
        let extensionForMime: [String: String] = [
            "text/plain": "txt", "text/csv": "csv", "application/json": "json",
            "application/pdf": "pdf", "application/zip": "zip",
            "image/png": "png", "image/jpeg": "jpg", "image/webp": "webp", "image/gif": "gif",
        ]
        guard let suffix = extensionForMime[mime] else { return name }
        return "\(name).\(suffix)"
    }
}

enum DownloadStaging {
    private static var root: URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("dsh-downloads", isDirectory: true)
    }

    static func destination(fileName: String) throws -> URL {
        let directory = root.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
                                               attributes: [.protectionKey: FileProtectionType.complete])
        var excluded = directory
        var values = URLResourceValues(); values.isExcludedFromBackup = true
        try excluded.setResourceValues(values)
        return directory.appendingPathComponent(DownloadNaming.sanitizeFileName(fileName) ?? "download")
    }

    static func remove(_ file: URL?) {
        guard let file, file.deletingLastPathComponent().deletingLastPathComponent() == root else { return }
        try? FileManager.default.removeItem(at: file.deletingLastPathComponent())
    }

    static func pruneExpired() {
        guard let children = try? FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: [.creationDateKey]) else { return }
        for child in children {
            guard let date = try? child.resourceValues(forKeys: [.creationDateKey]).creationDate,
                  date < Date().addingTimeInterval(-86_400) else { continue }
            try? FileManager.default.removeItem(at: child)
        }
    }
}
