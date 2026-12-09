import Foundation
import Testing
@testable import DSHApp

struct ReleaseUpdateTests {
    @Test func updateRequestHasNoWorkspaceCredentials() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [ReleaseFixtureProtocol.self]
        let update = try await ReleaseUpdate.latest(configuration: config)
        #expect(update.tag == "v1.0.0")
    }
    @Test(arguments: ["http-error", "oversized"])
    func updateRejectsErrorAndUnboundedResponse(_ scenario: String) async {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [ReleaseFixtureProtocol.self]
        config.httpAdditionalHeaders = ["X-Fixture-Case": scenario]
        await #expect(throws: URLError.self) { try await ReleaseUpdate.latest(configuration: config) }
    }
    @Test func stableVersionsCompareNumerically() {
        #expect(ReleaseUpdate.isNewer("v0.10.0", than: "0.9.9"))
        #expect(!ReleaseUpdate.isNewer("v0.6.15", than: "0.6.15"))
        #expect(!ReleaseUpdate.isNewer("v0.6.14", than: "0.6.15"))
        #expect(!ReleaseUpdate.isNewer("v1.0.0-beta", than: "0.6.15"))
    }
    @Test func releasePagesAreRestrictedToThisRepository() throws {
        func json(_ page: String) -> Data {
            Data("{\"tag_name\":\"v1.0.0\",\"html_url\":\"\(page)\",\"draft\":false,\"prerelease\":false}".utf8)
        }
        let valid = try ReleaseUpdate.parse(json("https://github.com/BBBOND/DSH-Connect/releases/tag/v1.0.0"))
        #expect(valid.tag == "v1.0.0")
        #expect(throws: (any Error).self) { try ReleaseUpdate.parse(json("https://evil.example/BBBOND/DSH-Connect/releases/tag/v1.0.0")) }
        #expect(throws: (any Error).self) { try ReleaseUpdate.parse(json("https://github.com/other/repo/releases/tag/v1.0.0")) }
    }
    @Test func diagnosticsContainNoConnectionDataInputs() {
        let report = AppDiagnostics.report(version: "1", system: "27", device: "iPhone", network: "Wi-Fi", count: 2)
        #expect(report.contains("已保存连接数：2") || report.contains("Saved connections: 2"))
        #expect(!report.contains("https://"))
        #expect(!report.contains("sid="))
    }
}

private final class ReleaseFixtureProtocol: URLProtocol {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        guard request.value(forHTTPHeaderField: "Cookie") == nil,
              request.value(forHTTPHeaderField: "Authorization") == nil else {
            client?.urlProtocol(self, didFailWithError: URLError(.userAuthenticationRequired)); return
        }
        let scenario = request.value(forHTTPHeaderField: "X-Fixture-Case")
        let response = HTTPURLResponse(url: request.url!, statusCode: scenario == "http-error" ? 403 : 200,
                                       httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        let data = scenario == "oversized" ? Data(repeating: 65, count: 524_289) :
            Data(#"{"tag_name":"v1.0.0","html_url":"https://github.com/BBBOND/DSH-Connect/releases/tag/v1.0.0","draft":false,"prerelease":false}"#.utf8)
        client?.urlProtocol(self, didLoad: data)
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
