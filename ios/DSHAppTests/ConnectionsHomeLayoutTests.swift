import Testing
import CoreGraphics
import SwiftUI
@testable import DSHApp

@Suite("Connections Home layout")
struct ConnectionsHomeLayoutTests {
    // MARK: - 模式判定：820/520，无固定 50%

    @Test func regularWindowCapsContentAt820() {
        let plan = ConnectionsHomeLayout.resolve(
            geometry: ConnectionsHomeGeometry(width: 951, height: 669),
            regions: .unavailable
        )
        #expect(plan.mode == .regular)
        #expect(plan.contentMaxWidth == 820)
    }

    @Test func exactly820WideStaysRegular() {
        let plan = ConnectionsHomeLayout.resolve(
            geometry: ConnectionsHomeGeometry(width: 820, height: 900),
            regions: .unavailable
        )
        #expect(plan.mode == .regular)
        #expect(plan.contentMaxWidth == 820)
    }

    @Test func narrowWindowGoesCompactWith520Cap() {
        let plan = ConnectionsHomeLayout.resolve(
            geometry: ConnectionsHomeGeometry(width: 466, height: 678),
            regions: .unavailable
        )
        #expect(plan.mode == .compact)
        #expect(plan.contentMaxWidth == 466) // min(520, 466)
    }

    @Test func shortWindowGoesCompactEvenWhenWide() {
        let plan = ConnectionsHomeLayout.resolve(
            geometry: ConnectionsHomeGeometry(width: 900, height: 400),
            regions: .unavailable
        )
        #expect(plan.mode == .compact)
        #expect(plan.contentMaxWidth == 520)
    }

    @Test func unmatchedGeometryYieldsZeroPlanBeforeFirstLayout() {
        // 首次布局前几何为 0：模式按 compact 收敛、宽度为 0，由调用方按“未布局”处理。
        let plan = ConnectionsHomeLayout.resolve(
            geometry: ConnectionsHomeGeometry(),
            regions: .unavailable
        )
        #expect(plan.mode == .compact)
        #expect(plan.contentMaxWidth == 0)
        #expect(plan.contentBounds == .zero)
    }

    // MARK: - 坐标转换

