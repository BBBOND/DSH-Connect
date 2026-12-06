import Foundation
import Darwin

/// Shared by navigation, validation and downloads; consent never applies to public HTTP.
enum ConnectionPolicy {
    static func allows(_ raw: String, privateHTTP: Bool) -> Bool {
        guard let url = URLComponents(string: raw), TokenURL.origin(raw) != nil else { return false }
        if url.scheme?.lowercased() == "https" { return true }
        guard let host = url.host else { return false }
        return isLoopback(host) || (privateHTTP && isPrivateHost(host))
    }

    static func sameOrigin(_ raw: String, base: String) -> Bool {
        TokenURL.origin(base).map { $0 == TokenURL.origin(raw) } ?? false
    }

    static func allowsDownload(_ raw: String, profile: ConnectionProfile) -> Bool {
        sameOrigin(raw, base: profile.baseUrl) && allows(raw, privateHTTP: profile.allowsPrivateHTTP)
    }

    static func isLoopback(_ raw: String) -> Bool {
        let host = cleanHost(raw)
        if host == "localhost" || host.hasSuffix(".localhost") { return true }
        if let ip = ipv4(host) { return ip[0] == 127 }
        if let ip = ipv6(host) { return ip.dropLast().allSatisfy { $0 == 0 } && ip.last == 1 }
        return false
    }

    static func isPrivateHost(_ raw: String) -> Bool {
        let host = cleanHost(raw)
        if isLoopback(host) { return true }
        if let ip = ipv4(host) {
            return ip[0] == 10 || (ip[0] == 172 && (16...31).contains(ip[1])) ||
                (ip[0] == 192 && ip[1] == 168) || (ip[0] == 169 && ip[1] == 254) ||
                (ip[0] == 100 && (64...127).contains(ip[1]))
        }
        if let ip = ipv6(host) {
            if ip[0] & 0xfe == 0xfc || (ip[0] == 0xfe && ip[1] & 0xc0 == 0x80) { return true }
            if ip.prefix(10).allSatisfy({ $0 == 0 }), ip[10] == 0xff, ip[11] == 0xff {
                return isPrivateHost(ip.suffix(4).map(String.init).joined(separator: "."))
            }
            return false
        }
        guard !host.contains(":"), !host.isEmpty,
              host.contains(where: { $0.isLetter }),
              host.allSatisfy({ $0.isLetter || $0.isNumber || $0 == "." || $0 == "-" }) else { return false }
        return !host.contains(".") || [".local", ".lan", ".internal", ".home", ".ts.net"].contains { host.hasSuffix($0) }
    }

    /// WebKit content rules also cover subresources, which navigation delegates do not see.
    static func contentRules(for profile: ConnectionProfile) throws -> String {
        var rules: [[String: Any]] = [["trigger": ["url-filter": "^http://"], "action": ["type": "block"]]]
        if let parts = URLComponents(string: profile.baseUrl), parts.scheme == "http",
           let host = parts.host, allows(profile.baseUrl, privateHTTP: profile.allowsPrivateHTTP) {
            let port = parts.port ?? 80
            let suffix = port == 80 ? "(:80)?" : ":\(port)"
            let pattern = "^http://" + NSRegularExpression.escapedPattern(for: host) + suffix + "/"
            rules.append(["trigger": ["url-filter": pattern], "action": ["type": "ignore-previous-rules"]])
        }
        return String(decoding: try JSONSerialization.data(withJSONObject: rules, options: [.sortedKeys]), as: UTF8.self)
    }

    private static func cleanHost(_ raw: String) -> String {
        raw.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "[]."))
    }
    private static func ipv4(_ host: String) -> [UInt8]? {
        var address = in_addr()
        guard inet_pton(AF_INET, host, &address) == 1 else { return nil }
        return withUnsafeBytes(of: &address) { Array($0) }
    }
    private static func ipv6(_ host: String) -> [UInt8]? {
        var address = in6_addr()
        guard inet_pton(AF_INET6, host, &address) == 1 else { return nil }
        return withUnsafeBytes(of: &address) { Array($0) }
    }
}

struct SessionAuthentication {
    private(set) var retried = false
    static let unsupportedMessage = "不支持 HTTP Basic/Digest 等密码认证，请使用 DSH Token 或网页登录。"

    static func unsupportedChallenge(_ value: String?) -> Bool {
        guard let value else { return false }
        return value.range(of: #"(?:^|,)\s*(?:Basic|Digest|NTLM|Negotiate)(?:\s|$)"#,
                           options: .caseInsensitive.union(.regularExpression)) != nil
    }

    mutating func recoveryURL(status: Int, url: String, challenge: String?, profile: ConnectionProfile) -> URL? {
        guard status == 401, !retried, !Self.unsupportedChallenge(challenge),
              ConnectionPolicy.sameOrigin(url, base: profile.baseUrl),
              let token = profile.token, !token.isEmpty else { return nil }
        retried = true
        return URL(string: TokenURL.assemble(profile.baseUrl, "token", token))
    }
}
