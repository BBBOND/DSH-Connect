import Foundation

// Cookie values are credentials too: serialize only inside the encrypted vault.
struct StoredCookie: Codable, Equatable, Sendable {
    var name: String
    var value: String
    var domain: String
    var path: String
    var expires: Date?
    var secure: Bool
    var httpOnly: Bool

    init(_ cookie: HTTPCookie) {
        name = cookie.name; value = cookie.value; domain = cookie.domain; path = cookie.path
        expires = cookie.expiresDate; secure = cookie.isSecure; httpOnly = cookie.isHTTPOnly
    }

    var cookie: HTTPCookie? {
        if let expires, expires <= Date() { return nil }
        var properties: [HTTPCookiePropertyKey: Any] = [.name: name, .value: value, .domain: domain, .path: path]
        // Foundation treats the presence of Secure as true, including the string "FALSE".
        if secure { properties[.secure] = "TRUE" }
        if let expires { properties[.expires] = expires }
        if httpOnly { properties[HTTPCookiePropertyKey("HttpOnly")] = "TRUE" }
        return HTTPCookie(properties: properties)
    }

    func cookieForRestoration(baseURL: String) -> HTTPCookie? {
        guard let cookie else { return nil }
        guard cookie.isSecure, let url = URLComponents(string: baseURL), url.scheme == "http",
              let host = url.host?.lowercased(), !ConnectionPolicy.isLoopback(host) else { return cookie }
        let domain = cookie.domain.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
        // Older builds may have persisted the erroneous Secure flag again. Skip that unusable
        // cookie so the saved token can establish a fresh session; never downgrade it to HTTP.
        if host == domain || host.hasSuffix("." + domain) { return nil }
        return cookie
    }
}
