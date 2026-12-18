import Foundation

/// Errors from the native remote-DSH-update endpoint, intentionally free of URLs and credentials.
enum RemoteDshUpdateError: Error, Equatable, Sendable {
    /// HTTP 401: the saved device token is no longer accepted.
    case unauthorized
    /// HTTP 404: an older gateway (or a plain DSH Web host) has no update endpoint.
    case notFound
    /// The response was HTML, malformed JSON, or not protocol 1.
    case invalidResponse
    /// A protocol-1 JSON response explicitly reported `supported: false`.
    case unsupported
    /// The request did not finish within the short update timeout.
    case timedOut
    /// Transport failure (offline, TLS, connection reset, DNS, ...).
    case network
    /// Any other HTTP status (for example a reverse proxy error).
    case httpStatus(Int)
    /// The saved base URL cannot be turned into an update endpoint.
    case invalidBaseURL
}

/// The subset of a gateway update job state the client understands. Unknown future states
/// keep the job active instead of being misreported as a terminal state.
enum RemoteDshUpdateJobState: Equatable, Sendable, Decodable {
    case queued
    case staging
    case switching
    case completed
    case failed
    case unknown(String)

    init(rawValue: String) {
        switch rawValue.lowercased() {
        case "queued": self = .queued
        case "staging": self = .staging
        case "switching": self = .switching
        case "completed": self = .completed
        case "failed": self = .failed
        default: self = .unknown(rawValue)
        }
    }

    init(from decoder: Decoder) throws {
        let raw = try decoder.singleValueContainer().decode(String.self)
        self.init(rawValue: raw)
    }

    var rawValue: String {
        switch self {
        case .queued: "queued"
        case .staging: "staging"
        case .switching: "switching"
        case .completed: "completed"
        case .failed: "failed"
        case .unknown(let raw): raw
        }
    }

    var isActive: Bool {
        switch self {
        case .queued, .staging, .switching, .unknown: true
        case .completed, .failed: false
        }
    }
}

/// Fields from the gateway task object. Optional fields tolerate the gateway writing partial
/// progress snapshots; the client only needs id/state/target to follow a job.
struct RemoteDshUpdateJob: Equatable, Sendable, Decodable {
    let id: String
    let state: RemoteDshUpdateJobState
    let target: String
    let previous: String?
    let updated: Bool?
    let restarted: Bool?
    let error: String?
    let startedAt: Double?
    let finishedAt: Double?

    init(id: String,
         state: RemoteDshUpdateJobState,
         target: String,
         previous: String? = nil,
         updated: Bool? = nil,
         restarted: Bool? = nil,
         error: String? = nil,
         startedAt: Double? = nil,
         finishedAt: Double? = nil) {
        self.id = id
        self.state = state
        self.target = target
        self.previous = previous
        self.updated = updated
        self.restarted = restarted
        self.error = error
        self.startedAt = startedAt
        self.finishedAt = finishedAt
    }

    private enum CodingKeys: String, CodingKey {
        case id, state, target, previous, updated, restarted, error, startedAt, finishedAt
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        guard !id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw RemoteDshUpdateError.invalidResponse
        }
        state = try container.decode(RemoteDshUpdateJobState.self, forKey: .state)
        target = try container.decodeIfPresent(String.self, forKey: .target) ?? ""
        previous = try container.decodeIfPresent(String.self, forKey: .previous)
        updated = try container.decodeIfPresent(Bool.self, forKey: .updated)
        restarted = try container.decodeIfPresent(Bool.self, forKey: .restarted)
        error = try container.decodeIfPresent(String.self, forKey: .error)
        startedAt = try container.decodeIfPresent(Double.self, forKey: .startedAt)
        finishedAt = try container.decodeIfPresent(Double.self, forKey: .finishedAt)
    }
}

/// Parsed `GET /__dshctl/v1/dsh/update` response. `protocol` is a Swift keyword, hence the
/// `protocolVersion` property with a custom coding key.
struct RemoteDshUpdateStatus: Equatable, Sendable, Decodable {
    let protocolVersion: Int
    let supported: Bool
    let current: String
    let channel: String
    let latest: String?
    let updateAvailable: Bool
    let checkedAt: Double?
    let job: RemoteDshUpdateJob?
    let reason: String?

    init(protocolVersion: Int = 1,
         supported: Bool = true,
         current: String,
         channel: String,
         latest: String?,
         updateAvailable: Bool,
         checkedAt: Double? = nil,
         job: RemoteDshUpdateJob? = nil,
         reason: String? = nil) {
        self.protocolVersion = protocolVersion
        self.supported = supported
        self.current = current
        self.channel = channel
        self.latest = latest
        self.updateAvailable = updateAvailable
        self.checkedAt = checkedAt
        self.job = job
        self.reason = reason
    }

