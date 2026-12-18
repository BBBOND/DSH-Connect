import SwiftUI
import UIKit
import WebKit

/// 分屏工作区：右侧主窗（75%，显示网页或连接主页）+ 左侧至多三个小窗（各 25%）
/// + 顶部 25% 的全部已保存连接列表。
///
/// 四个 WKWebView 常驻同一容器，只用固定基准尺寸 + scaleEffect 调整几何：
/// 不重排 DOM、不注入 CSS、不重建或重载会话。
/// 小窗只响应「点击切换主窗」与「向左划出移除」；点击空槽把当前主窗网页收进该槽，
/// 主窗改为显示原生连接主页；主窗已是主页时点空槽则从直连选择器填入该槽。
struct WorkspaceSplitView<Home: View>: View {
    let workspaces: WorkspaceManager
    let onExit: () -> Void
    let onConnections: () -> Void
    let onToggle: () -> Void
    let onRemove: (String) -> Void
    let onAddToSlot: (ConnectionProfile, Int) -> Void
    let onOpen: (ConnectionProfile) -> Void
    let home: Home

    @State private var repository = ProfileRepository.shared
    @State private var slotPicker: SlotPickerRequest?
    @State private var notice: String?
    @State private var noticeID = UUID()
    @Environment(\.accessibilityReduceMotion) private var systemReduceMotion
    @AppStorage("appearance.reduceMotion") private var appReduceMotion = false

    init(workspaces: WorkspaceManager,
         onExit: @escaping () -> Void,
         onConnections: @escaping () -> Void,
         onToggle: @escaping () -> Void,
         onRemove: @escaping (String) -> Void,
         onAddToSlot: @escaping (ConnectionProfile, Int) -> Void,
         onOpen: @escaping (ConnectionProfile) -> Void,
         @ViewBuilder home: () -> Home) {
        self.workspaces = workspaces
        self.onExit = onExit
        self.onConnections = onConnections
        self.onToggle = onToggle
        self.onRemove = onRemove
        self.onAddToSlot = onAddToSlot
        self.onOpen = onOpen
        self.home = home()
    }

    private struct SlotPickerRequest: Identifiable {
        let id = UUID()
        let slot: Int
    }

    private var motion: Animation? {
        (systemReduceMotion || appReduceMotion) ? nil : .easeInOut(duration: 0.26)
    }

    var body: some View {
        GeometryReader { proxy in
            let insets = proxy.safeAreaInsets
            let fullSize = CGSize(width: proxy.size.width + insets.leading + insets.trailing,
                                  height: proxy.size.height + insets.top + insets.bottom)
            let layout = SplitWorkspaceLayout(size: fullSize, safeArea: insets)
            // 与全屏 WebView 一致的安全区内容尺寸：网页始终以它为基准视口，只做视觉缩放。
            let baseSize = CGSize(width: max(1, proxy.size.width), height: max(1, proxy.size.height))
            ZStack(alignment: .topLeading) {
                DSHTheme.page
                ForEach(workspaces.allSessions, id: \.profile.id) { session in
                    window(session, layout: layout, baseSize: baseSize)
                }
                if workspaces.mainIsHome {
                    homePane(layout: layout, baseSize: baseSize)
                }
                ForEach(workspaces.emptySlotIndexes, id: \.self) { index in
                    emptySlot(index, layout: layout)
                }
                topStrip(layout: layout)
            }
            .frame(width: fullSize.width, height: fullSize.height, alignment: .topLeading)
            .ignoresSafeArea()
            // 空槽收纳、顶部列表打开、小窗切换、添加/移除走同一套动画；
            // 不再只有 promote 单独 withAnimation，其余操作瞬切造成不连贯。
            .animation(motion, value: workspaces.layoutPreference)
        }
        .background(DSHTheme.page.ignoresSafeArea())
        .overlay(alignment: .bottom) { noticeView }
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden(true)
        .onAppear { attachCallbacks() }
        .onChange(of: workspaces.primaryID) { _, _ in attachCallbacks() }
        .onChange(of: workspaces.slotIDs) { _, _ in
            attachCallbacks()
        }
        .sheet(item: $slotPicker) { request in
            picker(slot: request.slot)
        }
    }

    // MARK: 窗口

