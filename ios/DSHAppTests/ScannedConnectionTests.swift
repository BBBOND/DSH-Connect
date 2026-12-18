import Foundation
import Testing
@testable import DSHApp

@MainActor
struct ScannedConnectionTests {
    @Test func splitsLaunchCredentialsAndSanitizesTheSavedAddress() throws {
        let profile = try ScannedConnection.makeProfile("https://EXAMPLE.com/ui/?token=fixture%2Bkey&view=chat&password=discard#discard")
        #expect(profile.baseUrl == "https://example.com/ui/?view=chat")
        #expect(profile.token == "fixture+key")
        #expect(profile.name == ConnectionProfile.scanName(profile.id))
        #expect(!profile.name.contains("example.com"))
        #expect(!profile.allowsHTTP)
    }

    @Test func hidingLegacyNamesDoesNotRewriteStoredNames() {
        for host in ["example.com", "192.0.2.10", "[2001:db8::1]"] {
            var profile = ConnectionProfile(name: host.uppercased(), baseUrl: "http://\(host):8080/")
            #expect(profile.privateTitle == ConnectionProfile.scanName(profile.id))
            #expect(profile.name == host.uppercased())
            profile.name = "Work"
            #expect(profile.privateTitle == "Work")
        }
    }

    @Test(arguments: ["not a link", "https://example.com/", "https://example.com/?token=", "https://example.com/?token=a&TOKEN=b", "file:///tmp/a?token=a", "https://user:pass@example.com/?token=a"])
    func refusesInvalidOrUnsupportedCodes(_ raw: String) {
        #expect(throws: (any Error).self) { try ScannedConnection.makeProfile(raw) }
    }

    @Test(arguments: ["192.168.2.10", "example.com", "8.8.8.8", "[2001:db8::1]"])
    func savesAnyHTTPWithoutGrantingCleartextConsent(_ host: String) throws {
        let repository = ProfileRepository(load: { .empty }, save: { _ in })
        let result = try repository.importScannedConnection("http://\(host)/ui/?token=fixture")
        #expect(result.created && result.requiresHTTPConsent)
        #expect(!result.profile.allowsHTTP)
        #expect(repository.defaultProfile == nil)
    }

    @Test func repeatScanKeepsExistingPreferencesAndDoesNotWriteAgain() throws {
        var saved = 0
        var original = ConnectionProfile(name: "My server", baseUrl: "https://example.com/ui/", token: "fixture")
        original.favorite = true; original.desktopSite = true
        let repository = ProfileRepository(load: { ConnectionVault(profiles: [original], defaultProfileID: original.id) }, save: { _ in saved += 1 })
        let result = try repository.importScannedConnection("https://example.com/ui/?token=fixture")
        #expect(!result.created && result.profile.id == original.id)
        #expect(result.profile.isFavorite && result.profile.usesDesktopSite)
        #expect(repository.defaultProfile?.id == original.id)
        #expect(saved == 0 && repository.profiles.count == 1)
    }

    @Test func distinctCredentialsCreateAnIndependentProfile() throws {
        let original = ConnectionProfile(name: "Existing", baseUrl: "https://example.com/", token: "old-fixture")
        let repository = ProfileRepository(load: { ConnectionVault(profiles: [original]) }, save: { _ in })
        let result = try repository.importScannedConnection("https://example.com/?token=new-fixture")
        #expect(result.created && result.profile.id != original.id)
        #expect(repository.profiles.count == 2)
        #expect(repository.profiles.first?.token == "old-fixture")
        #expect(repository.defaultProfile == nil)
    }

    @Test func aFailedSaveDoesNotPublishTheNewConnection() {
        enum Failure: Error { case disk }
        let repository = ProfileRepository(load: { .empty }, save: { _ in throw Failure.disk })
        #expect(throws: (any Error).self) { try repository.importScannedConnection("https://example.com/?token=fixture") }
        #expect(repository.profiles.isEmpty)
    }
}
