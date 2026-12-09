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

    @State private var repository = ProfileRepository.shared
    @SceneStorage("connections.selectedProfileID") private var selectedID: String?
    @State private var pendingClear: ConnectionProfile?
    @AppStorage("appearance.reduceMotion") private var appReduceMotion = false
    @State private var pendingDelete: ConnectionProfile?
    @State private var errorText: String?
    @State private var scanNotice: String?
    private struct ScanRequest: Identifiable { let id = UUID() }
    @State private var quickScan: ScanRequest?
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

    private var ordered: [ConnectionProfile] { repository.vault.orderedProfiles }
    private var filtered: [ConnectionProfile] {
        guard !search.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return ordered }
        return ordered.filter { $0.name.localizedCaseInsensitiveContains(search) || safeAddress($0.baseUrl).localizedCaseInsensitiveContains(search) }
    }
    private var selected: ConnectionProfile? { repository.profiles.first { $0.id == selectedID } }

    private var isAccessibilityText: Bool { dynamicTypeSize.isAccessibilitySize }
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
                homeContent.navigationTitle(String(localized: "连接"))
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
        .onAppear { reconcileSelection() }
        .onChange(of: repository.profiles.map(\.id)) { _, _ in reconcileSelection() }
        .alert(pendingDelete.map { String(localized: "删除“\(String(describing: $0.name))”？") } ?? String(localized: "删除连接？"), isPresented: Binding(get: { pendingDelete != nil }, set: { if !$0 { pendingDelete = nil } })) {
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
                } else if split {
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
            .navigationBarTitleDisplayMode(
                (isPad && usableWidth < ConnectionsHomeLayout.minimumSplitWidth) || usableHeight < 470 ? .inline : .large
            )
            .toolbar {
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
                if repository.profiles.count >= 8 {
                    TextField(String(localized: "搜索连接"), text: $search).textFieldStyle(.roundedBorder)
                        .accessibilityIdentifier("connectionSearch")
                }
                if let profile = filtered.first(where: { isDefault($0) }) {
                    VStack(alignment: .leading, spacing: 9) {
                        DSHSectionTitle(String(localized: "默认连接"))
                            .accessibilityIdentifier("isDefault_\(profile.name)")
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

    private func connectionRow(_ profile: ConnectionProfile) -> some View {
        HStack(spacing: 0) {
            Button { onSelect(profile) } label: {
                HStack(spacing: 12) {
                    DSHAppTile()
                    VStack(alignment: .leading, spacing: 4) {
                        HStack(spacing: 4) {
                            Text(profile.name).font(.body.weight(.medium)).foregroundStyle(DSHTheme.text)
                                .lineLimit(1)
                                .truncationMode(.tail)
                            if profile.isFavorite {
                                Image(systemName: "heart.fill").font(.caption2).foregroundStyle(DSHTheme.accent)
                                    .fixedSize()
                                    .layoutPriority(1)
                                    .accessibilityLabel(String(localized: "已收藏"))
                            }
                        }
                        Text(safeAddress(profile.baseUrl))
                            .font(.footnote).foregroundStyle(DSHTheme.secondaryText)
                            .lineLimit(isAccessibilityText ? 5 : 1).truncationMode(.middle)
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
            .accessibilityIdentifier("open_\(profile.name)")
            .accessibilityLabel(String(localized: "\(String(describing: profile.name))，\(String(describing: isDefault(profile) ? String(localized: "默认连接，") : ""))\(String(describing: safeAddress(profile.baseUrl)))，打开"))
            actionMenu(profile, context: "Row", inlineEdit: false)
                .foregroundStyle(DSHTheme.secondaryText)
        }
        .padding(.leading, 13)
        .padding(.trailing, 5)
        .padding(.vertical, 12)
    }

    private var sidebarPanel: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(String(localized: "已保存连接"))
                .font(.headline)
                .padding(.horizontal, 20)
                .padding(.top, 18)
                .padding(.bottom, 10)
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
                        Text(profile.name)
                            .font(.headline)
                            .foregroundStyle(DSHTheme.text)
                            .lineLimit(1)
                            .truncationMode(.tail)
                        if isDefault(profile) {
                            Text(String(localized: "· 默认")).font(.subheadline).foregroundStyle(DSHTheme.secondaryText)
                                .fixedSize()
                                .accessibilityIdentifier("isDefault_\(profile.name)")
                        }
                    }
                    Text(displayHost(profile.baseUrl))
                        .font(.footnote)
                        .foregroundStyle(DSHTheme.secondaryText)
                        .lineLimit(isAccessibilityText ? 2 : 1)
                        .truncationMode(.tail)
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
                VStack(spacing: 16) {
                    DSHAppTile(size: 68)
                    VStack(spacing: 6) {
                        Text(profile.name).font(.title2.weight(.semibold))
                        HStack(spacing: 6) {
                            Text(displayHost(profile.baseUrl))
                                .font(.footnote).foregroundStyle(DSHTheme.secondaryText)
                            if isDefault(profile) { defaultBadge(profile) }
                        }
                    }
                    Button { onSelect(profile) } label: {
                        Label(String(localized: "打开工作区"), systemImage: "arrow.up.right")
                            .frame(maxWidth: .infinity)
                    }
                    .modifier(DSHPrimaryActionStyle())
                    .accessibilityIdentifier("detailOpen_\(profile.name)")
                }
                .frame(maxWidth: .infinity).padding(20)
                .modifier(DSHCardSurface())

                VStack(alignment: .leading, spacing: 9) {
                    DSHSectionTitle(String(localized: "连接信息"))
                    VStack(spacing: 0) {
                        LabeledContent(String(localized: "服务器地址")) {
                            Text(safeAddress(profile.baseUrl)).textSelection(.enabled)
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
                                      identifier: "default_\(profile.name)") { toggleDefault(profile) }
                        Divider()
                        managementRow(profile.isFavorite ? String(localized: "取消收藏") : String(localized: "收藏"), symbol: profile.isFavorite ? "heart.fill" : "heart",
                                      identifier: "favorite_\(profile.name)") { toggleFavorite(profile) }
                        Divider()
                        managementRow(String(localized: "清除登录状态"), symbol: "eraser", identifier: "clearSession_\(profile.name)") { pendingClear = profile }
                        Divider()
                        managementRow(String(localized: "复制地址"), symbol: "doc.on.doc", identifier: "copyDetail_\(profile.name)") {
                            copyAddress(profile)
                        }
                        Divider()
                        managementRow(String(localized: "删除连接"), symbol: "trash", identifier: "delete_\(profile.name)", destructive: true) {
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
        Button { onDetails(profile) } label: { Label(String(localized: "连接详情"), systemImage: "info.circle") }
            .accessibilityIdentifier("details_\(profile.name)")
        Button { onSelect(profile) } label: { Label(String(localized: "打开"), systemImage: "arrow.up.right.square") }
        Button { startEdit(profile, inline: inlineEdit) } label: { Label(String(localized: "编辑 / 重新绑定"), systemImage: "pencil") }
            .accessibilityIdentifier("edit_\(profile.name)")
        if !isDefault(profile) {
            Button { toggleDefault(profile) } label: { Label(String(localized: "设为默认"), systemImage: "star") }
            .accessibilityIdentifier("default_\(profile.name)")
        } else {
            Button { toggleDefault(profile) } label: { Label(String(localized: "取消默认"), systemImage: "star.slash") }
                .accessibilityIdentifier("default_\(profile.name)")
        }
        Button { toggleFavorite(profile) } label: { Label(profile.isFavorite ? String(localized: "取消收藏") : String(localized: "收藏"), systemImage: "heart") }
            .accessibilityIdentifier("favorite_\(profile.name)")
        Button { pendingClear = profile } label: { Label(String(localized: "清除登录状态"), systemImage: "eraser") }
            .accessibilityIdentifier("clearSession_\(profile.name)")
        Button { copyAddress(profile) } label: { Label(String(localized: "复制地址"), systemImage: "doc.on.doc") }
        Divider()
        Button(role: .destructive) { pendingDelete = profile } label: { Label(String(localized: "删除连接"), systemImage: "trash") }
            .accessibilityIdentifier("delete_\(profile.name)")
    }

    private func actionMenu(_ profile: ConnectionProfile, context: String, inlineEdit: Bool) -> some View {
        Menu {
            menuItems(profile, inlineEdit: inlineEdit)
        } label: {
            Image(systemName: "ellipsis").frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .accessibilityLabel(String(localized: "\(String(describing: profile.name)) 的更多操作"))
        .accessibilityIdentifier("menu\(context)_\(profile.name)")
    }

    private func isDefault(_ profile: ConnectionProfile) -> Bool { repository.vault.defaultProfileID == profile.id }
    private func defaultBadge(_ profile: ConnectionProfile) -> some View {
        Text(String(localized: "默认")).font(.caption).foregroundStyle(DSHTheme.accent)
            .padding(.horizontal, 6).padding(.vertical, 2)
            .background(DSHTheme.accentSoft, in: RoundedRectangle(cornerRadius: 5))
            .accessibilityIdentifier("isDefault_\(profile.name)")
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
