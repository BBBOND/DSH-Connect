import Foundation

/// 连接配置状态：ok 正常；invalid 运行期判定 token 失效（列表显示失效标识）。
enum ProfileStatus: String, Codable, Sendable {
    case ok
    case invalid
}

enum ConnectionMode: String, Codable, CaseIterable, Sendable {
    case direct
    case tailscale
    case wireGuard

    var title: String {
        switch self {
        case .direct: String(localized: "直连")
        case .tailscale: "Tailscale"
        case .wireGuard: "WireGuard"
        }
    }
}

/// 一条 DSH Web 连接配置。对应 docs/shared/token-url.md 的 schema v1。
struct ConnectionProfile: Codable, Equatable, Identifiable, Sendable {
    var id: String
    var name: String
    var baseUrl: String
    var credentialParamName: String
    var token: String?
    var status: ProfileStatus
    var createdAt: String
    var updatedAt: String
    var trustedCertFingerprint: String?
    var trustedOrigin: String?
    var cookies: [StoredCookie]?
    var connectionMode: ConnectionMode?
    var favorite: Bool?
    var lastOpenedAt: String?
    var desktopSite: Bool?
    var openExternalLinksInBrowser: Bool?
    // 兼容旧存储键；授权后允许任意合法 HTTP 主机。
    var allowPrivateHttp: Bool?

    var networkMode: ConnectionMode { connectionMode ?? .direct }
    var isFavorite: Bool { favorite ?? false }
    var usesDesktopSite: Bool { desktopSite ?? false }
    var opensExternalLinks: Bool { openExternalLinksInBrowser ?? true }
    var allowsHTTP: Bool { allowPrivateHttp ?? false }

    init(
        id: String = UUID().uuidString,
        name: String,
        baseUrl: String,
        credentialParamName: String = "token",
        token: String? = nil,
        status: ProfileStatus = .ok,
        createdAt: String = ISO8601Timestamp.now,
        updatedAt: String = ISO8601Timestamp.now
    ) {
        self.id = id
        self.name = name
        self.baseUrl = baseUrl
        self.credentialParamName = credentialParamName
        self.token = token
        self.status = status
        self.createdAt = createdAt
        self.updatedAt = updatedAt
    }
}

/// 加密库整库模型（schema v1）。defaultProfileID 是唯一默认标记来源。
struct ConnectionVault: Codable, Equatable, Sendable {
    static let schemaVersion = 1
    static let empty = ConnectionVault()

    var version: Int
    var profiles: [ConnectionProfile]
    var defaultProfileID: String?

    init(version: Int = ConnectionVault.schemaVersion, profiles: [ConnectionProfile] = [], defaultProfileID: String? = nil) {
        self.version = version
        self.profiles = profiles
        self.defaultProfileID = defaultProfileID
    }

    var defaultProfile: ConnectionProfile? {
        profiles.first { $0.id == defaultProfileID }
    }

    var orderedProfiles: [ConnectionProfile] {
        profiles.sorted { a, b in
            if (a.id == defaultProfileID) != (b.id == defaultProfileID) { return a.id == defaultProfileID }
            if a.isFavorite != b.isFavorite { return a.isFavorite }
            if a.lastOpenedAt != b.lastOpenedAt { return (a.lastOpenedAt ?? "") > (b.lastOpenedAt ?? "") }
            let order = a.name.localizedCaseInsensitiveCompare(b.name)
            return order == .orderedSame ? a.id < b.id : order == .orderedAscending
        }
    }

    /// Additive migration retains IDs, credentials and cookies; old URL secrets stay encrypted
    /// until the replacement is committed. Invalid data still fails validation without overwrite.
    func normalizedForCurrentPolicy() throws -> ConnectionVault {
        var copy = self
        for index in copy.profiles.indices {
            guard let parsed = TokenURL.parse(copy.profiles[index].baseUrl) else { throw VaultStoreError.decodeFailure }
            copy.profiles[index].baseUrl = parsed.baseURL
            if copy.profiles[index].token == nil { copy.profiles[index].token = parsed.token }
            copy.profiles[index].trustedCertFingerprint = nil
            copy.profiles[index].trustedOrigin = nil
        }
        try copy.validate()
        return copy
    }

    func validate() throws {
        guard version == Self.schemaVersion else { throw VaultStoreError.unsupportedVersion }
        guard Set(profiles.map(\.id)).count == profiles.count,
              defaultProfileID == nil || profiles.contains(where: { $0.id == defaultProfileID }),
              profiles.allSatisfy({ !$0.id.isEmpty && !$0.name.isEmpty && $0.credentialParamName == "token" && TokenURL.parse($0.baseUrl)?.baseURL == $0.baseUrl && TokenURL.parse($0.baseUrl)?.credentialParamName == nil }) else {
            throw VaultStoreError.decodeFailure
        }
    }

    enum CodingKeys: String, CodingKey {
        case version
        case profiles
        case defaultProfileID = "defaultProfileId"
    }

    mutating func upsertProfile(_ profile: ConnectionProfile) {
        if let index = profiles.firstIndex(where: { $0.id == profile.id }) {
            profiles[index] = profile
        } else {
            profiles.append(profile)
        }
    }

    /// 删除配置。删除的是默认配置时，默认标记转移到剩余第一条；删空后回 nil（绑定流程）。
    mutating func removingProfile(_ id: String) {
        profiles.removeAll { $0.id == id }
        if defaultProfileID == id {
            defaultProfileID = profiles.first?.id
        }
    }

    mutating func settingDefault(_ id: String) {
        if profiles.contains(where: { $0.id == id }) {
            defaultProfileID = id
        }
    }
}

enum ISO8601Timestamp {
    static var now: String {
        let formatter = ISO8601DateFormatter()
        return formatter.string(from: Date())
    }
}
