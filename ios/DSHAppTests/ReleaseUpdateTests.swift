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

    @Test func buildNumberBreaksTiesOnlyWhenPresentInTag() {
        #expect(ReleaseUpdate.isNewer("v0.6.19+27", than: "0.6.18", currentBuild: 18))
        #expect(ReleaseUpdate.isNewer("v0.6.19+27", than: "0.6.19", currentBuild: 26))
        #expect(!ReleaseUpdate.isNewer("v0.6.19+27", than: "0.6.19", currentBuild: 27))
        #expect(!ReleaseUpdate.isNewer("v0.6.19+27", than: "0.6.19", currentBuild: 28))
        #expect(!ReleaseUpdate.isNewer("v0.6.19+27", than: "0.6.19"))
        #expect(!ReleaseUpdate.isNewer("v0.6.19", than: "0.6.19", currentBuild: 1))
        #expect(!ReleaseUpdate.isNewer("v0.6.19+abc", than: "0.6.19", currentBuild: 1))
        let release = ReleaseUpdate(tag: "v0.6.19+27", page: URL(string: "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19%2B27") ?? URL(string: "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19")!)
        #expect(ReleaseUpdate.action(current: "0.6.19", release: release, distribution: .source, currentBuild: 26)
                == .sourceInstructions(tag: "v0.6.19+27", page: release.page))
        #expect(ReleaseUpdate.action(current: "0.6.19", release: release, distribution: .source, currentBuild: 27) == .upToDate)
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
    @Test func sourceBuildOnlyOffersReleaseNotesAndResignHelp() {
        let release = ReleaseUpdate(tag: "v0.6.19", page: URL(string: "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19")!)
        let current = ReleaseUpdateAction.sourceInstructions(tag: "v0.6.19", page: release.page)
        #expect(ReleaseUpdate.action(current: "0.6.18", release: release, distribution: .source) == current)
        #expect(ReleaseUpdate.action(current: "0.6.19", release: release, distribution: .source) == .upToDate)
        #expect(ReleaseUpdate.action(current: "0.7.0", release: release, distribution: .source) == .upToDate)

        let info: [String: Any] = [:]
        #expect(ReleaseDistribution.current(info: info) == .source)
        #expect(ReleaseDistribution.current(info: ["DSHUpdateChannel": "source"]) == .source)
    }

    @Test func configuredOfficialChannelsOpenTheirStoreEntry() {
        let release = ReleaseUpdate(tag: "v0.6.19", page: URL(string: "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19")!)
        let appStore = URL(string: "https://apps.apple.com/app/id1234567890")!
        #expect(ReleaseUpdate.validateOfficialURL(appStore, channel: .appStore))
        #expect(
            ReleaseUpdate.action(current: "0.6.18", release: release, distribution: .appStore(appStore, receiptPresent: true))
                == .openChannel(channel: .appStore, url: appStore)
        )
        let testFlight = URL(string: "https://testflight.apple.com/join/abcdef")!
        #expect(ReleaseUpdate.validateOfficialURL(testFlight, channel: .testFlight))
        #expect(
            ReleaseUpdate.action(current: "0.6.18", release: release, distribution: .testFlight(testFlight, receiptPresent: true))
                == .openChannel(channel: .testFlight, url: testFlight)
        )
        // 没有商店安装凭据时只显示渠道不可用说明，不打开入口。
        #expect(
            ReleaseUpdate.action(current: "0.6.18", release: release, distribution: .appStore(appStore, receiptPresent: false))
                == .channelUnavailable(channel: .appStore, reason: .missingStoreReceipt)
        )
        // 返回或重启后已安装版本达到发布版本即视为已更新。
        #expect(ReleaseUpdate.action(current: "0.6.19", release: release, distribution: .appStore(appStore, receiptPresent: true)) == .upToDate)
    }

    @Test func invalidChannelURLsAreUnavailableAndNeverOpen() {
        let release = ReleaseUpdate(tag: "v0.6.19", page: URL(string: "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19")!)
        for url in [
            "http://apps.apple.com/app/id123",
            "https://evil.example/app/id123",
            "https://apps.apple.com:8443/app/id123",
            "https://user@apps.apple.com/app/id123",
            "https://apps.apple.com/",
            "https://apps.apple.com/app/id123#tab",
        ] {
            let parsed = URL(string: url)!
            #expect(!ReleaseUpdate.validateOfficialURL(parsed, channel: .appStore), "\(url)")
        }
        #expect(!ReleaseUpdate.validateOfficialURL(URL(string: "https://apps.apple.com/app/id1")!, channel: .testFlight))
        #expect(!ReleaseUpdate.validateOfficialURL(URL(string: "https://testflight.apple.com/join/x")!, channel: .appStore))
        #expect(
            ReleaseUpdate.action(current: "0.6.18", release: release, distribution: .appStore(nil, receiptPresent: true))
                == .channelUnavailable(channel: .appStore, reason: .invalidURL)
        )
        #expect(
            ReleaseUpdate.action(current: "0.6.18", release: release, distribution: .testFlight(nil, receiptPresent: true))
                == .channelUnavailable(channel: .testFlight, reason: .invalidURL)
        )
        #expect(
            ReleaseUpdate.action(current: "0.6.18", release: release, distribution: .unavailable)
                == .channelUnavailable(channel: nil, reason: .unknownChannel)
        )
        // Info.plist 配置解析：有效官方入口、缺失/非法入口、凭据证据与未知渠道。
        let receipt = URL(fileURLWithPath: "/fake/StoreKit/receipt")
        #expect(
            ReleaseDistribution.current(info: [
                "DSHUpdateChannel": "appstore",
                "DSHUpdateChannelURL": "https://apps.apple.com/app/id1",
            ], receiptURL: receipt) == .appStore(URL(string: "https://apps.apple.com/app/id1")!, receiptPresent: true)
        )
        #expect(
            ReleaseDistribution.current(info: [
                "DSHUpdateChannel": "appstore",
                "DSHUpdateChannelURL": "https://apps.apple.com/app/id1",
            ], receiptURL: nil) == .appStore(URL(string: "https://apps.apple.com/app/id1")!, receiptPresent: false)
        )
        #expect(
            ReleaseDistribution.current(info: [
                "DSHUpdateChannel": "appstore",
                "DSHUpdateChannelURL": "https://evil.example/app",
            ], receiptURL: receipt) == .appStore(nil, receiptPresent: true)
        )
        #expect(
            ReleaseDistribution.current(info: [
                "DSHUpdateChannel": "testflight",
                "DSHUpdateChannelURL": "https://testflight.apple.com/join/abc",
            ], receiptURL: receipt) == .testFlight(URL(string: "https://testflight.apple.com/join/abc")!, receiptPresent: true)
        )
        #expect(ReleaseDistribution.current(info: ["DSHUpdateChannel": "unknown"]) == .unavailable)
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
