import Foundation
import Testing
@testable import DSHApp

struct LocalizationTests {
    @Test(arguments: ["en", "zh-Hans"])
    func bundledLanguagesCoverNavigationErrorsAndFormatting(_ language: String) throws {
        let path = try #require(Bundle.main.path(forResource: language, ofType: "lproj"))
        let bundle = try #require(Bundle(path: path))
        let settings = String(localized: "设置", bundle: bundle)
        #expect(settings == (language == "en" ? "Settings" : "设置"))
        let save = String(localized: "保存并打开", bundle: bundle)
        #expect(save == (language == "en" ? "Save and Open" : "保存并打开"))
        let name = "Example 工作台"
        let format = bundle.localizedString(forKey: "删除“%@”？", value: nil, table: nil)
        let text = String(format: format, name)
        #expect(text.contains(name))
        #expect(!text.contains("%@"))
        let permission = bundle.localizedString(forKey: "NSCameraUsageDescription", value: nil, table: "InfoPlist")
        #expect(permission != "NSCameraUsageDescription")
        if language == "en" { #expect(!permission.contains("摄像头")) }
    }
}
