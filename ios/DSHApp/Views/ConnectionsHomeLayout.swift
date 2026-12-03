import SwiftUI
import UIKit

// MARK: - 布局模式

/// Connections Home（连接主页）的两种基础形态。
/// 判定只依赖当前可用窗口几何与系统保留区，不依赖机型、屏幕名，
/// 也不做任何百分比（含 50%）硬编码。
enum ConnectionsHomeLayoutMode: Equatable {
    /// 普通窗口：内容按 820pt 上限居中排布。
    case regular
    /// 紧凑窗口（可用宽 < 520pt 或可用高 < 480pt）：内容按 520pt 上限收敛，纵向滚动为主。
    case compact
}

/// 连接主页实际采用的布局，由同一纯函数计算并供视图与测试使用。
enum ConnectionsLayoutMode: Equatable {
    case compact
    case expandedDualPane
    case hingeAwareDualPane
}

struct ConnectionsHomeWorkspace: Equatable {
    let mode: ConnectionsLayoutMode
    /// 相对 LayoutReader 容器的真实区域；紧凑降级也不得跨过折痕。
    let bounds: CGRect
    let sidebarWidth: CGFloat
    let detailWidth: CGFloat
    let columnGap: CGFloat
    /// 双栏容器左右外边距；窄内屏使用 16pt，常规窗口使用 24pt。
    let horizontalPadding: CGFloat
    /// 横向折痕时右栏内容顶部避让量；左栏与列容器仍使用完整全屏高度。
    let detailTopInset: CGFloat
    var isSplit: Bool { mode != .compact }
    var allowsInlineEditing: Bool { isSplit && detailWidth >= 300 }
}

// MARK: - 几何输入

/// 从 `GeometryReader` 读到的窗口信息。Safe Area 由 `GeometryProxy.safeAreaInsets` 提供。
/// 字段含义与 `BindingLayoutSize` 同构，但独立维护，避免连接主页与绑定页互相耦合。
struct ConnectionsHomeGeometry: Equatable {
    var width: CGFloat = 0
    var height: CGFloat = 0
    var leading: CGFloat = 0
    var trailing: CGFloat = 0
    var top: CGFloat = 0
    var bottom: CGFloat = 0

    /// 全字段构造器（各参数带默认值，`init()` 亦由它覆盖）。
    /// 手写以避免自定义构造器抑制 memberwise 合成。
    init(width: CGFloat = 0, height: CGFloat = 0,
         leading: CGFloat = 0, trailing: CGFloat = 0,
         top: CGFloat = 0, bottom: CGFloat = 0) {
        self.width = width
        self.height = height
        self.leading = leading
        self.trailing = trailing
        self.top = top
        self.bottom = bottom
    }

    init(_ proxy: GeometryProxy) {
        // Stage Manager supplies a proposal for this window, not the whole screen.
        // Never borrow another foreground scene's dimensions during a transition.
        width = proxy.size.width
        height = proxy.size.height
        leading = proxy.safeAreaInsets.leading
        trailing = proxy.safeAreaInsets.trailing
        top = proxy.safeAreaInsets.top
        bottom = proxy.safeAreaInsets.bottom
    }

    /// 扣除左右安全区后的可用宽度。
    var availableWidth: CGFloat { max(0, width - leading - trailing) }
    /// 扣除上下安全区后的可用高度。
    var availableHeight: CGFloat { max(0, height - top - bottom) }

    var isLaidOut: Bool { width > 0 && height > 0 }
}

// MARK: - 保留区数据

/// 独立的四边 inset，避免直接依赖 `EdgeInsets` / `UIEdgeInsets` 中的某一个。
struct ConnectionsHomeEdgeInsets: Equatable {
    var top: CGFloat = 0
    var leading: CGFloat = 0
    var bottom: CGFloat = 0
    var trailing: CGFloat = 0

    static let zero = ConnectionsHomeEdgeInsets()

