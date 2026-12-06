import XCTest
import Network
import Security
import CryptoKit
import Darwin

/// 真实 WKWebView 核心流程（specs/web-view-hosting + specs/token-validation + 10.1）：
/// 本地 TLS fixture（自签名证书，仅测试用）模拟 DSH 入口：303 交换并 Set-Cookie、携带 cookie 200、
/// 无 cookie 401、403 栅栏，以及未信任证书的指纹确认流程。
final class WebViewUITests: XCTestCase {
    // 工作台控件可自动贴边收起，先从手柄唤出再操作。
    private func openMenu(_ app: XCUIApplication) {
        revealWebControls(app)
        let button = app.buttons["webMenu"]
        button.tap()
    }

    private func menuItem(_ app: XCUIApplication, _ id: String) {
        let button = app.buttons[id]
        if button.waitForExistence(timeout: 5) {
            XCTAssertTrue(button.isEnabled, "菜单项 \(id) 应随 WebKit 当前状态更新")
            button.tap(); return
        }
        let item = app.menuItems[id]
        XCTAssertTrue(item.waitForExistence(timeout: 5), "菜单项 \(id) 不存在")
        item.tap()
    }

    private func goHome(_ app: XCUIApplication) {
        revealWebControls(app)
        app.buttons["workspaceBack"].tap()
    }

    override func setUpWithError() throws { continueAfterFailure = false }

    private func seedJSON(port: UInt16, fingerprint: String?) -> String {
        var dict: [String: Any] = ["name": "Fixture", "baseUrl": "http://127.0.0.1:\(port)/ui/", "token": "fixture-token", "makeDefault": true]
        if fingerprint != nil { dict["baseUrl"] = "https://127.0.0.1:\(port)/ui/" }
        if let fingerprint { dict["fingerprint"] = fingerprint }
        let data = try! JSONSerialization.data(withJSONObject: dict)
        return String(data: data, encoding: .utf8)!
    }
    private func launch(seeded port: UInt16, fingerprint: String?) -> XCUIApplication {
        let app = testApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = seedJSON(port: port, fingerprint: fingerprint)
        app.launch()
        return app
    }
    private func fixtureFingerprint() -> String {
        let url = Bundle(for: FixtureServer.self).url(forResource: "cert", withExtension: "der")!
        let data = try! Data(contentsOf: url)
        return SHA256.hash(data: data).map { String(format: "%02X", $0) }.joined(separator: ":")
    }

    private func launchHTTP(seeded port: UInt16) -> XCUIApplication {
        let app = testApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = "{\"name\":\"PlainHTTP\",\"baseUrl\":\"http://127.0.0.1:\(port)/ui/\",\"token\":\"fixture-token\",\"makeDefault\":true}"
        app.launch()
        return app
    }

