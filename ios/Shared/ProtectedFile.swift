import Foundation
import Darwin

enum ProtectedFile {
    static func write(_ data: Data, to destination: URL) throws {
        let fm = FileManager.default
        var directory = destination.deletingLastPathComponent()
        try fm.createDirectory(at: directory, withIntermediateDirectories: true,
                               attributes: [.protectionKey: FileProtectionType.complete])
        var excluded = URLResourceValues(); excluded.isExcludedFromBackup = true
        try directory.setResourceValues(excluded)
        var temporary = directory.appendingPathComponent(UUID().uuidString + ".pending")
        defer { try? fm.removeItem(at: temporary) }
        try data.write(to: temporary, options: [.completeFileProtection])
        try temporary.setResourceValues(excluded)
        // All fallible metadata work happens before atomic replacement of the committed vault.
        guard rename(temporary.path, destination.path) == 0 else { throw CocoaError(.fileWriteUnknown) }
    }
}
