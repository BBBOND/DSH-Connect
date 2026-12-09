import SwiftUI

/// 编辑、设置保留系统导航栏；工作区使用可贴边收起的原生浮动控件，仍由此栈管理返回。
enum AppRoute: Hashable {
    case workspace(String)
    case details(String)
    case edit(String?)
    case settings
}

struct RootView: View {
    @AppStorage(DSHAppearance.storageKey) private var appearance = DSHAppearance.system.rawValue
    @AppStorage("appearance.accent") private var accent = DSHAccent.blue.rawValue
    @AppStorage("appearance.reduceMotion") private var reduceMotion = false
    @AppStorage("privacy.hidePreview") private var hidePreview = false
    @State private var repository = ProfileRepository.shared
    @State private var path: [AppRoute] = []
    @State private var session: WebSession?
    @State private var tunnelSessionOwner: UUID?
    @State private var switching = false
    @State private var operationID = UUID()
    @State private var pendingProfileID: String?
    @State private var errorText: String?
    @State private var pendingImport: SharedImport?
    @State private var initialized = false
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        NavigationStack(path: $path) {
            home
                .navigationDestination(for: AppRoute.self) { route in
                    switch route {
                    case .workspace(let id):
                        workspace(for: id)
                    case .details(let id):
                        connectionList(detailID: id)
                    case .edit(let id):
                        BindView(profileId: id, onSaved: { saved($0) },
                                 onDiscard: { if path.last == .edit(id) { path.removeLast() } },
                                 canCommit: { path.last == .edit(id) })
                    case .settings:
                        SettingsView(onWebDataClearing: cancelPendingOpen, onWebDataCleared: webDataCleared)
                    }
                }
        }
        .preferredColorScheme(DSHAppearance(rawValue: appearance)?.colorScheme)
        .tint((DSHAccent(rawValue: accent) ?? .blue).color)
        .accentColor((DSHAccent(rawValue: accent) ?? .blue).color)
        .transaction { if reduceMotion { $0.animation = nil; $0.disablesAnimations = true } }
        .overlay {
            if hidePreview && scenePhase != .active {
                ZStack {
                    DSHTheme.page.ignoresSafeArea()
                    Label("DSH Connect", systemImage: "lock.fill").font(.title2)
                }
                .accessibilityIdentifier("privacyCover")
            }
        }
        .task { initialize(); receiveImport() }
        .onChange(of: scenePhase) { _, phase in
            if phase == .background { Task { await session?.persistCookies() } }
            if phase == .active { receiveImport() }
        }
        .sheet(item: $pendingImport) { item in
            NavigationStack {
                BindView(profileId: nil, importedURL: item.url, onSaved: { _ in
                    do { try ShareInbox.acknowledge(item.id); pendingImport = nil }
                    catch { errorText = String(localized: "连接已保存，但分享收件箱清理失败。") }
                }, canCommit: { pendingImport?.id == item.id })
                .toolbar {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button { pendingImport = nil } label: { Image(systemName: "xmark") }
                            .accessibilityIdentifier("dismissImport")
                            .accessibilityLabel(String(localized: "稍后处理"))
                    }
                }
            }
        }
        .alert(String(localized: "操作未完成"), isPresented: Binding(get: { errorText != nil }, set: { if !$0 { errorText = nil } })) {
            Button(String(localized: "确定"), role: .cancel) { errorText = nil }
        } message: { Text(errorText ?? "") }
    }

    @ViewBuilder private var home: some View {
        if let loadError = repository.loadError {
            ContentUnavailableView {
                Label(String(localized: "无法读取连接数据"), systemImage: "lock.slash")
            } description: {
                Text(loadError)
            } actions: {
                Button(String(localized: "重试读取")) { repository.retryLoad(); initialize() }.buttonStyle(.borderedProminent)
            }
        } else if ProcessInfo.processInfo.environment["DSH_DEBUG_HOME"] == "1" {
            DebugHomeView()
        } else {
            connectionList()
        }
    }

    private func connectionList(detailID: String? = nil) -> some View {
        ProfileListView(
            onSelect: { open($0) },
            onChanged: { id in
                changed(id)
                if !repository.profiles.contains(where: { $0.id == id }) {
                    path.removeAll { $0 == .details(id) }
                }
            },
            onEdit: { path.append(.edit($0.id)) },
            onAdd: { path.append(.edit(nil)) },
            onSaved: inlineSaved,
            onDetails: { path.append(.details($0.id)) },
            onClearSession: clearProfileSession,
            detailProfileID: detailID
        )
    }

    @ViewBuilder private func workspace(for id: String) -> some View {
        if let profile = repository.profiles.first(where: { $0.id == id }), profile.networkMode != .direct {
            VPNWorkspaceGate(
                profile: profile,
                onReady: { activateTunnelWorkspace(profile, owner: $0) },
                onClosed: { closeTunnelWorkspace(id, owner: $0) },
                onEdit: { path.append(.edit(id)) }
            ) {
                hostedWorkspace(for: id)
            }
            .id(profile.networkMode)
        } else {
            hostedWorkspace(for: id)
        }
    }

    @ViewBuilder private func hostedWorkspace(for id: String) -> some View {
        if let session, session.profile.id == id {
            WebViewContainer(
                session: session,
                onConnections: { if path.last == .workspace(id) { path.removeLast() } },
                onRebind: { path.append(.edit(id)) },
                onExit: { exitWeb() },
                onSessionCleared: { sessionCleared(session) }
            )
        } else {
            // 会话只由显式打开创建；清理或删除后占位页不得偷偷携 token 重登。
            if switching { ProgressView() }
            else { ContentUnavailableView(String(localized: "连接已关闭"), systemImage: "network.slash") }
        }
    }

    private func activateTunnelWorkspace(_ profile: ConnectionProfile, owner: UUID) -> Bool {
        guard path.last == .workspace(profile.id), !switching, !WebSession.isClearingWebData,
              let latest = repository.profiles.first(where: { $0.id == profile.id }),
              latest.networkMode == profile.networkMode, latest.baseUrl == profile.baseUrl,
              session == nil else { return false }
        tunnelSessionOwner = owner
        session = WebSession(profile: latest)
        return true
    }

    private func closeTunnelWorkspace(_ id: String, owner: UUID) {
        guard tunnelSessionOwner == owner else { return }
        tunnelSessionOwner = nil
        guard let old = session, old.profile.id == id else { return }
        // 封住现有请求与回调，再让门禁断开本应用建立的 VPN。
        old.stop()
        session = nil
        Task { await old.release() }
    }

    private func initialize() {
        guard !initialized, repository.loadError == nil else { return }
        initialized = true
        // 已配置且设了默认：直接进工作区（保持原有冷启动行为）。
        if case .web(let id) = repository.launchRoute,
           let p = repository.profiles.first(where: { $0.id == id }) {
            open(p)
        }
    }

    /// 打开连接。会话在需要时**同步**创建，避免目标页先渲染成占位再二次 push。
    private func open(_ p: ConnectionProfile, force: Bool = false) {
        guard !switching, !WebSession.isClearingWebData,
              let latest = repository.profiles.first(where: { $0.id == p.id }) else { return }
        let sameProfile = session?.profile.id == latest.id
        // Keep healthy pages and drafts; explicitly reopening a failed login starts a new attempt.
        if sameProfile && !force && session?.unauthorized == false { pushWorkspace(latest.id); return }
        guard let old = session else {
            if latest.networkMode == .direct { session = WebSession(profile: latest) }
            pushWorkspace(latest.id)
            return
        }
        switching = true
        let operation = UUID()
        operationID = operation
        pendingProfileID = latest.id
        let requestedPath = path
        Task { @MainActor in
            await old.persistCookies()
            guard operationID == operation, path == requestedPath else { return }
            old.stop(); session = nil
            await old.release()
            guard operationID == operation else { return }
            defer { switching = false; pendingProfileID = nil }
            guard !WebSession.isClearingWebData, path == requestedPath,
                  let current = repository.profiles.first(where: { $0.id == latest.id }) else { return }
            if current.networkMode == .direct { session = WebSession(profile: current) }
            pushWorkspace(current.id)
        }
    }

    /// 只在栈顶不是该工作区时 push，避免重复入栈导致"返回一次还在工作区"。
    private func pushWorkspace(_ id: String) {
        if path.last != .workspace(id) {
            do { try repository.recordOpened(id) }
            catch { errorText = String(localized: "连接可继续打开，但最近访问记录保存失败。") }
            path.append(.workspace(id))
        }
    }

    private func saved(_ p: ConnectionProfile) {
        // 主按钮是「保存并打开」：先关掉表单页，再打开该连接的工作区。
        // 编辑当前连接时地址或凭据可能变了，必须重建会话并重新交换 token。
        let force = session?.profile.id == p.id
        cancelPendingOpen()
        if let last = path.last, case .edit = last { path.removeLast() }
        open(p, force: force)
    }

    private func cancelPendingOpen() {
        operationID = UUID()
        pendingProfileID = nil
        switching = false
    }

    private func sessionCleared(_ old: WebSession) {
        guard session === old else { return }
        cancelPendingOpen()
        session = nil
        path.removeAll { $0 == .workspace(old.profile.id) }
    }

    private func webDataCleared() {
        cancelPendingOpen()
        session = nil
        path.removeAll { if case .workspace = $0 { return true }; return false }
    }

    /// 内联保存只更新连接详情；只有服务器、凭据或失效状态改变时才销毁旧会话。
    private func inlineSaved(_ profile: ConnectionProfile) {
        cancelPendingOpen()
        guard let old = session, old.profile.id == profile.id else { return }
        guard old.profile.baseUrl != profile.baseUrl || old.profile.token != profile.token ||
              old.profile.networkMode != profile.networkMode ||
              old.profile.credentialParamName != profile.credentialParamName ||
              old.profile.usesDesktopSite != profile.usesDesktopSite ||
              old.profile.opensExternalLinks != profile.opensExternalLinks ||
              old.profile.allowsHTTP != profile.allowsHTTP || old.unauthorized else { return }
        let credentialsChanged = old.profile.baseUrl != profile.baseUrl || old.profile.token != profile.token ||
            old.profile.credentialParamName != profile.credentialParamName || old.unauthorized
        changed(profile.id, clearCookies: credentialsChanged)
    }

    private func clearProfileSession(_ profile: ConnectionProfile) {
        do { try repository.clearCookies([profile.id]) }
        catch { errorText = String(localized: "清理失败，原有登录态已保留。"); return }
        if pendingProfileID == profile.id { cancelPendingOpen() }
        guard let current = session, current.profile.id == profile.id else { return }
        current.stop(); session = nil
        path.removeAll { $0 == .workspace(profile.id) }
        Task { await current.clear() }
    }

    private func changed(_ id: String, clearCookies: Bool = true) {
        if pendingProfileID == id { cancelPendingOpen() }
        guard let old = session, old.profile.id == id else { return }
        old.stop()
        session = nil
        path.removeAll { $0 == .workspace(id) }
        if clearCookies {
            do { try repository.clearCookies([id]) }
            catch { errorText = String(localized: "连接已更新，但旧会话快照清理失败；请在设置中重试清理。") }
        }
        Task { await old.clear() }
    }

    /// 网页历史起点的边缘返回手势会释放会话；浮动返回按钮沿用连接主页导航，保留网页内容。
    private func exitWeb() {
        closeSession()
        if let last = path.last, case .workspace = last { path.removeLast() }
    }

    private func closeSession() {
        cancelPendingOpen()
        guard let old = session else { return }
        // 先取得最后一份快照；若期间发起了新操作，不释放新会话。
        switching = true
        let operation = operationID
        Task { @MainActor in
            await old.persistCookies()
            await old.release()
            guard operationID == operation else { return }
            if session === old { session = nil }
            switching = false
        }
    }

    private func receiveImport() {
        guard pendingImport == nil, repository.loadError == nil, repository.sharingWarning == nil else { return }
        do { pendingImport = try ShareInbox.peek() }
        catch { errorText = String(localized: "分享收件箱无法读取，请重新分享链接。") }
    }
}

/// 基座调试主页：DSH_DEBUG_HOME=1 时启用（不影响正常路由状态机）。
struct DebugHomeView: View {
    var body: some View {
        List {
            Section(String(localized: "构建信息")) {
                LabeledContent("Bundle", value: Bundle.main.bundleIdentifier ?? "-")
                LabeledContent(String(localized: "基座"), value: "SwiftUI + WKWebView")
            }
            Section(String(localized: "占位页导航")) {
                NavigationLink(String(localized: "绑定页（绑定 DSH Web 链接与 token）")) { BindView(profileId: nil) }
                NavigationLink(String(localized: "连接列表页（多链接管理）")) { ProfileListView(onSelect: { _ in }, onChanged: { _ in }) }
            }
        }
    }
}
