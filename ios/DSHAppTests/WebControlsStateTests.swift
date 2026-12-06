import Foundation
import Testing
@testable import DSHApp

struct WebControlsStateTests {
    @Test func entersExpandedAndWaitsFourSeconds() {
        var controls = WebControlsState(now: 10)
        #expect(controls.isExpanded)
        controls.collapseIfIdle(now: 13.99, canAutoHide: true)
        #expect(controls.isExpanded)
        controls.collapseIfIdle(now: 14, canAutoHide: true)
        #expect(!controls.isExpanded)
    }

    @Test func wakingRestartsIdleTime() {
        var controls = WebControlsState(now: 0)
        controls.collapseIfIdle(now: 4, canAutoHide: true)
        controls.reveal(now: 20)
        controls.collapseIfIdle(now: 23, canAutoHide: true)
        #expect(controls.isExpanded)
        controls.collapseIfIdle(now: 24, canAutoHide: true)
        #expect(!controls.isExpanded)
    }

    @Test func anOpenMenuNeverDisappearsOnTheIdleTimer() {
        var controls = WebControlsState(now: 0)
        controls.setMenuPresented(true, now: 2)
        controls.collapseIfIdle(now: 100, canAutoHide: true)
        #expect(controls.isExpanded && controls.menuPresented)
        controls.setMenuPresented(false, now: 101)
        controls.collapseIfIdle(now: 104, canAutoHide: true)
        #expect(controls.isExpanded)
        controls.collapseIfIdle(now: 105, canAutoHide: true)
        #expect(!controls.isExpanded)
    }

    @Test func holdingAControlPausesAndReleaseRestartsIdleTime() {
        var controls = WebControlsState(now: 0)
        controls.setTouching(true, now: 3)
        controls.collapseIfIdle(now: 20, canAutoHide: true)
        #expect(controls.isExpanded)
        controls.setTouching(false, now: 21)
        controls.collapseIfIdle(now: 24, canAutoHide: true)
        #expect(controls.isExpanded)
        controls.collapseIfIdle(now: 25, canAutoHide: true)
        #expect(!controls.isExpanded)
    }

    @Test func accessibilityAndInactiveSceneCanPreventAutoHide() {
        var controls = WebControlsState(now: 0)
        controls.collapseIfIdle(now: 100, canAutoHide: false)
        #expect(controls.isExpanded)
        controls.reveal(now: 101)
        controls.collapseIfIdle(now: 104, canAutoHide: true)
        #expect(controls.isExpanded)
    }

    @Test(arguments: [
        (CGSize(width: -25, height: 0), true),
        (CGSize(width: -45, height: 10), true),
        (CGSize(width: -10, height: 0), false),
        (CGSize(width: 40, height: 0), false),
        (CGSize(width: -25, height: 60), false),
        (CGSize.zero, false),
    ])
    func onlyAnIntentionalLeftDragReveals(translation: CGSize, expected: Bool) {
        #expect(WebControlsState.shouldReveal(translation) == expected)
    }
}
