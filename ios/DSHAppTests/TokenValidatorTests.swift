import Foundation
import Testing
@testable import DSHApp

@Suite("Launch & Validation")
struct TokenValidatorTests {
    @Test func classifyStatusMapping() {
        #expect(TokenValidator.classifyStatus(200).kind == .reachable)
        #expect(TokenValidator.classifyStatus(303).kind == .reachable)
        #expect(TokenValidator.classifyStatus(401).kind == .rejected)
        #expect(TokenValidator.classifyStatus(403).kind == .blocked)
        #expect(TokenValidator.classifyStatus(404).kind == .notFound)
        #expect(TokenValidator.classifyStatus(500).kind == .networkUnreachable)
    }

    @Test @MainActor func launchRouteForAllThreeStates() throws {
        let empty = try #require(makeRepo([]))
        #expect(empty.launchRoute == .bind)
        var noDefault = ConnectionVault.empty
        noDefault.upsertProfile(profile("a"))
        let pickerRepo = try #require(makeRepo([profile("a")]))
        #expect(pickerRepo.launchRoute == .picker)
        var withDefault = noDefault
        withDefault.settingDefault("a")
        let webRepo = try #require(makeRepo([profile("a")], vault: withDefault))
        #expect(webRepo.launchRoute == .web("a"))
    }

    @Test func validatorRejectsInvalidURL() async {
        let result = try? await TokenValidator().validate("not a url")
        #expect(result?.kind == .invalidUrl)
    }

    @Test @MainActor func messagesCoverAllKinds() {
        for kind in [ValidationResultKind.reachable, .rejected, .blocked, .notFound, .untrustedTls, .networkUnreachable, .invalidUrl] {
            #expect(!ValidationMessages.text(kind).isEmpty)
        }
    }

    @Test func tlsFingerprintShape() throws {
        #expect(TLSTrust.matches(profile: ConnectionProfile(id: "p", name: "n", baseUrl: "https://e.com/"),
                                 origin: "https://e.com:443", fingerprint: "AA") == false)
        var trusted = ConnectionProfile(id: "p", name: "n", baseUrl: "https://e.com/")
        trusted.trustedOrigin = "https://e.com:443"
        trusted.trustedCertFingerprint = "AA"
        #expect(TLSTrust.matches(profile: trusted, origin: "https://e.com:443", fingerprint: "AA"))
        #expect(TLSTrust.matches(profile: trusted, origin: "https://e.com:8443", fingerprint: "AA") == false)
    }

    private func profile(_ id: String) -> ConnectionProfile {
        ConnectionProfile(id: id, name: id, baseUrl: "https://example.com/", token: "t")
    }
    @MainActor private func makeRepo(_ profiles: [ConnectionProfile], vault: ConnectionVault? = nil) -> ProfileRepository? {
        var state = vault ?? ConnectionVault.empty
        for p in profiles { state.upsertProfile(p) }
        return ProfileRepository(load: { state }, save: { state = $0 })
    }
}
