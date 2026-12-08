import Foundation
import Testing
@testable import DSHApp

struct ParityPolicyTests {
    @Test(arguments: ["10.1.2.3", "172.16.0.1", "192.168.1.1", "100.64.0.1", "169.254.1.1", "printer.local", "host.lan", "fd00::1", "fe80::1"])
    func privateHTTPRequiresConsent(_ host: String) {
        let address = host.contains(":") ? "[\(host)]" : host
        let url = "http://\(address)/"
        #expect(!ConnectionPolicy.allows(url, allowHTTP: false))
        #expect(ConnectionPolicy.allows(url, allowHTTP: true))
    }

    @Test(arguments: ["example.com", "8.8.8.8", "172.32.1.1", "192.168.1.1.evil.com", "2001:4860::8888"])
    func arbitraryHTTPHostsRequireConsent(_ host: String) {
        let address = host.contains(":") ? "[\(host)]" : host
        #expect(!ConnectionPolicy.allows("http://\(address)/", allowHTTP: false))
        #expect(ConnectionPolicy.allows("http://\(address)/", allowHTTP: true))
    }

    @Test func loopbackAndHTTPSRemainAvailable() {
        #expect(ConnectionPolicy.allows("http://127.0.0.1:8080/", allowHTTP: false))
        #expect(ConnectionPolicy.allows("http://[::1]/", allowHTTP: false))
        #expect(ConnectionPolicy.allows("https://example.com/", allowHTTP: false))
    }

    @Test func downloadsCannotCrossPortSchemeOrHost() {
        let profile = ConnectionProfile(name: "test", baseUrl: "https://example.com:8443/ui/")
        #expect(ConnectionPolicy.allowsDownload("https://example.com:8443/files/a", profile: profile))
        for target in ["http://example.com:8443/file", "https://example.com/file", "https://other.com:8443/file"] {
            #expect(!ConnectionPolicy.allowsDownload(target, profile: profile))
        }
    }

    @Test func arbitraryHTTPDownloadsStillRequireTheExactOrigin() {
        var profile = ConnectionProfile(name: "public", baseUrl: "http://example.com:8080/ui/")
        #expect(!ConnectionPolicy.allowsDownload("http://example.com:8080/file", profile: profile))
        profile.allowPrivateHttp = true
        #expect(ConnectionPolicy.allowsDownload("http://example.com:8080/file", profile: profile))
        for target in ["http://example.com:8081/file", "http://other.com:8080/file", "https://example.com:8080/file"] {
            #expect(!ConnectionPolicy.allowsDownload(target, profile: profile))
        }
    }

    @Test(arguments: ["file:///tmp/a", "ftp://example.com/", "http:///a", "http://user:pass@example.com/", "http://example.com:99999/"])
    func consentStillRejectsInvalidHTTPDestinations(_ url: String) {
        #expect(!ConnectionPolicy.allows(url, allowHTTP: true))
    }

    @Test func nativeAndWebHTTPUseTheSameSystemTransportCapability() throws {
        let ats = try #require(Bundle.main.object(forInfoDictionaryKey: "NSAppTransportSecurity") as? [String: Any])
        #expect(ats["NSAllowsArbitraryLoads"] as? Bool == true)
        for key in ["NSAllowsArbitraryLoadsInWebContent", "NSAllowsLocalNetworking", "NSAllowsArbitraryLoadsForMedia"] {
            #expect(ats[key] == nil)
        }
    }

    @Test func legacyHTTPConsentKeyKeepsItsValue() throws {
        let raw = #"{"id":"a","name":"old","baseUrl":"http://public.example.com/","credentialParamName":"token","status":"ok","createdAt":"a","updatedAt":"a","allowPrivateHttp":true}"#
        let profile = try JSONDecoder().decode(ConnectionProfile.self, from: Data(raw.utf8))
        #expect(profile.allowsHTTP)
        #expect(ConnectionPolicy.allows(profile.baseUrl, allowHTTP: profile.allowsHTTP))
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
        #expect(!profile.isFavorite && !profile.usesDesktopSite && !profile.allowsHTTP)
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

    @Test(arguments: ["192.168.1.2", "public.example.com", "[2001:db8::1]"])
    func HTTPSubresourcesHaveAnExactOriginExceptionOnly(_ host: String) throws {
        var profile = ConnectionProfile(name: "http", baseUrl: "http://\(host):8080/")
        profile.allowPrivateHttp = true
        let rules = try #require(JSONSerialization.jsonObject(with: Data(ConnectionPolicy.contentRules(for: profile).utf8)) as? [[String: Any]])
        #expect(rules.count == 2)
        let trigger = try #require(rules[1]["trigger"] as? [String: String])
        let pattern = try #require(trigger["url-filter"])
        #expect("http://\(host):8080/file".range(of: pattern, options: .regularExpression) != nil)
        #expect("http://\(host):8081/file".range(of: pattern, options: .regularExpression) == nil)
        #expect("http://other.example.test:8080/file".range(of: pattern, options: .regularExpression) == nil)
    }

}
