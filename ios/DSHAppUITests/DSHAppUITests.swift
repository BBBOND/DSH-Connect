import XCTest

final class DSHAppUITests: XCTestCase {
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
    }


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
    func testColdLaunchWithoutDefaultKeepsSelection() throws {
        let app = XCUIApplication(); app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"; app.launch()
        // v2 连接主页：0 连接显示空状态，经「添加连接」进入绑定页
        let emptyAdd = app.buttons["emptyAddProfile"]
        let url = app.textFields["urlField"]
        if !url.waitForExistence(timeout: 5) {
            let add = emptyAdd.exists ? emptyAdd : app.buttons["addProfile"]
            XCTAssertTrue(add.waitForExistence(timeout: 15), "空状态应提供添加连接按钮")
            add.tap()
        }
        XCTAssertTrue(url.waitForExistence(timeout: 15))
        url.tap(); url.typeText("https://10.255.255.3/\n\n")
        // 不依赖名称输入（模拟器键盘焦点不稳定）；用 host 作为连接名验证冷启动
        app.buttons["saveProfile"].tap()
        // 保存并打开后回到连接主页，再验证列表
        if app.buttons["BackButton"].waitForExistence(timeout: 20) {
            app.buttons["BackButton"].tap()
        }
        XCTAssertTrue(waitForRow(app, "10.255.255.3"))
        app.terminate(); app.launchEnvironment.removeValue(forKey: "DSH_TEST_VAULT_RESET"); app.launch()
        XCTAssertTrue(waitForRow(app, "10.255.255.3"))
        XCTAssertFalse(app.buttons["webMenu"].exists)
    }
}
