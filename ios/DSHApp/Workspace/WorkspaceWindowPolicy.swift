import UIKit
import WebKit

/// 分屏小窗的网页交互闸门（纯逻辑，WebSession 与单元测试共用）。
/// 小窗只响应原生遮罩的点击切换；网页内的点击、滚动、输入、媒体权限与文件选择一律被拒绝。
enum WorkspaceWindowPolicy {
    /// 小窗命中网页交互请求时给用户的提示。
    static let inactiveHint = String(localized: "请先切换为主窗后操作")

    /// 只有主窗可以驱动网页交互。
    static func allowsWebInteraction(isMainWindow: Bool) -> Bool { isMainWindow }

    /// 非主窗的媒体采集（摄像头 / 麦克风）请求一律拒绝。
    static func mediaCaptureDecision(isMainWindow: Bool) -> WKPermissionDecision {
        allowsWebInteraction(isMainWindow: isMainWindow) ? .prompt : .deny
    }

    /// 非主窗的文件选择请求一律拒绝。
    static func allowsFileSelection(isMainWindow: Bool) -> Bool {
        allowsWebInteraction(isMainWindow: isMainWindow)
    }
}

/// 分屏小窗专用的 WKUIDelegate：不呈现任何系统面板，直接拒绝并回报提示。
/// 活跃（主窗）会话仍由 WebSession 自己担任 uiDelegate，保留原有权限与文件选择行为。
@MainActor
final class InactiveWorkspaceUIDelegate: NSObject, WKUIDelegate {
    /// 命中受抑制的网页交互请求时回调（分屏视图据此提示「请先切换为主窗后操作」）。
    var onSuppressedInteraction: (() -> Void)?
    private(set) var suppressionCount = 0

    private func reportSuppressed() {
        suppressionCount += 1
        onSuppressedInteraction?()
    }

    /// 拒绝媒体采集并回报提示。返回实际给出的决定，便于单测断言。
    @discardableResult
    func denyMediaCapture(_ decisionHandler: (WKPermissionDecision) -> Void) -> WKPermissionDecision {
        let decision = WorkspaceWindowPolicy.mediaCaptureDecision(isMainWindow: false)
        decisionHandler(decision)
        reportSuppressed()
        return decision
    }

    /// 拒绝文件选择：以「取消」回应 WebKit，不呈现系统文件面板。
    @discardableResult
    func denyFileSelection(_ completionHandler: ([URL]?) -> Void) -> [URL]? {
        // 分屏小窗不呈现文件选择面板：直接以「取消」回应 WebKit。
        let selection: [URL]? = nil
        completionHandler(selection)
        reportSuppressed()
        return selection
    }

    // MARK: WKUIDelegate

    func webView(_ webView: WKWebView, requestMediaCapturePermissionFor origin: WKSecurityOrigin,
                 initiatedByFrame frame: WKFrameInfo, type: WKMediaCaptureType,
                 decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        denyMediaCapture(decisionHandler)
    }

    @available(iOS 18.4, *)
    func webView(_ webView: WKWebView, runOpenPanelWith parameters: WKOpenPanelParameters,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping ([URL]?) -> Void) {
        denyFileSelection(completionHandler)
    }

    // 小窗中的脚本弹窗同样不呈现，并回报提示。
    func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping () -> Void) {
        reportSuppressed()
        completionHandler()
    }

    func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (Bool) -> Void) {
        reportSuppressed()
        completionHandler(false)
    }

    func webView(_ webView: WKWebView, runJavaScriptTextInputPanelWithPrompt prompt: String,
                 defaultText: String?, initiatedByFrame frame: WKFrameInfo,
                 completionHandler: @escaping (String?) -> Void) {
        reportSuppressed()
        completionHandler(nil)
    }
}

/// 分屏小窗中的 WKWebView：不允许成为第一响应者（不能唤起键盘或接收焦点）。
final class WorkspaceWebView: WKWebView {
    /// 由 WebSession 随主窗 / 小窗角色同步。
    var allowsFocus = true

    override func becomeFirstResponder() -> Bool {
        guard allowsFocus else { return false }
        return super.becomeFirstResponder()
    }
}
