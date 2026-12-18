import Foundation
import Testing
import UIKit
@testable import DSHApp

@MainActor
struct WorkspaceManagerTests {
    private func profile(_ id: String, mode: ConnectionMode = .direct) -> ConnectionProfile {
        var profile = ConnectionProfile(id: id, name: "WS \(id)",
                                        baseUrl: "http://workspace-test.invalid/\(id)/",
                                        token: "workspace-test-token")
        profile.connectionMode = mode
        return profile
    }

    /// 测试用会话：HTTP 非回环且未授权 → WebSession 的启动任务立即返回，不触网。
    private func session(_ id: String, mode: ConnectionMode = .direct) -> WebSession {
        WebSession(profile: profile(id, mode: mode))
    }

    private func suiteDefaults() -> UserDefaults {
        let name = "workspace-manager-tests-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: name)!
        defaults.removePersistentDomain(forName: name)
        return defaults
    }

    // MARK: 加入 / 槽位

    @Test func addFillsPrimaryThenFirstFreeSlotsInOrder() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b"), c = session("c"), d = session("d")

        #expect(manager.add(a).result == .added)
        #expect(manager.primaryID == "a" && manager.slotIDs == [nil, nil, nil] && manager.count == 1)
        #expect(manager.add(b).result == .added)
        #expect(manager.add(c).result == .added)
        #expect(manager.add(d).result == .added)

