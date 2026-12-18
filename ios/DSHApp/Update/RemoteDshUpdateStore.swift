import Foundation
import Observation

/// A job the client is actively following. `job == nil` represents a 409 lock holder with no
/// readable task; the client keeps polling instead of allowing a second POST.
struct RemoteDshUpdateProgress: Equatable, Sendable {
    var job: RemoteDshUpdateJob?
    var current: String?
    var latest: String?
    var connectionInterrupted: Bool
    /// The POST outcome was uncertain (timeout / network / 5xx). Stay in an active state
    /// and reconcile with GET before reporting failure.
    var confirmingStart: Bool = false
}

struct RemoteDshUpdateFailureInfo: Equatable, Sendable {
    var message: String
    var current: String?
    var latest: String?
    var updateAvailable: Bool
}

enum RemoteDshUpdatePhase: Equatable, Sendable {
    case confirming
    case waitingForTask
    case preparing
    case staging
    case switching
    case reconnecting
}

/// Per-connection update state. `completed` deliberately has no separate case: a completed
/// job becomes `.upToDate` with the new version and clears the button badge.
enum RemoteDshUpdateState: Equatable, Sendable {
    case unknown
    case unsupported
    case upToDate(current: String)
    case available(current: String, latest: String)
    case updating(RemoteDshUpdateProgress)
    case failed(RemoteDshUpdateFailureInfo)

    /// Only an active update or a failed update whose server still reports an available newer
    /// version shows the ellipsis badge. A failed task keeps the badge when it is still retryable.
    var showsUpdateDot: Bool {
        switch self {
        case .available:
            return true
        case .failed(let failure):
            return failure.updateAvailable && !(failure.latest ?? "").isEmpty
        default:
            return false
        }
    }

    var isUpdating: Bool {
        if case .updating = self { return true }
        return false
    }

    var updatingProgress: RemoteDshUpdateProgress? {
        if case .updating(let progress) = self { return progress }
        return nil
    }

    var failureInfo: RemoteDshUpdateFailureInfo? {
        if case .failed(let failure) = self { return failure }
        return nil
    }

    var currentVersion: String? {
        switch self {
        case .upToDate(let current):
            return current
        case .available(let current, _):
            return current
        case .updating(let progress):
            return progress.current
        case .failed(let failure):
            return failure.current
        case .unknown, .unsupported:
            return nil
        }
    }

    /// The version an update menu action would request. A failed update keeps its retry target
    /// only while the server still reports that an update is available.
    var updateTarget: String? {
        switch self {
        case .available(_, let latest):
            return latest
        case .failed(let failure):
            guard failure.updateAvailable, let latest = failure.latest, !latest.isEmpty else { return nil }
            return latest
        default:
            return nil
        }
    }

    var versionInfo: (current: String?, latest: String?, updateAvailable: Bool) {
        switch self {
        case .available(let current, let latest):
            return (current, latest, true)
        case .updating(let progress):
            return (progress.current, progress.latest, progress.latest != nil)
        case .failed(let failure):
            return (failure.current, failure.latest, failure.updateAvailable)
        case .upToDate(let current):
            return (current, nil, false)
        case .unknown, .unsupported:
            return (nil, nil, false)
        }
    }

    var updatePhase: RemoteDshUpdatePhase? {
        guard case .updating(let progress) = self else { return nil }
        if progress.confirmingStart, progress.job == nil { return .confirming }
        if let job = progress.job {
            switch job.state {
            case .switching:
                return .switching
            case .queued:
                return progress.connectionInterrupted ? .reconnecting : .preparing
            case .staging:
                return progress.connectionInterrupted ? .reconnecting : .staging
            case .unknown:
                return progress.connectionInterrupted ? .reconnecting : .preparing
            case .completed, .failed:
                return progress.connectionInterrupted ? .reconnecting : .preparing
            }
        }
        return progress.connectionInterrupted ? .reconnecting : .waitingForTask
    }
}

struct RemoteDshUpdateCompletion: Equatable, Sendable {
    let profileID: String
    let version: String
}

enum RemoteDshUpdateNoticeKind: Equatable, Sendable {
    case started
    case completed
    case failed
}

/// A persistent, dismissible reminder for one connection's remote update attempt. It lives in
/// the observable store (not in a one-shot SwiftUI event) so leaving the menu, changing tabs or
/// backgrounding the app does not lose the "started / finished / failed" feedback.
struct RemoteDshUpdateNotice: Equatable, Sendable, Identifiable {
    let profileID: String
    let kind: RemoteDshUpdateNoticeKind
    /// Target version for `.started` / `.failed`; installed version for `.completed`.
    let version: String?
    let current: String?
    let message: String?
    let createdAt: Date

