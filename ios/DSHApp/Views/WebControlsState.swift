import Foundation

/// Uses monotonic time supplied by the view; a menu or held touch suspends hiding.
struct WebControlsState {
    /// UI 测试注入 `DSH_TEST_DISABLE_CONTROLS_IDLE=1` 时停用 4 秒自动收起，
    /// 避免 XCTest 快照节奏与收起动画竞速（仅测试环境生效）。
    /// `Duration` 不支持无穷值（`Task.sleep` 会触发断言），用一天作为“永不收起”。
    static var idleInterval: TimeInterval {
        ProcessInfo.processInfo.environment["DSH_TEST_DISABLE_CONTROLS_IDLE"] == "1" ? 86_400 : 4
    }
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
