import XCTest

/// 分屏工作区入口链路：
/// - 右上角轻划进入分屏 / 顶部列表按首页顺序展示全部已保存连接；
/// - 点击空槽把主窗网页收进恰好该槽、主窗显示原生连接主页；
/// - 主窗是主页时点空槽，用直连选择器把连接填入该槽；
/// - 点击已占用小窗：主窗是网页时交换，主窗是主页时该槽变空；
/// - 退出全屏 / 回完整主页 / 状态条恢复 / 连接列表长按「添加到分屏」。
final class WorkspaceSplitUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
    }

    override func tearDownWithError() throws {
        let screenshot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        screenshot.name = "分屏工作区"; screenshot.lifetime = .keepAlways; add(screenshot)
        if (testRun?.failureCount ?? 0) > 0 {
            let tree = XCTAttachment(string: testApplication().debugDescription)
            tree.name = "分屏界面结构"; tree.lifetime = .keepAlways; add(tree)
        }
    }

    private func any(_ app: XCUIApplication, _ identifier: String) -> XCUIElement {
        app.descendants(matching: .any)[identifier]
    }

    private func role(_ app: XCUIApplication, _ name: String) -> String? {
        any(app, "splitTopRow_\(name)").value as? String
    }

    @discardableResult
    private func waitUntil(timeout: TimeInterval = 15, _ condition: () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            usleep(120_000)
        }
        return condition()
    }

    private func seed(_ server: FixtureServer, defaultProfile: Bool) -> String {
        let first = defaultProfile ? "\"makeDefault\":true" : "\"makeDefault\":false"
        return """
        [{"name":"Split A","baseUrl":"http://127.0.0.1:\(server.port)/ui/","token":"token-a",\(first)},
         {"name":"Split B","baseUrl":"http://127.0.0.1:\(server.port)/ui/","token":"token-b","makeDefault":false}]
        """
    }

    private func launch(_ server: FixtureServer, defaultProfile: Bool) -> XCUIApplication {
        let app = testApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_CONTROLS_POSITION_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_DISABLE_CONTROLS_IDLE"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = seed(server, defaultProfile: defaultProfile)
        // 关闭切主窗动画：XCUITest 的合成点击若落在 0.26s 动画中间，后续点击偶尔不被 SwiftUI 识别。
        app.launchArguments += ["-appearance.reduceMotion", "YES"]
        app.launch()
        return app
    }

    /// 状态切换后 SwiftUI 偶尔吞掉紧跟着的合成点击：点一次后短暂等待条件成立，未成立再重试。
    private func tapUntil(_ element: XCUIElement, timeout: TimeInterval = 15, _ condition: () -> Bool) {
        let deadline = Date().addingTimeInterval(timeout)
        repeat {
            element.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            if waitUntil(timeout: 1.2, condition) { return }
        } while Date() < deadline
        XCTFail("tapUntil timed out")
    }

    private func dragUntil(from start: XCUICoordinate, to end: XCUICoordinate,
                           timeout: TimeInterval = 15, _ condition: () -> Bool) {
        let deadline = Date().addingTimeInterval(timeout)
        repeat {
            start.press(forDuration: 0.05, thenDragTo: end)
            if waitUntil(timeout: 1.5, condition) { return }
        } while Date() < deadline
        XCTFail("dragUntil timed out")
    }

    private func waitForFullscreenWeb(_ app: XCUIApplication, timeout: TimeInterval = 20) {
        let menu = app.buttons["webMenu"]
        let handle = app.buttons["webControlsHandle"]
        let predicate = NSPredicate(format: "exists == true")
        let expectation = XCTNSPredicateExpectation(predicate: predicate, object: menu)
        let handleExpectation = XCTNSPredicateExpectation(predicate: predicate, object: handle)
        _ = XCTWaiter.wait(for: [expectation, handleExpectation], timeout: timeout)
        XCTAssertTrue(menu.exists || handle.exists, "应回到全屏工作区")
    }

    /// 从默认连接 A 全屏开始：右上角轻划进入分屏 → 空槽收纳 A → 顶部列表打开未打开的 B →
    /// 小窗交换 → 主页时点小窗 → 退出全屏；并断言切换全程没有新的网络请求（不重载）。
    func testCornerSwipeEmptySlotHomeAndTopListOpen() throws {
        let server = try FixtureServer(mode: .exchange); try server.start(); defer { server.stop() }
        let app = launch(server, defaultProfile: true)
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 20))

        // 屏幕右上角向左轻划进入分屏（不触碰左边缘的返回手势）。
        let web = app.webViews.firstMatch
        let corner = web.coordinate(withNormalizedOffset: CGVector(dx: 0.96, dy: 0.02))
        corner.press(forDuration: 0.05, thenDragTo: corner.withOffset(CGVector(dx: -90, dy: 0)))

        // 当前工作区成为主窗，出现三个空槽；顶部列表按首页顺序展示所有已保存连接（含未打开）。
        XCTAssertTrue(app.buttons["splitEmptySlot_0"].waitForExistence(timeout: 10), "右上角轻划应进入分屏")
        XCTAssertTrue(app.buttons["splitEmptySlot_1"].exists)
        XCTAssertTrue(app.buttons["splitEmptySlot_2"].exists)
        XCTAssertEqual(role(app, "Split A"), "primary")
        XCTAssertTrue(any(app, "splitTopRow_Split B").exists, "未打开的已保存连接也必须在顶部列表里")
        XCTAssertEqual(role(app, "Split B"), "closed")

        // 点击空槽 0：当前主窗 A 原样收进槽 0，主窗改为应用连接主页，分屏保持可见。
        tapUntil(app.buttons["splitEmptySlot_0"]) { any(app, "splitHome").exists }
        XCTAssertTrue(any(app, "splitHome").waitForExistence(timeout: 10), "空槽收纳主窗后右侧应显示连接主页")
        XCTAssertTrue(any(app, "splitSlot_Split A").waitForExistence(timeout: 10), "A 必须原样进入被点的槽 0")
        XCTAssertFalse(app.buttons["splitEmptySlot_0"].exists)
        XCTAssertTrue(app.buttons["splitEmptySlot_1"].exists && app.buttons["splitEmptySlot_2"].exists,
                      "收纳后仍应停留在分屏")
        XCTAssertEqual(role(app, "Split A"), "side")

        // 顶部列表点未打开的 B：在主窗打开；A 仍是槽 0 的小窗，主页让位给 B。
        tapUntil(any(app, "splitTopRow_Split B")) { any(app, "splitTopRow_Split B").value as? String == "primary" }
        XCTAssertTrue(waitUntil { server.requests.contains { $0.lowercased().contains("get /ui/?token=token-b") } },
                      "点未打开的 B 应新建会话并交换 token")
        XCTAssertTrue(waitUntil { any(app, "splitTopRow_Split B").value as? String == "primary" },
                      "B 应进入主窗")
        XCTAssertTrue(any(app, "splitSlot_Split A").exists, "原小窗 A 留在槽 0")
        XCTAssertFalse(any(app, "splitHome").exists)
        XCTAssertTrue(waitUntil {
            server.requests.filter { $0.hasPrefix("GET /ui/ ") }.count >= 2
        }, "A/B 两个网页都应已加载完成")

        // 点击小窗 A：与主窗 B 交换位置（A 主窗、B 槽 0），不重建会话。
        tapUntil(any(app, "splitSlot_Split A")) { any(app, "splitSlot_Split B").exists }
        XCTAssertTrue(any(app, "splitSlot_Split B").waitForExistence(timeout: 10), "原主窗 B 应降为小窗")
        XCTAssertFalse(any(app, "splitSlot_Split A").exists)
        XCTAssertEqual(role(app, "Split A"), "primary")
        XCTAssertEqual(role(app, "Split B"), "side")

        // 再点槽 0 的 B：交换回来（B 主窗、A 槽 0）。
        tapUntil(any(app, "splitSlot_Split B")) { role(app, "Split B") == "primary" }
        XCTAssertTrue(any(app, "splitSlot_Split A").waitForExistence(timeout: 10))
        Thread.sleep(forTimeInterval: 0.5)

        // 点击空槽 1：主窗 B 原样进入槽 1，主窗再次显示连接主页；A 仍在槽 0。
        tapUntil(app.buttons["splitEmptySlot_1"]) { any(app, "splitHome").exists }
        XCTAssertTrue(any(app, "splitHome").waitForExistence(timeout: 10))
        XCTAssertTrue(any(app, "splitSlot_Split B").waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["splitEmptySlot_1"].exists)
        XCTAssertTrue(any(app, "splitSlot_Split A").exists)
        Thread.sleep(forTimeInterval: 1.0)

        // 主窗是主页时点已占用的小窗 A：A 恢复为主窗，原槽 0 变空，B 仍在槽 1。
        tapUntil(any(app, "splitSlot_Split A")) { app.buttons["splitEmptySlot_0"].exists }
        XCTAssertTrue(app.buttons["splitEmptySlot_0"].waitForExistence(timeout: 10), "主页时点小窗应让原槽变空")
        XCTAssertTrue(any(app, "splitSlot_Split B").exists, "其余槽保持位置")
        XCTAssertFalse(any(app, "splitHome").exists)
        XCTAssertEqual(role(app, "Split A"), "primary")

        // 交换 / 收纳 / 主页往返全程不应有新的网页请求。
        let requestsBeforeFullscreen = server.requests.count
        Thread.sleep(forTimeInterval: 0.8)
        XCTAssertEqual(server.requests.count, requestsBeforeFullscreen,
                       "切换主窗 / 收纳空槽不得重载网页")

        // 退出分屏：当前主窗 A 恢复全屏（同一实例），不重载。
        app.buttons["splitExitFullscreen"].tap()
        waitForFullscreenWeb(app)
        XCTAssertFalse(app.buttons["splitEmptySlot_0"].exists)
        Thread.sleep(forTimeInterval: 0.8)
        XCTAssertEqual(server.requests.count, requestsBeforeFullscreen,
                       "退出分屏恢复全屏不得重载网页")
    }

    /// 连接列表长按「添加到分屏」入口 + 状态条恢复 + 主页时用直连选择器填槽 +
    /// 主窗是主页时退出分屏回完整主页、状态条再恢复分屏。
    func testConnectionRowMenuAddsToSplitStatusBarAndSlotPicker() throws {
        let server = try FixtureServer(mode: .exchange); try server.start(); defer { server.stop() }
        let app = launch(server, defaultProfile: false)

        // 无默认连接：停在连接列表。
        let more = app.buttons["menuRow_Split B"].exists ? app.buttons["menuRow_Split B"] : app.popUpButtons["menuRow_Split B"]
        XCTAssertTrue(more.waitForExistence(timeout: 20), "连接行应有更多操作菜单")
        more.tap()
        let addToSplit = any(app, "split_Split B")
        XCTAssertTrue(addToSplit.waitForExistence(timeout: 5), "行菜单应有「添加到分屏」")
        addToSplit.tap()

        // 进入分屏：B 占用主窗，三个空槽；顶部仍按首页顺序显示 A、B。
        XCTAssertTrue(app.buttons["splitEmptySlot_0"].waitForExistence(timeout: 10))
        XCTAssertTrue(any(app, "splitTopRow_Split B").exists, "该连接应占用主窗")
        XCTAssertEqual(role(app, "Split B"), "primary")
        XCTAssertEqual(role(app, "Split A"), "closed")

        // 返回连接主页：阵列进入运行中托架，状态条显示 1 个工作区。
        app.buttons["splitConnections"].tap()
        let statusBar = any(app, "splitStatusBar")
        XCTAssertTrue(statusBar.waitForExistence(timeout: 10))
        XCTAssertTrue(statusBar.label.contains("1"), "状态条应显示 1 个工作区: \(statusBar.label)")

        // 状态条点击回到分屏：排列与退出前一致（B 主窗）。
        tapUntil(statusBar) { app.buttons["splitEmptySlot_0"].exists }
        XCTAssertTrue(app.buttons["splitEmptySlot_0"].waitForExistence(timeout: 10))
        XCTAssertEqual(role(app, "Split B"), "primary")

        // 点击空槽 0：B 收进槽 0，主窗改为连接主页（分屏保持可见）。
        tapUntil(app.buttons["splitEmptySlot_0"]) { any(app, "splitHome").exists }
        XCTAssertTrue(any(app, "splitHome").waitForExistence(timeout: 10))
        XCTAssertTrue(any(app, "splitSlot_Split B").waitForExistence(timeout: 10))

        // 主窗已经是主页：点空槽 1 弹出直连选择器，只能选未在阵列里的 A，并恰好填入槽 1。
        app.buttons["splitEmptySlot_1"].tap()
        let pickerA = any(app, "splitPicker_Split A")
        XCTAssertTrue(pickerA.waitForExistence(timeout: 10), "主页时点空槽应能从直连选择器填槽")
        XCTAssertFalse(any(app, "splitPicker_Split B").exists, "已在阵列里的连接不应出现在选择器里")
        tapUntil(pickerA) { any(app, "splitSlot_Split A").exists }
        XCTAssertTrue(any(app, "splitSlot_Split A").waitForExistence(timeout: 20), "所选 A 应进入恰好槽 1")
        XCTAssertTrue(any(app, "splitHome").exists, "主窗应继续显示连接主页")
        XCTAssertTrue(any(app, "splitSlot_Split B").exists, "槽 0 的 B 不动")
        XCTAssertFalse(app.buttons["splitEmptySlot_1"].exists)
        XCTAssertEqual(role(app, "Split A"), "side")

        // 主窗是主页时退出分屏：回到完整连接主页（不是网页全屏），运行状态条保留并可恢复分屏。
        app.buttons["splitExitFullscreen"].tap()
        let rootBar = any(app, "splitStatusBar")
        XCTAssertTrue(rootBar.waitForExistence(timeout: 10), "主窗是主页时退出分屏应回完整主页并保留状态条")
        XCTAssertTrue(rootBar.label.contains("2"), "状态条应显示 2 个工作区: \(rootBar.label)")
        XCTAssertTrue(app.buttons["addProfile"].waitForExistence(timeout: 5), "应回到完整连接主页")
        XCTAssertFalse(any(app, "splitHome").exists)

        tapUntil(rootBar) { any(app, "splitHome").exists }
        XCTAssertTrue(any(app, "splitHome").waitForExistence(timeout: 10), "状态条应恢复分屏（主窗主页）")
        XCTAssertTrue(any(app, "splitSlot_Split B").exists)
        XCTAssertTrue(any(app, "splitSlot_Split A").exists)
        XCTAssertTrue(app.buttons["splitEmptySlot_2"].exists)
    }
}

