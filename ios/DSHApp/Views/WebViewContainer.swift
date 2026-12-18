import SwiftUI
import WebKit
import Security
import AVFoundation

@Observable @MainActor
final class WebSession: NSObject, WKNavigationDelegate, WKUIDelegate, WKHTTPCookieStoreObserver, WKScriptMessageHandler, UIGestureRecognizerDelegate {
    let id = UUID()
    let profile: ConnectionProfile
    let webView: WKWebView
    var loading = true
    var banner: String?
    var unauthorized = false
    var rendererGone = false
    private(set) var canGoBack = false
    private(set) var canGoForward = false
    private var navigationObservations: [NSKeyValueObservation] = []
    private var authentication = SessionAuthentication()
    private var passwordChallengeRejected = false
    private var lastMainStatus: Int?
    private var downloads: SessionDownloads?
    private static let sessions = NSHashTable<WebSession>.weakObjects()
    private(set) static var isClearingWebData = false
    private var startupTask: Task<Void, Never>?
    private var active = true
    private var started = false
    private var savingCookies = false
    private var cookiesDirty = false
    var onExit: (() -> Void)?
    /// 分屏中当前是否为主窗：非主窗（小窗 / 背景托架）的网页交互被抑制，只保留原生遮罩的点击切换。
    var isInteractiveWindow = true {
        didSet { if oldValue != isInteractiveWindow { applyInteractionState() } }
    }
    /// 分屏小窗命中受抑制的网页交互请求时回调（用于提示「请先切换为主窗后操作」）。
    var onSuppressedInteraction: (() -> Void)?
    /// 右上角轻划：切换分屏 / 全屏。
    var onToggleSplit: (() -> Void)?
    private var inactiveUIDelegate: InactiveWorkspaceUIDelegate?
    private var cornerSwipeRecognizer: UIPanGestureRecognizer?