    /// 单边 inset 不可能超过对应维度；越界值钳制到维度上限，保证内容区非负。
    func clamped(maxWidth: CGFloat, maxHeight: CGFloat) -> ConnectionsHomeEdgeInsets {
        var copy = self
        copy.leading = min(max(0, copy.leading), maxWidth)
        copy.trailing = min(max(0, copy.trailing), maxWidth)
        copy.top = min(max(0, copy.top), maxHeight)
        copy.bottom = min(max(0, copy.bottom), maxHeight)
        return copy
    }
}

/// 系统 division region（铰链分界）的轴向。
enum ConnectionsHomeDivisionAxis: Equatable {
    /// 竖直分界线：容器左右分栏（如 Duo 半折叠竖屏，铰链是纵向细条）。
    case vertical
    /// 水平分界线：容器上下分区（如 Duo 半折叠横屏，铰链是横向细条）。
    case horizontal
}

/// 解析并验证后的铰链分界线（容器坐标）。
struct ConnectionsHomeDivisionLine: Equatable {
    let axis: ConnectionsHomeDivisionAxis
    /// 分界线在容器坐标里的位置：vertical → x，horizontal → y。
    let coordinate: CGFloat
    /// 原始 region frame（已转换到容器坐标并通过有限性与交集校验）。
    let frame: CGRect
}

/// 从系统 reserved region 观测并规范化后的结果（容器坐标）。
/// 任何一步校验失败都整体降级为 `unavailable`，布局退回纯几何判定。
struct ConnectionsHomeReservedRegions: Equatable {
    /// 铰链分界。不可用时为 nil（低版本 / 非折叠设备 / 校验失败降级）。
    var division: ConnectionsHomeDivisionLine?
    /// occlusion 保留区按边聚合后的 inset（容器坐标）。
    var occlusionInsets: ConnectionsHomeEdgeInsets = .zero
    /// Coordinate-space size when these regions were observed. Discard on resize.
    var observedSize: CGSize?

    static let unavailable = ConnectionsHomeReservedRegions()
}

// MARK: - 布局解析

/// 纯几何解析器：输入窗口几何与规范化后的保留区，输出可直接使用的布局计划。
/// 无 UIKit 依赖，全部可单元测试。
enum ConnectionsHomeLayout {
    /// 普通模式的内容最大宽度。
    static let regularContentMaxWidth: CGFloat = 820
    /// 紧凑模式的内容最大宽度。
    static let compactContentMaxWidth: CGFloat = 520
    /// 可用宽度低于该值进入 compact。
    static let compactWidthThreshold: CGFloat = 520
    /// 可用高度低于该值进入 compact（短窗滚动优先）。
    static let compactHeightThreshold: CGFloat = 480
    /// 探针与容器尺寸一致性容差（pt）。
    static let probeAlignmentTolerance: CGFloat = 1
    /// 遮挡区“贴边”判定容差（pt）。
    static let edgeTouchEpsilon: CGFloat = 0.5
    /// 双栏所需的最小内容宽度：窄内屏 sidebar 170 + detail 300 + gap 16 + 左右 padding 32。
    /// Duo 旋转后侧边系统区域可能把 669pt 内屏压到 545–587pt，固定 600 会误判成单栏。
    static let minimumSplitWidth: CGFloat = 520