    var id: String { profileID }
}

/// Actor-backed semaphore limiting total concurrent remote update HTTP requests across refresh
/// calls, foreground refreshes and polling.
private actor RemoteDshUpdateGate {
    private var available: Int
    private var waiters: [CheckedContinuation<Void, Never>] = []

    init(limit: Int) {
        let clamped = max(1, limit)
        available = clamped
    }

    private func acquire() async {
        if available > 0 {
            available -= 1
            return
        }
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            waiters.append(continuation)
        }
    }

    private func release() {
        if waiters.isEmpty {
            available += 1
        } else {
            let waiter = waiters.removeFirst()
            waiter.resume()
        }
    }

    func run<T: Sendable>(_ operation: @Sendable () async -> T) async -> T {
        await acquire()
        let value = await operation()
        release()
        return value
    }
}

/// In-memory, per-profile remote DSH update state. Holds no persistence; tokens stay only in
/// private request targets and are never logged or placed in URLs.
@Observable @MainActor
final class RemoteDshUpdateStore {
    static let shared = RemoteDshUpdateStore()

    private(set) var states: [String: RemoteDshUpdateState] = [:]
    /// Latest persistent reminder per connection. A completed reminder stays until dismissed,
    /// just like a failed one; a new attempt replaces the previous reminder for that profile.
    private(set) var notices: [String: RemoteDshUpdateNotice] = [:]
    private(set) var lastCheckedAt: [String: Date] = [:]
    private(set) var submitting: Set<String> = []

    @ObservationIgnored private let client: RemoteDshUpdateClient
    @ObservationIgnored private let gate: RemoteDshUpdateGate
    @ObservationIgnored private let pollInitialDelay: TimeInterval
    @ObservationIgnored private let pollBackoffMultiplier: Double
    @ObservationIgnored private let pollMaxDelay: TimeInterval
    @ObservationIgnored private let sleep: @Sendable (TimeInterval) async -> Void
    @ObservationIgnored private let now: @Sendable () -> Date
    @ObservationIgnored private var targets: [String: RemoteDshUpdateTarget] = [:]
    @ObservationIgnored private var generations: [String: Int] = [:]
    /// Invalidates GET responses that were issued before a POST outcome was adopted.
    /// A slow pre-POST GET must never clobber a confirmed/accepted `.updating` state.
    @ObservationIgnored private var responseEpochs: [String: Int] = [:]
    @ObservationIgnored private var inFlight: Set<String> = []
    @ObservationIgnored private var foreground = false
    @ObservationIgnored private var pollingTask: Task<Void, Never>?
    @ObservationIgnored private var pollEpoch = 0

    init(client: RemoteDshUpdateClient = .live,
         maxConcurrentRequests: Int = 4,
         pollInitialDelay: TimeInterval = 1.5,
         pollBackoffMultiplier: Double = 1.5,
         pollMaxDelay: TimeInterval = 5,
         sleep: @escaping @Sendable (TimeInterval) async -> Void = { delay in
             try? await Task.sleep(nanoseconds: UInt64(max(0, delay) * 1_000_000_000))
         },
         now: @escaping @Sendable () -> Date = { Date() }) {
        self.client = client
        self.gate = RemoteDshUpdateGate(limit: maxConcurrentRequests)
        self.pollInitialDelay = max(0.05, pollInitialDelay)
        self.pollBackoffMultiplier = max(1, pollBackoffMultiplier)
        self.pollMaxDelay = max(self.pollInitialDelay, pollMaxDelay)
        self.sleep = sleep
        self.now = now
    }

    // MARK: - Queries

    func state(for profileID: String) -> RemoteDshUpdateState {
        states[profileID] ?? .unknown
    }

    /// UI badge rule: no badge while a POST is in flight, otherwise only active/retryable states.
    func showsUpdateDot(for profileID: String) -> Bool {
        !submitting.contains(profileID) && state(for: profileID).showsUpdateDot
    }

    func isSubmitting(_ profileID: String) -> Bool {
        submitting.contains(profileID)
    }

