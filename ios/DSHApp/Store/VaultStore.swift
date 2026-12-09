import Foundation

enum VaultStoreError: Error {
    case decodeFailure, unsupportedVersion, unavailable
}

struct VaultStore {
    private(set) static var sharingWarning: String?
    static func load() throws -> ConnectionVault {
        let url = vaultFileURL()
        guard FileManager.default.fileExists(atPath: url.path) else { return .empty }
        let blob = try Data(contentsOf: url)
        guard blob.count <= 8_388_608 else { throw VaultStoreError.decodeFailure }
        let plain = try VaultCrypto.decrypt(blob)
        let original = try JSONDecoder().decode(ConnectionVault.self, from: plain)
        let vault = try original.normalizedForCurrentPolicy()
        if vault != original { try save(vault) }
        return vault
    }

    static func save(_ vault: ConnectionVault) throws {
        try vault.validate()
        let blob = try VaultCrypto.encrypt(JSONEncoder().encode(vault))
        try ProtectedFile.write(blob, to: vaultFileURL())
    }

    static func vaultFileURL() -> URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("DSHPrivate", isDirectory: true).appendingPathComponent("vault.bin")
    }

    static func prepareInstallation(markerURL: URL? = nil, legacyURL: URL? = nil) throws {
        let marker = markerURL ?? vaultFileURL().deletingLastPathComponent().appendingPathComponent("installed")
        guard !FileManager.default.fileExists(atPath: marker.path) else { return }
        // Preserve legacy ciphertext on every failure. Only remove the old copy after a
        // validated encrypted replacement has been committed successfully.
        let legacy = legacyURL ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("dshapp_vault.bin")
        if FileManager.default.fileExists(atPath: legacy.path) {
            let data = try Data(contentsOf: legacy)
            let vault = try JSONDecoder().decode(ConnectionVault.self, from: VaultCrypto.decrypt(data)).normalizedForCurrentPolicy()
            try save(vault)
            try FileManager.default.removeItem(at: legacy)
        } else if !FileManager.default.fileExists(atPath: vaultFileURL().path) {
            try VaultCrypto.deleteKey()
            do { try ShareInbox.resetForNewInstallation() }
            catch { sharingWarning = String(localized: "分享收件箱未启用：需要正确的 App Group 和 Keychain 签名授权。连接管理仍可使用，请通过粘贴添加。") }
        }
        try ProtectedFile.write(Data([1]), to: marker)
    }

    #if DEBUG
    static func clearForTesting() throws {
        let url = vaultFileURL()
        if FileManager.default.fileExists(atPath: url.path) { try FileManager.default.removeItem(at: url) }
        try VaultCrypto.deleteKey()
    }
    #endif
}
