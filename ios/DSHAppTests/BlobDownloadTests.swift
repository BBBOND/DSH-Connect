import Foundation
import Testing
@testable import DSHApp

/// DSH Web 的下载是 `URL.createObjectURL(blob)` + anchor 点击，WKWebView 不会把它交给
/// 导航代理，内容由注入脚本经 `dshDownload` 消息回传。这里只测可测的纯逻辑。
struct BlobDownloadTests {
    @Test func decodesPayloadAndKeepsCleanName() throws {
        let pending = try #require(BlobDownload.decode(body: [
            "base64": Data("hello".utf8).base64EncodedString(),
            "name": "报告.md",
            "type": "text/markdown",
        ]))
        #expect(pending.fileName == "报告.md")
        #expect(pending.mimeType == "text/markdown")
        #expect(String(decoding: pending.bytes, as: UTF8.self) == "hello")
    }

    @Test func addsExtensionFromMimeWhenMissing() throws {
        let pending = try #require(BlobDownload.decode(body: [
            "base64": Data("x".utf8).base64EncodedString(),
            "name": "session",
            "type": "application/zip",
        ]))
        #expect(pending.fileName == "session.zip")
    }

    @Test func stripsPathTraversalAndAddsExtension() throws {
        let pending = try #require(BlobDownload.decode(body: [
            "base64": Data("x".utf8).base64EncodedString(),
            "name": "../../etc/passwd\n",
            "type": "text/plain",
        ]))
        #expect(pending.fileName == "passwd.txt")
    }

    @Test func rejectsBrokenOrEmptyPayload() {
        #expect(BlobDownload.decode(body: ["base64": "", "name": "a.txt"]) == nil)
        #expect(BlobDownload.decode(body: ["base64": "!!!not-base64!!!", "name": "a.txt"]) == nil)
        #expect(BlobDownload.decode(body: ["name": "a.txt"]) == nil)
    }

    @Test func fallsBackToGenericNameAndMime() throws {
        let pending = try #require(BlobDownload.decode(body: [
            "base64": Data("x".utf8).base64EncodedString(),
        ]))
        #expect(pending.fileName == "download")
        #expect(pending.mimeType == "application/octet-stream")
    }

    @Test func scriptHooksAnchorsAndPostsToNativeHandler() {
        #expect(BlobDownload.script.contains("blob|data"))
        #expect(BlobDownload.script.contains("HTMLAnchorElement.prototype.click"))
        #expect(BlobDownload.script.contains("messageHandlers.\(BlobDownload.handlerName)"))
        #expect(BlobDownload.script.contains("base64"))
    }
}