    /// Reminders ordered oldest first for a stable list across re-renders and foreground returns.
    var orderedNotices: [RemoteDshUpdateNotice] {
        notices.values.sorted {
            if $0.createdAt != $1.createdAt { return $0.createdAt < $1.createdAt }
            return $0.profileID < $1.profileID
        }
    }

    /// Compatibility projection for the existing completed-only banner and tests.
    var completionNotice: RemoteDshUpdateCompletion? {
        notices.values
            .filter { $0.kind == .completed }
            .max { $0.createdAt < $1.createdAt }
            .map { RemoteDshUpdateCompletion(profileID: $0.profileID, version: $0.version ?? "") }
    }

    func notice(for profileID: String) -> RemoteDshUpdateNotice? {
        notices[profileID]
    }

    func dismissNotice(for profileID: String) {
        notices.removeValue(forKey: profileID)
    }

    func dismissCompletionNotice() {
        let completedIDs = notices.compactMap { $0.value.kind == .completed ? $0.key : nil }
        for id in completedIDs { notices.removeValue(forKey: id) }
    }

    /// Publishes a reminder without resetting its timestamp when the same reminder is observed
    /// again (for example after a foreground refresh reads the same completed/failed job).
    private func publishNotice(_ kind: RemoteDshUpdateNoticeKind,
                               profileID: String,
                               version: String? = nil,
                               current: String? = nil,
                               message: String? = nil) {
        let normalizedVersion = nonEmpty(version)
        let normalizedCurrent = nonEmpty(current)
        let normalizedMessage = nonEmpty(message)
        if let existing = notices[profileID],
           existing.kind == kind,
           existing.version == normalizedVersion,
           existing.current == normalizedCurrent,
           existing.message == normalizedMessage {
            return
        }
        notices[profileID] = RemoteDshUpdateNotice(profileID: profileID,
                                                   kind: kind,
                                                   version: normalizedVersion,
                                                   current: normalizedCurrent,
                                                   message: normalizedMessage,
                                                   createdAt: now())
    }

    private func clearStartedNoticeIfNeeded(for profileID: String) {
        if notices[profileID]?.kind == .started {
            notices.removeValue(forKey: profileID)
        }
    }

    // MARK: - Lifecycle and reconciliation

    /// Drops state for deleted profiles and for profiles whose token, address or HTTP permission
    /// changed. Returns the affected profile ids so a caller can refetch only what is new.
    @discardableResult
    func reconcile(profiles: [ConnectionProfile]) -> Set<String> {
        var incoming: [String: ConnectionProfile] = [:]
        for profile in profiles { incoming[profile.id] = profile }

        var changed = Set<String>()
        for id in Array(targets.keys) where incoming[id] == nil {
            invalidate(profileID: id)
            changed.insert(id)
        }
        for (id, profile) in incoming {
            let newTarget = RemoteDshUpdateTarget(profile: profile)
            let oldTarget = targets[id]
            guard newTarget != oldTarget else { continue }
            if let newTarget {
                targets[id] = newTarget
                generations[id, default: 0] += 1
                states.removeValue(forKey: id)
                lastCheckedAt.removeValue(forKey: id)
                notices.removeValue(forKey: id)
            } else {
                invalidate(profileID: id)
            }
            changed.insert(id)
        }
        return changed
    }

    private func invalidate(profileID id: String) {
        targets.removeValue(forKey: id)
        generations[id, default: 0] += 1
        responseEpochs.removeValue(forKey: id)
        states.removeValue(forKey: id)
        lastCheckedAt.removeValue(forKey: id)
        submitting.remove(id)
        notices.removeValue(forKey: id)
    }

    /// Called whenever the connection home appears (including returning to it): refreshes every
    /// connection that has a usable saved token.
    func homeAppeared(profiles: [ConnectionProfile]) async {
        foreground = true
        _ = reconcile(profiles: profiles)
        await performRefresh(ids: Set(targets.keys))
        updatePollingState()
    }

    /// Foreground return: stop nothing here, immediately re-query every token-bearing profile
    /// (including one whose task was in progress while the app was backgrounded) and resume
    /// polling when the server still reports an active job.
    func appBecameActive(profiles: [ConnectionProfile]) async {
        foreground = true
        _ = reconcile(profiles: profiles)
        await performRefresh(ids: Set(targets.keys))
        updatePollingState()
    }

    /// Background entry: cancel polling but keep the last known updating state for the return.
    func appBecameInactive() {
        foreground = false
        stopPolling()
    }

