import XCTest
import Network
import Security
import CryptoKit

/// 真实 WKWebView 核心流程（specs/web-view-hosting + specs/token-validation + 10.1）：
/// 本地 TLS fixture（自签名证书，仅测试用）模拟 DSH 入口：303 交换并 Set-Cookie、携带 cookie 200、
/// 无 cookie 401、403 栅栏，以及未信任证书的指纹确认流程。
final class WebViewUITests: XCTestCase {
    // 页面内操作现在放在系统「更多」菜单里（设计 §2.3 C），返回由系统导航栏提供。
    private func openMenu(_ app: XCUIApplication) {
        let button = app.buttons["webMenu"]
        XCTAssertTrue(button.waitForExistence(timeout: 20), "更多菜单应可见")
        button.tap()
    }

    private func menuItem(_ app: XCUIApplication, _ id: String) {
        let button = app.buttons[id]
        if button.waitForExistence(timeout: 5) { button.tap(); return }
        let item = app.menuItems[id]
        XCTAssertTrue(item.waitForExistence(timeout: 5), "菜单项 \(id) 不存在")
        item.tap()
    }

    /// Duo 折叠形态会把导航栏变成侧边工具栏，不能用 navigationBars 取返回键；
    /// 统一走「更多 → 连接主页」，任何形态都可达。
    private func goHome(_ app: XCUIApplication) {
        let back = app.buttons["BackButton"]
        if back.waitForExistence(timeout: 10) { back.tap(); return }
        openMenu(app)
        menuItem(app, "goHome")
    }

    override func setUpWithError() throws { continueAfterFailure = false }

    private func seedJSON(port: UInt16, fingerprint: String?) -> String {
        var dict: [String: Any] = ["name": "Fixture", "baseUrl": "http://127.0.0.1:\(port)/ui/", "token": "fixture-token", "makeDefault": true]
        dict["baseUrl"] = "https://127.0.0.1:\(port)/ui/"
        if let fingerprint { dict["fingerprint"] = fingerprint }
        let data = try! JSONSerialization.data(withJSONObject: dict)
        return String(data: data, encoding: .utf8)!
    }
    private func launch(seeded port: UInt16, fingerprint: String?) -> XCUIApplication {
        let app = XCUIApplication()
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
        let app = XCUIApplication()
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
            let app = XCUIApplication()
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

    func testUntrustedCertificateRequiresFingerprintConfirmation() throws {
        let server = try FixtureServer(mode: .exchange); try server.start()
        let app = launch(seeded: server.port, fingerprint: nil)
        let alert = app.alerts["信任此连接的证书？"]
        XCTAssertTrue(alert.waitForExistence(timeout: 30), "未信任证书应暂停导航并弹指纹确认")
        XCTAssertTrue(alert.staticTexts.element(boundBy: 1).label.contains(fixtureFingerprint().prefix(8)))
        // 默认拒绝路径：未确认前不得进入页面
        XCTAssertFalse(app.webViews.staticTexts["DSH_OK"].exists)
        alert.buttons["拒绝"].tap()
        XCTAssertFalse(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 3))
        server.stop()
    }