    init(profile: ConnectionProfile) {
        self.profile = profile
        let config = WKWebViewConfiguration()
        // WebKit's default persistent store can leave bearer cookies in plaintext SQLite.
        // Keep the renderer store in memory; encrypted vault snapshots provide cold-start persistence.
        config.websiteDataStore = .nonPersistent()
        config.defaultWebpagePreferences.preferredContentMode = profile.usesDesktopSite ? .desktop : .mobile
        webView = WorkspaceWebView(frame: .zero, configuration: config)
        super.init()
        // WebKit can update its history after didFinish; SwiftUI must observe those changes too.
        navigationObservations = [
            webView.observe(\.canGoBack, options: [.initial, .new]) { [weak self] _, _ in
                Task { @MainActor [weak self] in self?.updateNavigationState() }
            },
            webView.observe(\.canGoForward, options: [.initial, .new]) { [weak self] _, _ in
                Task { @MainActor [weak self] in self?.updateNavigationState() }
            }
        ]
        downloads = SessionDownloads(profile: profile) { [weak self] in self?.banner = $0 }
        // 网页生成的下载（blob:）由注入脚本回传，再用系统的“存储到文件”保存。
        let contentController = webView.configuration.userContentController
        contentController.addUserScript(BlobDownload.userScript(origin: TokenURL.origin(profile.baseUrl) ?? "https://invalid.invalid"))
        contentController.add(WeakScriptMessageHandler(delegate: self), name: BlobDownload.handlerName)
        webView.navigationDelegate = self; webView.uiDelegate = self
        webView.allowsBackForwardNavigationGestures = true
        webView.isInspectable = false
        let edge = UIScreenEdgePanGestureRecognizer(target: self, action: #selector(edgeBack(_:)))
        edge.edges = .left; webView.addGestureRecognizer(edge)
        let inactive = InactiveWorkspaceUIDelegate()
        inactive.onSuppressedInteraction = { [weak self] in self?.onSuppressedInteraction?() }
        inactiveUIDelegate = inactive
        // 右上角轻划切换分屏：只在右上角起手才识别，与左边缘返回手势互不冲突。
        let corner = UIPanGestureRecognizer(target: self, action: #selector(cornerSwipe(_:)))
        corner.maximumNumberOfTouches = 1
        corner.delegate = self
        webView.addGestureRecognizer(corner)
        cornerSwipeRecognizer = corner
        Self.sessions.add(self)
        startupTask = Task { @MainActor [weak self] in
            guard let self else { return }
            guard ConnectionPolicy.allows(profile.baseUrl, allowHTTP: profile.allowsHTTP) else {
                loading = false; banner = String(localized: "此 HTTP 地址未获允许，请在编辑页开启“允许此连接使用明文 HTTP”。"); return
            }
            do {
                let rules = try ConnectionPolicy.contentRules(for: profile)
                let list: WKContentRuleList = try await withCheckedThrowingContinuation { continuation in
                    WKContentRuleListStore.default().compileContentRuleList(forIdentifier: "dsh-http-" + profile.id,
                        encodedContentRuleList: rules) { list, error in
                        if let list { continuation.resume(returning: list) }
                        else { continuation.resume(throwing: error ?? URLError(.cannotLoadFromNetwork)) }
                    }
                }
                guard active else { return }
                webView.configuration.userContentController.add(list)
            } catch { loading = false; banner = String(localized: "无法启用网络保护，已停止加载。"); return }
            for stored in profile.cookies ?? [] {
                guard active else { return }
                if let cookie = stored.cookieForRestoration(baseURL: profile.baseUrl) {
                    await webView.configuration.websiteDataStore.httpCookieStore.setCookie(cookie)
                }
            }
            guard active else { return }
            webView.configuration.websiteDataStore.httpCookieStore.add(self)
            started = true
            let launch = profile.baseUrl
            if let url = URL(string: launch) { webView.load(URLRequest(url: url)) }
        }
    }

    @objc private func edgeBack(_ gesture: UIScreenEdgePanGestureRecognizer) {
        guard isInteractiveWindow else { return }
        if gesture.state == .ended && gesture.translation(in: webView).x > 70 && !webView.canGoBack { onExit?() }
    }

    @objc private func cornerSwipe(_ gesture: UIPanGestureRecognizer) {
        guard isInteractiveWindow, gesture.state == .ended else { return }
        let translation = gesture.translation(in: webView)
        if SplitToggleGesture.isToggle(CGSize(width: translation.x, height: translation.y)) { onToggleSplit?() }
    }

    func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        guard gestureRecognizer === cornerSwipeRecognizer else { return true }
        guard active, isInteractiveWindow, onToggleSplit != nil else { return false }
        return SplitToggleGesture.isCornerStart(gestureRecognizer.location(in: webView), in: webView.bounds.size)
    }

    /// 主窗：恢复完整交互。小窗：禁用网页触摸与焦点，媒体权限 / 文件选择交给拒绝用的代理。
    private func applyInteractionState() {
        webView.isUserInteractionEnabled = isInteractiveWindow
        // A non-main split window is represented by its native switch mask; its page
        // must not remain focusable/activatable through VoiceOver either.
        webView.accessibilityElementsHidden = !isInteractiveWindow
        webView.uiDelegate = isInteractiveWindow ? self : inactiveUIDelegate
        webView.allowsBackForwardNavigationGestures = isInteractiveWindow
        (webView as? WorkspaceWebView)?.allowsFocus = isInteractiveWindow
        if !isInteractiveWindow { webView.endEditing(true) }
    }

    private func updateNavigationState() {
        guard active else { return }
        canGoBack = webView.canGoBack
        canGoForward = webView.canGoForward
    }
    func back() { guard active else { return }; if webView.canGoBack { webView.goBack() } else { onExit?() } }
    func refresh() {
        guard active else { return }
        // A user retry after a terminal 401 gets one new recovery budget; success refreshes do not.
        if unauthorized {
            authentication = SessionAuthentication()
            if let url = URL(string: profile.baseUrl) { webView.load(URLRequest(url: url)) }
            return
        }
        // Never replay a token URL on ordinary refresh or failed navigation.
        if let url = webView.url, TokenURL.isCredentialURL(url.absoluteString) == false { webView.reload() }
        else if let url = URL(string: profile.baseUrl) { webView.load(URLRequest(url: url)) }
    }
    /// 同步封住所有 Cookie 回写与导航入口，然后才允许异步删除数据。
    func stop() {
        active = false; loading = false; onExit = nil
        downloads?.close()
        navigationObservations.removeAll()
        webView.stopLoading()
        webView.configuration.userContentController.removeScriptMessageHandler(forName: BlobDownload.handlerName)
        webView.configuration.websiteDataStore.httpCookieStore.remove(self)
        webView.navigationDelegate = nil; webView.uiDelegate = nil
    }

    func release() async {
        stop()
        await startupTask?.value
    }

    func clear() async {
        stop()
        // 恢复快照时 setCookie 可能正在 await，必须等它结束再删除真实 store。
        await startupTask?.value
        await webView.configuration.websiteDataStore.removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), modifiedSince: .distantPast)
    }

    static func clearAllWebData(repository: ProfileRepository) async throws {
        // 落盘失败时不动正在使用的网页；成功后在第一次 await 前停掉全部会话。
        try repository.clearCookies(Set(repository.profiles.map(\.id)))
        isClearingWebData = true
        defer { isClearingWebData = false }
        let current = sessions.allObjects
        current.forEach { $0.stop() }
        for session in current { await session.clear() }
        // 清除旧版本可能留下的持久 store，当前版本使用各会话的非持久 store。
        await WKWebsiteDataStore.default().removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), modifiedSince: .distantPast)
    }

    static func webDataUsage(repository: ProfileRepository) async -> String {
        let snapshotCount = repository.profiles.filter { !($0.cookies ?? []).isEmpty }.count
        let stores = sessions.allObjects.map { $0.webView.configuration.websiteDataStore }
        var siteCount = 0
        for store in stores {
            siteCount += await store.dataRecords(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes()).count
        }
        let legacyCount = await WKWebsiteDataStore.default().dataRecords(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes()).count
        return String(localized: "\(String(describing: snapshotCount)) 个连接有加密 Cookie 快照；\(String(describing: stores.count)) 个内存会话、\(String(describing: siteCount)) 个站点记录；\(String(describing: legacyCount)) 个遗留站点记录")
    }
    func cookiesDidChange(in cookieStore: WKHTTPCookieStore) { Task { await persistCookies() } }
    func persistCookies() async {
        guard active, started else { return }
        if savingCookies { cookiesDirty = true; return }
        savingCookies = true
        repeat {
            cookiesDirty = false
            let cookies = await webView.configuration.websiteDataStore.httpCookieStore.allCookies()
            guard active,
                  let latest = ProfileRepository.shared.profiles.first(where: { $0.id == profile.id }),
                  latest.baseUrl == profile.baseUrl, latest.token == profile.token,
                  latest.credentialParamName == profile.credentialParamName else { savingCookies = false; return }
            do { try ProfileRepository.shared.saveCookies(profile.id, cookies: cookies.map(StoredCookie.init)) }
            catch { banner = String(localized: "会话保存失败：本次页面仍可使用，但下次启动可能需要重新登录。") }
        } while cookiesDirty
        savingCookies = false
    }
    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        guard active, let url = action.request.url else { decisionHandler(.cancel); return }
        if ["about:blank", "about:srcdoc"].contains(url.absoluteString),
           action.targetFrame?.isMainFrame == false {
            decisionHandler(.allow); return
        }
        if action.shouldPerformDownload && !ConnectionPolicy.allowsDownload(url.absoluteString, profile: profile) {
            decisionHandler(.cancel); banner = String(localized: "已阻止可信来源之外的下载"); return
        }
        if ConnectionPolicy.sameOrigin(url.absoluteString, base: profile.baseUrl),
           ConnectionPolicy.allows(url.absoluteString, allowHTTP: profile.allowsHTTP) {
            if action.shouldPerformDownload { decisionHandler(.download) }
            else if action.targetFrame == nil { decisionHandler(.cancel); webView.load(action.request) }
            else { decisionHandler(.allow) }
        } else {
            decisionHandler(.cancel)
            if profile.opensExternalLinks, action.navigationType == .linkActivated,
               let safe = TokenURL.safeExternal(url, token: profile.token) { UIApplication.shared.open(safe) }
            else { banner = String(localized: "已阻止外部链接、跨站跳转或未获允许的 HTTP 请求。") }
        }
    }
    func webView(_ webView: WKWebView, decidePolicyFor response: WKNavigationResponse,
                 decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void) {
        guard active, let url = response.response.url else { decisionHandler(.cancel); return }
        if !response.isForMainFrame, ["about:blank", "about:srcdoc"].contains(url.absoluteString) {
            decisionHandler(.allow); return
        }
        guard
              ConnectionPolicy.sameOrigin(url.absoluteString, base: profile.baseUrl),
              ConnectionPolicy.allows(url.absoluteString, allowHTTP: profile.allowsHTTP) else {
            decisionHandler(.cancel); return
        }
        if response.isForMainFrame, let http = response.response as? HTTPURLResponse {
            lastMainStatus = http.statusCode
            if http.statusCode == 401 {
                let challenge = http.value(forHTTPHeaderField: "WWW-Authenticate")
                if SessionAuthentication.unsupportedChallenge(challenge) {
                    passwordChallengeRejected = true; unauthorized = false; banner = SessionAuthentication.unsupportedMessage
                    decisionHandler(.cancel); loading = false; return
                }
                if let recovery = authentication.recoveryURL(status: 401, url: url.absoluteString,
                                                               challenge: challenge, profile: profile) {
                    decisionHandler(.cancel); webView.load(URLRequest(url: recovery)); return
                }
                unauthorized = true; banner = ValidationMessages.text(.rejected)
                do { try ProfileRepository.shared.markInvalid(profile.id) }
                catch { banner = String(localized: "无法登录 DSH Web；失效标记保存失败，请重新绑定。") }
            } else if http.statusCode == 403 {
                unauthorized = false; banner = ValidationMessages.text(.blocked)
            }
            let attachment = http.value(forHTTPHeaderField: "Content-Disposition")?
                .trimmingCharacters(in: .whitespaces).lowercased().hasPrefix("attachment") == true
            if (attachment || !response.canShowMIMEType), (200...299).contains(http.statusCode) {
                decisionHandler(.download); return
            }
        }
        if !response.canShowMIMEType { decisionHandler(.cancel); loading = false; return }
        decisionHandler(.allow)
    }

    func webView(_ webView: WKWebView, navigationAction: WKNavigationAction, didBecome download: WKDownload) {
        downloads?.accept(download)
    }
    func webView(_ webView: WKWebView, navigationResponse: WKNavigationResponse, didBecome download: WKDownload) {
        downloads?.accept(download)
    }

    // MARK: - 网页生成的下载（blob: / data:）

    private func acceptsOrigin(_ source: WKSecurityOrigin) -> Bool {
        let port = source.port == 0 ? "" : ":\(source.port)"
        return ConnectionPolicy.sameOrigin("\(source.protocol)://\(source.host)\(port)", base: profile.baseUrl)
    }
    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        guard active, message.webView === webView, message.name == BlobDownload.handlerName,
              acceptsOrigin(message.frameInfo.securityOrigin), let body = message.body as? [String: Any] else { return }
        if body["error"] != nil { banner = String(localized: "无法读取网页生成的文件，请重试（单文件上限 64 MB）。"); return }
        if body["method"] as? String == "downloadHTTP", let raw = body["url"] as? String, raw.utf8.count <= 32_768 {
            downloads?.start(raw, in: webView); return
        }
        downloads?.saveBlob(body)
    }

    func webView(_ webView: WKWebView, requestMediaCapturePermissionFor origin: WKSecurityOrigin,
                 initiatedByFrame frame: WKFrameInfo, type: WKMediaCaptureType,
                 decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        // 非主窗（小窗 / 背景托架）的媒体采集请求一律拒绝并提示先切换主窗。
        guard isInteractiveWindow else {
            decisionHandler(.deny); onSuppressedInteraction?(); return
        }
        guard active, acceptsOrigin(origin), acceptsOrigin(frame.securityOrigin) else { decisionHandler(.deny); return }
        let media: [AVMediaType]
        switch type {
        case .camera: media = [.video]
        case .microphone: media = [.audio]
        case .cameraAndMicrophone: media = [.video, .audio]
        @unknown default: decisionHandler(.deny); return
        }
        let allowed = media.allSatisfy { AVCaptureDevice.authorizationStatus(for: $0) == .authorized }
        decisionHandler(allowed ? .grant : .deny)
        if !allowed { banner = String(localized: "请先在应用设置中授权摄像头或麦克风，再重试网页操作。") }
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        guard active else { return }
        loading = false; rendererGone = true
        banner = String(localized: "网页进程已退出，可以重新加载；保存的连接与凭据仍然保留。")
    }
    func recoverRenderer() {
        guard active, let url = URL(string: profile.baseUrl) else { return }
        rendererGone = false; banner = nil; loading = true
        webView.load(URLRequest(url: url))
    }

    func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) { guard active else { return }; loading = true; banner = nil; unauthorized = false; lastMainStatus = nil; passwordChallengeRejected = false }
    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        loading = false
        // A successfully entered DSH page proves the credential works; clear a stale invalid mark.
        guard active else { return }
        if !unauthorized, let status = lastMainStatus, (200...399).contains(status), let p = ProfileRepository.shared.profiles.first(where: { $0.id == profile.id }), p.status == .invalid {
            do { try ProfileRepository.shared.markOK(profile.id) }
            catch { banner = String(localized: "连接已打开，但状态保存失败。") }
        }
        Task { await persistCookies() }
    }
    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { failure(error) }
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { failure(error) }
    private func failure(_ error: Error) {
        guard active else { return }
        loading = false
        if passwordChallengeRejected { banner = SessionAuthentication.unsupportedMessage; return }
        if (error as NSError).code != NSURLErrorCancelled { banner = String(localized: "页面无法加载，请检查网络、地址或证书信任设置。") }
    }
    func webView(_ webView: WKWebView, didReceive challenge: URLAuthenticationChallenge,
                 completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        guard active else { completionHandler(.cancelAuthenticationChallenge, nil); return }
        if challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust {
            completionHandler(.performDefaultHandling, nil)
        } else {
            completionHandler(.cancelAuthenticationChallenge, nil)
            passwordChallengeRejected = true; unauthorized = false; banner = SessionAuthentication.unsupportedMessage
        }
    }
}

