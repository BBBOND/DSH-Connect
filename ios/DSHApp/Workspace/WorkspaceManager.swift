import Foundation
import SwiftUI
import UIKit

/// 分屏窗口排列的本地偏好（UserDefaults）。
/// `isSplit` 记录退出应用时是否处于分屏模式：只有它仍为 true 时，冷启动才恢复上次的窗口阵列。
/// `slotIDs` 固定 3 个槽位（下标即槽位，nil/空串 = 空槽）；`primaryID == nil` 且仍有槽位时
/// 表示主窗显示的是原生「连接主页」（主页不占 WebView 名额）。
struct WorkspaceLayoutPreference: Equatable {
    var isSplit = false
    var primaryID: String?
    var slotIDs: [String?] = [nil, nil, nil]

    static let enabledKey = "workspace.split.enabled"
    static let primaryKey = "workspace.split.primaryID"
    static let slotsKey = "workspace.split.slotIDs"

    var orderedIDs: [String] { ([primaryID].compactMap { $0 }) + slotIDs.compactMap { $0 } }

    /// 仅 UI 测试：清空分屏布局偏好（配合 DSH_TEST_VAULT_RESET 保证用例间隔离）。
    static func clearForTesting(defaults: UserDefaults = .standard) {
        defaults.removeObject(forKey: enabledKey)
        defaults.removeObject(forKey: primaryKey)
        defaults.removeObject(forKey: slotsKey)
    }

    static func load(from defaults: UserDefaults = .standard) -> WorkspaceLayoutPreference {
        let raw = defaults.stringArray(forKey: slotsKey) ?? []
        var slots = raw.prefix(WorkspaceManager.slotCapacity).map { $0.isEmpty ? nil : $0 }
        while slots.count < WorkspaceManager.slotCapacity { slots.append(nil) }
        return WorkspaceLayoutPreference(
            isSplit: defaults.bool(forKey: enabledKey),
            primaryID: defaults.string(forKey: primaryKey),
            slotIDs: slots
        )
    }

    func save(to defaults: UserDefaults = .standard) {
        defaults.set(isSplit, forKey: Self.enabledKey)
        if let primaryID { defaults.set(primaryID, forKey: Self.primaryKey) }
        else { defaults.removeObject(forKey: Self.primaryKey) }
        defaults.set(slotIDs.prefix(WorkspaceManager.slotCapacity).map { $0 ?? "" }, forKey: Self.slotsKey)
    }
}

enum WorkspaceJoinResult: Equatable {
    /// 加入主窗（主窗为空 / 只有主页时）或填入空槽。
    case added
    case alreadyPresent
    /// 只有直连模式的连接可进入阵列。
    case unsupportedConnection
    /// 阵列已满，最旧的小窗被移除给新窗口让位。
    case replaced(evictedID: String)
}

struct WorkspaceJoinOutcome {
    let result: WorkspaceJoinResult
    /// 容量替换时被移出阵列的会话；调用方负责 stop/clear 并提示用户。
    let evicted: WebSession?
    /// 新会话最终落位的槽位（加入主窗或无槽位时为 nil）。
    let slot: Int?

    var evictedProfileID: String? { evicted?.profile.id }
}

enum WorkspaceOpenResult: Equatable {
    /// 新会话直接成为主窗（原主窗已收进空槽 / 原主窗是主页）。
    case openedInMain
    /// 会话原在小窗：提升为主窗，原主窗（若有）落回该槽。
    case promoted
    /// 目标已经是主窗：零改动。
    case alreadyPrimary
    /// 阵列已满，最旧的小窗被移除，原主窗接替它的槽位。
    case replaced(evictedID: String)
    case unsupportedConnection
}

struct WorkspaceOpenOutcome {
    let result: WorkspaceOpenResult
    let evicted: WebSession?
    var evictedProfileID: String? { evicted?.profile.id }
}

/// 分屏阵列：至多 4 个 WebSession —— 主窗 0/1 个 + 固定 3 槽位的小窗。
///
/// - 主窗可以显示网页，也可以显示原生「连接主页」（`primaryID == nil` 且仍有小窗）。
/// - 点击空槽：把当前主窗网页原样移入**恰好该槽**，主窗改为主页；不销毁、不重载会话。
/// - 点击已占用的小窗：主窗为网页时交换位置；主窗为主页时该小窗提升为主窗、槽位变空。
/// - 顶部列表打开未打开的连接：新会话进主窗；原主窗保留到空槽（满了就替换最旧小窗）。
/// - 所有切换只改角色、槽位与交互开关；WebSession / WKWebView 实例始终稳定。
@Observable @MainActor
final class WorkspaceManager {
    static let capacity = 4
    static let slotCapacity = capacity - 1

