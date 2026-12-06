import XCTest

/// This suite resets only the dedicated parity test app, never the installed UI preview.
final class ParityUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
    }

    override func tearDownWithError() throws {
        guard (testRun?.failureCount ?? 0) > 0 else { return }
        let screen = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        screen.name = "管理回归诊断"; screen.lifetime = .keepAlways; add(screen)
        let tree = XCTAttachment(string: testApplication().debugDescription)
        tree.name = "管理界面结构"; tree.lifetime = .keepAlways; add(tree)
    }

    private func reveal(_ element: XCUIElement, in app: XCUIApplication) {
        let scroll = app.scrollViews["formScroll"]
        for _ in 0..<10 {
            if element.isHittable { return }
            let middle = app.windows.firstMatch.frame.midY
            // SwiftUI may give an offscreen control a zero frame until it is revealed.
            let frame = element.frame
            let upward = frame.isEmpty || frame.midY > middle
            let from = scroll.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: upward ? 0.7 : 0.3))
            let to = scroll.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: upward ? 0.35 : 0.65))
            from.press(forDuration: 0.05, thenDragTo: to)
        }
    }

    private func launch(baseURL: String = "https://example.com/") -> XCUIApplication {
        let app = testApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = """
        [{"name":"Parity Demo","baseUrl":"\(baseURL)","makeDefault":false}]
        """
        app.launch()
        XCTAssertTrue(app.buttons["menuRow_Parity Demo"].waitForExistence(timeout: 15))
        return app
    }

    func testFavoritePersistsAndClearSessionIsAvailableWithoutOpeningWorkspace() {
        let app = launch()
        app.buttons["menuRow_Parity Demo"].tap()
        app.buttons["favorite_Parity Demo"].tap()
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "DSH_TEST_VAULT_RESET")
        app.launch()
        XCTAssertTrue(app.buttons["menuRow_Parity Demo"].waitForExistence(timeout: 10))
        app.buttons["menuRow_Parity Demo"].tap()
        XCTAssertEqual(app.buttons["favorite_Parity Demo"].label, "取消收藏")
        app.buttons["clearSession_Parity Demo"].tap()
        XCTAssertTrue(app.buttons["清除登录状态"].waitForExistence(timeout: 5))
        app.buttons["清除登录状态"].tap()
        XCTAssertTrue(app.buttons["menuRow_Parity Demo"].exists)
        XCTAssertFalse(app.webViews.firstMatch.exists)
    }

    func testDisplayOptionsParticipateInDraftGuardAndPersist() throws {
        let server = try FixtureServer(mode: .external); try server.start(); defer { server.stop() }
        let app = launch(baseURL: "http://127.0.0.1:\(server.port)/")
        app.buttons["menuRow_Parity Demo"].tap()
        app.buttons["edit_Parity Demo"].tap()
        let desktop = app.switches["desktopSiteToggle"]
        reveal(desktop, in: app)
        XCTAssertTrue(desktop.isHittable)
        desktop.tap()
        app.buttons["BackButton"].tap()
        XCTAssertTrue(app.buttons["继续编辑"].waitForExistence(timeout: 5))
        app.buttons["继续编辑"].tap()
        XCTAssertEqual(desktop.value as? String, "1")
        let external = app.switches["externalLinksToggle"]
        reveal(external, in: app)
        XCTAssertTrue(external.isHittable)
        external.tap()
        let save = app.buttons["saveProfile"]
        XCTAssertTrue(save.isHittable)
        save.tap()
        revealWebControls(app)
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "DSH_TEST_VAULT_RESET")
        app.launch()
        XCTAssertTrue(app.buttons["menuRow_Parity Demo"].waitForExistence(timeout: 10))
        app.buttons["menuRow_Parity Demo"].tap()
        app.buttons["edit_Parity Demo"].tap()
        reveal(desktop, in: app)
        XCTAssertEqual(desktop.value as? String, "1")
        XCTAssertEqual(external.value as? String, "0")
    }

    func testSettingsExposePermissionsPrivacyDiagnosticsAndUpdate() {
        let app = launch()
        app.buttons["openSettings"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["accentMode"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.switches["reduceMotion"].exists)
        XCTAssertTrue(app.switches["hidePreview"].exists)
        let diagnostic = app.buttons["copyDiagnostics"]
        for _ in 0..<6 where !diagnostic.isHittable { app.swipeUp() }
        XCTAssertTrue(diagnostic.isHittable)
        diagnostic.tap()
        XCTAssertTrue(app.staticTexts["诊断信息已复制，不含地址和凭据。"].exists)
        let update = app.buttons["checkUpdate"]
        for _ in 0..<5 where !update.isHittable { app.swipeUp() }
        XCTAssertTrue(update.isHittable)
    }
}