struct WebViewContainer: View {
    @Bindable var session: WebSession
    var onConnections: () -> Void
    var onRebind: () -> Void
    var onExit: () -> Void
    /// 清理后回连接页，只有用户再次打开连接时才重新交换 token。
    var onSessionCleared: () -> Void = {}
    /// 浮动菜单「分屏工作区」：把当前会话纳入分屏阵列并进入分屏。
    var onSplit: (() -> Void)?
    /// 右上角轻划切换分屏 / 全屏。
    var onToggleSplit: (() -> Void)?
    @State private var repository = ProfileRepository.shared
    @State private var notice: String?
    @State private var clearing = false
    @Environment(\.openURL) private var openURL

    var body: some View {
        content
            .navigationTitle("")
            .toolbar(.hidden, for: .navigationBar)
            .overlay(alignment: .topTrailing) {
                GeometryReader { geometry in
                    FloatingWebControls(
                        availableHeight: geometry.size.height,
                        title: repository.profiles.first { $0.id == session.profile.id }?.name ?? session.profile.name,
                        actions: webActions, disabled: clearing, onBack: onConnections
                    )
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                }
            }
        .overlay(alignment: .bottom) {
            if let notice {
                Text(notice)
                    .font(.footnote)
                    .padding(.horizontal, 14).padding(.vertical, 8)
                    .background(.regularMaterial, in: Capsule())
                    .padding(.bottom, 16)
                    .transition(.opacity)
                    .accessibilityIdentifier("webNotice")
            }
        }
        .onAppear {
            session.onExit = onExit
            session.onToggleSplit = onToggleSplit
        }

    }

