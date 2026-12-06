import Foundation

struct ParsedLaunchURL: Equatable, Sendable {
    var baseURL: String
    var credentialParamName: String?
    var token: String?
}

enum TokenURL {
    static let credentialParam = "token"
    static let sensitiveParameters: Set<String> = [
        "token", "access_token", "refresh_token", "id_token", "auth", "authorization",
        "password", "passwd", "secret", "client_secret", "api_key", "apikey", "session",
        "sessionid", "session_id", "sig", "signature", "jwt", "credential", "code", "ticket"
    ]

    // Decode query values as application/x-www-form-urlencoded, matching URLSearchParams.
    static func decodeQuery(_ value: String) -> String? {
        value.replacingOccurrences(of: "+", with: " ").removingPercentEncoding
    }

    static func parse(_ raw: String) -> ParsedLaunchURL? {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard text.utf8.count <= 32_768, validEscapes(text),
              !text.contains(where: { $0.isWhitespace || $0.isNewline }),
              var c = URLComponents(string: text),
              let scheme = c.scheme?.lowercased(), ["http", "https"].contains(scheme),
              let host = c.host, !host.isEmpty, c.user == nil, c.password == nil,
              c.port.map({ (1...65535).contains($0) }) ?? true else { return nil }
        c.scheme = scheme
        c.host = host.lowercased()
        if c.percentEncodedPath.isEmpty { c.percentEncodedPath = "/" }
        var retained: [String] = []
        var tokens: [String] = []
        for part in (c.percentEncodedQuery ?? "").split(separator: "&", omittingEmptySubsequences: false) {
            if part.isEmpty { continue }
            let pair = part.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
            guard let name = decodeQuery(String(pair[0])),
                  let value = decodeQuery(pair.count == 2 ? String(pair[1]) : "") else { return nil }
            let key = name.lowercased()
            if key == credentialParam { tokens.append(value) }
            else if !sensitiveParameters.contains(key) { retained.append(String(part)) }
        }
        guard tokens.count <= 1 else { return nil }
        c.percentEncodedQuery = retained.isEmpty ? nil : retained.joined(separator: "&")
        // Fragments are not sent to servers and may contain copied credentials.
        c.fragment = nil
        guard let url = c.url else { return nil }
        return ParsedLaunchURL(baseURL: url.absoluteString, credentialParamName: tokens.isEmpty ? nil : credentialParam,
                               token: tokens.first.flatMap { $0.isEmpty ? nil : $0 })
    }

    static func assemble(_ baseURL: String, _ credentialParamName: String?, _ token: String?) -> String {
        guard let parsed = parse(baseURL), var c = URLComponents(string: parsed.baseURL) else { return "" }
        guard let name = credentialParamName, !name.isEmpty, let token, !token.isEmpty else { return parsed.baseURL }
        let safe = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~")
        let pair = "\(name.addingPercentEncoding(withAllowedCharacters: safe)!)=\(token.addingPercentEncoding(withAllowedCharacters: safe)!)"
        c.percentEncodedQuery = [c.percentEncodedQuery, pair].compactMap { $0 }.joined(separator: "&")
        return c.url?.absoluteString ?? ""
    }

    static func isCredentialURL(_ raw: String) -> Bool { parse(raw)?.credentialParamName != nil }

    static func origin(_ raw: String) -> String? {
        guard let c = URLComponents(string: raw), c.user == nil, c.password == nil,
              c.port.map({ (1...65535).contains($0) }) ?? true, let scheme = c.scheme?.lowercased(),
              let host = c.host?.lowercased(), ["https", "http"].contains(scheme) else { return nil }
        return "\(scheme)://\(host):\(c.port ?? (scheme == "https" ? 443 : 80))"
    }

    static func safeExternal(_ url: URL?, token: String?) -> URL? {
        guard let url, ["https", "http", "mailto", "tel", "sms", "geo"].contains(url.scheme?.lowercased() ?? ""),
              var c = URLComponents(url: url, resolvingAgainstBaseURL: false), c.user == nil, c.password == nil else { return nil }
        // Never forward credentials, including copies nested in redirect query values or fragments.
        let decoded = url.absoluteString.removingPercentEncoding ?? url.absoluteString
        if let token, !token.isEmpty, decoded.contains(token) { return nil }
        // Explicit credential URLs remain refused; other sensitive query fields are removed.
        if c.queryItems?.contains(where: { $0.name.lowercased() == credentialParam }) == true { return nil }
        let query = c.percentEncodedQuery?.split(separator: "&").filter { part in
            let name = String(part.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)[0])
            guard let decoded = decodeQuery(name) else { return false }
            return !sensitiveParameters.contains(decoded.lowercased())
        }.joined(separator: "&")
        c.percentEncodedQuery = query.flatMap { $0.isEmpty ? nil : $0 }
        c.fragment = nil
        return c.url
    }

    static func publicAddress(_ raw: String) -> String? {
        guard let parsed = parse(raw), var parts = URLComponents(string: parsed.baseURL) else { return nil }
        parts.query = nil; parts.fragment = nil
        return parts.url?.absoluteString
    }

    private static func validEscapes(_ text: String) -> Bool {
        let bytes = Array(text.utf8)
        let hex: (UInt8) -> Bool = { (48...57).contains($0) || (65...70).contains($0) || (97...102).contains($0) }
        for i in bytes.indices where bytes[i] == 37 {
            guard i + 2 < bytes.count, hex(bytes[i + 1]), hex(bytes[i + 2]) else { return false }
        }
        return true
    }
}