    private(set) var primaryID: String?
    /// 固定长度 3，下标即槽位；nil 表示空槽。移除后槽位空出，下次优先填回空槽。
    private(set) var slotIDs: [String?] = Array(repeating: nil, count: WorkspaceManager.slotCapacity)
    /// 分屏视图是否正在展示。退出分屏后阵列继续作为「运行中」托架保留。
    private(set) var isSplit = false
    /// 内存压力下副窗的降级状态保存在管理器里，而不是分屏视图里：即使当前只显示
    /// 全屏工作区或连接首页，托架中的小窗也能被降级，回到分屏时仍显示最后帧。
    private(set) var degradedIDs: Set<String> = []
    private(set) var pausedFrames: [String: UIImage] = [:]
    private(set) var memoryPressure = false

    @ObservationIgnored private var sessions: [String: WebSession] = [:]
    /// 加入/降级时间序号（越大越新），用于「阵列已满时替换最旧小窗」。
    @ObservationIgnored private var ages: [String: Int] = [:]
    @ObservationIgnored private var nextAge = 1
    @ObservationIgnored private var pendingSnapshots: [String: UUID] = [:]
    @ObservationIgnored private let defaults: UserDefaults?

    init(defaults: UserDefaults? = .standard) { self.defaults = defaults }

    // MARK: 查询

    var count: Int { sessions.count }
    var isEmpty: Bool { sessions.isEmpty }
    var primary: WebSession? { primaryID.flatMap { sessions[$0] } }
    /// 主窗当前展示原生连接主页（不占 WebView 名额，但仍处于运行中的分屏阵列）。
    var mainIsHome: Bool { primaryID == nil && !sessions.isEmpty }
    var slotSessions: [WebSession] { slotIDs.compactMap { $0.flatMap { sessions[$0] } } }
    var occupiedSlotIndexes: [Int] { slotIDs.indices.filter { slotIDs[$0] != nil } }
    var emptySlotIndexes: [Int] { slotIDs.indices.filter { slotIDs[$0] == nil } }
    /// 主窗在前，随后是按下标排列的小窗。
    var orderedIDs: [String] { ([primaryID].compactMap { $0 }) + slotIDs.compactMap { $0 } }
    var orderedSessions: [WebSession] { orderedIDs.compactMap { sessions[$0] } }
    /// 与角色无关的稳定顺序：分屏视图按它铺 WebView，切换主窗只改几何，不重排视图树。
    var allSessions: [WebSession] { sessions.values.sorted { $0.profile.id < $1.profile.id } }
    var layoutPreference: WorkspaceLayoutPreference {
        WorkspaceLayoutPreference(isSplit: isSplit, primaryID: primaryID, slotIDs: slotIDs)
    }

    func session(for id: String) -> WebSession? { sessions[id] }
    func contains(_ id: String) -> Bool { sessions[id] != nil }
    func slotIndex(of id: String) -> Int? { slotIDs.firstIndex(of: id) }

    // MARK: 加入

    /// 加入一个已创建的会话。
    /// 主窗没有网页（空阵列或主窗是主页）时，新会话成为主窗；否则填入空槽
    /// （优先 `preferSlot`，否则第一个空槽），阵列已满时替换最旧的小窗。
    /// 已在阵列中的会话不新增实例：主窗目标不变，小窗目标提升为主窗。
    @discardableResult
    func add(_ session: WebSession, preferSlot: Int? = nil) -> WorkspaceJoinOutcome {
        let id = session.profile.id
        guard session.profile.networkMode == .direct else {
            return WorkspaceJoinOutcome(result: .unsupportedConnection, evicted: nil, slot: nil)
        }
        if primaryID == id { return WorkspaceJoinOutcome(result: .alreadyPresent, evicted: nil, slot: nil) }
        if let existingSlot = slotIndex(of: id) {
            // 已在小窗的连接再次加入：复用原实例，切为主窗（零重载）。
            _ = promote(id)
            return WorkspaceJoinOutcome(result: .alreadyPresent, evicted: nil, slot: existingSlot)
        }
        if primaryID == nil {
            sessions[id] = session
            ages[id] = nextAge
            nextAge += 1
            primaryID = id
            syncInteraction()
            persist()
            return WorkspaceJoinOutcome(result: .added, evicted: nil, slot: nil)
        }
        let placement = insertAsSecondary(session, preferSlot: preferSlot)
        syncInteraction()
        persist()
        return WorkspaceJoinOutcome(result: placement.evicted.map { .replaced(evictedID: $0.profile.id) } ?? .added,
                                    evicted: placement.evicted, slot: placement.slot)
    }

