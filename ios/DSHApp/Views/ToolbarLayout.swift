import CoreGraphics

/// 判定当前窗口是否是「侧边工具栏」形态。
///
/// iOS 26/27 在空间受限或存在相机等保留区时，会把导航栏里的按钮排到侧边。
/// Duo 展开/横置时就属于这种形态：窗口横向更宽，右侧安全区被工具栏占去。
/// 侧边形态下去掉标题，把视线和横向空间让给网页；顶部形态保留标题。
enum ToolbarLayout {
    /// 右侧安全区超过这个宽度，认为被侧边工具栏占用（按钮约 44pt 起）。
    static let sideInsetThreshold: CGFloat = 44

    static func isSideToolbar(width: CGFloat, height: CGFloat, trailingInset: CGFloat) -> Bool {
        width > height || trailingInset >= sideInsetThreshold
    }
}
