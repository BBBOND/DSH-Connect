import Testing
@testable import DSHApp

@Suite("Credential editing")
struct CredentialEditPolicyTests {
    @Test func unchangedCredentialStaysWithSameOrigin() throws {
        let token = try CredentialEditPolicy.resolve(originalURL: "https://old.example.com/ui/", originalToken: "fixture-old",
                                                     destinationURL: "https://OLD.example.com/other/", tokenText: "fixture-old",
                                                     tokenEdited: false, explicitlyCleared: false)
        #expect(token == "fixture-old")
    }

    @Test func prefilledCredentialCannotFollowChangedOrigin() {
        #expect(throws: CredentialEditError.replacementRequiredForNewOrigin) {
            try CredentialEditPolicy.resolve(originalURL: "https://old.example.com/", originalToken: "fixture-old",
                                             destinationURL: "https://new.example.com/", tokenText: "fixture-old",
                                             tokenEdited: false, explicitlyCleared: false)
        }
    }

    @Test func changedPortAlsoRequiresExplicitReplacement() {
        #expect(throws: CredentialEditError.replacementRequiredForNewOrigin) {
            try CredentialEditPolicy.resolve(originalURL: "https://old.example.com:8443/", originalToken: "fixture-old",
                                             destinationURL: "https://old.example.com:9443/", tokenText: "fixture-old",
                                             tokenEdited: false, explicitlyCleared: false)
        }
    }

    @Test func explicitReplacementMayBeUsedWithNewOrigin() throws {
        let token = try CredentialEditPolicy.resolve(originalURL: "https://old.example.com/", originalToken: "fixture-old",
                                                     destinationURL: "https://new.example.com/", tokenText: "fixture-new",
                                                     tokenEdited: true, explicitlyCleared: false)
        #expect(token == "fixture-new")
    }

    @Test func blankFieldKeepsOldTokenOnlyForSameOrigin() throws {
        let token = try CredentialEditPolicy.resolve(originalURL: "https://old.example.com/", originalToken: "fixture-old",
                                                     destinationURL: "https://old.example.com/", tokenText: "",
                                                     tokenEdited: true, explicitlyCleared: false)
        #expect(token == "fixture-old")
    }

    @Test func blankTypedTokenDoesNotImplicitlyClearAcrossOrigins() {
        #expect(throws: CredentialEditError.replacementRequiredForNewOrigin) {
            try CredentialEditPolicy.resolve(originalURL: "https://old.example.com/", originalToken: "fixture-old",
                                             destinationURL: "https://new.example.com/", tokenText: "",
                                             tokenEdited: true, explicitlyCleared: false)
        }
    }

    @Test func explicitClearDoesNotSendOldTokenToNewOrigin() throws {
        let token = try CredentialEditPolicy.resolve(originalURL: "https://old.example.com/", originalToken: "fixture-old",
                                                     destinationURL: "https://new.example.com/", tokenText: "",
                                                     tokenEdited: true, explicitlyCleared: true)
        #expect(token == nil)
    }

    @Test func newTokenAfterClearIsSavedAsReplacement() throws {
        let token = try CredentialEditPolicy.resolve(originalURL: "https://old.example.com/", originalToken: "fixture-old",
                                                     destinationURL: "https://old.example.com/", tokenText: "fixture-new",
                                                     tokenEdited: true, explicitlyCleared: false)
        #expect(token == "fixture-new")
    }

    @Test func draftKeepsClearIntentButExpandingSettingsIsNotDirty() {
        let baseline = BindDraft(url: "https://old.example.com/", token: "fixture-old", name: "NAS", makeDefault: false)
        var expanded = baseline
        expanded.advancedExpanded = true
        #expect(expanded.hasSameContent(as: baseline))
        var cleared = baseline
        cleared.token = ""
        cleared.tokenCleared = true
        #expect(!cleared.hasSameContent(as: baseline))
        let restored = cleared
        #expect(restored.tokenCleared)
    }
}
