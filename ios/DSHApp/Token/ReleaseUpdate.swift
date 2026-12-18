import Foundation

struct ReleaseUpdate: Equatable {
    let tag: String
    let page: URL

    static func isNewer(_ candidate: String, than current: String) -> Bool {
        func components(_ text: String) -> [Int]? {
            let raw = text.hasPrefix("v") ? String(text.dropFirst()) : text
            let pieces = raw.split(separator: ".", omittingEmptySubsequences: false)
            guard pieces.count == 3 else { return nil }
            let values = pieces.compactMap { Int($0) }
            return values.count == 3 && values.allSatisfy({ $0 >= 0 }) ? values : nil
        }
        guard let next = components(candidate), let old = components(current) else { return false }
        return old.lexicographicallyPrecedes(next)
    }

    static func parse(_ data: Data) throws -> ReleaseUpdate {
        struct Response: Decodable { let tag_name: String; let html_url: URL; let draft: Bool; let prerelease: Bool }
        let response = try JSONDecoder().decode(Response.self, from: data)
        guard !response.draft, !response.prerelease,
              TokenURL.origin(response.html_url.absoluteString) == "https://github.com:443",
              response.html_url.user == nil, response.html_url.password == nil,
              response.html_url.path.hasPrefix("/BBBOND/DSH-Connect/releases/tag/"),
              response.tag_name.count <= 80 else { throw URLError(.badServerResponse) }
        return ReleaseUpdate(tag: response.tag_name, page: response.html_url)
    }

    static func validateOfficialURL(_ url: URL, channel: OfficialReleaseChannel) -> Bool {
        guard url.scheme?.lowercased() == "https",
              url.host?.lowercased() == channel.host,
              url.user == nil, url.password == nil,
              url.port == nil || url.port == 443,
              url.fragment == nil,
              !url.path.isEmpty, url.path != "/" else { return false }
        return true
    }

    /// 按当前安装版本与构建渠道决定更新动作；源码版只给发布说明与重新签名指引。
    static func action(current: String, release: ReleaseUpdate, distribution: ReleaseDistribution) -> ReleaseUpdateAction {
        guard isNewer(release.tag, than: current) else { return .upToDate }
        switch distribution {
        case .source:
            return .sourceInstructions(tag: release.tag, page: release.page)
        case .appStore(let url):
            if let url, validateOfficialURL(url, channel: .appStore) {
                return .openChannel(channel: .appStore, url: url)
            }
            return .channelUnavailable(channel: .appStore)
        case .testFlight(let url):
            if let url, validateOfficialURL(url, channel: .testFlight) {
                return .openChannel(channel: .testFlight, url: url)
            }
            return .channelUnavailable(channel: .testFlight)
        case .unavailable:
            return .channelUnavailable(channel: nil)
        }
    }

    static func latest(configuration: URLSessionConfiguration? = nil) async throws -> ReleaseUpdate {
        let config = configuration ?? URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil; config.urlCredentialStorage = nil
        config.httpShouldSetCookies = false; config.urlCache = nil
        let session = URLSession(configuration: config, delegate: ReleaseDelegate(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: URL(string: "https://api.github.com/repos/BBBOND/DSH-Connect/releases/latest")!)
        request.timeoutInterval = 10
        request.setValue("DSH-Connect-iOS", forHTTPHeaderField: "User-Agent")
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        let (bytes, response) = try await session.bytes(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        var data = Data()
        for try await byte in bytes {
            guard data.count < 524_288 else { throw URLError(.dataLengthExceedsMaximum) }
            data.append(byte)
        }
        return try parse(data)
    }
}


enum OfficialReleaseChannel: Equatable {
    case appStore
    case testFlight

    var host: String {
        switch self {
        case .appStore: return "apps.apple.com"
        case .testFlight: return "testflight.apple.com"
        }
    }

    var displayName: String {
        switch self {
        case .appStore: return "App Store"
        case .testFlight: return "TestFlight"
        }
    }
}

/// 构建固定的发行渠道配置（来自 Info.plist `DSHUpdateChannel` / `DSHUpdateChannelURL`）。
enum ReleaseDistribution: Equatable {
    case source
    case appStore(URL?)
    case testFlight(URL?)
    case unavailable

    static func current(info: [String: Any] = Bundle.main.infoDictionary ?? [:]) -> ReleaseDistribution {
        let raw = (info["DSHUpdateChannel"] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased() ?? ""
        if raw.isEmpty || raw == "source" { return .source }
        let urlText = (info["DSHUpdateChannelURL"] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let candidate = URL(string: urlText)
        switch raw {
        case "appstore", "app-store", "app_store":
            let url = candidate.flatMap { ReleaseUpdate.validateOfficialURL($0, channel: .appStore) ? $0 : nil }
            return .appStore(url)
        case "testflight", "test-flight", "test_flight":
            let url = candidate.flatMap { ReleaseUpdate.validateOfficialURL($0, channel: .testFlight) ? $0 : nil }
            return .testFlight(url)
        default:
            return .unavailable
        }
    }
}

enum ReleaseUpdateAction: Equatable {
    case upToDate
    case sourceInstructions(tag: String, page: URL)
    case openChannel(channel: OfficialReleaseChannel, url: URL)
    case channelUnavailable(channel: OfficialReleaseChannel?)
}

private final class ReleaseDelegate: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        let safe = request.url.map { TokenURL.origin($0.absoluteString) == "https://api.github.com:443" } ?? false
        completionHandler(safe ? request : nil)
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        completionHandler(challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust
                          ? .performDefaultHandling : .cancelAuthenticationChallenge, nil)
    }
}
