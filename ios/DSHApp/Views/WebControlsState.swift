import Foundation

/// Uses monotonic time supplied by the view; a menu or held touch suspends hiding.
struct WebControlsState {
    static let idleInterval: TimeInterval = 4
    private(set) var isExpanded = true
    private(set) var menuPresented = false
    private(set) var isTouching = false
    private(set) var deadline: TimeInterval

    init(now: TimeInterval) { deadline = now + Self.idleInterval }

    mutating func reveal(now: TimeInterval) {
        isExpanded = true
        deadline = now + Self.idleInterval
    }

    mutating func setMenuPresented(_ presented: Bool, now: TimeInterval) {
        menuPresented = presented
        reveal(now: now)
    }

    mutating func setTouching(_ touching: Bool, now: TimeInterval) {
        isTouching = touching
        reveal(now: now)
    }

    mutating func collapseIfIdle(now: TimeInterval, canAutoHide: Bool) {
        guard isExpanded, !menuPresented, !isTouching, canAutoHide, now >= deadline else { return }
        isExpanded = false
    }

    static func shouldReveal(_ translation: CGSize) -> Bool {
        translation.width <= -20 && abs(translation.width) > abs(translation.height) * 1.3
    }
}
