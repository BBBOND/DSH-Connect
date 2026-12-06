import Foundation
import Testing
@testable import DSHApp

struct WebControlsPlacementTests {
    @Test func defaultPlacementClearsThePageHeader() {
        let offset = WebControlsPlacement.offset(fraction: WebControlsPlacement.defaultFraction, height: 763)
        #expect(offset > 100 && offset < 250)
    }

    @Test func movingTracksTheFingerAndClampsAtBothEdges() {
        let moved = WebControlsPlacement.movedFraction(from: 0.2, translation: 120, height: 763)
        #expect(abs(WebControlsPlacement.offset(fraction: moved, height: 763) - WebControlsPlacement.offset(fraction: 0.2, height: 763) - 120) < 0.01)
        #expect(WebControlsPlacement.movedFraction(from: 0.2, translation: 10000, height: 763) == 1)
        #expect(WebControlsPlacement.movedFraction(from: 0.2, translation: -10000, height: 763) == 0)
    }

    @Test(arguments: [CGFloat(60), 120, 370, 763, 1100])
    func rotationAndSmallWindowsHaveFiniteNonnegativeOffsets(_ height: CGFloat) {
        let position = WebControlsPlacement.offset(fraction: 0.9, height: height)
        #expect(position.isFinite && position >= 0)
        #expect(position <= max(0, height - 104))
        #expect(WebControlsPlacement.movedFraction(from: 0.2, translation: 30, height: height).isFinite)
    }

    @Test func invalidStoredPositionsRecoverSafely() {
        #expect(WebControlsPlacement.clampedFraction(.nan) == WebControlsPlacement.defaultFraction)
        #expect(WebControlsPlacement.clampedFraction(-1) == 0)
        #expect(WebControlsPlacement.clampedFraction(2) == 1)
    }
}
