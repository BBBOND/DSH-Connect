import SwiftUI

/// 分屏几何：完全由固定比例网格推导。
/// 忽略安全区与间距时：小窗宽 / 高为 25%，主窗宽 / 高为 75%，顶部留白 25%
/// （三个小窗的 25% 高度之和恰好等于主窗 75% 的高度）。实际渲染再扣除安全区与 6pt 网格间距。
struct SplitWorkspaceLayout {
    /// 实际可用的 6pt 网格间距。
    static let gap: CGFloat = 6
    static let slotCount = 3

    let size: CGSize
    let safeArea: EdgeInsets
    let gap: CGFloat

    init(size: CGSize, safeArea: EdgeInsets = EdgeInsets(), gap: CGFloat = SplitWorkspaceLayout.gap) {
        self.size = size
        self.safeArea = safeArea
        self.gap = gap
    }

    /// 扣除安全区后的可用区域；比例都以它为基准。
    var usable: CGRect {
        let leading = max(0, min(safeArea.leading, size.width))
        let trailing = max(0, min(safeArea.trailing, size.width - leading))
        let top = max(0, min(safeArea.top, size.height))
        let bottom = max(0, min(safeArea.bottom, size.height - top))
        return CGRect(x: leading, y: top,
                      width: max(0, size.width - leading - trailing),
                      height: max(0, size.height - top - bottom))
    }

    /// 顶部 25% 留白：运行中连接列表。
    var topStrip: CGRect {
        let area = usable
        return CGRect(x: area.minX, y: area.minY,
                      width: area.width, height: max(0, area.height * 0.25 - gap))
    }

    /// 右侧主窗：宽 75%、高 75%，与顶部留白对齐。
    var main: CGRect {
        let area = usable
        return CGRect(x: area.minX + area.width * 0.25, y: area.minY + area.height * 0.25,
                      width: max(0, area.width * 0.75 - gap), height: max(0, area.height * 0.75 - gap))
    }

    /// 左栏三个小窗（从上到下）：宽 25%、高 25%。空槽也保留槽位。
    var slots: [CGRect] {
        let area = usable
        return (0..<Self.slotCount).map { index in
            CGRect(x: area.minX,
                   y: area.minY + area.height * 0.25 + CGFloat(index) * area.height * 0.25,
                   width: max(0, area.width * 0.25 - gap),
                   height: max(0, area.height * 0.25 - gap))
        }
    }

    /// 窗口保持网页原始宽高比所需的等比缩放系数。
    /// 网页始终以 `content`（与全屏一致的安全区内容尺寸）为基准视口，只做视觉缩放，不改 DOM。
    static func scale(fitting target: CGSize, content: CGSize) -> CGFloat {
        guard content.width > 0, content.height > 0, target.width > 0, target.height > 0 else { return 0 }
        return min(1, min(target.width / content.width, target.height / content.height))
    }

    /// 用少量裁切换取窗口完全填满：等比缩放但取较大的那一维，避免 `scale(fitting:)`
    /// 在宽高比不同（网格扣掉了 6pt 间距）时在窗口四周留下黑边/空白条。
    /// 小量 bleed 抵消栅格化/像素取整带来的 1px 缝隙。
    static func covering(fitting target: CGSize, content: CGSize, bleed: CGFloat = 1.002) -> CGFloat {
        guard content.width > 0, content.height > 0, target.width > 0, target.height > 0 else { return 0 }
        return max(target.width / content.width, target.height / content.height) * bleed
    }
}

/// 右上角轻划切换分屏 / 全屏的手势判定（与左边缘返回手势互补）。
enum SplitToggleGesture {
    /// 右上角触发区的尺寸：仅在这个角落起手的滑动才会被识别。
    static let cornerSize = CGSize(width: 72, height: 64)

    static func isCornerStart(_ point: CGPoint, in size: CGSize) -> Bool {
        point.x >= size.width - cornerSize.width && point.x <= size.width
            && point.y >= 0 && point.y <= cornerSize.height
    }

    /// 朝左的短划动触发切换；纵向滚动或向右滑动不算。
    static func isToggle(_ translation: CGSize) -> Bool {
        translation.width <= -28 && abs(translation.width) > abs(translation.height)
    }
}
