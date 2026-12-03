import CryptoKit
import Foundation
import Security

enum VaultCryptoError: Error {
    case keychainFailure(OSStatus)
    case decryptionFailure
}

/// AES-256-GCM 整库加密（CryptoKit）。
/// Keychain may survive uninstall. InstallationGuard explicitly removes orphaned keys on a fresh install.
struct VaultCrypto {
    static let service = "com.bbbond.dshapp.vault"
    static let account = "vault-key"

    /// 读取或首启生成库密钥。
    static func loadOrCreateKey() throws -> SymmetricKey {
        if let existing = try readKeychainKey() {
            return SymmetricKey(data: existing)
        }
        let key = SymmetricKey(size: .bits256)
        try saveKeychainKey(key.withUnsafeBytes { Data($0) })
        return key
    }

    static func encrypt(_ plain: Data, key: SymmetricKey? = nil) throws -> Data {
        let k = try key ?? loadOrCreateKey()
        let sealed = try AES.GCM.seal(plain, using: k)
        guard let combined = sealed.combined else { throw VaultCryptoError.decryptionFailure }
        return combined
    }

    static func decrypt(_ blob: Data, key: SymmetricKey? = nil) throws -> Data {
        let k: SymmetricKey
        if let key { k = key }
        else {
            guard let data = try readKeychainKey() else { throw VaultCryptoError.decryptionFailure }
            k = SymmetricKey(data: data)
        }
        do {
            let box = try AES.GCM.SealedBox(combined: blob)
            return try AES.GCM.open(box, using: k)
        } catch {
            throw VaultCryptoError.decryptionFailure
        }
    }

    // MARK: - Keychain（kSecAttrAccessibleWhenUnlockedThisDeviceOnly + 非同步）

    private static func baseQuery() -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
    }

    private static func readKeychainKey() throws -> Data? {
        var item: CFTypeRef?
        var query = baseQuery()
        query[kSecReturnData as String] = true
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess else { throw VaultCryptoError.keychainFailure(status) }
        guard let data = item as? Data, data.count == 32 else { throw VaultCryptoError.decryptionFailure }
        return data
    }

    private static func saveKeychainKey(_ data: Data) throws {
        var query = baseQuery()
        query[kSecValueData as String] = data
        query[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        query[kSecAttrSynchronizable as String] = false
        let status = SecItemAdd(query as CFDictionary, nil)
        guard status == errSecSuccess else { throw VaultCryptoError.keychainFailure(status) }
    }

    static func deleteKey() throws {
        let status = SecItemDelete(baseQuery() as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else {
            throw VaultCryptoError.keychainFailure(status)
        }
    }
}