    private var content: some View {
        VStack(spacing: 0) {
            if session.loading { ProgressView().progressViewStyle(.linear) }
            if let banner = session.banner {
                VStack(alignment: .leading) {
                    Text(banner).font(.footnote).accessibilityIdentifier("webBanner")
                    if session.rendererGone {
                        Button(String(localized: "重新加载")) { session.recoverRenderer() }.accessibilityIdentifier("recoverWebRenderer")
                    }
                    if session.unauthorized { Button(String(localized: "重新绑定"), action: onRebind).accessibilityIdentifier("rebindAction") }
                }.padding().frame(maxWidth: .infinity, alignment: .leading).background(.orange.opacity(0.12))
            }
            WebSurface(webView: session.webView).id(session.id)
        }
    }

    private var webActions: [WebControlAction] {
        [
            WebControlAction(id: "webBack", title: String(localized: "后退"), symbol: "chevron.backward", isEnabled: session.canGoBack) { session.back() },
            WebControlAction(id: "webForward", title: String(localized: "前进"), symbol: "chevron.forward", isEnabled: session.canGoForward) { session.webView.goForward() },
            WebControlAction(id: "refreshWeb", title: String(localized: "刷新"), symbol: "arrow.clockwise") { session.refresh() },
            WebControlAction(id: "copyAddress", title: String(localized: "复制当前地址"), symbol: "doc.on.doc") { copyAddress() },
            WebControlAction(id: "openInSafari", title: String(localized: "用 Safari 打开"), symbol: "safari") { openInSafari() },
        ] + (onSplit.map { split in
            [WebControlAction(id: "splitWorkspace", title: String(localized: "分屏工作区"), symbol: "rectangle.split.3x1", beginsGroup: true) { split() }]
        } ?? []) + [
            WebControlAction(id: "goHome", title: String(localized: "连接主页"), symbol: "square.grid.2x2", beginsGroup: onSplit == nil) { onConnections() },
            WebControlAction(id: "clearSession", title: String(localized: "清理此连接的登录状态"), symbol: "trash", destructive: true) { clearWebSession() },
        ]
    }

