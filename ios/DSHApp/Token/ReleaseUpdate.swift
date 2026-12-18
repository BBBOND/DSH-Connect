import Foundation

struct ReleaseUpdate: Equatable {
    let tag: String
    let page: URL

    static let componentPrefix = "ios-v"
    static let officialTagBase = "https://github.com/BBBOND/DSH-Connect/releases/tag/"
    static let releasesAPIURL = "https://api.github.com/repos/BBBOND/DSH-Connect/releases"
    static let legacyLatestURL = "https://api.github.com/repos/BBBOND/DSH-Connect/releases/latest"
    static let pageSize = 30
    static let maxPages = 10
    static let maxPageBytes = 524_288

    /// 解析 tag/版本文本：组件前缀 `ios-v` 与历史 `v` 前缀均可；预发行 `-rc` 等因
    /// 三段核心版本包含 `-` 而解析失败；支持历史 `vX.Y.Z+build` 构建号。
    private static func parseVersion(_ text: String, requireComponentPrefix: Bool = false) -> (core: [Int], build: Int?)? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        let raw: String
        if trimmed.hasPrefix(componentPrefix) {
            raw = String(trimmed.dropFirst(componentPrefix.count))
        } else if requireComponentPrefix {
            return nil
        } else if trimmed.hasPrefix("v") {
            raw = String(trimmed.dropFirst())
        } else {
            raw = trimmed
        }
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

    private static func isGreater(_ lhs: (core: [Int], build: Int?), than rhs: (core: [Int], build: Int?)) -> Bool {
        if lhs.core != rhs.core { return rhs.core.lexicographicallyPrecedes(lhs.core) }
        return (lhs.build ?? 0) > (rhs.build ?? 0)
    }

    /// 比较发布 tag 与当前安装版本。营销版本为主；当 tag 带 `+构建号`
    /// （例如 `v0.6.19+27` 或 `ios-v0.7.0+27`）且当前 `CFBundleVersion` 已知时，
    /// 同营销版本再比较构建号。
    static func isNewer(_ candidate: String, than current: String, currentBuild: Int? = nil) -> Bool {
        guard let next = parseVersion(candidate), let old = parseVersion(current) else { return false }
        if old.core != next.core { return old.core.lexicographicallyPrecedes(next.core) }
        guard let candidateBuild = next.build, let installedBuild = currentBuild else { return false }
        return candidateBuild > installedBuild
    }

    private static func isSafeTag(_ tag: String) -> Bool {
        !tag.isEmpty && tag.count <= 80 && tag.allSatisfy { $0.isLetter || $0.isNumber || "._+-".contains($0) }
    }

    /// 按真实 tag 生成并校验收仓库固定发布页路径（host/path 精确匹配 tag）。
    private static func validatedRelease(tag rawTag: String, page: URL) throws -> ReleaseUpdate {
        let tag = rawTag.trimmingCharacters(in: .whitespacesAndNewlines)
        guard isSafeTag(tag),
              page.scheme?.lowercased() == "https",
              page.host?.lowercased() == "github.com",
              page.user == nil, page.password == nil,
              page.port == nil || page.port == 443,
              page.query == nil, page.fragment == nil,
              page.path == "/BBBOND/DSH-Connect/releases/tag/\(tag)" else {
            throw URLError(.badServerResponse)
        }
        return ReleaseUpdate(tag: tag, page: page)
    }

    /// 旧版单对象响应解析（兼容历史 `/releases/latest` 与已有 fixture）。
    static func parse(_ data: Data) throws -> ReleaseUpdate {
        struct Response: Decodable { let tag_name: String; let html_url: URL; let draft: Bool; let prerelease: Bool }
        let response = try JSONDecoder().decode(Response.self, from: data)
        guard !response.draft, !response.prerelease else { throw URLError(.badServerResponse) }
        return try validatedRelease(tag: response.tag_name, page: response.html_url)
    }

    /// 解析 Releases API 分页数组：跳过 draft/prerelease 与错误链接条目；rawCount 为原始条数。
    static func parsePage(_ data: Data) throws -> (releases: [ReleaseUpdate], rawCount: Int) {
        struct Item: Decodable { let tag_name: String; let html_url: URL?; let draft: Bool?; let prerelease: Bool? }
        let items: [Item]
        do {
            items = try JSONDecoder().decode([Item].self, from: data)
        } catch {
            throw URLError(.badServerResponse)
        }
        var releases: [ReleaseUpdate] = []
        for item in items {
            if item.draft == true || item.prerelease == true { continue }
            guard let page = item.html_url,
                  let release = try? validatedRelease(tag: item.tag_name, page: page) else { continue }
            releases.append(release)
        }
        return (releases, items.count)
    }

    /// 只从 `ios-v` 前缀的稳定组件 Release 中选择最大 SemVer；保留原始 tag 与发布页。
    static func selectLatest(_ releases: [ReleaseUpdate]) -> ReleaseUpdate? {
        var best: (release: ReleaseUpdate, version: (core: [Int], build: Int?))? = nil
        for release in releases {
            guard release.tag.hasPrefix(componentPrefix),
                  let version = parseVersion(release.tag, requireComponentPrefix: true) else { continue }
            if let existing = best, !isGreater(version, than: existing.version) { continue }
            best = (release, version)
        }
        return best?.release
    }

    private static func fetchPage(_ session: URLSession, url: URL) async throws -> Data {
        var request = URLRequest(url: url)
        request.timeoutInterval = 10
        request.setValue("DSH-Connect-iOS", forHTTPHeaderField: "User-Agent")
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        let (bytes, response) = try await session.bytes(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        var data = Data()
        for try await byte in bytes {
            guard data.count < maxPageBytes else { throw URLError(.dataLengthExceedsMaximum) }
            data.append(byte)
        }
        return data
    }

    private static func fetchComponentLatest(
        _ session: URLSession,
        pageSize: Int,
        maxPages: Int
    ) async throws -> ReleaseUpdate? {
        var all: [ReleaseUpdate] = []
        for page in 1...maxPages {
            guard let url = URL(string: "\(releasesAPIURL)?per_page=\(pageSize)&page=\(page)") else { break }
            let data = try await fetchPage(session, url: url)
            let (releases, rawCount) = try parsePage(data)
            all.append(contentsOf: releases)
            if rawCount < pageSize { break }
        }
        return selectLatest(all)
    }

    private static func fetchLegacyLatest(_ session: URLSession) async throws -> ReleaseUpdate {
        guard let url = URL(string: legacyLatestURL) else { throw URLError(.badURL) }
        let data = try await fetchPage(session, url: url)
        return try parse(data)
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

    /// 首选 iOS 组件发布分页列表（ios-v 前缀、稳定版最大 SemVer）；API 限流/失败或
    /// 没有匹配组件 Release 时回退历史 `/releases/latest`（旧 tag 手工兼容）。
    static func latest(
        configuration: URLSessionConfiguration? = nil,
        pageSize: Int = ReleaseUpdate.pageSize,
        maxPages: Int = ReleaseUpdate.maxPages
    ) async throws -> ReleaseUpdate {
        let config = configuration ?? URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil; config.urlCredentialStorage = nil
        config.httpShouldSetCookies = false; config.urlCache = nil
        let session = URLSession(configuration: config, delegate: ReleaseDelegate(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        do {
            if let primary = try await fetchComponentLatest(
                session,
                pageSize: max(pageSize, 1),
                maxPages: max(maxPages, 1)
            ) { return primary }
        } catch {
            // 组件 API 失败/限流时回退旧版 /releases/latest。
        }
        return try await fetchLegacyLatest(session)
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
