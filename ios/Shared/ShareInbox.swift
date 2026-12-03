import Foundation
import CryptoKit
import Security

struct SharedImport: Codable, Identifiable {
    var id: String
    var url: String
    var version: Int = 1
}
enum ShareInboxError: Error { case unavailable, invalid, keychain }

enum ShareInbox {
    static let group = "group.com.bbbond.dshapp"
    private static let service = "com.bbbond.dshapp.share-key"
    private static func directory() throws -> URL {
        guard let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group) else { throw ShareInboxError.unavailable }
        return container.appendingPathComponent("EncryptedInbox", isDirectory: true)
    }
    private static func query() throws -> [String: Any] {
        guard let access = Bundle.main.object(forInfoDictionaryKey: "SharedKeychainGroup") as? String, !access.isEmpty else { throw ShareInboxError.unavailable }
        return [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                kSecAttrAccount as String: "inbox", kSecAttrAccessGroup as String: access,
                kSecAttrSynchronizable as String: false]
    }
    private static func key(create: Bool) throws -> SymmetricKey {
        var q = try query(); q[kSecReturnData as String] = true
        var result: CFTypeRef?
        let status = SecItemCopyMatching(q as CFDictionary, &result)
        if status == errSecSuccess, let data = result as? Data, data.count == 32 { return SymmetricKey(data: data) }
        guard status == errSecItemNotFound, create else { throw ShareInboxError.keychain }
        let key = SymmetricKey(size: .bits256)
        q = try query(); q[kSecValueData as String] = key.withUnsafeBytes { Data($0) }
        q[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        guard SecItemAdd(q as CFDictionary, nil) == errSecSuccess else { throw ShareInboxError.keychain }
        return key
    }
    static func prepareIfNeeded() throws {
        let dir = try directory()
        if !FileManager.default.fileExists(atPath: dir.appendingPathComponent("ready").path) {
            try resetForNewInstallation()
        }
    }
    static func resetForNewInstallation() throws {
        // Invalidate the inbox first; a failed Keychain reset cannot leave an old inbox usable.
        let dir = try directory()
        let ready = dir.appendingPathComponent("ready")
        if FileManager.default.fileExists(atPath: ready.path) { try FileManager.default.removeItem(at: ready) }
        let status = SecItemDelete(try query() as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw ShareInboxError.keychain }
        if FileManager.default.fileExists(atPath: dir.path) {
            for url in try FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil) where url.pathExtension == "sealed" {
                try FileManager.default.removeItem(at: url)
            }
        }
        _ = try key(create: true)
        try ProtectedFile.write(Data([1]), to: dir.appendingPathComponent("ready"))
    }
    static func enqueue(_ raw: String) throws {
        guard TokenURL.parse(raw) != nil else { throw ShareInboxError.invalid }
        let dir = try directory()
        guard FileManager.default.fileExists(atPath: dir.appendingPathComponent("ready").path) else { throw ShareInboxError.unavailable }
        let item = SharedImport(id: UUID().uuidString, url: raw)
        let box = try AES.GCM.seal(JSONEncoder().encode(item), using: key(create: false))
        guard let blob = box.combined else { throw ShareInboxError.invalid }
        try ProtectedFile.write(blob, to: dir.appendingPathComponent(item.id + ".sealed"))
    }
    static func peek() throws -> SharedImport? {
        let dir = try directory()
        guard FileManager.default.fileExists(atPath: dir.path) else { return nil }
        let files = try FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.creationDateKey])
            .filter { $0.pathExtension == "sealed" }.sorted { $0.lastPathComponent < $1.lastPathComponent }
        guard let url = files.first else { return nil }
        let data = try Data(contentsOf: url)
        guard data.count <= 65_536 else { throw ShareInboxError.invalid }
        let plain = try AES.GCM.open(AES.GCM.SealedBox(combined: data), using: key(create: false))
        let item = try JSONDecoder().decode(SharedImport.self, from: plain)
        guard item.version == 1, UUID(uuidString: item.id) != nil, item.id == url.deletingPathExtension().lastPathComponent,
              TokenURL.parse(item.url) != nil else { throw ShareInboxError.invalid }
        return item
    }
    static func acknowledge(_ id: String) throws {
        guard UUID(uuidString: id) != nil else { throw ShareInboxError.invalid }
        try FileManager.default.removeItem(at: directory().appendingPathComponent(id + ".sealed"))
    }
}
