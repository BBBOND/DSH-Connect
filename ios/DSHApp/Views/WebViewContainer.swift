import SwiftUI
import WebKit
import Security

struct CertificatePrompt: Identifiable {
    let id = UUID()
    let origin: String
    let fingerprint: String
}

@Observable @MainActor
final class WebSession: NSObject, WKNavigationDelegate, WKUIDelegate, WKHTTPCookieStoreObserver, WKScriptMessageHandler {
    let id = UUID()
    let profile: ConnectionProfile
    let webView: WKWebView
    var loading = true
    var banner: String?
    var unauthorized = false
    var certificate: CertificatePrompt?
    private static let sessions = NSHashTable<WebSession>.weakObjects()
    private(set) static var isClearingWebData = false
    private var startupTask: Task<Void, Never>?
    private var active = true
    private var started = false
    private var savingCookies = false
    private var cookiesDirty = false
    var onExit: (() -> Void)?

    init(profile: ConnectionProfile) {
        self.profile = profile
        let config = WKWebViewConfiguration()
        // WebKit's default persistent store can leave bearer cookies in plaintext SQLite.
        // Keep the renderer store in memory; encrypted vault snapshots provide cold-start persistence.
        config.websiteDataStore = .nonPersistent()
        webView = WKWebView(frame: .zero, configuration: config)
        super.init()
        // 网页生成的下载（blob:）由注入脚本回传，再用系统的“存储到文件”保存。
        let contentController = webView.configuration.userContentController
        contentController.addUserScript(BlobDownload.userScript())
        contentController.add(WeakScriptMessageHandler(delegate: self), name: BlobDownload.handlerName)
        webView.navigationDelegate = self; webView.uiDelegate = self
        webView.allowsBackForwardNavigationGestures = true
        webView.isInspectable = false
        let edge = UIScreenEdgePanGestureRecognizer(target: self, action: #selector(edgeBack(_:)))
        edge.edges = .left; webView.addGestureRecognizer(edge)
        Self.sessions.add(self)
        startupTask = Task { @MainActor [weak self] in
            guard let self else { return }
            for stored in profile.cookies ?? [] {
                guard active else { return }
                if let cookie = stored.cookie { await webView.configuration.websiteDataStore.httpCookieStore.setCookie(cookie) }
            }
            guard active else { return }
            webView.configuration.websiteDataStore.httpCookieStore.add(self)
            started = true
            let launch = TokenURL.assemble(profile.baseUrl, profile.credentialParamName, profile.token)
            if let url = URL(string: launch) { webView.load(URLRequest(url: url)) }
        }
    }

    @objc private func edgeBack(_ gesture: UIScreenEdgePanGestureRecognizer) {
        if gesture.state == .ended && gesture.translation(in: webView).x > 70 && !webView.canGoBack { onExit?() }
    }
    func back() { guard active else { return }; if webView.canGoBack { webView.goBack() } else { onExit?() } }
    func refresh() {
        guard active else { return }
        // Never replay a token URL on ordinary refresh or failed navigation.
        if let url = webView.url, TokenURL.isCredentialURL(url.absoluteString) == false { webView.reload() }
        else if let url = URL(string: profile.baseUrl) { webView.load(URLRequest(url: url)) }
    }
    /// 同步封住所有 Cookie 回写与导航入口，然后才允许异步删除数据。
    func stop() {
        active = false; loading = false; certificate = nil; onExit = nil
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
        return "\(snapshotCount) 个连接有加密 Cookie 快照；\(stores.count) 个内存会话、\(siteCount) 个站点记录；\(legacyCount) 个遗留站点记录"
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
            catch { banner = "会话保存失败：本次页面仍可使用，但下次启动可能需要重新登录。" }
        } while cookiesDirty
        savingCookies = false
    }
    func trustCertificate(_ certificate: CertificatePrompt) {
        guard active else { return }
        do {
            try ProfileRepository.shared.setTrustedFingerprint(profile.id, certificate.fingerprint, origin: certificate.origin)
            self.certificate = nil
            if let url = URL(string: TokenURL.assemble(profile.baseUrl, profile.credentialParamName, profile.token)) { webView.load(URLRequest(url: url)) }
        } catch { banner = "证书信任保存失败，连接仍被拒绝。"; self.certificate = nil }
    }
    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        guard active, let url = action.request.url else { decisionHandler(.cancel); return }
        if TokenURL.origin(url.absoluteString) == TokenURL.origin(profile.baseUrl) {
            if action.targetFrame == nil { decisionHandler(.cancel); webView.load(action.request) }
            else { decisionHandler(.allow) }
        } else {
            decisionHandler(.cancel)
            if action.navigationType == .linkActivated, let safe = TokenURL.safeExternal(url, token: profile.token) { UIApplication.shared.open(safe) }
            else { banner = "已阻止跨站跳转或含凭据的外部链接。" }
        }
    }
    func webView(_ webView: WKWebView, decidePolicyFor response: WKNavigationResponse, decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void) {
        guard active else { decisionHandler(.cancel); return }
        if response.isForMainFrame, let http = response.response as? HTTPURLResponse {
            let entryPath = URLComponents(string: profile.baseUrl)?.percentEncodedPath
            let responsePath = http.url.flatMap { URLComponents(url: $0, resolvingAgainstBaseURL: false)?.percentEncodedPath }
            if http.statusCode == 401 && entryPath == responsePath {
                unauthorized = true; banner = ValidationMessages.text(.rejected)
                do { try ProfileRepository.shared.markInvalid(profile.id) }
                catch { banner = "无法登录 DSH Web；失效标记保存失败，请重新绑定。" }
            } else if http.statusCode == 403 {
                unauthorized = false; banner = ValidationMessages.text(.blocked)
            }
        }
        if !response.canShowMIMEType {
            decisionHandler(.cancel)
            if let url = response.response.url, let safe = TokenURL.safeExternal(url, token: profile.token) { UIApplication.shared.open(safe) }
            return
        }
        decisionHandler(.allow)
    }
    // MARK: - 网页生成的下载（blob: / data:）

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        guard active, message.name == BlobDownload.handlerName, let body = message.body as? [String: Any] else { return }
        if let error = body["error"] as? String, !error.isEmpty { banner = error; return }
        guard let pending = BlobDownload.decode(body: body) else { banner = "无法读取网页生成的文件"; return }
        guard let url = BlobDownload.stageForExport(pending) else { banner = "保存文件失败，请重试"; return }
        presentExport(url)
    }

    private func presentExport(_ url: URL) {
        guard let top = Self.topViewController() else { banner = "没有可用的文件保存界面"; return }
        let picker = UIDocumentPickerViewController(forExporting: [url], asCopy: true)
        top.present(picker, animated: true)
    }

    private static func topViewController() -> UIViewController? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let scene = scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
        var top = scene?.windows.first { $0.isKeyWindow }?.rootViewController
        while let presented = top?.presentedViewController { top = presented }
        return top
    }

    func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) { guard active else { return }; loading = true; banner = nil; unauthorized = false }
    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        loading = false
        // A successfully entered DSH page proves the credential works; clear a stale invalid mark.
        guard active else { return }
        if !unauthorized, let p = ProfileRepository.shared.profiles.first(where: { $0.id == profile.id }), p.status == .invalid {
            do { try ProfileRepository.shared.markOK(profile.id) }
            catch { banner = "连接已打开，但状态保存失败。" }
        }
        Task { await persistCookies() }
    }
    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { failure(error) }
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { failure(error) }
    private func failure(_ error: Error) {
        guard active else { return }
        loading = false
        if (error as NSError).code != NSURLErrorCancelled { banner = "页面无法加载，请检查网络、地址或证书信任设置。" }
    }
    func webView(_ webView: WKWebView, didReceive challenge: URLAuthenticationChallenge,
                 completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        guard active else { completionHandler(.cancelAuthenticationChallenge, nil); return }
        guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
              let trust = challenge.protectionSpace.serverTrust else { completionHandler(.performDefaultHandling, nil); return }
        if SecTrustEvaluateWithError(trust, nil) { completionHandler(.performDefaultHandling, nil); return }
        let origin = TLSTrust.origin(challenge.protectionSpace)
        guard let fingerprint = TLSTrust.fingerprint(trust), origin == TokenURL.origin(profile.baseUrl) else {
            completionHandler(.cancelAuthenticationChallenge, nil); return
        }
        if let latest = ProfileRepository.shared.profiles.first(where: { $0.id == profile.id }), TLSTrust.matches(profile: latest, origin: origin, fingerprint: fingerprint) {
            completionHandler(.useCredential, URLCredential(trust: trust))
        } else {
            completionHandler(.cancelAuthenticationChallenge, nil)
            certificate = CertificatePrompt(origin: origin, fingerprint: fingerprint)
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
    @State private var repository = ProfileRepository.shared
    @State private var notice: String?
    @State private var sideToolbar = false
    @State private var clearing = false
    @Environment(\.openURL) private var openURL

    var body: some View {
        // 只在背景里量尺寸，不改变内容布局；否则 WebView 会被 GeometryReader 重新布局。
        content
            .background(
                GeometryReader { proxy in
                    Color.clear.preference(
                        key: SideToolbarKey.self,
                        value: ToolbarLayout.isSideToolbar(
                            width: proxy.size.width,
                            height: proxy.size.height,
                            trailingInset: proxy.safeAreaInsets.trailing
                        )
                    )
                }
            )
            .onPreferenceChange(SideToolbarKey.self) { sideToolbar = $0 }
            // 侧边形态（Duo 展开/横置）去掉标题，顶部形态保留。
            .navigationTitle(sideToolbar ? "" : session.profile.name)
            .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                webMenu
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
        .onAppear { session.onExit = onExit }
        .alert(item: $session.certificate) { cert in
            Alert(title: Text("信任此连接的证书？"), message: Text("通过可信渠道核对 SHA-256 指纹：\n\(cert.origin)\n\(cert.fingerprint)"),
                  primaryButton: .default(Text("指纹已核实，信任"), action: { session.trustCertificate(cert) }),
                  secondaryButton: .cancel(Text("拒绝")))
        }
    }

    /// 侧边工具栏形态：窗口横向更宽，或右侧安全区被工具栏占去。
    private struct SideToolbarKey: PreferenceKey {
        static var defaultValue = false
        static func reduce(value: inout Bool, nextValue: () -> Bool) { value = value || nextValue() }
    }

    private var content: some View {
        VStack(spacing: 0) {
            if session.loading { ProgressView().progressViewStyle(.linear) }
            if let banner = session.banner {
                VStack(alignment: .leading) {
                    Text(banner).font(.footnote).accessibilityIdentifier("webBanner")
                    if session.unauthorized { Button("重新绑定", action: onRebind).accessibilityIdentifier("rebindAction") }
                }.padding().frame(maxWidth: .infinity, alignment: .leading).background(.orange.opacity(0.12))
            }
            WebSurface(webView: session.webView).id(session.id)
        }
    }

    /// 页面内操作：系统「更多」菜单（设计 §2.3 C）。
    /// 用 Menu 而不是一排按钮，工具栏被系统挪到侧边时也只占一个位置。
    private var webMenu: some View {
        Menu {
            Button { session.back() } label: { Label("后退", systemImage: "chevron.backward") }
                .disabled(!session.webView.canGoBack)
                .accessibilityIdentifier("webBack")
            Button { session.webView.goForward() } label: { Label("前进", systemImage: "chevron.forward") }
                .disabled(!session.webView.canGoForward)
                .accessibilityIdentifier("webForward")
            Button { session.refresh() } label: { Label("刷新", systemImage: "arrow.clockwise") }
                .accessibilityIdentifier("refreshWeb")
            Button { copyAddress() } label: { Label("复制当前地址", systemImage: "doc.on.doc") }
                .accessibilityIdentifier("copyAddress")
            Button { openInSafari() } label: { Label("用 Safari 打开", systemImage: "safari") }
                .accessibilityIdentifier("openInSafari")
            Divider()
            Button { onConnections() } label: { Label("连接主页", systemImage: "square.grid.2x2") }
                .accessibilityIdentifier("goHome")
            Button(role: .destructive) { clearWebSession() } label: {
                Label("清理此连接的登录状态", systemImage: "trash")
            }.accessibilityIdentifier("clearSession")
        } label: {
            Image(systemName: "ellipsis.circle")
        }
        .accessibilityIdentifier("webMenu")
        .accessibilityLabel("更多")
        .disabled(clearing)
    }

    /// 复制当前地址时抹掉一次性凭据与查询串，只保留可分享的入口。
    private func copyAddress() {
        let raw = session.webView.url?.absoluteString
        let clean = raw.flatMap { TokenURL.parse($0)?.baseURL } ?? session.profile.baseUrl
        UIPasteboard.general.string = clean
        flash("已复制入口地址")
    }

    private func openInSafari() {
        guard let url = URL(string: session.profile.baseUrl) else { return }
        openURL(url)
    }

    private func clearWebSession() {
        do {
            try repository.clearCookies([session.profile.id])
        } catch {
            flash("清理失败，登录状态未改变")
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

private struct WebSurface: UIViewRepresentable {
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
