import Foundation
import Security
import WireGuardKit

enum WireGuardConfigError: Error, Equatable {
    case invalidConfig
    case keychain
}

/// App 与网络扩展之间传递隧道归属的上下文：只放 profile 标识，不放任何配置内容。
enum WireGuardTunnelProfile {
    static let profileIDKey = "profileID"

    static func providerConfiguration(profileID: String) -> [String: Any] {
        [profileIDKey: profileID]
    }

    /// 缺少或为空的 profileID 视为旧版全局配置（返回 nil）。
    static func profileID(from providerConfiguration: [String: Any]?) -> String? {
        guard let raw = providerConfiguration?[profileIDKey] as? String, !raw.isEmpty else { return nil }
        return raw
    }
}

/// 每个连接（ConnectionProfile.id）各存一份 WireGuard 配置，避免多个连接共用同一份配置。
/// Keychain account 由 profile 标识拼成，稳定且不含配置明文；旧版只有一份全局 account，
/// 首次按 profile 读取时迁移一次，迁移成功后删除旧项。
enum WireGuardConfigStore {
    static let maxSize = 65_536
    /// 旧版全局 account，只用于迁移和缺 profileID 的兼容读取。
    static let legacyAccount = "configuration"

    private static let accountPrefix = "configuration:"
    private static let migrationLock = NSLock()

    /// Keychain account：只由 profile 标识组成，不含配置明文。
    static func account(profileID: String) -> String {
        accountPrefix + profileID
    }

    /// 迁移决策（纯逻辑）：只有该 profile 还没有配置、且旧全局配置存在时才复制。
    /// 复制成功后删除旧项，所以同一份旧配置不会被第二个 profile 再迁移一次。
    static func shouldMigrate(hasProfileConfiguration: Bool, hasLegacyConfiguration: Bool) -> Bool {
        !hasProfileConfiguration && hasLegacyConfiguration
    }

    static func parse(_ data: Data) throws -> TunnelConfiguration {
        guard !data.isEmpty, data.count <= maxSize,
              let text = String(data: data, encoding: .utf8),
              let config = try? TunnelConfiguration(fromWgQuickConfig: text, called: "DSH Connect"),
              !config.interface.addresses.isEmpty,
              config.peers.contains(where: { !$0.allowedIPs.isEmpty }) else {
            throw WireGuardConfigError.invalidConfig
        }
        return config
    }

    /// 读取配置。profileID 为 nil 时只读旧全局 account（网络扩展缺少 profileID 的兼容路径）。
    static func read(profileID: String?) throws -> Data? {
        guard let profileID else { return try read(account: legacyAccount) }
        if let data = try read(account: account(profileID: profileID)) { return data }
        guard try migrateLegacyConfiguration(to: profileID) else { return nil }
        return try read(account: account(profileID: profileID))
    }

    static func save(_ data: Data, profileID: String) throws {
        _ = try parse(data)
        try write(data, account: account(profileID: profileID))
    }

    static func delete(profileID: String) throws {
        try remove(account: account(profileID: profileID))
    }

    /// 把旧全局配置迁移到指定 profile：写入成功后才删除旧项，任何失败都保留旧数据。
    /// 返回是否真的发生了迁移。
    @discardableResult
    static func migrateLegacyConfiguration(to profileID: String) throws -> Bool {
        migrationLock.lock()
        defer { migrationLock.unlock() }
        let profileAccount = account(profileID: profileID)
        let profileData = try read(account: profileAccount)
        let legacyData = try read(account: legacyAccount)
        guard shouldMigrate(hasProfileConfiguration: profileData != nil, hasLegacyConfiguration: legacyData != nil),
              let legacyData else { return false }
        // save 会先校验旧配置；校验或写入失败时旧项保持原样，不破坏数据。
        try save(legacyData, profileID: profileID)
        try remove(account: legacyAccount)
        return true
    }

    private static func read(account: String) throws -> Data? {
        var query = try keychainQuery(account: account)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = item as? Data else { throw WireGuardConfigError.keychain }
        return data
    }

    private static func write(_ data: Data, account: String) throws {
        var query = try keychainQuery(account: account)
        let update = [kSecValueData as String: data]
        let status = SecItemUpdate(query as CFDictionary, update as CFDictionary)
        if status == errSecSuccess { return }
        guard status == errSecItemNotFound else { throw WireGuardConfigError.keychain }
        query[kSecValueData as String] = data
        query[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        guard SecItemAdd(query as CFDictionary, nil) == errSecSuccess else { throw WireGuardConfigError.keychain }
    }

    private static func remove(account: String) throws {
        let status = SecItemDelete(try keychainQuery(account: account) as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw WireGuardConfigError.keychain }
    }

    private static func keychainQuery(account: String) throws -> [String: Any] {
        guard let group = Bundle.main.object(forInfoDictionaryKey: "VPNKeychainGroup") as? String,
              group.hasSuffix(".com.bbbond.dshapp.vpn") else { throw WireGuardConfigError.keychain }
        return [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "com.bbbond.dshapp.wireguard",
            kSecAttrAccount as String: account,
            kSecAttrAccessGroup as String: group,
            kSecAttrSynchronizable as String: false,
        ]
    }
}
