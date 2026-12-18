import Foundation

enum ScannedConnection {
    enum ImportError: Error { case invalidCode }

    static func makeProfile(_ raw: String) throws -> ConnectionProfile {
        guard let parsed = TokenURL.parse(raw), let token = parsed.token,
              URLComponents(string: parsed.baseURL)?.host != nil else { throw ImportError.invalidCode }
        // Saving an HTTP address never grants permission to send credentials to it.
        let id = UUID().uuidString
        return ConnectionProfile(id: id, name: ConnectionProfile.scanName(id), baseUrl: parsed.baseURL, token: token)
    }
}

struct ScannedConnectionResult {
    let profile: ConnectionProfile
    let created: Bool
    var requiresHTTPConsent: Bool {
        !ConnectionPolicy.allows(profile.baseUrl, allowHTTP: profile.allowsHTTP)
    }
}

extension ConnectionProfile {
    static func scanName(_ id: String) -> String { "DSH " + id.prefix(6).uppercased() }

    /// Older scans copied the host into the name. Preserve the saved value for editing.
    var privateTitle: String {
        guard let parts = URLComponents(string: baseUrl), let host = parts.host else { return name }
        let title = name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let bare = host.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        let withPort = parts.port.map { "\(host):\($0)".lowercased() }
        return title == bare || title == host.lowercased() || title == withPort ||
            title == baseUrl.lowercased() ? Self.scanName(id) : name
    }
}