    /// 主窗是连接主页时往小窗栏填一个会话（优先 `preferSlot`，必须为空槽）；
    /// 主窗是网页时与 `add` 相同。主页保持可见。
    @discardableResult
    func addToSide(_ session: WebSession, preferSlot: Int? = nil) -> WorkspaceJoinOutcome {
        let id = session.profile.id
        guard session.profile.networkMode == .direct else {
            return WorkspaceJoinOutcome(result: .unsupportedConnection, evicted: nil, slot: nil)
        }
        if primaryID == id { return WorkspaceJoinOutcome(result: .alreadyPresent, evicted: nil, slot: nil) }
        guard primaryID == nil, !isEmpty else {
            return add(session, preferSlot: preferSlot)
        }
        if let index = slotIndex(of: id) {
            // 主窗是主页且该连接已在某个小窗：不重复加入，也不改变阵列。
            return WorkspaceJoinOutcome(result: .alreadyPresent, evicted: nil, slot: index)
        }
        let placement = insertAsSecondary(session, preferSlot: preferSlot)
        syncInteraction()
        persist()
        return WorkspaceJoinOutcome(result: placement.evicted.map { .replaced(evictedID: $0.profile.id) } ?? .added,
                                    evicted: placement.evicted, slot: placement.slot)
    }

    /// 顶部列表 / 主窗主页里点开一个连接。
    /// - 已在阵列中：复用原实例提升为主窗（主窗是主页时原槽变空；否则与主窗交换）。
    /// - 未打开：新会话进入主窗；原主窗保留到空槽，满了则替换最旧的小窗并由原主窗接替该槽。
    /// - 主窗是主页：新会话直接成为主窗。
    @discardableResult
    func openInMain(_ session: WebSession) -> WorkspaceOpenOutcome {
        let id = session.profile.id
        guard session.profile.networkMode == .direct else {
            return WorkspaceOpenOutcome(result: .unsupportedConnection, evicted: nil)
        }
        if primaryID == id { return WorkspaceOpenOutcome(result: .alreadyPrimary, evicted: nil) }
        if slotIndex(of: id) != nil {
            _ = promote(id)
            return WorkspaceOpenOutcome(result: .promoted, evicted: nil)
        }
        if primaryID == nil {
            sessions[id] = session
            ages[id] = nextAge
            nextAge += 1
            primaryID = id
            syncInteraction()
            persist()
            return WorkspaceOpenOutcome(result: .openedInMain, evicted: nil)
        }

        let oldPrimary = primaryID!
        let slot: Int
        var evicted: WebSession?
        if let free = firstFreeSlot(preferring: nil) {
            slot = free
        } else if let oldest = oldestSlotIndex() {
            let evictedID = slotIDs[oldest]!
            evicted = sessions.removeValue(forKey: evictedID)
            ages[evictedID] = nil
            slot = oldest
        } else {
            return WorkspaceOpenOutcome(result: .alreadyPrimary, evicted: nil)
        }
        sessions[id] = session
        slotIDs[slot] = oldPrimary
        ages[oldPrimary] = nextAge
        nextAge += 1
        ages[id] = nextAge
        nextAge += 1
        primaryID = id
        syncInteraction()
        persist()
        return WorkspaceOpenOutcome(result: evicted.map { .replaced(evictedID: $0.profile.id) } ?? .openedInMain,
                                    evicted: evicted)
    }

    // MARK: 切换 / 收纳

    /// 点击空槽：把当前主窗的实时网页原样移入**恰好这个槽位**，
    /// 主窗改显连接主页，分屏保持可见。主窗已是主页、槽位被占或越界时不改动。
    @discardableResult
    func movePrimaryToSlot(_ slot: Int) -> Bool {
        guard slot >= 0, slot < Self.slotCapacity, slotIDs.indices.contains(slot) else { return false }
        guard let current = primaryID, sessions[current] != nil, slotIDs[slot] == nil else { return false }
        slotIDs[slot] = current
        ages[current] = nextAge
        nextAge += 1
        primaryID = nil
        syncInteraction()
        persist()
        return true
    }

    /// 点击已占用的小窗 / 顶部已打开的行：主窗是网页时交换位置（其余槽位不动）；
    /// 主窗是连接主页时该小窗提升为主窗、槽位变空。只改角色与槽位，不重建实例。
    @discardableResult
    func promote(_ id: String) -> Bool {
        if primaryID == id { return true }
        guard let index = slotIndex(of: id), sessions[id] != nil else { return false }
        if let current = primaryID {
            slotIDs[index] = current
            // 被换下来的主窗刚成为小窗；后续满阵列淘汰必须按“加入/降级时间”判定。
            ages[current] = nextAge
            nextAge += 1
            primaryID = id
        } else {
            slotIDs[index] = nil
            primaryID = id
        }
        syncInteraction()
        persist()
        return true
    }