    @Test func divisionFrameIsConvertedIntoContainerCoordinates() {
        // 探针有偏移（12, 34）时，region frame 必须平移进容器坐标。
        let regions = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(x: 12, y: 34, width: 400, height: 800),
            containerSize: CGSize(width: 400, height: 800),
            divisionFrames: [CGRect(x: 180, y: 0, width: 2, height: 800)],
            occlusionFrames: []
        )
        let division = regions.division
        #expect(division != nil)
        #expect(division?.axis == .vertical)
        #expect(division?.coordinate == 193) // 180 + 2/2 + 12
        #expect(division?.frame == CGRect(x: 192, y: 34, width: 2, height: 800))
    }

    @Test func horizontalDivisionUsesMidY() {
        let regions = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(x: 0, y: 0, width: 400, height: 800),
            containerSize: CGSize(width: 400, height: 800),
            divisionFrames: [CGRect(x: 0, y: 500, width: 400, height: 2)],
            occlusionFrames: []
        )
        let division = regions.division
        #expect(division?.axis == .horizontal)
        #expect(division?.coordinate == 501)
        #expect(division?.frame == CGRect(x: 0, y: 500, width: 400, height: 2))
    }

    // MARK: - 安全降级

    @Test func nonFiniteFramesAreRejected() {
        let regions = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(x: CGFloat.nan, y: 0, width: 400, height: 800),
            containerSize: CGSize(width: 400, height: 800),
            divisionFrames: [],
            occlusionFrames: []
        )
        #expect(regions == .unavailable)

        let badDivision = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(x: 0, y: 0, width: 400, height: 800),
            containerSize: CGSize(width: 400, height: 800),
            divisionFrames: [CGRect(x: 100, y: 0, width: CGFloat.infinity, height: 800)],
            occlusionFrames: []
        )
        #expect(badDivision.division == nil)
        #expect(badDivision.occlusionInsets == .zero)
    }

    @Test func probeSizeMismatchDegradesEverything() {
        // 探针与容器尺寸偏差超过 ±1pt：坐标一致性失败，整体降级。
        let regions = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(x: 0, y: 0, width: 380, height: 800),
            containerSize: CGSize(width: 400, height: 800),
            divisionFrames: [CGRect(x: 100, y: 0, width: 2, height: 800)],
            occlusionFrames: [CGRect(x: 370, y: 0, width: 30, height: 100)]
        )
        #expect(regions == .unavailable)
    }

    @Test func edgeHuggingDivisionLineIsIgnored() {
        // 分界线贴边或越界时不算真实分界，不做假想拆分。
        let atLeading = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(x: 0, y: 0, width: 400, height: 800),
            containerSize: CGSize(width: 400, height: 800),
            divisionFrames: [CGRect(x: -1, y: 0, width: 2, height: 800)], // midX = 0
            occlusionFrames: []
        )
        #expect(atLeading.division == nil)

        let outside = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(x: 0, y: 0, width: 400, height: 800),
            containerSize: CGSize(width: 400, height: 800),
            divisionFrames: [CGRect(x: 400, y: 0, width: 2, height: 800)], // midX = 401
            occlusionFrames: []
        )
        #expect(outside.division == nil)
    }

    @Test func emptyOrNonIntersectingDivisionFramesAreDropped() {
        let zeroSize = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(x: 0, y: 0, width: 400, height: 800),
            containerSize: CGSize(width: 400, height: 800),
            divisionFrames: [CGRect(x: 100, y: 0, width: 0, height: 800)],
            occlusionFrames: []
        )
        #expect(zeroSize.division == nil)

        let noIntersection = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(x: 0, y: 0, width: 400, height: 800),
            containerSize: CGSize(width: 400, height: 800),
            divisionFrames: [CGRect(x: 500, y: 0, width: 2, height: 800)],
            occlusionFrames: []
        )
        #expect(noIntersection.division == nil)
    }

    @Test func largestValidDivisionFrameWins() {
        let regions = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(x: 0, y: 0, width: 400, height: 800),
            containerSize: CGSize(width: 400, height: 800),
            divisionFrames: [
                CGRect(x: 100, y: 0, width: 2, height: 800),  // 面积 1600
                CGRect(x: 300, y: 0, width: 4, height: 800),  // 面积 3200
            ],
            occlusionFrames: []
        )
        #expect(regions.division?.coordinate == 302)
    }

    @Test func occlusionInsetsAggregateEdgeTouchingRegionsOnly() {
        let regions = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(x: 0, y: 0, width: 400, height: 800),
            containerSize: CGSize(width: 400, height: 800),
            divisionFrames: [],
            occlusionFrames: [
                CGRect(x: 0, y: 100, width: 30, height: 10),     // 贴左边 → leading 30
                CGRect(x: 0, y: 200, width: 50, height: 10),     // 贴左边 → leading 取最大 50
                CGRect(x: 380, y: 300, width: 20, height: 200),  // 贴右边 → trailing 20
                CGRect(x: 100, y: 300, width: 50, height: 50),   // 浮在中部 → 不计
                CGRect(x: 0, y: 790, width: 20, height: 10),     // 贴底边 → bottom 10
            ]
        )
        #expect(regions.occlusionInsets == ConnectionsHomeEdgeInsets(top: 0, leading: 50, bottom: 10, trailing: 20))
    }

    @Test func coveringWindowDoesNotBecomeFourEdgeInsets() {
        // Another Stage Manager window covering the app is not four edge toolbars.
        let regions = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(x: 0, y: 0, width: 400, height: 800),
            containerSize: CGSize(width: 400, height: 800),
            divisionFrames: [],
            occlusionFrames: [CGRect(x: -200, y: -100, width: 1000, height: 1200)]
        )
        let clamped = regions.occlusionInsets.clamped(maxWidth: 400, maxHeight: 800)
        #expect(clamped == .zero)
    }

    @Test func stageManagerToolbarAndDockReserveOnlyTheirOwnEdges() {
        let size = CGSize(width: 834, height: 898)
        let regions = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(origin: .zero, size: size), containerSize: size,
            divisionFrames: [], occlusionFrames: [
                CGRect(x: 0, y: 0, width: 834, height: 32),
                CGRect(x: 0, y: 850, width: 834, height: 48)
            ])
        #expect(regions.occlusionInsets == ConnectionsHomeEdgeInsets(top: 32, bottom: 48))
        let resolved = ConnectionsHomeLayout.resolve(geometry: .init(width: 834, height: 898), regions: regions)
        #expect(resolved.viewportBounds == CGRect(x: 0, y: 32, width: 834, height: 818))
    }

    @Test func resizingDiscardsRegionsFromPreviousWindowSize() {
        let oldSize = CGSize(width: 834, height: 898)
        let regions = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(origin: .zero, size: oldSize), containerSize: oldSize,
            divisionFrames: [], occlusionFrames: [CGRect(x: 0, y: 0, width: 834, height: 32)])
        let newPlan = ConnectionsHomeLayout.resolve(geometry: .init(width: 375, height: 530), regions: regions)
        #expect(newPlan.viewportBounds == CGRect(x: 0, y: 0, width: 375, height: 530))
        #expect(ConnectionsHomeLayout.workspace(plan: newPlan, innerScreen: false, regularWideScreen: true).mode == .compact)
    }

    // MARK: - 解析与分界取侧

    @Test func contentBoundsRemovesOcclusionInsets() {
        var regions = ConnectionsHomeReservedRegions.unavailable
        regions.occlusionInsets = ConnectionsHomeEdgeInsets(top: 10, leading: 30, bottom: 5, trailing: 20)
        let plan = ConnectionsHomeLayout.resolve(
            geometry: ConnectionsHomeGeometry(width: 400, height: 800),
            regions: regions
        )
        #expect(plan.contentBounds == CGRect(x: 30, y: 10, width: 350, height: 785))
    }

    @Test func resolvePicksWiderSideOfVerticalDivision() {
        var regions = ConnectionsHomeReservedRegions.unavailable
        regions.division = ConnectionsHomeDivisionLine(
            axis: .vertical, coordinate: 193, frame: CGRect(x: 192, y: 0, width: 2, height: 800)
        )
        let plan = ConnectionsHomeLayout.resolve(
            geometry: ConnectionsHomeGeometry(width: 400, height: 800),
            regions: regions
        )
        // 完整排除 192...194 保留带；左 192 < 右 206 → 取右侧。
        #expect(plan.contentBounds == CGRect(x: 194, y: 0, width: 206, height: 800))
    }

    @Test func resolvePicksTallerSideOfHorizontalDivision() {
        var regions = ConnectionsHomeReservedRegions.unavailable
        regions.division = ConnectionsHomeDivisionLine(
            axis: .horizontal, coordinate: 600, frame: CGRect(x: 0, y: 599, width: 400, height: 2)
        )
        let plan = ConnectionsHomeLayout.resolve(
            geometry: ConnectionsHomeGeometry(width: 400, height: 800),
            regions: regions
        )
        // 排除完整保留带：上侧 599 > 下侧 199 → 取上侧。
        #expect(plan.contentBounds == CGRect(x: 0, y: 0, width: 400, height: 599))
    }

    @Test func noDivisionKeepsFullBoundsWithoutFakeSplit() {
        // 没有可用分界时直接用完整区域，绝不回退到 50% 假想拆分。
        let plan = ConnectionsHomeLayout.resolve(
            geometry: ConnectionsHomeGeometry(width: 800, height: 800),
            regions: .unavailable
        )
        #expect(plan.division == nil)
        #expect(plan.contentBounds == CGRect(x: 0, y: 0, width: 800, height: 800))
    }

    @Test func divisionOutsideContentBoundsIsIgnoredInResolve() {
        var regions = ConnectionsHomeReservedRegions.unavailable
        regions.division = ConnectionsHomeDivisionLine(
            axis: .vertical, coordinate: 500, frame: CGRect(x: 499, y: 0, width: 2, height: 800)
        )
        regions.occlusionInsets = ConnectionsHomeEdgeInsets(leading: 100)
        let plan = ConnectionsHomeLayout.resolve(
            geometry: ConnectionsHomeGeometry(width: 400, height: 800),
            regions: regions
        )
        // 分界线（x=500）在去除遮挡后的内容区（100..400）之外 → 沿用原区域。
        #expect(plan.contentBounds == CGRect(x: 100, y: 0, width: 300, height: 800))
    }

    @Test func largerSideBoundsRejectsEmptyAndOutOfRangeLines() {
        let bounds = CGRect(x: 0, y: 0, width: 400, height: 800)
        let outside = ConnectionsHomeDivisionLine(
            axis: .vertical, coordinate: 500, frame: CGRect(x: 499, y: 0, width: 2, height: 800)
        )
        #expect(ConnectionsHomeLayout.largerSideBounds(of: bounds, division: outside) == nil)

        let empty = CGRect.zero
        let inside = ConnectionsHomeDivisionLine(
            axis: .vertical, coordinate: 100, frame: CGRect(x: 99, y: 0, width: 2, height: 800)
        )
        #expect(ConnectionsHomeLayout.largerSideBounds(of: empty, division: inside) == nil)
    }

    // MARK: - 几何输入

    @Test func geometryAppliesSafeAreaInsets() {
        let geometry = ConnectionsHomeGeometry(width: 400, height: 800,
                                               leading: 20, trailing: 30, top: 10, bottom: 40)
        #expect(geometry.availableWidth == 350)
        #expect(geometry.availableHeight == 750)
        #expect(geometry.isLaidOut)
        #expect(ConnectionsHomeGeometry().isLaidOut == false)
    }

    @Test func safeAreaInsetsAreNotSubtractedTwice() {
        // GeometryProxy.size already describes the safe content region.
        let geometry = ConnectionsHomeGeometry(width: 560, height: 900, leading: 20, trailing: 40)
        let plan = ConnectionsHomeLayout.resolve(geometry: geometry, regions: .unavailable)
        #expect(plan.mode == .regular)
        #expect(plan.contentMaxWidth == 560)
        #expect(plan.viewportBounds == CGRect(x: 0, y: 0, width: 560, height: 900))
    }

    @Test func edgeInsetsClampNeverExceedsDimension() {
        let insets = ConnectionsHomeEdgeInsets(top: 900, leading: 600, bottom: -5, trailing: 0)
        let clamped = insets.clamped(maxWidth: 400, maxHeight: 800)
        #expect(clamped.top == 800)
        #expect(clamped.leading == 400)
        #expect(clamped.bottom == 0)
        #expect(clamped.trailing == 0)
    }

    // MARK: - 端到端管线（规范化 → 解析）

    @Test func pipelineFromProbeFramesToPlan() {
        // 探针带偏移，模拟真实层级：容器内嵌一个不在原点的探针。
        let regions = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(x: 12, y: 34, width: 400, height: 800),
            containerSize: CGSize(width: 400, height: 800),
            divisionFrames: [CGRect(x: 180, y: 0, width: 2, height: 800)],
            occlusionFrames: [CGRect(x: 368, y: 300, width: 32, height: 200)]
        )
        let geometry = ConnectionsHomeGeometry(width: 400, height: 800)
        let plan = ConnectionsHomeLayout.resolve(geometry: geometry, regions: regions)
        #expect(plan.mode == .compact) // 可用宽 400 < 520
        #expect(plan.contentMaxWidth == 400)
        #expect(plan.division?.coordinate == 193)
        // 遮挡后内容区右缘 380：排除完整折痕后，左 192 > 右 186。
        #expect(plan.contentBounds == CGRect(x: 0, y: 0, width: 192, height: 800))
    }

    // MARK: - 实际工作区模式（ProfileListView 调用相同纯函数）

    private func plan(width: CGFloat, height: CGFloat,
                      division: CGRect? = nil) -> ConnectionsHomeLayoutPlan {
        let size = CGSize(width: width, height: height)
        let regions = ConnectionsHomeReservedRegions.normalized(
            probeBounds: CGRect(origin: .zero, size: size), containerSize: size,
            divisionFrames: division.map { [$0] } ?? [], occlusionFrames: [])
        return ConnectionsHomeLayout.resolve(
            geometry: ConnectionsHomeGeometry(width: width, height: height), regions: regions)
    }

    @Test func outerScreenRemainsCompactEvenWithWideWindow() {
        let workspace = ConnectionsHomeLayout.workspace(plan: plan(width: 951, height: 669), innerScreen: false)
        #expect(workspace.mode == .compact)
        #expect(workspace.bounds == CGRect(x: 0, y: 0, width: 951, height: 669))
    }

    @Test func iPadWideWindowUsesDualPane() {
        let wide = ConnectionsHomeLayout.workspace(plan: plan(width: 1073, height: 676),
                                                   innerScreen: false, regularWideScreen: true)
        let windowed = ConnectionsHomeLayout.workspace(plan: plan(width: 417, height: 676),
                                                       innerScreen: false, regularWideScreen: true)
        #expect(wide.mode == .expandedDualPane)
        #expect(wide.sidebarWidth == 340)
        #expect(wide.detailWidth == 669)
        #expect(wide.horizontalPadding == 24)
        #expect(windowed.mode == .compact)
    }

    @Test func systemWindowUsesItsOwnSizeInsteadOfInnerDisplaySize() {
        let narrow = ConnectionsHomeLayout.workspace(plan: plan(width: 466, height: 678), innerScreen: true)
        let boundary = ConnectionsHomeLayout.workspace(plan: plan(width: 520, height: 420), innerScreen: true)
        let belowWidth = ConnectionsHomeLayout.workspace(plan: plan(width: 519.9, height: 420), innerScreen: true)
        let belowHeight = ConnectionsHomeLayout.workspace(plan: plan(width: 520, height: 419.9), innerScreen: true)
        #expect(narrow.mode == .compact)
        #expect(narrow.bounds.width == 466)
        #expect(boundary.mode == .expandedDualPane)
        #expect(boundary.sidebarWidth == 170)
        #expect(boundary.detailWidth == 302)
        #expect(boundary.horizontalPadding == 16)
        #expect(boundary.sidebarWidth + boundary.columnGap + boundary.detailWidth + boundary.horizontalPadding * 2 == 520)
        #expect(belowWidth.mode == .compact)
        #expect(belowHeight.mode == .compact)
    }

    @Test func rotatedInnerSideSafeAreaStillKeepsTwoColumns() {
        // 669pt inner display rotated to the side-toolbar edge can expose 545–587pt.
        for width in [587.0, 545.0] {
            let rotated = ConnectionsHomeLayout.workspace(plan: plan(width: width, height: 773), innerScreen: true)
            #expect(rotated.mode == .expandedDualPane)
            #expect(rotated.sidebarWidth >= 170)
            #expect(rotated.detailWidth >= 300)
            #expect(rotated.horizontalPadding == 16)
            #expect(rotated.sidebarWidth + rotated.columnGap + rotated.detailWidth + rotated.horizontalPadding * 2 <= width)
            // 两列必须精确填满容器，多出的宽度会让 HStack 居中并把内容整体推离左边距。
            #expect(abs(rotated.sidebarWidth + rotated.columnGap + rotated.detailWidth + rotated.horizontalPadding * 2 - width) < 0.001)
        }
    }

    @Test func verticalHingeColumnsUseEntireBandWithTwelvePointClearance() {
        let workspace = ConnectionsHomeLayout.workspace(
            plan: plan(width: 800, height: 700, division: CGRect(x: 330, y: 0, width: 8, height: 700)),
            innerScreen: true)
        #expect(workspace.mode == .hingeAwareDualPane)
        #expect(workspace.sidebarWidth == 294) // 330 - 24 outer - 12 clearance
        #expect(workspace.detailWidth == 426) // 800 - 338 - 24 outer - 12 clearance
        #expect(workspace.columnGap == 32) // 8 physical + 2 * 12 clearance
        #expect(workspace.sidebarWidth + workspace.columnGap + workspace.detailWidth + 48 == 800)
        #expect(workspace.allowsInlineEditing)
    }

    @Test func narrowHingeSideCannotFallBackToOrdinaryDualPane() {
        // 总宽足以普通双栏，但左物理区域不足；右侧紧凑窗口不能跨过 150...158。
        let workspace = ConnectionsHomeLayout.workspace(
            plan: plan(width: 720, height: 700, division: CGRect(x: 150, y: 0, width: 8, height: 700)),
            innerScreen: true)
        #expect(workspace.mode == .compact)
        #expect(workspace.bounds == CGRect(x: 170, y: 0, width: 550, height: 700))
        #expect(!workspace.allowsInlineEditing)
    }

    @Test func physicalPaneMinimumsHaveExactBoundaries() {
        let accepted = ConnectionsHomeLayout.workspace(
            plan: plan(width: 796, height: 700, division: CGRect(x: 400, y: 0, width: 40, height: 700)),
            innerScreen: true)
        let tooSmall = ConnectionsHomeLayout.workspace(
            plan: plan(width: 795.9, height: 700, division: CGRect(x: 400, y: 0, width: 40, height: 700)),
            innerScreen: true)
        let narrowLeft = ConnectionsHomeLayout.workspace(
            plan: plan(width: 700, height: 700, division: CGRect(x: 225.9, y: 0, width: 8, height: 700)),
            innerScreen: true)
        #expect(accepted.mode == .hingeAwareDualPane)
        #expect(accepted.detailWidth == 320)
        #expect(tooSmall.mode == .compact)
        #expect(narrowLeft.mode == .compact)
    }

    @Test func horizontalHingeKeepsFullScreenColumnsAndInsetDetailBelowFold() {
        let workspace = ConnectionsHomeLayout.workspace(
            plan: plan(width: 900, height: 700, division: CGRect(x: 0, y: 260, width: 900, height: 12)),
            innerScreen: true)
        #expect(workspace.mode == .expandedDualPane)
        #expect(workspace.bounds == CGRect(x: 0, y: 0, width: 900, height: 700))
        #expect(workspace.detailTopInset == 284)
        #expect(workspace.allowsInlineEditing)
    }

    @Test func horizontalHingeInsetFollowsRealFoldBand() {
        let top = ConnectionsHomeLayout.workspace(
            plan: plan(width: 900, height: 700, division: CGRect(x: 0, y: 430, width: 900, height: 12)),
            innerScreen: true)
        let short = ConnectionsHomeLayout.workspace(
            plan: plan(width: 900, height: 400, division: CGRect(x: 0, y: 200, width: 900, height: 8)),
            innerScreen: true)
        #expect(top.bounds == CGRect(x: 0, y: 0, width: 900, height: 700))
        #expect(top.detailTopInset == 454)
        #expect(top.mode == .expandedDualPane)
        #expect(short.mode == .compact)
        #expect(short.bounds == CGRect(x: 0, y: 0, width: 900, height: 400))
    }

    @Test func horizontalMinimumHeightUsesFullScene() {
        let at = ConnectionsHomeLayout.workspace(
            plan: plan(width: 900, height: 420, division: CGRect(x: 0, y: 206, width: 900, height: 8)),
            innerScreen: true)
        let below = ConnectionsHomeLayout.workspace(
            plan: plan(width: 900, height: 419.8, division: CGRect(x: 0, y: 205.9, width: 900, height: 8)),
            innerScreen: true)
        #expect(at.mode == .expandedDualPane)
        #expect(at.bounds.height == 420)
        #expect(below.mode == .compact)
    }

    @Test func keyboardHeightChangeDoesNotRecreateInlineEditor() {
        let shortPlan = plan(width: 867, height: 280)
        #expect(ConnectionsHomeLayout.workspace(plan: shortPlan, innerScreen: true).mode == .compact)
        #expect(ConnectionsHomeLayout.workspace(plan: shortPlan, innerScreen: true, keepEditorSplit: true).mode == .expandedDualPane)
        #expect(ConnectionsHomeLayout.workspace(plan: plan(width: 450, height: 280), innerScreen: true,
                                               keepEditorSplit: true).mode == .compact)
    }

    @Test func safeAreaAndOcclusionUseContainerCoordinatesWithoutDoubleSubtracting() {
        var regions = ConnectionsHomeReservedRegions.unavailable
        regions.occlusionInsets = ConnectionsHomeEdgeInsets(top: 10, leading: 30, bottom: 5, trailing: 20)
        regions.division = ConnectionsHomeDivisionLine(axis: .vertical, coordinate: 334,
                                                      frame: CGRect(x: 330, y: 0, width: 8, height: 700))
        let plan = ConnectionsHomeLayout.resolve(
            geometry: ConnectionsHomeGeometry(width: 800, height: 700, leading: 20, trailing: 40,
                                               top: 24, bottom: 34), regions: regions)
        let workspace = ConnectionsHomeLayout.workspace(plan: plan, innerScreen: true)
        // GeometryReader's size is already safe-area adjusted; only local occlusion is removed.
        #expect(plan.viewportBounds == CGRect(x: 30, y: 10, width: 750, height: 685))
        #expect(workspace.mode == .hingeAwareDualPane)
        #expect(workspace.sidebarWidth == 264)
        #expect(workspace.detailWidth == 406)
        #expect(workspace.bounds.minX + 24 + workspace.sidebarWidth == 318) // foldMin - 12
        #expect(workspace.bounds.minX + 24 + workspace.sidebarWidth + workspace.columnGap == 350)
    }

    @Test func accessibilityTextUsesRoomierPanesOrSafeCompactFallback() {
        let narrow = ConnectionsHomeLayout.workspace(plan: plan(width: 600, height: 700),
                                                     innerScreen: true, accessibilityText: true)
        let wide = ConnectionsHomeLayout.workspace(plan: plan(width: 951, height: 669),
                                                   innerScreen: true, accessibilityText: true)
        let folded = ConnectionsHomeLayout.workspace(
            plan: plan(width: 720, height: 700, division: CGRect(x: 250, y: 0, width: 8, height: 700)),
            innerScreen: true, accessibilityText: true)
        #expect(narrow.mode == .compact)
        #expect(wide.mode == .expandedDualPane)
        #expect(wide.sidebarWidth >= 230 && wide.detailWidth >= 360)
        #expect(folded.mode == .compact)
        #expect(folded.bounds.minX == 270)
    }

    @Test func rotationAndWindowResizingRecomputeFromCurrentRegion() {
        let before = ConnectionsHomeLayout.workspace(
            plan: plan(width: 800, height: 700, division: CGRect(x: 330, y: 0, width: 8, height: 700)),
            innerScreen: true)
        let after = ConnectionsHomeLayout.workspace(plan: plan(width: 466, height: 678), innerScreen: true)
        #expect(before.mode == .hingeAwareDualPane)
        #expect(after.mode == .compact)
        #expect(after.bounds == CGRect(x: 0, y: 0, width: 466, height: 678))
        #expect(after.columnGap == 0)
    }

    #if canImport(UIKit)
    // MARK: - ProfileListView 可调用性

    @Test func profileListViewStyleAPISurfaceCompiles() {
        // 模拟 ProfileListView 的接入方式：读取器闭包 + 计划字段直接驱动排布。
        let reader = ConnectionsHomeLayoutReader { plan in
            List {
                Text("\(plan.mode) \(plan.contentMaxWidth)")
                    .padding(.top, plan.occlusionInsets.top)
                    .padding(.leading, plan.occlusionInsets.leading)
                    .padding(.trailing, plan.occlusionInsets.trailing)
                    .frame(maxWidth: plan.contentMaxWidth)
            }
        }
        _ = reader
    }
    #endif
}
