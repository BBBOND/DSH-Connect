import Foundation
import UIKit
import WebKit

/// WebKit retains its own session cookies. Only file bytes reach the system exporter.
@MainActor
final class SessionDownloads: NSObject, WKDownloadDelegate, UIDocumentPickerDelegate {
    private let profile: ConnectionProfile
    private let report: (String) -> Void
    private var active = true
    private var download: WKDownload?
    private var stagedURL: URL?
    private var exporter: UIDocumentPickerViewController?
    private var decoding = false
    private var preparing = false
    private var redirects = 0

    init(profile: ConnectionProfile, report: @escaping (String) -> Void) {
        self.profile = profile; self.report = report
        super.init()
        DownloadStaging.pruneExpired()
    }

    private var busy: Bool { download != nil || exporter != nil || decoding || preparing }

    func start(_ raw: String, in webView: WKWebView) {
        guard active else { return }
        guard !busy else { report(String(localized: "上一个文件正在处理，请稍后再试")); return }
        guard ConnectionPolicy.allowsDownload(raw, profile: profile), let url = URL(string: raw) else {
            report(String(localized: "已阻止可信来源之外的下载")); return
        }
        preparing = true
        webView.startDownload(using: URLRequest(url: url)) { [weak self] download in
            guard let self else { download.cancel { _ in }; return }
            self.preparing = false
            self.accept(download)
        }
    }

    func accept(_ candidate: WKDownload) {
        guard active, !busy, let url = candidate.originalRequest?.url,
              ConnectionPolicy.allowsDownload(url.absoluteString, profile: profile) else {
            candidate.cancel { _ in }
            if active { report(busy ? String(localized: "上一个文件正在处理，请稍后再试") : String(localized: "已阻止可信来源之外的下载")) }
            return
        }
        download = candidate; redirects = 0
        candidate.delegate = self
        report(String(localized: "正在下载…"))
    }

    func saveBlob(_ body: [String: Any]) {
        guard active else { return }
        guard !busy else { report(String(localized: "上一个文件正在处理，请稍后再试")); return }
        guard let encoded = body["base64"] as? String,
              encoded.utf8.count <= BlobDownload.maxBytes / 3 * 4 + 8 else {
            report(String(localized: "无法读取网页生成的文件，或文件超过 64 MB")); return
        }
        let name = body["name"] as? String ?? "download"
        let mime = body["type"] as? String ?? "application/octet-stream"
        decoding = true
        Task {
            let url = await Task.detached(priority: .utility) {
                BlobDownload.decode(body: ["base64": encoded, "name": name, "type": mime])
                    .flatMap(BlobDownload.stageForExport)
            }.value
            decoding = false
            guard active else { DownloadStaging.remove(url); return }
            guard let url else { report(String(localized: "无法读取网页生成的文件")); return }
            stagedURL = url
            presentExport(url)
        }
    }

    func close() {
        active = false
        exporter?.dismiss(animated: false); exporter = nil
        let file = stagedURL; stagedURL = nil
        if let current = download {
            download = nil
            current.cancel { _ in DownloadStaging.remove(file) }
        } else { DownloadStaging.remove(file) }
    }

    func download(_ download: WKDownload, decideDestinationUsing response: URLResponse,
                  suggestedFilename: String, completionHandler: @escaping (URL?) -> Void) {
        guard active, self.download === download, let url = response.url,
              ConnectionPolicy.allowsDownload(url.absoluteString, profile: profile),
              (response as? HTTPURLResponse).map({ (200...299).contains($0.statusCode) }) ?? false else {
            completionHandler(nil); report(String(localized: "下载失败，请返回工作台确认登录状态")); return
        }
        do {
            let mime = DownloadNaming.normalizeMime(response.mimeType)
            let name = DownloadNaming.ensureExtension(DownloadNaming.sanitizeFileName(suggestedFilename) ?? "download", mime: mime)
            let target = try DownloadStaging.destination(fileName: name)
            stagedURL = target
            completionHandler(target)
        } catch { completionHandler(nil); report(String(localized: "无法准备文件保存位置")) }
    }

    func download(_ download: WKDownload, willPerformHTTPRedirection response: HTTPURLResponse,
                  newRequest request: URLRequest, decisionHandler: @escaping (WKDownload.RedirectPolicy) -> Void) {
        redirects += 1
        guard active, self.download === download, redirects <= 5, let url = request.url,
              ConnectionPolicy.allowsDownload(url.absoluteString, profile: profile) else {
            decisionHandler(.cancel); report(String(localized: "已阻止跨站或过多的下载重定向")); return
        }
        decisionHandler(.allow)
    }

    func download(_ download: WKDownload, didReceive challenge: URLAuthenticationChallenge,
                  completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        guard active, self.download === download else { completionHandler(.cancelAuthenticationChallenge, nil); return }
        if challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust {
            completionHandler(.performDefaultHandling, nil)
        } else {
            completionHandler(.cancelAuthenticationChallenge, nil)
            report(SessionAuthentication.unsupportedMessage)
        }
    }

    func downloadDidFinish(_ download: WKDownload) {
        guard active, self.download === download, let url = stagedURL else { return }
        self.download = nil
        try? FileManager.default.setAttributes([.protectionKey: FileProtectionType.complete], ofItemAtPath: url.path)
        presentExport(url)
    }

    func download(_ download: WKDownload, didFailWithError error: Error, resumeData: Data?) {
        guard self.download === download else { return }
        self.download = nil
        DownloadStaging.remove(stagedURL); stagedURL = nil
        if active { report(String(localized: "下载未完成，请确认网络和登录状态后重试")) }
    }

    private func presentExport(_ url: URL) {
        guard active, let top = Self.topViewController(), !(top is UIAlertController), exporter == nil else {
            DownloadStaging.remove(url); stagedURL = nil
            report(String(localized: "暂时无法打开保存界面，请关闭当前弹窗后重试")); return
        }
        let picker = UIDocumentPickerViewController(forExporting: [url], asCopy: true)
        picker.delegate = self
        exporter = picker
        top.present(picker, animated: true)
    }

    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { finishExport(controller, saved: false) }
    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        finishExport(controller, saved: true)
    }
    private func finishExport(_ controller: UIDocumentPickerViewController, saved: Bool) {
        guard exporter === controller else { return }
        exporter = nil
        DownloadStaging.remove(stagedURL); stagedURL = nil
        if active { report(saved ? String(localized: "文件已保存") : String(localized: "已取消保存")) }
    }
    private static func topViewController() -> UIViewController? {
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            .first { $0.activationState == .foregroundActive }
        var top = scene?.windows.first { $0.isKeyWindow }?.rootViewController
        while let next = top?.presentedViewController { top = next }
        return top
    }
}
