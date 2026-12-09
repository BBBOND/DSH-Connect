import SwiftUI
import UIKit

struct WebControlAction: Identifiable {
    let id: String
    let title: String
    let symbol: String
    var isEnabled = true
    var destructive = false
    var beginsGroup = false
    let perform: () -> Void
}

/// A small overlay: only the two buttons or the short edge handle receive touches.
struct FloatingWebControls: View {
    let availableHeight: CGFloat
    let title: String
    let actions: [WebControlAction]
    let disabled: Bool
    let onBack: () -> Void
    @State private var controls = WebControlsState(now: ProcessInfo.processInfo.systemUptime)
    @State private var voiceOver = UIAccessibility.isVoiceOverRunning
    @GestureState private var touching = false
    private struct HandleDrag {
        var repositioning = false
        var vertical: CGFloat = 0
        var wake = CGSize.zero
    }
    @State private var handleDrag = HandleDrag()
    @AppStorage(WebControlsPlacement.storageKey) private var verticalFraction = WebControlsPlacement.defaultFraction
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var systemReduceMotion
    @AppStorage("appearance.reduceMotion") private var appReduceMotion = false

    private var now: TimeInterval { ProcessInfo.processInfo.systemUptime }
    private var motion: Animation? {
        systemReduceMotion || appReduceMotion ? nil : .easeInOut(duration: 0.24)
    }

    var body: some View {
        Group {
            if controls.isExpanded {
                expanded
                    .padding(.trailing, 12)
                    .transition(.opacity.combined(with: .move(edge: .trailing)))
            } else {
                handle
                    .padding(.trailing, 2)
                    .transition(.opacity)
            }
        }
        .frame(width: 68, height: 104, alignment: .topTrailing)
        .offset(y: WebControlsPlacement.offset(fraction: displayedFraction, height: availableHeight))
        .animation(motion, value: controls.isExpanded)
        #if DEBUG
        .onAppear {
            if ProcessInfo.processInfo.environment["DSH_TEST_CONTROLS_POSITION_RESET"] == "1" {
                verticalFraction = WebControlsPlacement.defaultFraction
            }
        }
        #endif
        .task(id: controls.deadline) {
            guard controls.isExpanded, !voiceOver, scenePhase == .active else { return }
            let delay = max(0, controls.deadline - now)
            do { try await Task.sleep(for: .seconds(delay)) } catch { return }
            guard !Task.isCancelled else { return }
            // A system file picker or alert can cover this view without changing scenePhase.
            if !controls.menuPresented && Self.hasPresentedController {
                controls.reveal(now: now)
            } else {
                controls.collapseIfIdle(now: now, canAutoHide: !voiceOver && scenePhase == .active)
            }
        }
        .onChange(of: touching) { _, pressed in controls.setTouching(pressed, now: now) }
        .onChange(of: handleDrag.repositioning) { _, moving in
            if moving { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { controls.reveal(now: now) }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIAccessibility.voiceOverStatusDidChangeNotification)) { _ in
            voiceOver = UIAccessibility.isVoiceOverRunning
            controls.reveal(now: now)
        }
    }

    private var menuPresented: Binding<Bool> {
        Binding(get: { controls.menuPresented }, set: { controls.setMenuPresented($0, now: now) })
    }

    private var expanded: some View {
        VStack(spacing: 8) {
            Button { controls.setMenuPresented(true, now: now) } label: {
                Image(systemName: "ellipsis").font(.system(size: 20, weight: .semibold))
                    .frame(width: 44, height: 44)
                    .modifier(WebControlSurface(shape: Circle()))
            }
            .accessibilityIdentifier("webMenu")
            .accessibilityLabel(String(localized: "更多"))
            .accessibilityAction(named: String(localized: "上移工作台控制")) { moveAccessibly(by: -60) }
            .accessibilityAction(named: String(localized: "下移工作台控制")) { moveAccessibly(by: 60) }
            .popover(isPresented: menuPresented, attachmentAnchor: .rect(.bounds), arrowEdge: .trailing) {
                actionList.presentationCompactAdaptation(.popover)
            }

            Button(action: onBack) {
                Image(systemName: "chevron.backward").font(.system(size: 19, weight: .semibold))
                    .frame(width: 44, height: 44)
                    .modifier(WebControlSurface(shape: Circle()))
            }
            .accessibilityIdentifier("workspaceBack")
            .accessibilityLabel(String(localized: "返回连接主页"))
        }
        .buttonStyle(.plain)
        .foregroundStyle(.primary)
        .disabled(disabled)
        .simultaneousGesture(DragGesture(minimumDistance: 0).updating($touching) { _, pressed, _ in pressed = true })
    }

