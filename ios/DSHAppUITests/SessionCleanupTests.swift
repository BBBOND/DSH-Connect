import XCTest

/// 仅向回环 fixture 发请求。必须运行在隔离测试包，启动参数会重置测试连接库。
final class SessionCleanupTests: XCTestCase {
    override func setUpWithError() throws { continueAfterFailure = false }

    private func launch(_ server: FixtureServer) -> XCUIApplication {
        let app = testApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = "{\"name\":\"CleanupFixture\",\"baseUrl\":\"http://127.0.0.1:\(server.port)/ui/\",\"token\":\"fixture-token\",\"makeDefault\":true}"
        app.launch()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 30))
        return app
    }

    private func menu(_ app: XCUIApplication, action: String) {
        revealWebControls(app)
        let more = app.buttons["webMenu"]
        more.tap()
        let button = app.buttons[action]
        if button.waitForExistence(timeout: 3) { button.tap() }
        else {
            let item = app.menuItems[action]
            XCTAssertTrue(item.waitForExistence(timeout: 3)); item.tap()
        }
    }

    private func assertNoAutomaticLogin(_ app: XCUIApplication, server: FixtureServer, exchanges: Int) {
        XCTAssertTrue(app.buttons["openSettings"].waitForExistence(timeout: 10))
        let unexpectedExchange = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            server.requests.filter { $0.contains("GET /ui/?token=") }.count > exchanges
        }, object: nil)
        unexpectedExchange.isInverted = true
        XCTAssertEqual(XCTWaiter.wait(for: [unexpectedExchange], timeout: 2), .completed,
                       "清理本身不得触发 token 交换")
        XCTAssertFalse(app.buttons["webMenu"].exists)
    }

    private func assertColdLaunchHasNoOldCookie(_ app: XCUIApplication, server: FixtureServer) {
        let before = server.requests.count
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "DSH_TEST_VAULT_RESET")
        app.launchEnvironment.removeValue(forKey: "DSH_TEST_SEED_PROFILE")
        app.launch()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 30))
        let exchange = server.requests.dropFirst(before).first { $0.contains("GET /ui/?token=") }
        XCTAssertNotNil(exchange)
        // 只断言布尔值，失败记录不输出请求头或 Cookie 内容。
        XCTAssertFalse(exchange?.lowercased().contains("cookie: sid=fx") ?? true,
                       "清理后冷启动不能恢复旧 Cookie 快照")
    }

    func testClearCurrentSessionStopsWebViewWithoutAutomaticTokenLogin() throws {
        let server = try FixtureServer(mode: .exchange, useTLS: false)
        try server.start(); defer { server.stop() }
        let app = launch(server)
        let exchanges = server.requests.filter { $0.contains("GET /ui/?token=") }.count
        menu(app, action: "clearSession")
        assertNoAutomaticLogin(app, server: server, exchanges: exchanges)
        assertColdLaunchHasNoOldCookie(app, server: server)
    }

    func testClearAllRemovesRetainedSessionAndEncryptedSnapshot() throws {
        let server = try FixtureServer(mode: .exchange, useTLS: false)
        try server.start(); defer { server.stop() }
        let app = launch(server)
        menu(app, action: "goHome")
        let settings = app.buttons["openSettings"]
        XCTAssertTrue(settings.waitForExistence(timeout: 10)); settings.tap()
        let clearButton = app.buttons["clearAllWebData"]
        for _ in 0..<6 where !clearButton.isHittable { app.swipeUp() }
        XCTAssertTrue(clearButton.isHittable)
        let usage = app.staticTexts["webDataUsage"]
        // A partially visible clear button does not imply the following lazy Form row is loaded.
        for _ in 0..<3 where !usage.isHittable { app.swipeUp() }
        XCTAssertTrue(usage.waitForExistence(timeout: 10))
        let hasSnapshot = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            usage.label.contains("1 个连接有加密 Cookie 快照")
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [hasSnapshot], timeout: 10), .completed)
        let exchanges = server.requests.filter { $0.contains("GET /ui/?token=") }.count
        app.buttons["clearAllWebData"].tap()
        let confirm = app.buttons["清理"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 5)); confirm.tap()
        let cleared = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            usage.label.contains("0 个连接有加密 Cookie 快照") && usage.label.contains("0 个站点记录")
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [cleared], timeout: 15), .completed)
        XCTAssertEqual(server.requests.filter { $0.contains("GET /ui/?token=") }.count, exchanges)
        assertColdLaunchHasNoOldCookie(app, server: server)
    }
}
