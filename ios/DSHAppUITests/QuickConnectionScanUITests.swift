import XCTest

final class QuickConnectionScanUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
    }

    override func tearDownWithError() throws {
        let screen = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        screen.name = "长按扫码添加"; screen.lifetime = .keepAlways; add(screen)
        if (testRun?.failureCount ?? 0) > 0 {
            let tree = XCTAttachment(string: testApplication().debugDescription)
            tree.lifetime = .keepAlways; add(tree)
        }
    }

    private func launch(result: String? = nil) -> XCUIApplication {
        let app = testApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        if let result { app.launchEnvironment["DSH_TEST_SCAN_RESULT"] = result }
        else { app.launchEnvironment["DSH_TEST_SCAN_HOLD"] = "1" }
        app.launch()
        XCTAssertTrue(app.buttons["emptyAddProfile"].waitForExistence(timeout: 15))
        return app
    }

    func testLegacyHostNameIsHiddenFromAccessibilityAfterBackgrounding() {
        let app = testApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = #"{"name":"legacy.invalid","baseUrl":"http://legacy.invalid/"}"#
        app.launchArguments += ["-privacy.hideConnectionAddresses", "YES", "-AppleLanguages", "(zh-Hans)"]
        app.launch()
        let toggle = app.buttons["toggleConnectionAddresses"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 12))
        let exposed = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS %@ OR identifier CONTAINS %@", "legacy.invalid", "legacy.invalid")
        ).firstMatch
        XCTAssertFalse(exposed.exists)
        let masked = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "连接地址已隐藏")).firstMatch
        XCTAssertTrue(masked.exists)
        toggle.tap()
        XCTAssertTrue(exposed.waitForExistence(timeout: 5))
        XCUIDevice.shared.press(.home)
        app.activate()
        XCTAssertTrue(masked.waitForExistence(timeout: 8))
        XCTAssertFalse(exposed.exists)
    }

    func testBothShortTapsStillOpenManualEditor() {
        for id in ["emptyAddProfile", "addProfile"] {
            let app = launch()
            app.buttons[id].tap()
            XCTAssertTrue(app.textFields["urlField"].waitForExistence(timeout: 5))
            XCTAssertFalse(app.buttons["cancelQuickScan"].exists)
            app.terminate()
        }
    }

    func testBothLongPressesOpenScannerAndCancelDoesNotCreateOrTapThrough() {
        for id in ["emptyAddProfile", "addProfile"] {
            let app = launch()
            app.buttons[id].press(forDuration: 0.7)
            let cancel = app.buttons["cancelQuickScan"]
            XCTAssertTrue(cancel.waitForExistence(timeout: 5))
            cancel.tap()
            XCTAssertTrue(app.buttons["emptyAddProfile"].waitForExistence(timeout: 5))
            XCTAssertFalse(app.textFields["urlField"].exists)
            app.terminate()
        }
    }

    func testScanSavesDirectlyAndRepeatedToolbarScanReusesConnection() {
        let app = launch(result: "https://qr-check.example.com/ui/?token=fixture%2Bkey&view=chat&password=discard")
        app.buttons["emptyAddProfile"].press(forDuration: 0.7)
        XCTAssertTrue(app.alerts["扫码添加连接"].waitForExistence(timeout: 8))
        app.alerts.buttons["确定"].tap()
        let profile = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "open_DSH ")).firstMatch
        XCTAssertTrue(profile.waitForExistence(timeout: 5))
        XCTAssertFalse(app.webViews.firstMatch.exists)
        XCTAssertFalse(app.textFields["urlField"].exists)
        app.buttons["addProfile"].press(forDuration: 0.7)
        XCTAssertTrue(app.staticTexts["此连接已存在，已保留原有配置。"].waitForExistence(timeout: 8))
        app.alerts.buttons["确定"].tap()
        XCTAssertEqual(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "open_DSH ")).count, 1)
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "DSH_TEST_VAULT_RESET")
        app.launch()
        XCTAssertTrue(profile.waitForExistence(timeout: 10), "扫描结果应加密持久化")
        XCTAssertFalse(app.webViews.firstMatch.exists, "扫码不设置默认连接或自动打开")
    }

    func testPublicHTTPScanSavesAndLeavesConsentOff() {
        let app = launch(result: "http://public-scan.example.test/ui/?token=fixture")
        app.buttons["emptyAddProfile"].press(forDuration: 0.7)
        XCTAssertTrue(app.alerts["扫码添加连接"].waitForExistence(timeout: 8))
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "此地址使用 HTTP")).firstMatch.exists)
        app.alerts.buttons["确定"].tap()
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "open_DSH ")).firstMatch.waitForExistence(timeout: 5))
        XCTAssertFalse(app.webViews.firstMatch.exists)
        app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "menuRow_DSH ")).firstMatch.tap()
        app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "edit_DSH ")).firstMatch.tap()
        let toggle = app.switches["privateHTTPToggle"]
        for _ in 0..<6 where !toggle.isHittable { app.scrollViews.firstMatch.swipeUp() }
        XCTAssertTrue(toggle.isHittable)
        XCTAssertEqual(toggle.value as? String, "0")
    }

    func testInvalidCodeDoesNotCreateConnection() {
        let app = launch(result: "https://qr-check.example.com/?token=a&TOKEN=b")
        app.buttons["addProfile"].press(forDuration: 0.7)
        XCTAssertTrue(app.alerts["扫码添加连接"].waitForExistence(timeout: 8))
        XCTAssertTrue(app.staticTexts["这不是有效的 DSH 启动二维码，需要包含唯一且非空的 Token。未创建连接。"].exists)
        app.alerts.buttons["确定"].tap()
        XCTAssertTrue(app.buttons["emptyAddProfile"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.textFields["urlField"].exists)
    }

    func testScannedDeviceURLAuthenticatesWithStrictCookieAndRelativeRedirect() throws {
        let server = try FixtureServer(mode: .deviceExchange)
        try server.start(); defer { server.stop() }
        let app = launch(result: "http://127.0.0.1:\(server.port)/?token=fixture-token")
        app.buttons["emptyAddProfile"].press(forDuration: 0.7)
        XCTAssertTrue(app.alerts["扫码添加连接"].waitForExistence(timeout: 8))
        app.alerts.buttons["确定"].tap()
        let open = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "open_DSH ")).firstMatch
        XCTAssertTrue(open.waitForExistence(timeout: 5)); open.tap()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 15), "有效设备 Token 必须完成 Strict Cookie 登录")
        XCTAssertFalse(app.buttons["rebindAction"].exists)
        XCTAssertEqual(server.requests.filter { $0.contains("GET /?token=") }.count, 1)
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "DSH_TEST_VAULT_RESET")
        app.launch()
        XCTAssertTrue(open.waitForExistence(timeout: 10)); open.tap()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 15))
        XCTAssertEqual(server.requests.filter { $0.contains("GET /?token=") }.count, 1, "有效 Cookie 恢复后不应重放设备 Token")
    }

    func testReopeningFailedConnectionStartsANewAuthenticationAttempt() throws {
        let server = try FixtureServer(mode: .deviceExchange)
        server.setDeviceTokenAccepted(false)
        try server.start(); defer { server.stop() }
        let app = launch(result: "http://127.0.0.1:\(server.port)/?token=fixture-token")
        app.buttons["emptyAddProfile"].press(forDuration: 0.7)
        XCTAssertTrue(app.alerts["扫码添加连接"].waitForExistence(timeout: 8))
        app.alerts.buttons["确定"].tap()
        let open = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "open_DSH ")).firstMatch
        XCTAssertTrue(open.waitForExistence(timeout: 5)); open.tap()
        XCTAssertTrue(app.buttons["rebindAction"].waitForExistence(timeout: 15))
        XCTAssertEqual(server.requests.filter { $0.contains("GET /?token=") }.count, 1)
        revealWebControls(app)
        app.buttons["workspaceBack"].tap()
        XCTAssertTrue(open.waitForExistence(timeout: 5))
        server.setDeviceTokenAccepted(true)
        open.tap()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 12), "用户重开失败的连接应重新尝试登录，不能复用旧 401 页面")
        XCTAssertEqual(server.requests.filter { $0.contains("GET /?token=") }.count, 2)
    }

    func testRefreshingFailedConnectionAllowsOneNewAuthenticationAttempt() throws {
        let server = try FixtureServer(mode: .deviceExchange)
        server.setDeviceTokenAccepted(false)
        try server.start(); defer { server.stop() }
        let app = launch(result: "http://127.0.0.1:\(server.port)/?token=fixture-token")
        app.buttons["emptyAddProfile"].press(forDuration: 0.7)
        XCTAssertTrue(app.alerts["扫码添加连接"].waitForExistence(timeout: 8))
        app.alerts.buttons["确定"].tap()
        let open = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "open_DSH ")).firstMatch
        XCTAssertTrue(open.waitForExistence(timeout: 5)); open.tap()
        XCTAssertTrue(app.buttons["rebindAction"].waitForExistence(timeout: 15))
        server.setDeviceTokenAccepted(true)
        revealWebControls(app)
        app.buttons["webMenu"].tap()
        let refresh = app.buttons["refreshWeb"]
        XCTAssertTrue(refresh.waitForExistence(timeout: 5)); refresh.tap()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 12), "用户刷新失败页应能重试认证")
        XCTAssertEqual(server.requests.filter { $0.contains("GET /?token=") }.count, 2)
        XCTAssertFalse(app.buttons["rebindAction"].exists)
        revealWebControls(app)
        app.buttons["webMenu"].tap()
        XCTAssertTrue(refresh.waitForExistence(timeout: 5)); refresh.tap()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 5))
        XCTAssertEqual(server.requests.filter { $0.contains("GET /?token=") }.count, 2, "成功后的普通刷新不能重复发送 Token")
    }
}