    /// 解析布局计划。
    ///
    /// - 模式：可用宽 < 520pt 或可用高 < 480pt → compact，否则 regular。
    /// - 内容宽度：regular 上限 820pt、compact 上限 520pt，再与可用宽取小；
    ///   几何为 0（尚未完成首次布局）时结果为 0，由调用方按“未布局”处理。
    /// - 内容区域：容器可用区去除 occlusion inset；存在有效铰链分界时，
    ///   取分界两侧中较宽（较高中横向较大）的一侧。没有可用分界时不做任何
    ///   假想拆分（不回退 50%），直接使用完整区域。
    static func resolve(geometry: ConnectionsHomeGeometry,
                        regions regionsInput: ConnectionsHomeReservedRegions) -> ConnectionsHomeLayoutPlan {
        // GeometryProxy.size is already in the safe content area; do not subtract
        // safe-area insets a second time when choosing mode or content width.
        let width = geometry.width
        let height = geometry.height
        // A UIKit layout callback and the SwiftUI size update need not arrive together.
        // Stale regions belong to the previous window bounds and must not shrink this one.
        let regions: ConnectionsHomeReservedRegions
        if let size = regionsInput.observedSize,
           abs(size.width - width) > probeAlignmentTolerance || abs(size.height - height) > probeAlignmentTolerance {
            regions = .unavailable
        } else {
            regions = regionsInput
        }
        let mode: ConnectionsHomeLayoutMode =
            (width < compactWidthThreshold || height < compactHeightThreshold) ? .compact : .regular
        let cap = mode == .regular ? regularContentMaxWidth : compactContentMaxWidth
        let contentMaxWidth = min(cap, width)

        // GeometryReader is already laid out in the NavigationStack's safe content area.
        // proxy.safeAreaInsets describe the window's insets and must not be subtracted
        // a second time. Only active occlusions reported inside this container apply here.
        var insets = regions.occlusionInsets.clamped(maxWidth: max(0, geometry.width),
                                                    maxHeight: max(0, geometry.height))
        // iOS can report a stale full-extent occlusion for one frame while an iPad
        // window rotates/resizes. Do not let it collapse the whole viewport to zero.
        if geometry.width > 0, geometry.width - insets.leading - insets.trailing <= 0 {
            insets.leading = 0
            insets.trailing = 0
        }
        if geometry.height > 0, geometry.height - insets.top - insets.bottom <= 0 {
            insets.top = 0
            insets.bottom = 0
        }
        let viewport = CGRect(x: insets.leading, y: insets.top,
                              width: max(0, geometry.width - insets.leading - insets.trailing),
                              height: max(0, geometry.height - insets.top - insets.bottom))
        let division = regions.division.flatMap { line in
            largerSideBounds(of: viewport, division: line) == nil ? nil : line
        }
        let bounds = division.flatMap { largerSideBounds(of: viewport, division: $0) } ?? viewport
        return ConnectionsHomeLayoutPlan(mode: mode,
                                         contentMaxWidth: contentMaxWidth,
                                         occlusionInsets: insets,
                                         division: division,
                                         viewportBounds: viewport,
                                         contentBounds: bounds)
    }

    /// 使用整个保留带的边缘，不能只用中线把半条折痕分给内容。
    static func sides(of bounds: CGRect, division: ConnectionsHomeDivisionLine) -> (CGRect, CGRect)? {
        guard bounds.width > 0, bounds.height > 0,
              division.frame.minX.isFinite, division.frame.minY.isFinite,
              division.frame.width.isFinite, division.frame.height.isFinite,
              division.frame.width > 0, division.frame.height > 0,
              bounds.intersects(division.frame) else { return nil }
        switch division.axis {
        case .vertical:
            guard bounds.minX < division.coordinate, division.coordinate < bounds.maxX else { return nil }
            let start = max(bounds.minX, division.frame.minX)
            let end = min(bounds.maxX, division.frame.maxX)
            return (CGRect(x: bounds.minX, y: bounds.minY, width: start - bounds.minX, height: bounds.height),
                    CGRect(x: end, y: bounds.minY, width: bounds.maxX - end, height: bounds.height))
        case .horizontal:
            guard bounds.minY < division.coordinate, division.coordinate < bounds.maxY else { return nil }
            let start = max(bounds.minY, division.frame.minY)
            let end = min(bounds.maxY, division.frame.maxY)
            return (CGRect(x: bounds.minX, y: bounds.minY, width: bounds.width, height: start - bounds.minY),
                    CGRect(x: bounds.minX, y: end, width: bounds.width, height: bounds.maxY - end))
        }
    }

