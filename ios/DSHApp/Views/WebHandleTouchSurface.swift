import SwiftUI
import UIKit

/// Confines native gesture arbitration to the handle's 44×72pt touch target.
struct WebHandleTouchSurface: UIViewRepresentable {
    enum Event {
        case tap
        case move(CGFloat, ended: Bool)
        case slide(CGSize, ended: Bool)
        case cancel
    }
    var onEvent: (Event) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onEvent: onEvent) }

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.backgroundColor = .clear
        view.isAccessibilityElement = false
        let target = context.coordinator
        let hold = UILongPressGestureRecognizer(target: target, action: #selector(Coordinator.hold(_:)))
        hold.minimumPressDuration = 0.45
        hold.allowableMovement = 12
        let slide = UIPanGestureRecognizer(target: target, action: #selector(Coordinator.slide(_:)))
        slide.maximumNumberOfTouches = 1
        slide.require(toFail: hold)
        let tap = UITapGestureRecognizer(target: target, action: #selector(Coordinator.tap(_:)))
        tap.require(toFail: hold)
        tap.require(toFail: slide)
        [hold, slide, tap].forEach { view.addGestureRecognizer($0) }
        return view
    }

    func updateUIView(_ view: UIView, context: Context) { context.coordinator.onEvent = onEvent }

    final class Coordinator: NSObject {
        var onEvent: (Event) -> Void
        private var startY: CGFloat = 0
        init(onEvent: @escaping (Event) -> Void) { self.onEvent = onEvent }

        @objc func tap(_ recognizer: UITapGestureRecognizer) {
            if recognizer.state == .ended { onEvent(.tap) }
        }

        @objc func hold(_ recognizer: UILongPressGestureRecognizer) {
            guard let window = recognizer.view?.window else { onEvent(.cancel); return }
            let y = recognizer.location(in: window).y
            switch recognizer.state {
            case .began:
                startY = y
                onEvent(.move(0, ended: false))
            case .changed: onEvent(.move(y - startY, ended: false))
            case .ended: onEvent(.move(y - startY, ended: true))
            case .cancelled, .failed: onEvent(.cancel)
            default: break
            }
        }

        @objc func slide(_ recognizer: UIPanGestureRecognizer) {
            let translation = recognizer.translation(in: recognizer.view?.window)
            let size = CGSize(width: translation.x, height: translation.y)
            switch recognizer.state {
            case .began, .changed: onEvent(.slide(size, ended: false))
            case .ended: onEvent(.slide(size, ended: true))
            case .cancelled, .failed: onEvent(.cancel)
            default: break
            }
        }
    }
}
