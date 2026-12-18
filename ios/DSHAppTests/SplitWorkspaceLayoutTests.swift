import Foundation
import SwiftUI
import Testing
@testable import DSHApp

struct SplitWorkspaceLayoutTests {
    @Test func designedProportionsWithoutInsetsOrGap() {
        let layout = SplitWorkspaceLayout(size: CGSize(width: 390, height: 844), safeArea: EdgeInsets(), gap: 0)
        #expect(layout.main == CGRect(x: 97.5, y: 211, width: 292.5, height: 633))
        #expect(layout.topStrip == CGRect(x: 0, y: 0, width: 390, height: 211))
        #expect(layout.slots.count == 3)
        #expect(layout.slots[0] == CGRect(x: 0, y: 211, width: 97.5, height: 211))
        #expect(layout.slots[1] == CGRect(x: 0, y: 422, width: 97.5, height: 211))
        #expect(layout.slots[2] == CGRect(x: 0, y: 633, width: 97.5, height: 211))
        // 三个小窗高度之和恰好等于主窗高度。
        #expect(layout.slots.map(\.height).reduce(0, +) == layout.main.height)
        #expect(layout.main.maxY == layout.size.height)
        #expect(layout.slots[2].maxY == layout.main.maxY)
    }

    @Test func safeAreaAndSixPointGapsAreSubtractedFromTheBaseGrid() {
        let insets = EdgeInsets(top: 59, leading: 0, bottom: 34, trailing: 0)
        let layout = SplitWorkspaceLayout(size: CGSize(width: 390, height: 844), safeArea: insets)
        let area = layout.usable
        #expect(area == CGRect(x: 0, y: 59, width: 390, height: 751))

        #expect(abs(layout.topStrip.height - (area.height * 0.25 - 6)) < 0.0001)
        #expect(abs(layout.main.width - (area.width * 0.75 - 6)) < 0.0001)
        #expect(abs(layout.main.height - (area.height * 0.75 - 6)) < 0.0001)
        #expect(abs(layout.slots[0].width - (area.width * 0.25 - 6)) < 0.0001)
        #expect(abs(layout.slots[0].height - (area.height * 0.25 - 6)) < 0.0001)

        #expect(abs(layout.main.minX - layout.slots[0].maxX - 6) < 0.0001)
        #expect(abs(layout.main.minY - layout.topStrip.maxY - 6) < 0.0001)
        for index in 1..<layout.slots.count {
            #expect(abs(layout.slots[index].minY - layout.slots[index - 1].maxY - 6) < 0.0001)
        }
        #expect(abs(layout.main.maxY - layout.slots[2].maxY) < 0.0001)
        #expect(abs(layout.main.maxX - (area.maxX - 6)) < 0.0001)
        #expect(abs(layout.main.maxY - (area.maxY - 6)) < 0.0001)
        #expect(abs(layout.slots[0].minY - (area.minY + area.height * 0.25)) < 0.0001)
        #expect(layout.slots.allSatisfy { $0.width > 0 && $0.height > 0 })
        // 每个窗口都留在安全区内，互不重叠。
        let windows = [layout.main] + layout.slots
        #expect(windows.allSatisfy { area.insetBy(dx: -0.001, dy: -0.001).contains($0) })
        for a in windows.indices {
            for b in windows.indices where b > a { #expect(!windows[a].intersects(windows[b])) }
        }
        #expect(layout.topStrip.intersection(layout.main).isEmpty)
        #expect(layout.topStrip.intersection(layout.slots[0]).isEmpty)
    }

    @Test func scalingPreservesTheOriginalViewportAspectRatio() {
        let base = CGSize(width: 390, height: 751)
        let mainTarget = CGSize(width: 286.5, height: 557.25)
        let slotTarget = CGSize(width: 91.5, height: 181.75)

        let mainScale = SplitWorkspaceLayout.scale(fitting: mainTarget, content: base)
        #expect(mainScale == min(mainTarget.width / base.width, mainTarget.height / base.height))
        #expect(mainScale < 1)
        #expect(base.width * mainScale <= mainTarget.width + 0.001)
        #expect(base.height * mainScale <= mainTarget.height + 0.001)

        let slotScale = SplitWorkspaceLayout.scale(fitting: slotTarget, content: base)
        #expect(slotScale < mainScale)
        #expect(base.width * slotScale <= slotTarget.width + 0.001)
        #expect(base.height * slotScale <= slotTarget.height + 0.001)

        #expect(SplitWorkspaceLayout.scale(fitting: .zero, content: base) == 0)
        #expect(SplitWorkspaceLayout.scale(fitting: mainTarget, content: .zero) == 0)
        #expect(SplitWorkspaceLayout.scale(fitting: CGSize(width: 5000, height: 5000), content: base) <= 1)
    }

    @Test func coveringScaleAlwaysFillsTheWindowWithoutBlackBars() {
        let base = CGSize(width: 1194, height: 810)
        for target in [CGSize(width: 889.5, height: 601.5), CGSize(width: 292.5, height: 196.5)] {
            let cover = SplitWorkspaceLayout.covering(fitting: target, content: base)
            #expect(cover > 0)
            // 留一点 bleed 吸收取整误差；覆盖两个方向，不再出现黑边。
            #expect(base.width * cover >= target.width)
            #expect(base.height * cover >= target.height)
            #expect(cover <= max(target.width / base.width, target.height / base.height) * 1.01)
        }
        #expect(SplitWorkspaceLayout.covering(fitting: .zero, content: base) == 0)
        #expect(SplitWorkspaceLayout.covering(fitting: .zero, content: .zero) == 0)
        #expect(SplitWorkspaceLayout.covering(fitting: CGSize(width: 200, height: 300), content: CGSize(width: 390, height: 751)) >= 300.0 / 751.0)
    }

    @Test func cornerSwipeOnlyStartsInTheTopRightCorner() {
        let size = CGSize(width: 390, height: 751)
        #expect(SplitToggleGesture.isCornerStart(CGPoint(x: 380, y: 10), in: size))
        #expect(SplitToggleGesture.isCornerStart(CGPoint(x: 330, y: 0), in: size))
        // 左边缘是返回手势区域，不会被右上角轻划抢占。
        #expect(!SplitToggleGesture.isCornerStart(CGPoint(x: 40, y: 10), in: size))
        #expect(!SplitToggleGesture.isCornerStart(CGPoint(x: 380, y: 400), in: size))
        #expect(!SplitToggleGesture.isCornerStart(CGPoint(x: 300, y: 10), in: size))
        #expect(!SplitToggleGesture.isCornerStart(CGPoint(x: 400, y: 10), in: size))
    }

    @Test func leftwardFlickTogglesButScrollDoesNot() {
        #expect(SplitToggleGesture.isToggle(CGSize(width: -40, height: 4)))
        #expect(!SplitToggleGesture.isToggle(CGSize(width: 40, height: 0)))
        #expect(!SplitToggleGesture.isToggle(CGSize(width: -4, height: 60)))
        #expect(!SplitToggleGesture.isToggle(CGSize(width: -12, height: 0)))
    }
}
