import Foundation
import Testing
@testable import DSHApp

@MainActor
struct ScannedConnectionTests {
    @Test func splitsLaunchCredentialsAndSanitizesTheSavedAddress() throws {
        let profile = try ScannedConnection.makeProfile("https://EXAMPLE.com/ui/?token=fixture%2Bkey&view=chat&password=discard#discard")
        #expect(profile.baseUrl == "https://example.com/ui/?view=chat")
        #expect(profile.token == "fixture+key")
        #expect(profile.name == "example.com")
        #expect(!profile.allowsPrivateHTTP)
    }

    @Test(arguments: ["not a link", "https://example.com/", "https://example.com/?token=", "https://example.com/?token=a&TOKEN=b", "file:///tmp/a?token=a", "https://user:pass@example.com/?token=a", "http://example.com/?token=a"])
    func refusesInvalidOrUnsupportedCodes(_ raw: String) {
        #expect(throws: (any Error).self) { try ScannedConnection.makeProfile(raw) }
    }

    @Test func savesPrivateHTTPWithoutGrantingCleartextConsent() throws {
        let repository = ProfileRepository(load: { .empty }, save: { _ in })
        let result = try repository.importScannedConnection("http://192.168.2.10/ui/?token=fixture")
        #expect(result.created && result.requiresPrivateHTTPConsent)
        #expect(!result.profile.allowsPrivateHTTP)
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
