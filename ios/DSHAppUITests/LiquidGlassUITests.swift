import XCTest

/// 使用独立示例名称，真机验收时不重置或覆盖已有连接库。
final class LiquidGlassUITests: XCTestCase {
    private let profileName = "UI Demo 工作电脑"

    override func setUpWithError() throws { continueAfterFailure = false }

    private func launch() throws -> XCUIApplication {
        XCUIDevice.shared.orientation = .portrait
        let app = testApplication()
        if Bundle.main.bundleIdentifier?.contains(".paritytest.") == true {
            app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        }
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = """
        [{"name":"UI Demo 工作电脑","baseUrl":"https://ui-demo.example.com/","makeDefault":false}]
        """
        app.launch()
        guard app.buttons["menuRow_\(profileName)"].waitForExistence(timeout: 15) ||
                app.buttons["detailOpen_\(profileName)"].exists else {
            throw XCTSkip("当前设备没有独立 UI 示例连接，保留已有连接库")
        }
        let portrait = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            app.windows.firstMatch.frame.width < app.windows.firstMatch.frame.height
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [portrait], timeout: 8), .completed)
        capture(app, name: "连接主页")
        return app
    }

    private func capture(_ app: XCUIApplication, name: String) {
        let screenshot = XCUIScreen.main.screenshot()
        XCTAssertLessThan(screenshot.image.size.width, screenshot.image.size.height)
        let attachment = XCTAttachment(screenshot: screenshot)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    func testPhoneDetailsAndDeleteConfirmation() throws {
        if UIDevice.current.userInterfaceIdiom == .pad { throw XCTSkip("仅 iPhone 导航流程") }
        let app = try launch()
        app.buttons["menuRow_\(profileName)"].tap()
        app.buttons["details_\(profileName)"].tap()
        XCTAssertTrue(app.buttons["detailOpen_\(profileName)"].waitForExistence(timeout: 5))
        capture(app, name: "连接详情")
        let delete = app.buttons["delete_\(profileName)"]
        if !delete.isHittable { app.scrollViews.firstMatch.swipeUp() }
        delete.tap()
        XCTAssertTrue(app.alerts.buttons["删除连接"].waitForExistence(timeout: 5))
        app.alerts.buttons["取消"].tap()
        XCTAssertTrue(app.buttons["detailOpen_\(profileName)"].exists)
    }

    func testVisibleFormAndDraftGuard() throws {
        let app = try launch()
        app.buttons["addProfile"].tap()
        let name = app.textFields["nameField"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        capture(app, name: "添加连接")
        name.tap()
        name.typeText("未保存的设计稿\n")
        XCTAssertTrue(app.buttons["saveProfile"].isHittable)
        if app.buttons["cancelEmbeddedEdit"].exists {
            app.buttons["cancelEmbeddedEdit"].tap()
        } else {
            app.buttons["BackButton"].tap()
        }
        XCTAssertTrue(app.buttons["继续编辑"].waitForExistence(timeout: 5))
        app.buttons["继续编辑"].tap()
        XCTAssertEqual(name.value as? String, "未保存的设计稿")
    }

    func testNativeSaveActionStates() throws {
        if UIDevice.current.userInterfaceIdiom == .pad { throw XCTSkip("仅 iPhone 保存按钮验收") }
        let app = try launch()
        app.buttons["menuRow_\(profileName)"].tap()
        app.buttons["edit_\(profileName)"].tap()
        let save = app.buttons["saveProfile"]
        XCTAssertTrue(save.waitForExistence(timeout: 5))
        XCTAssertEqual(save.label, "保存修改")
        XCTAssertTrue(save.isEnabled)
        XCTAssertGreaterThanOrEqual(save.frame.height, 44)
        capture(app, name: "玻璃保存修改")

        app.terminate()
        let addApp = try launch()
        let add = addApp.buttons["addProfile"]
        XCTAssertTrue(add.waitForExistence(timeout: 5))
        add.tap()
        let addSave = addApp.buttons["saveProfile"]
        XCTAssertTrue(addSave.waitForExistence(timeout: 5))
        XCTAssertEqual(addSave.label, "保存并打开")
        XCTAssertFalse(addSave.isEnabled)
        capture(addApp, name: "玻璃保存禁用")
        let address = addApp.textFields["urlField"]
        address.tap()
        address.typeText("https://ui-demo.example.com/\n\n")
        XCTAssertTrue(addSave.isEnabled)
        XCTAssertTrue(addSave.isHittable)
        capture(addApp, name: "玻璃保存并打开")
    }

    func testAppearanceAndTransparency() throws {
        let app = try launch()
        app.buttons["openSettings"].tap()
        XCTAssertTrue(app.switches["reduceTransparency"].waitForExistence(timeout: 5))
        let toggle = app.switches["reduceTransparency"]
        let initial = toggle.value as? String
        toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.5)).tap()
        XCTAssertNotEqual(toggle.value as? String, initial)
        toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.5)).tap()
        XCTAssertEqual(toggle.value as? String, initial)
        XCTAssertTrue(app.descendants(matching: .any)["appearanceMode"].exists)
        capture(app, name: "外观设置")
        app.descendants(matching: .any)["appearanceMode"].tap()
        app.buttons["深色"].tap()
        capture(app, name: "深色设置")
        app.descendants(matching: .any)["appearanceMode"].tap()
        app.buttons["跟随系统"].tap()
    }

    func testDefaultConnectionSection() throws {
        if UIDevice.current.userInterfaceIdiom == .pad { throw XCTSkip("仅 iPhone 分组流程") }
        let app = try launch()
        app.buttons["menuRow_\(profileName)"].tap()
        app.buttons["default_\(profileName)"].tap()
        XCTAssertTrue(app.staticTexts["isDefault_\(profileName)"].waitForExistence(timeout: 5))
        capture(app, name: "默认连接")
        app.buttons["menuRow_\(profileName)"].tap()
        app.buttons["default_\(profileName)"].tap()
        XCTAssertFalse(app.staticTexts["isDefault_\(profileName)"].exists)
    }

    func testLandscapeSaveRemainsVisible() throws {
        if UIDevice.current.userInterfaceIdiom == .pad { throw XCTSkip("仅 iPhone 短屏流程") }
        let app = try launch()
        let orientation = XCUIDevice.shared.orientation
        defer { XCUIDevice.shared.orientation = orientation }
        app.buttons["addProfile"].tap()
        XCUIDevice.shared.orientation = .landscapeLeft
        let landscape = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            let frame = app.windows.firstMatch.frame
            let network = app.staticTexts["networkSection"]
            let address = app.textFields["urlField"]
            return frame.width > frame.height && network.exists && network.isHittable &&
                network.frame.midX > address.frame.maxX
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [landscape], timeout: 8), .completed)
        XCTAssertTrue(app.textFields["nameField"].waitForExistence(timeout: 5))
        let save = app.buttons["saveProfile"]
        XCTAssertTrue(save.isHittable)
        XCTAssertLessThanOrEqual(save.frame.maxY, app.windows.firstMatch.frame.maxY)
        let screenshot = XCUIScreen.main.screenshot()
        XCTAssertGreaterThan(screenshot.image.size.width, screenshot.image.size.height)
        let attachment = XCTAttachment(screenshot: screenshot)
        attachment.name = "横屏添加连接"
        attachment.lifetime = .keepAlways
        add(attachment)
    }

}
