import XCTest

final class LocalizationUITests: XCTestCase {
    func testEnglishAndChineseNativeNavigation() {
        for (language, title, settings) in [("en", "Connections", "Settings"), ("zh-Hans", "连接", "设置")] {
            let app = testApplication()
            app.launchArguments += ["-AppleLanguages", "(\(language))", "-AppleLocale", language == "en" ? "en_US" : "zh_CN"]
            app.launchEnvironment["DSH_TEST_VAULT_RESET"] = "1"
            app.launch()
            XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 10))
            app.buttons["emptyAddProfile"].tap()
            let save = app.buttons["saveProfile"]
            XCTAssertTrue(save.waitForExistence(timeout: 5))
            XCTAssertEqual(save.label, language == "en" ? "Save and Open" : "保存并打开")
            let form = XCTAttachment(screenshot: app.screenshot())
            form.name = "Connection Form - \(language)"; form.lifetime = .keepAlways
            add(form)
            app.terminate()
            app.launch()
            app.buttons["openSettings"].tap()
            XCTAssertTrue(app.navigationBars[settings].waitForExistence(timeout: 5))
            XCTAssertTrue(app.buttons["appLanguage"].exists)
            let settingsImage = XCTAttachment(screenshot: app.screenshot())
            settingsImage.name = "Settings - \(language)"; settingsImage.lifetime = .keepAlways
            add(settingsImage)
            app.terminate()
        }
    }
}
