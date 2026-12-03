import XCTest

/// Uses only disposable simulator data and a local fixture server.
final class CredentialEditingUITests: XCTestCase {
    override func setUpWithError() throws { continueAfterFailure = false }

    private func launch(baseURL: String, token: String) -> XCUIApplication {
        let app = XCUIApplication()
        let seed: [[String: Any]] = [["name": "CredentialFixture", "baseUrl": baseURL,
                                      "token": token, "makeDefault": false]]
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = String(data: try! JSONSerialization.data(withJSONObject: seed), encoding: .utf8)!
        app.launch()
        let menu = app.buttons["menuRow_CredentialFixture"]
        XCTAssertTrue(menu.waitForExistence(timeout: 20)); menu.tap()
        let edit = app.buttons["edit_CredentialFixture"]
        XCTAssertTrue(edit.waitForExistence(timeout: 5)); edit.tap()
        return app
    }

    func testChangingServerDoesNotSendPrefilledToken() throws {
        let server = try FixtureServer(mode: .exchange, useTLS: false)
        try server.start(); defer { server.stop() }
        let app = launch(baseURL: "https://old.example.com/", token: "fixture-old")
        let url = app.textFields["urlField"]
        XCTAssertTrue(url.waitForExistence(timeout: 10))
        url.coordinate(withNormalizedOffset: CGVector(dx: 0.95, dy: 0.5)).tap()
        url.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 60))
        url.typeText("http://127.0.0.1:\(server.port)/ui/")
        app.buttons["saveProfile"].tap()
        let error = app.staticTexts["bindError"]
        XCTAssertTrue(error.waitForExistence(timeout: 10))
        XCTAssertTrue(error.label.contains("服务器地址已更改"))
        XCTAssertTrue(server.requests.isEmpty, "确认前不能向新服务器发送旧令牌")
    }

    func testClearThenReplacementSendsNewToken() throws {
        let server = try FixtureServer(mode: .exchange, useTLS: false)
        try server.start(); defer { server.stop() }
        let app = launch(baseURL: "http://127.0.0.1:\(server.port)/ui/", token: "fixture-old")
        let clear = app.buttons["clearToken"]
        XCTAssertTrue(clear.waitForExistence(timeout: 10)); clear.tap()
        let token = app.secureTextFields["tokenField"]
        XCTAssertTrue(token.waitForExistence(timeout: 5)); token.tap()
        token.typeText("fixture-new")
        XCTAssertFalse(app.staticTexts["保存后将清除原有访问令牌"].exists)
        let save = app.buttons["saveProfile"]
        if !save.isHittable { app.scrollViews["formScroll"].swipeUp() }
        save.tap()
        let replacementSent = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            server.requests.contains { $0.contains("GET /ui/?token=fixture-new") }
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [replacementSent], timeout: 20), .completed,
                       "保存时应使用新令牌，而不是清除凭据")
    }

    func testDirtyPushEditAsksBeforeDiscarding() throws {
        let app = launch(baseURL: "https://old.example.com/", token: "fixture-old")
        let url = app.textFields["urlField"]
        XCTAssertTrue(url.waitForExistence(timeout: 10)); url.tap(); url.typeText("x")
        app.buttons["BackButton"].tap()
        let discard = app.buttons["放弃修改"]
        XCTAssertTrue(discard.waitForExistence(timeout: 8), "返回时应先提示未保存修改")
        XCTAssertTrue(app.textFields["urlField"].exists)
        discard.tap()
        XCTAssertTrue(app.buttons["menuRow_CredentialFixture"].waitForExistence(timeout: 10))
    }
}
