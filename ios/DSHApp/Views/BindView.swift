import AVFoundation
import SwiftUI
import VisionKit

/// v1.1 布局模式。判定只依赖当前可用窗口尺寸，不依赖机型或外屏/内屏布尔值。
enum BindingLayoutMode: Equatable {
    case compactPortrait
    case compactShort
    case expandedTwoColumn
}

/// 系统铰链状态的 UI 层映射（iOS 27.1+）。不按机型或屏幕名判断。
enum HingePosture: Equatable {
    case unavailable
    case unknown
    case closed
    case partiallyOpen
    case fullyOpen
}

/// 铰链状态和当前表单容器坐标系中的系统 division 区域。
struct HingeUpdate: Equatable {
    var posture: HingePosture = .unavailable
    var divisionFrame: CGRect?
}

/// 从 GeometryProxy 读到的可用窗口信息。Safe Area 由外部统一扣除。
struct BindingLayoutSize: Equatable {
    var width: CGFloat = 0
    var height: CGFloat = 0
    var leading: CGFloat = 0
    var trailing: CGFloat = 0
    var top: CGFloat = 0
    var bottom: CGFloat = 0

    var availableWidth: CGFloat { max(0, width - leading - trailing) }
    var availableHeight: CGFloat { max(0, height - top - bottom) }
}

/// 读取铰链状态与系统 division region 的真实分界线。
/// 非折叠设备 / 低版本保持 unavailable，布局按原三模式处理。
private struct HingeProbe: UIViewRepresentable {
    @Binding var hinge: HingeUpdate

    private final class ProbeView: UIView {
        var onLayout: (() -> Void)?
        override func layoutSubviews() {
            super.layoutSubviews()
            onLayout?()
        }
    }

    final class Coordinator {
        var interaction: Any?
        var current: HingeUpdate = HingeUpdate()
        var onUpdate: (HingeUpdate) -> Void

        init(onUpdate: @escaping (HingeUpdate) -> Void) { self.onUpdate = onUpdate }

        func publishDivision(from view: UIView) {
#if compiler(>=6.4)
            // 分界线查询需要 iOS 27.1 SDK（Xcode 27.2 / Swift 6.4）；更早的工具链
            // 保持 divisionFrame 为 nil，表单按宽度/高度决策单栏或双栏。
            guard #available(iOS 27.1, *) else { return }
            let regions = view.reservedRegions(kind: .division)
            let active = regions.first { $0.isActive }
            var next = current
            next.divisionFrame = active?.frame
            if next != current {
                current = next
                onUpdate(next)
            }
#endif
        }
    }

    func makeCoordinator() -> Coordinator {
        Coordinator { [binding = $hinge] update in binding.wrappedValue = update }
    }

    func makeUIView(context: Context) -> UIView {
        let view = ProbeView()
        view.isUserInteractionEnabled = false
        view.onLayout = { [weak coordinator = context.coordinator, weak view] in
            guard let coordinator, let view else { return }
            coordinator.publishDivision(from: view)
        }

#if compiler(>=6.4)
        if #available(iOS 27.1, *) {
            let interaction = UIHingeInteraction { [weak coordinator = context.coordinator, weak view] _, update in
                guard let coordinator else { return }
                guard let hinge = update.hinge else {
                    let next = HingeUpdate(posture: .unavailable, divisionFrame: nil)
                    coordinator.current = next
                    coordinator.onUpdate(next)
                    return
                }
                let posture: HingePosture
                switch hinge.status {
                case .closed: posture = .closed
                case .partiallyOpen: posture = .partiallyOpen
                case .fullyOpen: posture = .fullyOpen
                case .unknown: posture = .unknown
                @unknown default: posture = .unknown
                }
                let frame = view?.reservedRegions(kind: .division).first(where: { $0.isActive })?.frame
                let next = HingeUpdate(posture: posture, divisionFrame: frame)
                if next != coordinator.current {
                    coordinator.current = next
                    coordinator.onUpdate(next)
                }
            }
            context.coordinator.interaction = interaction
            view.addInteraction(interaction)
        }
#endif
        return view
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        context.coordinator.onUpdate = { [binding = $hinge] update in binding.wrappedValue = update }
    }
}

private struct BindNavigationChrome: ViewModifier {
    let title: String?
    let isDirty: Bool
    let dismiss: () -> Void
    @State private var confirmDiscard = false

