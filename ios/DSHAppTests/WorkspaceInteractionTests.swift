import Foundation
import WebKit
import Testing
@testable import DSHApp

@MainActor
struct WorkspaceInteractionTests {
    @Test func inactiveWindowRejectsMediaCaptureAndReportsHint() {
        let delegate = InactiveWorkspaceUIDelegate()
        var reported = 0
        delegate.onSuppressedInteraction = { reported += 1 }
        var decision: WKPermissionDecision?
        let returned = delegate.denyMediaCapture { decision = $0 }

        #expect(returned == .deny)
        #expect(decision == .deny)
        #expect(reported == 1)
        #expect(delegate.suppressionCount == 1)
        #expect(WorkspaceWindowPolicy.mediaCaptureDecision(isMainWindow: false) == .deny)
        // The hint follows the process language: the CI simulator may run in English.
        #expect(
            WorkspaceWindowPolicy.inactiveHint == "请先切换为主窗后操作"
                || WorkspaceWindowPolicy.inactiveHint == "Switch this workspace to the main window first."
        )
    }

    @Test func inactiveWindowRejectsFileSelection() {
        let delegate = InactiveWorkspaceUIDelegate()
        var reported = 0
        delegate.onSuppressedInteraction = { reported += 1 }
        var selection: [URL]? = [URL(string: "https://example.com/")!]
        let returned = delegate.denyFileSelection { selection = $0 }

        #expect(returned == nil)
        #expect(selection == nil)
        #expect(reported == 1)
        #expect(delegate.suppressionCount == 1)
        #expect(!WorkspaceWindowPolicy.allowsFileSelection(isMainWindow: false))
        #expect(WorkspaceWindowPolicy.allowsFileSelection(isMainWindow: true))
    }

    @Test func onlyTheMainWindowKeepsWebInteraction() {
        #expect(WorkspaceWindowPolicy.allowsWebInteraction(isMainWindow: true))
        #expect(!WorkspaceWindowPolicy.allowsWebInteraction(isMainWindow: false))
        #expect(WorkspaceWindowPolicy.mediaCaptureDecision(isMainWindow: true) == .prompt)
    }

    @Test func sessionSwitchesInteractionOffAndBackOnWithItsRole() {
        let profile = ConnectionProfile(id: "inactive", name: "Inactive",
                                        baseUrl: "http://workspace-test.invalid/inactive/",
                                        token: "workspace-test-token")
        let session = WebSession(profile: profile)
        #expect(session.isInteractiveWindow)
        #expect(session.webView.isUserInteractionEnabled)
        #expect(!session.webView.accessibilityElementsHidden)
        #expect(session.webView.uiDelegate === session)

        session.isInteractiveWindow = false
        #expect(!session.webView.isUserInteractionEnabled)
        #expect(session.webView.accessibilityElementsHidden)
        #expect(session.webView.uiDelegate is InactiveWorkspaceUIDelegate)
        #expect(!session.webView.allowsBackForwardNavigationGestures)

        session.isInteractiveWindow = true
        #expect(session.webView.isUserInteractionEnabled)
        #expect(!session.webView.accessibilityElementsHidden)
        #expect(session.webView.uiDelegate === session)
        #expect(session.webView.allowsBackForwardNavigationGestures)
        session.stop()
    }
}