    static func largerSideBounds(of bounds: CGRect, division: ConnectionsHomeDivisionLine) -> CGRect? {
        guard let (first, second) = sides(of: bounds, division: division) else { return nil }
        return division.axis == .vertical
            ? (first.width >= second.width ? first : second)
            : (first.height >= second.height ? first : second)
    }

    /// 实际 UI 模式与列几何的唯一入口。只使用当前 Scene 的窗口尺寸，
    /// 内屏状态只授予双栏能力，不能让窄系统窗口伪装成完整内屏。
    static func workspace(plan: ConnectionsHomeLayoutPlan, innerScreen: Bool,
                          accessibilityText: Bool = false, keepEditorSplit: Bool = false,
                          regularWideScreen: Bool = false) -> ConnectionsHomeWorkspace {
        let viewport = plan.viewportBounds
        // 侧边系统区域会在部分旋转方向压缩内屏；窄内屏收紧外边距和侧栏下限，
        // 保证 669pt 内屏在 545pt 可用宽度下仍能满足两列最小宽度。
        let narrowInner = viewport.width < 620
        let outer: CGFloat = narrowInner ? 16 : 24
        let clearance: CGFloat = 12
        let gap: CGFloat = 16
        let minimumSidebar: CGFloat = accessibilityText ? 230 : (narrowInner ? 170 : 190)
        let minimumDetail: CGFloat = accessibilityText ? 360 : 300
        var bounds = viewport
        var detailTopInset: CGFloat = 0

        if let division = plan.division, let (first, second) = sides(of: viewport, division: division) {
            if division.axis == .vertical {
                let left = max(0, first.width - outer - clearance)
                let right = max(0, second.width - outer - clearance)
                if viewport.width >= Self.minimumSplitWidth, (keepEditorSplit || viewport.height >= 420),
                   left >= minimumSidebar, right >= max(320, minimumDetail) {
                    return ConnectionsHomeWorkspace(mode: .hingeAwareDualPane, bounds: viewport,
                                                    sidebarWidth: left, detailWidth: right,
                                                    columnGap: second.minX - first.maxX + clearance * 2,
                                                    horizontalPadding: outer, detailTopInset: 0)
                }
                // 物理折痕存在时，失败后必须单侧显示，不可落回跨折痕普通双栏。
                let useFirst = first.width >= second.width
                bounds = useFirst ? first : second
                let inset = min(clearance, bounds.width)
                bounds.size.width -= inset
                if !useFirst { bounds.origin.x += inset }
                return ConnectionsHomeWorkspace(mode: .compact, bounds: bounds,
                                                sidebarWidth: 0, detailWidth: bounds.width,
                                                columnGap: 0, horizontalPadding: outer, detailTopInset: 0)
            }
            // 横向折痕：保持用户要求的“全屏竖屏两列”，只把右栏内容推到折痕带之外。
            // 左栏仍从顶部铺到底部，右栏详情/编辑获得一条真实可见的避让 inset。
            detailTopInset = max(0, division.frame.maxY - viewport.minY + clearance)
            bounds = viewport
        }

        let sidebar = bounds.width < 760
            ? min(max(bounds.width * 0.30, minimumSidebar), 240)
            : min(max(bounds.width * 0.34, max(220, minimumSidebar)), 340)
        let detail = max(0, bounds.width - outer * 2 - gap - sidebar)
        // 横向折痕仍按完整场景高度判断两列；右栏短出的部分由 detailTopInset 滚动避让。
        let split = (innerScreen || plan.division != nil || regularWideScreen) && bounds.width >= Self.minimumSplitWidth
            && (keepEditorSplit || bounds.height >= 420) && detail >= minimumDetail
        return ConnectionsHomeWorkspace(mode: split ? .expandedDualPane : .compact, bounds: bounds,
                                        sidebarWidth: split ? sidebar : 0,
                                        detailWidth: split ? detail : bounds.width,
                                        columnGap: split ? gap : 0,
                                        horizontalPadding: outer,
                                        detailTopInset: split ? detailTopInset : 0)
    }
}