    @ViewBuilder
    private func homePane(layout: SplitWorkspaceLayout, baseSize: CGSize) -> some View {
        let frame = layout.main
        // 与 WebView 一样按全屏基准尺寸排版再等比缩放，而不是直接塞进 75% 宽度：
        // 否则标题/卡片保持原字号，显得过大、拥挤。
        let scale = SplitWorkspaceLayout.scale(fitting: frame.size, content: baseSize)
        // 用 padding 把主页放进右侧主窗，而不是 .position：
        // .position 让视图占满整个 ZStack 的布局框，会吞掉左侧小窗的点击。
        home
            .frame(width: baseSize.width, height: baseSize.height)
            .scaleEffect(scale, anchor: .topLeading)
            .frame(width: frame.width, height: frame.height, alignment: .topLeading)
            .clipped()
            .background(DSHTheme.page)
            .contentShape(Rectangle())
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("splitHome")
            .transition(.opacity)
            .padding(.leading, frame.minX)
            .padding(.top, frame.minY)
    }

    @ViewBuilder
    private func window(_ session: WebSession, layout: SplitWorkspaceLayout, baseSize: CGSize) -> some View {
        let id = session.profile.id
        let primary = workspaces.primaryID == id
        let slotIndex = workspaces.slotIndex(of: id)
        let frame = primary ? layout.main
            : (slotIndex.map { layout.slots[max(0, min($0, layout.slots.count - 1))] } ?? layout.main)
        SplitWindowSurface(
            session: session,
            frame: frame,
            baseSize: baseSize,
            isPrimary: primary,
            pausedImage: workspaces.pausedFrame(for: id),
            onTap: { promote(id) },
            onRemove: { onRemove(id) }
        )
        .transition(.opacity)
    }