    /// Manual refresh for a subset of profiles (used after profile edits and by tests).
    func refresh(profiles: [ConnectionProfile], only: Set<String>? = nil) async {
        _ = reconcile(profiles: profiles)
        let ids: Set<String>
        if let only {
            ids = only.filter { targets[$0] != nil }
        } else {
            ids = Set(targets.keys)
        }
        await performRefresh(ids: ids)
        updatePollingState()
    }

    // MARK: - Starting an update

    /// Sends one POST for a profile whose state currently offers an update. Concurrent calls
    /// for the same profile are ignored; a 202/409 adopts the returned task and starts polling.
    func submitUpdate(for profileID: String) async {
        guard !submitting.contains(profileID),
              let target = targets[profileID],
              let generation = generations[profileID],
              state(for: profileID).updateTarget != nil else { return }
        let previous = state(for: profileID)
        submitting.insert(profileID)
        defer { submitting.remove(profileID) }

        let result = await gate.run { [client] in
            await client.postUpdate(target)
        }
        guard generations[profileID] == generation else { return }
        lastCheckedAt[profileID] = now()
        // Any GET that started before this POST outcome is stale. It may still carry the
        // pre-update cache (job: nil, updateAvailable: true) and must not undo adoption.
        responseEpochs[profileID, default: 0] += 1
        applyPostResult(result, id: profileID, previous: previous)
        updatePollingState()
    }

    // MARK: - Fetching

    private struct WorkItem: Sendable {
        let id: String
        let generation: Int
        let responseEpoch: Int
        let key: String
        let target: RemoteDshUpdateTarget
    }

    private func performRefresh(ids: Set<String>) async {
        var work: [WorkItem] = []
        for id in ids.sorted() {
            guard let target = targets[id], let generation = generations[id] else { continue }
            let responseEpoch = responseEpochs[id] ?? 0
            let key = "\(id)#\(generation)#\(responseEpoch)"
            guard !inFlight.contains(key) else { continue }
            inFlight.insert(key)
            work.append(WorkItem(id: id, generation: generation, responseEpoch: responseEpoch,
                                 key: key, target: target))
        }
        guard !work.isEmpty else { return }

        let client = self.client
        let gate = self.gate
        await withTaskGroup(of: Void.self) { group in
            for item in work {
                group.addTask { [weak self] in
                    let result = await gate.run { await client.getStatus(item.target) }
                    await self?.applyFetchResult(result, item: item)
                }
            }
            await group.waitForAll()
        }
    }

    private func applyFetchResult(_ result: Result<RemoteDshUpdateStatus, RemoteDshUpdateError>, item: WorkItem) {
        inFlight.remove(item.key)
        guard generations[item.id] == item.generation,
              (responseEpochs[item.id] ?? 0) == item.responseEpoch,
              targets[item.id] != nil else { return }
        lastCheckedAt[item.id] = now()
        let previous = states[item.id] ?? .unknown
        switch result {
        case .failure(let error):
            applyFetchFailure(error, id: item.id, previous: previous)
        case .success(let status):
            applyStatus(status, id: item.id, previous: previous)
        }
        updatePollingState()
    }

    private func applyFetchFailure(_ error: RemoteDshUpdateError, id: String, previous: RemoteDshUpdateState) {
        if case .updating(let progress) = previous, error != .unauthorized {
            // A switching gateway, a closed connection or a timed out request is expected while
            // it restarts: stay in updating and keep retrying with backoff instead of failing.
            states[id] = .updating(RemoteDshUpdateProgress(job: progress.job,
                                                          current: progress.current,
                                                          latest: progress.latest,
                                                          connectionInterrupted: true,
                                                          confirmingStart: progress.confirmingStart))
            return
        }
        switch error {
        case .unauthorized:
            states[id] = .unknown
        case .notFound, .unsupported, .invalidResponse:
            states[id] = .unsupported
        case .timedOut, .network, .httpStatus, .invalidBaseURL:
            states[id] = .unknown
        }
    }

