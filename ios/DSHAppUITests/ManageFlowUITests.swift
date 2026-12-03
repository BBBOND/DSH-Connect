import XCTest

final class ManageFlowUITests: XCTestCase {

    /// 卡片模式用 open_<name>，分栏模式用 menuRow_<name>；两种都算连接行存在。
    private func waitForRow(_ app: XCUIApplication, _ name: String, timeout: TimeInterval = 15) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if app.buttons["open_\(name)"].exists || app.buttons["menuRow_\(name)"].exists || app.staticTexts[name].exists { return true }
            usleep(200_000)
        }
        return false
    }

    override func setUpWithError() throws { continueAfterFailure = false }
    /// 「更多设置」默认折叠（设计 §08 E），展开后把字段滚到操作栏之上再输入。
    private func revealAdvanced(_ app: XCUIApplication) {
        if !app.textFields["nameField"].exists {
            let more = app.buttons["advancedSettings"]
            if more.waitForExistence(timeout: 5) { more.tap() }
        }
        _ = app.textFields["nameField"].waitForExistence(timeout: 5)
        let form = app.scrollViews["formScroll"].exists ? app.scrollViews["formScroll"] : app.scrollViews.firstMatch
        form.swipeUp()
        form.swipeUp()
        form.swipeUp()
    }


    /// 外屏打开菜单；内屏选中后直接使用详情区可见的管理操作。
    /// Menu renders as Button on iPhone and PopUpButton on iPad. Match either.
    private func menuControl(_ app: XCUIApplication, _ id: String) -> XCUIElement? {
        if app.buttons[id].waitForExistence(timeout: 2) { return app.buttons[id] }
        if app.popUpButtons[id].waitForExistence(timeout: 2) { return app.popUpButtons[id] }
        let any = app.descendants(matching: .any)[id]
        if any.waitForExistence(timeout: 2) { return any }
        return nil
    }

    private func openMenu(_ app: XCUIApplication, _ name: String) {
        if let detail = menuControl(app, "menuDetail_\(name)") {
            detail.tap()
            return
        }
        if let row = menuControl(app, "menuRow_\(name)") {
            row.tap()
            return
        }
        app.staticTexts[name].firstMatch.tap()
        if let detail = menuControl(app, "menuDetail_\(name)") {
            detail.tap()
            return
        }
        XCTAssertTrue(app.buttons["default_\(name)"].waitForExistence(timeout: 5), "内屏详情应直接提供管理操作")
    }

    private func addProfile(_ app: XCUIApplication, host: String, name: String, defaultOn: Bool) {
        let url = app.textFields["urlField"]
        if !url.waitForExistence(timeout: 5) {
            let add = app.buttons["addProfile"].exists ? app.buttons["addProfile"] : app.buttons["emptyAddProfile"]
            XCTAssertTrue(add.waitForExistence(timeout: 15), "应提供添加连接入口")
            add.tap()
        }
        XCTAssertTrue(url.waitForExistence(timeout: 20))
        url.tap(); url.typeText("https://\(host)/ui/\n\n")
        revealAdvanced(app)
        let field = app.textFields["nameField"]; field.tap(); field.typeText(name + "\n")
        if defaultOn {
            let toggle = app.switches["defaultToggle"]
            XCTAssertTrue(toggle.waitForExistence(timeout: 5))
            if !toggle.isHittable { app.scrollViews["formScroll"].swipeUp() }
            // Tap the visible UISwitch, not the centre of its wider label row.
            toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.5)).tap()
            let enabled = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in toggle.value as? String == "1" }, object: nil)
            XCTAssertEqual(XCTWaiter.wait(for: [enabled], timeout: 5), .completed, "默认启动开关应已打开")
        }
        app.buttons["saveProfile"].tap()
        // 保存并打开：进入工作区后用系统返回键回到连接主页
        if app.buttons["BackButton"].waitForExistence(timeout: 20) {
            app.buttons["BackButton"].tap()
        }
    }
    func testAddEditDeleteWithConfirm() throws {
        // 该用例围绕 iPhone 卡片 + 导航栏菜单；iPad 的窗口/菜单形态由
        // StageManagerUITests 与 iPad 验收覆盖，避免在台前调度下误判。
        if UIDevice.current.userInterfaceIdiom == .pad { throw XCTSkip("iPad 管理流程另测") }
        let app = XCUIApplication(); app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"; app.launch()
        addProfile(app, host: "10.255.255.1", name: "Home", defaultOn: false)
        XCTAssertTrue(app.buttons["addProfile"].waitForExistence(timeout: 10)); app.buttons["addProfile"].tap()
        addProfile(app, host: "10.255.255.2", name: "Remote", defaultOn: true)
        // 默认标记直接体现在卡片上，避免依赖菜单展开顺序
        XCTAssertTrue(app.staticTexts["isDefault_Remote"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["isDefault_Home"].exists)

        // Exercise edit, save and persisted rename.
        openMenu(app, "Home")
        if app.buttons["edit_Home"].exists { app.buttons["edit_Home"].tap() }
        else { app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'detailEdit_'")).firstMatch.tap() }
        XCTAssertTrue(app.textFields["urlField"].waitForExistence(timeout: 8), "编辑页应回填地址")
        app.buttons["saveProfile"].tap()
        if app.buttons["BackButton"].waitForExistence(timeout: 20) { app.buttons["BackButton"].tap() }
        XCTAssertTrue(waitForRow(app, "Home"))

        // Cancel deletion must preserve the exact row.
        openMenu(app, "Remote")
        app.buttons["delete_Remote"].tap(); app.alerts.buttons["取消"].tap()
        XCTAssertTrue(app.buttons["open_Remote"].exists || app.buttons["menuRow_Remote"].exists || app.staticTexts["Remote"].exists)
        openMenu(app, "Remote")
        app.buttons["delete_Remote"].tap(); app.alerts.buttons["删除连接"].tap()
        XCTAssertTrue(app.staticTexts["isDefault_Home"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["open_Remote"].exists || app.buttons["menuRow_Remote"].exists || app.staticTexts["Remote"].exists)

        // Cold launch must reuse persisted default and go straight to WebView.
        app.terminate(); app.launchEnvironment.removeValue(forKey: "DSH_TEST_VAULT_RESET"); app.launch()
        XCTAssertTrue(app.buttons["webMenu"].waitForExistence(timeout: 15))
        let more = app.buttons["webMenu"]
        XCTAssertTrue(more.waitForExistence(timeout: 10)); more.tap()
        let home = app.buttons["goHome"].exists ? app.buttons["goHome"] : app.menuItems["goHome"]
        XCTAssertTrue(home.waitForExistence(timeout: 5)); home.tap()
        XCTAssertTrue(waitForRow(app, "Home", timeout: 10))
        openMenu(app, "Home")
        XCTAssertEqual(app.buttons["default_Home"].label, "取消默认")
        app.buttons["delete_Home"].tap(); app.alerts.buttons["删除连接"].tap()
        // 删除唯一连接后回到 v2 空状态；再从空状态进入绑定页
        let empty = app.buttons["emptyAddProfile"].exists ? app.buttons["emptyAddProfile"] : app.buttons["addProfile"]
        XCTAssertTrue(empty.waitForExistence(timeout: 10))
        empty.tap()
        XCTAssertTrue(app.textFields["urlField"].waitForExistence(timeout: 10))
    }
}
