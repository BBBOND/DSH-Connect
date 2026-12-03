import Foundation

enum CredentialEditError: Error, Equatable {
    case replacementRequiredForNewOrigin
}

/// Chooses credentials before any validation request is made. Prefilled credentials are
/// bound to their original server; typing/pasting a replacement is an explicit user action.
enum CredentialEditPolicy {
    static func resolve(originalURL: String?, originalToken: String?, destinationURL: String,
                        tokenText: String, tokenEdited: Bool, explicitlyCleared: Bool) throws -> String? {
        if explicitlyCleared { return nil }
        let sameOrigin = originalURL.map { TokenURL.origin($0) == TokenURL.origin(destinationURL) } ?? false
        if originalToken != nil, !sameOrigin, (!tokenEdited || tokenText.isEmpty) {
            throw CredentialEditError.replacementRequiredForNewOrigin
        }
        if !tokenText.isEmpty { return tokenText }
        return sameOrigin ? originalToken : nil
    }
}