    private func emptySlot(_ index: Int, layout: SplitWorkspaceLayout) -> some View {
        let frame = layout.slots[max(0, min(index, layout.slots.count - 1))]
        return Button { emptySlotTapped(index) } label: {
            VStack(spacing: 4) {
                Image(systemName: "plus").font(.system(size: 19, weight: .semibold))
                Text(String(localized: "添加工作区"))
                    .font(.caption2).lineLimit(1).minimumScaleFactor(0.7)
            }
            .foregroundStyle(DSHTheme.secondaryText)
            .frame(width: frame.width, height: frame.height)
            .background(DSHTheme.surface, in: RoundedRectangle(cornerRadius: 12))
            .overlay {
                RoundedRectangle(cornerRadius: 12)
                    .strokeBorder(DSHTheme.separator, style: StrokeStyle(lineWidth: 1, dash: [4, 4]))
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("splitEmptySlot_\(index)")
        .accessibilityLabel(String(localized: "添加工作区"))
        .transition(.opacity)
        .position(x: frame.midX, y: frame.midY)
    }

    /// 点击空槽：主窗有网页 → 原样收进恰好这个槽、主窗改显连接主页；
    /// 主窗已经是连接主页 → 弹出直连选择器，把所选连接填入该槽。
    private func emptySlotTapped(_ index: Int) {
        if workspaces.movePrimaryToSlot(index) { return }
        if workspaces.mainIsHome {
            slotPicker = SlotPickerRequest(slot: index)
        }
    }

    // MARK: 顶部全部连接列表

    private func topStrip(layout: SplitWorkspaceLayout) -> some View {
        let area = layout.topStrip
        let profiles = repository.vault.orderedProfiles
        return VStack(alignment: .leading, spacing: 3) {
            HStack(spacing: 6) {
                Text(String(localized: "运行中连接"))
                    .font(.subheadline.weight(.semibold)).foregroundStyle(DSHTheme.text)
                Text("\(workspaces.count)/\(WorkspaceManager.capacity)")
                    .font(.caption2.monospacedDigit()).foregroundStyle(DSHTheme.secondaryText)
                Spacer(minLength: 4)
                topStripButton("arrow.up.left.and.arrow.down.right",
                               label: String(localized: "退出分屏，主窗全屏"),
                               identifier: "splitExitFullscreen", action: onExit)
                topStripButton("square.grid.2x2",
                               label: String(localized: "返回连接主页"),
                               identifier: "splitConnections", action: onConnections)
            }
            ScrollView(.vertical, showsIndicators: false) {
                LazyVStack(alignment: .leading, spacing: 0) {
                    if profiles.isEmpty {
                        Text(String(localized: "还没有连接"))
                            .font(.caption).foregroundStyle(DSHTheme.secondaryText)
                            .padding(.vertical, 4)
                    }
                    ForEach(profiles) { profile in
                        topRow(profile)
                    }
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        }
        .padding(.horizontal, 8)
        .padding(.top, 4)
        .padding(.bottom, 4)
        .frame(width: area.width, height: area.height, alignment: .topLeading)
        .background(DSHTheme.surface, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .strokeBorder(DSHTheme.separator, lineWidth: 0.8)
                .allowsHitTesting(false)
        }
        .position(x: area.midX, y: area.midY)
        .simultaneousGesture(
            DragGesture(minimumDistance: 24).onEnded { value in
                if SplitToggleGesture.isToggle(value.translation) { onToggle() }
            }
        )
    }

    private func topStripButton(_ symbol: String, label: String, identifier: String,
                                action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 14, weight: .semibold))
                .frame(width: 32, height: 30)
                .contentShape(Rectangle())
                .background(DSHTheme.recess, in: RoundedRectangle(cornerRadius: 8))
                .overlay {
                    RoundedRectangle(cornerRadius: 8).strokeBorder(DSHTheme.separator, lineWidth: 0.8)
                }
        }
        .buttonStyle(.plain)
        .foregroundStyle(DSHTheme.text)
        .accessibilityLabel(Text(label))
        .accessibilityIdentifier(identifier)
    }

    /// 顶部一行：全部已保存连接按首页顺序排列；已打开的标出角色，未打开的也能点开。
    private func topRow(_ profile: ConnectionProfile) -> some View {
        let id = profile.id
        let isPrimary = workspaces.primaryID == id
        let inSlot = workspaces.slotIndex(of: id) != nil
        let paused = workspaces.degradedIDs.contains(id)
        return Button { onOpen(profile) } label: {
            HStack(spacing: 6) {
                Circle()
                    .fill(paused ? Color.orange
                          : (isPrimary ? DSHTheme.accent : (inSlot ? Color.green : DSHTheme.separator)))
                    .frame(width: 6, height: 6)
                Text(profile.privateTitle)
                    .font(.caption.weight(isPrimary ? .semibold : .regular))
                    .foregroundStyle(DSHTheme.text)
                    .lineLimit(1).truncationMode(.tail)
                if profile.networkMode != .direct {
                    Image(systemName: "lock.fill")
                        .font(.system(size: 8, weight: .semibold))
                        .foregroundStyle(DSHTheme.secondaryText)
                        .accessibilityHidden(true)
                }
                Spacer(minLength: 4)
                if paused {
                    Text(String(localized: "已暂停"))
                        .font(.system(size: 9, weight: .semibold))
                        .foregroundStyle(Color.orange)
                } else if isPrimary {
                    Text(String(localized: "主窗"))
                        .font(.system(size: 9, weight: .semibold))
                        .foregroundStyle(DSHTheme.accent)
                        .padding(.horizontal, 4).padding(.vertical, 1)
                        .background(DSHTheme.accentSoft, in: RoundedRectangle(cornerRadius: 3))
                } else if inSlot {
                    Text(String(localized: "小窗"))
                        .font(.system(size: 9, weight: .semibold))
                        .foregroundStyle(DSHTheme.secondaryText)
                        .padding(.horizontal, 4).padding(.vertical, 1)
                        .background(DSHTheme.recess, in: RoundedRectangle(cornerRadius: 3))
                }
            }
            .frame(maxWidth: .infinity, minHeight: 24, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("splitTopRow_\(profile.privateTitle)")
        .accessibilityValue(isPrimary ? "primary" : (inSlot ? "side" : "closed"))
    }

    // MARK: 切换主窗

    private func promote(_ id: String) {
        guard workspaces.primaryID != id else { return }
        // Manager refreshes the degradation previews when roles change.
        _ = workspaces.promote(id)
    }

    private func attachCallbacks() {
        for session in workspaces.orderedSessions {
            session.onToggleSplit = onToggle
            session.onSuppressedInteraction = { flash(WorkspaceWindowPolicy.inactiveHint) }
        }
    }

    // MARK: 提示与空槽选择器

    @ViewBuilder
    private var noticeView: some View {
        if let notice {
            Text(notice)
                .font(.footnote)
                .padding(.horizontal, 14).padding(.vertical, 8)
                .background(.regularMaterial, in: Capsule())
                .padding(.bottom, 16)
                .transition(.opacity)
                .accessibilityIdentifier("splitNotice")
        }
    }

    private func flash(_ text: String) {
        let token = UUID()
        noticeID = token
        withAnimation { notice = text }
        UIAccessibility.post(notification: .announcement, argument: text)
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 1_800_000_000)
            if noticeID == token { withAnimation { notice = nil } }
        }
    }

    /// 空槽选择器（只在主窗已经是连接主页时出现）：只列出还没在阵列里的直连连接。
    private var pickerCandidates: [ConnectionProfile] {
        repository.vault.orderedProfiles.filter { $0.networkMode == .direct && !workspaces.contains($0.id) }
    }

    private func picker(slot: Int) -> some View {
        let candidates = pickerCandidates
        return NavigationStack {
            List {
                if candidates.isEmpty {
                    Text(String(localized: "没有可用于分屏的直连连接"))
                        .foregroundStyle(DSHTheme.secondaryText)
                }
                ForEach(candidates) { profile in
                    Button {
                        slotPicker = nil
                        onAddToSlot(profile, slot)
                    } label: {
                        HStack(spacing: 8) {
                            Text(profile.privateTitle).foregroundStyle(DSHTheme.text).lineLimit(1)
                            Spacer(minLength: 4)
                            Image(systemName: "plus.circle").foregroundStyle(DSHTheme.accent)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("splitPicker_\(profile.privateTitle)")
                }
            }
            .navigationTitle(String(localized: "添加到分屏"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button(String(localized: "取消")) { slotPicker = nil }
                        .accessibilityIdentifier("splitPickerCancel")
                }
            }
        }
        .presentationDetents([.medium, .large])
    }
}

/// 单个分屏窗口：固定基准尺寸的 WebView 等比缩放后放进目标窗口，再叠加交互遮罩 / 暂停帧。
private struct SplitWindowSurface: View {
    let session: WebSession
    let frame: CGRect
    let baseSize: CGSize
    let isPrimary: Bool
    let pausedImage: UIImage?
    let onTap: () -> Void
    let onRemove: () -> Void

    var body: some View {
        // 覆盖式等比缩放：每个窗口的内容都铺满自己的区域，四周不再露出黑色 letterbox；
        // 少量边缘裁切（约 1-2pt）换来无黑边的干净观感，仍不重排网页视口。
        let scale = SplitWorkspaceLayout.covering(fitting: frame.size, content: baseSize)
        ZStack {
            DSHTheme.surface
            if let pausedImage {
                // Memory-pressure fallback: the live WKWebView is detached from the view
                // tree while the session and its page state stay alive in WebSession.
                Image(uiImage: pausedImage)
                    .resizable()
                    .aspectRatio(contentMode: .fill)
                    .frame(width: baseSize.width, height: baseSize.height)
                    .scaleEffect(scale)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            } else {
                WebSurface(webView: session.webView)
                    .frame(width: baseSize.width, height: baseSize.height)
                    .scaleEffect(scale)
                    .accessibilityIdentifier(isPrimary ? "splitMainWindow" : "splitWindow_\(session.profile.privateTitle)")
                    .accessibilityHidden(!isPrimary)
            }
        }
        .frame(width: frame.width, height: frame.height)
        // 小窗的网页内容也必须裁成与边框相同的圆角，不能只给边框加圆角；
        // 主窗保持直角。clipShape 同时裁切 WebView 与暂停帧，避免页面尖角露在边框外。
        .clipShape(
            RoundedRectangle(
                cornerRadius: isPrimary ? 0 : 10,
                style: .continuous
            )
        )
        .overlay(alignment: .topTrailing) {
            if pausedImage != nil {
                Text(String(localized: "已暂停"))
                    .font(.system(size: 9, weight: .semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 4).padding(.vertical, 2)
                    .background(Color.orange.opacity(0.92), in: Capsule())
                    .padding(4)
                    .accessibilityIdentifier("splitPausedBadge")
                    .accessibilityHidden(true)
            }
        }
        .overlay {
            RoundedRectangle(cornerRadius: isPrimary ? 0 : 10)
                .strokeBorder(DSHTheme.separator, lineWidth: isPrimary ? 0.5 : 1)
                .allowsHitTesting(false)
        }
        // 遮罩与窗口同尺寸：在缩放后的 WebView 之上吸收全部触摸（不依赖 clipped 的命中测试）。
        .overlay {
            if !isPrimary { slotMask }
        }
        .position(x: frame.midX, y: frame.midY)
    }

    /// 小窗只响应：轻点 = 与主窗交换；向左划出 = 移除窗口。其它网页交互不触及 WebView。
    private var slotMask: some View {
        Color.clear
            .contentShape(Rectangle())
            .onTapGesture { onTap() }
            .simultaneousGesture(
                DragGesture(minimumDistance: 20).onEnded { value in
                    let translation = value.translation
                    if translation.width < -36 && abs(translation.width) > abs(translation.height) {
                        onRemove()
                    }
                }
            )
            .accessibilityElement()
            .accessibilityAddTraits(.isButton)
            .accessibilityLabel(Text(String(localized: "小窗：轻点切换为主窗，向左划出关闭")))
            .accessibilityValue(Text(pausedImage != nil ? String(localized: "已暂停") : ""))
            .accessibilityIdentifier("splitSlot_\(session.profile.privateTitle)")
            .accessibilityAction { onTap() }
    }
}
