import SwiftUI
import UIKit

/// Connection home only selects and presents profiles; opening remains owned by RootView.
struct ProfileListView: View {
    var onSelect: (ConnectionProfile) -> Void
    var onChanged: (String) -> Void = { _ in }
    var onEdit: (ConnectionProfile) -> Void = { _ in }
    var onAdd: () -> Void = {}
    var onSaved: (ConnectionProfile) -> Void = { _ in }
    var onDetails: (ConnectionProfile) -> Void = { _ in }
    var onClearSession: (ConnectionProfile) -> Void = { _ in }
    var detailProfileID: String?
    /// 行菜单「添加到分屏」。
    var onAddToSplit: (ConnectionProfile) -> Void = { _ in }
    /// 分屏阵列的「运行中」托架数量（> 0 时在连接列表顶部显示状态条）。
    var runningWorkspaceCount: Int = 0
    /// 点击状态条回到分屏视图。
    var onResumeSplit: () -> Void = {}
    /// 作为分屏主窗里的连接主页使用：不显示自己的导航标题与工具栏。
    var isEmbedded = false
    /// 每连接的远程 DSH 更新状态（内存态，随 RootView 的首页生命周期刷新）。
    var remoteUpdates: RemoteDshUpdateStore = .shared

    @State private var repository = ProfileRepository.shared
    @SceneStorage("connections.selectedProfileID") private var selectedID: String?
    @State private var pendingClear: ConnectionProfile?
    @AppStorage("appearance.reduceMotion") private var appReduceMotion = false
    /// 隐私开关：首页/分屏主页/连接详情中的地址只显示模糊占位，不暴露真实 URL。
    @AppStorage("privacy.hideConnectionAddresses") private var hideConnectionAddresses = false
    /// 小眼睛临时展示；不持久化，退出页面恢复隐藏。
    @State private var revealAddresses = false
    @State private var pendingDelete: ConnectionProfile?
    @State private var errorText: String?
    @State private var scanNotice: String?
    private struct ScanRequest: Identifiable { let id = UUID() }
    @State private var quickScan: ScanRequest?
    private struct PendingRemoteUpdate: Identifiable {
        let id = UUID()
        let profileID: String
        let profileName: String
        let current: String
        let latest: String
    }
    @State private var pendingRemoteUpdate: PendingRemoteUpdate?
    @State private var pendingScannedURL: String?
    @State private var search = ""
    @State private var editingID: String?
    @State private var editorGeneration = UUID()
    @State private var creatingInline = false
    @State private var inlineDraft: BindDraft?
    @State private var inlineBaseline: BindDraft?
    @State private var draftDirty = false
    @State private var pendingDraftAction: PendingDraftAction?
    @State private var duoExperience: DuoDisplayExperience = .unknown
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.scenePhase) private var scenePhase

    private var ordered: [ConnectionProfile] { repository.vault.orderedProfiles }
    private var filtered: [ConnectionProfile] {
        guard !search.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return ordered }
        return ordered.filter {
            displayName($0).localizedCaseInsensitiveContains(search) ||
                (!addressesHidden && safeAddress($0.baseUrl).localizedCaseInsensitiveContains(search))
        }
    }
    private var selected: ConnectionProfile? { repository.profiles.first { $0.id == selectedID } }

    private var isAccessibilityText: Bool { dynamicTypeSize.isAccessibilitySize }
    private var addressesHidden: Bool { hideConnectionAddresses && !revealAddresses }
    private var motion: Animation? { (reduceMotion || appReduceMotion) ? nil : .easeInOut(duration: 0.22) }
    private var workspaceTransition: AnyTransition {
        (reduceMotion || appReduceMotion) ? .opacity : .opacity.combined(with: .move(edge: .trailing))
    }

    var body: some View {
        Group {
            if let detailProfileID {
                if let profile = repository.profiles.first(where: { $0.id == detailProfileID }) {
                    detailPanel(profile, allowInline: false, standalone: true)
                        .navigationTitle(String(localized: "连接详情"))
                        .navigationBarTitleDisplayMode(.inline)
                        .toolbar {
                            ToolbarItem(placement: .topBarTrailing) {
                                actionMenu(profile, context: "Detail", inlineEdit: false)
                            }
                        }
                } else {
                    ContentUnavailableView(String(localized: "连接已删除"), systemImage: "network.slash")
                }
            } else {
                // 宽屏分屏（iPad）的标题放在左栏上方的固定标题里；不能用系统 large title，
                // 否则右侧详情的 ScrollView 上滑会触发全屏标题折叠到中间，压住内容。
                homeContent
            }
        }
        .foregroundStyle(DSHTheme.text)
        .background(DSHTheme.page)
        .confirmationDialog(String(localized: "清除此连接的登录状态？"), isPresented: Binding(get: { pendingClear != nil }, set: { if !$0 { pendingClear = nil } }), titleVisibility: .visible) {
            Button(String(localized: "清除登录状态"), role: .destructive) {
                if let profile = pendingClear { onClearSession(profile) }
                pendingClear = nil
            }
            Button(String(localized: "取消"), role: .cancel) { pendingClear = nil }
        } message: {
            Text(String(localized: "只清除此连接的 Cookie 与内存站点数据，保留连接配置和启动令牌。其他连接不受影响；不会自动重新登录。"))
        }
        .onAppear {
            // Entering/re-entering the connection home always starts hidden.
            revealAddresses = false
            reconcileSelection()
        }
        .onDisappear {
            // Pushing details/settings keeps this root view alive; leaving must not keep
            // real addresses revealed when the user comes back.
            revealAddresses = false
        }
        .onChange(of: hideConnectionAddresses) { _, hidden in
            if hidden { revealAddresses = false }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase != .active { revealAddresses = false }
        }
        .task { await remoteUpdates.homeAppeared(profiles: repository.profiles) }
        .onChange(of: repository.profiles.map(\.id)) { _, _ in reconcileSelection() }
        .alert(pendingDelete.map { String(localized: "删除“\(String(describing: displayName($0)))”？") } ?? String(localized: "删除连接？"), isPresented: Binding(get: { pendingDelete != nil }, set: { if !$0 { pendingDelete = nil } })) {
            Button(String(localized: "取消"), role: .cancel) { pendingDelete = nil }
            Button(String(localized: "删除连接"), role: .destructive) {
                guard let profile = pendingDelete else { return }
                do {
                    try withAnimation(motion) {
                        try repository.remove(profile.id)
                        onChanged(profile.id)
                        reconcileSelection()
                    }
                } catch { errorText = String(localized: "删除失败，连接和凭据均已保留。") }
                pendingDelete = nil
            }
        } message: {
            Text(String(localized: "这只会删除此设备保存的连接配置，不会删除远程 DSH 服务。你可以稍后重新添加。"))
        }
        .alert(String(localized: "操作未完成"), isPresented: Binding(get: { errorText != nil }, set: { if !$0 { errorText = nil } })) {
            Button(String(localized: "确定"), role: .cancel) { errorText = nil }
        } message: { Text(errorText ?? "") }
        .sheet(item: $quickScan, onDismiss: finishQuickScan) { request in
            QuickConnectionScanner { raw in
                guard quickScan?.id == request.id else { return }
                pendingScannedURL = raw
                quickScan = nil
            }
        }
        .alert(String(localized: "扫码添加连接"), isPresented: Binding(get: { scanNotice != nil }, set: { if !$0 { scanNotice = nil } })) {
            Button(String(localized: "确定"), role: .cancel) { scanNotice = nil }
        } message: { Text(scanNotice ?? "") }
        .alert(String(localized: "更新桌面端 DSH？"), isPresented: Binding(get: { pendingRemoteUpdate != nil }, set: { if !$0 { pendingRemoteUpdate = nil } }), presenting: pendingRemoteUpdate) { request in
            Button(String(localized: "更新")) {
                pendingRemoteUpdate = nil
                Task { await remoteUpdates.submitUpdate(for: request.profileID) }
            }
            Button(String(localized: "取消"), role: .cancel) { pendingRemoteUpdate = nil }
        } message: { request in
            Text(String(localized: "将更新“\(String(describing: request.profileName))”上的桌面端 DSH 至 \(request.latest)（当前 \(request.current)）。更新期间会短暂重启服务，当前工作区会断开。"))
        }
    }

    private var homeContent: some View {
        ConnectionsHomeLayoutReader { plan in
            let innerScreen = duoExperience == .inner || plan.division != nil
            let isPad = UIDevice.current.userInterfaceIdiom == .pad
            let workspace = ConnectionsHomeLayout.workspace(plan: plan, innerScreen: innerScreen,
                                                             accessibilityText: isAccessibilityText,
                                                             keepEditorSplit: editingID != nil || creatingInline,
                                                             regularWideScreen: isPad)
            let usableWidth = workspace.bounds.width
            let usableHeight = workspace.bounds.height
            let layoutMode = workspace.mode
            let detailTopInset = workspace.detailTopInset
            let split = workspace.isSplit
            let inlineEditing = workspace.allowsInlineEditing && (innerScreen || isPad)
            let compactEditing = !split && (editingID != nil || creatingInline)
            Group {
                if repository.profiles.isEmpty && !creatingInline {
                    if split && !isEmbedded {
                        // The split home hides the system navigation bar, so the empty state
                        // must still render the custom fixed header (title + settings etc.).
                        VStack(alignment: .leading, spacing: 0) {
                            splitHomeHeader(inlineEditing: inlineEditing, compactEditing: compactEditing,
                                            horizontalPadding: workspace.horizontalPadding)
                            emptyConnections(inlineEditing: inlineEditing)
                                .frame(maxWidth: .infinity, maxHeight: .infinity)
                        }
                    } else {
                        emptyConnections(inlineEditing: inlineEditing)
                    }
                } else if split {
                    VStack(alignment: .leading, spacing: 0) {
                        if !isEmbedded {
                            splitHomeHeader(inlineEditing: inlineEditing, compactEditing: compactEditing,
                                            horizontalPadding: workspace.horizontalPadding)
                        }
                        HStack(alignment: .top, spacing: workspace.columnGap) {
                            sidebarPanel
                                .frame(width: workspace.sidebarWidth)
                        Group {
                            if inlineEditing {
                                if creatingInline {
                                    inlineEditor(nil)
                                        .transition(workspaceTransition)
                                } else if let editingID, let profile = repository.profiles.first(where: { $0.id == editingID }) {
                                    inlineEditor(profile)
                                        .transition(workspaceTransition)
                                } else if let selected {
                                    detailPanel(selected, allowInline: true)
                                        .transition(workspaceTransition)
                                } else {
                                    ContentUnavailableView(String(localized: "选择连接"), systemImage: "rectangle.split.2x1")
                                }
                            } else if let selected {
                                detailPanel(selected, allowInline: false)
                                    .transition(workspaceTransition)
                            } else {
                                ContentUnavailableView(String(localized: "选择连接"), systemImage: "rectangle.split.2x1")
                            }
                        }
                        // 列宽由 workspace 精确分配；使用 maxWidth 会让右栏撑开超过 detailWidth，
                        // 把 HStack 整体挤出容器并在窄内屏留下错误留白。
                        .frame(width: workspace.detailWidth)
                        // 横向折痕：两列继续铺满全屏，只让右栏内容从折痕带下方开始。
                        .padding(.top, detailTopInset)
                    }
                        .frame(width: workspace.bounds.width - workspace.horizontalPadding * 2, alignment: .leading)
                        .padding(.horizontal, workspace.horizontalPadding)
                        .padding(.bottom, 16)
                    }
                } else if compactEditing {
                    // 分屏/窄窗口：保留同一编辑草稿，以单页紧凑工作区展示，不重新 Push。
                    inlineEditor(editingID.flatMap { id in repository.profiles.first { $0.id == id } })
                        .frame(maxWidth: 560)
                        .transition(workspaceTransition)
                        .frame(maxWidth: .infinity)
                        .padding(.horizontal, 16)
                } else {
                    list()
                        // Duo 内屏进入系统分屏/窄窗口时占满实际窗口宽度，避免右侧空带；外屏保持原 560 上限。
                        .frame(maxWidth: innerScreen ? .infinity : 560)
                        .frame(maxWidth: .infinity)
                }
            }
            // 只有真实折痕或系统遮挡需要把内容收进局部区域时才包几何约束层。
            // iPhone 上 bounds 就是整个视口：保持普通 ScrollView 作为导航内容根，
            // 大标题才能正常展开（定高 + clipped 会让系统无法跟踪滚动位置）。
            .modifier(WorkspaceBoundsClamp(
                bounds: workspace.bounds,
                enabled: plan.division != nil || plan.occlusionInsets != .zero
            ))
            .background(DSHTheme.page)
            #if DEBUG
            .overlay(alignment: .bottomLeading) {
                if ProcessInfo.processInfo.environment["DSH_DEBUG_HINGE"] == "1" {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("W \(Int(usableWidth))x\(Int(usableHeight))  mode \(String(describing: layoutMode))  exp \(String(describing: duoExperience))")
                        Text("fold \(plan.division.map { $0.axis == .vertical ? "V" : "H" } ?? "-")  L \(Int(workspace.sidebarWidth))  R \(Int(workspace.detailWidth))  G \(Int(workspace.columnGap))  D \(Int(workspace.detailTopInset))")
                        if let d = plan.division {
                            Text("div frame \(Int(d.frame.minX)),\(Int(d.frame.minY)) \(Int(d.frame.width))x\(Int(d.frame.height)) y=\(Int(d.coordinate))")
                        }
                    }
                    .font(.caption2.monospaced())
                    .padding(6)
                    .background(.white.opacity(0.9), in: RoundedRectangle(cornerRadius: 6))
                    .padding(12)
                }
            }
            #endif
            .navigationTitle(isEmbedded || split ? "" : String(localized: "连接"))
            .navigationBarTitleDisplayMode(
                isEmbedded || split ? .inline
                    : ((isPad && usableWidth < ConnectionsHomeLayout.minimumSplitWidth) || usableHeight < 470 ? .inline : .large)
            )
            .toolbar {
                if !isEmbedded {
                    if hideConnectionAddresses {
                        ToolbarItem(placement: .topBarTrailing) { addressEyeButton }
                    }
                    ToolbarItem(placement: .topBarTrailing) {
                        if inlineEditing {
                            Button {
                                if creatingInline { return }
                                if draftDirty, editingID != nil {
                                    pendingDraftAction = .create
                                    return
                                }
                                withAnimation(motion) {
                                    editorGeneration = UUID()
                                    creatingInline = true
                                    editingID = nil
                                    inlineDraft = nil
                                    inlineBaseline = BindDraft(url: "", token: "", name: "", makeDefault: false)
                                    draftDirty = false
                                }
                            } label: { Image(systemName: "plus") }
                                .accessibilityIdentifier("addProfile")
                                .accessibilityLabel(String(localized: "添加连接"))
                                .modifier(QuickConnectionScanGesture(scan: beginQuickScan))
                                #if DEBUG
                                .accessibilityValue("inline")
                                #endif
                        } else {
                            Button(action: onAdd) { Image(systemName: "plus") }
                                .disabled(compactEditing)
                                .accessibilityIdentifier("addProfile")
                                .accessibilityLabel(String(localized: "添加连接"))
                                .modifier(QuickConnectionScanGesture(scan: beginQuickScan))
                                #if DEBUG
                                .accessibilityValue("push")
                                #endif
                        }
                    }
                    ToolbarItem(placement: .topBarTrailing) {
                        NavigationLink(value: AppRoute.settings) {
                            Image(systemName: "gearshape")
                        }
                        .accessibilityIdentifier("openSettings")
                        .accessibilityLabel(String(localized: "设置"))
                    }
                }
            }
            .toolbar(split ? .hidden : .automatic, for: .navigationBar)
        }
        .background(DuoHingeReader(experience: $duoExperience))
        .confirmationDialog(String(localized: "有未保存的修改"), isPresented: Binding(
            get: { pendingDraftAction != nil },
            set: { if !$0 { pendingDraftAction = nil } }
        ), titleVisibility: .visible, presenting: pendingDraftAction) { action in
            Button(action.discardLabel, role: .destructive) {
                withAnimation(motion) { performDraftAction(action) }
            }
            Button(String(localized: "继续编辑")) { pendingDraftAction = nil }
        } message: { action in
            Text(action.message)
        }
    }

    @ViewBuilder
    private func emptyConnections(inlineEditing: Bool) -> some View {
        ContentUnavailableView {
            Label(String(localized: "还没有连接"), systemImage: "terminal")
        } description: {
            Text(String(localized: "添加一个 DSH Web 地址，即可访问你的远程工作空间"))
        } actions: {
            Button {
                if inlineEditing { withAnimation(motion) { performDraftAction(.create) } }
                else { onAdd() }
            } label: {
                Label(String(localized: "添加连接"), systemImage: "plus")
                    .padding(.horizontal, 12)
            }
            .modifier(DSHPrimaryActionStyle())
            .accessibilityIdentifier("emptyAddProfile")
            .modifier(QuickConnectionScanGesture(scan: beginQuickScan))
        }
    }

    /// iPad/宽屏双栏首页的自绘固定标题栏：系统导航栏在此处被隐藏，避免右侧详情的 ScrollView
    /// 把 large title 折叠/居中或滚进导航栏下方；标题与操作按钮共用一行，列表从下一行开始。
    @ViewBuilder
    private func splitHomeHeader(inlineEditing: Bool, compactEditing: Bool, horizontalPadding: CGFloat) -> some View {
        HStack(spacing: 4) {
            Text(String(localized: "连接"))
                .font(.system(size: 30, weight: .bold))
                .foregroundStyle(DSHTheme.text)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("splitHomeTitle")
            Spacer(minLength: 8)
            if hideConnectionAddresses {
                addressEyeButton
            }
            if inlineEditing {
                Button {
                    if creatingInline { return }
                    if draftDirty, editingID != nil {
                        pendingDraftAction = .create
                        return
                    }
                    withAnimation(motion) {
                        editorGeneration = UUID()
                        creatingInline = true
                        editingID = nil
                        inlineDraft = nil
                        inlineBaseline = BindDraft(url: "", token: "", name: "", makeDefault: false)
                        draftDirty = false
                    }
                } label: {
                    Image(systemName: "plus").frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("addProfile")
                .accessibilityLabel(String(localized: "添加连接"))
                .modifier(QuickConnectionScanGesture(scan: beginQuickScan))
            } else {
                Button(action: onAdd) {
                    Image(systemName: "plus").frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(compactEditing)
                .accessibilityIdentifier("addProfile")
                .accessibilityLabel(String(localized: "添加连接"))
                .modifier(QuickConnectionScanGesture(scan: beginQuickScan))
            }
            NavigationLink(value: AppRoute.settings) {
                Image(systemName: "gearshape").frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("openSettings")
            .accessibilityLabel(String(localized: "设置"))
        }
        .foregroundStyle(DSHTheme.text)
        .padding(.horizontal, horizontalPadding)
        .padding(.top, 6)
        .padding(.bottom, 4)
    }

    private func beginQuickScan() {
        guard quickScan == nil else { return }
        pendingScannedURL = nil
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        quickScan = ScanRequest()
    }

    private func finishQuickScan() {
        guard let raw = pendingScannedURL else { return }
        pendingScannedURL = nil
        do {
            let result = try repository.importScannedConnection(raw)
            let saved = result.created ? String(localized: "连接配置已保存。可在首页编辑名称或打开工作区。") : String(localized: "此连接已存在，已保留原有配置。")
            scanNotice = result.requiresHTTPConsent
                ? String(localized: "\(String(describing: saved)) 此地址使用 HTTP，打开前请在编辑页确认允许。") : saved
        } catch ScannedConnection.ImportError.invalidCode {
            scanNotice = String(localized: "这不是有效的 DSH 启动二维码，需要包含唯一且非空的 Token。未创建连接。")
        } catch {
            scanNotice = String(localized: "保存失败，请检查设备解锁状态后重试。未修改已有连接。")
        }
    }

    private enum PendingDraftAction {
        case select(String)
        case create
        case cancel

        var discardLabel: String {
            switch self {
            case .select: return String(localized: "放弃修改并切换")
            case .create: return String(localized: "放弃修改并新增")
            case .cancel: return String(localized: "放弃修改")
            }
        }
        var message: String {
            switch self {
            case .select: return String(localized: "当前连接有未保存的修改，切换后会丢失。")
            case .create: return String(localized: "新增会清空当前未保存的修改。")
            case .cancel: return String(localized: "取消后，这次输入的地址、令牌和名称不会保存。")
            }
        }
    }

    private func performDraftAction(_ action: PendingDraftAction) {
        editorGeneration = UUID()
        editingID = nil
        creatingInline = false
        inlineDraft = nil
        inlineBaseline = nil
        draftDirty = false
        pendingDraftAction = nil
        switch action {
        case .select(let id): selectedID = id
        case .create:
            creatingInline = true
            inlineBaseline = BindDraft(url: "", token: "", name: "", makeDefault: false)
        case .cancel: break
        }
    }

    private func reconcileSelection() {
        if let selectedID, repository.profiles.contains(where: { $0.id == selectedID }) { return }
        selectedID = repository.defaultProfile?.id ?? repository.profiles.first?.id
    }

    private func list() -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                remoteUpdateReminders()
                if isEmbedded && hideConnectionAddresses {
                    HStack { Spacer(); addressEyeButton }
                        .frame(maxWidth: .infinity)
                        .padding(.trailing, 4)
                }
                if runningWorkspaceCount > 0 { splitStatusBar }
                if repository.profiles.count >= 8 {
                    TextField(String(localized: "搜索连接"), text: $search).textFieldStyle(.roundedBorder)
                        .accessibilityIdentifier("connectionSearch")
                }
                if let profile = filtered.first(where: { isDefault($0) }) {
                    VStack(alignment: .leading, spacing: 9) {
                        DSHSectionTitle(String(localized: "默认连接"))
                            .accessibilityIdentifier("isDefault_\(displayName(profile))")
                        VStack(spacing: 0) {
                            connectionRow(profile)
                            Button { onSelect(profile) } label: {
                                Label(String(localized: "打开工作区"), systemImage: "arrow.up.right")
                                    .frame(maxWidth: .infinity)
                            }
                            .modifier(DSHPrimaryActionStyle())
                            .padding(.horizontal, 14)
                            .padding(.bottom, 14)
                            .accessibilityIdentifier("openButton_\(profile.id)")
                        }
                        .modifier(DSHCardSurface())
                    }
                }
                let remaining = filtered.filter { !isDefault($0) }
                if !remaining.isEmpty {
                    VStack(alignment: .leading, spacing: 9) {
                        DSHSectionTitle(String(localized: "已保存连接"))
                        VStack(spacing: 0) {
                            ForEach(remaining) { profile in
                                if profile.id != remaining.first?.id { Divider() }
                                connectionRow(profile)
                            }
                        }
                        .modifier(DSHCardSurface())
                    }
                }
                if filtered.isEmpty { Text(String(localized: "没有匹配的连接")).foregroundStyle(DSHTheme.secondaryText) }
                Text(String(localized: "首次连接可能需要在 DSH Web 中完成登录"))
                    .font(.footnote).foregroundStyle(DSHTheme.secondaryText)
                    .padding(.horizontal, 12)
            }
            .padding(.horizontal, 20)
            .padding(.top, 16)
            .padding(.bottom, 28)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    /// 分屏阵列运行中（即使已退到连接列表）：顶部状态条可随时回到分屏视图。
    private var splitStatusBar: some View {
        Button(action: onResumeSplit) {
            HStack(spacing: 8) {
                Image(systemName: "rectangle.split.3x1")
                Text(String(localized: "分屏运行中 · \(String(describing: runningWorkspaceCount)) 个工作区"))
                    .font(.subheadline.weight(.medium))
                    .lineLimit(1).minimumScaleFactor(0.8)
                Spacer(minLength: 4)
                Image(systemName: "chevron.right").font(.caption)
            }
            .foregroundStyle(DSHTheme.text)
            .padding(.horizontal, 12)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
            .modifier(DSHCardSurface())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("splitStatusBar")
    }

    private func connectionRow(_ profile: ConnectionProfile) -> some View {
        HStack(spacing: 0) {
            Button { onSelect(profile) } label: {
                HStack(spacing: 12) {
                    DSHAppTile()
                    VStack(alignment: .leading, spacing: 4) {
                        HStack(spacing: 4) {
                            Text(displayName(profile)).font(.body.weight(.medium)).foregroundStyle(DSHTheme.text)
                                .lineLimit(1)
                                .truncationMode(.tail)
                            if profile.isFavorite {
                                Image(systemName: "heart.fill").font(.caption2).foregroundStyle(DSHTheme.accent)
                                    .fixedSize()
                                    .layoutPriority(1)
                                    .accessibilityLabel(String(localized: "已收藏"))
                            }
                        }
                        Text(visibleAddress(profile.baseUrl))
                            .font(.footnote).foregroundStyle(DSHTheme.secondaryText)
                            .lineLimit(isAccessibilityText ? 5 : 1).truncationMode(.middle)
                            .blur(radius: addressesHidden ? 2.5 : 0)
                            .accessibilityLabel(Text(spokenAddress(profile.baseUrl)))
                            .fixedSize(horizontal: false, vertical: true)
                        if profile.status == .invalid {
                            Text(String(localized: "需要重新登录")).font(.caption).foregroundStyle(.orange)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .frame(maxWidth: .infinity, minHeight: 54, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("open_\(displayName(profile))")
            .accessibilityLabel(String(localized: "\(String(describing: displayName(profile)))，\(String(describing: isDefault(profile) ? String(localized: "默认连接，") : ""))\(String(describing: spokenAddress(profile.baseUrl)))，打开"))
            actionMenu(profile, context: "Row", inlineEdit: false)
                .foregroundStyle(DSHTheme.secondaryText)
        }
        .padding(.leading, 13)
        .padding(.trailing, 5)
        .padding(.vertical, 12)
    }

    private var sidebarPanel: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 0) {
                Text(String(localized: "已保存连接"))
                    .font(.headline)
                    .padding(.leading, 20)
                    .padding(.top, 18)
                    .padding(.bottom, 10)
                Spacer(minLength: 0)
                if isEmbedded && hideConnectionAddresses {
                    addressEyeButton
                        .padding(.trailing, 6)
                        .padding(.top, 12)
                }
            }
            if runningWorkspaceCount > 0 {
                splitStatusBar
                    .padding(.horizontal, 10)
                    .padding(.bottom, 6)
            }
            ScrollView {
                LazyVStack(spacing: 8) {
                    if repository.profiles.isEmpty {
                        Text(String(localized: "还没有连接，填写右侧表单添加第一个连接。"))
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .padding(12)
                    }
                    ForEach(filtered) { profile in
                        sidebarRow(profile)
                    }
                }
                .padding(.horizontal, 10)
                .padding(.bottom, 14)
            }
        }
        .frame(maxHeight: .infinity, alignment: .top)
        .modifier(DSHCardSurface(radius: 22))
    }

    private func sidebarRow(_ profile: ConnectionProfile) -> some View {
        Button {
            if draftDirty, (editingID != nil || creatingInline) {
                pendingDraftAction = .select(profile.id)
                return
            }
            withAnimation(motion) {
                editorGeneration = UUID()
                selectedID = profile.id
                editingID = nil
                creatingInline = false
                inlineDraft = nil
                inlineBaseline = nil
                draftDirty = false
            }
        } label: {
            HStack(spacing: 12) {
                DSHAppTile(size: 40)
                VStack(alignment: .leading, spacing: 5) {
                    HStack(spacing: 4) {
                        Text(displayName(profile))
                            .font(.headline)
                            .foregroundStyle(DSHTheme.text)
                            .lineLimit(1)
                            .truncationMode(.tail)
                        if isDefault(profile) {
                            Text(String(localized: "· 默认")).font(.subheadline).foregroundStyle(DSHTheme.secondaryText)
                                .fixedSize()
                                .accessibilityIdentifier("isDefault_\(displayName(profile))")
                        }
                    }
                    Text(visibleHost(profile.baseUrl))
                        .font(.footnote)
                        .foregroundStyle(DSHTheme.secondaryText)
                        .lineLimit(isAccessibilityText ? 2 : 1)
                        .truncationMode(.tail)
                        .blur(radius: addressesHidden ? 2.5 : 0)
                        .accessibilityLabel(Text(spokenAddress(profile.baseUrl)))
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(maxWidth: .infinity, minHeight: 64, alignment: .leading)
            .padding(.horizontal, 12)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .background(
            (!creatingInline && selectedID == profile.id) ? DSHTheme.accent.opacity(0.12) : Color.clear,
            in: RoundedRectangle(cornerRadius: 16)
        )
        .accessibilityIdentifier("select_\(profile.id)")
        .accessibilityAddTraits((!creatingInline && selectedID == profile.id) ? .isSelected : [])
    }

    private func detailPanel(_ profile: ConnectionProfile, allowInline: Bool, standalone: Bool = false) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                remoteUpdateReminders()
                VStack(spacing: 16) {
                    DSHAppTile(size: 68)
                    VStack(spacing: 6) {
                        Text(displayName(profile)).font(.title2.weight(.semibold))
                        HStack(spacing: 6) {
                            Text(visibleHost(profile.baseUrl))
                                .font(.footnote).foregroundStyle(DSHTheme.secondaryText)
                                .blur(radius: addressesHidden ? 2.5 : 0)
                                .accessibilityLabel(Text(spokenAddress(profile.baseUrl)))
                            if isDefault(profile) { defaultBadge(profile) }
                        }
                    }
                    Button { onSelect(profile) } label: {
                        Label(String(localized: "打开工作区"), systemImage: "arrow.up.right")
                            .frame(maxWidth: .infinity)
                    }
                    .modifier(DSHPrimaryActionStyle())
                    .accessibilityIdentifier("detailOpen_\(displayName(profile))")
                }
                .frame(maxWidth: .infinity).padding(20)
                .modifier(DSHCardSurface())

                VStack(alignment: .leading, spacing: 9) {
                    DSHSectionTitle(String(localized: "连接信息"))
                    VStack(spacing: 0) {
                        LabeledContent(String(localized: "服务器地址")) {
                            Text(visibleAddress(profile.baseUrl)).textSelection(.enabled)
                                .blur(radius: addressesHidden ? 2.5 : 0)
                                .accessibilityLabel(Text(spokenAddress(profile.baseUrl)))
                                .foregroundStyle(DSHTheme.secondaryText)
                        }.padding(14)
                        Divider()
                        LabeledContent(String(localized: "网络方式"), value: profile.networkMode.title).padding(14)
                        if let date = profile.lastOpenedAt {
                            Divider()
                            LabeledContent(String(localized: "上次访问"), value: date).padding(14)
                        }
                    }
                    .font(.subheadline)
                    .modifier(DSHCardSurface())
                }
                VStack(alignment: .leading, spacing: 9) {
                    DSHSectionTitle(String(localized: "连接管理"))
                    VStack(spacing: 0) {
                        managementRow(String(localized: "编辑连接"), symbol: "pencil", identifier: "detailEdit_\(profile.id)") {
                            startEdit(profile, inline: allowInline)
                        }
                        Divider()
                        managementRow(isDefault(profile) ? String(localized: "取消默认启动") : String(localized: "设为默认启动"), symbol: "star",
                                      identifier: "default_\(displayName(profile))") { toggleDefault(profile) }
                        Divider()
                        // 与 Android 宽屏详情一致：直接对当前连接执行「添加到分屏」。
                        managementRow(String(localized: "添加到分屏"), symbol: "rectangle.split.3x1",
                                      identifier: "detailAddToSplit_\(displayName(profile))") { onAddToSplit(profile) }
                        Divider()
                        managementRow(profile.isFavorite ? String(localized: "取消收藏") : String(localized: "收藏"), symbol: profile.isFavorite ? "heart.fill" : "heart",
                                      identifier: "favorite_\(displayName(profile))") { toggleFavorite(profile) }
                        Divider()
                        managementRow(String(localized: "清除登录状态"), symbol: "eraser", identifier: "clearSession_\(displayName(profile))") { pendingClear = profile }
                        Divider()
                        managementRow(String(localized: "复制地址"), symbol: "doc.on.doc", identifier: "copyDetail_\(displayName(profile))") {
                            copyAddress(profile)
                        }
                        Divider()
                        managementRow(String(localized: "删除连接"), symbol: "trash", identifier: "delete_\(displayName(profile))", destructive: true) {
                            pendingDelete = profile
                        }
                    }
                    .modifier(DSHCardSurface())
                }
                if profile.status == .invalid {
                    Label(String(localized: "需要重新登录"), systemImage: "exclamationmark.circle")
                        .font(.footnote).foregroundStyle(.orange)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(standalone ? 20 : 24)
        }
        .frame(maxHeight: .infinity)
        .background(standalone ? DSHTheme.page : DSHTheme.surface, in: RoundedRectangle(cornerRadius: standalone ? 0 : 22))
    }

    private func managementRow(_ title: String, symbol: String, identifier: String,
                               destructive: Bool = false, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                Image(systemName: symbol).frame(width: 20)
                Text(title)
                Spacer(minLength: 8)
                if !destructive { Image(systemName: "chevron.right").font(.caption) }
            }
            .font(.body)
            .foregroundStyle(destructive ? Color.red : DSHTheme.text)
            .padding(.horizontal, 15)
            .frame(minHeight: 54)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(identifier)
    }

    private func toggleFavorite(_ profile: ConnectionProfile) {
        do { try repository.toggleFavorite(profile.id) }
        catch { errorText = String(localized: "收藏状态保存失败，原设置未改变。") }
    }

    private func toggleDefault(_ profile: ConnectionProfile) {
        do { try repository.setDefault(isDefault(profile) ? nil : profile.id) }
        catch { errorText = String(localized: "保存默认设置失败，原设置未改变。") }
    }

    private func copyAddress(_ profile: ConnectionProfile) {
        UIPasteboard.general.string = safeAddress(profile.baseUrl)
    }

    /// 首页小眼睛：点一下临时显示真实地址，再点恢复模糊。
    @ViewBuilder private var addressEyeButton: some View {
        Button { revealAddresses.toggle() } label: {
            Image(systemName: addressesHidden ? "eye" : "eye.slash")
                .font(.system(size: 17, weight: .medium))
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("toggleConnectionAddresses")
        .accessibilityLabel(Text(addressesHidden ? String(localized: "显示连接地址") : String(localized: "隐藏连接地址")))
    }

    /// 模糊占位文本（不含任何真实地址信息）。圆点数量固定，避免泄露 URL 长度。
    private var addressMask: String { "••••••••••••••••••••" }

    private func displayName(_ profile: ConnectionProfile) -> String {
        addressesHidden ? profile.privateTitle : profile.name
    }

    private func visibleAddress(_ raw: String) -> String {
        addressesHidden ? addressMask : safeAddress(raw)
    }

    private func visibleHost(_ raw: String) -> String {
        addressesHidden ? addressMask : displayHost(raw)
    }

    private func spokenAddress(_ raw: String) -> String {
        addressesHidden ? String(localized: "连接地址已隐藏") : safeAddress(raw)
    }

    private func displayHost(_ raw: String) -> String {
        guard let components = URLComponents(string: raw), let host = components.host else { return String(localized: "地址无效") }
        if let port = components.port { return "\(host):\(port)" }
        return host
    }

    /// 切换窗口形态时保留同一份草稿；取消与切换统一走未保存确认。
    private func inlineEditor(_ profile: ConnectionProfile?) -> some View {
        let generation = editorGeneration
        return VStack(spacing: 0) {
            BindView(profileId: profile?.id, embedded: true,
                 onCancel: {
                     if draftDirty { pendingDraftAction = .cancel }
                     else { withAnimation(motion) { performDraftAction(.cancel) } }
                 },
                 onSaved: { saved in
                     withAnimation(motion) {
                         performDraftAction(.cancel)
                         selectedID = saved.id
                     }
                     // Root 只失效旧会话；内联保存后仍留在此连接详情。
                     onSaved(saved)
                 },
                 initialDraft: inlineDraft,
                 onDraftChange: { draft in
                     guard editorGeneration == generation else { return }
                     inlineDraft = draft
                     draftDirty = !draft.hasSameContent(as: inlineBaseline ?? draft)
                 },
                 canCommit: { editorGeneration == generation })
        }
        .padding(.vertical, 8)
        .modifier(DSHCardSurface(radius: 20))
        .id(generation)
    }

    private func startEdit(_ profile: ConnectionProfile, inline: Bool) {
        if inline {
            withAnimation(motion) {
                editorGeneration = UUID()
                creatingInline = false
                inlineDraft = nil
                inlineBaseline = BindDraft(url: profile.baseUrl, token: profile.token ?? "", name: profile.name,
                                           makeDefault: repository.vault.defaultProfileID == profile.id,
                                           networkMode: profile.networkMode, favorite: profile.isFavorite,
                                           desktopSite: profile.usesDesktopSite, openExternal: profile.opensExternalLinks,
                                           allowPrivateHTTP: profile.allowsHTTP)
                draftDirty = false
                editingID = profile.id
            }
        } else {
            onEdit(profile)
        }
    }

    @ViewBuilder private func menuItems(_ profile: ConnectionProfile, inlineEdit: Bool) -> some View {
        remoteUpdateMenuItems(profile)
        Button { onDetails(profile) } label: { Label(String(localized: "连接详情"), systemImage: "info.circle") }
            .accessibilityIdentifier("details_\(displayName(profile))")
        Button { onSelect(profile) } label: { Label(String(localized: "打开"), systemImage: "arrow.up.right.square") }
        Button { onAddToSplit(profile) } label: { Label(String(localized: "添加到分屏"), systemImage: "rectangle.split.3x1") }
            .accessibilityIdentifier("split_\(displayName(profile))")
        Button { startEdit(profile, inline: inlineEdit) } label: { Label(String(localized: "编辑 / 重新绑定"), systemImage: "pencil") }
            .accessibilityIdentifier("edit_\(displayName(profile))")
        if !isDefault(profile) {
            Button { toggleDefault(profile) } label: { Label(String(localized: "设为默认"), systemImage: "star") }
            .accessibilityIdentifier("default_\(displayName(profile))")
        } else {
            Button { toggleDefault(profile) } label: { Label(String(localized: "取消默认"), systemImage: "star.slash") }
                .accessibilityIdentifier("default_\(displayName(profile))")
        }
        Button { toggleFavorite(profile) } label: { Label(profile.isFavorite ? String(localized: "取消收藏") : String(localized: "收藏"), systemImage: "heart") }
            .accessibilityIdentifier("favorite_\(displayName(profile))")
        Button { pendingClear = profile } label: { Label(String(localized: "清除登录状态"), systemImage: "eraser") }
            .accessibilityIdentifier("clearSession_\(displayName(profile))")
        Button { copyAddress(profile) } label: { Label(String(localized: "复制地址"), systemImage: "doc.on.doc") }
        Divider()
        Button(role: .destructive) { pendingDelete = profile } label: { Label(String(localized: "删除连接"), systemImage: "trash") }
            .accessibilityIdentifier("delete_\(displayName(profile))")
    }

    @ViewBuilder private func remoteUpdateMenuItems(_ profile: ConnectionProfile) -> some View {
        if remoteUpdates.isSubmitting(profile.id) {
            Button {} label: { Label(String(localized: "正在更新桌面端 DSH…"), systemImage: "arrow.down.circle") }
                .disabled(true)
                .accessibilityIdentifier("updatingDsh_\(displayName(profile))")
        } else {
            switch remoteUpdates.state(for: profile.id) {
            case .available(let current, let latest):
                Section {
                    Button {
                        requestRemoteUpdate(profile, current: current, latest: latest)
                    } label: {
                        Label(String(localized: "更新桌面端 DSH 至 \(latest)"), systemImage: "arrow.down.circle")
                    }
                    .accessibilityIdentifier("updateDsh_\(displayName(profile))")
                } header: {
                    if !current.isEmpty { Text(String(localized: "当前版本 \(current)")) }
                }
            case .updating(let progress):
                Section {
                    Button {} label: { Label(String(localized: "正在更新桌面端 DSH…"), systemImage: "arrow.down.circle") }
                        .disabled(true)
                        .accessibilityIdentifier("updatingDsh_\(displayName(profile))")
                    if let phase = remoteUpdates.state(for: profile.id).updatePhase {
                        Button {} label: { Label(updatePhaseText(phase), systemImage: "clock") }
                            .disabled(true)
                            .accessibilityIdentifier("updatePhase_\(displayName(profile))")
                    }
                } header: {
                    if let target = progress.latest, !target.isEmpty {
                        Text(String(localized: "目标版本 \(target)"))
                    }
                }
            case .failed(let failure):
                Section {
                    if let target = remoteUpdates.state(for: profile.id).updateTarget {
                        Button {
                            requestRemoteUpdate(profile, current: failure.current ?? "", latest: target)
                        } label: {
                            Label(String(localized: "重试更新桌面端 DSH 至 \(target)"), systemImage: "arrow.clockwise")
                        }
                        .accessibilityIdentifier("retryUpdateDsh_\(displayName(profile))")
                    }
                    Button {} label: {
                        Label(String(localized: "更新失败：\(failure.message)"), systemImage: "exclamationmark.triangle")
                    }
                    .disabled(true)
                    .accessibilityIdentifier("updateError_\(displayName(profile))")
                } header: {
                    if let current = failure.current, !current.isEmpty {
                        Text(String(localized: "当前版本 \(current)"))
                    }
                }
            case .unknown, .unsupported, .upToDate:
                EmptyView()
            }
        }
    }

    private func updatePhaseText(_ phase: RemoteDshUpdatePhase) -> String {
        switch phase {
        case .confirming: return String(localized: "正在请求更新…")
        case .waitingForTask: return String(localized: "正在等待其他更新任务完成…")
        case .preparing: return String(localized: "正在准备更新…")
        case .staging: return String(localized: "正在下载安装，旧工作区仍可用")
        case .switching: return String(localized: "正在重启，等待重新连接…")
        case .reconnecting: return String(localized: "连接暂时中断，正在等待重新连接…")
        }
    }

    private func requestRemoteUpdate(_ profile: ConnectionProfile, current: String, latest: String) {
        guard !remoteUpdates.isSubmitting(profile.id) else { return }
        pendingRemoteUpdate = PendingRemoteUpdate(
            profileID: profile.id,
            profileName: profile.privateTitle,
            current: current.isEmpty ? String(localized: "未知版本") : current,
            latest: latest
        )
    }

    private var activeUpdateProfiles: [ConnectionProfile] {
        ordered.filter { remoteUpdates.isSubmitting($0.id) || remoteUpdates.state(for: $0.id).isUpdating }
    }

    private var visibleUpdateNotices: [RemoteDshUpdateNotice] {
        remoteUpdates.orderedNotices.filter { notice in
            repository.profiles.contains { $0.id == notice.profileID }
        }
    }

    /// Persistent update feedback shown on both the connection home and connection details:
    /// active progress first (even before a POST response while submitting), then started /
    /// completed / failed reminders retained by the store until the user dismisses them.
    @ViewBuilder private func remoteUpdateReminders() -> some View {
        let active = activeUpdateProfiles
        let notices = visibleUpdateNotices
        if !active.isEmpty || !notices.isEmpty {
            VStack(spacing: 10) {
                ForEach(active) { profile in
                    updateProgressBanner(profile)
                }
                ForEach(notices) { notice in
                    updateNoticeBanner(notice)
                }
            }
            .accessibilityIdentifier("remoteUpdateReminders")
        }
    }

    private func updateProgressBanner(_ profile: ConnectionProfile) -> some View {
        let state = remoteUpdates.state(for: profile.id)
        let submitting = remoteUpdates.isSubmitting(profile.id)
        let progress = state.updatingProgress
        let target = progress?.latest ?? state.updateTarget
        let phaseText: String
        if submitting && !state.isUpdating {
            phaseText = String(localized: "正在请求更新…")
        } else if let phase = state.updatePhase {
            phaseText = updatePhaseText(phase)
        } else {
            phaseText = String(localized: "正在更新桌面端 DSH…")
        }
        let current = progress?.current ?? state.currentVersion

        return HStack(alignment: .top, spacing: 12) {
            ProgressView()
                .controlSize(.small)
            VStack(alignment: .leading, spacing: 4) {
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Text(displayName(profile))
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(DSHTheme.text)
                        .lineLimit(1)
                    if let target, !target.isEmpty {
                        Text(String(localized: "目标版本 \(target)"))
                            .font(.caption)
                            .foregroundStyle(DSHTheme.secondaryText)
                            .lineLimit(1)
                    }
                }
                Text(phaseText)
                    .font(.footnote)
                    .foregroundStyle(DSHTheme.secondaryText)
                    .fixedSize(horizontal: false, vertical: true)
                if let current, !current.isEmpty {
                    Text(String(localized: "当前版本 \(current)"))
                        .font(.caption2)
                        .foregroundStyle(DSHTheme.secondaryText)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .modifier(DSHCardSurface())
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("updateInProgressBanner_\(displayName(profile))")
    }

    @ViewBuilder private func updateNoticeBanner(_ notice: RemoteDshUpdateNotice) -> some View {
        if let profile = repository.profiles.first(where: { $0.id == notice.profileID }) {
            HStack(alignment: .top, spacing: 10) {
                Image(systemName: updateNoticeSymbol(notice.kind))
                    .foregroundStyle(updateNoticeTint(notice.kind))
                VStack(alignment: .leading, spacing: 4) {
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        Text(displayName(profile))
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(DSHTheme.text)
                            .lineLimit(1)
                        if let version = notice.version, !version.isEmpty, notice.kind != .completed {
                            Text(String(localized: "目标版本 \(version)"))
                                .font(.caption)
                                .foregroundStyle(DSHTheme.secondaryText)
                                .lineLimit(1)
                        }
                    }
                    Text(updateNoticeMessage(notice))
                        .font(.footnote)
                        .foregroundStyle(DSHTheme.secondaryText)
                        .fixedSize(horizontal: false, vertical: true)
                    if notice.kind == .failed,
                       let target = remoteUpdates.state(for: profile.id).updateTarget {
                        Button {
                            requestRemoteUpdate(profile, current: notice.current ?? "", latest: target)
                        } label: {
                            Label(String(localized: "重试"), systemImage: "arrow.clockwise")
                                .font(.footnote.weight(.medium))
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                        .accessibilityIdentifier("retryNoticeUpdate_\(displayName(profile))")
                    }
                }
                Spacer(minLength: 4)
                Button { remoteUpdates.dismissNotice(for: notice.profileID) } label: {
                    Image(systemName: "xmark")
                        .font(.caption.weight(.semibold))
                        .frame(width: 32, height: 32)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(String(localized: "关闭提示"))
                .accessibilityIdentifier(notice.kind == .completed ? "dismissUpdateNotice" : "dismissUpdateNotice_\(displayName(profile))")
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .modifier(DSHCardSurface())
            .accessibilityIdentifier(updateNoticeIdentifier(notice.kind, profileName: displayName(profile)))
        }
    }

    private func updateNoticeMessage(_ notice: RemoteDshUpdateNotice) -> String {
        switch notice.kind {
        case .started:
            let version = (notice.version?.isEmpty == false ? notice.version : nil) ?? String(localized: "最新版本")
            return String(localized: "已开始更新桌面端 DSH（目标版本 \(version)）。")
        case .completed:
            return String(localized: "桌面端 DSH 已更新到 \(notice.version ?? "")。重新打开工作区即可使用新版本。")
        case .failed:
            let message = (notice.message?.isEmpty == false ? notice.message : nil) ?? String(localized: "更新失败，请重试。")
            return String(localized: "更新失败：\(message)")
        }
    }

    private func updateNoticeSymbol(_ kind: RemoteDshUpdateNoticeKind) -> String {
        switch kind {
        case .started: return "arrow.down.circle.fill"
        case .completed: return "checkmark.circle.fill"
        case .failed: return "exclamationmark.triangle.fill"
        }
    }

    private func updateNoticeTint(_ kind: RemoteDshUpdateNoticeKind) -> Color {
        switch kind {
        case .started: return .blue
        case .completed: return .green
        case .failed: return .orange
        }
    }

    private func updateNoticeIdentifier(_ kind: RemoteDshUpdateNoticeKind, profileName: String) -> String {
        switch kind {
        case .started: return "updateStartedBanner_\(profileName)"
        case .completed: return "updateCompletedBanner"
        case .failed: return "updateFailedBanner_\(profileName)"
        }
    }

    private func actionMenu(_ profile: ConnectionProfile, context: String, inlineEdit: Bool) -> some View {
        let showsDot = remoteUpdates.showsUpdateDot(for: profile.id)
        let accessibleLabel = showsDot
            ? String(localized: "\(String(describing: displayName(profile))) 的更多操作，有可用更新")
            : String(localized: "\(String(describing: displayName(profile))) 的更多操作")
        return Menu {
            menuItems(profile, inlineEdit: inlineEdit)
        } label: {
            Image(systemName: "ellipsis").frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .overlay(alignment: .topTrailing) {
            if showsDot {
                Circle()
                    .fill(Color.blue)
                    .frame(width: 8, height: 8)
                    .padding(.top, 10)
                    .padding(.trailing, 10)
                    .allowsHitTesting(false)
                    .accessibilityIdentifier("updateBadge_\(displayName(profile))")
                    .accessibilityLabel(String(localized: "有可用更新"))
            }
        }
        .accessibilityLabel(accessibleLabel)
        .accessibilityIdentifier("menu\(context)_\(displayName(profile))")
    }

    private func isDefault(_ profile: ConnectionProfile) -> Bool { repository.vault.defaultProfileID == profile.id }
    private func defaultBadge(_ profile: ConnectionProfile) -> some View {
        Text(String(localized: "默认")).font(.caption).foregroundStyle(DSHTheme.accent)
            .padding(.horizontal, 6).padding(.vertical, 2)
            .background(DSHTheme.accentSoft, in: RoundedRectangle(cornerRadius: 5))
            .accessibilityIdentifier("isDefault_\(displayName(profile))")
    }
    private func safeAddress(_ raw: String) -> String {
        guard var parts = URLComponents(string: raw), parts.scheme != nil, parts.host != nil else { return String(localized: "地址无效，请编辑连接") }
        parts.user = nil; parts.password = nil; parts.query = nil; parts.fragment = nil
        return parts.string ?? String(localized: "地址无效，请编辑连接")
    }
}

/// 把内容限制在 `workspace.bounds` 里，用于折痕分区与系统遮挡；
/// 常规全屏窗口必须保持恒等，否则导航大标题失去滚动锚点。
private struct WorkspaceBoundsClamp: ViewModifier {
    let bounds: CGRect
    let enabled: Bool

    func body(content: Content) -> some View {
        if enabled {
            content
                .frame(width: bounds.width > 0 ? bounds.width : nil,
                       height: bounds.height > 0 ? bounds.height : nil,
                       alignment: .top)
                .clipped()
                .offset(x: bounds.minX, y: bounds.minY)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        } else {
            content
        }
    }
}
