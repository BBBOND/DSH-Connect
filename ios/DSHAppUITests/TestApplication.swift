import XCTest

/// Explicit bundle selection lets these tests target an isolated debug app.
func testApplication() -> XCUIApplication {
    let identifier = ProcessInfo.processInfo.environment["DSH_TEST_APP_ID"] ?? "com.bbbond.dshapp"
    return XCUIApplication(bundleIdentifier: identifier)
}

func revealWebControls(_ app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
    let handle = app.buttons["webControlsHandle"]
    let more = app.buttons["webMenu"]
    // Start from the docked state so XCTest's own snapshot delay cannot race the idle timer.
    XCTAssertTrue(handle.waitForExistence(timeout: 20), file: file, line: line)
    handle.tap()
    XCTAssertTrue(more.waitForExistence(timeout: 3), file: file, line: line)
}