    /// 移除一个窗口并返回它的会话；调用方负责停止、清理与释放。
    /// 移除主窗时把最旧的小窗提升为主窗（主窗原本是主页时保持主页）；
    /// 阵列清空后自动退出分屏。
    @discardableResult
    func remove(_ id: String) -> WebSession? {
        guard let session = sessions.removeValue(forKey: id) else { return nil }
        ages[id] = nil
        if primaryID == id {
            if let oldest = oldestSlotIndex(), let nextID = slotIDs[oldest] {
                slotIDs[oldest] = nil
                primaryID = nextID
            } else {
                primaryID = nil
            }
        } else if let index = slotIDs.firstIndex(of: id) {
            slotIDs[index] = nil
        }
        if sessions.isEmpty { isSplit = false }
        syncInteraction()
        persist()
        return session
    }

    /// 清空阵列（清理全部网页数据、连接库变化等），返回全部会话；调用方负责释放。
    @discardableResult
    func removeAll() -> [WebSession] {
        let all = orderedSessions
        sessions.removeAll()
        ages.removeAll()
        nextAge = 1
        primaryID = nil
        slotIDs = Array(repeating: nil, count: Self.slotCapacity)
        isSplit = false
        degradedIDs.removeAll()
        pausedFrames.removeAll()
        pendingSnapshots.removeAll()
        memoryPressure = false
        persist()
        return all
    }

    /// 进入 / 退出分屏。退出时阵列与会话保留，主窗仍是原来的 primary（或主页）。
    func setSplit(_ active: Bool) {
        guard !active || !sessions.isEmpty else {
            if isSplit { isSplit = false; persist() }
            return
        }
        if isSplit != active { isSplit = active }
        syncInteraction()
        persist()
    }

    // MARK: 恢复

    /// 冷启动恢复：仅当上次退出时处于分屏模式且仍有可用连接时，按保存的排列重建窗口。
    @discardableResult
    func restoreSavedLayout(profiles: [ConnectionProfile],
                            makeSession: (ConnectionProfile) -> WebSession) -> Bool {
        guard let defaults else { return false }
        let saved = WorkspaceLayoutPreference.load(from: defaults)
        guard saved.isSplit else { return false }
        guard restore(primaryID: saved.primaryID, slotIDs: saved.slotIDs,
                      profiles: profiles, makeSession: makeSession) else { return false }
        isSplit = true
        syncInteraction()
        persist()
        return true
    }

