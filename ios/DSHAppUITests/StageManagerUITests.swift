import XCTest

/// Run on a disposable iPad simulator with Stage Manager enabled.
final class StageManagerUITests: XCTestCase {
    override func setUpWithError() throws { continueAfterFailure = false }

    private func launchFixture() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = "[{\"name\":\"StageFixture\",\"baseUrl\":\"https://stage.example.com/\",\"makeDefault\":false}]"
        app.launch()
        return app
    }

    func testDraftSurvivesSwitchingToSettingsAndBack() throws {
        let app = launchFixture()
        let add = app.buttons["addProfile"]
        XCTAssertTrue(add.waitForExistence(timeout: 20)); add.tap()
        let url = app.textFields["urlField"]
        XCTAssertTrue(url.waitForExistence(timeout: 10)); url.tap()
        url.typeText("https://draft.example.com/")
        let settings = XCUIApplication(bundleIdentifier: "com.apple.Preferences")
        settings.activate()
        XCTAssertTrue(settings.wait(for: .runningForeground, timeout: 15))
        app.activate()
        XCTAssertTrue(url.waitForExistence(timeout: 15), "切回 App 后应保留编辑页")
        XCTAssertEqual(url.value as? String, "https://draft.example.com/", "切换应用分组后不能丢失草稿")
    }

    func testWebPageSurvivesSwitchingToSettingsAndBack() throws {
        let server = try FixtureServer(mode: .exchange, useTLS: false)
        try server.start(); defer { server.stop() }
        let app = XCUIApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = "{\"name\":\"StageFixture\",\"baseUrl\":\"http://127.0.0.1:\(server.port)/ui/\",\"token\":\"fixture-token\",\"makeDefault\":true}"
        app.launch()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 30))
        app.webViews.links["SECOND_PAGE"].tap()
        XCTAssertTrue(app.webViews.staticTexts["DSH_SECOND"].waitForExistence(timeout: 15))
        let exchanges = server.requests.filter { $0.contains("GET /ui/?token=") }.count
        let settings = XCUIApplication(bundleIdentifier: "com.apple.Preferences")
        settings.activate()
        XCTAssertTrue(settings.wait(for: .runningForeground, timeout: 15))
        app.activate()
        XCTAssertTrue(app.webViews.staticTexts["DSH_SECOND"].waitForExistence(timeout: 15), "切回 App 后应保持当前网页")
        XCTAssertEqual(server.requests.filter { $0.contains("GET /ui/?token=") }.count, exchanges,
                       "切换分组不应重放登录请求")
    }
}