    private var handle: some View {
        Capsule().fill(.primary.opacity(0.35))
            .frame(width: 2, height: 28)
            .frame(width: 6, height: 56)
            .modifier(WebControlSurface(shape: Capsule()))
            .offset(x: min(0, max(-18, handleDrag.wake.width * 0.3)))
            .frame(width: 44, height: 72, alignment: .trailing)
            .overlay { WebHandleTouchSurface(onEvent: handleEvent) }
        .accessibilityElement(children: .ignore)
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier("webControlsHandle")
        .accessibilityLabel(String(localized: "显示工作台控制"))
        .accessibilityHint(String(localized: "轻点或向左拖动显示按钮；长按后上下拖动调整位置"))
        .accessibilityAction { controls.reveal(now: now) }
        .accessibilityAction(named: String(localized: "上移工作台控制")) { moveAccessibly(by: -60) }
        .accessibilityAction(named: String(localized: "下移工作台控制")) { moveAccessibly(by: 60) }
    }

    private var displayedFraction: Double {
        WebControlsPlacement.movedFraction(from: verticalFraction, translation: handleDrag.vertical, height: availableHeight)
    }

    private func handleEvent(_ event: WebHandleTouchSurface.Event) {
        switch event {
        case .tap: controls.reveal(now: now)
        case .move(let distance, let ended):
            if ended {
                verticalFraction = WebControlsPlacement.movedFraction(from: verticalFraction, translation: distance, height: availableHeight)
                handleDrag = HandleDrag()
            } else {
                handleDrag.repositioning = true
                handleDrag.vertical = distance
            }
        case .slide(let translation, let ended):
            handleDrag.wake = ended ? .zero : translation
            if ended && WebControlsState.shouldReveal(translation) { controls.reveal(now: now) }
        case .cancel: handleDrag = HandleDrag()
        }
    }

    private func moveAccessibly(by points: CGFloat) {
        verticalFraction = WebControlsPlacement.movedFraction(from: verticalFraction, translation: points, height: availableHeight)
        if controls.isExpanded { controls.reveal(now: now) }
    }

    private var actionList: some View {
        ScrollView {
            VStack(spacing: 0) {
                Text(title).font(.caption).foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading).padding(12)
                ForEach(actions) { action in
                    if action.beginsGroup { Divider().padding(.vertical, 4) }
                    Button(role: action.destructive ? .destructive : nil) {
                        controls.setMenuPresented(false, now: now)
                        action.perform()
                    } label: {
                        Label(action.title, systemImage: action.symbol)
                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(action.destructive ? Color.red : Color.primary)
                    .disabled(!action.isEnabled)
                    .opacity(action.isEnabled ? 1 : 0.4)
                    .accessibilityIdentifier(action.id)
                }
            }
            .padding(.horizontal, 12).padding(.bottom, 8)
        }
        .frame(width: 260, height: 384)
    }

    private static var hasPresentedController: Bool {
        UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            .filter { $0.activationState == .foregroundActive }
            .flatMap(\.windows).first { $0.isKeyWindow }?
            .rootViewController?.presentedViewController != nil
    }
}

private struct WebControlSurface<S: InsettableShape>: ViewModifier {
    let shape: S
    @Environment(\.accessibilityReduceTransparency) private var systemReduceTransparency
    @AppStorage(DSHAppearance.reduceTransparencyKey) private var appReduceTransparency = false

    func body(content: Content) -> some View {
        if #available(iOS 26.0, *), !systemReduceTransparency && !appReduceTransparency {
            content.glassEffect(.regular.interactive(), in: shape)
        } else {
            content.background {
                if systemReduceTransparency || appReduceTransparency { shape.fill(DSHTheme.surface) }
                else { shape.fill(.regularMaterial) }
            }
            .overlay { shape.strokeBorder(DSHTheme.separator, lineWidth: 0.7) }
        }
    }
}
