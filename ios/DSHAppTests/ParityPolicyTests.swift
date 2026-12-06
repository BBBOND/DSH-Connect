import Foundation
import Testing
@testable import DSHApp

struct ParityPolicyTests {
    @Test(arguments: ["10.1.2.3", "172.16.0.1", "192.168.1.1", "100.64.0.1", "169.254.1.1", "printer.local", "host.lan", "fd00::1", "fe80::1"])
    func privateHTTPRequiresConsent(_ host: String) {
        let address = host.contains(":") ? "[\(host)]" : host
        let url = "http://\(address)/"
        #expect(!ConnectionPolicy.allows(url, privateHTTP: false))
        #expect(ConnectionPolicy.allows(url, privateHTTP: true))
    }

    @Test(arguments: ["example.com", "8.8.8.8", "172.32.1.1", "192.168.1.1.evil.com", "2001:4860::8888"])
    func publicHTTPIsNeverAllowed(_ host: String) {
        let address = host.contains(":") ? "[\(host)]" : host
        #expect(!ConnectionPolicy.allows("http://\(address)/", privateHTTP: true))
    }

    @Test func loopbackAndHTTPSRemainAvailable() {
        #expect(ConnectionPolicy.allows("http://127.0.0.1:8080/", privateHTTP: false))
        #expect(ConnectionPolicy.allows("http://[::1]/", privateHTTP: false))
        #expect(ConnectionPolicy.allows("https://example.com/", privateHTTP: false))
    }

    @Test func downloadsCannotCrossPortSchemeOrHost() {
        let profile = ConnectionProfile(name: "test", baseUrl: "https://example.com:8443/ui/")
        #expect(ConnectionPolicy.allowsDownload("https://example.com:8443/files/a", profile: profile))
        for target in ["http://example.com:8443/file", "https://example.com/file", "https://other.com:8443/file"] {
            #expect(!ConnectionPolicy.allowsDownload(target, profile: profile))
        }
    }

    @Test func expiredSessionRecoversOnlyOnceAndNeverForPasswordsOrForeignOrigins() {
        let profile = ConnectionProfile(name: "test", baseUrl: "https://example.com/", token: "fixture-token")
        var auth = SessionAuthentication()
        #expect(auth.recoveryURL(status: 401, url: profile.baseUrl, challenge: "Basic realm=\"a\"", profile: profile) == nil)
        #expect(auth.recoveryURL(status: 401, url: "https://other.com/", challenge: nil, profile: profile) == nil)
        #expect(auth.recoveryURL(status: 403, url: profile.baseUrl, challenge: nil, profile: profile) == nil)
        #expect(auth.recoveryURL(status: 401, url: profile.baseUrl, challenge: "Bearer", profile: profile)?.query == "token=fixture-token")
        #expect(auth.recoveryURL(status: 401, url: profile.baseUrl, challenge: nil, profile: profile) == nil)
    }

    @Test func oldProfilesDecodeWithSafeDefaults() throws {
        let data = Data(#"{"id":"a","name":"old","baseUrl":"https://example.com/","credentialParamName":"token","status":"ok","createdAt":"a","updatedAt":"a"}"#.utf8)
        let profile = try JSONDecoder().decode(ConnectionProfile.self, from: data)
        #expect(!profile.isFavorite && !profile.usesDesktopSite && !profile.allowsPrivateHTTP)
        #expect(profile.opensExternalLinks)
    }
    @Test @MainActor func favoritesAndRecentVisitsKeepDefaultFirstAndSurviveReload() throws {
        var a = ConnectionProfile(id: "a", name: "A", baseUrl: "https://a.example/")
        a.lastOpenedAt = "2026-01-01T00:00:00Z"
        let b = ConnectionProfile(id: "b", name: "B", baseUrl: "https://b.example/")
        var stored = ConnectionVault(profiles: [a, b], defaultProfileID: "a")
        let repo = ProfileRepository(load: { stored }, save: { stored = $0 })
        try repo.toggleFavorite("b")
        try repo.recordOpened("b")
        #expect(repo.vault.orderedProfiles.map(\.id) == ["a", "b"])
        #expect(stored.profiles[1].isFavorite && stored.profiles[1].lastOpenedAt != nil)
        try repo.setDefault(nil)
        #expect(repo.vault.orderedProfiles.first?.id == "b")
        let restored = try JSONDecoder().decode(ConnectionVault.self, from: JSONEncoder().encode(stored))
        #expect(restored == stored)
    }

    @Test func sameNameExportsNeverReplacePreviousFileAndKeepExtension() throws {
        let first = try #require(BlobDownload.stageForExport(.init(fileName: "report.txt", mimeType: "text/plain", bytes: Data("first".utf8))))
        let second = try #require(BlobDownload.stageForExport(.init(fileName: "report.txt", mimeType: "text/plain", bytes: Data("second".utf8))))
        defer { DownloadStaging.remove(first); DownloadStaging.remove(second) }
        #expect(first != second)
        #expect(try Data(contentsOf: first) == Data("first".utf8))
        #expect(try Data(contentsOf: second) == Data("second".utf8))
        let long = try #require(DownloadNaming.sanitizeFileName(String(repeating: "报告😀", count: 80) + ".json"))
        #expect(long.count <= 120 && long.hasSuffix(".json"))
    }

    @Test func HTTPSubresourcesHaveAnExactOriginExceptionOnly() throws {
        var profile = ConnectionProfile(name: "local", baseUrl: "http://192.168.1.2:8080/")
        profile.allowPrivateHttp = true
        let rules = try #require(JSONSerialization.jsonObject(with: Data(ConnectionPolicy.contentRules(for: profile).utf8)) as? [[String: Any]])
        #expect(rules.count == 2)
        let trigger = try #require(rules[1]["trigger"] as? [String: String])
        let pattern = try #require(trigger["url-filter"])
        #expect("http://192.168.1.2:8080/file".range(of: pattern, options: .regularExpression) != nil)
        #expect("http://192.168.1.2:8081/file".range(of: pattern, options: .regularExpression) == nil)
        #expect("http://192.168.1.2.evil.test:8080/file".range(of: pattern, options: .regularExpression) == nil)
    }

}