    func testTrustedCertificateTokenExchangeSetsCookieAndShowsPage() throws {
        let server = try FixtureServer(mode: .exchange); try server.start()
        let app = launch(seeded: server.port, fingerprint: fixtureFingerprint())
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 30), "信任后应完成 token 交换并显示页面")
        XCTAssertTrue(server.requests.contains { $0.lowercased().contains("get /ui/?token=fixture-token") })
        XCTAssertTrue(server.requests.contains { $0.lowercased().contains("cookie: sid=fx") }, "cookie 应随后续请求发送")
        server.stop()
    }

    func testConfirmCertificatePersistsTrustAcrossColdLaunch() throws {
        let server = try FixtureServer(mode: .exchange); try server.start(); defer { server.stop() }
        let app = launch(seeded: server.port, fingerprint: nil)
        let alert = app.alerts["信任此连接的证书？"]
        XCTAssertTrue(alert.waitForExistence(timeout: 30))
        XCTAssertTrue(server.requests.isEmpty, "确认前不应向未信任服务器发送 HTTP 凭据")
        alert.buttons["指纹已核实，信任"].tap()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 30))
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "DSH_TEST_VAULT_RESET")
        app.launchEnvironment.removeValue(forKey: "DSH_TEST_SEED_PROFILE")
        app.launch()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 30))
        XCTAssertFalse(alert.exists, "持久化信任应在冷启动时复用，不依赖测试 seed")
    }

    func testHistoryBackRefreshAndExitAtRoot() throws {
        let server = try FixtureServer(mode: .exchange); try server.start(); defer { server.stop() }
        let app = launch(seeded: server.port, fingerprint: fixtureFingerprint())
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
        let app = launch(seeded: server.port, fingerprint: fixtureFingerprint())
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

    func testEntry401ShowsRebindBanner() throws {
        let server = try FixtureServer(mode: .unauthorized); try server.start()
        let app = launch(seeded: server.port, fingerprint: fixtureFingerprint())
        let banner = app.staticTexts["webBanner"]
        XCTAssertTrue(banner.waitForExistence(timeout: 30), "入口 401 应显示提示条")
        XCTAssertTrue(banner.label.contains("重新绑定") || banner.label.contains("无法登录"))
        XCTAssertTrue(app.buttons["rebindAction"].waitForExistence(timeout: 5), "应提供重新绑定操作")
        server.stop()
    }

    func testEntry403ShowsProxyBannerWithoutRebind() throws {
        let server = try FixtureServer(mode: .blocked); try server.start()
        let app = launch(seeded: server.port, fingerprint: fixtureFingerprint())
        let banner = app.staticTexts["webBanner"]
        XCTAssertTrue(banner.waitForExistence(timeout: 30))
        XCTAssertTrue(banner.label.contains("栅栏") || banner.label.contains("代理"))
        XCTAssertFalse(app.buttons["rebindAction"].exists, "403 不得判定为 token 失效")
        server.stop()
    }

    func testSessionSnapshotRestoredOnNextLaunch() throws {
        let server = try FixtureServer(mode: .exchange); try server.start()
        let app = launch(seeded: server.port, fingerprint: fixtureFingerprint())
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 30))
        app.terminate()
        let tokenRequestsBefore = server.requests.filter { $0.lowercased().contains("get /ui/?token=") }.count
        app.launchEnvironment.removeValue(forKey: "DSH_TEST_VAULT_RESET")
        app.launch()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 30))
        let tokenRequests = server.requests.filter { $0.lowercased().contains("get /ui/?token=") }
        XCTAssertGreaterThan(tokenRequests.count, tokenRequestsBefore, "冷启动应重新以 token URL 进入")
        XCTAssertTrue(tokenRequests.last?.lowercased().contains("cookie: sid=fx") == true, "应恢复加密库中的会话 cookie")
        server.stop()
    }

    func testEditingProfileRebuildsSessionAndReExchangesToken() throws {
        let server = try FixtureServer(mode: .exchange); try server.start()
        let app = launch(seeded: server.port, fingerprint: fixtureFingerprint())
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
        let advanced = app.buttons["advancedSettings"]
        XCTAssertTrue(advanced.waitForExistence(timeout: 5))
        if advanced.value as? String == "已收起" { advanced.tap() }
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
        XCTAssertTrue(app.buttons["webMenu"].waitForExistence(timeout: 20))
        let tokenRequests = server.requests.filter { $0.lowercased().contains("get /ui/?token=") }
        XCTAssertGreaterThan(tokenRequests.count, firstTokenRequests, "编辑后应重新交换 token")
        XCTAssertTrue(tokenRequests.last?.lowercased().contains("cookie: sid=fx") == false, "重建会话时不得复用上一会话 cookie")
        server.stop()
    }
}

/// 极简 TLS HTTP/1.1 fixture（本地回环，不测试 DSH 服务本身）。
final class FixtureServer: @unchecked Sendable {
    enum Mode { case exchange, unauthorized, blocked, external }
    let mode: Mode
    let externalPort: UInt16?
    private let listener: NWListener
    private let queue = DispatchQueue(label: "fixture.server")
    private var recordedRequests: [String] = []
    var requests: [String] { queue.sync { recordedRequests } }
    var port: UInt16 { listener.port?.rawValue ?? 0 }

    init(mode: Mode, useTLS: Bool = true, externalPort: UInt16? = nil) throws {
        self.mode = mode
        self.externalPort = externalPort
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
                case .external:
                    let body = "<html><body>EXTERNAL_OK</body></html>"
                    response = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: \(body.utf8.count)\r\nConnection: close\r\n\r\n\(body)"
                case .blocked:
                    response = "HTTP/1.1 403 Forbidden\r\nContent-Type: text/plain\r\nContent-Length: 7\r\nConnection: close\r\n\r\nblocked"
                case .unauthorized:
                    response = "HTTP/1.1 401 Unauthorized\r\nContent-Type: text/plain\r\nContent-Length: 12\r\nConnection: close\r\n\r\nunauthorized"
                case .exchange:
                    if first.contains("/ui/?token=") {
                        response = "HTTP/1.1 303 See Other\r\nLocation: /ui/\r\nSet-Cookie: sid=fx; Path=/ui/; HttpOnly\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    } else if headers.contains("cookie: sid=fx") {
                        let heading = first.contains("GET /ui/second ") ? "DSH_SECOND" : "DSH_OK"
                        let external = self.externalPort.map { port in
                            "<p><a href='http://127.0.0.1:\(port)/unsafe?token=do-not-forward'>UNSAFE_EXTERNAL</a></p><p><a href='http://127.0.0.1:\(port)/safe'>SAFE_EXTERNAL</a></p>"
                        } ?? ""
                        let body = "<html><head><meta name='viewport' content='width=device-width, initial-scale=1'><title>\(heading)</title></head><body><h1>\(heading)</h1><p><a href='/ui/second'>SECOND_PAGE</a></p>\(external)</body></html>"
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