    /// 复制当前地址时抹掉一次性凭据与查询串，只保留可分享的入口。
    private func copyAddress() {
        let raw = session.webView.url?.absoluteString
        let clean = raw.flatMap(TokenURL.publicAddress) ?? TokenURL.publicAddress(session.profile.baseUrl) ?? ""
        UIPasteboard.general.string = clean
        flash(String(localized: "已复制入口地址"))
    }

    private func openInSafari() {
        guard let clean = TokenURL.publicAddress(session.profile.baseUrl), let url = URL(string: clean) else { return }
        openURL(url)
    }

    private func clearWebSession() {
        do {
            try repository.clearCookies([session.profile.id])
        } catch {
            flash(String(localized: "清理失败，登录状态未改变"))
            return
        }
        // 清快照后立即封住回写；不重建带 token 的会话，避免清理动作自动重登。
        clearing = true
        let clearedSession = session
        clearedSession.stop()
        Task { @MainActor in
            await clearedSession.clear()
            clearing = false
            onSessionCleared()
        }
    }

    private func flash(_ text: String) {
        withAnimation { notice = text }
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 1_600_000_000)
            withAnimation { notice = nil }
        }
    }
}

struct WebSurface: UIViewRepresentable {
    let webView: WKWebView
    func makeUIView(context: Context) -> WKWebView { webView }
    func updateUIView(_ uiView: WKWebView, context: Context) {}
}


/// WKUserContentController 会强引用消息处理器；用弱代理避免与 WebSession 互相持有。
final class WeakScriptMessageHandler: NSObject, WKScriptMessageHandler {
    weak var delegate: WKScriptMessageHandler?
    init(delegate: WKScriptMessageHandler) { self.delegate = delegate }
    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        delegate?.userContentController(controller, didReceive: message)
    }
}
