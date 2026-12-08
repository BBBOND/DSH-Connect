import Foundation

enum ScannedConnection {
    enum ImportError: Error { case invalidCode }

    static func makeProfile(_ raw: String) throws -> ConnectionProfile {
        guard let parsed = TokenURL.parse(raw), let token = parsed.token,
              let host = URLComponents(string: parsed.baseURL)?.host else { throw ImportError.invalidCode }
        // Saving an HTTP address never grants permission to send credentials to it.
        return ConnectionProfile(name: host, baseUrl: parsed.baseURL, token: token)
    }
}

struct ScannedConnectionResult {
    let profile: ConnectionProfile
    let created: Bool
    var requiresHTTPConsent: Bool {
        !ConnectionPolicy.allows(profile.baseUrl, allowHTTP: profile.allowsHTTP)
    }
}