    private enum CodingKeys: String, CodingKey {
        case protocolVersion = "protocol"
        case supported, current, channel, latest, updateAvailable, checkedAt, job, reason
    }
}

/// Outcome of a POST to the gateway update endpoint.
enum RemoteDshUpdatePostOutcome: Equatable, Sendable {
    /// HTTP 202 (or another accepted response) with the task to follow.
    case accepted(job: RemoteDshUpdateJob)
    /// HTTP 409: another task or the install lock is already held. Adopt the job when present
    /// and keep polling; a nil job still means the client must not send another POST.
    case alreadyRunning(job: RemoteDshUpdateJob?, error: String?)
    /// HTTP 200 `accepted:false`, `reason:"up_to_date"`.
    case upToDate(current: String?, latest: String?)
}

/// A profile's in-memory request target. The token is used only to construct the Authorization
/// header; it is never part of a URL or error value.
struct RemoteDshUpdateTarget: Equatable, Sendable {
    let baseURL: URL
    let token: String

    init(baseURL: URL, token: String) {
        self.baseURL = baseURL
        self.token = token
    }

    /// Returns nil for connections that must not be queried: no saved pairing token, an HTTP
    /// origin that has not been explicitly allowed for this profile, or a malformed URL.
    init?(profile: ConnectionProfile) {
        guard let token = profile.token, !token.isEmpty,
              token.rangeOfCharacter(from: .newlines) == nil,
              ConnectionPolicy.allows(profile.baseUrl, allowHTTP: profile.allowsHTTP),
              let url = URL(string: profile.baseUrl), url.scheme != nil else { return nil }
        self.init(baseURL: url, token: token)
    }

    var endpointURL: URL? { RemoteDshUpdateEndpoint.url(for: baseURL) }
}

enum RemoteDshUpdateEndpoint {
    static let pathSuffix = "__dshctl/v1/dsh/update"

    /// Appends the fixed control path under the profile's base path, whether or not the saved
    /// base URL has a trailing slash, without duplicating slashes or moving credentials in URLs.
    static func url(for baseURL: URL) -> URL? {
        guard var components = URLComponents(url: baseURL, resolvingAgainstBaseURL: false),
              let scheme = components.scheme?.lowercased(), ["http", "https"].contains(scheme),
              let host = components.host, !host.isEmpty else { return nil }
        guard components.user == nil, components.password == nil else { return nil }
        components.query = nil
        components.fragment = nil
        var path = components.percentEncodedPath
        if path.isEmpty { path = "/" }
        while path.hasSuffix("/") { path.removeLast() }
        components.percentEncodedPath = path + "/" + pathSuffix
        return components.url
    }
}

enum RemoteDshUpdateMethod: String, Sendable {
    case get = "GET"
    case post = "POST"
}

enum RemoteDshUpdateAPI {
    static let timeout: TimeInterval = 5
    static let maxResponseBytes = 512 * 1024

    /// Builds a same-origin request with a 5 second timeout, Bearer-only authentication and no
    /// cookies. The token never enters the URL.
    static func makeRequest(target: RemoteDshUpdateTarget, method: RemoteDshUpdateMethod) -> URLRequest? {
        guard let url = target.endpointURL else { return nil }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalAndRemoteCacheData, timeoutInterval: timeout)
        request.httpMethod = method.rawValue
        request.setValue("Bearer \(target.token)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue("DSH-Connect-iOS", forHTTPHeaderField: "User-Agent")
        request.setValue("no-store", forHTTPHeaderField: "Cache-Control")
        if method == .post {
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = Data("{}".utf8)
        }
        return request
    }

    static func fetchStatus(target: RemoteDshUpdateTarget,
                            configuration: URLSessionConfiguration? = nil) async -> Result<RemoteDshUpdateStatus, RemoteDshUpdateError> {
        guard let request = makeRequest(target: target, method: .get) else {
            return .failure(.invalidBaseURL)
        }
        let response: Result<(Int, Data), RemoteDshUpdateError>
        response = await perform(request: request, bodyStatusCodes: [200], configuration: configuration)
        switch response {
        case .failure(let error):
            return .failure(error)
        case .success(let (statusCode, data)):
            switch statusCode {
            case 200:
                guard let status = try? JSONDecoder().decode(RemoteDshUpdateStatus.self, from: data) else {
                    return .failure(.invalidResponse)
                }
                guard status.protocolVersion == 1 else { return .failure(.invalidResponse) }
                guard status.supported else { return .failure(.unsupported) }
                if status.updateAvailable, (status.latest?.isEmpty ?? true) {
                    return .failure(.invalidResponse)
                }
                return .success(status)
            case 401:
                return .failure(.unauthorized)
            case 404:
                return .failure(.notFound)
            default:
                return .failure(.httpStatus(statusCode))
            }
        }
    }