/// 解析完成、可直接供 `ProfileListView` 使用的布局计划。
struct ConnectionsHomeLayoutPlan: Equatable {
    let mode: ConnectionsHomeLayoutMode
    /// 内容最大宽度：regular 820 / compact 520，再与可用宽取小；0 表示尚未布局。
    let contentMaxWidth: CGFloat
    /// occlusion 聚合 inset（容器坐标），可直接用于 padding。
    let occlusionInsets: ConnectionsHomeEdgeInsets
    /// 铰链分界；nil 表示当前没有可用的系统分界（未折叠 / 低版本 / 校验失败）。
    let division: ConnectionsHomeDivisionLine?
    /// 当前 Scene 去除安全区与边缘遮挡后的真实区域（容器坐标）。
    let viewportBounds: CGRect
    /// 内容推荐区域（容器坐标）：去除遮挡并按完整保留带取较大侧。
    let contentBounds: CGRect
}

// MARK: - 保留区规范化（解析 + 安全降级）

extension ConnectionsHomeReservedRegions {
    private static func isFinite(_ rect: CGRect) -> Bool {
        rect.minX.isFinite && rect.minY.isFinite && rect.width.isFinite && rect.height.isFinite
    }

    /// 把 UIKit 观测到的原始 region frame 规范化为容器坐标里的稳定值。
    ///
    /// 安全降级规则：
    /// 1. 探针尺寸与容器尺寸偏差超过 ±1pt → 坐标一致性失败，整体降级。
    /// 2. frame 含非有限值（NaN/inf）→ 丢弃。
    /// 3. division 取面积最大的有效 frame；零尺寸、与容器无交集、或分界线
    ///    不在容器内部（贴边/越界）→ 视为不可用，不产生假想分界。
    /// 4. occlusion 只聚合真正“贴边”的遮挡（浮动中部的遮挡不产生 inset），
    ///    聚合后按维度钳制。
    /// 5. 只有调用方保证传入的是 active region（探针已过滤）。
    ///
    /// - Parameters:
    ///   - probeBounds: 探针 view 自身的 bounds（其原点即探针局部坐标系
    ///     在容器坐标里的偏移，用于坐标转换）。
    ///   - containerSize: 容器（GeometryReader 内容区）尺寸。
    ///   - divisionFrames: active division region 的 frame（探针局部坐标）。
    ///   - occlusionFrames: active occlusion region 的 frame（探针局部坐标）。
    static func normalized(probeBounds: CGRect,
                           containerSize: CGSize,
                           divisionFrames: [CGRect],
                           occlusionFrames: [CGRect]) -> ConnectionsHomeReservedRegions {
        // 1. 坐标一致性：探针必须与容器同尺寸，否则 region 坐标不可信。
        guard isFinite(probeBounds),
              abs(probeBounds.width - containerSize.width) <= ConnectionsHomeLayout.probeAlignmentTolerance,
              abs(probeBounds.height - containerSize.height) <= ConnectionsHomeLayout.probeAlignmentTolerance
        else { return .unavailable }
        let container = CGRect(origin: .zero, size: containerSize)
        guard container.width > 0, container.height > 0 else { return .unavailable }

        // 2. 坐标转换：region frame 是探针局部坐标，加上探针原点得到容器坐标。
        func convert(_ frame: CGRect) -> CGRect? {
            guard isFinite(frame) else { return nil }
            return frame.applying(CGAffineTransform(translationX: probeBounds.minX, y: probeBounds.minY))
        }

        var result = ConnectionsHomeReservedRegions(observedSize: containerSize)

        // 3. division：取面积最大且完全通过校验的 frame。
        let divisions = divisionFrames.compactMap(convert)
            .filter { $0.width > 0 && $0.height > 0 && !container.intersection($0).isNull }
        if let best = divisions.max(by: { $0.width * $0.height < $1.width * $1.height }) {
            let axis: ConnectionsHomeDivisionAxis = best.width <= best.height ? .vertical : .horizontal
            let coordinate = axis == .vertical ? best.midX : best.midY
            let inside: Bool
            switch axis {
            case .vertical: inside = container.minX < coordinate && coordinate < container.maxX
            case .horizontal: inside = container.minY < coordinate && coordinate < container.maxY
            }
            if inside {
                result.division = ConnectionsHomeDivisionLine(axis: axis, coordinate: coordinate, frame: best)
            }
        }

        // 4. occlusion：贴边才计 inset，单边取最大值，越界钳制。
        for frame in occlusionFrames.compactMap(convert) {
            let overlap = container.intersection(frame)
            guard !overlap.isNull, overlap.width > 0, overlap.height > 0 else { continue }
            let eps = ConnectionsHomeLayout.edgeTouchEpsilon
            let touchesLeading = overlap.minX <= container.minX + eps
            let touchesTrailing = overlap.maxX >= container.maxX - eps
            let touchesTop = overlap.minY <= container.minY + eps
            let touchesBottom = overlap.maxY >= container.maxY - eps
            // A full-width toolbar only reserves height. A full-height sidebar
            // only reserves width. A region covering the window reserves neither.
            if !(touchesLeading && touchesTrailing) {
                if touchesLeading {
                    result.occlusionInsets.leading = max(result.occlusionInsets.leading, overlap.maxX - container.minX)
                }
                if touchesTrailing {
                    result.occlusionInsets.trailing = max(result.occlusionInsets.trailing, container.maxX - overlap.minX)
                }
            }
            if !(touchesTop && touchesBottom) {
                if touchesTop {
                    result.occlusionInsets.top = max(result.occlusionInsets.top, overlap.maxY - container.minY)
                }
                if touchesBottom {
                    result.occlusionInsets.bottom = max(result.occlusionInsets.bottom, container.maxY - overlap.minY)
                }
            }
        }
        result.occlusionInsets = result.occlusionInsets
            .clamped(maxWidth: container.width, maxHeight: container.height)
        if result.division == nil, result.occlusionInsets == .zero { return .unavailable }
        return result
    }
}

