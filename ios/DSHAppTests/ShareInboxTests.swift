import Foundation
import Testing
@testable import DSHApp

/// 分享收件箱（specs/connection-profiles「通过分享面板添加」）：加密落盘、无明文、确认导入后清理。
@Suite("Share Inbox", .serialized)
struct ShareInboxTests {
    @Test func enqueueEncryptsAndPeekDecrypts() throws {
        try ShareInbox.resetForNewInstallation()
        let launch = "https://dsh.example.com/ui/?token=share-secret-123"
        try ShareInbox.enqueue(launch)
        let pending = try #require(try ShareInbox.peek())
        #expect(pending.url == launch)
        // 密封文件不得包含链接或 token 明文。
        let dir = try #require(FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: ShareInbox.group)?.appendingPathComponent("EncryptedInbox"))
        let sealed = try FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil).first { $0.pathExtension == "sealed" }
        let raw = try Data(contentsOf: try #require(sealed))
        #expect(String(decoding: raw, as: UTF8.self).contains("share-secret-123") == false)
        #expect(String(decoding: raw, as: UTF8.self).contains("dsh.example.com") == false)
        try ShareInbox.acknowledge(pending.id)
        #expect(try ShareInbox.peek() == nil)
    }

    @Test func enqueueRejectsGarbage() {
        #expect(throws: ShareInboxError.self) { try ShareInbox.enqueue("not a url") }
        #expect(throws: ShareInboxError.self) { try ShareInbox.enqueue("https://example.com/?token=a&token=b") }
    }

    @Test func acknowledgeRejectsPathTraversal() {
        #expect(throws: ShareInboxError.self) { try ShareInbox.acknowledge("../../etc/passwd") }
    }
}