    private func applyStatus(_ status: RemoteDshUpdateStatus, id: String, previous: RemoteDshUpdateState) {
        let wasUpdating = previous.isUpdating
        let latest = nonEmpty(status.latest)
        let current = nonEmpty(status.current)

        if let job = status.job {
            switch job.state {
            case .queued, .staging, .switching, .unknown:
                let progress = RemoteDshUpdateProgress(job: job,
                                                       current: current ?? nonEmpty(job.previous),
                                                       latest: latest ?? nonEmpty(job.target),
                                                       connectionInterrupted: false)
                states[id] = .updating(progress)
                // Publish "started" once a readable job is confirmed. This also covers a
                // POST whose outcome was uncertain (timeout/5xx) or a 409 lock without a job.
                if !wasUpdating || previous.updatingProgress?.job == nil {
                    publishNotice(.started, profileID: id, version: progress.latest, current: progress.current)
                }
            case .completed:
                let newVersion = current ?? nonEmpty(job.target) ?? ""
                // Gateways keep the last terminal job until the next accepted POST. A
                // completed job from an earlier update must not hide a newer available one.
                if status.updateAvailable, let latest, latest != newVersion {
                    states[id] = .available(current: newVersion, latest: latest)
                } else {
                    states[id] = .upToDate(current: newVersion)
                }
                if wasUpdating || previous.failureInfo != nil {
                    publishNotice(.completed, profileID: id, version: newVersion, current: newVersion)
                }
            case .failed:
                let message = nonEmpty(job.error) ?? String(localized: "更新失败，请重试。")
                let target = latest ?? nonEmpty(job.target)
                let available = status.updateAvailable && target != nil
                let currentVersion = current ?? nonEmpty(job.previous)
                states[id] = .failed(RemoteDshUpdateFailureInfo(message: message,
                                                                 current: currentVersion,
                                                                 latest: target,
                                                                 updateAvailable: available))
                let previousFailure = previous.failureInfo
                let failureChanged = previousFailure?.message != message || previousFailure?.latest != target
                if wasUpdating || failureChanged {
                    publishNotice(.failed, profileID: id, version: target, current: currentVersion, message: message)
                }
            }
            return
        }

        if wasUpdating {
            if let progress = previous.updatingProgress, progress.job == nil, progress.confirmingStart {
                // A POST timed out / failed without a definitive answer and GET now shows
                // no readable job. Nothing is known to be running: reconcile, do not fail.
                if status.updateAvailable, let latest {
                    states[id] = .available(current: current ?? "", latest: latest)
                } else {
                    states[id] = .upToDate(current: current ?? "")
                }
                clearStartedNoticeIfNeeded(for: id)
                return
            }
            // A 409 with a lock but no readable task must keep waiting while the server still
            // reports an update; a vanished task for a normal update falls back to available.
            if let progress = previous.updatingProgress, progress.job == nil,
               status.updateAvailable, let latest {
                states[id] = .updating(RemoteDshUpdateProgress(job: nil,
                                                              current: current,
                                                              latest: latest,
                                                              connectionInterrupted: false))
                return
            }
            if status.updateAvailable, let latest {
                states[id] = .available(current: current ?? "", latest: latest)
            } else {
                states[id] = .upToDate(current: current ?? "")
            }
            clearStartedNoticeIfNeeded(for: id)
            return
        }

        if status.updateAvailable, let latest {
            states[id] = .available(current: current ?? "", latest: latest)
        } else {
            states[id] = .upToDate(current: current ?? "")
        }
    }

    private func applyPostResult(_ result: Result<RemoteDshUpdatePostOutcome, RemoteDshUpdateError>,
                                 id: String,
                                 previous: RemoteDshUpdateState) {
        switch result {
        case .failure(let error):
            applyPostFailure(error, id: id, previous: previous)
        case .success(let outcome):
            switch outcome {
            case .accepted(let job):
                adopt(job, id: id, previous: previous)
            case .alreadyRunning(let job, _):
                if let job {
                    adopt(job, id: id, previous: previous)
                } else {
                    let info = previous.versionInfo
                    states[id] = .updating(RemoteDshUpdateProgress(job: nil,
                                                                  current: info.current,
                                                                  latest: info.latest,
                                                                  connectionInterrupted: false))
                    publishNotice(.started, profileID: id, version: info.latest, current: info.current)
                }
            case .upToDate(let current, _):
                let version = nonEmpty(current) ?? previous.currentVersion ?? ""
                states[id] = .upToDate(current: version)
                notices.removeValue(forKey: id)
            }
        }
    }

