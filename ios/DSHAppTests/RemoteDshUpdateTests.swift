import Foundation
import Testing
@testable import DSHApp

// MARK: - Shared fixtures

private let sampleToken = "dshctl_test_device_token"

private func updateProfile(_ id: String,
                           token: String? = sampleToken,
                           baseURL: String? = nil,
                           allowHTTP: Bool = false) -> ConnectionProfile {
    var profile = ConnectionProfile(id: id,
                                    name: "Update \(id)",
                                    baseUrl: baseURL ?? "https://update.invalid/\(id)",
                                    token: token)
    profile.allowPrivateHttp = allowHTTP
    return profile
}

private func updateStatus(current: String = "0.3.0-rc.3",
                          latest: String? = "0.3.0-rc.4",
                          updateAvailable: Bool = true,
                          job: RemoteDshUpdateJob? = nil,
                          supported: Bool = true,
                          protocolVersion: Int = 1) -> RemoteDshUpdateStatus {
    RemoteDshUpdateStatus(protocolVersion: protocolVersion,
                          supported: supported,
                          current: current,
                          channel: "rc",
                          latest: latest,
                          updateAvailable: updateAvailable,
                          checkedAt: 1_766_000_000,
                          job: job)
}

private func updateJob(_ state: RemoteDshUpdateJobState,
                       id: String = "job-1",
                       target: String = "0.3.0-rc.4",
                       error: String? = nil) -> RemoteDshUpdateJob {
    RemoteDshUpdateJob(id: id,
                       state: state,
                       target: target,
                       previous: "0.3.0-rc.3",
                       error: error)
}

private actor RemoteUpdateStub {
    private var statuses: [String: [Result<RemoteDshUpdateStatus, RemoteDshUpdateError>]]
    private var posts: [String: [Result<RemoteDshUpdatePostOutcome, RemoteDshUpdateError>]]
    private let defaultStatus: Result<RemoteDshUpdateStatus, RemoteDshUpdateError>?
    private let defaultPost: Result<RemoteDshUpdatePostOutcome, RemoteDshUpdateError>?
    private let delayNanos: UInt64

    private(set) var getCalls: [String] = []
    private(set) var postCalls: [String] = []
    private(set) var lastTargets: [String: RemoteDshUpdateTarget] = [:]
    private(set) var active = 0
    private(set) var maxActive = 0

    init(statuses: [String: [Result<RemoteDshUpdateStatus, RemoteDshUpdateError>]] = [:],
         posts: [String: [Result<RemoteDshUpdatePostOutcome, RemoteDshUpdateError>]] = [:],
         defaultStatus: Result<RemoteDshUpdateStatus, RemoteDshUpdateError>? = nil,
         defaultPost: Result<RemoteDshUpdatePostOutcome, RemoteDshUpdateError>? = nil,
         delayNanos: UInt64 = 0) {
        self.statuses = statuses
        self.posts = posts
        self.defaultStatus = defaultStatus
        self.defaultPost = defaultPost
        self.delayNanos = delayNanos
    }

    private func id(for target: RemoteDshUpdateTarget) -> String {
        target.baseURL.lastPathComponent
    }

    private func next<T>(from queue: inout [T], fallback: T?) -> T? {
        if queue.isEmpty { return fallback }
        let value = queue[0]
        if queue.count > 1 { queue.removeFirst() }
        return value
    }

    func get(_ target: RemoteDshUpdateTarget) async -> Result<RemoteDshUpdateStatus, RemoteDshUpdateError> {
        let id = id(for: target)
        getCalls.append(id)
        lastTargets[id] = target
        active += 1
        maxActive = max(maxActive, active)
        if delayNanos > 0 { try? await Task.sleep(nanoseconds: delayNanos) }
        active -= 1
        var queue = statuses[id] ?? []
        let result = next(from: &queue, fallback: defaultStatus)
        statuses[id] = queue
        return result ?? .failure(.invalidResponse)
    }

    func post(_ target: RemoteDshUpdateTarget) async -> Result<RemoteDshUpdatePostOutcome, RemoteDshUpdateError> {
        let id = id(for: target)
        postCalls.append(id)
        lastTargets[id] = target
        var queue = posts[id] ?? []
        let result = next(from: &queue, fallback: defaultPost)
        posts[id] = queue
        return result ?? .failure(.invalidResponse)
    }

    func setStatuses(_ results: [Result<RemoteDshUpdateStatus, RemoteDshUpdateError>], for id: String) {
        statuses[id] = results
    }
}

private actor SleepRecorder {
    private(set) var delays: [TimeInterval] = []

    func sleep(_ delay: TimeInterval) async {
        delays.append(delay)
        await Task.yield()
    }
}

// MARK: - API client tests

