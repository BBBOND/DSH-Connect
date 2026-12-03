import Testing
import CoreGraphics
@testable import DSHApp

@Suite("Toolbar layout")
struct ToolbarLayoutTests {
    @Test func portraitPhoneKeepsTitle() {
        #expect(ToolbarLayout.isSideToolbar(width: 393, height: 852, trailingInset: 0) == false)
    }

    @Test func landscapeUsesSideToolbar() {
        #expect(ToolbarLayout.isSideToolbar(width: 951, height: 669, trailingInset: 0))
    }

    @Test func trailingInsetAloneCounts() {
        // 竖屏但右侧被相机/工具栏占位时同样按侧边处理。
        #expect(ToolbarLayout.isSideToolbar(width: 669, height: 951, trailingInset: 60))
        #expect(ToolbarLayout.isSideToolbar(width: 669, height: 951, trailingInset: 20) == false)
    }
}