extension WorkspaceSplitUITests {
    /// 主窗显示连接主页时，主页里的连接按钮同样把该连接在主窗打开（不新开全屏）。
    func testEmbeddedHomeOpensConnectionInMain() throws {
        let server = try FixtureServer(mode: .exchange); try server.start(); defer { server.stop() }
        let app = launch(server, defaultProfile: true)
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 20))

        let web = app.webViews.firstMatch
        let corner = web.coordinate(withNormalizedOffset: CGVector(dx: 0.96, dy: 0.02))
        corner.press(forDuration: 0.05, thenDragTo: corner.withOffset(CGVector(dx: -90, dy: 0)))
        XCTAssertTrue(app.buttons["splitEmptySlot_0"].waitForExistence(timeout: 10))

        app.buttons["splitEmptySlot_0"].tap()
        XCTAssertTrue(any(app, "splitHome").waitForExistence(timeout: 10))

        let openB = any(app, "open_Split B")
        XCTAssertTrue(openB.waitForExistence(timeout: 10), "主窗主页应是可用的连接列表")
        tapUntil(openB) { any(app, "splitTopRow_Split B").value as? String == "primary" }
        XCTAssertTrue(waitUntil { any(app, "splitTopRow_Split B").value as? String == "primary" },
                      "主页点连接应在主窗打开")
        XCTAssertFalse(any(app, "splitHome").exists)
        XCTAssertTrue(any(app, "splitSlot_Split A").exists, "原主窗 A 仍在槽 0")
    }

    /// 小窗向左划出：移除窗口并释放其槽位。
    func testSwipeOutSlotRemovesWindowAndFreesSlot() throws {
        let server = try FixtureServer(mode: .exchange); try server.start(); defer { server.stop() }
        let app = launch(server, defaultProfile: true)
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 20))

        let web = app.webViews.firstMatch
        let corner = web.coordinate(withNormalizedOffset: CGVector(dx: 0.96, dy: 0.02))
        corner.press(forDuration: 0.05, thenDragTo: corner.withOffset(CGVector(dx: -90, dy: 0)))
        XCTAssertTrue(app.buttons["splitEmptySlot_0"].waitForExistence(timeout: 10))

        app.buttons["splitEmptySlot_0"].tap()               // A → 槽 0，主页
        XCTAssertTrue(any(app, "splitSlot_Split A").waitForExistence(timeout: 10))
        any(app, "splitTopRow_Split B").tap()               // B → 主窗
        XCTAssertTrue(waitUntil { any(app, "splitTopRow_Split B").value as? String == "primary" })
        Thread.sleep(forTimeInterval: 0.5)

        let slot = any(app, "splitSlot_Split A")
        let start = slot.coordinate(withNormalizedOffset: CGVector(dx: 0.8, dy: 0.5))
        dragUntil(from: start, to: start.withOffset(CGVector(dx: -70, dy: 0))) {
            app.buttons["splitEmptySlot_0"].exists
        }

        XCTAssertTrue(app.buttons["splitEmptySlot_0"].waitForExistence(timeout: 10), "划出后槽位应恢复为占位")
        XCTAssertFalse(any(app, "splitSlot_Split A").exists)
        XCTAssertEqual(role(app, "Split B"), "primary")
    }
}