    static func startUpdate(target: RemoteDshUpdateTarget,
                            configuration: URLSessionConfiguration? = nil) async -> Result<RemoteDshUpdatePostOutcome, RemoteDshUpdateError> {
        guard let request = makeRequest(target: target, method: .post) else {
            return .failure(.invalidBaseURL)
        }
        let response = await perform(request: request, bodyStatusCodes: [200, 202, 400, 409], configuration: configuration)
        switch response {
        case .failure(let error):
            return .failure(error)
        case .success(let (statusCode, data)):
            switch statusCode {
            case 200, 202, 409:
                guard let payload = try? JSONDecoder().decode(RemoteDshUpdatePostResponse.self, from: data) else {
                    return .failure(.invalidResponse)
                }
                if statusCode == 409, payload.accepted == false {
                    return .success(.alreadyRunning(job: payload.job, error: payload.error))
                }
                if statusCode != 409, payload.accepted == true, let job = payload.job, job.state.isActive {
                    return .success(.accepted(job: job))
                }
                guard statusCode == 200, payload.accepted == false, payload.reason == "up_to_date", payload.job == nil else {
                    return .failure(.invalidResponse)
                }
                return .success(.upToDate(current: payload.current, latest: payload.latest))
            case 400:
                let payload = try? JSONDecoder().decode(RemoteDshUpdatePostResponse.self, from: data)
                return .failure(payload?.reason == "unsupported" ? .unsupported : .httpStatus(400))
            case 401:
                return .failure(.unauthorized)
            case 404:
                return .failure(.notFound)
            default:
                return .failure(.httpStatus(statusCode))
            }
        }
    }

    private static func perform(request: URLRequest,
                                bodyStatusCodes: Set<Int>,
                                configuration: URLSessionConfiguration?) async -> Result<(Int, Data), RemoteDshUpdateError> {
        let config = configuration ?? URLSessionConfiguration.ephemeral
        config.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.httpCookieAcceptPolicy = .never
        config.httpShouldSetCookies = false
        config.urlCredentialStorage = nil
        config.timeoutIntervalForRequest = timeout
        config.timeoutIntervalForResource = timeout

        let delegate = RemoteDshUpdateSessionDelegate()
        let session = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)
        defer { session.invalidateAndCancel() }

        do {
            let (bytes, response) = try await session.bytes(for: request)
            guard let http = response as? HTTPURLResponse else { return .failure(.invalidResponse) }
            guard bodyStatusCodes.contains(http.statusCode) else {
                return .success((http.statusCode, Data()))
            }
            var data = Data()
            for try await byte in bytes {
                guard data.count < maxResponseBytes else { return .failure(.invalidResponse) }
                data.append(byte)
            }
            return .success((http.statusCode, data))
        } catch {
            return .failure(map(error))
        }
    }

    private static func map(_ error: Error) -> RemoteDshUpdateError {
        if let updateError = error as? RemoteDshUpdateError { return updateError }
        if let urlError = error as? URLError {
            return urlError.code == .timedOut ? .timedOut : .network
        }
        return .network
    }
}

/// The wire shapes accepted by POST. Field presence varies by status code, so all fields are
/// optional here and the caller validates combinations.
private struct RemoteDshUpdatePostResponse: Decodable {
    let accepted: Bool?
    let job: RemoteDshUpdateJob?
    let reason: String?
    let error: String?
    let current: String?
    let latest: String?
}

private final class RemoteDshUpdateSessionDelegate: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        // A redirect could replay the Bearer or change POST into GET.
        completionHandler(nil)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        completionHandler(challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust
                          ? .performDefaultHandling : .cancelAuthenticationChallenge, nil)
    }
}

/// Injectable client used by the status store; `.live` delegates to URLSession.
struct RemoteDshUpdateClient: Sendable {
    let getStatus: @Sendable (RemoteDshUpdateTarget) async -> Result<RemoteDshUpdateStatus, RemoteDshUpdateError>
    let postUpdate: @Sendable (RemoteDshUpdateTarget) async -> Result<RemoteDshUpdatePostOutcome, RemoteDshUpdateError>

    init(getStatus: @escaping @Sendable (RemoteDshUpdateTarget) async -> Result<RemoteDshUpdateStatus, RemoteDshUpdateError>,
         postUpdate: @escaping @Sendable (RemoteDshUpdateTarget) async -> Result<RemoteDshUpdatePostOutcome, RemoteDshUpdateError>) {
        self.getStatus = getStatus
        self.postUpdate = postUpdate
    }

    static let live = RemoteDshUpdateClient(
        getStatus: { target in await RemoteDshUpdateAPI.fetchStatus(target: target) },
        postUpdate: { target in await RemoteDshUpdateAPI.startUpdate(target: target) }
    )
}