        #expect(manager.primaryID == "a")
        #expect(manager.slotIDs == ["b", "c", "d"])
        #expect(manager.orderedIDs == ["a", "b", "c", "d"])
        #expect(manager.count == 4)
        #expect(manager.session(for: "c") === c)
        #expect(manager.primary === a)
    }

    @Test func joiningTheSameProfileAgainDoesNotDuplicate() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a")
        manager.add(a)
        let outcome = manager.add(a)
        #expect(outcome.result == .alreadyPresent)
        #expect(manager.count == 1)
        #expect(manager.slotIDs == [nil, nil, nil])

        manager.add(session("b"))
        #expect(manager.slotIDs == ["b", nil, nil])
        // 已在小窗的连接再次加入：复用原实例并切为主窗，不新增实例。
        let b = manager.session(for: "b")!
        #expect(manager.add(b).result == .alreadyPresent)
        #expect(manager.primaryID == "b")
        #expect(manager.slotIDs == ["a", nil, nil])
        #expect(manager.count == 2)
    }

    @Test func addPrefersTheGivenEmptySlot() {
        let manager = WorkspaceManager(defaults: nil)
        manager.add(session("a"))
        let c = session("c")
        let outcome = manager.add(c, preferSlot: 2)
        #expect(outcome.result == .added)
        #expect(outcome.slot == 2)
        #expect(manager.slotIDs == [nil, nil, "c"])
        // 非空槽或越界的优先槽被忽略，回落到第一个空槽。
        #expect(manager.add(session("b"), preferSlot: 2).slot == 0)
        #expect(manager.add(session("d"), preferSlot: 9).slot == 1)
    }

    // MARK: 点击空槽 / 小窗（主页在主窗）

    @Test func tappingAnEmptySlotStoresTheLivePrimaryInExactlyThatSlotAndShowsHome() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b")
        manager.add(a); manager.add(b)
        manager.setSplit(true)

        #expect(manager.movePrimaryToSlot(1))
        #expect(manager.primaryID == nil)
        #expect(manager.mainIsHome)
        #expect(manager.slotIDs == ["b", "a", nil], "A 必须原样落进被点的第二槽，已有小窗位置不动")
        #expect(manager.count == 2)
        #expect(manager.session(for: "a") === a, "移动只改槽位，复用同一个 WebSession 实例")
        #expect(manager.isSplit)
        #expect(!a.isInteractiveWindow && !b.isInteractiveWindow, "主窗显示主页时所有网页都在小窗里，不可交互")
    }

    @Test func movingPrimaryIntoAnOccupiedSlotOrWhileHomeIsANoOp() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b")
        manager.add(a); manager.add(b)
        manager.setSplit(true)

        #expect(!manager.movePrimaryToSlot(0), "槽已占用")
        #expect(manager.primaryID == "a" && manager.slotIDs == ["b", nil, nil])
        #expect(manager.movePrimaryToSlot(2))
        #expect(manager.mainIsHome)
        #expect(!manager.movePrimaryToSlot(0), "主窗已经是主页时没有可收纳的网页")
        #expect(!manager.movePrimaryToSlot(9))
        #expect(manager.slotIDs == ["b", nil, "a"])
    }

    @Test func tappingAnOccupiedSlotWhenHomeSwapsHomeOutAndEmptiesTheSlot() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b"), c = session("c")
        manager.add(a); manager.add(b); manager.add(c)
        manager.setSplit(true)
        #expect(manager.movePrimaryToSlot(2)) // 主页 + 槽 [b, c, a]

        #expect(manager.promote("c"))
        #expect(manager.primaryID == "c" && manager.primary === c)
        #expect(manager.slotIDs == ["b", nil, "a"], "被点的槽变空，其余槽位保持原位")
        #expect(!manager.mainIsHome)
        #expect(manager.count == 3)
        #expect(c.isInteractiveWindow && !a.isInteractiveWindow && !b.isInteractiveWindow)
    }

    @Test func swappingPrimaryKeepsEverySessionInstanceAndOtherSlotPositions() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b"), c = session("c"), d = session("d")
        manager.add(a); manager.add(b); manager.add(c); manager.add(d)
        let before = manager.orderedSessions

        #expect(manager.promote("c"))
        #expect(manager.primaryID == "c" && manager.primary === c)
        #expect(manager.slotIDs == ["b", "a", "d"])
        #expect(manager.count == 4)
        // 同一批 WebSession 实例，没有销毁 / 重建。
        for session in before { #expect(manager.orderedSessions.contains { $0 === session }) }
        #expect(manager.session(for: "a") === a)
        #expect(manager.session(for: "b") === b)
        #expect(manager.session(for: "d") === d)

        #expect(manager.promote("c"))
        #expect(!manager.promote("missing"))
        #expect(manager.primaryID == "c")
    }

    @Test func interactionFollowsThePrimaryWindow() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b")
        manager.add(a); manager.add(b)
        #expect(a.isInteractiveWindow)
        #expect(!b.isInteractiveWindow)

        manager.promote("b")
        #expect(b.isInteractiveWindow)
        #expect(!a.isInteractiveWindow)
    }

    // MARK: 顶部列表打开 / 主窗打开

    @Test func openingAnUnopenedConnectionKeepsThePreviousPrimaryInAFreeSlot() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b"), c = session("c"), d = session("d"), e = session("e")
        manager.add(a) // primary a
        manager.add(b); manager.add(c); manager.add(d) // slots b, c, d — 阵列已满

        let outcome = manager.openInMain(e)
        #expect(outcome.result == .replaced(evictedID: "b"))
        #expect(outcome.evicted === b)
        #expect(manager.primaryID == "e" && manager.primary === e)
        #expect(manager.slotIDs == ["a", "c", "d"], "原主窗接替最旧小窗的槽位")
        #expect(manager.count == 4)
        #expect(manager.session(for: "b") == nil)
    }

    @Test func openingAnUnopenedConnectionWithASpareSlotKeepsThePreviousPrimaryThere() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b"), c = session("c")
        manager.add(a); manager.add(b) // a primary, b slot0, slot1/2 free
        manager.movePrimaryToSlot(3) // no-op (越界)
        manager.movePrimaryToSlot(2) // a → slot2, main = home

        // 主窗是主页：新连接直接成为主窗（无原主窗可保留）。
        let opened = manager.openInMain(c)
        #expect(opened.result == .openedInMain)
        #expect(opened.evicted == nil)
        #expect(manager.primaryID == "c" && manager.primary === c)
        #expect(manager.slotIDs == ["b", nil, "a"])

        // 主窗有网页且有 1 个空槽：打开新连接把原主窗保留到那个空槽。
        let d = session("d")
        let replaced = manager.openInMain(d)
        #expect(replaced.result == .openedInMain)
        #expect(replaced.evicted == nil)
        #expect(manager.primaryID == "d" && manager.primary === d)
        #expect(manager.slotIDs == ["b", "c", "a"], "原主窗 C 落进唯一空槽（下标 1）")
    }

    @Test func openingARunningConnectionPromotesItWithoutReplacingTheInstance() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b"), c = session("c")
        manager.add(a); manager.add(b); manager.add(c)
        manager.setSplit(true)
        let before = manager.orderedSessions

        let opened = manager.openInMain(b) // b 是槽 0 的小窗
        #expect(opened.result == .promoted)
        #expect(opened.evicted == nil)
        #expect(manager.primaryID == "b" && manager.primary === b)
        #expect(manager.slotIDs == ["a", "c", nil])
        for session in before { #expect(manager.orderedSessions.contains { $0 === session }) }

        // 已在主窗：零改动。
        #expect(manager.openInMain(b).result == .alreadyPrimary)
        #expect(manager.primaryID == "b" && manager.slotIDs == ["a", "c", nil])
    }

    @Test func openingARunningConnectionWhileHomePromotesItAndEmptiesItsSlot() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b")
        manager.add(a); manager.add(b) // a primary, b slot0
        manager.movePrimaryToSlot(2)   // a → slot2, main home

        #expect(manager.openInMain(b).result == .promoted)
        #expect(manager.primaryID == "b" && manager.primary === b)
        #expect(manager.slotIDs == [nil, nil, "a"])
        #expect(manager.count == 2)
    }

    // MARK: 主页在主窗时填槽

    @Test func addToSideFillsThePreferredSlotAndKeepsHomeVisible() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b"), c = session("c"), d = session("d")
        manager.add(a); manager.add(b)
        manager.setSplit(true)
        manager.movePrimaryToSlot(1) // a → slot1; main home; slotIDs [b, a, nil]

        let outcome = manager.addToSide(c, preferSlot: 2)
        #expect(outcome.result == .added)
        #expect(outcome.slot == 2)
        #expect(manager.primaryID == nil && manager.mainIsHome)
        #expect(manager.slotIDs == ["b", "a", "c"])

        // 没有空槽：a 刚刚从主窗降级到槽 1，降级时间最新；按加入/降级时间淘汰 b。
        let full = manager.addToSide(d)
        #expect(full.result == .replaced(evictedID: "b"))
        #expect(full.evicted === b)
        #expect(manager.primaryID == nil && manager.mainIsHome)
        #expect(manager.slotIDs == ["d", "a", "c"])
        #expect(manager.session(for: "b") == nil)
        #expect(manager.session(for: "a") === a)
    }

    @Test func addToSideWithAWebInMainFallsBackToNormalAdd() {
        let manager = WorkspaceManager(defaults: nil)
        manager.add(session("a"))
        let outcome = manager.addToSide(session("b"), preferSlot: 1)
        #expect(outcome.result == .added)
        #expect(manager.primaryID == "a")
        #expect(manager.slotIDs == [nil, "b", nil])
    }

    // MARK: 移除

    @Test func removePromotesOldestSlotAndLastRemovalExitsSplit() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b"), c = session("c"), d = session("d")
        manager.add(a); manager.add(b); manager.add(c); manager.add(d)
        manager.setSplit(true)

        #expect(manager.remove("a") === a)
        #expect(manager.primaryID == "b", "主窗被移除：最旧的小窗顶上")
        #expect(manager.slotIDs == [nil, "c", "d"])
        #expect(manager.isSplit)

        #expect(manager.remove("c") === c)
        #expect(manager.slotIDs == [nil, nil, "d"])
        #expect(manager.primaryID == "b")

        #expect(manager.remove("b") === b)
        #expect(manager.primaryID == "d" && manager.slotIDs == [nil, nil, nil])

        #expect(manager.remove("d") === d)
        #expect(manager.primaryID == nil)
        #expect(manager.isEmpty)
        #expect(!manager.isSplit)
        #expect(manager.remove("nobody") == nil)
    }

    @Test func removingTheLastSlotWhileHomeExitsSplitWithoutChangingHome() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a")
        manager.add(a)
        manager.setSplit(true)
        #expect(manager.movePrimaryToSlot(0))
        #expect(manager.mainIsHome && manager.isSplit)
        #expect(manager.remove("a") === a)
        #expect(manager.isEmpty)
        #expect(!manager.isSplit)
        #expect(!manager.mainIsHome)
        #expect(manager.slotIDs == [nil, nil, nil])
    }

    // MARK: 限制与容量

    @Test(arguments: [ConnectionMode.tailscale, .wireGuard])
    func nonDirectConnectionsAreRejected(_ mode: ConnectionMode) {
        let manager = WorkspaceManager(defaults: nil)
        let gated = session("gated", mode: mode)
        let outcome = manager.add(gated)
        #expect(outcome.result == .unsupportedConnection)
        #expect(outcome.evicted == nil)
        #expect(manager.isEmpty)

        #expect(manager.openInMain(gated).result == .unsupportedConnection)
        #expect(manager.addToSide(gated, preferSlot: 0).result == .unsupportedConnection)
        #expect(manager.isEmpty)
    }

    @Test func fullArrayReplacesTheOldestSlotNotTheFirstIndex() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b"), c = session("c"), d = session("d"), e = session("e")
        manager.add(a)              // primary a
        manager.add(b, preferSlot: 2) // slot2 age 2
        manager.add(c, preferSlot: 0) // slot0 age 3
        manager.add(d, preferSlot: 1) // slot1 age 4
        #expect(manager.slotIDs == ["c", "d", "b"])

        let outcome = manager.add(e)
        #expect(outcome.result == .replaced(evictedID: "b"), "最旧是按加入时间，不是槽位下标")
        #expect(outcome.evicted === b)
        #expect(manager.primaryID == "a")
        #expect(manager.slotIDs == ["c", "d", "e"])
        #expect(manager.count == 4)
    }

    @Test func promotingRefreshesTheDemotedPrimaryAgeBeforeReplacement() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b"), c = session("c"), d = session("d"), e = session("e")
        manager.add(a); manager.add(b); manager.add(c); manager.add(d)
        #expect(manager.slotIDs == ["b", "c", "d"])

        // a was the oldest session, but it only just became a small window.
        #expect(manager.promote("d"))
        #expect(manager.slotIDs == ["b", "c", "a"])
        let outcome = manager.add(e)
        #expect(outcome.result == .replaced(evictedID: "b"), "应淘汰最旧的小窗 b，而不是刚降级的 a")
        #expect(outcome.evicted === b)
        #expect(manager.session(for: "a") === a)
        #expect(manager.slotIDs == ["e", "c", "a"])
    }

    @Test func pausingPreviewsOnlyAppliesToSlotsAndPromotionRevivesTheSession() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b")
        manager.add(a); manager.add(b)
        let preview = UIImage()

        manager.beginPausedPreview(for: b)?(preview)
        #expect(manager.degradedIDs == ["b"])
        #expect(manager.pausedFrame(for: "b") === preview)
        #expect(manager.pausedFrame(for: "a") == nil)

        #expect(manager.promote("b"))
        #expect(manager.degradedIDs.isEmpty)
        #expect(manager.pausedFrame(for: "b") == nil)
        // A primary window can never be paused; the demoted old primary can.
        manager.beginPausedPreview(for: b)?(preview)
        #expect(manager.pausedFrame(for: "b") == nil)
        manager.beginPausedPreview(for: a)?(preview)
        #expect(manager.pausedFrame(for: "a") === preview)

        #expect(manager.remove("a") === a)
        #expect(manager.degradedIDs.isEmpty)
        #expect(manager.pausedFrame(for: "a") == nil)
    }

    @Test func aReboundSessionCannotReceiveTheOldSnapshotOrLoseItsOwnCallback() throws {
        let manager = WorkspaceManager(defaults: nil)
        let old = session("side"), replacement = session("side")
        manager.add(session("main"))
        manager.add(old)
        let stale = try #require(manager.beginPausedPreview(for: old))
        manager.remove("side")
        manager.add(replacement)
        let current = try #require(manager.beginPausedPreview(for: replacement))
        stale(UIImage())
        #expect(manager.pausedFrame(for: "side") == nil)
        #expect(manager.beginPausedPreview(for: replacement) == nil)
        let fresh = UIImage()
        current(fresh)
        #expect(manager.pausedFrame(for: "side") === fresh)
        manager.removeAll()
        current(UIImage())
        #expect(manager.pausedFrames.isEmpty)
    }

    @Test func aPromotedThenDemotedSessionRejectsItsPreviousCapture() throws {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b")
        manager.add(a)
        manager.add(b)
        let before = try #require(manager.beginPausedPreview(for: b))
        manager.promote("b")
        manager.promote("a")
        let after = try #require(manager.beginPausedPreview(for: b))
        before(UIImage())
        #expect(manager.pausedFrame(for: "b") == nil)
        manager.removeAll()
        manager.add(a)
        manager.add(b)
        after(UIImage())
        #expect(manager.pausedFrame(for: "b") == nil)
        #expect(manager.beginPausedPreview(for: b) != nil)
    }

    @Test func onlyThePrimaryRemainsInteractiveAfterSplitModeChanges() {
        let manager = WorkspaceManager(defaults: nil)
        let a = session("a"), b = session("b")
        manager.add(a); manager.add(b)
        manager.setSplit(true)
        #expect(a.isInteractiveWindow && !b.isInteractiveWindow)
        manager.setSplit(false)
        #expect(a.isInteractiveWindow && !b.isInteractiveWindow)
    }

    // MARK: 恢复与持久化

    @Test func restoreSkipsMissingNonDirectAndDuplicatedIDsKeepingSlotPositions() {
        let manager = WorkspaceManager(defaults: nil)
        let profiles = [profile("a"), profile("vpn", mode: .wireGuard), profile("c"), profile("d")]
        let restored = manager.restore(primaryID: "a",
                                       slotIDs: ["vpn", "c", "c"],
                                       profiles: profiles) { WebSession(profile: $0) }
        #expect(restored)
        #expect(manager.primaryID == "a")
        #expect(manager.slotIDs == [nil, "c", nil])
        #expect(manager.count == 2)
        for id in manager.orderedIDs { #expect(manager.session(for: id)?.profile.networkMode == .direct) }
    }

    @Test func restoreKeepsHomeInMainWhenNoPrimaryWasSaved() {
        let manager = WorkspaceManager(defaults: nil)
        let profiles = [profile("c"), profile("d")]
        let restored = manager.restore(primaryID: nil, slotIDs: ["c", nil, "d"], profiles: profiles) {
            WebSession(profile: $0)
        }
        #expect(restored)
        #expect(manager.primaryID == nil)
        #expect(manager.mainIsHome)
        #expect(manager.slotIDs == ["c", nil, "d"])
        #expect(manager.count == 2)
    }

    @Test func restorePromotesFirstValidSlotWhenSavedPrimaryIsGone() {
        let manager = WorkspaceManager(defaults: nil)
        let profiles = [profile("c"), profile("d")]
        let restored = manager.restore(primaryID: "gone", slotIDs: ["c", "d", nil], profiles: profiles) {
            WebSession(profile: $0)
        }
        #expect(restored)
        #expect(manager.primaryID == "c")
        #expect(manager.slotIDs == [nil, "d", nil])
        #expect(!manager.mainIsHome)
    }

    @Test func restoreFailsWhenNothingValidRemains() {
        let manager = WorkspaceManager(defaults: nil)
        #expect(!manager.restore(primaryID: "gone", slotIDs: ["vpn", nil, nil],
                                 profiles: [profile("vpn", mode: .wireGuard)]) { WebSession(profile: $0) })
        #expect(manager.isEmpty)
        #expect(manager.primaryID == nil)
        #expect(!manager.mainIsHome)
    }

    @Test func restoreSkipsOverflowingSlots() {
        let manager = WorkspaceManager(defaults: nil)
        let profiles = [profile("a"), profile("b"), profile("c"), profile("d"), profile("e")]
        let restored = manager.restore(primaryID: "a", slotIDs: ["b", "c", "d", "e"], profiles: profiles) {
            WebSession(profile: $0)
        }
        #expect(restored)
        #expect(manager.slotIDs == ["b", "c", "d"])
        #expect(manager.count == 4)
    }

    @Test func layoutPreferencePersistsArrangementHolesAndHomeMain() {
        let defaults = suiteDefaults()
        let profiles = [profile("a"), profile("b"), profile("c")]
        let manager = WorkspaceManager(defaults: defaults)
        manager.add(WebSession(profile: profiles[0]))
        manager.add(WebSession(profile: profiles[1]))
        manager.add(WebSession(profile: profiles[2]))
        manager.promote("b")
        manager.setSplit(true)
        manager.movePrimaryToSlot(2) // b → slot2, main = home; slots [a, c, b]

        var saved = WorkspaceLayoutPreference.load(from: defaults)
        #expect(saved.isSplit)
        #expect(saved.primaryID == nil)
        #expect(saved.slotIDs == ["a", "c", "b"])

        let coldStart = WorkspaceManager(defaults: defaults)
        #expect(coldStart.restoreSavedLayout(profiles: profiles) { WebSession(profile: $0) })
        #expect(coldStart.primaryID == nil)
        #expect(coldStart.mainIsHome)
        #expect(coldStart.slotIDs == ["a", "c", "b"])
        #expect(coldStart.isSplit)
        #expect(WorkspaceLayoutPreference.load(from: defaults).isSplit)

        // 退出分屏后不再按分屏模式冷启动，但本次运行中的阵列仍保留。
        coldStart.setSplit(false)
        saved = WorkspaceLayoutPreference.load(from: defaults)
        #expect(!saved.isSplit)
        #expect(saved.primaryID == nil && saved.slotIDs == ["a", "c", "b"])
        let afterQuitInFullscreen = WorkspaceManager(defaults: defaults)
        #expect(!afterQuitInFullscreen.restoreSavedLayout(profiles: profiles) { WebSession(profile: $0) })
        #expect(afterQuitInFullscreen.isEmpty)
    }

    @Test func layoutPreferenceRoundTripsHolesWithAPrimary() {
        let defaults = suiteDefaults()
        let profiles = [profile("a"), profile("b")]
        let manager = WorkspaceManager(defaults: defaults)
        manager.add(WebSession(profile: profiles[0]))
        manager.add(WebSession(profile: profiles[1]))
        manager.setSplit(true)
        manager.movePrimaryToSlot(2)   // a → slot2, home
        manager.promote("b")           // b → main, slot0 empty? b was slot0 → now empty, slots [nil, nil, a]
        manager.setSplit(true)

        let saved = WorkspaceLayoutPreference.load(from: defaults)
        #expect(saved.primaryID == "b")
        #expect(saved.slotIDs == [nil, nil, "a"])
        let coldStart = WorkspaceManager(defaults: defaults)
        #expect(coldStart.restoreSavedLayout(profiles: profiles) { WebSession(profile: $0) })
        #expect(coldStart.primaryID == "b")
        #expect(coldStart.slotIDs == [nil, nil, "a"])
    }

    @Test func removeAllClearsTheArrayAndSplitState() {
        let defaults = suiteDefaults()
        let manager = WorkspaceManager(defaults: defaults)
        manager.add(session("a")); manager.add(session("b"))
        manager.setSplit(true)
        let cleared = manager.removeAll()
        #expect(cleared.count == 2)
        #expect(manager.isEmpty && manager.primaryID == nil && manager.slotIDs == [nil, nil, nil])
        #expect(!manager.isSplit)
        #expect(!WorkspaceLayoutPreference.load(from: defaults).isSplit)
    }
}
