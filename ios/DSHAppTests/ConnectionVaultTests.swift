import CryptoKit
import Foundation
import Testing
@testable import DSHApp

@Suite("Vault Crypto & Store", .serialized)
struct ConnectionVaultTests {
    private func profile(_ id: String, name: String = "配置") -> ConnectionProfile {
        ConnectionProfile(id: id, name: name, baseUrl: "https://dsh.example.com/ui/", token: "tok-\(id)")
    }

    @Test func codecRoundTrip() throws {
        var vault = ConnectionVault.empty
        vault.upsertProfile(profile("a"))
        vault.upsertProfile(profile("b"))
        vault.settingDefault("b")
        let restored = try JSONDecoder().decode(ConnectionVault.self, from: JSONEncoder().encode(vault))
        #expect(restored == vault)
        #expect(restored.defaultProfileID == "b")
        #expect(restored.version == 1)
    }

    @Test func deletingDefaultMovesToFirstRemaining() {
        var vault = ConnectionVault.empty
        vault.upsertProfile(profile("a"))
        vault.upsertProfile(profile("b"))
        vault.settingDefault("b")
        vault.removingProfile("b")
        #expect(vault.defaultProfileID == "a")
        #expect(vault.profiles.map(\.id) == ["a"])
    }

    @Test func deletingLastProfileClearsDefault() {
        var vault = ConnectionVault.empty
        vault.upsertProfile(profile("only"))
        vault.settingDefault("only")
        vault.removingProfile("only")
        #expect(vault.profiles.isEmpty && vault.defaultProfileID == nil)
    }

    @Test func decodingAdditiveFieldsKeepsKnownData() throws {
        let json = """
        {"version":1,"profiles":[{"id":"x","name":"n","baseUrl":"https://e.com/","credentialParamName":"token","token":"t","status":"ok","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z","trustedCertFingerprint":null,"trustedOrigin":null,"cookies":null,"futureField":123}],"defaultProfileId":null,"futureTopLevel":"kept"}
        """
        let decoded = try JSONDecoder().decode(ConnectionVault.self, from: Data(json.utf8))
        try decoded.validate()
        // Unknown fields are ignored with Codable; known-domain data is retained.
        let second = try JSONDecoder().decode(ConnectionVault.self, from: JSONEncoder().encode(decoded))
        #expect(second == decoded)
        #expect(decoded.profiles.count == 1)
    }

    @Test func storeRejectsUnknownSchemaVersion() throws {
        let json = """
        {"version":2,"profiles":[],"defaultProfileId":null}
        """
        let decoded = try JSONDecoder().decode(ConnectionVault.self, from: Data(json.utf8))
        #expect(throws: VaultStoreError.self) { try decoded.validate() }
    }

    @Test func cryptoRoundTripAndNoPlaintext() throws {
        let key = SymmetricKey(size: .bits256)
        let secret = "SUPER-SECRET-TOKEN-xyz".data(using: .utf8)!
        let blob = try VaultCrypto.encrypt(secret, key: key)
        #expect(try VaultCrypto.decrypt(blob, key: key) == secret)
        #expect(String(data: blob, encoding: .isoLatin1)!.contains("SUPER-SECRET") == false)
        var tampered = blob
        tampered[tampered.count - 1] ^= 0x01
        #expect(throws: VaultCryptoError.self) { try VaultCrypto.decrypt(tampered, key: key) }
        #expect(throws: VaultCryptoError.self) { try VaultCrypto.decrypt(blob, key: SymmetricKey(size: .bits256)) }
    }

    @Test func cookieRoundTripDropsExpired() throws {
        let cookie = HTTPCookie(properties: [.name: "sid", .value: "s3cr3t", .domain: "dsh.example.com", .path: "/",
                                             .expires: Date().addingTimeInterval(3600), .secure: "TRUE", .version: 0])!
        let stored = StoredCookie(cookie)
        let restored = try #require(JSONDecoder().decode([StoredCookie].self, from: JSONEncoder().encode([stored])).first)
        #expect(restored.value == "s3cr3t")
        #expect(restored.cookie?.value == "s3cr3t")
        let expired = StoredCookie(HTTPCookie(properties: [.name: "old", .value: "x", .domain: "d", .path: "/",
                                                           .expires: Date().addingTimeInterval(-60), .version: 0])!)
        #expect(expired.cookie == nil)
    }

