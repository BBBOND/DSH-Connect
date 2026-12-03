import SwiftUI
import UIKit

/// Connection home only selects and presents profiles; opening remains owned by RootView.
struct ProfileListView: View {
    var onSelect: (ConnectionProfile) -> Void
    var onChanged: (String) -> Void = { _ in }
    var onEdit: (ConnectionProfile) -> Void = { _ in }
    var onAdd: () -> Void = {}
    var onSaved: (ConnectionProfile) -> Void = { _ in }

    @State private var repository = ProfileRepository.shared
    @SceneStorage("connections.selectedProfileID") private var selectedID: String?
    @State private var pendingDelete: ConnectionProfile?
    @State private var errorText: String?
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

    private var ordered: [ConnectionProfile] {
        let all = repository.profiles
        guard let id = repository.vault.defaultProfileID,
              let first = all.first(where: { $0.id == id }) else { return all }
        return [first] + all.filter { $0.id != id }
    }
    private var filtered: [ConnectionProfile] {
        guard !search.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return ordered }
        return ordered.filter { $0.name.localizedCaseInsensitiveContains(search) || safeAddress($0.baseUrl).localizedCaseInsensitiveContains(search) }
    }
    private var selected: ConnectionProfile? { repository.profiles.first { $0.id == selectedID } }

    private var isAccessibilityText: Bool { dynamicTypeSize.isAccessibilitySize }
    private var motion: Animation? { reduceMotion ? nil : .easeInOut(duration: 0.22) }
    private var workspaceTransition: AnyTransition {
        reduceMotion ? .opacity : .opacity.combined(with: .move(edge: .trailing))
    }

    var body: some View {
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
            let inlineEditing = workspace.allowsInlineEditing && innerScreen
            let compactEditing = !split && (editingID != nil || creatingInline)
            Group {
                if repository.profiles.isEmpty && !creatingInline {
                    ContentUnavailableView {
                        Label("还没有连接", systemImage: "terminal")
                    } description: {
                        Text("添加一个 DSH Web 地址，即可访问你的远程工作空间")
                    } actions: {
                        Button("添加连接") {
                            if inlineEditing { withAnimation(motion) { performDraftAction(.create) } }
                            else { onAdd() }
                        }
                            .buttonStyle(.borderedProminent)
                            .accessibilityIdentifier("emptyAddProfile")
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
                                    ContentUnavailableView("选择连接", systemImage: "rectangle.split.2x1")
                                }
                            } else if let selected {
                                detailPanel(selected, allowInline: false)
                                    .transition(workspaceTransition)
                            } else {
                                ContentUnavailableView("选择连接", systemImage: "rectangle.split.2x1")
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
                    list(split: false)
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
            .background(Color(uiColor: .systemGroupedBackground))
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
                            .accessibilityLabel("添加连接")
                            #if DEBUG
                            .accessibilityValue("inline")
                            #endif
                    } else {
                        Button(action: onAdd) { Image(systemName: "plus") }
                            .disabled(compactEditing)
                            .accessibilityIdentifier("addProfile")
                            .accessibilityLabel("添加连接")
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
                    .accessibilityLabel("设置")
                }
            }
        }
        .background(DuoHingeReader(experience: $duoExperience))
        .confirmationDialog("有未保存的修改", isPresented: Binding(
            get: { pendingDraftAction != nil },
            set: { if !$0 { pendingDraftAction = nil } }
        ), titleVisibility: .visible, presenting: pendingDraftAction) { action in
            Button(action.discardLabel, role: .destructive) {
                withAnimation(motion) { performDraftAction(action) }
            }
            Button("继续编辑") { pendingDraftAction = nil }
        } message: { action in
            Text(action.message)
        }
        .navigationTitle("连接")
        .onAppear { reconcileSelection() }
        .onChange(of: repository.profiles.map(\.id)) { _, _ in reconcileSelection() }
        .alert(pendingDelete.map { "删除“\($0.name)”？" } ?? "删除连接？", isPresented: Binding(get: { pendingDelete != nil }, set: { if !$0 { pendingDelete = nil } })) {
            Button("取消", role: .cancel) { pendingDelete = nil }
            Button("删除连接", role: .destructive) {
                guard let p = pendingDelete else { return }
                do {
                    try withAnimation(motion) {
                        try repository.remove(p.id)
                        onChanged(p.id)
                        reconcileSelection()
                    }
                }
                catch { errorText = "删除失败，连接和凭据均已保留。" }
                pendingDelete = nil
            }
        } message: {
            Text("这只会删除此设备保存的连接配置，不会删除远程 DSH 服务。你可以稍后重新添加。")
        }
        .alert("操作未完成", isPresented: Binding(get: { errorText != nil }, set: { if !$0 { errorText = nil } })) {
            Button("确定", role: .cancel) { errorText = nil }
        } message: { Text(errorText ?? "") }
    }

    private enum PendingDraftAction {
        case select(String)
        case create
        case cancel

        var discardLabel: String {
            switch self {
            case .select: return "放弃修改并切换"
            case .create: return "放弃修改并新增"
            case .cancel: return "放弃修改"
            }
        }
        var message: String {
            switch self {
            case .select: return "当前连接有未保存的修改，切换后会丢失。"
            case .create: return "新增会清空当前未保存的修改。"
            case .cancel: return "取消后，这次输入的地址、令牌和名称不会保存。"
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

    private func list(split: Bool) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 12) {
                if repository.profiles.count >= 8 {
                    TextField("搜索连接", text: $search)
                        .textFieldStyle(.roundedBorder)
                        .accessibilityIdentifier("connectionSearch")
                }
                ForEach(filtered) { profile in
                    if split { sidebarRow(profile) }
                    else { connectionCard(profile) }
                }
                if filtered.isEmpty { Text("没有匹配的连接").foregroundStyle(.secondary) }
            }
            .padding(.horizontal, split ? 0 : 20)
            .padding(.vertical, 16)
            // 竖向 ScrollView 不给横向约束时，LazyVStack 会先按内容理想宽度布局，
            // 分屏/旋转刚进入的那一帧卡片会收窄并被 .leading 推到左侧，右侧留白。
            // 显式占满可用宽度，让每张卡片稳定获得父容器宽度。
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .frame(maxWidth: .infinity, alignment: .top)
    }

    private func connectionCard(_ profile: ConnectionProfile) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top, spacing: 12) {
                Button { onSelect(profile) } label: {
                    HStack(alignment: .center, spacing: 12) {
                        brand(size: 40)
                        VStack(alignment: .leading, spacing: 5) {
                            HStack {
                                Text(profile.name).font(.headline).foregroundStyle(.primary)
                                if isDefault(profile) { defaultBadge(profile) }
                            }
                            Text(safeAddress(profile.baseUrl))
                                .font(.footnote).foregroundStyle(.secondary)
                                .lineLimit(isAccessibilityText ? 5 : 1)
                                .truncationMode(isAccessibilityText ? .tail : .middle)
                                .fixedSize(horizontal: false, vertical: true)
                            if profile.status == .invalid { Text("需要重新登录").font(.caption).foregroundStyle(.orange) }
                        }
                        Spacer(minLength: 0)
                    }
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("open_\(profile.name)")
                .accessibilityLabel("\(profile.name)，\(isDefault(profile) ? "默认连接，" : "")\(safeAddress(profile.baseUrl))，打开")
                actionMenu(profile, context: "Row", inlineEdit: false)
            }
            if isDefault(profile) {
                Button("打开") { onSelect(profile) }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("openButton_\(profile.id)")
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color(uiColor: .secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 18))
    }

    private var sidebarPanel: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text("已保存连接")
                .font(.headline)
                .padding(.horizontal, 20)
                .padding(.top, 18)
                .padding(.bottom, 10)
            ScrollView {
                LazyVStack(spacing: 8) {
                    if repository.profiles.isEmpty {
                        Text("还没有连接，填写右侧表单添加第一个连接。")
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
        .background(Color(uiColor: .secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 22))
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
                Image(systemName: "chevron.right")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(DSHTheme.accent)
                    .frame(width: 30, height: 30)
                    .background(DSHTheme.accent.opacity(0.1), in: Circle())
                VStack(alignment: .leading, spacing: 5) {
                    HStack(spacing: 4) {
                        Text(profile.name)
                            .font(.headline)
                            .foregroundStyle(.primary)
                            .lineLimit(isAccessibilityText ? 2 : 1)
                        if isDefault(profile) {
                            Text("· 默认").font(.subheadline).foregroundStyle(DSHTheme.secondaryText)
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
                Spacer(minLength: 0)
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

    private func detailPanel(_ profile: ConnectionProfile, allowInline: Bool) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                VStack(alignment: .leading, spacing: 14) {
                HStack(alignment: .top, spacing: 12) {
                    brand(size: 48)
                    VStack(alignment: .leading, spacing: 4) {
                        HStack(spacing: 6) {
                            Text(profile.name)
                                .font(.system(size: 26, weight: .semibold))
                                .lineLimit(isAccessibilityText ? 2 : 1)
                            if isDefault(profile) { chip("默认") }
                        }
                        Text(schemeLabel(profile.baseUrl))
                            .font(.footnote)
                            .foregroundStyle(DSHTheme.secondaryText)
                    }
                    Spacer(minLength: 0)
                    if allowInline {
                        Button { copyAddress(profile) } label: {
                            Image(systemName: "doc.on.doc")
                                .font(.body)
                                .frame(minWidth: 44, minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .foregroundStyle(DSHTheme.secondaryText)
                        .accessibilityLabel("复制地址")
                        .accessibilityIdentifier("copyDetail_\(profile.name)")
                    } else {
                        actionMenu(profile, context: "Detail", inlineEdit: false)
                    }
                }
                Text(safeAddress(profile.baseUrl))
                    .font(.body)
                    .foregroundStyle(DSHTheme.accent)
                    .textSelection(.enabled)
                    .lineLimit(isAccessibilityText ? 4 : 2)
                    .frame(maxWidth: .infinity, alignment: .leading)
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 10) { detailButtons(profile, allowInline: allowInline) }
                    VStack(alignment: .leading, spacing: 10) { detailButtons(profile, allowInline: allowInline) }
                }
                if allowInline {
                    Divider().padding(.top, 8)
                }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if allowInline {
                    Text("连接管理").font(.headline)
                    Button { toggleDefault(profile) } label: {
                        Label(isDefault(profile) ? "取消默认" : "设为默认", systemImage: isDefault(profile) ? "star.slash" : "star")
                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("default_\(profile.name)")
                    Button(role: .destructive) { pendingDelete = profile } label: {
                        Label("删除连接", systemImage: "trash")
                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(.red)
                    .accessibilityIdentifier("delete_\(profile.name)")
                }
                if profile.status == .invalid {
                    Label("需要重新登录", systemImage: "exclamationmark.circle")
                        .font(.footnote)
                        .foregroundStyle(.orange)
                }
                Text("首次连接可能需要在 DSH Web 中完成登录")
                    .font(.footnote)
                    .foregroundStyle(DSHTheme.secondaryText)
                    .padding(.top, 4)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(24)
        }
        .frame(maxHeight: .infinity)
        .background(Color(uiColor: .secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 22))
    }

    @ViewBuilder private func detailButtons(_ profile: ConnectionProfile, allowInline: Bool) -> some View {
        Button("打开连接") { onSelect(profile) }
            .buttonStyle(.borderedProminent)
            .tint(DSHTheme.accent)
            .frame(minHeight: 48)
            .accessibilityIdentifier("detailOpen_\(profile.name)")
        Button(allowInline ? "编辑连接" : "编辑") { startEdit(profile, inline: allowInline) }
            .buttonStyle(.bordered)
            .frame(minHeight: 48)
            .accessibilityIdentifier("detailEdit_\(profile.id)")
    }

    private func toggleDefault(_ profile: ConnectionProfile) {
        do { try repository.setDefault(isDefault(profile) ? nil : profile.id) }
        catch { errorText = "保存默认设置失败，原设置未改变。" }
    }

    private func copyAddress(_ profile: ConnectionProfile) {
        UIPasteboard.general.string = safeAddress(profile.baseUrl)
    }

    private func chip(_ text: String) -> some View {
        Text(text)
            .font(.footnote)
            .foregroundStyle(text == "默认" ? DSHTheme.accent : DSHTheme.secondaryText)
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            .background(
                (text == "默认" ? DSHTheme.accent.opacity(0.12) : Color(uiColor: .tertiarySystemFill)),
                in: Capsule()
            )
    }

    private func schemeLabel(_ raw: String) -> String {
        URLComponents(string: raw)?.scheme?.uppercased() ?? "未知"
    }

    private func displayHost(_ raw: String) -> String {
        guard let components = URLComponents(string: raw), let host = components.host else { return "地址无效" }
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
        .background(Color(uiColor: .secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 20))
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
                                           networkMode: profile.networkMode)
                draftDirty = false
                editingID = profile.id
            }
        } else {
            onEdit(profile)
        }
    }

    @ViewBuilder private func menuItems(_ profile: ConnectionProfile, inlineEdit: Bool) -> some View {
        Button { onSelect(profile) } label: { Label("打开", systemImage: "arrow.up.right.square") }
        Button { startEdit(profile, inline: inlineEdit) } label: { Label("编辑 / 重新绑定", systemImage: "pencil") }
            .accessibilityIdentifier("edit_\(profile.name)")
        if !isDefault(profile) {
            Button { toggleDefault(profile) } label: { Label("设为默认", systemImage: "star") }
            .accessibilityIdentifier("default_\(profile.name)")
        } else {
            Button { toggleDefault(profile) } label: { Label("取消默认", systemImage: "star.slash") }
                .accessibilityIdentifier("default_\(profile.name)")
        }
        Button { copyAddress(profile) } label: { Label("复制地址", systemImage: "doc.on.doc") }
        Divider()
        Button(role: .destructive) { pendingDelete = profile } label: { Label("删除连接", systemImage: "trash") }
            .accessibilityIdentifier("delete_\(profile.name)")
    }

    private func actionMenu(_ profile: ConnectionProfile, context: String, inlineEdit: Bool) -> some View {
        Menu {
            menuItems(profile, inlineEdit: inlineEdit)
        } label: {
            Image(systemName: "ellipsis").frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .accessibilityLabel("\(profile.name) 的更多操作")
        .accessibilityIdentifier("menu\(context)_\(profile.name)")
    }

    private func isDefault(_ profile: ConnectionProfile) -> Bool { repository.vault.defaultProfileID == profile.id }
    private func defaultBadge(_ profile: ConnectionProfile) -> some View {
        Text("默认").font(.caption).foregroundStyle(Color.accentColor)
            .accessibilityIdentifier("isDefault_\(profile.name)")
    }
    private func brand(size: CGFloat) -> some View {
        Image("DSHLogo").resizable().scaledToFit().frame(width: size, height: size).accessibilityHidden(true)
    }
    private func safeAddress(_ raw: String) -> String {
        guard var parts = URLComponents(string: raw), parts.scheme != nil, parts.host != nil else { return "地址无效，请编辑连接" }
        parts.user = nil; parts.password = nil; parts.query = nil; parts.fragment = nil
        return parts.string ?? "地址无效，请编辑连接"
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
