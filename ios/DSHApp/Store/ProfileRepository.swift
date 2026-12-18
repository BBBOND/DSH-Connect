import Foundation

@Observable @MainActor
final class ProfileRepository {
    static let shared = ProfileRepository()
    private(set) var vault = ConnectionVault.empty
    private(set) var loadError: String?
    private(set) var sharingWarning: String?
    private let saveVault: (ConnectionVault) throws -> Void

    init(load: (() throws -> ConnectionVault)? = nil, save: @escaping (ConnectionVault) throws -> Void = VaultStore.save) {
        saveVault = save
        do {
            if let load { vault = try load() }
            else {
                #if DEBUG
                if ProcessInfo.processInfo.environment["DSH_TEST_VAULT_RESET"] == "1" {
                    try VaultStore.clearForTesting()
                    WorkspaceLayoutPreference.clearForTesting()
                }
                #endif
                try VaultStore.prepareInstallation()
                vault = try VaultStore.load()
                do { try ShareInbox.prepareIfNeeded() }
                catch { sharingWarning = String(localized: "分享收件箱不可用：请检查 App Group / Keychain 签名授权，当前可通过粘贴添加连接。") }
                sharingWarning = sharingWarning ?? VaultStore.sharingWarning
            }
            try vault.validate()
            #if DEBUG
            try debugSeedIfRequested()
            #endif
        } catch {
            loadError = String(localized: "无法读取加密连接库。请解锁设备后重试；若从其他设备恢复，请重新绑定。原始数据已保留，不会覆盖。")
        }
    }

    var profiles: [ConnectionProfile] { vault.profiles }
    var defaultProfile: ConnectionProfile? { vault.defaultProfile }
    enum LaunchRoute: Equatable { case bind, picker, web(String) }
    var launchRoute: LaunchRoute {
        if profiles.isEmpty { return .bind }
        if let profile = defaultProfile { return .web(profile.id) }
        return .picker
    }

    #if DEBUG
    private struct SeedSpec: Decodable {
        var name: String; var baseUrl: String; var token: String?; var makeDefault: Bool?; var fingerprint: String?
        var connectionMode: ConnectionMode?
        var allowPrivateHttp: Bool?
        var cookies: [StoredCookie]?
    }
    /// UI 测试专用：通过启动环境注入连接（单个对象或对象数组，仅 DEBUG，绝不用于发布构建）。
    private func debugSeedIfRequested() throws {
        guard vault.profiles.isEmpty,
              let raw = ProcessInfo.processInfo.environment["DSH_TEST_SEED_PROFILE"],
              let data = raw.data(using: .utf8) else { return }
        var candidate = vault
        var defaultID: String?
        func apply(_ spec: SeedSpec) {
            guard let base = TokenURL.parse(spec.baseUrl)?.baseURL else { return }
            var p = ConnectionProfile(name: spec.name, baseUrl: base, token: spec.token)
            p.connectionMode = spec.connectionMode
            p.allowPrivateHttp = spec.allowPrivateHttp
            p.cookies = spec.cookies
            if let fingerprint = spec.fingerprint {
                p.trustedCertFingerprint = fingerprint; p.trustedOrigin = TokenURL.origin(base)
            }
            candidate.upsertProfile(p)
            if spec.makeDefault == true { defaultID = p.id }
        }
        if let specs = try? JSONDecoder().decode([SeedSpec].self, from: data) {
            specs.forEach(apply)
        } else if let spec = try? JSONDecoder().decode(SeedSpec.self, from: data) {
            apply(spec)
        } else { return }
        guard !candidate.profiles.isEmpty else { return }
        candidate.defaultProfileID = defaultID
        try saveVault(candidate)
        vault = candidate
    }
    #endif

    func retryLoad() {
        do { try VaultStore.prepareInstallation(); let loaded = try VaultStore.load(); vault = loaded; loadError = nil }
        catch { loadError = String(localized: "仍无法读取加密库，请检查设备解锁状态。数据未覆盖。") }
    }

    // Copy -> validate/encrypt/commit -> publish. Failed writes never change the live state.
    private func transaction(_ change: (inout ConnectionVault) -> Void) throws {
        guard loadError == nil else { throw VaultStoreError.unavailable }
        var candidate = vault
        change(&candidate)
        try candidate.validate()
        try saveVault(candidate)
        vault = candidate
    }

    func upsert(_ profile: ConnectionProfile, makeDefault: Bool? = nil) throws {
        var updated = profile
        updated.updatedAt = ISO8601Timestamp.now
        if let old = profiles.first(where: { $0.id == profile.id }), old.baseUrl != profile.baseUrl || old.token != profile.token {
            updated.cookies = nil
            if TokenURL.origin(old.baseUrl) != TokenURL.origin(profile.baseUrl) {
                updated.trustedCertFingerprint = nil; updated.trustedOrigin = nil
            }
        }
        try transaction {
            $0.upsertProfile(updated)
            if makeDefault == true { $0.defaultProfileID = updated.id }
            else if makeDefault == false && $0.defaultProfileID == updated.id { $0.defaultProfileID = nil }
        }
    }

    func importScannedConnection(_ raw: String) throws -> ScannedConnectionResult {
        guard loadError == nil else { throw VaultStoreError.unavailable }
        let profile = try ScannedConnection.makeProfile(raw)
        if let existing = profiles.first(where: { $0.baseUrl == profile.baseUrl && $0.token == profile.token }) {
            return ScannedConnectionResult(profile: existing, created: false)
        }
        try upsert(profile)
        return ScannedConnectionResult(profile: profile, created: true)
    }

    func remove(_ id: String) throws { try transaction { $0.removingProfile(id) } }
    func setDefault(_ id: String?) throws { try transaction { $0.defaultProfileID = id } }
    func toggleFavorite(_ id: String) throws {
        try transaction { vault in
            guard let index = vault.profiles.firstIndex(where: { $0.id == id }) else { return }
            vault.profiles[index].favorite = !vault.profiles[index].isFavorite
        }
    }
    func recordOpened(_ id: String) throws {
        try transaction { vault in
            guard let index = vault.profiles.firstIndex(where: { $0.id == id }) else { return }
            vault.profiles[index].lastOpenedAt = ISO8601Timestamp.now
        }
    }
    func markOK(_ id: String) throws {
        guard var p = profiles.first(where: { $0.id == id }), p.status != .ok else { return }
        p.status = .ok; try upsert(p)
    }
    func markInvalid(_ id: String) throws {
        guard var p = profiles.first(where: { $0.id == id }), p.status != .invalid else { return }
        p.status = .invalid; try upsert(p)
    }
    func rebind(_ id: String, parsed: ParsedLaunchURL) throws {
        guard var profile = profiles.first(where: { $0.id == id }) else { throw VaultStoreError.unavailable }
        profile.baseUrl = parsed.baseURL
        profile.token = parsed.token
        profile.credentialParamName = "token"
        profile.status = parsed.token == nil ? .invalid : .ok
        try upsert(profile)
    }
    func saveCookies(_ id: String, cookies: [StoredCookie]) throws {
        guard let index = profiles.firstIndex(where: { $0.id == id }) else { return }
        if profiles[index].cookies == cookies { return }
        try transaction { $0.profiles[index].cookies = cookies }
    }
    func clearCookies(_ ids: Set<String>) throws {
        try transaction { vault in
            for index in vault.profiles.indices where ids.contains(vault.profiles[index].id) { vault.profiles[index].cookies = nil }
        }
    }
}