    private func adopt(_ job: RemoteDshUpdateJob, id: String, previous: RemoteDshUpdateState) {
        let info = previous.versionInfo
        let target = info.latest ?? nonEmpty(job.target) ?? nonEmpty(job.previous)
        switch job.state {
        case .queued, .staging, .switching, .unknown:
            states[id] = .updating(RemoteDshUpdateProgress(job: job,
                                                          current: info.current ?? nonEmpty(job.previous),
                                                          latest: target,
                                                          connectionInterrupted: false))
            publishNotice(.started, profileID: id, version: target,
                          current: info.current ?? nonEmpty(job.previous))
        case .completed:
            let version = nonEmpty(job.target) ?? info.current ?? ""
            states[id] = .upToDate(current: version)
            publishNotice(.completed, profileID: id, version: version, current: version)
        case .failed:
            let message = nonEmpty(job.error) ?? String(localized: "更新失败，请重试。")
            let latest = target
            let currentVersion = info.current ?? nonEmpty(job.previous)
            states[id] = .failed(RemoteDshUpdateFailureInfo(message: message,
                                                             current: currentVersion,
                                                             latest: latest,
                                                             updateAvailable: info.updateAvailable && latest != nil))
            publishNotice(.failed, profileID: id, version: latest, current: currentVersion, message: message)
        }
    }

    private func applyPostFailure(_ error: RemoteDshUpdateError, id: String, previous: RemoteDshUpdateState) {
        switch error {
        case .unauthorized:
            states[id] = .unknown
            notices.removeValue(forKey: id)
        case .notFound, .unsupported, .invalidResponse:
            states[id] = .unsupported
            notices.removeValue(forKey: id)
        case .invalidBaseURL:
            markPostFailed(id: id, previous: previous, message: String(localized: "无法更新：连接地址无效。"))
        case .timedOut:
            markPostUncertain(id: id, previous: previous)
        case .network:
            markPostUncertain(id: id, previous: previous)
        case .httpStatus(let code):
            if (400...499).contains(code), code != 408, code != 425, code != 429 {
                markPostFailed(id: id, previous: previous,
                               message: String(localized: "更新请求失败（HTTP \(String(describing: code))）。"))
            } else {
                // A timeout status, lock timeout, rate limit or proxy 5xx does not prove
                // that the update did not start. Reconcile with GET and keep polling.
                markPostUncertain(id: id, previous: previous)
            }
        }
    }

    private func markPostUncertain(id: String, previous: RemoteDshUpdateState) {
        let info = previous.versionInfo
        states[id] = .updating(RemoteDshUpdateProgress(job: nil,
                                                      current: info.current,
                                                      latest: info.latest,
                                                      connectionInterrupted: false,
                                                      confirmingStart: true))
    }

    private func markPostFailed(id: String, previous: RemoteDshUpdateState, message: String) {
        let info = previous.versionInfo
        states[id] = .failed(RemoteDshUpdateFailureInfo(message: message,
                                                         current: info.current,
                                                         latest: info.latest,
                                                         updateAvailable: info.updateAvailable && info.latest != nil))
        publishNotice(.failed, profileID: id, version: info.latest, current: info.current, message: message)
    }

    private func nonEmpty(_ value: String?) -> String? {
        guard let value, !value.isEmpty else { return nil }
        return value
    }

    // MARK: - Polling

    private func updatePollingState() {
        let hasUpdating = states.values.contains { $0.isUpdating }
        guard foreground, hasUpdating else {
            stopPolling()
            return
        }
        guard pollingTask == nil else { return }
        pollEpoch += 1
        let epoch = pollEpoch
        pollingTask = Task { [weak self] in
            await self?.runPollLoop(epoch: epoch)
        }
    }

    private func stopPolling() {
        guard pollingTask != nil else { return }
        pollEpoch += 1
        pollingTask?.cancel()
        pollingTask = nil
    }

    private func runPollLoop(epoch: Int) async {
        var delay = pollInitialDelay
        while epoch == pollEpoch, foreground, !Task.isCancelled {
            let activeIDs = Set(states.compactMap { $0.value.isUpdating ? $0.key : nil })
            guard !activeIDs.isEmpty else { break }
            await sleep(delay)
            guard epoch == pollEpoch, foreground, !Task.isCancelled else { break }
            let stillActive = Set(states.compactMap { $0.value.isUpdating ? $0.key : nil })
            guard !stillActive.isEmpty else { break }
            await performRefresh(ids: stillActive)
            delay = min(delay * pollBackoffMultiplier, pollMaxDelay)
        }
        if epoch == pollEpoch {
            pollingTask = nil
        }
    }

    /// Test helper: waits for the foreground poll loop to finish after terminal states or
    /// background cancellation. Production code never needs to wait synchronously.
    func waitForPollingToStop() async {
        while let task = pollingTask {
            await task.value
        }
    }
}