    /// 明文 http 内网部署（ATS 窄豁免：仅本地网络 + WebContent，TLS 校验仍默认拒绝）。
    func testPlainHTTPLocalDeploymentLoads() throws {
        let server = try FixtureServer(mode: .exchange, useTLS: false); try server.start()
        let app = launchHTTP(seeded: server.port)
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 30), "http 本地部署应可直接加载")
        XCTAssertFalse(app.alerts["信任此连接的证书？"].exists)
        server.stop()
    }

    func testVPNProfilesWaitForTunnelBeforeSendingCredentials() throws {
        let server = try FixtureServer(mode: .exchange, useTLS: false)
        try server.start()
        defer { server.stop() }
        for (mode, name) in [("tailscale", "Tailscale"), ("wireGuard", "WireGuard")] {
            let app = testApplication()
            app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
            app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = """
            {"name":"VPN fixture","baseUrl":"http://127.0.0.1:\(server.port)/ui/","token":"fixture-token","makeDefault":true,"connectionMode":"\(mode)"}
            """
            app.launch()
            XCTAssertTrue(app.staticTexts["通过 \(name) 连接"].waitForExistence(timeout: 15), name)
            XCTAssertFalse(app.webViews.firstMatch.exists)
            XCTAssertTrue(server.requests.isEmpty, "VPN 尚未就绪时不能发送启动请求")
            app.terminate()
        }
    }

    func testUntrustedTLSIsRejectedWithoutSendingCredentials() throws {
        let server = try FixtureServer(mode: .exchange, useTLS: true); try server.start(); defer { server.stop() }
        let app = launch(seeded: server.port, fingerprint: fixtureFingerprint())
        XCTAssertTrue(app.staticTexts["webBanner"].waitForExistence(timeout: 20))
        XCTAssertFalse(app.alerts["信任此连接的证书？"].exists)
        XCTAssertFalse(app.webViews.staticTexts["DSH_OK"].exists)
        XCTAssertTrue(server.requests.isEmpty, "旧指纹也不能绕过 TLS 校验发送凭据")
    }

    func testPasswordChallengeDoesNotReplaySavedToken() throws {
        let server = try FixtureServer(mode: .password); try server.start(); defer { server.stop() }
        let app = launch(seeded: server.port, fingerprint: nil)
        XCTAssertTrue(app.staticTexts["webBanner"].waitForExistence(timeout: 20))
        XCTAssertFalse(app.buttons["rebindAction"].exists)
        XCTAssertTrue(server.requests.allSatisfy { !$0.contains("token=") && !$0.lowercased().contains("authorization:") })
    }

    func testHistoryBackRefreshAndExitAtRoot() throws {
        let server = try FixtureServer(mode: .exchange); try server.start(); defer { server.stop() }
        let app = launch(seeded: server.port, fingerprint: nil)
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 30))
        app.webViews.links["SECOND_PAGE"].tap()
        XCTAssertTrue(app.webViews.staticTexts["DSH_SECOND"].waitForExistence(timeout: 15))
        let before = server.requests.count
        let exchanges = server.requests.filter { $0.contains("GET /ui/?token=") }.count
        openMenu(app); menuItem(app, "refreshWeb")
        let refresh = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in server.requests.count > before }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [refresh], timeout: 10), .completed)
        XCTAssertEqual(server.requests.filter { $0.contains("GET /ui/?token=") }.count, exchanges)
        XCTAssertTrue(server.requests.last?.contains("GET /ui/second ") == true)
        openMenu(app); menuItem(app, "webBack")
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 15))
        goHome(app)
        XCTAssertTrue(app.staticTexts["Fixture"].waitForExistence(timeout: 15), "历史起点后返回应退出 WebView")
    }

    func testExternalLinksBlockCredentialsAndOpenSafeLinkOutsideWebView() throws {
        let external = try FixtureServer(mode: .external, useTLS: false); try external.start(); defer { external.stop() }
        let server = try FixtureServer(mode: .exchange, externalPort: external.port); try server.start(); defer { server.stop() }
        let app = launch(seeded: server.port, fingerprint: nil)
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 30))
        app.webViews.links["UNSAFE_EXTERNAL"].tap()
        XCTAssertTrue(app.staticTexts["webBanner"].waitForExistence(timeout: 5))
        XCTAssertTrue(external.requests.isEmpty, "含 token 的跨源链接不得发往外部")
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].exists)
        app.webViews.links["SAFE_EXTERNAL"].tap()
        let opened = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in !external.requests.isEmpty }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [opened], timeout: 20), .completed)
        XCTAssertTrue(external.requests.allSatisfy { !$0.lowercased().contains("token=") && !$0.lowercased().contains("cookie: sid=fx") })
        app.activate()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 10), "系统浏览器打开外链后 App 页面必须保留")
        XCTAssertFalse(app.webViews.staticTexts["EXTERNAL_OK"].exists)
    }

    func testSwitchingConnectionsPreservesIndependentCookieSnapshots() throws {
        let first = try FixtureServer(mode: .exchange, cookieValue: "session-a")
        let second = try FixtureServer(mode: .exchange, cookieValue: "session-b")
        try first.start(); try second.start()
        defer { first.stop(); second.stop() }
        let app = testApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = """
        [{"name":"Cookie A","baseUrl":"http://127.0.0.1:\(first.port)/ui/","token":"fixture-token","makeDefault":true},
         {"name":"Cookie B","baseUrl":"http://127.0.0.1:\(second.port)/ui/","token":"fixture-token","makeDefault":false}]
        """
        app.launch()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 20))
        let exchanges = first.requests.filter { $0.contains("GET /ui/?token=") }.count
        goHome(app)
        app.buttons["open_Cookie B"].tap()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 20))
        goHome(app)
        app.buttons["open_Cookie A"].tap()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 20))
        XCTAssertEqual(first.requests.filter { $0.contains("GET /ui/?token=") }.count, exchanges)
        XCTAssertTrue(first.requests.last?.contains("sid=session-a") == true)
        XCTAssertFalse(first.requests.contains { $0.contains("sid=session-b") })
        XCTAssertFalse(second.requests.contains { $0.contains("sid=session-a") })
    }

    func testEntry401ShowsRebindBanner() throws {
        let server = try FixtureServer(mode: .unauthorized); try server.start()
        let app = launch(seeded: server.port, fingerprint: nil)
        let banner = app.staticTexts["webBanner"]
        XCTAssertTrue(banner.waitForExistence(timeout: 30), "入口 401 应显示提示条")
        XCTAssertTrue(banner.label.contains("重新绑定") || banner.label.contains("无法登录"))
        XCTAssertTrue(app.buttons["rebindAction"].waitForExistence(timeout: 5), "应提供重新绑定操作")
        server.stop()
    }

    func testEntry403ShowsProxyBannerWithoutRebind() throws {
        let server = try FixtureServer(mode: .blocked); try server.start()
        let app = launch(seeded: server.port, fingerprint: nil)
        let banner = app.staticTexts["webBanner"]
        XCTAssertTrue(banner.waitForExistence(timeout: 30))
        XCTAssertTrue(banner.label.contains("栅栏") || banner.label.contains("代理"))
        XCTAssertFalse(app.buttons["rebindAction"].exists, "403 不得判定为 token 失效")
        server.stop()
    }

    func testSessionSnapshotRestoredOnNextLaunch() throws {
        let server = try FixtureServer(mode: .exchange); try server.start()
        let app = launch(seeded: server.port, fingerprint: nil)
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 30))
        app.terminate()
        let tokenRequestsBefore = server.requests.filter { $0.lowercased().contains("get /ui/?token=") }.count
        app.launchEnvironment.removeValue(forKey: "DSH_TEST_VAULT_RESET")
        app.launch()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 30))
        let tokenRequests = server.requests.filter { $0.lowercased().contains("get /ui/?token=") }
        XCTAssertEqual(tokenRequests.count, tokenRequestsBefore, "有效 Cookie 冷启动不得重放令牌")
        XCTAssertTrue(server.requests.last?.lowercased().contains("cookie: sid=fx") == true, "应恢复加密 Cookie 快照")
        server.stop()
    }

    func testPrivateHTTPCookieSurvivesRepeatedColdStartsWithoutTokenReplay() throws {
        let server = try FixtureServer(mode: .deviceExchange)
        try server.start(); defer { server.stop() }
        let address = try XCTUnwrap(FixtureServer.wifiIPv4Address(), "此真机回归需要 iPhone 已连接 Wi-Fi")
        let app = testApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = """
        {"name":"LAN HTTP fixture","baseUrl":"http://\(address):\(server.port)/","token":"fixture-token","makeDefault":true,"allowPrivateHttp":true}
        """
        app.launch()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 20))
        revealWebControls(app)
        let exchanges = server.requests.filter { $0.contains("GET /?token=") }.count
        XCTAssertEqual(exchanges, 1)
        // Cold starts must use the encrypted Cookie, not hide restore errors by exchanging again.
        server.setDeviceTokenAccepted(false)
        app.launchEnvironment.removeValue(forKey: "DSH_TEST_VAULT_RESET")
        for _ in 0..<3 {
            app.terminate()
            app.launch()
            XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 15), "普通局域网 HTTP Cookie 在冷启动后仍应可用")
            XCTAssertFalse(app.buttons["rebindAction"].exists)
            XCTAssertEqual(server.requests.filter { $0.contains("GET /?token=") }.count, exchanges)
            XCTAssertTrue(server.requests.last?.contains("dshctl_session=fx") == true)
        }
    }

    func testPrivateHTTPRepairsLegacySecureSnapshotUsingSavedToken() throws {
        let server = try FixtureServer(mode: .deviceExchange)
        try server.start(); defer { server.stop() }
        let address = try XCTUnwrap(FixtureServer.wifiIPv4Address())
        var seed: [String: Any] = ["name": "Legacy HTTP fixture", "baseUrl": "http://\(address):\(server.port)/", "token": "fixture-token", "makeDefault": true, "allowPrivateHttp": true]
        seed["cookies"] = [["name": "dshctl_session", "value": "legacy-fixture", "domain": address, "path": "/", "secure": true, "httpOnly": true]]
        let app = testApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = String(decoding: try JSONSerialization.data(withJSONObject: seed), as: UTF8.self)
        app.launch()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 20))
        XCTAssertTrue(server.requests.allSatisfy { !$0.contains("legacy-fixture") }, "旧 Secure 凭据不能降级发往 HTTP")
        XCTAssertEqual(server.requests.filter { $0.contains("GET /?token=") }.count, 1)
        revealWebControls(app)
        server.setDeviceTokenAccepted(false)
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "DSH_TEST_VAULT_RESET")
        app.launch()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 15), "修复后的普通 Cookie 必须再次持久化")
        XCTAssertEqual(server.requests.filter { $0.contains("GET /?token=") }.count, 1)
    }

    func testEditingProfileRebuildsSessionAndReExchangesToken() throws {
        let server = try FixtureServer(mode: .exchange); try server.start()
        let app = launch(seeded: server.port, fingerprint: nil)
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 30))
        let firstTokenRequests = server.requests.filter { $0.lowercased().contains("get /ui/?token=") }.count
        goHome(app)
        let inlineEdit = !app.buttons["menuRow_Fixture"].exists
        if !inlineEdit {
            app.buttons["menuRow_Fixture"].tap()
            let edit = app.buttons["edit_Fixture"]
            XCTAssertTrue(edit.waitForExistence(timeout: 8)); edit.tap()
        } else {
            app.staticTexts["Fixture"].firstMatch.tap()
            let edit = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'detailEdit_'")).firstMatch
            XCTAssertTrue(edit.waitForExistence(timeout: 8)); edit.tap()
        }
        let clearToken = app.buttons["clearToken"]
        XCTAssertTrue(clearToken.waitForExistence(timeout: 5)); clearToken.tap()
        let replacement = app.secureTextFields["tokenField"]
        XCTAssertTrue(replacement.waitForExistence(timeout: 5)); replacement.tap()
        replacement.typeText("fixture-updated\n")
        let name = app.textFields["nameField"]; XCTAssertTrue(name.waitForExistence(timeout: 5))
        app.scrollViews["formScroll"].swipeUp()
        name.tap(); name.typeText("Renamed")
        app.buttons["saveProfile"].tap()
        // 内屏保存先回详情；显式打开后验证旧会话不会掩盖配置更新。
        if inlineEdit {
            let open = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'detailOpen_'")).firstMatch
            XCTAssertTrue(open.waitForExistence(timeout: 20)); open.tap()
        }
        // Push 保存会重建会话；内屏也必须在重新打开时使用最新配置。
        revealWebControls(app)
        let tokenRequests = server.requests.filter { $0.lowercased().contains("get /ui/?token=") }
        XCTAssertGreaterThan(tokenRequests.count, firstTokenRequests, "编辑后应重新交换 token")
        XCTAssertTrue(tokenRequests.last?.lowercased().contains("cookie: sid=fx") == false, "重建会话时不得复用上一会话 cookie")
        server.stop()
    }
}

