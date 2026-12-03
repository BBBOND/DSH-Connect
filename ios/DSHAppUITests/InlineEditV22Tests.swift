import XCTest
final class InlineEditV22Tests: XCTestCase {
    func testInnerInlineCreateAndEdit() throws {
        let app = XCUIApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = "[{\"name\":\"NAS\",\"baseUrl\":\"https://dsh.example.com:8443/\",\"makeDefault\":false},{\"name\":\"Mac Studio\",\"baseUrl\":\"https://studio.example.ts.net/\",\"makeDefault\":false}]"
        app.launch()
        let add = app.buttons["addProfile"]
        XCTAssertTrue(add.waitForExistence(timeout: 20))
        guard (add.value as? String) == "inline" else {
            throw XCTSkip("仅 Duo 内屏运行；外屏/普通 iPhone 保持 Push")
        }
        add.tap()
        let url = app.textFields["urlField"]
        XCTAssertTrue(url.waitForExistence(timeout: 8), "右侧应原位显示新增表单")
        XCTAssertTrue(app.staticTexts["Mac Studio"].exists, "新增时左侧列表应保留")
        url.tap(); sleep(1); url.typeText("https://inline.example.com:8443/")
        XCTAssertTrue((url.value as? String)?.contains("inline.example.com") == true)
        app.buttons["saveProfile"].tap()
        XCTAssertTrue(app.staticTexts["inline.example.com"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["cancelEmbeddedEdit"].exists)

        let edit = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'detailEdit_'")).firstMatch
        XCTAssertTrue(edit.waitForExistence(timeout: 5)); edit.tap()
        XCTAssertTrue(app.buttons["cancelEmbeddedEdit"].waitForExistence(timeout: 5), "编辑应原位显示")
        XCTAssertTrue(app.staticTexts["Mac Studio"].exists, "编辑时左侧列表应保留")
        app.buttons["cancelEmbeddedEdit"].tap()
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'detailOpen_'")).firstMatch.waitForExistence(timeout: 5))
    }

    func testDraftGuardOnSelection() throws {
        let app = XCUIApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = "[{\"name\":\"NAS\",\"baseUrl\":\"https://dsh.example.com:8443/\",\"makeDefault\":false},{\"name\":\"Mac Studio\",\"baseUrl\":\"https://studio.example.ts.net/\",\"makeDefault\":false}]"
        app.launch()
        let add = app.buttons["addProfile"]
        XCTAssertTrue(add.waitForExistence(timeout: 20))
        guard (add.value as? String) == "inline" else { throw XCTSkip("仅内屏运行") }
        let edit = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'detailEdit_'")).firstMatch
        XCTAssertTrue(edit.waitForExistence(timeout: 8)); edit.tap()
        let url = app.textFields["urlField"]
        XCTAssertTrue(url.waitForExistence(timeout: 8))
        url.tap(); url.typeText("https://draft.example.com/")
        app.staticTexts["Mac Studio"].tap()
        XCTAssertTrue(app.staticTexts["有未保存的修改"].waitForExistence(timeout: 5), "切换连接应提示草稿")
        XCTAssertTrue(app.buttons["继续编辑"].waitForExistence(timeout: 5), "弹窗应提供继续编辑")
        app.buttons["继续编辑"].tap()
        XCTAssertTrue(app.buttons["cancelEmbeddedEdit"].waitForExistence(timeout: 5))
    }

    func testEditStartsCollapsedAndDuplicateCreateKeepsDraft() throws {
        let app = XCUIApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = "[{\"name\":\"NAS\",\"baseUrl\":\"https://dsh.example.com:8443/\",\"makeDefault\":false},{\"name\":\"Mac Studio\",\"baseUrl\":\"https://studio.example.ts.net/\",\"makeDefault\":false}]"
        app.launch()
        let add = app.buttons["addProfile"]
        XCTAssertTrue(add.waitForExistence(timeout: 20))
        guard (add.value as? String) == "inline" else { throw XCTSkip("仅内屏运行") }
        let edit = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'detailEdit_'")).firstMatch
        XCTAssertTrue(edit.waitForExistence(timeout: 8)); edit.tap()
        let url = app.textFields["urlField"]
        XCTAssertTrue(url.waitForExistence(timeout: 8))
        XCTAssertEqual(app.buttons["advancedSettings"].value as? String, "已收起", "首次进入编辑不应自动展开更多设置")
        app.buttons["cancelEmbeddedEdit"].tap()

        add.tap()
        XCTAssertTrue(url.waitForExistence(timeout: 8))
        url.tap(); url.typeText("https://draft.example.com/")
        let before = url.value as? String
        add.tap()
        XCTAssertEqual(url.value as? String, before, "重复点击新增不得清空草稿")
        XCTAssertTrue(app.buttons["cancelEmbeddedEdit"].exists)
    }

    func testPushEditScrollableAndSaveReachable() throws {
        let app = XCUIApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = "[{\"name\":\"NAS\",\"baseUrl\":\"https://dsh.example.com:8443/\",\"makeDefault\":false},{\"name\":\"Mac Studio\",\"baseUrl\":\"https://studio.example.ts.net/\",\"makeDefault\":false}]"
        app.launch()
        let add = app.buttons["addProfile"]
        XCTAssertTrue(add.waitForExistence(timeout: 20))
        guard (add.value as? String) == "push" else { throw XCTSkip("仅外屏/降级单列运行") }
        app.buttons["menuRow_NAS"].tap(); app.buttons["edit_NAS"].tap()
        let url = app.textFields["urlField"]
        XCTAssertTrue(url.waitForExistence(timeout: 8))
        let save = app.buttons["saveProfile"]
        XCTAssertTrue(save.waitForExistence(timeout: 8), "Push 编辑页必须提供保存按钮")
        XCTAssertTrue(save.isHittable, "保存按钮应在首屏固定可见，不需要先滚动")
        let form = app.scrollViews["formScroll"]
        XCTAssertTrue(form.waitForExistence(timeout: 5), "表单仍应可滚动")
        form.swipeUp()
        let advanced = app.buttons["advancedSettings"]
        XCTAssertTrue(advanced.waitForExistence(timeout: 5), "滚动后应能看到更多设置")
        XCTAssertTrue(save.isHittable, "滚动后保存按钮仍应可见")
    }

    func testLandscapeShortScreenKeepsSaveVisible() throws {
        let app = XCUIApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = "[{\"name\":\"NAS\",\"baseUrl\":\"https://dsh.example.com:8443/\",\"makeDefault\":false}]"
        app.launch()
        let add = app.buttons["addProfile"]
        XCTAssertTrue(add.waitForExistence(timeout: 20))
        guard (add.value as? String) == "push" else { throw XCTSkip("仅外屏/降级单列运行") }
        let initial = XCUIDevice.shared.orientation
        XCUIDevice.shared.orientation = .landscapeLeft
        defer { XCUIDevice.shared.orientation = initial }
        app.buttons["menuRow_NAS"].tap(); app.buttons["edit_NAS"].tap()
        XCTAssertTrue(app.textFields["urlField"].waitForExistence(timeout: 8))
        let save = app.buttons["saveProfile"]
        XCTAssertTrue(save.waitForExistence(timeout: 8))
        XCTAssertTrue(save.isHittable, "横屏短屏下保存按钮也必须首屏可见")
    }

    func testInnerDetailManagementActions() throws {
        let app = XCUIApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = "[{\"name\":\"NAS\",\"baseUrl\":\"https://dsh.example.com:8443/\",\"makeDefault\":false},{\"name\":\"Mac Studio\",\"baseUrl\":\"https://studio.example.ts.net/\",\"makeDefault\":false}]"
        app.launch()
        let add = app.buttons["addProfile"]
        XCTAssertTrue(add.waitForExistence(timeout: 20))
        guard (add.value as? String) == "inline" else { throw XCTSkip("仅 Duo 内屏运行") }
        XCTAssertFalse(app.buttons["menuDetail_NAS"].exists)
        let copy = app.buttons["copyDetail_NAS"]
        XCTAssertTrue(copy.waitForExistence(timeout: 8)); copy.tap()
        let defaultButton = app.buttons["default_NAS"]
        XCTAssertTrue(defaultButton.waitForExistence(timeout: 5)); defaultButton.tap()
        XCTAssertTrue(app.staticTexts["默认"].firstMatch.waitForExistence(timeout: 5))
        defaultButton.tap()
        let delete = app.buttons["delete_NAS"]
        if !delete.isHittable { app.scrollViews.firstMatch.swipeUp() }
        XCTAssertTrue(delete.waitForExistence(timeout: 5)); delete.tap()
        XCTAssertTrue(app.alerts.buttons["删除连接"].waitForExistence(timeout: 5))
        app.alerts.buttons["取消"].tap()
        XCTAssertTrue(app.buttons["detailOpen_NAS"].exists)
    }

    func testInlineKeyboardAppears() throws {
        let app = XCUIApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = "[{\"name\":\"NAS\",\"baseUrl\":\"https://dsh.example.com:8443/\",\"makeDefault\":false}]"
        app.launch()
        let add = app.buttons["addProfile"]
        XCTAssertTrue(add.waitForExistence(timeout: 20))
        guard (add.value as? String) == "inline" else { throw XCTSkip("仅内屏运行") }
        let edit = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'detailEdit_'")).firstMatch
        XCTAssertTrue(edit.waitForExistence(timeout: 8)); edit.tap()
        let url = app.textFields["urlField"]
        XCTAssertTrue(url.waitForExistence(timeout: 8)); url.tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5), "内屏编辑应弹出键盘")
        XCTAssertTrue(url.isHittable, "聚焦字段应可见")
    }

    func testOuterKeepsPush() throws {
        let app = XCUIApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = "[{\"name\":\"NAS\",\"baseUrl\":\"https://dsh.example.com:8443/\",\"makeDefault\":false}]"
        app.launch()
        let add = app.buttons["addProfile"]
        XCTAssertTrue(add.waitForExistence(timeout: 20))
        guard (add.value as? String) == "push" else {
            throw XCTSkip("仅外屏/普通 iPhone 运行")
        }
        add.tap()
        XCTAssertTrue(app.textFields["urlField"].waitForExistence(timeout: 8), "外屏应 Push 到新增页")
        XCTAssertFalse(app.buttons["cancelEmbeddedEdit"].exists, "外屏不得使用内联编辑")
        XCTAssertTrue(app.buttons["BackButton"].exists, "外屏新增页应是 Push 路由")
    }
}