// MARK: - 保留区 observer

/// 铺满容器放置的被动探针：在 `layoutSubviews` 时查询 iOS 27.1+ 的
/// `UIView.reservedRegions(kind:)`（division + occlusion），并挂载
/// `UIHingeInteraction` 接收铰链状态变化。所有 frame 在发布前统一转换、
/// 校验；任何异常都降级为 `unavailable`，不会把坏数据交给布局层。
/// 低版本系统或非折叠设备上 regions 始终为 `unavailable`。
struct ConnectionsHomeReservedRegionProbe: UIViewRepresentable {
    @Binding var regions: ConnectionsHomeReservedRegions
    /// SwiftUI 侧量到的容器尺寸；用于校验探针与容器坐标一致（±1pt），
    /// 不一致时整体降级，绝不把错位坐标交给布局层。
    var containerSize: CGSize = .zero

    private final class ProbeView: UIView {
        var onObservation: (() -> Void)?
        override func layoutSubviews() {
            super.layoutSubviews()
            onObservation?()
        }
        override func safeAreaInsetsDidChange() {
            super.safeAreaInsetsDidChange()
            setNeedsLayout()
        }
        override func didMoveToWindow() {
            super.didMoveToWindow()
            setNeedsLayout()
        }
    }

    final class Coordinator {
        /// iOS 27.1+ 才存在；低版本保持 nil。装箱为 Any 避免 SDK 版本符号直接暴露。
        var interaction: Any?
        var current = ConnectionsHomeReservedRegions.unavailable
        var expectedSize: CGSize = .zero
        var onUpdate: (ConnectionsHomeReservedRegions) -> Void

        init(onUpdate: @escaping (ConnectionsHomeReservedRegions) -> Void) { self.onUpdate = onUpdate }