    /// 从保存的 profile id 列表恢复阵列。只接受仍存在且为直连模式的连接；
    /// 失效/非直连的条目跳过并保留槽位下标；`primaryID == nil` 且仍有小窗时恢复为
    /// 「主窗显示连接主页」。保存过的主窗失效但仍有小窗时，由最旧的有效小窗顶上。
    /// 返回是否恢复出至少一个窗口。
    @discardableResult
    func restore(primaryID savedPrimary: String?, slotIDs savedSlots: [String?], profiles: [ConnectionProfile],
                 makeSession: (ConnectionProfile) -> WebSession) -> Bool {
        guard sessions.isEmpty else { return false }
        degradedIDs.removeAll()
        pausedFrames.removeAll()
        pendingSnapshots.removeAll()
        let byID = Dictionary(profiles.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        func directID(_ id: String?) -> String? {
            guard let id, let profile = byID[id], profile.networkMode == .direct else { return nil }
            return id
        }

        var seen = Set<String>()
        var restoredPrimary = directID(savedPrimary)
        if let id = restoredPrimary { seen.insert(id) }

        var restoredSlots: [String?] = []
        for index in 0..<Self.slotCapacity {
            let raw = index < savedSlots.count ? savedSlots[index] : nil
            if let id = directID(raw), !seen.contains(id) {
                seen.insert(id)
                restoredSlots.append(id)
            } else {
                restoredSlots.append(nil)
            }
        }

        // 存过主窗但主窗已失效：由最旧（槽位下标最小）的有效小窗顶上，原槽位变空。
        if savedPrimary != nil, restoredPrimary == nil,
           let firstIndex = restoredSlots.firstIndex(where: { $0 != nil }) {
            restoredPrimary = restoredSlots[firstIndex]
            restoredSlots[firstIndex] = nil
        }
        guard restoredPrimary != nil || restoredSlots.contains(where: { $0 != nil }) else { return false }

        if let restoredPrimary, let p = byID[restoredPrimary] {
            sessions[restoredPrimary] = makeSession(p)
            ages[restoredPrimary] = nextAge
            nextAge += 1
        }
        for id in restoredSlots.compactMap({ $0 }) {
            guard let p = byID[id] else { continue }
            sessions[id] = makeSession(p)
            ages[id] = nextAge
            nextAge += 1
        }
        primaryID = restoredPrimary
        slotIDs = restoredSlots
        syncInteraction()
        return true
    }

    // MARK: 私有

    private struct Placement {
        let slot: Int
        let evicted: WebSession?
    }

    private func firstFreeSlot(preferring preferred: Int?) -> Int? {
        if let preferred, slotIDs.indices.contains(preferred), slotIDs[preferred] == nil { return preferred }
        return slotIDs.firstIndex(where: { $0 == nil })
    }

    private func oldestSlotIndex() -> Int? {
        slotIDs.indices
            .filter { slotIDs[$0] != nil }
            .min { lhs, rhs in
                (ages[slotIDs[lhs]!] ?? 0) < (ages[slotIDs[rhs]!] ?? 0)
            }
    }

    /// 主窗已有网页时把新会话放进小窗栏：优先指定空槽 / 第一个空槽；
    /// 没有空槽则替换 `addedSeq` 最小（最旧）的小窗并沿用它的槽位。
    private func insertAsSecondary(_ session: WebSession, preferSlot: Int?) -> Placement {
        let id = session.profile.id
        if let slot = firstFreeSlot(preferring: preferSlot) {
            sessions[id] = session
            slotIDs[slot] = id
            ages[id] = nextAge
            nextAge += 1
            return Placement(slot: slot, evicted: nil)
        }
        let index = oldestSlotIndex() ?? 0
        let evictedID = slotIDs[index] ?? ""
        let evicted = sessions.removeValue(forKey: evictedID)
        ages[evictedID] = nil
        sessions[id] = session
        slotIDs[index] = id
        ages[id] = nextAge
        nextAge += 1
        return Placement(slot: index, evicted: evicted)
    }

    /// 只有主窗拥有完整网页交互；小窗与背景托架只通过原生遮罩接收点击切换。
    /// 主窗是连接主页时（primaryID == nil），所有网页都在小窗里，全部不可交互。
    private func syncInteraction() {
        for (id, session) in sessions { session.isInteractiveWindow = (id == primaryID) }
        syncMemoryDegradation()
    }

    // MARK: 内存降级

    /// 收到系统内存警告：主窗保持实时，副窗摘除 WebView 并改为最后帧预览。
    /// 由 RootView 在应用生命周期内转发，不依赖分屏视图是否正在显示。
    func handleMemoryWarning() {
        memoryPressure = true
        syncMemoryDegradation()
    }

    func pausedFrame(for id: String) -> UIImage? {
        degradedIDs.contains(id) ? pausedFrames[id] : nil
    }

    /// A callback owns exactly one capture on one WebSession. An old callback
    /// must not even remove a newer pending request for the same profile ID.
    func beginPausedPreview(for session: WebSession) -> (@MainActor (UIImage?) -> Void)? {
        let id = session.profile.id
        guard sessions[id] === session, slotIndex(of: id) != nil,
              !degradedIDs.contains(id), pendingSnapshots[id] == nil else { return nil }
        let generation = UUID()
        pendingSnapshots[id] = generation
        return { [weak self, weak session] image in
            guard let self, let session, self.sessions[id] === session,
                  self.pendingSnapshots[id] == generation, self.slotIndex(of: id) != nil else { return }
            self.pendingSnapshots[id] = nil
            guard let image else { return }
            self.pausedFrames[id] = image
            self.degradedIDs.insert(id)
        }
    }

    private func syncMemoryDegradation() {
        let live = Set(slotIDs.compactMap { $0 })
        // 提升为主窗、移除或清空后不再保留暂停帧；主窗始终恢复实时。
        pendingSnapshots = pendingSnapshots.filter { live.contains($0.key) }
        degradedIDs.formIntersection(live)
        pausedFrames = pausedFrames.filter { live.contains($0.key) }
        degradeSlotsIfNeeded()
    }

    private func degradeSlotsIfNeeded() {
        guard memoryPressure else { return }
        for session in slotSessions {
            guard let complete = beginPausedPreview(for: session) else { continue }
            session.webView.takeSnapshot(with: nil) { image, _ in
                Task { @MainActor in complete(image) }
            }
        }
    }

    private func persist() {
        guard let defaults else { return }
        layoutPreference.save(to: defaults)
    }
}