    func body(content: Content) -> some View {
        if let title {
            content.navigationTitle(title).navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    if isDirty {
                        ToolbarItem(placement: .topBarLeading) {
                            Button(action: { confirmDiscard = true }) {
                                Image(systemName: "chevron.backward")
                                    .frame(minWidth: 44, minHeight: 44)
                                    .contentShape(Rectangle())
                            }
                            .accessibilityIdentifier("BackButton")
                            .accessibilityLabel(String(localized: "返回"))
                        }
                    }
                }
                // Preserve the system back button and swipe gesture until a draft is dirty.
                // A dirty draft uses an explicit back button so it cannot be discarded silently.
                .navigationBarBackButtonHidden(isDirty)
                .confirmationDialog(String(localized: "放弃未保存的修改？"), isPresented: $confirmDiscard, titleVisibility: .visible) {
                    Button(String(localized: "放弃修改"), role: .destructive) { dismiss() }
                    Button(String(localized: "继续编辑")) {}
                } message: {
                    Text(String(localized: "返回后，这次输入的地址、令牌和名称不会保存。"))
                }
        } else {
            content
        }
    }
}

private struct BindingLayoutKey: PreferenceKey {
    static var defaultValue = BindingLayoutSize()
    static func reduce(value: inout BindingLayoutSize, nextValue: () -> BindingLayoutSize) {
        value = nextValue()
    }
}

struct BindDraft: Equatable {
    var url: String
    var token: String
    var name: String
    var makeDefault: Bool
    // These flags are transient UI state, never persisted in the connection vault.
    var tokenEdited = false
    var tokenCleared = false
    var advancedExpanded = false
    var networkMode: ConnectionMode = .direct
    var favorite = false
    var desktopSite = false
    var openExternal = true
    var allowPrivateHTTP = false

    func hasSameContent(as other: BindDraft) -> Bool {
        url == other.url && token == other.token && name == other.name &&
        makeDefault == other.makeDefault && tokenCleared == other.tokenCleared && networkMode == other.networkMode &&
        favorite == other.favorite && desktopSite == other.desktopSite &&
        openExternal == other.openExternal && allowPrivateHTTP == other.allowPrivateHTTP
    }
}

struct BindView: View {
    let profileId: String?
    var importedURL: String? = nil
    /// 宽屏主从分栏时嵌在右侧详情区：不再改导航标题、不重复品牌区，并提供取消返回。
    var embedded: Bool = false
    var onCancel: (() -> Void)? = nil
    var onSaved: (ConnectionProfile) -> Void = { _ in }
    /// 内屏→外屏→内屏时由左栏保存的草稿；仅内嵌编辑使用。
    var initialDraft: BindDraft? = nil
    var onDraftChange: ((BindDraft) -> Void)? = nil
    /// 整页编辑的返回：由导航栈弹出当前页；内嵌模式由 onCancel 负责。
    var onDiscard: (() -> Void)? = nil
    /// A pending validation cannot commit after its editor/navigation context was abandoned.
    var canCommit: () -> Bool = { true }
    @State private var repository = ProfileRepository.shared

    // 既有数据入口（逻辑未改动）
    @State private var urlText = ""
    @State private var tokenText = ""
    @State private var nameText = ""
    @State private var makeDefault = false
    @State private var networkMode: ConnectionMode = .direct
    @State private var loaded = false
    @State private var initialSnapshot: BindDraft?
    @State private var validating = false
    @State private var validationTask: Task<Void, Never>?
    @State private var saveAttemptID: UUID?
    @State private var failureText: String?
    @State private var failureCanForce = false
        @State private var tlsResult: ValidationResult?
    @State private var favorite = false
    @State private var desktopSite = false
    @State private var openExternal = true
    @State private var allowPrivateHTTP = false
    @AppStorage("appearance.reduceMotion") private var appReduceMotion = false

    // 纯 UI 状态
    @State private var tokenVisible = false
    @State private var tokenEdited = false
    @State private var tokenCleared = false
    @State private var clipboardNotice: String?
    @State private var showScanner = false
    @State private var layoutSize = BindingLayoutSize()
    /// 键盘出现时锁定当前布局，避免输入过程中左右栏来回切换。
    @State private var lockedMode: BindingLayoutMode?
    @State private var hingeInfo = HingeUpdate()
    @FocusState private var focus: Field?
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    private enum Field { case url, token, name }

    private var currentDraft: BindDraft {
        BindDraft(url: urlText, token: tokenText, name: nameText, makeDefault: makeDefault,
                  tokenEdited: tokenEdited, tokenCleared: tokenCleared,
                  networkMode: networkMode, favorite: favorite, desktopSite: desktopSite,
                  openExternal: openExternal, allowPrivateHTTP: allowPrivateHTTP)
    }

    private var isDirty: Bool {
        guard let initialSnapshot else { return false }
        return !currentDraft.hasSameContent(as: initialSnapshot)
    }

    private func resetValidation() {
        failureText = nil
        failureCanForce = false
        tlsResult = nil
    }

    private var urlInput: Binding<String> {
        Binding(get: { urlText }, set: { value in
            urlText = value
            resetValidation()
        })
    }

    private var tokenInput: Binding<String> {
        Binding(get: { tokenText }, set: { value in
            tokenText = value
            tokenEdited = true
            if !value.isEmpty { tokenCleared = false }
            resetValidation()
        })
    }