        func publish(from view: UIView) {
#if compiler(>=6.4)
            // 保留区查询需要 iOS 27.1 SDK（Xcode 27.2 / Swift 6.4）。更早的工具链
            // 没有这些符号，探针保持 unavailable，布局回落到宽度驱动的三模式。
            guard #available(iOS 27.1, *) else { return }
            let probeBounds = view.bounds
            var divisionFrames: [CGRect] = []
            for region in view.reservedRegions(kind: .division) where region.isActive {
                divisionFrames.append(region.frame)
            }
            var occlusionFrames: [CGRect] = []
            for region in view.reservedRegions(kind: .occlusion) where region.isActive {
                occlusionFrames.append(region.frame)
            }
            let next = ConnectionsHomeReservedRegions.normalized(probeBounds: probeBounds,
                                                                 containerSize: expectedSize,
                                                                 divisionFrames: divisionFrames,
                                                                 occlusionFrames: occlusionFrames)
            if next != current {
                current = next
                onUpdate(next)
            }
#endif
        }
    }

    func makeCoordinator() -> Coordinator {
        Coordinator { [binding = $regions] update in binding.wrappedValue = update }
    }

    func makeUIView(context: Context) -> UIView {
        context.coordinator.expectedSize = containerSize
        let view = ProbeView()
        view.isUserInteractionEnabled = false
        view.onObservation = { [weak coordinator = context.coordinator, weak view] in
            guard let coordinator, let view else { return }
            coordinator.publish(from: view)
        }
#if compiler(>=6.4)
        if #available(iOS 27.1, *) {
            // 铰链状态变化时立即重新查询 reserved regions（两者通常伴随更新）。
            let interaction = UIHingeInteraction { [weak coordinator = context.coordinator, weak view] _, _ in
                guard let coordinator, let view else { return }
                view.setNeedsLayout()
                coordinator.publish(from: view)
            }
            context.coordinator.interaction = interaction
            view.addInteraction(interaction)
        }
#endif
        return view
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        context.coordinator.onUpdate = { [binding = $regions] update in binding.wrappedValue = update }
        let sizeChanged = context.coordinator.expectedSize != containerSize
        context.coordinator.expectedSize = containerSize
        if sizeChanged { uiView.setNeedsLayout() }
    }
}

// MARK: - SwiftUI 入口

/// Connections Home 专用布局读取器：测量窗口几何 + 观测系统保留区，
/// 把解析好的 `ConnectionsHomeLayoutPlan` 交给内容闭包。放在页面最外层，
/// 内部探针不参与命中测试与无障碍。
///
/// 典型用法（`ProfileListView` 集成示意）：
///
///     ConnectionsHomeLayoutReader { plan in
///         List { ... }
///             .padding(.top, plan.occlusionInsets.top)
///             .padding(.leading, plan.occlusionInsets.leading)
///             .padding(.trailing, plan.occlusionInsets.trailing)
///             .frame(maxWidth: plan.contentMaxWidth)
///     }
///
/// iOS 27.1+ 且系统给出有效 division region 时，`plan.division` 携带真实铰链
/// 分界（轴向 + 容器坐标 + 已验证 frame）；其余情况（低版本、未折叠、校验
/// 失败）`division == nil`，布局按纯几何的 regular/compact 安全降级，不做
/// 任何固定百分比的假想拆分。
struct ConnectionsHomeLayoutReader<Content: View>: View {
    @ViewBuilder let content: (ConnectionsHomeLayoutPlan) -> Content

    @State private var regions = ConnectionsHomeReservedRegions.unavailable

    var body: some View {
        GeometryReader { proxy in
            let geometry = ConnectionsHomeGeometry(proxy)
            content(ConnectionsHomeLayout.resolve(geometry: geometry, regions: regions))
                .background(
                    ConnectionsHomeReservedRegionProbe(
                        regions: $regions,
                        containerSize: CGSize(width: geometry.width, height: geometry.height)
                    )
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
                )
        }
        // GeometryReader has no intrinsic size. Give it the full proposed scene area so
        // an initial zero-sized measurement cannot leave the reader collapsed after rotation.
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}