    @Test(arguments: ["http://192.168.2.10:8787/", "https://gateway.example.com/"])
    func cookieRestorePreservesTransportAndHTTPOnlyFlags(_ address: String) throws {
        let url = try #require(URL(string: address))
        let secure = url.scheme == "https"
        let cookie = try #require(HTTPCookie.cookies(withResponseHeaderFields: [
            "Set-Cookie": "dshctl_session=fixture; Path=/; HttpOnly; SameSite=Strict; Max-Age=2592000" + (secure ? "; Secure" : "")
        ], for: url).first)
        #expect(cookie.isSecure == secure)
        #expect(cookie.isHTTPOnly)
        let restored = try #require(JSONDecoder().decode(StoredCookie.self, from: JSONEncoder().encode(StoredCookie(cookie))).cookie)
        #expect(restored.isSecure == secure, "恢复 HTTP Cookie 不能擅自加上 Secure，否则局域网 HTTP 冷启动无法登录")
        #expect(restored.isHTTPOnly)
        #expect(restored.domain == cookie.domain && restored.path == cookie.path)
        #expect(restored.expiresDate == cookie.expiresDate)
    }

    @Test func legacySecureCookieOnPrivateHTTPIsSkippedWithoutDowngradingHTTPS() throws {
        let cookie = try #require(HTTPCookie(properties: [.name: "dshctl_session", .value: "fixture", .domain: "192.168.2.10", .path: "/", .secure: "TRUE"]))
        let stored = StoredCookie(cookie)
        #expect(stored.cookieForRestoration(baseURL: "http://192.168.2.10:8787/") == nil)
        #expect(stored.cookieForRestoration(baseURL: "https://192.168.2.10/")?.isSecure == true)
        #expect(stored.cookie?.isSecure == true, "旧 Secure Cookie 只跳过，不降级")
        #expect(stored.cookieForRestoration(baseURL: "http://other.lan/")?.isSecure == true)
    }

    @Test @MainActor func transactionsPreserveStateOnFailure() throws {
        let saved = try JSONEncoder().encode(ConnectionVault.empty)
        var failures = 0
        let repo = ProfileRepository(load: { try JSONDecoder().decode(ConnectionVault.self, from: saved) }) { _ in
            failures += 1; throw VaultStoreError.unavailable
        }
        #expect(repo.profiles.isEmpty)
        #expect(repo.launchRoute == .bind)
        let base = try #require(TokenURL.parse("https://example.com/")?.baseURL)
        #expect(throws: VaultStoreError.self) {
            try repo.upsert(ConnectionProfile(name: "A", baseUrl: base), makeDefault: true)
        }
        #expect(failures == 1)
        #expect(repo.profiles.isEmpty, "发布前落盘失败必须回滚内存状态")
        #expect(throws: VaultStoreError.self) { try repo.remove("missing") }
        #expect(repo.profiles.isEmpty && failures == 2)
        #expect(repo.loadError == nil)
    }

    @Test @MainActor func rebindReplacesTokenCompletely() throws {
        let vault = ConnectionVault.empty
        var initial = vault
        initial.upsertProfile(ConnectionProfile(id: "p", name: "家", baseUrl: "https://example.com/", token: "old-token"))
        let repo = ProfileRepository(load: { initial }) { _ in }
        try repo.rebind("p", parsed: .init(baseURL: "https://example.com/", credentialParamName: "token", token: "new-token"))
        let saved = try #require(repo.profiles.first)
        #expect(saved.token == "new-token")
        #expect(saved.status == .ok)
        let bytes = try String(data: JSONEncoder().encode(repo.vault), encoding: .utf8)!
        #expect(bytes.contains("old-token") == false)
        #expect(bytes.contains("new-token"))
    }

    @Test @MainActor func invalidAndSaveCookiesPersist() throws {
        var initial = ConnectionVault.empty
        initial.upsertProfile(ConnectionProfile(id: "p", name: "家", baseUrl: "https://example.com/"))
        var last: ConnectionVault?
        let repo = ProfileRepository(load: { initial }) { last = $0 }
        try repo.markInvalid("p")
        #expect(repo.profiles[0].status == .invalid)
        #expect(last?.profiles[0].status == .invalid)
        let cookie = HTTPCookie(properties: [.name: "sid", .value: "v", .domain: "example.com", .path: "/", .version: 0])!
        try repo.saveCookies("p", cookies: [StoredCookie(cookie)])
        #expect(last?.profiles[0].cookies?.first?.value == "v")
        try repo.clearCookies(["p"])
        #expect(repo.profiles[0].cookies?.isEmpty != false)
    }

    @Test func migrationRemovesLegacyTrustAndURLSecretsWithoutLosingIdentity() throws {
        var profile = ConnectionProfile(id: "p", name: "家", baseUrl: "https://example.com/?access_token=secret&view=compact", token: "saved-token")
        profile.trustedCertFingerprint = "AA:BB"; profile.trustedOrigin = "https://example.com:443"
        let old = ConnectionVault(profiles: [profile], defaultProfileID: "p")
        let migrated = try old.normalizedForCurrentPolicy()
        #expect(migrated.profiles[0].baseUrl == "https://example.com/?view=compact")
        #expect(migrated.profiles[0].id == "p" && migrated.defaultProfileID == "p")
        #expect(migrated.profiles[0].token == "saved-token")
        #expect(migrated.profiles[0].trustedCertFingerprint == nil && migrated.profiles[0].trustedOrigin == nil)
    }

    @Test func vaultFileIsEncryptedOnDisk() throws {
        try VaultStore.clearForTesting()
        let secretToken = "STORE-SECRET-token-987"
        var vault = ConnectionVault.empty
        vault.upsertProfile(ConnectionProfile(id: "p1", name: "家庭", baseUrl: "https://dsh.example.com:8443/ui/", token: secretToken))
        vault.settingDefault("p1")
        try VaultStore.save(vault)
        #expect(try VaultStore.load() == vault)
        let raw = try String(data: Data(contentsOf: VaultStore.vaultFileURL()), encoding: .isoLatin1)!
        #expect(raw.contains(secretToken) == false)
        #expect(raw.contains("dsh.example.com") == false)
        try VaultStore.clearForTesting()
    }

    @Test func profileKeepsPayloadAfterDecryptionFailure() throws {
        try VaultStore.clearForTesting()
        var vault = ConnectionVault.empty
        vault.upsertProfile(profile("keep"))
        try VaultStore.save(vault)
        let blob = try Data(contentsOf: VaultStore.vaultFileURL())
        var corrupted = blob
        corrupted[corrupted.count - 2] ^= 0xFF
        try corrupted.write(to: VaultStore.vaultFileURL())
        #expect(throws: (any Error).self) { try VaultStore.load() }
        #expect(FileManager.default.fileExists(atPath: VaultStore.vaultFileURL().path))
        #expect(throws: Never.self) { try VaultStore.clearForTesting() }
    }

    @Test func freshInstallCleansOrphanedKeychainKey() throws {
        try VaultStore.clearForTesting()
        let previous = try VaultCrypto.encrypt(Data("old-installation".utf8))
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder); try? VaultStore.clearForTesting() }
        try VaultStore.prepareInstallation(markerURL: folder.appendingPathComponent("marker"), legacyURL: folder.appendingPathComponent("missing-legacy"))
        #expect(throws: VaultCryptoError.self) { try VaultCrypto.decrypt(previous) }
        var vault = ConnectionVault.empty
        vault.upsertProfile(profile("after"))
        try VaultStore.save(vault)
        #expect(try VaultStore.load() == vault)
        #expect(throws: VaultCryptoError.self) { try VaultCrypto.decrypt(previous) }
    }

    @Test func failedLegacyMigrationPreservesBytes() throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let legacy = folder.appendingPathComponent("legacy")
        let bytes = Data("corrupt-legacy-ciphertext".utf8)
        try ProtectedFile.write(bytes, to: legacy)
        defer { try? FileManager.default.removeItem(at: folder) }
        #expect(throws: (any Error).self) {
            try VaultStore.prepareInstallation(markerURL: folder.appendingPathComponent("marker"), legacyURL: legacy)
        }
        #expect(try Data(contentsOf: legacy) == bytes)
        #expect(!FileManager.default.fileExists(atPath: folder.appendingPathComponent("marker").path))
    }
}
