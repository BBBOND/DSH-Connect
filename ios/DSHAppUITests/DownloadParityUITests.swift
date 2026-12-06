import XCTest

final class DownloadParityUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
    }

    override func tearDownWithError() throws {
        guard (testRun?.failureCount ?? 0) > 0 else { return }
        let screen = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        screen.name = "下载回归诊断"
        screen.lifetime = .keepAlways
        add(screen)
        let tree = XCTAttachment(string: testApplication().debugDescription)
        tree.name = "下载界面结构"
        tree.lifetime = .keepAlways
        add(tree)
    }

    private func launch(_ server: FixtureServer) -> XCUIApplication {
        let app = testApplication()
        app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
        app.launchEnvironment["DSH_TEST_SEED_PROFILE"] = """
        {"name":"Download Fixture","baseUrl":"http://127.0.0.1:\(server.port)/ui/","token":"fixture-token","makeDefault":true}
        """
        app.launch()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 20))
        XCTAssertTrue(app.webViews.staticTexts["OPAQUE_FRAME_DONE"].waitForExistence(timeout: 10))
        return app
    }

    private func saveButton(_ app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "identifier == %@ OR label IN %@",
            "DOCPicker.actionButton", ["保存", "存储", "Save", "导出", "Export"])).firstMatch
    }

    private func assertExporterAndCancel(_ app: XCUIApplication) {
        XCTAssertTrue(saveButton(app).waitForExistence(timeout: 15), "下载后应在应用内出现系统文件保存界面")
        let cancel = app.buttons.matching(NSPredicate(format: "label IN %@", ["取消", "Cancel"])).firstMatch
        XCTAssertTrue(cancel.waitForExistence(timeout: 5))
        cancel.tap()
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].waitForExistence(timeout: 10))
    }

    func testAuthenticatedHTTPDownloadStaysInApp() throws {
        let server = try FixtureServer(mode: .downloads); try server.start(); defer { server.stop() }
        let app = launch(server)
        XCTAssertFalse(saveButton(app).exists, "不透明来源不能调用下载桥")
        app.webViews.links["DOWNLOAD_HTTP"].tap()
        assertExporterAndCancel(app)
        XCTAssertTrue(server.requests.contains { $0.contains("GET /ui/file ") && $0.lowercased().contains("cookie: sid=fx") })
    }

    func testCrossOriginDownloadRedirectIsRejectedBeforeRequest() throws {
        let foreign = try FixtureServer(mode: .external); try foreign.start(); defer { foreign.stop() }
        let server = try FixtureServer(mode: .downloads, externalPort: foreign.port); try server.start(); defer { server.stop() }
        let app = launch(server)
        app.webViews.links["DOWNLOAD_CROSS"].tap()
        waitForRejection(app)
        XCTAssertTrue(foreign.requests.isEmpty, "下载重定向不能请求另一个 Origin")
        XCTAssertFalse(saveButton(app).exists)
    }

    func testForeignDownloadAttributeNeverOpensExternalBrowser() throws {
        let foreign = try FixtureServer(mode: .external); try foreign.start(); defer { foreign.stop() }
        let server = try FixtureServer(mode: .downloads, externalPort: foreign.port); try server.start(); defer { server.stop() }
        let app = launch(server)
        app.webViews.links["DOWNLOAD_FOREIGN"].tap()
        waitForRejection(app)
        XCTAssertTrue(foreign.requests.isEmpty)
        XCTAssertTrue(app.webViews.staticTexts["DSH_OK"].exists)
    }

    private func waitForRejection(_ app: XCUIApplication) {
        let rejected = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            let banner = app.staticTexts["webBanner"]
            return banner.exists && (banner.label.contains("已阻止") || banner.label.contains("下载未完成"))
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [rejected], timeout: 10), .completed)
    }

    func testBlobAndSameOriginFrameDownloadsUseExporter() throws {
        let server = try FixtureServer(mode: .downloads); try server.start(); defer { server.stop() }
        let app = launch(server)
        XCTAssertTrue(app.webViews.staticTexts["HOOK_READY"].waitForExistence(timeout: 5), "文档开始时应安装下载钩子")
        app.webViews.buttons["DOWNLOAD_BLOB"].tap()
        assertExporterAndCancel(app)
        XCTAssertTrue(app.webViews.staticTexts["BLOB_CLICKED"].waitForExistence(timeout: 5), "网页按钮应完成程序化下载点击")
        let frame = app.webViews.buttons["FRAME_BLOB"]
        for _ in 0..<4 where !frame.isHittable { app.webViews.firstMatch.swipeUp() }
        XCTAssertTrue(frame.isHittable)
        frame.tap()
        assertExporterAndCancel(app)
    }
}
