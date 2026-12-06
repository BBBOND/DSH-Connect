import XCTest

final class WebControlsUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
    }

    override func tearDownWithError() throws {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = "贴边控制栏"
        attachment.lifetime = .keepAlways
        add(attachment)
        if (testRun?.failureCount ?? 0) > 0 {
            let tree = XCTAttachment(string: testApplication().debugDescription)
            tree.name = "控制栏界面结构"; tree.lifetime = .keepAlways; add(tree)
        }
    }

    private func launch(_ server: FixtureServer) -> XCUIApplication {
        let app = testApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_CONTROLS_POSITION_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = """
        {"name":"Controls Fixture","baseUrl":"http://127.0.0.1:\(server.port)/ui/","token":"fixture-token","makeDefault":true}
        """
        app.launch()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 20))
        return app
    }

    private func reveal(_ app: XCUIApplication) {
        let handle = app.buttons["webControlsHandle"]
        XCTAssertTrue(handle.waitForExistence(timeout: 7))
        handle.tap()
        XCTAssertTrue(app.buttons["webMenu"].waitForExistence(timeout: 3))
    }

    private func capture(_ name: String) {
        let screen = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        screen.name = name; screen.lifetime = .keepAlways; add(screen)
    }

    func testVerticalOrderAutoHideTapAndStableWebViewport() throws {
        let server = try FixtureServer(mode: .exchange); try server.start(); defer { server.stop() }
        let app = launch(server)
        reveal(app)
        let menu = app.buttons["webMenu"], back = app.buttons["workspaceBack"]
        XCTAssertTrue(back.exists)
        XCTAssertLessThan(menu.frame.midY, back.frame.midY)
        XCTAssertEqual(menu.frame.midX, back.frame.midX, accuracy: 1)
        XCTAssertGreaterThan(menu.frame.midX, app.windows.firstMatch.frame.width * 0.8)
        XCTAssertGreaterThanOrEqual(menu.frame.width, 44)
        XCTAssertGreaterThanOrEqual(back.frame.height, 44)
        XCTAssertFalse(app.navigationBars["Controls Fixture"].exists)
        capture("工作台控件展开")
        let viewport = app.webViews.firstMatch.frame
        let requests = server.requests.count
        let handle = app.buttons["webControlsHandle"]
        XCTAssertTrue(handle.waitForExistence(timeout: 7))
        XCTAssertFalse(back.exists)
        XCTAssertEqual(app.webViews.firstMatch.frame, viewport)
        capture("工作台控件贴边")
        handle.tap()
        XCTAssertTrue(back.waitForExistence(timeout: 3))
        XCTAssertTrue(menu.exists)
        XCTAssertEqual(app.webViews.firstMatch.frame, viewport)
        XCTAssertEqual(server.requests.count, requests, "显隐控件不能重载网页")
    }

    func testLeftDragWakesControlsWithoutNavigatingWebHistory() throws {
        let server = try FixtureServer(mode: .exchange); try server.start(); defer { server.stop() }
        let app = launch(server)
        let handle = app.buttons["webControlsHandle"]
        XCTAssertTrue(handle.waitForExistence(timeout: 7))
        let start = handle.coordinate(withNormalizedOffset: CGVector(dx: 0.7, dy: 0.5))
        start.press(forDuration: 0.05, thenDragTo: start.withOffset(CGVector(dx: 0, dy: 55)))
        XCTAssertTrue(handle.exists, "竖向滑动不能误触发横向唤出")
        start.press(forDuration: 0.05, thenDragTo: start.withOffset(CGVector(dx: -80, dy: 0)))
        XCTAssertTrue(app.buttons["workspaceBack"].waitForExistence(timeout: 3))
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].exists)
        XCTAssertFalse(app.webViews.staticTexts["DSH_SECOND"].exists)
    }

    func testMenuPausesAutoHideAndBackReturnsToConnections() throws {
        let server = try FixtureServer(mode: .exchange); try server.start(); defer { server.stop() }
        let app = launch(server)
        reveal(app)
        app.buttons["webMenu"].tap()
        let refresh = app.buttons["refreshWeb"]
        XCTAssertTrue(refresh.waitForExistence(timeout: 3))
        let vanished = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: refresh)
        vanished.isInverted = true
        XCTAssertEqual(XCTWaiter.wait(for: [vanished], timeout: 5), .completed)
        refresh.tap()
        XCTAssertTrue(app.buttons["workspaceBack"].waitForExistence(timeout: 3))
        app.buttons["workspaceBack"].doubleTap()
        XCTAssertTrue(app.buttons["open_Controls Fixture"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["openSettings"].exists)
    }

    func testLongPressMovesDockedHandleAndPersistsWithoutWakingOrReloading() throws {
        let server = try FixtureServer(mode: .exchange); try server.start(); defer { server.stop() }
        let app = launch(server)
        let handle = app.buttons["webControlsHandle"]
        XCTAssertTrue(handle.waitForExistence(timeout: 7))
        let web = app.webViews.firstMatch
        let viewport = web.frame
        XCTAssertGreaterThan(handle.frame.minY, viewport.minY + 100, "默认手柄应避开网页顶部按钮")
        let before = handle.frame.midY
        let requests = server.requests.count
        let start = handle.coordinate(withNormalizedOffset: CGVector(dx: 0.7, dy: 0.5))
        start.press(forDuration: 0.7, thenDragTo: start.withOffset(CGVector(dx: 0, dy: 160)))
        XCTAssertTrue(handle.exists)
        XCTAssertFalse(app.buttons["webMenu"].exists, "长按拖动不能误触唤出")
        XCTAssertEqual(handle.frame.midY, before + 160, accuracy: 12)
        XCTAssertEqual(web.frame, viewport)
        XCTAssertEqual(server.requests.count, requests)
        let moved = handle.frame.midY
        handle.tap()
        XCTAssertTrue(app.buttons["webMenu"].waitForExistence(timeout: 3))
        XCTAssertEqual(app.buttons["webMenu"].frame.minY, moved - 36, accuracy: 4)
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "DSH_TEST_VAULT_RESET")
        app.launchEnvironment.removeValue(forKey: "DSH_TEST_CONTROLS_POSITION_RESET")
        app.launch()
        XCTAssertTrue(handle.waitForExistence(timeout: 15))
        XCTAssertEqual(handle.frame.midY, moved, accuracy: 4)
        let second = handle.coordinate(withNormalizedOffset: CGVector(dx: 0.7, dy: 0.5))
        let top = app.windows.firstMatch.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: handle.frame.midX, dy: web.frame.minY + 2))
        second.press(forDuration: 0.7, thenDragTo: top)
        XCTAssertGreaterThanOrEqual(handle.frame.minY, web.frame.minY)
        XCTAssertTrue(handle.isHittable)
        capture("手柄长按移动与边界")
    }

    func testDraftScrollAndLandscapeSurviveControlTransitions() throws {
        let server = try FixtureServer(mode: .controls); try server.start(); defer { server.stop() }
        let app = launch(server)
        let web = app.webViews.firstMatch
        let field = app.webViews.textFields["DRAFT_FIELD"]
        field.tap(); field.typeText("12345")
        XCTAssertEqual(field.value as? String, "12345", "先确认输入成功，再检查控件显隐与旋转是否保留草稿")
        app.webViews.buttons["WEB_ACTION"].tap()
        let hiddenKeyboard = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: app.keyboards.firstMatch)
        XCTAssertEqual(XCTWaiter.wait(for: [hiddenKeyboard], timeout: 5), .completed)
        let handle = app.buttons["webControlsHandle"]
        XCTAssertTrue(handle.waitForExistence(timeout: 7))
        XCTAssertTrue(app.webViews.staticTexts["WEB_CLICKED"].exists)
        XCTAssertTrue(handle.exists, "网页交互不应反复唤出控件")
        let marker = app.webViews.staticTexts["SCROLL_MARKER"]
        for _ in 0..<5 where !marker.isHittable { web.swipeUp() }
        XCTAssertTrue(marker.isHittable)
        let position = marker.frame
        let requests = server.requests.count
        handle.tap()
        XCTAssertTrue(app.buttons["workspaceBack"].waitForExistence(timeout: 3))
        XCTAssertEqual(marker.frame, position)
        XCUIDevice.shared.orientation = .landscapeLeft
        revealWebControls(app)
        XCTAssertTrue(app.buttons["workspaceBack"].isHittable)
        XCTAssertTrue(app.buttons["webMenu"].isHittable)
        XCTAssertEqual(field.value as? String, "12345")
        XCTAssertEqual(server.requests.count, requests, "旋转和显隐控件均不能重载网页")
        let screen = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        screen.name = "贴边控制栏横屏"; screen.lifetime = .keepAlways; add(screen)
        revealWebControls(app)
        app.buttons["workspaceBack"].tap()
        XCTAssertTrue(app.buttons["open_Controls Fixture"].waitForExistence(timeout: 5))
        app.buttons["open_Controls Fixture"].tap()
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        XCTAssertEqual(field.value as? String, "12345", "返回主页再打开同一连接应保留原网页草稿")
        XCTAssertEqual(server.requests.count, requests)
    }
}
