import Foundation
import Testing
@testable import DSHApp

// Pure-token parsing (mirrors Android TokenUrlTest). This suite must not depend on Keychain.
@Suite("TokenURL")
struct TokenURLTests {
    @Test func parseSplitsCredentialParam() throws {
        let parsed = try #require(TokenURL.parse("https://dsh.example.com:8443/ui/?token=abc123"))
        #expect(parsed.baseURL == "https://dsh.example.com:8443/ui/")
        #expect(parsed.credentialParamName == "token")
        #expect(parsed.token == "abc123")
    }
    @Test func parseRejectsDuplicateToken() {
        #expect(TokenURL.parse("https://example.com/?token=a&token=b") == nil)
    }
    @Test func parsePercentAndPlusDecoding() throws {
        let parsed = try #require(TokenURL.parse("https://example.com/?token=a%2Fb+c"))
        #expect(parsed.token == "a/b c")
    }
    @Test func parseRoundTripsEncodedToken() throws {
        // Our own encoder (RFC 3986) plus decoder round-trip; '+' means literal plus.
        let parsed = try #require(TokenURL.parse("https://example.com/?token=%2Fa%20b"))
        #expect(parsed.token == "/a b")
        #expect(TokenURL.assemble(parsed.baseURL, "token", "/a b") == "https://example.com/?token=%2Fa%20b")
    }
    @Test func parseStripsFragmentAndUserInfo() {
        #expect(TokenURL.parse("https://u:p@example.com/#tokensecret") == nil)
        #expect(TokenURL.parse("https://example.com/#tokensecret")?.baseURL == "https://example.com/")
    }
    @Test func parseKeepsPathPrefixAndOtherQuery() throws {
        let parsed = try #require(TokenURL.parse("https://example.com/ui/?foo=bar&token=abc&baz=qux"))
        #expect(parsed.baseURL == "https://example.com/ui/?foo=bar&baz=qux")
        #expect(parsed.token == "abc")
    }
    @Test func parseNormalizesEmptyPath() throws {
        #expect(try #require(TokenURL.parse("https://example.com?token=t")).baseURL == "https://example.com/")
    }
    @Test func parseRejectsInvalidEscapes() {
        #expect(TokenURL.parse("https://example.com/?token=100%") == nil)
        #expect(TokenURL.parse("https://example.com/?toke%n=x") == nil)
    }
    @Test func parseRejectsNonHttpGarbageAndBadPort() {
        #expect(TokenURL.parse("ftp://example.com/?token=t") == nil)
        #expect(TokenURL.parse("not a url") == nil)
        #expect(TokenURL.parse("") == nil)
        #expect(TokenURL.parse("https://example.com:99999/") == nil)
        #expect(TokenURL.parse("https://exa mple.com/?token=t") == nil)
    }
    @Test func parseURLWithoutToken() throws {
        let parsed = try #require(TokenURL.parse("https://example.com/ui/"))
        #expect(parsed.credentialParamName == nil)
        #expect(parsed.token == nil)
    }
    @Test func assembleRebuildsLaunchURL() {
        #expect(TokenURL.assemble("https://example.com/ui/", "token", "a b&c") == "https://example.com/ui/?token=a%20b%26c")
        #expect(TokenURL.assemble("https://example.com/ui/?foo=1", "token", "t") == "https://example.com/ui/?foo=1&token=t")
    }
    @Test func assembleRejectsBrokenBase() {
        #expect(TokenURL.assemble("https://ex ample.com/", "token", "t") == "")
    }
    @Test func parseAssembleRoundTrip() throws {
        let original = "https://dsh.example.com:8443/ui/?token=abc123"
        let parsed = try #require(TokenURL.parse(original))
        #expect(TokenURL.assemble(parsed.baseURL, parsed.credentialParamName, parsed.token) == original)
    }
    @Test func originNormalizesPorts() {
        #expect(TokenURL.origin("https://example.com/") == "https://example.com:443")
        #expect(TokenURL.origin("http://example.com:80/x") == "http://example.com:80")
        #expect(TokenURL.origin("https://example.com:8443/ui/") == "https://example.com:8443")
    }
    @Test func safeExternalStripsCredentialCopies() {
        let safe = TokenURL.safeExternal(URL(string: "https://docs.example.com/guide"), token: "abc123")
        #expect(safe?.absoluteString == "https://docs.example.com/guide")
        let withToken = URL(string: "https://docs.example.com/?token=abc123")
        let withCopy = URL(string: "https://docs.example.com/?other=abc123")
        let js = URL(string: "javascript:alert(1)")
        #expect(TokenURL.safeExternal(withToken, token: "abc123") == nil)
        #expect(TokenURL.safeExternal(withCopy, token: "abc123") == nil)
        #expect(TokenURL.safeExternal(js, token: nil) == nil)
    }
    @Test func sensitiveParametersNeverBecomePublicAddresses() throws {
        let parsed = try #require(TokenURL.parse("https://example.com/ui/?TOKEN=start&access_token=secret&password=p&code=c&view=compact"))
        #expect(parsed.token == "start")
        #expect(parsed.baseURL == "https://example.com/ui/?view=compact")
        #expect(TokenURL.parse("https://example.com/?token=a&TOKEN=b") == nil)
        let external = TokenURL.safeExternal(URL(string: "https://docs.example.com/?access_token=secret&code=c&view=compact"), token: "start")
        #expect(external?.absoluteString == "https://docs.example.com/?view=compact")
    }

}