    private var editing: ConnectionProfile? { repository.profiles.first { $0.id == profileId } }
    private var isEditing: Bool { profileId != nil }

    private func publishDraft() {
        guard loaded else { return }
        onDraftChange?(currentDraft)
    }

    // MARK: - v1.1 布局判定

    private var mode: BindingLayoutMode {
        // 内嵌在宽屏详情区时固定紧凑表单，避免键盘改变容器高度导致结构重排。
        if embedded { return .compactPortrait }
        return Self.resolveMode(layoutSize, hinge: hingeInfo.posture, focused: focus != nil, locked: lockedMode)
    }

    /// Half-folded standalone forms stay single-column, even while focused or in Split View.
    /// Hinge-aware list/detail layout is handled by the connection home, never by a logo column.
    static func resolveMode(_ size: BindingLayoutSize,
                            hinge: HingePosture,
                            focused: Bool,
                            locked: BindingLayoutMode?) -> BindingLayoutMode {
        if hinge == .partiallyOpen {
            return size.height < 540 ? .compactShort : .compactPortrait
        }
        // Keep the form stable while the keyboard changes its height, provided
        // the current window is still wide enough for the focused layout.
        if focused, let locked, locked != .expandedTwoColumn || fitsExpandedForm(width: size.availableWidth) {
            return locked
        }
        return computeMode(size)
    }

    /// Keep a standalone form wholly on one side of a system-reported separating fold.
    /// Invalid, off-window or absent regions leave the current viewport unchanged.
    static func standaloneFormBounds(size: CGSize, division: CGRect?) -> CGRect {
        let full = CGRect(origin: .zero, size: size)
        guard size.width > 0, size.height > 0, size.width.isFinite, size.height.isFinite,
              let division, division.minX.isFinite, division.minY.isFinite,
              division.width.isFinite, division.height.isFinite,
              division.width > 0, division.height > 0 else { return full }
        let fold = full.intersection(division)
        guard !fold.isNull, fold.width > 0, fold.height > 0 else { return full }
        let clearance: CGFloat = 12
        // Vertical hinge: choose the wider physical pane, leaving the whole reserved band clear.
        if division.width <= division.height {
            guard fold.minX > full.minX, fold.maxX < full.maxX else { return full }
            let leftWidth = max(0, fold.minX - clearance)
            let rightStart = min(size.width, fold.maxX + clearance)
            let rightWidth = max(0, size.width - rightStart)
            return leftWidth >= rightWidth
                ? CGRect(x: 0, y: 0, width: leftWidth, height: size.height)
                : CGRect(x: rightStart, y: 0, width: rightWidth, height: size.height)
        }
        // Horizontal hinge: choose the taller physical pane.
        guard fold.minY > full.minY, fold.maxY < full.maxY else { return full }
        let upperHeight = max(0, fold.minY - clearance)
        let lowerStart = min(size.height, fold.maxY + clearance)
        let lowerHeight = max(0, size.height - lowerStart)
        return upperHeight >= lowerHeight
            ? CGRect(x: 0, y: 0, width: size.width, height: upperHeight)
            : CGRect(x: 0, y: lowerStart, width: size.width, height: lowerHeight)
    }

    private static func computeMode(_ size: BindingLayoutSize) -> BindingLayoutMode {
        // 横竖/折叠判定用窗口尺寸与左右安全区；上下方向由 ScrollView + safeAreaInset
        // 自己处理，不能把自定义底栏高度重复算进可用高度，否则会被误判为短屏。
        if size.height < 540 { return .compactShort }
        return fitsExpandedForm(width: size.availableWidth) ? .expandedTwoColumn : .compactPortrait
    }

    private static func fitsExpandedForm(width: CGFloat) -> Bool {
        // 600–720pt 的系统分屏/窄窗口优先单列，避免 Logo 与表单互相挤压。
        guard width > 720 else { return false }
        let usable = width - 64
        let brand = min(260, max(180, usable * 0.28))
        return usable - brand - 32 >= 340
    }

    private var horizontalPadding: CGFloat { layoutSize.availableWidth < 600 ? 20 : 28 }
    /// 单列骨架使用固定底栏；双栏把 CTA 放在表单列内。
    private var usesFixedActionBar: Bool { mode != .expandedTwoColumn }
    private var topPadding: CGFloat { mode == .compactShort ? 10 : 18 }
    private var fieldSpacing: CGFloat { mode == .compactShort ? 12 : 20 }
    private var fieldMinHeight: CGFloat { mode == .compactShort ? 50 : 54 }

    private var expandedBrandWidth: CGFloat {
        let usable = layoutSize.availableWidth - horizontalPadding * 2
        return min(260, max(180, usable * 0.28))
    }