struct RemoteDshUpdateAPITests {
    @Test func newUpdateCopyIsLocalizedInBothLanguages() throws {
        let enPath = try #require(Bundle.main.path(forResource: "en", ofType: "lproj"))
        let zhPath = try #require(Bundle.main.path(forResource: "zh-Hans", ofType: "lproj"))
        let english = try #require(Bundle(path: enPath))
        let chinese = try #require(Bundle(path: zhPath))

        #expect(chinese.localizedString(forKey: "有可用更新", value: nil, table: nil) == "有可用更新")
        #expect(english.localizedString(forKey: "有可用更新", value: nil, table: nil) == "Update available")
        #expect(chinese.localizedString(forKey: "正在更新桌面端 DSH…", value: nil, table: nil) == "正在更新桌面端 DSH…")
        #expect(english.localizedString(forKey: "正在更新桌面端 DSH…", value: nil, table: nil) == "Updating desktop DSH…")
        #expect(chinese.localizedString(forKey: "更新桌面端 DSH 至 %@", value: nil, table: nil) == "更新桌面端 DSH 至 %@")
        #expect(english.localizedString(forKey: "更新桌面端 DSH 至 %@", value: nil, table: nil) == "Update desktop DSH to %@")
        #expect(english.localizedString(forKey: "更新失败：%@", value: nil, table: nil) == "Update failed: %@")
        #expect(english.localizedString(forKey: "桌面端 DSH 已更新到 %@。重新打开工作区即可使用新版本。", value: nil, table: nil)
                == "Desktop DSH was updated to %@. Reopen the workspace to use the new version.")
    }

    @Test func requestUsesBearerWithoutCookiesAndNormalizesEndpoint() throws {
        let token = "dshctl_secret_token"
        let base = try #require(URL(string: "https://fixture.invalid/path/prefix"))
        let target = RemoteDshUpdateTarget(baseURL: base, token: token)
        let get = try #require(RemoteDshUpdateAPI.makeRequest(target: target, method: .get))

        #expect(get.httpMethod == "GET")
        #expect(get.url?.path == "/path/prefix/__dshctl/v1/dsh/update")
        #expect(get.url?.absoluteString.contains(token) == false)
        #expect(get.value(forHTTPHeaderField: "Authorization") == "Bearer \(token)")
        #expect(get.value(forHTTPHeaderField: "Cookie") == nil)
        #expect(get.value(forHTTPHeaderField: "Accept") == "application/json")
        #expect(get.timeoutInterval == 5)

        let post = try #require(RemoteDshUpdateAPI.makeRequest(target: target, method: .post))
        #expect(post.httpMethod == "POST")
        #expect(post.httpBody == Data("{}".utf8))
        #expect(post.value(forHTTPHeaderField: "Content-Type") == "application/json")
        #expect(post.value(forHTTPHeaderField: "Authorization") == "Bearer \(token)")
        #expect(post.timeoutInterval == 5)

        let trailing = RemoteDshUpdateTarget(baseURL: try #require(URL(string: "https://fixture.invalid/path/prefix/")), token: token)
        #expect(trailing.endpointURL?.path == "/path/prefix/__dshctl/v1/dsh/update")
        let root = RemoteDshUpdateTarget(baseURL: try #require(URL(string: "https://fixture.invalid")), token: token)
        #expect(root.endpointURL?.path == "/__dshctl/v1/dsh/update")
        let invalid = RemoteDshUpdateTarget(baseURL: try #require(URL(string: "ftp://fixture.invalid")), token: token)
        #expect(invalid.endpointURL == nil)
        #expect(RemoteDshUpdateAPI.makeRequest(target: invalid, method: .get) == nil)
    }

    @Test func targetRequiresSavedTokenAndHTTPConsent() {
        #expect(RemoteDshUpdateTarget(profile: updateProfile("none", token: nil)) == nil)
        #expect(RemoteDshUpdateTarget(profile: updateProfile("empty", token: "")) == nil)
        #expect(RemoteDshUpdateTarget(profile: updateProfile("newline", token: "token\nInjected: yes")) == nil)
        #expect(RemoteDshUpdateTarget(profile: updateProfile("http-blocked",
                                                             baseURL: "http://update.invalid/http-blocked",
                                                             allowHTTP: false)) == nil)
        #expect(RemoteDshUpdateTarget(profile: updateProfile("http-allowed",
                                                             baseURL: "http://update.invalid/http-allowed",
                                                             allowHTTP: true)) != nil)
        #expect(RemoteDshUpdateTarget(profile: updateProfile("https")) != nil)
    }

    @Test func getParsesProtocolOneStatus() async throws {
        let recorder = RequestRecorder()
        let id = RemoteUpdateFixtureRegistry.shared.register { request in
            recorder.append(request)
            return FixtureReply(body: Data(remoteStatusJSON(
                protocolVersion: 1,
                supported: true,
                updateAvailable: true,
                job: #"{"id":"job-1","state":"staging","target":"0.3.0-rc.4","previous":"0.3.0-rc.3","updated":null,"restarted":false,"error":null,"startedAt":1766000001,"finishedAt":null}"#
            ).utf8))
        }
        defer { RemoteUpdateFixtureRegistry.shared.unregister(id) }

        let target = RemoteDshUpdateTarget(baseURL: try #require(URL(string: "https://fixture.invalid/\(id)/prefix")), token: sampleToken)
        let result = await RemoteDshUpdateAPI.fetchStatus(target: target, configuration: fixtureConfiguration())
        let status = try result.get()
        #expect(status.protocolVersion == 1)
        #expect(status.supported)
        #expect(status.current == "0.3.0-rc.3")
        #expect(status.channel == "rc")
        #expect(status.latest == "0.3.0-rc.4")
        #expect(status.updateAvailable)
        #expect(status.checkedAt == 1_766_000_000)
        #expect(status.job?.id == "job-1")
        #expect(status.job?.state == .staging)
        #expect(status.job?.target == "0.3.0-rc.4")
        #expect(status.job?.restarted == false)

        let request = try #require(recorder.requests.first)
        #expect(request.httpMethod == "GET")
        #expect(request.url?.path.hasSuffix("/prefix/__dshctl/v1/dsh/update") == true)
        #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer \(sampleToken)")
        #expect(request.value(forHTTPHeaderField: "Cookie") == nil)
        #expect(request.url?.absoluteString.contains(sampleToken) == false)
    }

    @Test func getClassifiesInvalidAndUnsupportedResponses() async {
        let cases: [(FixtureReply, RemoteDshUpdateError)] = [
            (FixtureReply(status: 404), .notFound),
            (FixtureReply(status: 401), .unauthorized),
            (FixtureReply(body: Data("<html><body>DSH Web</body></html>".utf8)), .invalidResponse),
            (FixtureReply(body: Data("{".utf8)), .invalidResponse),
            (FixtureReply(body: Data(remoteStatusJSON(protocolVersion: 2, supported: true, updateAvailable: false).utf8)), .invalidResponse),
            (FixtureReply(body: Data(remoteStatusJSON(protocolVersion: 1, supported: false, updateAvailable: false).utf8)), .unsupported),
            (FixtureReply(body: Data(remoteStatusJSON(protocolVersion: 1, supported: true, updateAvailable: true, latest: nil).utf8)), .invalidResponse),
            (FixtureReply(status: 500), .httpStatus(500))
        ]
        for (reply, expected) in cases {
            let id = RemoteUpdateFixtureRegistry.shared.register { _ in reply }
            defer { RemoteUpdateFixtureRegistry.shared.unregister(id) }
            let target = RemoteDshUpdateTarget(baseURL: URL(string: "https://fixture.invalid/\(id)")!, token: sampleToken)
            let result = await RemoteDshUpdateAPI.fetchStatus(target: target, configuration: fixtureConfiguration())
            #expect(result == .failure(expected))
        }
    }

    @Test func getClassifiesTransportErrors() async {
        let cases: [(URLError, RemoteDshUpdateError)] = [
            (URLError(.timedOut), .timedOut),
            (URLError(.notConnectedToInternet), .network),
            (URLError(.cannotConnectToHost), .network)
        ]
        for (error, expected) in cases {
            let id = RemoteUpdateFixtureRegistry.shared.register { _ in FixtureReply(error: error) }
            defer { RemoteUpdateFixtureRegistry.shared.unregister(id) }
            let target = RemoteDshUpdateTarget(baseURL: URL(string: "https://fixture.invalid/\(id)")!, token: sampleToken)
            let result = await RemoteDshUpdateAPI.fetchStatus(target: target, configuration: fixtureConfiguration())
            #expect(result == .failure(expected))
        }
    }

    @Test func getAcceptsUnknownFutureJobStateAsActive() async throws {
        let id = RemoteUpdateFixtureRegistry.shared.register { _ in
            FixtureReply(body: Data(remoteStatusJSON(protocolVersion: 1,
                                                     supported: true,
                                                     updateAvailable: true,
                                                     job: #"{"id":"job-future","state":"verifying","target":"0.3.0-rc.4"}"#).utf8))
        }
        defer { RemoteUpdateFixtureRegistry.shared.unregister(id) }
        let target = RemoteDshUpdateTarget(baseURL: URL(string: "https://fixture.invalid/\(id)")!, token: sampleToken)
        let status = try await RemoteDshUpdateAPI.fetchStatus(target: target, configuration: fixtureConfiguration()).get()
        #expect(status.job?.state == .unknown("verifying"))
        #expect(status.job?.state.isActive == true)
    }

    @Test func postParsesAcceptedConflictAndUpToDate() async throws {
        let acceptedID = RemoteUpdateFixtureRegistry.shared.register { _ in
            FixtureReply(status: 202, body: Data(#"{"accepted":true,"job":{"id":"job-1","state":"queued","target":"0.3.0-rc.4","previous":"0.3.0-rc.3","updated":null,"restarted":null,"error":null,"startedAt":1766000001,"finishedAt":null}}"#.utf8))
        }
        defer { RemoteUpdateFixtureRegistry.shared.unregister(acceptedID) }
        let acceptedTarget = RemoteDshUpdateTarget(baseURL: URL(string: "https://fixture.invalid/\(acceptedID)")!, token: sampleToken)
        let accepted = try await RemoteDshUpdateAPI.startUpdate(target: acceptedTarget, configuration: fixtureConfiguration()).get()
        guard case .accepted(let acceptedJob) = accepted else {
            Issue.record("202 did not map to accepted")
            return
        }
        #expect(acceptedJob.id == "job-1")
        #expect(acceptedJob.state == .queued)
        #expect(acceptedJob.target == "0.3.0-rc.4")
        #expect(acceptedJob.previous == "0.3.0-rc.3")
        #expect(acceptedJob.startedAt == 1_766_000_001)

        let conflictID = RemoteUpdateFixtureRegistry.shared.register { _ in
            FixtureReply(status: 409, body: Data(#"{"accepted":false,"job":{"id":"job-2","state":"switching","target":"0.3.0-rc.4"},"error":"busy"}"#.utf8))
        }
        defer { RemoteUpdateFixtureRegistry.shared.unregister(conflictID) }
        let conflictTarget = RemoteDshUpdateTarget(baseURL: URL(string: "https://fixture.invalid/\(conflictID)")!, token: sampleToken)
        let conflict = try await RemoteDshUpdateAPI.startUpdate(target: conflictTarget, configuration: fixtureConfiguration()).get()
        #expect(conflict == .alreadyRunning(job: RemoteDshUpdateJob(id: "job-2", state: .switching, target: "0.3.0-rc.4"),
                                            error: "busy"))

        let lockedID = RemoteUpdateFixtureRegistry.shared.register { _ in
            FixtureReply(status: 409, body: Data(#"{"accepted":false,"job":null,"error":"dsh-install.lock is held"}"#.utf8))
        }
        defer { RemoteUpdateFixtureRegistry.shared.unregister(lockedID) }
        let lockedTarget = RemoteDshUpdateTarget(baseURL: URL(string: "https://fixture.invalid/\(lockedID)")!, token: sampleToken)
        let locked = try await RemoteDshUpdateAPI.startUpdate(target: lockedTarget, configuration: fixtureConfiguration()).get()
        #expect(locked == .alreadyRunning(job: nil, error: "dsh-install.lock is held"))

        let upToDateID = RemoteUpdateFixtureRegistry.shared.register { _ in
            FixtureReply(status: 200, body: Data(#"{"accepted":false,"reason":"up_to_date","current":"0.3.0-rc.3","latest":"0.3.0-rc.3"}"#.utf8))
        }
        defer { RemoteUpdateFixtureRegistry.shared.unregister(upToDateID) }
        let upToDateTarget = RemoteDshUpdateTarget(baseURL: URL(string: "https://fixture.invalid/\(upToDateID)")!, token: sampleToken)
        let upToDate = try await RemoteDshUpdateAPI.startUpdate(target: upToDateTarget, configuration: fixtureConfiguration()).get()
        #expect(upToDate == .upToDate(current: "0.3.0-rc.3", latest: "0.3.0-rc.3"))
    }

    @Test func postSendsJsonBodyAndMapsErrors() async throws {
        let recorder = RequestRecorder()
        let okID = RemoteUpdateFixtureRegistry.shared.register { request in
            recorder.append(request)
            return FixtureReply(status: 202, body: Data(#"{"accepted":true,"job":{"id":"job-1","state":"queued","target":"0.3.0-rc.4"}}"#.utf8))
        }
        defer { RemoteUpdateFixtureRegistry.shared.unregister(okID) }
        let okTarget = RemoteDshUpdateTarget(baseURL: URL(string: "https://fixture.invalid/\(okID)")!, token: sampleToken)
        _ = await RemoteDshUpdateAPI.startUpdate(target: okTarget, configuration: fixtureConfiguration())
        let request = try #require(recorder.requests.first)
        #expect(request.httpMethod == "POST")
        #expect(request.value(forHTTPHeaderField: "Content-Type") == "application/json")
        #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer \(sampleToken)")
        #expect(request.value(forHTTPHeaderField: "Cookie") == nil)
        #expect(request.url?.absoluteString.contains(sampleToken) == false)

        let errorCases: [(FixtureReply, RemoteDshUpdateError)] = [
            (FixtureReply(status: 401), .unauthorized),
            (FixtureReply(status: 404), .notFound),
            (FixtureReply(body: Data("<html>old gateway</html>".utf8)), .invalidResponse),
            (FixtureReply(status: 202, body: Data(#"{"accepted":true}"#.utf8)), .invalidResponse),
            (FixtureReply(status: 409, body: Data(#"{"accepted":true}"#.utf8)), .invalidResponse),
            (FixtureReply(status: 200, body: Data(#"{"accepted":false}"#.utf8)), .invalidResponse),
            (FixtureReply(status: 400, body: Data(#"{"reason":"unsupported"}"#.utf8)), .unsupported),
            (FixtureReply(status: 500), .httpStatus(500)),
            (FixtureReply(error: URLError(.timedOut)), .timedOut),
            (FixtureReply(error: URLError(.networkConnectionLost)), .network)
        ]
        for (reply, expected) in errorCases {
            let id = RemoteUpdateFixtureRegistry.shared.register { _ in reply }
            defer { RemoteUpdateFixtureRegistry.shared.unregister(id) }
            let target = RemoteDshUpdateTarget(baseURL: URL(string: "https://fixture.invalid/\(id)")!, token: sampleToken)
            let result = await RemoteDshUpdateAPI.startUpdate(target: target, configuration: fixtureConfiguration())
            #expect(result == .failure(expected))
        }
    }
}

private func remoteStatusJSON(protocolVersion: Int,
                              supported: Bool,
                              updateAvailable: Bool,
                              latest: String? = "0.3.0-rc.4",
                              job: String? = nil) -> String {
    let latestValue = latest.map { "\"\($0)\"" } ?? "null"
    let jobValue = job ?? "null"
    return """
    {"protocol":\(protocolVersion),"supported":\(supported),"current":"0.3.0-rc.3","channel":"rc","latest":\(latestValue),"updateAvailable":\(updateAvailable),"checkedAt":1766000000,"job":\(jobValue)}
    """
}

private func fixtureConfiguration() -> URLSessionConfiguration {
    let config = URLSessionConfiguration.ephemeral
    config.protocolClasses = [RemoteUpdateFixtureProtocol.self]
    return config
}

private struct FixtureReply: Sendable {
    var status: Int = 200
    var headers: [String: String] = ["Content-Type": "application/json"]
    var body: Data = Data()
    var error: URLError?
}

private final class RequestRecorder: @unchecked Sendable {
    private let lock = NSLock()
    private var values: [URLRequest] = []

    func append(_ request: URLRequest) {
        lock.lock()
        values.append(request)
        lock.unlock()
    }

    var requests: [URLRequest] {
        lock.lock()
        defer { lock.unlock() }
        return values
    }
}

private final class RemoteUpdateFixtureRegistry: @unchecked Sendable {
    static let shared = RemoteUpdateFixtureRegistry()
    private let lock = NSLock()
    private var handlers: [String: @Sendable (URLRequest) -> FixtureReply] = [:]

    func register(_ handler: @escaping @Sendable (URLRequest) -> FixtureReply) -> String {
        let id = UUID().uuidString
        lock.lock()
        handlers[id] = handler
        lock.unlock()
        return id
    }

    func unregister(_ id: String) {
        lock.lock()
        handlers.removeValue(forKey: id)
        lock.unlock()
    }

    func handler(for url: URL) -> (@Sendable (URLRequest) -> FixtureReply)? {
        let id = url.path.split(separator: "/").first.map(String.init) ?? ""
        lock.lock()
        defer { lock.unlock() }
        return handlers[id]
    }
}

private final class RemoteUpdateFixtureProtocol: URLProtocol {
    override class func canInit(with request: URLRequest) -> Bool {
        request.url?.host == "fixture.invalid"
    }

    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        guard let url = request.url,
              let handler = RemoteUpdateFixtureRegistry.shared.handler(for: url) else {
            client?.urlProtocol(self, didFailWithError: URLError(.badURL))
            return
        }
        let reply = handler(request)
        if let error = reply.error {
            client?.urlProtocol(self, didFailWithError: error)
            return
        }
        guard let response = HTTPURLResponse(url: url,
                                             statusCode: reply.status,
                                             httpVersion: "HTTP/1.1",
                                             headerFields: reply.headers) else {
            client?.urlProtocol(self, didFailWithError: URLError(.badServerResponse))
            return
        }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        if !reply.body.isEmpty { client?.urlProtocol(self, didLoad: reply.body) }
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}
}

// MARK: - Store tests

@MainActor
struct RemoteDshUpdateStoreTests {
    private func makeStore(stub: RemoteUpdateStub,
                           maxConcurrent: Int = 4,
                           initialDelay: TimeInterval = 1.5,
                           maxDelay: TimeInterval = 5,
                           sleep: @escaping @Sendable (TimeInterval) async -> Void = { _ in await Task.yield() },
                           now: @escaping @Sendable () -> Date = { Date() }) -> RemoteDshUpdateStore {
        RemoteDshUpdateStore(
            client: RemoteDshUpdateClient(
                getStatus: { target in await stub.get(target) },
                postUpdate: { target in await stub.post(target) }
            ),
            maxConcurrentRequests: maxConcurrent,
            pollInitialDelay: initialDelay,
            pollMaxDelay: maxDelay,
            sleep: sleep,
            now: now
        )
    }

    @Test func stateSemanticsDriveBadgeAndMenuActions() {
        let available = RemoteDshUpdateState.available(current: "0.3.0-rc.3", latest: "0.3.0-rc.4")
        #expect(available.showsUpdateDot)
        #expect(available.updateTarget == "0.3.0-rc.4")
        #expect(available.currentVersion == "0.3.0-rc.3")
        #expect(!available.isUpdating)

        let failedRetryable = RemoteDshUpdateState.failed(
            RemoteDshUpdateFailureInfo(message: "rollback failed", current: "0.3.0-rc.3", latest: "0.3.0-rc.4", updateAvailable: true)
        )
        #expect(failedRetryable.showsUpdateDot)
        #expect(failedRetryable.updateTarget == "0.3.0-rc.4")
        #expect(failedRetryable.failureInfo?.message == "rollback failed")
        #expect(failedRetryable.updatePhase == nil)

        let failedStale = RemoteDshUpdateState.failed(
            RemoteDshUpdateFailureInfo(message: "rollback failed", current: "0.3.0-rc.4", latest: "0.3.0-rc.4", updateAvailable: false)
        )
        #expect(!failedStale.showsUpdateDot)
        #expect(failedStale.updateTarget == nil)

        let preparing = RemoteDshUpdateState.updating(RemoteDshUpdateProgress(job: updateJob(.queued), current: "1", latest: "2", connectionInterrupted: false))
        #expect(!preparing.showsUpdateDot)
        #expect(preparing.isUpdating)
        #expect(preparing.updatePhase == .preparing)
        #expect(preparing.updateTarget == nil)

        let staging = RemoteDshUpdateState.updating(RemoteDshUpdateProgress(job: updateJob(.staging), current: "1", latest: "2", connectionInterrupted: false))
        #expect(staging.updatePhase == .staging)
        let switching = RemoteDshUpdateState.updating(RemoteDshUpdateProgress(job: updateJob(.switching), current: "1", latest: "2", connectionInterrupted: false))
        #expect(switching.updatePhase == .switching)
        let interruptedSwitching = RemoteDshUpdateState.updating(RemoteDshUpdateProgress(job: updateJob(.switching), current: "1", latest: "2", connectionInterrupted: true))
        #expect(interruptedSwitching.updatePhase == .switching)
        let interruptedStaging = RemoteDshUpdateState.updating(RemoteDshUpdateProgress(job: updateJob(.staging), current: "1", latest: "2", connectionInterrupted: true))
        #expect(interruptedStaging.updatePhase == .reconnecting)
        let locked = RemoteDshUpdateState.updating(RemoteDshUpdateProgress(job: nil, current: "1", latest: "2", connectionInterrupted: false))
        #expect(locked.updatePhase == .waitingForTask)

        #expect(!RemoteDshUpdateState.unknown.showsUpdateDot)
        #expect(!RemoteDshUpdateState.unsupported.showsUpdateDot)
        #expect(!RemoteDshUpdateState.upToDate(current: "2").showsUpdateDot)
        #expect(RemoteDshUpdateState.upToDate(current: "2").updateTarget == nil)
    }

    @Test func homeRefreshOnlyQueriesConnectionsWithUsableSavedTokens() async {
        let stub = RemoteUpdateStub(defaultStatus: .success(updateStatus()))
        let store = makeStore(stub: stub)
        let https = updateProfile("https")
        let httpAllowed = updateProfile("http-allowed", baseURL: "http://update.invalid/http-allowed", allowHTTP: true)
        let httpBlocked = updateProfile("http-blocked", baseURL: "http://update.invalid/http-blocked", allowHTTP: false)
        let noToken = updateProfile("no-token", token: nil)
        let profiles = [https, httpAllowed, httpBlocked, noToken]

        await store.homeAppeared(profiles: profiles)

        let calls = await stub.getCalls
        #expect(Set(calls) == Set(["https", "http-allowed"]))
        #expect(store.showsUpdateDot(for: "https"))
        #expect(store.showsUpdateDot(for: "http-allowed"))
        #expect(!store.showsUpdateDot(for: "http-blocked"))
        #expect(!store.showsUpdateDot(for: "no-token"))
        #expect(store.state(for: "http-blocked") == .unknown)
        #expect(store.state(for: "no-token") == .unknown)
        let checked = store.lastCheckedAt
        #expect(checked["https"] != nil)
        #expect(checked["no-token"] == nil)
    }

    @Test func responseStatesMapToExpectedBadges() async {
        let stub = RemoteUpdateStub(
            statuses: [
                "available": [.success(updateStatus(current: "1.0.0", latest: "1.1.0", updateAvailable: true))],
                "upToDate": [.success(updateStatus(current: "1.1.0", latest: "1.1.0", updateAvailable: false))],
                "unsupported": [.failure(.unsupported)],
                "notFound": [.failure(.notFound)],
                "html": [.failure(.invalidResponse)],
                "unauthorized": [.failure(.unauthorized)],
                "offline": [.failure(.timedOut)],
                "failedRetryable": [.success(updateStatus(current: "1.0.0", latest: "1.1.0", updateAvailable: true, job: updateJob(.failed, error: "rollback failed")))],
                "failedStale": [.success(updateStatus(current: "1.1.0", latest: "1.1.0", updateAvailable: false, job: updateJob(.failed, error: "rollback failed")))]
            ]
        )
        let store = makeStore(stub: stub)
        let ids = ["available", "upToDate", "unsupported", "notFound", "html", "unauthorized", "offline", "failedRetryable", "failedStale"]
        let profiles = ids.map { updateProfile($0) }
        await store.homeAppeared(profiles: profiles)

        #expect(store.state(for: "available") == .available(current: "1.0.0", latest: "1.1.0"))
        #expect(store.showsUpdateDot(for: "available"))
        #expect(store.state(for: "available").updateTarget == "1.1.0")

        #expect(store.state(for: "upToDate") == .upToDate(current: "1.1.0"))
        #expect(!store.showsUpdateDot(for: "upToDate"))

        for id in ["unsupported", "notFound", "html"] {
            #expect(store.state(for: id) == .unsupported)
            #expect(!store.showsUpdateDot(for: id))
        }
        for id in ["unauthorized", "offline"] {
            #expect(store.state(for: id) == .unknown)
            #expect(!store.showsUpdateDot(for: id))
        }

        #expect(store.showsUpdateDot(for: "failedRetryable"))
        #expect(store.state(for: "failedRetryable").updateTarget == "1.1.0")
        if case .failed(let failure) = store.state(for: "failedRetryable") {
            #expect(failure.message == "rollback failed")
            #expect(failure.current == "1.0.0")
            #expect(failure.updateAvailable)
        } else {
            Issue.record("failedRetryable did not map to failed")
        }

        #expect(!store.showsUpdateDot(for: "failedStale"))
        #expect(store.state(for: "failedStale").updateTarget == nil)
        if case .failed(let failure) = store.state(for: "failedStale") {
            #expect(failure.message == "rollback failed")
            #expect(!failure.updateAvailable)
        } else {
            Issue.record("failedStale did not map to failed")
        }
    }

    @Test func acceptedUpdatePollsWithBackoffThroughSwitchingAndTimeoutThenCompletes() async {
        let stub = RemoteUpdateStub(
            statuses: [
                "a": [
                    .success(updateStatus(current: "0.3.0-rc.3", latest: "0.3.0-rc.4", updateAvailable: true)),
                    .success(updateStatus(job: updateJob(.staging))),
                    .success(updateStatus(job: updateJob(.switching))),
                    .failure(.timedOut),
                    .success(updateStatus(current: "0.3.0-rc.4", latest: "0.3.0-rc.4", updateAvailable: true, job: updateJob(.completed)))
                ]
            ],
            posts: ["a": [.success(.accepted(job: updateJob(.queued)))]]
        )
        let recorder = SleepRecorder()
        let store = makeStore(stub: stub, sleep: { await recorder.sleep($0) })
        let profiles = [updateProfile("a")]

        await store.homeAppeared(profiles: profiles)
        #expect(store.state(for: "a") == .available(current: "0.3.0-rc.3", latest: "0.3.0-rc.4"))
        #expect(store.showsUpdateDot(for: "a"))

        await store.submitUpdate(for: "a")
        #expect(store.state(for: "a").isUpdating)
        #expect(store.state(for: "a").updatePhase == .preparing)
        #expect(!store.showsUpdateDot(for: "a"))
        #expect(store.notice(for: "a")?.kind == .started)
        #expect(store.notice(for: "a")?.version == "0.3.0-rc.4")
        #expect(store.notices.count == 1)

        await store.waitForPollingToStop()
        #expect(store.state(for: "a") == .upToDate(current: "0.3.0-rc.4"))
        #expect(!store.showsUpdateDot(for: "a"))
        #expect(store.state(for: "a").updateTarget == nil)
        #expect(store.completionNotice == RemoteDshUpdateCompletion(profileID: "a", version: "0.3.0-rc.4"))
        #expect(store.notice(for: "a")?.kind == .completed)
        #expect(store.notice(for: "a")?.version == "0.3.0-rc.4")

        let delays = await recorder.delays
        #expect(delays.count == 4)
        #expect(delays.first.map { $0 >= 1 && $0 <= 2 } == true)
        #expect(delays == [1.5, 2.25, 3.375, 5])
        let gets = await stub.getCalls
        let posts = await stub.postCalls
        #expect(gets == ["a", "a", "a", "a", "a"])
        #expect(posts == ["a"])

        store.dismissCompletionNotice()
        #expect(store.completionNotice == nil)
    }

    @Test func conflictAdoptsExistingJobWithoutAnotherPost() async {
        let stub = RemoteUpdateStub(
            statuses: [
                "a": [
                    .success(updateStatus()),
                    .success(updateStatus(current: "0.3.0-rc.4", latest: "0.3.0-rc.4", updateAvailable: false, job: updateJob(.completed, id: "server-job")))
                ]
            ],
            posts: ["a": [.success(.alreadyRunning(job: updateJob(.staging, id: "server-job"), error: "busy"))]]
        )
        let store = makeStore(stub: stub, sleep: { _ in await Task.yield() })
        let profiles = [updateProfile("a")]

        await store.homeAppeared(profiles: profiles)
        await store.submitUpdate(for: "a")
        guard case .updating(let progress) = store.state(for: "a") else {
            Issue.record("409 did not enter updating")
            return
        }
        #expect(progress.job?.id == "server-job")
        #expect(progress.job?.state == .staging)
        #expect(!store.showsUpdateDot(for: "a"))
        #expect(store.notice(for: "a")?.kind == .started)
        #expect(store.notice(for: "a")?.version == "0.3.0-rc.4")

        await store.waitForPollingToStop()
        #expect(store.state(for: "a") == .upToDate(current: "0.3.0-rc.4"))
        #expect(store.completionNotice?.version == "0.3.0-rc.4")
        let posts = await stub.postCalls
        #expect(posts == ["a"])
    }

    @Test func conflictWithoutReadableJobEntersUpdatingAndPolls() async {
        let realSleep: @Sendable (TimeInterval) async -> Void = { delay in
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
        }
        let stub = RemoteUpdateStub(
            statuses: ["a": [.success(updateStatus())]],
            posts: ["a": [.success(.alreadyRunning(job: nil, error: "dsh-install.lock is held"))]]
        )
        let store = makeStore(stub: stub, initialDelay: 60, maxDelay: 60, sleep: realSleep)
        let profiles = [updateProfile("a")]

        await store.homeAppeared(profiles: profiles)
        await store.submitUpdate(for: "a")
        #expect(store.state(for: "a").isUpdating)
        #expect(store.state(for: "a").updatePhase == .waitingForTask)
        #expect(store.state(for: "a").updatingProgress?.job == nil)
        #expect(!store.showsUpdateDot(for: "a"))
        #expect(store.notice(for: "a")?.kind == .started)
        #expect(store.notice(for: "a")?.version == "0.3.0-rc.4")
        let posts = await stub.postCalls
        #expect(posts == ["a"])

        store.appBecameInactive()
        #expect(store.state(for: "a").isUpdating)
    }

    @Test func upToDateResponseClearsBadgeWithoutPolling() async {
        let stub = RemoteUpdateStub(
            statuses: ["a": [.success(updateStatus())]],
            posts: ["a": [.success(.upToDate(current: "0.3.0-rc.3", latest: "0.3.0-rc.3"))]]
        )
        let store = makeStore(stub: stub)
        let profiles = [updateProfile("a")]

        await store.homeAppeared(profiles: profiles)
        await store.submitUpdate(for: "a")
        #expect(store.state(for: "a") == .upToDate(current: "0.3.0-rc.3"))
        #expect(!store.showsUpdateDot(for: "a"))
        #expect(store.state(for: "a").updateTarget == nil)
        #expect(store.notice(for: "a") == nil)
        await store.waitForPollingToStop()
        let gets = await stub.getCalls
        let posts = await stub.postCalls
        #expect(gets == ["a"])
        #expect(posts == ["a"])
    }

    @Test func postFailuresClassifySilentlyAndAllowRetry() async {
        let ids = ["auth", "notfound", "invalid", "timeout", "network", "http", "reject"]
        var posts: [String: [Result<RemoteDshUpdatePostOutcome, RemoteDshUpdateError>]] = [
            "auth": [.failure(.unauthorized)],
            "notfound": [.failure(.notFound)],
            "invalid": [.failure(.invalidResponse)],
            "timeout": [.failure(.timedOut)],
            "network": [.failure(.network)],
            "http": [.failure(.httpStatus(503))],
            "reject": [.failure(.httpStatus(400))]
        ]
        let stub = RemoteUpdateStub(posts: posts, defaultStatus: .success(updateStatus()))
        let store = makeStore(stub: stub)
        let profiles = ids.map { updateProfile($0) }
        await store.homeAppeared(profiles: profiles)
        for id in ids { #expect(store.showsUpdateDot(for: id)) }

        await store.submitUpdate(for: "auth")
        #expect(store.state(for: "auth") == .unknown)
        #expect(!store.showsUpdateDot(for: "auth"))
        #expect(store.notice(for: "auth") == nil)

        await store.submitUpdate(for: "notfound")
        #expect(store.state(for: "notfound") == .unsupported)
        #expect(store.notice(for: "notfound") == nil)
        await store.submitUpdate(for: "invalid")
        #expect(store.state(for: "invalid") == .unsupported)
        #expect(store.notice(for: "invalid") == nil)

        for id in ["timeout", "network", "http"] {
            await store.submitUpdate(for: id)
            // Timeout / transport loss / proxy 5xx are uncertain, not a proven failure.
            #expect(store.state(for: id).isUpdating)
            #expect(store.state(for: id).updatePhase == .confirming)
            #expect(!store.showsUpdateDot(for: id))
            #expect(store.notice(for: id) == nil)
        }
        await store.waitForPollingToStop()
        for id in ["timeout", "network", "http"] {
            // GET reconciliation reports no running task and the update still available.
            #expect(store.state(for: id) == .available(current: "0.3.0-rc.3", latest: "0.3.0-rc.4"))
            #expect(store.notice(for: id) == nil)
            #expect(store.showsUpdateDot(for: id))
        }

        // An explicit 4xx rejection is the only POST failure reported immediately.
        await store.submitUpdate(for: "reject")
        guard case .failed(let failure) = store.state(for: "reject") else {
            Issue.record("explicit HTTP rejection did not enter failed")
            return
        }
        #expect(failure.updateAvailable)
        #expect(store.notice(for: "reject")?.kind == .failed)
        #expect(store.notice(for: "reject")?.message == failure.message)
        #expect(store.notice(for: "reject")?.version == "0.3.0-rc.4")

        // A failed POST keeps the retry entry; a subsequent accepted POST resumes updating.
        posts["timeout"] = [.success(.accepted(job: updateJob(.queued)))]
        let retryStub = RemoteUpdateStub(posts: ["timeout": posts["timeout"]!], defaultStatus: .success(updateStatus()))
        let retryStore = makeStore(stub: retryStub)
        await retryStore.homeAppeared(profiles: [updateProfile("timeout")])
        await retryStore.submitUpdate(for: "timeout")
        #expect(retryStore.state(for: "timeout").isUpdating)
        #expect(!retryStore.showsUpdateDot(for: "timeout"))
        #expect(retryStore.notice(for: "timeout")?.kind == .started)
        retryStore.appBecameInactive()
    }

    @Test func completedJobDoesNotHideANewerAvailableUpdate() async {
        let stub = RemoteUpdateStub(
            statuses: [
                "a": [.success(updateStatus(current: "0.3.0-rc.4", latest: "0.3.0-rc.5",
                                           updateAvailable: true,
                                           job: updateJob(.completed, target: "0.3.0-rc.4")))]
            ]
        )
        let store = makeStore(stub: stub)
        await store.homeAppeared(profiles: [updateProfile("a")])

        #expect(store.state(for: "a") == .available(current: "0.3.0-rc.4", latest: "0.3.0-rc.5"))
        #expect(store.showsUpdateDot(for: "a"))
        #expect(store.state(for: "a").updateTarget == "0.3.0-rc.5")
        // It is an old terminal job, not a completion observed during this attempt.
        #expect(store.notice(for: "a") == nil)
    }

    @Test func uncertainPostReconcilesActiveJobAndThenReportsCompletion() async {
        let stub = RemoteUpdateStub(
            statuses: [
                "a": [
                    .success(updateStatus()),
                    .success(updateStatus(job: updateJob(.staging))),
                    .success(updateStatus(current: "0.3.0-rc.4", latest: "0.3.0-rc.4",
                                          updateAvailable: false,
                                          job: updateJob(.completed, target: "0.3.0-rc.4")))
                ]
            ],
            posts: ["a": [.failure(.timedOut)]]
        )
        let store = makeStore(stub: stub)
        let profiles = [updateProfile("a")]

        await store.homeAppeared(profiles: profiles)
        await store.submitUpdate(for: "a")
        #expect(store.state(for: "a").isUpdating)
        #expect(store.state(for: "a").updatePhase == .confirming)
        #expect(!store.showsUpdateDot(for: "a"))
        #expect(store.notice(for: "a") == nil)

        await store.waitForPollingToStop()
        #expect(store.state(for: "a") == .upToDate(current: "0.3.0-rc.4"))
        #expect(store.notice(for: "a")?.kind == .completed)
        #expect(store.notice(for: "a")?.version == "0.3.0-rc.4")
        #expect(await stub.postCalls == ["a"])
    }

    @Test func prePostInFlightGetCannotUndoAdoptedUpdatingState() async throws {
        let realSleep: @Sendable (TimeInterval) async -> Void = { delay in
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
        }
        let stub = RemoteUpdateStub(
            statuses: [
                "a": [
                    .success(updateStatus()),
                    .success(updateStatus()), // slow GET issued before the POST's outcome
                    .success(updateStatus(current: "0.3.0-rc.4", latest: "0.3.0-rc.4",
                                          updateAvailable: false,
                                          job: updateJob(.completed, target: "0.3.0-rc.4")))
                ]
            ],
            posts: ["a": [.success(.accepted(job: updateJob(.queued)))]],
            delayNanos: 200_000_000
        )
        let store = makeStore(stub: stub, initialDelay: 60, maxDelay: 60, sleep: realSleep)
        let profiles = [updateProfile("a")]
        await store.homeAppeared(profiles: profiles)
        #expect(store.state(for: "a") == .available(current: "0.3.0-rc.3", latest: "0.3.0-rc.4"))

        // Start a slow refresh while the state is available, then submit before it returns.
        let slowRefresh = Task { await store.refresh(profiles: profiles) }
        while (await stub.active) == 0 { await Task.yield() }
        await store.submitUpdate(for: "a")
        guard case .updating(let adopted) = store.state(for: "a") else {
            Issue.record("POST was not adopted while the old GET was in flight")
            return
        }
        #expect(adopted.job?.id == "job-1")

        // Let the stale GET finish. Its response still says "available" and has no job.
        await slowRefresh.value
        try await Task.sleep(for: .milliseconds(20))

        // The adopted job must still be followed, not replaced by the stale cache.
        guard case .updating(let kept) = store.state(for: "a") else {
            Issue.record("stale pre-POST GET clobbered the adopted updating state: \(store.state(for: "a"))")
            return
        }
        #expect(kept.job?.id == "job-1")
        #expect(!store.showsUpdateDot(for: "a"))
        store.appBecameInactive()
    }

    @Test func failedJobRetainsRetryableBadgeAndRetryAcceptedResumesTracking() async {
        let stub = RemoteUpdateStub(
            statuses: [
                "a": [
                    .success(updateStatus()),
                    .success(updateStatus(job: updateJob(.staging))),
                    .success(updateStatus(current: "0.3.0-rc.3", latest: "0.3.0-rc.4", updateAvailable: true, job: updateJob(.failed, error: "rollback failed")))
                ]
            ],
            posts: [
                "a": [
                    .success(.accepted(job: updateJob(.queued))),
                    .success(.accepted(job: updateJob(.queued, id: "job-2")))
                ]
            ]
        )
        let store = makeStore(stub: stub)
        let profiles = [updateProfile("a")]

        await store.homeAppeared(profiles: profiles)
        await store.submitUpdate(for: "a")
        await store.waitForPollingToStop()

        guard case .failed(let failure) = store.state(for: "a") else {
            Issue.record("failed job did not map to failed state")
            return
        }
        #expect(failure.message == "rollback failed")
        #expect(failure.current == "0.3.0-rc.3")
        #expect(failure.latest == "0.3.0-rc.4")
        #expect(failure.updateAvailable)
        #expect(store.showsUpdateDot(for: "a"))
        #expect(store.state(for: "a").updateTarget == "0.3.0-rc.4")
        #expect(store.completionNotice == nil)
        #expect(store.notice(for: "a")?.kind == .failed)
        #expect(store.notice(for: "a")?.message == "rollback failed")
        #expect(store.notice(for: "a")?.version == "0.3.0-rc.4")

        await store.submitUpdate(for: "a")
        #expect(store.state(for: "a").isUpdating)
        #expect(store.state(for: "a").updatingProgress?.job?.id == "job-2")
        #expect(!store.showsUpdateDot(for: "a"))
        #expect(store.notice(for: "a")?.kind == .started)
        store.appBecameInactive()
    }

    @Test func failedJobWithoutAvailableUpdateHidesBadgeAndRetry() async {
        let stub = RemoteUpdateStub(
            statuses: [
                "a": [.success(updateStatus(current: "0.3.0-rc.4", latest: "0.3.0-rc.4", updateAvailable: false, job: updateJob(.failed, error: "rollback failed")))]
            ]
        )
        let store = makeStore(stub: stub)
        await store.homeAppeared(profiles: [updateProfile("a")])
        #expect(!store.showsUpdateDot(for: "a"))
        #expect(store.state(for: "a").updateTarget == nil)
        #expect(store.state(for: "a").failureInfo?.message == "rollback failed")
        #expect(store.notice(for: "a")?.kind == .failed)
    }

    @Test func backgroundStopsPollingAndForegroundRechecksToCompletion() async {
        let realSleep: @Sendable (TimeInterval) async -> Void = { delay in
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
        }
        let stub = RemoteUpdateStub(
            statuses: ["a": [.success(updateStatus(job: updateJob(.staging)))]]
        )
        let store = makeStore(stub: stub, initialDelay: 60, maxDelay: 60, sleep: realSleep)
        let profiles = [updateProfile("a")]

        await store.homeAppeared(profiles: profiles)
        #expect(store.state(for: "a").isUpdating)
        #expect(store.state(for: "a").updatePhase == .staging)
        #expect(store.notice(for: "a")?.kind == .started)

        store.appBecameInactive()
        try? await Task.sleep(for: .milliseconds(50))
        let stoppedCalls = await stub.getCalls
        #expect(stoppedCalls == ["a"])
        #expect(store.state(for: "a").isUpdating)
        #expect(store.state(for: "a").updatePhase == .staging)
        #expect(store.notice(for: "a")?.kind == .started)

        await stub.setStatuses([
            .success(updateStatus(current: "0.3.0-rc.4", latest: "0.3.0-rc.4", updateAvailable: false, job: updateJob(.completed)))
        ], for: "a")
        await store.appBecameActive(profiles: profiles)
        #expect(store.state(for: "a") == .upToDate(current: "0.3.0-rc.4"))
        #expect(store.completionNotice == RemoteDshUpdateCompletion(profileID: "a", version: "0.3.0-rc.4"))
        #expect(!store.showsUpdateDot(for: "a"))
        #expect(store.notice(for: "a")?.kind == .completed)
        let resumedCalls = await stub.getCalls
        #expect(resumedCalls == ["a", "a"])
        await store.waitForPollingToStop()
    }

    @Test func concurrentRefreshIsLimitedAndOneFailureDoesNotAffectOthers() async {
        let slowFailure: Result<RemoteDshUpdateStatus, RemoteDshUpdateError> = .failure(.timedOut)
        let stub = RemoteUpdateStub(
            statuses: ["p3": [slowFailure]],
            defaultStatus: .success(updateStatus()),
            delayNanos: 25_000_000
        )
        let store = makeStore(stub: stub, maxConcurrent: 4)
        let profiles = (0..<10).map { updateProfile("p\($0)") }

        await store.homeAppeared(profiles: profiles)

        let maxActive = await stub.maxActive
        let calls = await stub.getCalls
        #expect(maxActive <= 4)
        #expect(maxActive >= 2)
        #expect(calls.count == 10)
        #expect(store.state(for: "p3") == .unknown)
        #expect(!store.showsUpdateDot(for: "p3"))
        for index in 0..<10 where index != 3 {
            #expect(store.state(for: "p\(index)") == .available(current: "0.3.0-rc.3", latest: "0.3.0-rc.4"))
            #expect(store.showsUpdateDot(for: "p\(index)"))
        }
        #expect(store.lastCheckedAt.count == 10)
    }

    @Test func concurrentRefreshTriggersForSameProfileAreDeduplicated() async {
        let stub = RemoteUpdateStub(defaultStatus: .success(updateStatus()), delayNanos: 80_000_000)
        let store = makeStore(stub: stub)
        let profiles = [updateProfile("a")]

        let first = Task { await store.homeAppeared(profiles: profiles) }
        var waited = 0
        while waited < 100 {
            let count = await stub.getCalls.count
            if count >= 1 { break }
            try? await Task.sleep(for: .milliseconds(5))
            waited += 1
        }
        #expect(await stub.getCalls.count == 1)
        await store.homeAppeared(profiles: profiles)
        await first.value
        #expect(await stub.getCalls.count == 1)
        #expect(store.showsUpdateDot(for: "a"))
    }

    @Test func reconcileClearsDeletedAddressChangedAndTokenChangedStates() async {
        let stub = RemoteUpdateStub(defaultStatus: .success(updateStatus()))
        let store = makeStore(stub: stub)
        let a = updateProfile("a", token: "token-a")
        let b = updateProfile("b", token: "token-b")

        await store.homeAppeared(profiles: [a, b])
        #expect(store.showsUpdateDot(for: "a"))
        #expect(store.showsUpdateDot(for: "b"))

        var movedA = a
        movedA.baseUrl = "https://update.invalid/a-moved"
        let changed = store.reconcile(profiles: [movedA])
        #expect(changed == Set(["a", "b"]))
        #expect(store.state(for: "a") == .unknown)
        #expect(store.state(for: "b") == .unknown)
        #expect(!store.showsUpdateDot(for: "a"))
        #expect(!store.showsUpdateDot(for: "b"))

        await store.refresh(profiles: [movedA], only: ["a"])
        #expect(store.showsUpdateDot(for: "a"))
        let targetsAfterMove = await stub.lastTargets
        #expect(targetsAfterMove["a-moved"]?.baseURL.lastPathComponent == "a-moved")

        var rotatedA = movedA
        rotatedA.token = "token-new"
        let tokenChanged = store.reconcile(profiles: [rotatedA])
        #expect(tokenChanged == Set(["a"]))
        #expect(store.state(for: "a") == .unknown)
        await store.refresh(profiles: [rotatedA], only: ["a"])
        let targetsAfterRotation = await stub.lastTargets
        #expect(targetsAfterRotation["a-moved"]?.token == "token-new")
        #expect(store.showsUpdateDot(for: "a"))

        var cleared = rotatedA
        cleared.token = nil
        let clearedChanged = store.reconcile(profiles: [cleared])
        #expect(clearedChanged == Set(["a"]))
        #expect(store.state(for: "a") == .unknown)
        #expect(!store.showsUpdateDot(for: "a"))
        let callsBefore = await stub.getCalls
        await store.refresh(profiles: [cleared])
        let callsAfter = await stub.getCalls
        #expect(callsAfter == callsBefore)
    }

    @Test func startedNoticeSurvivesHomeReturnAndForegroundRefreshWithoutDuplicates() async {
        let realSleep: @Sendable (TimeInterval) async -> Void = { delay in
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
        }
        let stub = RemoteUpdateStub(
            statuses: [
                "a": [
                    .success(updateStatus()),
                    .success(updateStatus(job: updateJob(.staging))),
                    .success(updateStatus(current: "0.3.0-rc.4",
                                          latest: "0.3.0-rc.4",
                                          updateAvailable: false,
                                          job: updateJob(.completed)))
                ]
            ],
            posts: ["a": [.success(.accepted(job: updateJob(.queued)))]]
        )
        let store = makeStore(stub: stub, initialDelay: 60, maxDelay: 60, sleep: realSleep)
        let profiles = [updateProfile("a")]

        await store.homeAppeared(profiles: profiles)
        await store.submitUpdate(for: "a")
        let startedNotice = store.notice(for: "a")
        #expect(startedNotice?.kind == .started)
        #expect(startedNotice?.version == "0.3.0-rc.4")
        #expect(startedNotice?.current == "0.3.0-rc.3")
        #expect(store.orderedNotices.map(\.profileID) == ["a"])

        // Returning to the home list and reading the same active job must keep the existing
        // reminder (same creation time), not enqueue another one.
        await store.homeAppeared(profiles: profiles)
        #expect(store.state(for: "a").updatePhase == .staging)
        #expect(store.notice(for: "a") == startedNotice)
        #expect(store.notices.count == 1)

        await store.appBecameActive(profiles: profiles)
        #expect(store.state(for: "a") == .upToDate(current: "0.3.0-rc.4"))
        let completedNotice = store.notice(for: "a")
        #expect(completedNotice?.kind == .completed)
        #expect(completedNotice?.version == "0.3.0-rc.4")
        #expect(store.notices.count == 1)
        #expect(store.completionNotice == RemoteDshUpdateCompletion(profileID: "a", version: "0.3.0-rc.4"))
        await store.waitForPollingToStop()
    }

    @Test func dismissedStartedReminderKeepsProgressAndStillShowsCompletion() async {
        let realSleep: @Sendable (TimeInterval) async -> Void = { delay in
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
        }
        let stub = RemoteUpdateStub(
            statuses: [
                "a": [
                    .success(updateStatus()),
                    .success(updateStatus(job: updateJob(.staging))),
                    .success(updateStatus(current: "0.3.0-rc.4",
                                          latest: "0.3.0-rc.4",
                                          updateAvailable: false,
                                          job: updateJob(.completed)))
                ]
            ]
        )
        let store = makeStore(stub: stub, initialDelay: 60, maxDelay: 60, sleep: realSleep)
        let profiles = [updateProfile("a")]

        await store.homeAppeared(profiles: profiles)
        await store.appBecameActive(profiles: profiles)
        #expect(store.state(for: "a").updatePhase == .staging)
        #expect(store.notice(for: "a")?.kind == .started)

        store.dismissNotice(for: "a")
        #expect(store.notice(for: "a") == nil)
        #expect(store.state(for: "a").isUpdating)

        await store.appBecameActive(profiles: profiles)
        #expect(store.state(for: "a") == .upToDate(current: "0.3.0-rc.4"))
        #expect(store.notice(for: "a")?.kind == .completed)
        #expect(store.completionNotice?.version == "0.3.0-rc.4")
        await store.waitForPollingToStop()
    }

    @Test func dismissedCompletedAndFailedRemindersAreNotRecreatedByForegroundRefresh() async {
        let realSleep: @Sendable (TimeInterval) async -> Void = { delay in
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
        }
        let completedStub = RemoteUpdateStub(
            statuses: [
                "a": [
                    .success(updateStatus()),
                    .success(updateStatus(job: updateJob(.staging))),
                    .success(updateStatus(current: "0.3.0-rc.4",
                                          latest: "0.3.0-rc.4",
                                          updateAvailable: false,
                                          job: updateJob(.completed)))
                ]
            ]
        )
        let completedStore = makeStore(stub: completedStub, initialDelay: 60, maxDelay: 60, sleep: realSleep)
        let profiles = [updateProfile("a")]
        await completedStore.homeAppeared(profiles: profiles)
        await completedStore.appBecameActive(profiles: profiles)
        await completedStore.appBecameActive(profiles: profiles)
        #expect(completedStore.notice(for: "a")?.kind == .completed)
        completedStore.dismissNotice(for: "a")
        #expect(completedStore.notices.isEmpty)
        #expect(completedStore.completionNotice == nil)
        await completedStore.appBecameActive(profiles: profiles)
        #expect(completedStore.notices.isEmpty)
        #expect(completedStore.completionNotice == nil)

        let failedStub = RemoteUpdateStub(
            statuses: [
                "b": [
                    .success(updateStatus()),
                    .success(updateStatus(job: updateJob(.staging))),
                    .success(updateStatus(job: updateJob(.failed, error: "rollback failed")))
                ]
            ]
        )
        let failedProfiles = [updateProfile("b")]
        let failedStore = makeStore(stub: failedStub, initialDelay: 60, maxDelay: 60, sleep: realSleep)
        await failedStore.homeAppeared(profiles: failedProfiles)
        await failedStore.appBecameActive(profiles: failedProfiles)
        await failedStore.appBecameActive(profiles: failedProfiles)
        #expect(failedStore.notice(for: "b")?.kind == .failed)
        #expect(failedStore.notice(for: "b")?.message == "rollback failed")
        failedStore.dismissNotice(for: "b")
        #expect(failedStore.notice(for: "b") == nil)

        await failedStore.appBecameActive(profiles: failedProfiles)
        #expect(failedStore.state(for: "b").failureInfo?.message == "rollback failed")
        #expect(failedStore.showsUpdateDot(for: "b"))
        #expect(failedStore.notice(for: "b") == nil)
    }

    @Test func noticesArePerProfileAndDismissOnlySelectedConnection() async {
        let realSleep: @Sendable (TimeInterval) async -> Void = { delay in
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
        }
        let stub = RemoteUpdateStub(
            posts: [
                "a": [.success(.accepted(job: updateJob(.queued)))],
                "b": [.success(.accepted(job: updateJob(.queued)))]
            ],
            defaultStatus: .success(updateStatus())
        )
        let store = makeStore(stub: stub, initialDelay: 60, maxDelay: 60, sleep: realSleep)
        let profiles = [updateProfile("a"), updateProfile("b")]
        await store.homeAppeared(profiles: profiles)

        await store.submitUpdate(for: "a")
        await store.submitUpdate(for: "b")
        #expect(store.notice(for: "a")?.kind == .started)
        #expect(store.notice(for: "b")?.kind == .started)
        #expect(Set(store.orderedNotices.map(\.profileID)) == Set(["a", "b"]))

        store.dismissNotice(for: "a")
        #expect(store.notice(for: "a") == nil)
        #expect(store.notice(for: "b")?.kind == .started)
        #expect(store.notices.count == 1)
        store.appBecameInactive()
    }
}
