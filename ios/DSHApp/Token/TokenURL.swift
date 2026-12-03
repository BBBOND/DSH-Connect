import Foundation

struct ParsedLaunchURL: Equatable, Sendable {
    var baseURL: String
    var credentialParamName: String?
    var token: String?
}

enum TokenURL {
    static let credentialParam = "token"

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
            if name == credentialParam { tokens.append(value) } else { retained.append(String(part)) }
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
        guard let c = URLComponents(string: raw), let scheme = c.scheme?.lowercased(),
              let host = c.host?.lowercased(), ["https", "http"].contains(scheme) else { return nil }
        return "\(scheme)://\(host):\(c.port ?? (scheme == "https" ? 443 : 80))"
    }

    static func safeExternal(_ url: URL?, token: String?) -> URL? {
        guard let url, ["https", "http", "mailto", "tel"].contains(url.scheme?.lowercased() ?? ""),
              var c = URLComponents(url: url, resolvingAgainstBaseURL: false), c.user == nil, c.password == nil else { return nil }
        // Never forward credentials, including copies nested in redirect query values or fragments.
        let decoded = url.absoluteString.removingPercentEncoding ?? url.absoluteString
        if let token, !token.isEmpty, decoded.contains(token) { return nil }
        if c.queryItems?.contains(where: { $0.name.lowercased() == credentialParam }) == true { return nil }
        c.fragment = nil
        return c.url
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