    var body: some View {
        // 根 GeometryReader 会随旋转 / 折叠 / 分屏实时重算；不把自定义底栏
        // 的 safe area 算进判定（它在内部 ScrollView 上，不会进入这里）。
        GeometryReader { proxy in
            let formBounds = !embedded && hingeInfo.posture == .partiallyOpen
                ? Self.standaloneFormBounds(size: proxy.size, division: hingeInfo.divisionFrame)
                : CGRect(origin: .zero, size: proxy.size)
            let restrictsToFoldSide = formBounds != CGRect(origin: .zero, size: proxy.size)
            let measured = BindingLayoutSize(
                width: formBounds.width,
                height: formBounds.height,
                // GeometryReader is already proposed the navigation content's safe width.
                // Subtracting these insets again collapses a landscape iPhone into one column.
                leading: 0,
                trailing: 0,
                top: proxy.safeAreaInsets.top,
                bottom: proxy.safeAreaInsets.bottom
            )

            ScrollViewReader { scrollProxy in
                ScrollView {
                    if embedded { embeddedHeader }
                    layoutContent
                        .padding(.horizontal, horizontalPadding)
                        .padding(.top, topPadding)
                        // 留出底部安全区与固定 CTA 的空间，最后一行能完整滚出。
                        .padding(.bottom, embedded ? 150 : (usesFixedActionBar ? 40 : 24))
                }
                .accessibilityIdentifier("formScroll")
                .onChange(of: measured, initial: true) { _, size in layoutSize = size }
                .onChange(of: focus) { _, newValue in
                    if newValue != nil { lockedMode = Self.computeMode(measured) }
                    else { lockedMode = nil }
                }
                .scrollDismissesKeyboard(.interactively)
                .background(embedded ? Color.clear : DSHTheme.page)
                // 单列表单（含横屏短屏）统一用固定底栏，主操作始终可见；
                // 双栏布局的 CTA 留在表单列内。
                .safeAreaInset(edge: .bottom, spacing: 0) {
                    if usesFixedActionBar {
                        fixedActionBar
                    }
                }
            }
            .frame(width: restrictsToFoldSide ? formBounds.width : nil,
                   height: restrictsToFoldSide ? formBounds.height : nil, alignment: .topLeading)
            .offset(x: formBounds.minX, y: formBounds.minY)
            .modifier(BindNavigationChrome(
                title: embedded ? nil : (isEditing ? String(localized: "编辑连接") : String(localized: "添加连接")),
                isDirty: isDirty,
                dismiss: { if let onDiscard { onDiscard() } else { dismiss() } }
            ))
            .disabled(validating)
            .sheet(isPresented: $showScanner) {
                NavigationStack {
                    LaunchQRScanner { raw in
                        showScanner = false
                        if let raw, TokenURL.parse(raw)?.token != nil {
                            importURL(raw)
                        } else {
                            clipboardNotice = raw == nil
                                ? String(localized: "无法使用相机，仍可粘贴启动链接")
                                : String(localized: "二维码不包含有效的 DSH Web 启动链接")
                        }
                    }
                    .ignoresSafeArea(edges: .bottom)
                    .navigationTitle(String(localized: "扫描启动二维码"))
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button(String(localized: "取消")) { showScanner = false }
                        }
                    }
                }
            }
            .task {
                guard !loaded else { return }; loaded = true
                if let p = editing {
                    tokenEdited = false
                    tokenCleared = false
                    urlText = p.baseUrl; tokenText = p.token ?? ""; nameText = p.name
                    makeDefault = repository.vault.defaultProfileID == p.id
                    networkMode = p.networkMode
                    favorite = p.isFavorite; desktopSite = p.usesDesktopSite
                    openExternal = p.opensExternalLinks; allowPrivateHTTP = p.allowsHTTP
                }
                if let initialDraft {
                    urlText = initialDraft.url
                    tokenText = initialDraft.token
                    nameText = initialDraft.name
                    makeDefault = initialDraft.makeDefault
                    tokenEdited = initialDraft.tokenEdited
                    tokenCleared = initialDraft.tokenCleared
                    networkMode = initialDraft.networkMode
                    favorite = initialDraft.favorite; desktopSite = initialDraft.desktopSite
                    openExternal = initialDraft.openExternal; allowPrivateHTTP = initialDraft.allowPrivateHTTP
                }
                if let importedURL { importURL(importedURL) }
                initialSnapshot = currentDraft
            }
            .onDisappear {
                validationTask?.cancel()
                saveAttemptID = nil
                validating = false
            }
            .onChange(of: urlText) { _, _ in publishDraft() }
            .onChange(of: tokenText) { _, newValue in
                // 重新输入令牌即撤销“已清除”：新凭据必须被保存，而不是被丢弃。
                if !newValue.isEmpty { tokenCleared = false }
                publishDraft()
            }
            .onChange(of: nameText) { _, _ in publishDraft() }
            .onChange(of: makeDefault) { _, _ in publishDraft() }
            .onChange(of: networkMode) { _, _ in resetValidation(); publishDraft() }
            .onChange(of: favorite) { _, _ in publishDraft() }
            .onChange(of: desktopSite) { _, _ in publishDraft() }
            .onChange(of: openExternal) { _, _ in publishDraft() }
            .onChange(of: allowPrivateHTTP) { _, _ in resetValidation(); publishDraft() }
            .onChange(of: tokenCleared) { _, _ in publishDraft() }

        }
        // Probe the whole container, not the resized safe-side form, so coordinates
        // remain stable while the fold or keyboard changes.
        .background(HingeProbe(hinge: $hingeInfo))
        .foregroundStyle(DSHTheme.text)
    }

    private var embeddedHeader: some View {
        VStack(spacing: 10) {
            HStack(alignment: .center, spacing: 12) {
                Text(isEditing ? String(localized: "编辑连接") : String(localized: "添加连接"))
                    .font(.title3.weight(.semibold))
                    .foregroundStyle(DSHTheme.text)
                Spacer(minLength: 8)
                if let onCancel {
                    Button(action: onCancel) {
                        Text(String(localized: "取消"))
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(DSHTheme.secondaryText)
                            .padding(.horizontal, 12)
                            .frame(height: 32)
                            .background(Color(uiColor: .tertiarySystemFill), in: Capsule())
                            .contentShape(Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("cancelEmbeddedEdit")
                }
            }
            .padding(.horizontal, horizontalPadding)
            .padding(.top, 16)
            Divider()
                .padding(.horizontal, horizontalPadding)
        }
        .padding(.bottom, 2)
    }

    // MARK: - 三种布局骨架

    @ViewBuilder private var layoutContent: some View {
        switch mode {
        case .compactPortrait:
            VStack(alignment: .leading, spacing: fieldSpacing) {
                formFields
                networkSettings
            }
            .frame(maxWidth: 520, alignment: .leading)
            .frame(maxWidth: .infinity, alignment: .leading)

        case .compactShort:
            if hingeInfo.posture != .partiallyOpen && layoutSize.availableWidth >= 680 {
                HStack(alignment: .top, spacing: 24) {
                    VStack(alignment: .leading, spacing: fieldSpacing) {
                        formFields
                    }
                    .frame(maxWidth: 480, alignment: .leading)
                    VStack(alignment: .leading, spacing: 12) {
                        networkSettings
                    }
                    .frame(width: 220, alignment: .leading)
                }
                .frame(maxWidth: 860)
                .frame(maxWidth: .infinity, alignment: .center)
            } else {
                VStack(alignment: .leading, spacing: fieldSpacing) {
                    formFields
                    networkSettings
                }
                .frame(maxWidth: 520, alignment: .leading)
                .frame(maxWidth: .infinity, alignment: .leading)
            }

        case .expandedTwoColumn:
            HStack(alignment: .top, spacing: 32) {
                expandedIntro
                    .frame(width: expandedBrandWidth, alignment: .leading)
                VStack(alignment: .leading, spacing: fieldSpacing) {
                    formFields
                    networkSettings
                    ctaBlock
                }
                .frame(maxWidth: 480, alignment: .leading)
            }
            .frame(maxWidth: 1000)
            .frame(maxWidth: .infinity, alignment: .center)
        }
    }

    private var expandedIntro: some View {
        VStack(alignment: .leading, spacing: 12) {
            Image("DSHLogo")
                .resizable().scaledToFit()
                .frame(height: 56)
                .accessibilityLabel("DSH")
            Text(String(localized: "安全访问远程 DSH 工作空间"))
                .font(.subheadline)
                .foregroundStyle(DSHTheme.secondaryText)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(.top, 12)
    }

    // MARK: - 表单（三种布局共用同一份状态）

    private var formFields: some View {
        VStack(alignment: .leading, spacing: 9) {
            DSHSectionTitle(String(localized: "连接信息"))
            VStack(alignment: .leading, spacing: 0) {
                VStack(alignment: .leading, spacing: 8) {
                    urlField
                    if let failureText { errorBlock(failureText) }
                }
                .padding(13)
                Divider()
                tokenField.padding(13)
                Divider()
                VStack(alignment: .leading, spacing: 8) {
                    FieldLabel(title: String(localized: "连接名称"), optional: true)
                    FieldCard(minHeight: fieldMinHeight) {
                        TextField(String(localized: "例如：工作电脑"), text: $nameText)
                            .font(.body).submitLabel(.done)
                            .focused($focus, equals: .name)
                            .onSubmit { focus = nil }
                            .accessibilityIdentifier("nameField")
                            .accessibilityLabel(String(localized: "连接名称"))
                    }
                }
                .padding(13)
            }
            .modifier(DSHCardSurface())
        }
    }

    private var trimmedURL: String {
        urlText.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var urlField: some View {
        VStack(alignment: .leading, spacing: mode == .compactShort ? 5 : 8) {
            FieldLabel(title: String(localized: "服务器地址"), required: true)

            FieldCard(minHeight: fieldMinHeight) {
                TextField("https://dsh.example.com", text: urlInput)
                    .font(.body)
                    .keyboardType(.URL)
                    .textContentType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(.next)
                    .focused($focus, equals: .url)
                    .onSubmit { focus = .token }
                    .accessibilityIdentifier("urlField")
                    .accessibilityLabel(String(localized: "服务器地址"))

                Button {
                    if let raw = UIPasteboard.general.string { importURL(raw) }
                } label: {
                    Label(String(localized: "粘贴"), systemImage: "doc.on.clipboard")
                        .font(.subheadline)
                }
                .buttonStyle(DSHSecondaryButtonStyle())
                .accessibilityIdentifier("pasteURL")
            }

            Button {
                focus = nil
                Task { @MainActor in
                    guard DataScannerViewController.isSupported else {
                        clipboardNotice = String(localized: "此设备可使用粘贴启动链接")
                        return
                    }
                    if AVCaptureDevice.authorizationStatus(for: .video) == .notDetermined {
                        _ = await AVCaptureDevice.requestAccess(for: .video)
                    }
                    guard DataScannerViewController.isAvailable else {
                        clipboardNotice = String(localized: "无法使用相机，可在系统设置中检查权限")
                        return
                    }
                    showScanner = true
                }
            } label: {
                Label(String(localized: "扫码"), systemImage: "qrcode.viewfinder")
            }
            .foregroundStyle(DSHTheme.accent)
            .accessibilityIdentifier("scanURL")

            if let clipboardNotice {
                Text(clipboardNotice)
                    .font(.footnote)
                    .foregroundStyle(DSHTheme.secondaryText)
                    .transition(.opacity)
            }


        }
        .id(Field.url)
    }

    private var tokenField: some View {
        VStack(alignment: .leading, spacing: mode == .compactShort ? 5 : 8) {
            FieldLabel(title: String(localized: "访问令牌"), optional: true)

            FieldCard(minHeight: fieldMinHeight) {
                Group {
                    if tokenVisible {
                        TextField(String(localized: "输入访问令牌（可稍后补填）"), text: tokenInput)
                            .accessibilityIdentifier("tokenField")
                            .accessibilityLabel(String(localized: "访问令牌"))
                    } else {
                        SecureField(String(localized: "输入访问令牌（可稍后补填）"), text: tokenInput)
                            .accessibilityIdentifier("tokenField")
                            .accessibilityLabel(String(localized: "访问令牌"))
                    }
                }
                .font(.body)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .textContentType(.password)
                .submitLabel(.done)
                .focused($focus, equals: .token)
                .onSubmit { focus = nil }

                if isEditing, editing?.token != nil, !tokenCleared {
                    Button {
                        tokenText = ""
                        tokenEdited = true
                        tokenCleared = true
                        resetValidation()
                    } label: {
                        Text(String(localized: "清除"))
                            .font(.footnote.weight(.medium))
                            .frame(minWidth: DSHTheme.Metrics.hitTarget, minHeight: DSHTheme.Metrics.hitTarget)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(.red)
                    .accessibilityIdentifier("clearToken")
                    .accessibilityLabel(String(localized: "清除访问令牌"))
                }

                Button {
                    tokenVisible.toggle()
                } label: {
                    Image(systemName: tokenVisible ? "eye.slash" : "eye")
                        .font(.footnote.weight(.medium))
                        .frame(minWidth: DSHTheme.Metrics.hitTarget, minHeight: DSHTheme.Metrics.hitTarget)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .foregroundStyle(DSHTheme.accent)
                .accessibilityIdentifier("toggleTokenVisibility")
                .accessibilityLabel(tokenVisible ? String(localized: "隐藏令牌") : String(localized: "显示令牌"))
            }

            FieldHint(text: tokenHint)
        }
        .id(Field.token)
    }

    private var networkSettings: some View {
        VStack(alignment: .leading, spacing: 9) {
            DSHSectionTitle(String(localized: "网络方式"))
                .accessibilityIdentifier("networkSection")
            VStack(spacing: 0) {
                Group {
                    if dynamicTypeSize.isAccessibilitySize {
                        networkPicker.pickerStyle(.menu)
                    } else {
                        networkPicker.pickerStyle(.segmented)
                    }
                }
                .padding(13)
                Divider()
                Toggle(isOn: $makeDefault) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(String(localized: "启动时自动打开")).font(.body)
                        Text(String(localized: "设为默认启动连接")).font(.footnote).foregroundStyle(DSHTheme.secondaryText)
                    }
                }
                .tint(DSHTheme.cta)
                .padding(13)
                .accessibilityIdentifier("defaultToggle")
            }
            .modifier(DSHCardSurface())
            securitySettings
            if networkMode != .direct {
                FieldHint(text: String(localized: "打开工作台前会先连接并检查 VPN 路径。"))
                    .padding(.horizontal, 12)
            }
            if !isEditing {
                FieldHint(text: String(localized: "首次连接可能需要在 DSH Web 中完成登录"))
                    .padding(.horizontal, 12)
            }
        }
    }

    private var securitySettings: some View {
        VStack(alignment: .leading, spacing: 9) {
            DSHSectionTitle(String(localized: "安全与显示"))
            VStack(spacing: 0) {
                Toggle(String(localized: "收藏此连接"), isOn: $favorite).accessibilityIdentifier("favoriteToggle").padding(13)
                Divider()
                Toggle(String(localized: "外部链接用系统浏览器打开"), isOn: $openExternal)
                    .accessibilityIdentifier("externalLinksToggle").padding(13)
                Divider()
                Toggle(String(localized: "桌面版网页"), isOn: $desktopSite).accessibilityIdentifier("desktopSiteToggle").padding(13)
                if URLComponents(string: urlText)?.scheme?.lowercased() == "http" {
                    Divider()
                    Toggle(String(localized: "允许此连接使用明文 HTTP"), isOn: $allowPrivateHTTP)
                        .accessibilityIdentifier("privateHTTPToggle").padding(13)
                    Text(String(localized: "HTTP 不加密 Cookie 和网页内容。开启后不限制 IP 段或域名；设备回环地址无需确认。"))
                        .font(.footnote).foregroundStyle(.secondary).padding([.horizontal, .bottom], 13)
                }
            }
            .modifier(DSHCardSurface())
        }
    }

    private var networkPicker: some View {
        Picker(String(localized: "网络方式"), selection: $networkMode) {
            ForEach(ConnectionMode.allCases, id: \.self) { option in
                Text(option.title).tag(option)
            }
        }
        .accessibilityIdentifier("connectionMode")
    }

    private func errorBlock(_ message: String) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(message)
                .font(.footnote.weight(.medium))
                .foregroundStyle(Color(uiColor: .systemRed))
                .accessibilityIdentifier("bindError")
                .fixedSize(horizontal: false, vertical: true)
            if failureCanForce {
                Button(String(localized: "仍要保存")) { save(force: true) }
                    .buttonStyle(.bordered)
                    .accessibilityIdentifier("forceSave")
            }

        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    // MARK: - 主操作

    /// 固定底栏只在 Compact Portrait 使用，宽度受表单列限制。
    private var fixedActionBar: some View {
        ctaBlock
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
            .padding(.horizontal, horizontalPadding)
            .padding(.vertical, 10)
    }

    private var ctaBlock: some View {
        Button { save(force: false) } label: {
            HStack(spacing: 8) {
                if validating { ProgressView().controlSize(.small).tint(DSHTheme.secondaryText) }
                Text(validating ? String(localized: "正在保存…") : (isEditing ? String(localized: "保存修改") : String(localized: "保存并打开")))
                Image(systemName: "arrow.up.right").font(.subheadline)
            }
            .frame(maxWidth: .infinity, minHeight: 24)
        }
        .modifier(DSHPrimaryActionStyle())
        .disabled(!enabledForSave)
        .accessibilityIdentifier("saveProfile")
        .accessibilityLabel(validating ? String(localized: "正在保存") : (isEditing ? String(localized: "保存修改") : String(localized: "保存并打开")))
    }

    private var tokenHint: String {
        if tokenCleared { return String(localized: "保存后将清除原有访问令牌") }
        if isEditing, editing?.token != nil { return String(localized: "未修改访问令牌时，保留原有凭据") }
        if isEditing { return String(localized: "当前没有已保存的访问令牌，可留空") }
        return String(localized: "可留空保存连接，稍后完成鉴权")
    }

    private var enabledForSave: Bool {
        !trimmedURL.isEmpty && !validating
    }

    private var reduceMotion: Bool { appReduceMotion || UIAccessibility.isReduceMotionEnabled }

    // MARK: - 既有逻辑（未改动）

    private func importURL(_ raw: String) {
        guard let parsed = TokenURL.parse(raw) else {
            clipboardNotice = String(localized: "剪贴板中没有可用的链接")
            return
        }
        resetValidation()
        urlText = parsed.baseURL
        if parsed.credentialParamName != nil {
            tokenText = parsed.token ?? ""
            tokenEdited = true
            if parsed.token?.isEmpty == false { tokenCleared = false }
            clipboardNotice = String(localized: "已识别启动链接")
        } else {
            clipboardNotice = nil
        }
        withAnimation(.easeInOut(duration: 0.2)) {}
    }

    private func save(force: Bool) {
        // Paste convenience: a full launch URL splits into base URL plus SecureField token
        // before validation, and a duplicate token parameter is rejected as invalid.
        if let parsed = TokenURL.parse(urlText), parsed.credentialParamName != nil {
            tokenText = parsed.token ?? ""
            tokenEdited = true
            if parsed.token?.isEmpty == false { tokenCleared = false }
            urlText = parsed.baseURL
        }
        guard let parsed = TokenURL.parse(urlText) else { failureText = String(localized: "地址无效或含重复 token 参数"); failureCanForce = false; return }
        var p = editing ?? ConnectionProfile(name: "DSH Web", baseUrl: parsed.baseURL)
        p.name = nameText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? (URL(string: parsed.baseURL)?.host ?? "DSH Web") : nameText
        p.baseUrl = parsed.baseURL; p.credentialParamName = "token"
        p.connectionMode = networkMode == .direct ? nil : networkMode
        do {
            p.token = try CredentialEditPolicy.resolve(originalURL: editing?.baseUrl,
                                                       originalToken: editing?.token,
                                                       destinationURL: parsed.baseURL,
                                                       tokenText: tokenText,
                                                       tokenEdited: tokenEdited,
                                                       explicitlyCleared: tokenCleared)
        } catch {
            failureText = String(localized: "服务器地址已更改。请清除旧访问令牌，或重新输入用于新服务器的令牌。")
            failureCanForce = false
            tlsResult = nil
            return
        }
        p.favorite = favorite; p.desktopSite = desktopSite
        p.openExternalLinksInBrowser = openExternal; p.allowPrivateHttp = allowPrivateHTTP
        p.trustedCertFingerprint = nil; p.trustedOrigin = nil
        guard ConnectionPolicy.allows(p.baseUrl, allowHTTP: p.allowsHTTP) else {
            failureText = String(localized: "请开启“允许此连接使用明文 HTTP”后再保存。")
            failureCanForce = false
            return
        }
        let originalProfile = editing
        let expectedExistingID = profileId
        let forcedRejected = force && tlsResult?.kind == .rejected
        let attempt = UUID()
        validationTask?.cancel()
        saveAttemptID = attempt
        validating = true; failureText = nil; failureCanForce = false
        validationTask = Task { @MainActor in
            defer {
                if saveAttemptID == attempt {
                    validating = false
                    saveAttemptID = nil
                    validationTask = nil
                }
            }
            var kind = ValidationResultKind.reachable
            if p.networkMode == .direct && p.token != nil && !force {
                let result = (try? await TokenValidator().validate(TokenURL.assemble(p.baseUrl, p.credentialParamName, p.token), profile: p)) ?? .init(kind: .networkUnreachable)
                guard !Task.isCancelled, saveAttemptID == attempt, canCommit() else { return }
                kind = result.kind
                guard result.isReachable else {
                    failureText = ValidationMessages.text(result.kind); failureCanForce = true; tlsResult = result; return
                }
            }
            guard !Task.isCancelled, saveAttemptID == attempt, canCommit() else { return }
            if let expectedExistingID {
                guard let latest = repository.profiles.first(where: { $0.id == expectedExistingID }) else {
                    failureText = String(localized: "此连接已被删除，未保存的内容已保留。")
                    return
                }
                guard let originalProfile,
                      latest.name == originalProfile.name,
                      latest.baseUrl == originalProfile.baseUrl,
                      latest.token == originalProfile.token,
                      latest.networkMode == originalProfile.networkMode,
                      latest.isFavorite == originalProfile.isFavorite,
                      latest.usesDesktopSite == originalProfile.usesDesktopSite,
                      latest.opensExternalLinks == originalProfile.opensExternalLinks,
                      latest.allowsHTTP == originalProfile.allowsHTTP,
                      latest.credentialParamName == originalProfile.credentialParamName,
                      latest.trustedCertFingerprint == originalProfile.trustedCertFingerprint,
                      latest.trustedOrigin == originalProfile.trustedOrigin else {
                    failureText = String(localized: "此连接已在其他页面更新，请重新打开后编辑。")
                    return
                }
                // Cookie snapshots are independently updated/cleared while validation awaits.
                // Merge the current snapshot instead of resurrecting a captured old one.
                p.cookies = latest.cookies
                p.lastOpenedAt = latest.lastOpenedAt
                p.createdAt = latest.createdAt
            }
            p.status = (kind == .rejected || forcedRejected) ? .invalid : .ok
            do {
                try repository.upsert(p, makeDefault: makeDefault)
                onSaved(repository.profiles.first(where: { $0.id == p.id }) ?? p)
            }
            catch { failureText = String(localized: "保存失败，原连接库和当前状态未改变。请检查设备解锁状态与可用空间后重试。") }
        }
    }
}
