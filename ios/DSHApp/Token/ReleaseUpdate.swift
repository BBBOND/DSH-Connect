import Foundation

struct ReleaseUpdate: Equatable {
    let tag: String
    let page: URL

    /// 比较发布 tag 与当前安装版本。营销版本为主；当 tag 带 `+构建号`
    /// （例如 `v0.6.19+27`）且当前 `CFBundleVersion` 已知时，同营销版本再比较构建号。
    static func isNewer(_ candidate: String, than current: String, currentBuild: Int? = nil) -> Bool {
        func components(_ text: String) -> (core: [Int], build: Int?)? {
            let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
            let raw = trimmed.hasPrefix("v") ? String(trimmed.dropFirst()) : trimmed
            let parts = raw.split(separator: "+", maxSplits: 1, omittingEmptySubsequences: false)
            let coreText = String(parts[0])
            var build: Int? = nil
            if parts.count == 2 {
                let buildText = String(parts[1])
                guard !buildText.isEmpty, buildText.allSatisfy({ $0.isNumber }), let value = Int(buildText) else { return nil }
                build = value
            }
            let pieces = coreText.split(separator: ".", omittingEmptySubsequences: false)
            guard pieces.count == 3 else { return nil }
            let values = pieces.compactMap { Int($0) }
            guard values.count == 3 && values.allSatisfy({ $0 >= 0 }) else { return nil }
            return (values, build)
        }
        guard let next = components(candidate), let old = components(current) else { return false }
        if old.core != next.core { return old.core.lexicographicallyPrecedes(next.core) }
        guard let candidateBuild = next.build, let installedBuild = currentBuild else { return false }
        return candidateBuild > installedBuild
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

    /// 按当前安装版本、构建号与构建渠道决定更新动作；源码版只给发布说明与重新签名指引。
    static func action(
        current: String,
        release: ReleaseUpdate,
        distribution: ReleaseDistribution,
        currentBuild: Int? = nil
    ) -> ReleaseUpdateAction {
        guard isNewer(release.tag, than: current, currentBuild: currentBuild) else { return .upToDate }
        switch distribution {
        case .source:
            return .sourceInstructions(tag: release.tag, page: release.page)
        case .appStore(let url, let receiptPresent):
            if !receiptPresent { return .channelUnavailable(channel: .appStore, reason: .missingStoreReceipt) }
            if let url, validateOfficialURL(url, channel: .appStore) {
                return .openChannel(channel: .appStore, url: url)
            }
            return .channelUnavailable(channel: .appStore, reason: .invalidURL)
        case .testFlight(let url, let receiptPresent):
            if !receiptPresent { return .channelUnavailable(channel: .testFlight, reason: .missingStoreReceipt) }
            if let url, validateOfficialURL(url, channel: .testFlight) {
                return .openChannel(channel: .testFlight, url: url)
            }
            return .channelUnavailable(channel: .testFlight, reason: .invalidURL)
        case .unavailable:
            return .channelUnavailable(channel: nil, reason: .unknownChannel)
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

enum ChannelUnavailableReason: Equatable {
    case missingStoreReceipt
    case invalidURL
    case unknownChannel
}

/// 构建固定的发行渠道配置（来自 Info.plist `DSHUpdateChannel` / `DSHUpdateChannelURL`）。
/// App Store / TestFlight 分发还要求存在商店安装凭据（`appStoreReceiptURL` 非空）作为
/// 渠道证据；源码构建不需要凭据，也不显示应用内安装动作。
enum ReleaseDistribution: Equatable {
    case source
    case appStore(URL?, receiptPresent: Bool)
    case testFlight(URL?, receiptPresent: Bool)
    case unavailable

    static func current(
        info: [String: Any] = Bundle.main.infoDictionary ?? [:],
        receiptURL: URL? = Bundle.main.appStoreReceiptURL
    ) -> ReleaseDistribution {
        let raw = (info["DSHUpdateChannel"] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased() ?? ""
        if raw.isEmpty || raw == "source" { return .source }
        let urlText = (info["DSHUpdateChannelURL"] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let candidate = URL(string: urlText)
        let receiptPresent = receiptURL != nil
        switch raw {
        case "appstore", "app-store", "app_store":
            let url = candidate.flatMap { ReleaseUpdate.validateOfficialURL($0, channel: .appStore) ? $0 : nil }
            return .appStore(url, receiptPresent: receiptPresent)
        case "testflight", "test-flight", "test_flight":
            let url = candidate.flatMap { ReleaseUpdate.validateOfficialURL($0, channel: .testFlight) ? $0 : nil }
            return .testFlight(url, receiptPresent: receiptPresent)
        default:
            return .unavailable
        }
    }
}

enum ReleaseUpdateAction: Equatable {
    case upToDate
    case sourceInstructions(tag: String, page: URL)
    case openChannel(channel: OfficialReleaseChannel, url: URL)
    case channelUnavailable(channel: OfficialReleaseChannel?, reason: ChannelUnavailableReason)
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
