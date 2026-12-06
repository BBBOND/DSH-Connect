import Foundation

enum ScannedConnection {
    enum ImportError: Error { case invalidCode, publicHTTP }

    static func makeProfile(_ raw: String) throws -> ConnectionProfile {
        guard let parsed = TokenURL.parse(raw), let token = parsed.token,
              let host = URLComponents(string: parsed.baseURL)?.host else { throw ImportError.invalidCode }
        // Saving a private HTTP address does not grant permission to send credentials to it.
        guard ConnectionPolicy.allows(parsed.baseURL, privateHTTP: true) else { throw ImportError.publicHTTP }
        return ConnectionProfile(name: host, baseUrl: parsed.baseURL, token: token)
    }
}

struct ScannedConnectionResult {
    let profile: ConnectionProfile
    let created: Bool
    var requiresPrivateHTTPConsent: Bool {
        !ConnectionPolicy.allows(profile.baseUrl, privateHTTP: profile.allowsPrivateHTTP)
    }
}
