import SwiftUI

/// 当前 Scene 属于 Duo 内屏 / 外屏的显示体验。仅用于决定是否启用 v2.2 内屏原位编辑，
/// 不能用窗口宽度推断；非折叠设备或低版本保持 unknown。
enum DuoDisplayExperience: Equatable {
    case inner
    case outer
    case unknown
}

/// 通过系统 UIHingeInteraction 读取铰链状态：closed = 外屏；partiallyOpen / fullyOpen = 内屏候选。
struct DuoHingeReader: UIViewRepresentable {
    @Binding var experience: DuoDisplayExperience

    final class Coordinator {
        var interaction: Any?
        var onUpdate: (DuoDisplayExperience) -> Void
        /// Last usable display experience. A transient nil/unknown update while the
        /// interaction moves between hierarchies must not collapse a valid inner layout.
        private var known: DuoDisplayExperience = .unknown
        private var refreshAttempted = false
        init(onUpdate: @escaping (DuoDisplayExperience) -> Void) { self.onUpdate = onUpdate }

        func handle(_ next: DuoDisplayExperience?) {
            guard let next, next != .unknown else {
                if known == .unknown { onUpdate(.unknown) }
                return
            }
            known = next
            refreshAttempted = false
            onUpdate(next)
        }

        /// Re-enabling a UIHingeInteraction asks UIKit for the current hinge state.
        /// Do this once per unknown episode so a recreated probe recovers after rotation.
        func refreshIfUnknown() {
            guard known == .unknown, !refreshAttempted else { return }
            refreshAttempted = true
            if #available(iOS 27.1, *), let interaction = interaction as? UIHingeInteraction {
                interaction.isEnabled = false
                interaction.isEnabled = true
            }
        }
    }

    func makeCoordinator() -> Coordinator {
        Coordinator { [binding = $experience] value in binding.wrappedValue = value }
    }

    func makeUIView(context: Context) -> UIView {
        let view = UIView(frame: .zero)
        view.isUserInteractionEnabled = false
        view.isHidden = true
        if #available(iOS 27.1, *) {
            let interaction = UIHingeInteraction { [weak coordinator = context.coordinator] _, update in
                guard let coordinator else { return }
                guard let hinge = update.hinge else {
                    coordinator.handle(nil)
                    return
                }
                switch hinge.status {
                case .closed:
                    coordinator.handle(.outer)
                case .partiallyOpen, .fullyOpen:
                    coordinator.handle(.inner)
                case .unknown:
                    coordinator.handle(.unknown)
                @unknown default:
                    coordinator.handle(.unknown)
                }
            }
            context.coordinator.interaction = interaction
            view.addInteraction(interaction)
        }
        return view
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        context.coordinator.onUpdate = { [binding = $experience] value in binding.wrappedValue = value }
        context.coordinator.refreshIfUnknown()
    }
}