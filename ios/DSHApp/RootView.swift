import SwiftUI
import UIKit

/// 编辑、设置保留系统导航栏；工作区使用可贴边收起的原生浮动控件，仍由此栈管理返回。
enum AppRoute: Hashable {
    case workspace(String)
    /// 分屏工作区：主窗 + 左侧至多三个小窗 + 顶部运行中连接列表。
    case split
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
    /// 分屏阵列：进入分屏后由它持有 WebSession；退出分屏后其余窗口留在「运行中」托架。
    @State private var workspaces = WorkspaceManager()
    /// 每连接远程 DSH 更新状态；首页出现与回到前台时刷新，后台暂停轮询。
    @State private var remoteUpdates = RemoteDshUpdateStore()
    @State private var workspaceNotice: String?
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
                    case .split:
                        splitWorkspace()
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
        .task {
            initialize()
            receiveImport()
            await remoteUpdates.appBecameActive(profiles: repository.profiles)
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .background {
                remoteUpdates.appBecameInactive()
                Task {
                    await session?.persistCookies()
                    for managed in workspaces.orderedSessions { await managed.persistCookies() }
                }
            }
            if phase == .inactive { remoteUpdates.appBecameInactive() }
            if phase == .active {
                receiveImport()
                Task { await remoteUpdates.appBecameActive(profiles: repository.profiles) }
            }
        }
        .onChange(of: path) { _, newPath in
            // 系统返回手势离开分屏：阵列与会话保留为「运行中」托架，主窗接管全屏入口。
            if workspaces.isSplit, !newPath.contains(.split) {
                workspaces.setSplit(false)
                if session == nil, let primary = workspaces.primary {
                    session = primary
                    if newPath.last != .workspace(primary.profile.id) { path.append(.workspace(primary.profile.id)) }
                }
            }
            if newPath.isEmpty {
                Task { await remoteUpdates.homeAppeared(profiles: repository.profiles) }
            }
        }
        .onChange(of: repository.profiles) { _, profiles in
            let changed = remoteUpdates.reconcile(profiles: profiles)
            guard !changed.isEmpty, scenePhase == .active else { return }
            Task { await remoteUpdates.refresh(profiles: profiles, only: changed) }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.didReceiveMemoryWarningNotification)) { _ in
            // WorkspaceManager owns every live WebSession and its secondary-window
            // degradation state, so memory pressure is handled even outside the split view.
            workspaces.handleMemoryWarning()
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
        .alert(String(localized: "分屏工作区"), isPresented: Binding(get: { workspaceNotice != nil }, set: { if !$0 { workspaceNotice = nil } })) {
            Button(String(localized: "确定"), role: .cancel) { workspaceNotice = nil }
        } message: { Text(workspaceNotice ?? "") }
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
            detailProfileID: detailID,
            onAddToSplit: addToSplit,
            runningWorkspaceCount: workspaces.count,
            onResumeSplit: resumeSplitFromList,
            remoteUpdates: remoteUpdates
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
                onSessionCleared: { sessionCleared(session) },
                onSplit: { enterSplitFromWorkspace() },
                onToggleSplit: { toggleWorkspaceSplit() }
            )
        } else {
            // 会话只由显式打开创建；清理或删除后占位页不得偷偷携 token 重登。
            if switching { ProgressView() }
            else { ContentUnavailableView(String(localized: "连接已关闭"), systemImage: "network.slash") }
        }
    }

    @ViewBuilder private func splitWorkspace() -> some View {
        WorkspaceSplitView(
            workspaces: workspaces,
            onExit: exitSplitToFullscreen,
            onConnections: leaveSplitToConnections,
            onToggle: toggleWorkspaceSplit,
            onRemove: removeWorkspace,
            onAddToSlot: addWorkspaceFromPicker,
            onOpen: openInSplitMain,
            home: { splitHomeList() }
        )
    }

    /// 主窗显示的连接主页：与根首页共用 ProfileListView，但选择连接必须留在分屏内打开。
    private func splitHomeList() -> some View {
        ProfileListView(
            onSelect: { openInSplitMain($0) },
            onChanged: { id in
                changed(id)
                if !repository.profiles.contains(where: { $0.id == id }) {
                    path.removeAll { $0 == .details(id) }
                }
            },
            onEdit: { profile in
                leaveSplitForRootRoute()
                path.append(.edit(profile.id))
            },
            onAdd: {
                leaveSplitForRootRoute()
                path.append(.edit(nil))
            },
            onSaved: inlineSaved,
            onDetails: { profile in
                leaveSplitForRootRoute()
                path.append(.details(profile.id))
            },
            onClearSession: clearProfileSession,
            onAddToSplit: addToSplit,
            isEmbedded: true,
            remoteUpdates: remoteUpdates
        )
    }

    /// 主窗主页里的编辑 / 详情 / 新增：收起分屏回到根首页，再沿用根路由推入目标页。
    private func leaveSplitForRootRoute() {
        cancelPendingOpen()
        workspaces.setSplit(false)
        session = nil
        path.removeAll { $0 == .split }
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
        // 上次退出时处于分屏模式：按保存的窗口排列恢复分屏（只恢复仍存在且为直连的连接）。
        // 恢复不依赖默认连接是否存在；没有默认连接时也应回到上次的分屏阵列。
        if workspaces.restoreSavedLayout(profiles: repository.profiles, makeSession: { WebSession(profile: $0) }) {
            workspaces.setSplit(true)
            path = [.split]
            return
        }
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
        // 「运行中」托架里的会话直接回到全屏，不重建、不重载。
        if session == nil, let managed = workspaces.session(for: latest.id) {
            if !force && !managed.unauthorized {
                _ = workspaces.promote(latest.id)
                session = managed
                pushWorkspace(latest.id)
                return
            }
            // 重新登录或凭据已变：旧会话退出阵列并销毁后按单会话路径重建。
            _ = workspaces.remove(latest.id)
            managed.stop()
            Task { await managed.clear() }
            reconcileSplitRoute()
            if latest.networkMode == .direct { session = WebSession(profile: latest) }
            pushWorkspace(latest.id)
            return
        }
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
            detachFromWorkspaces(old)
            await old.release()
            guard operationID == operation else { return }
            defer { switching = false; pendingProfileID = nil }
            guard !WebSession.isClearingWebData, path == requestedPath,
                  let current = repository.profiles.first(where: { $0.id == latest.id }) else { return }
            // 托架里已有同一连接：直接接管那个会话，不重复创建。
            if workspaces.contains(current.id) {
                _ = workspaces.promote(current.id)
                session = workspaces.session(for: current.id)
            } else if current.networkMode == .direct {
                session = WebSession(profile: current)
            }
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
        let force = session?.profile.id == p.id || workspaces.contains(p.id)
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
        if workspaces.session(for: old.profile.id) === old { _ = workspaces.remove(old.profile.id) }
        path.removeAll { $0 == .workspace(old.profile.id) }
        reconcileSplitRoute()
    }

    private func webDataCleared() {
        cancelPendingOpen()
        session = nil
        let cleared = workspaces.removeAll()
        cleared.forEach { $0.stop() }
        path.removeAll { route in
            if case .workspace = route { return true }
            return route == .split
        }
    }

    /// 内联保存只更新连接详情；只有服务器、凭据或失效状态改变时才销毁旧会话。
    private func inlineSaved(_ profile: ConnectionProfile) {
        cancelPendingOpen()
        let candidates = [session, workspaces.session(for: profile.id)].compactMap { $0 }
        guard let old = candidates.first(where: { $0.profile.id == profile.id }) else { return }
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
        let managed = workspaces.contains(profile.id) ? workspaces.remove(profile.id) : nil
        let current = session?.profile.id == profile.id ? session : nil
        if current != nil { session = nil }
        var victims: [WebSession] = []
        if let current { victims.append(current) }
        if let managed, !victims.contains(where: { $0 === managed }) { victims.append(managed) }
        path.removeAll { $0 == .workspace(profile.id) }
        reconcileSplitRoute()
        guard !victims.isEmpty else { return }
        victims.forEach { $0.stop() }
        Task { for victim in victims { await victim.clear() } }
    }

    private func changed(_ id: String, clearCookies: Bool = true) {
        if pendingProfileID == id { cancelPendingOpen() }
        let managed = workspaces.contains(id) ? workspaces.remove(id) : nil
        let current = session?.profile.id == id ? session : nil
        if current != nil { session = nil }
        var victims: [WebSession] = []
        if let current { victims.append(current) }
        if let managed, !victims.contains(where: { $0 === managed }) { victims.append(managed) }
        path.removeAll { $0 == .workspace(id) }
        reconcileSplitRoute()
        guard !victims.isEmpty else { return }
        victims.forEach { $0.stop() }
        if clearCookies {
            do { try repository.clearCookies([id]) }
            catch { errorText = String(localized: "连接已更新，但旧会话快照清理失败；请在设置中重试清理。") }
        }
        Task { for victim in victims { await victim.clear() } }
    }

    /// 网页历史起点的边缘返回手势会释放会话；浮动返回按钮沿用连接主页导航，保留网页内容。
    /// 分屏阵列中的会话回到连接主页时不销毁：留在「运行中」托架，顶部状态条可再次进入分屏。
    private func exitWeb() {
        if let current = session, workspaces.session(for: current.profile.id) === current {
            cancelPendingOpen()
            session = nil
            if let last = path.last, case .workspace = last { path.removeLast() }
            return
        }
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

    // MARK: - 分屏

    /// 右上角轻划 / 菜单入口：按当前状态在分屏与全屏之间切换。
    private func toggleWorkspaceSplit() {
        if workspaces.isSplit { exitSplitToFullscreen() }
        else if session != nil { enterSplitFromWorkspace() }
    }

    /// 浮动菜单「分屏工作区」：把当前会话原样纳入阵列（不销毁、不重载），当前即主窗。
    private func enterSplitFromWorkspace() {
        guard let current = session, !switching, !WebSession.isClearingWebData else { return }
        guard current.profile.networkMode == .direct else {
            workspaceNotice = String(localized: "该连接暂不支持分屏，仅直连模式的连接可以加入。")
            return
        }
        cancelPendingOpen()
        handleJoinOutcome(workspaces.add(current))
        // 当前全屏会话必须是主窗：刚才是填槽的话，与原主窗交换（不重建实例）。
        _ = workspaces.promote(current.profile.id)
        session = nil
        workspaces.setSplit(true)
        showSplitRoute()
    }

    /// 退出分屏：主窗是网页时恢复全屏；主窗是连接主页时回到完整连接首页，
    /// 阵列仍作为「运行中」托架保留，列表状态条可再次恢复分屏。
    private func exitSplitToFullscreen() {
        guard workspaces.isSplit else { return }
        cancelPendingOpen()
        guard let primary = workspaces.primary else {
            leaveSplitToConnections()
            return
        }
        workspaces.setSplit(false)
        session = primary
        if let last = path.last, last == .split { path[path.count - 1] = .workspace(primary.profile.id) }
        else { path.append(.workspace(primary.profile.id)) }
    }

    /// 从分屏回到连接主页：阵列整体进入「运行中」托架，列表状态条可再回到分屏。
    private func leaveSplitToConnections() {
        cancelPendingOpen()
        workspaces.setSplit(false)
        session = nil
        if path.last == .split { path.removeLast() }
    }

    private func resumeSplitFromList() {
        guard !workspaces.isEmpty, !switching, !WebSession.isClearingWebData else { return }
        cancelPendingOpen()
        if let current = session {
            guard current.profile.networkMode == .direct else { return }
            if !workspaces.contains(current.profile.id) {
                handleJoinOutcome(workspaces.add(current))
            }
            _ = workspaces.promote(current.profile.id)
            session = nil
        }
        workspaces.setSplit(true)
        if path.last != .split { path.append(.split) }
    }

    private func showSplitRoute() {
        if let last = path.last, case .workspace = last { path[path.count - 1] = .split }
        else if path.last != .split { path.append(.split) }
    }

    /// 阵列清空后不再保留分屏路由。
    private func reconcileSplitRoute() {
        if !workspaces.isSplit { path.removeAll { $0 == .split } }
    }

    /// 连接列表行菜单「添加到分屏」：进入分屏并让该连接占用主窗或下一个空槽。
    /// 主窗已经显示连接主页时，新连接只填入下一个空槽、主页保持可见。
    private func addToSplit(_ profile: ConnectionProfile) {
        guard !switching, !WebSession.isClearingWebData,
              let latest = repository.profiles.first(where: { $0.id == profile.id }) else { return }
        guard latest.networkMode == .direct else {
            workspaceNotice = String(localized: "该连接暂不支持分屏，仅直连模式的连接可以加入。")
            return
        }
        cancelPendingOpen()
        // 当前全屏会话（若尚未在阵列中）先原样纳入阵列，避免进入分屏时丢失。
        if let current = session {
            guard current.profile.networkMode == .direct else { return }
            if !workspaces.contains(current.profile.id) {
                handleJoinOutcome(workspaces.add(current))
            }
            _ = workspaces.promote(current.profile.id)
            session = nil
        }
        if workspaces.contains(latest.id) {
            _ = workspaces.promote(latest.id)
        } else {
            let joined = WebSession(profile: latest)
            // 主窗是连接主页：新连接填下一个空槽（主页不消失）；否则按 add 规则占用主窗 / 空槽。
            let outcome = workspaces.mainIsHome
                ? workspaces.addToSide(joined)
                : workspaces.add(joined)
            if outcome.result == .unsupportedConnection {
                joined.stop()
                Task { await joined.clear() }
                workspaceNotice = String(localized: "该连接暂不支持分屏，仅直连模式的连接可以加入。")
                return
            }
            handleJoinOutcome(outcome)
        }
        workspaces.setSplit(true)
        showSplitRoute()
    }

    /// 分屏空槽「+」选择器：主窗已经是连接主页时，把所选直连连接填入该空槽。
    private func addWorkspaceFromPicker(_ profile: ConnectionProfile, slot: Int) {
        guard let latest = repository.profiles.first(where: { $0.id == profile.id }) else { return }
        guard latest.networkMode == .direct else {
            workspaceNotice = String(localized: "该连接暂不支持分屏，仅直连模式的连接可以加入。")
            return
        }
        guard workspaces.isSplit, workspaces.mainIsHome,
              workspaces.slotIDs.indices.contains(slot), workspaces.slotIDs[slot] == nil else { return }
        if workspaces.contains(latest.id) {
            _ = workspaces.promote(latest.id)
            return
        }
        let joined = WebSession(profile: latest)
        let outcome = workspaces.addToSide(joined, preferSlot: slot)
        if outcome.result == .unsupportedConnection {
            joined.stop()
            Task { await joined.clear() }
            workspaceNotice = String(localized: "该连接暂不支持分屏，仅直连模式的连接可以加入。")
            return
        }
        handleJoinOutcome(outcome)
    }

    /// 分屏顶部列表 / 主窗主页里点开一个连接：
    /// 已打开的复用原实例提升为主窗（不重载）；未打开的直连连接在主窗打开，原主窗保留到空槽。
    private func openInSplitMain(_ profile: ConnectionProfile) {
        guard !switching, !WebSession.isClearingWebData,
              let latest = repository.profiles.first(where: { $0.id == profile.id }) else { return }
        if workspaces.contains(latest.id) {
            _ = workspaces.promote(latest.id)
            return
        }
        guard latest.networkMode == .direct else {
            workspaceNotice = String(localized: "该连接暂不支持分屏，仅直连模式的连接可以加入。")
            return
        }
        cancelPendingOpen()
        let joined = WebSession(profile: latest)
        let outcome = workspaces.openInMain(joined)
        if outcome.result == .unsupportedConnection {
            joined.stop()
            Task { await joined.clear() }
            workspaceNotice = String(localized: "该连接暂不支持分屏，仅直连模式的连接可以加入。")
            return
        }
        handleEvicted(outcome.evicted)
        do { try repository.recordOpened(latest.id) }
        catch { errorText = String(localized: "连接可继续打开，但最近访问记录保存失败。") }
    }

    /// 小窗向左划出：移除窗口并释放它的会话与网页数据。
    private func removeWorkspace(_ id: String) {
        guard let removed = workspaces.remove(id) else { return }
        removed.stop()
        reconcileSplitRoute()
        Task { await removed.clear() }
    }

    /// 容量替换：停止并清理被移出阵列的最旧小窗，并提示用户。
    private func handleJoinOutcome(_ outcome: WorkspaceJoinOutcome) {
        handleEvicted(outcome.evicted)
    }

    private func handleEvicted(_ evicted: WebSession?) {
        guard let evicted else { return }
        evicted.stop()
        Task { await evicted.clear() }
        workspaceNotice = String(localized: "分屏已满，已关闭最旧的小窗“\(String(describing: evicted.profile.privateTitle))”。")
    }

    /// 会话被销毁时，一并从分屏阵列里摘掉对应条目（不重复 stop / clear）。
    private func detachFromWorkspaces(_ old: WebSession) {
        if workspaces.session(for: old.profile.id) === old { _ = workspaces.remove(old.profile.id) }
        reconcileSplitRoute()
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