/// 极简 TLS HTTP/1.1 fixture（本地回环，不测试 DSH 服务本身）。
final class FixtureServer: @unchecked Sendable {
    enum Mode { case exchange, deviceExchange, unauthorized, blocked, external, password, downloads, controls }
    let mode: Mode
    let externalPort: UInt16?
    let cookieValue: String
    private let listener: NWListener
    private let queue = DispatchQueue(label: "fixture.server")
    private var recordedRequests: [String] = []
    private var acceptsDeviceToken = true
    var requests: [String] { queue.sync { recordedRequests } }
    func setDeviceTokenAccepted(_ accepted: Bool) { queue.sync { acceptsDeviceToken = accepted } }
    var port: UInt16 { listener.port?.rawValue ?? 0 }

    /// Loopback is a special trustworthy context in WebKit; use Wi-Fi to test HTTP Cookie rules.
    static func wifiIPv4Address() -> String? {
        var interfaces: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&interfaces) == 0 else { return nil }
        defer { freeifaddrs(interfaces) }
        var cursor = interfaces
        while let current = cursor {
            defer { cursor = current.pointee.ifa_next }
            guard String(cString: current.pointee.ifa_name) == "en0",
                  let address = current.pointee.ifa_addr, address.pointee.sa_family == UInt8(AF_INET) else { continue }
            var hostname = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(address, socklen_t(address.pointee.sa_len), &hostname, socklen_t(hostname.count), nil, 0, NI_NUMERICHOST) == 0 else { continue }
            return String(cString: hostname)
        }
        return nil
    }

    init(mode: Mode, useTLS: Bool = false, externalPort: UInt16? = nil, cookieValue: String = "fx") throws {
        self.mode = mode
        self.externalPort = externalPort
        self.cookieValue = cookieValue
        let params: NWParameters
        if useTLS {
            let bundle = Bundle(for: FixtureServer.self)
            let p12 = try Data(contentsOf: bundle.url(forResource: "server", withExtension: "p12")!)
            var items: CFArray?
            let status = SecPKCS12Import(p12 as CFData, [kSecImportExportPassphrase as String: "fixture"] as CFDictionary, &items)
            guard status == errSecSuccess, let dicts = items as? [[String: Any]], let identity = dicts.first?[kSecImportItemIdentity as String] else {
                throw NSError(domain: "FixtureServer", code: 2)
            }
            let tls = NWProtocolTLS.Options()
            sec_protocol_options_set_local_identity(tls.securityProtocolOptions, sec_identity_create(identity as! SecIdentity)!)
            params = NWParameters(tls: tls, tcp: NWProtocolTCP.Options())
        } else {
            params = NWParameters.tcp
        }
        params.allowLocalEndpointReuse = true
        listener = try NWListener(using: params, on: .any)
    }
    func start() throws {
        listener.newConnectionHandler = { [weak self] connection in
            guard let self else { return }
            connection.start(queue: self.queue)
            connection.receive(minimumIncompleteLength: 1, maximumLength: 16_384) { data, _, _, _ in
                guard let data, let text = String(data: data, encoding: .utf8) else { connection.cancel(); return }
                let first = text.components(separatedBy: "\r\n").first ?? ""
                let headers = text.lowercased()
                self.recordedRequests.append(first + "\n" + text)
                let response: String
                switch self.mode {
                case .deviceExchange:
                    // Match dshctl: only root token exchange, relative redirect, Strict cookie.
                    if first.contains("GET /?token=fixture-token ") && self.acceptsDeviceToken {
                        response = "HTTP/1.1 303 See Other\r\nLocation: ./\r\nSet-Cookie: dshctl_session=\(self.cookieValue); Path=/; HttpOnly; SameSite=Strict; Max-Age=2592000\r\nCache-Control: no-store\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    } else if headers.contains("cookie: dshctl_session=\(self.cookieValue)") {
                        let body = "<html><body>DSH_OK</body></html>"
                        response = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: \(body.utf8.count)\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n\(body)"
                    } else {
                        let body = "Open a DSH URL issued for this device"
                        response = "HTTP/1.1 401 Unauthorized\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: \(body.utf8.count)\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n\(body)"
                    }
                case .external:
                    let body = "<html><body>EXTERNAL_OK</body></html>"
                    response = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: \(body.utf8.count)\r\nConnection: close\r\n\r\n\(body)"
                case .password:
                    response = "HTTP/1.1 401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"fixture\"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                case .blocked:
                    response = "HTTP/1.1 403 Forbidden\r\nContent-Type: text/plain\r\nContent-Length: 7\r\nConnection: close\r\n\r\nblocked"
                case .unauthorized:
                    response = "HTTP/1.1 401 Unauthorized\r\nContent-Type: text/plain\r\nContent-Length: 12\r\nConnection: close\r\n\r\nunauthorized"
                case .exchange, .downloads, .controls:
                    if first.contains("/ui/?token=") {
                        response = "HTTP/1.1 303 See Other\r\nLocation: /ui/\r\nSet-Cookie: sid=\(self.cookieValue); Path=/ui/; HttpOnly\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    } else if self.mode == .downloads && first.contains("GET /ui/cross ") {
                        response = "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:\(self.externalPort ?? 1)/ui/foreign\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    } else if self.mode == .downloads && first.contains("GET /ui/file ") && headers.contains("cookie: sid=\(self.cookieValue)") {
                        let file = "fixture-download"
                        response = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Disposition: attachment; filename=report.txt\r\nContent-Length: \(file.utf8.count)\r\nConnection: close\r\n\r\n\(file)"
                    } else if self.mode == .downloads && first.contains("GET /ui/frame ") {
                        // Inline handlers also resolve document.URL; qualify the global URL constructor.
                        let frame = "<html><body><button onclick=\"var a=document.createElement('a');a.href=window.URL.createObjectURL(new Blob(['frame']));a.download='frame.txt';a.click()\">FRAME_BLOB</button></body></html>"
                        response = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: \(frame.utf8.count)\r\nConnection: close\r\n\r\n\(frame)"
                    } else if headers.contains("cookie: sid=\(self.cookieValue)") {
                        let heading = first.contains("GET /ui/second ") ? "DSH_SECOND" : "DSH_OK"
                        let external = self.externalPort.map { port in
                            "<p><a href='http://127.0.0.1:\(port)/unsafe?token=do-not-forward'>UNSAFE_EXTERNAL</a></p><p><a href='http://127.0.0.1:\(port)/safe'>SAFE_EXTERNAL</a></p>"
                        } ?? ""
                        let downloads = self.mode == .downloads ? """
                        <p><a href='/ui/file' download='report.txt'>DOWNLOAD_HTTP</a></p>
                        <p><a href='/ui/cross' download='cross.txt'>DOWNLOAD_CROSS</a></p>
                        <p><a href='http://127.0.0.1:\(self.externalPort ?? 1)/ui/foreign' download='foreign.txt'>DOWNLOAD_FOREIGN</a></p>
                        <p id='hook-status'>HOOK_PENDING</p><p id='blob-status'>BLOB_PENDING</p>
                        <script>addEventListener('load',function(){document.getElementById('hook-status').textContent=window.__dshBlobDownloadHook?'HOOK_READY':'HOOK_MISSING'});</script>
                        <p><button onclick="var step='anchor';try{var a=document.createElement('a');step='blob';var b=new Blob(['blob-fixture']);step='url';a.href=window.URL.createObjectURL(b);a.download='blob.txt';step='click';a.click();document.getElementById('blob-status').textContent='BLOB_CLICKED'}catch(e){document.getElementById('blob-status').textContent='BLOB_ERROR_'+step+'_'+e.message}">DOWNLOAD_BLOB</button></p>
                        <iframe src='/ui/frame' height='60'></iframe>
                        <p id='frame-status'>WAIT_FRAME</p>
                        <script>addEventListener('message',function(e){if(e.data==='opaque-done')document.getElementById('frame-status').textContent='OPAQUE_FRAME_DONE'});</script>
                        <iframe sandbox='allow-scripts' height='0' srcdoc="&lt;script&gt;try{window.webkit.messageHandlers.dshDownload.postMessage({base64:'bm90IHRydXN0ZWQ=',name:'foreign.txt',type:'text/plain'})}finally{parent.postMessage('opaque-done','*')}&lt;/script&gt;"></iframe>
                        """ : ""
                        let controls = self.mode == .controls ? """
                        <input aria-label='DRAFT_FIELD' style='font-size:16px' inputmode='numeric' autocapitalize='off' autocomplete='off' autocorrect='off'>
                        <button onclick="document.querySelector('input').blur();document.getElementById('web-action').textContent='WEB_CLICKED'">WEB_ACTION</button>
                        <p id='web-action'>WEB_PENDING</p><div style='height:1200px'></div><p>SCROLL_MARKER</p>
                        """ : ""
                        let body = "<html><head><meta name='viewport' content='width=device-width, initial-scale=1'><title>\(heading)</title></head><body><h1>\(heading)</h1><p><a href='/ui/second'>SECOND_PAGE</a></p>\(external)\(downloads)\(controls)</body></html>"
                        response = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: \(body.utf8.count)\r\nConnection: close\r\n\r\n\(body)"
                    } else {
                        response = "HTTP/1.1 401 Unauthorized\r\nContent-Type: text/plain\r\nContent-Length: 12\r\nConnection: close\r\n\r\nunauthorized"
                    }
                }
                connection.send(content: Data(response.utf8), completion: .contentProcessed { _ in connection.cancel() })
            }
        }
        listener.start(queue: queue)
        let deadline = Date().addingTimeInterval(3)
        while port == 0 && Date() < deadline { usleep(50_000) }
        guard port != 0 else { throw NSError(domain: "FixtureServer", code: 1) }
    }
    func stop() { listener.cancel() }
}
