import Testing
import CoreGraphics
@testable import DSHApp

@Suite("Binding layout modes")
struct BindingLayoutModeTests {
    @Test func shortScreenBeatsWideScreen() {
        let size = BindingLayoutSize(width: 900, height: 500)
        #expect(BindView.resolveMode(size, hinge: .unavailable, focused: false, locked: nil) == .compactShort)
    }

    @Test func expandedRequiresBothDimensions() {
        let size = BindingLayoutSize(width: 951, height: 669, trailing: 84)
        #expect(BindView.resolveMode(size, hinge: .fullyOpen, focused: false, locked: nil) == .expandedTwoColumn)
    }

    @Test func compactPortraitForNarrowTallWindow() {
        let size = BindingLayoutSize(width: 466, height: 678)
        #expect(BindView.resolveMode(size, hinge: .closed, focused: false, locked: nil) == .compactPortrait)
    }

    @Test func halfFoldNarrowWindowNeverUsesLogoColumn() {
        for width in [300.0, 340.0, 500.0] {
            let size = BindingLayoutSize(width: width, height: 700)
            #expect(BindView.resolveMode(size, hinge: .partiallyOpen, focused: false, locked: nil) == .compactPortrait)
        }
    }

    @Test func halfFoldShortWindowUsesCompactFormEvenIfFocused() {
        let size = BindingLayoutSize(width: 951, height: 400)
        #expect(BindView.resolveMode(size, hinge: .partiallyOpen, focused: true, locked: .expandedTwoColumn) == .compactShort)
    }

    @Test func halfFoldTallWindowUsesSingleColumn() {
        let size = BindingLayoutSize(width: 900, height: 700)
        #expect(BindView.resolveMode(size, hinge: .partiallyOpen, focused: false, locked: nil) == .compactPortrait)
    }

    @Test func horizontalFoldKeepsStandaloneFormOnTheLargerSafeSide() {
        let size = CGSize(width: 669, height: 783)
        let fold = CGRect(x: 0, y: 321, width: 669, height: 40)
        let bounds = BindView.standaloneFormBounds(size: size, division: fold)
        #expect(bounds == CGRect(x: 0, y: 373, width: 669, height: 410))
        #expect(!bounds.intersects(fold))
    }

    @Test func verticalFoldKeepsStandaloneFormOnTheWiderSafeSide() {
        let size = CGSize(width: 951, height: 669)
        let fold = CGRect(x: 455, y: 0, width: 40, height: 669)
        let bounds = BindView.standaloneFormBounds(size: size, division: fold)
        // Right pane (951 - 507 = 444) is wider than the left pane (455 - 12 = 443).
        #expect(bounds == CGRect(x: 507, y: 0, width: 444, height: 669))
        #expect(!bounds.intersects(fold))

        let leftFold = CGRect(x: 600, y: 0, width: 40, height: 669)
        let leftBounds = BindView.standaloneFormBounds(size: size, division: leftFold)
        #expect(leftBounds == CGRect(x: 0, y: 0, width: 588, height: 669))
        #expect(!leftBounds.intersects(leftFold))
    }

    @Test func offWindowOrUnavailableFoldDoesNotGuessARegion() {
        let size = CGSize(width: 300, height: 700)
        let full = CGRect(origin: .zero, size: size)
        #expect(BindView.standaloneFormBounds(size: size, division: nil) == full)
        #expect(BindView.standaloneFormBounds(size: size, division: CGRect(x: 0, y: 900, width: 300, height: 20)) == full)
        #expect(BindView.standaloneFormBounds(size: size, division: CGRect(x: 290, y: 0, width: 40, height: 700)) == full)
    }

    @Test func stageManagerNarrowingReleasesExpandedFocusLock() {
        for size in [BindingLayoutSize(width: 375, height: 700), BindingLayoutSize(width: 417, height: 350)] {
            let mode = BindView.resolveMode(size, hinge: .unavailable, focused: true, locked: .expandedTwoColumn)
            #expect(mode != .expandedTwoColumn)
        }
    }

    @Test func keyboardHeightChangeKeepsExpandedFormWhenWidthFits() {
        let size = BindingLayoutSize(width: 1000, height: 350)
        #expect(BindView.resolveMode(size, hinge: .unavailable, focused: true, locked: .expandedTwoColumn) == .expandedTwoColumn)
    }

    @Test func focusLocksModeWhileTyping() {
        let size = BindingLayoutSize(width: 951, height: 669, trailing: 84)
        #expect(BindView.resolveMode(size, hinge: .fullyOpen, focused: true, locked: .compactShort) == .compactShort)
    }
}
