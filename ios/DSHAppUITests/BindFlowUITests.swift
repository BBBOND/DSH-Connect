import XCTest

/// 绑定与校验核心流程（specs/connection-profiles + specs/token-validation）。
/// 使用不可路由地址触发 networkUnreachable 分类，不依赖外网与真实服务器。
final class BindFlowUITests: XCTestCase {
    override func setUpWithError() throws { continueAfterFailure = false }

    func testBindWithForceSave() throws {
        let app = testApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launch()

        let urlField = app.textFields["urlField"]
        if !urlField.waitForExistence(timeout: 5) {
            let add = app.buttons["emptyAddProfile"].exists ? app.buttons["emptyAddProfile"] : app.buttons["addProfile"]
            XCTAssertTrue(add.waitForExistence(timeout: 15), "空状态应提供添加连接")
            add.tap()
        }
        XCTAssertTrue(urlField.waitForExistence(timeout: 20), "应进入绑定页")
        urlField.tap()
        urlField.typeText("https://10.255.255.1:8443/ui/")
        // 用系统 next 焦点流转进入 Token，避免横屏键盘遮挡点击。
        urlField.typeText("\n")

        let tokenField = app.secureTextFields["tokenField"]
        XCTAssertTrue(tokenField.waitForExistence(timeout: 5), "token 必须使用 SecureField 输入")
        tokenField.typeText("abc123")

        app.buttons["saveProfile"].tap()

        let failure = app.staticTexts["bindError"]
        XCTAssertTrue(failure.waitForExistence(timeout: 30), "应显示校验失败分类文案")
        let forceSave = app.buttons["forceSave"]
        XCTAssertTrue(forceSave.waitForExistence(timeout: 5), "失败时应提供仍要保存")
        app.scrollViews.firstMatch.swipeUp()
        forceSave.tap()

        // 保存并打开：应先进入工作区
        XCTAssertTrue(app.buttons["webMenu"].waitForExistence(timeout: 25), "保存后应打开工作区")

        // 重启后（未设默认）应回到连接列表且连接已落库
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "DSH_TEST_VAULT_RESET")
        app.launch()
        let picker = app.staticTexts["连接"]
        XCTAssertTrue(picker.waitForExistence(timeout: 20), "保存后应进入选择页")
    }

    func testDuplicateTokenURLRejected() throws {
        let app = testApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launch()

        let urlField = app.textFields["urlField"]
        if !urlField.waitForExistence(timeout: 5) {
            let add = app.buttons["emptyAddProfile"].exists ? app.buttons["emptyAddProfile"] : app.buttons["addProfile"]
            XCTAssertTrue(add.waitForExistence(timeout: 15), "空状态应提供添加连接")
            let screen = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            screen.name = "空状态添加连接"; screen.lifetime = .keepAlways; self.add(screen)
            add.tap()
        }
        XCTAssertTrue(urlField.waitForExistence(timeout: 20))
        urlField.tap()
        urlField.typeText("https://10.255.255.1/?token=a&token=b")
        app.buttons["saveProfile"].tap()
        let error = app.staticTexts["bindError"]
        XCTAssertTrue(error.waitForExistence(timeout: 10), "重复 token 参数应被判无效")
        XCTAssertTrue(app.buttons["forceSave"].waitForExistence(timeout: 3) == false, "无效地址不提供仍要保存")
    }
}
