import Foundation
import Security

enum ValidationResultKind: String, Sendable {
    case reachable, rejected, blocked, notFound, untrustedTls, networkUnreachable, invalidUrl, unsupportedAuthentication
}
struct ValidationResult: Sendable {
    var kind: ValidationResultKind
    var detail: String?
    var isReachable: Bool { kind == .reachable }
}

struct TokenValidator {
    var timeout: TimeInterval = 10
    func validate(_ url: String, profile: ConnectionProfile? = nil) async throws -> ValidationResult {
        guard TokenURL.parse(url) != nil, let requestURL = URL(string: url) else { return .init(kind: .invalidUrl) }
        guard ConnectionPolicy.allows(url, privateHTTP: profile?.allowsPrivateHTTP ?? false) else { return .init(kind: .invalidUrl) }
        let delegate = ValidationDelegate()
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil; config.urlCredentialStorage = nil
        config.urlCache = nil; config.httpShouldSetCookies = false
        let session = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: requestURL, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: timeout)
        request.httpMethod = "GET"
        do {
            let (_, response) = try await session.data(for: request)
            if let http = response as? HTTPURLResponse, http.statusCode == 401,
               SessionAuthentication.unsupportedChallenge(http.value(forHTTPHeaderField: "WWW-Authenticate")) {
                return .init(kind: .unsupportedAuthentication)
            }
            return Self.classifyStatus((response as? HTTPURLResponse)?.statusCode ?? 0)
        } catch {
            let code = (error as? URLError)?.code
            let tls: [URLError.Code] = [.secureConnectionFailed, .serverCertificateUntrusted, .serverCertificateHasBadDate, .serverCertificateHasUnknownRoot, .serverCertificateNotYetValid]
            return .init(kind: code.map { tls.contains($0) } == true ? .untrustedTls : .networkUnreachable)
        }
    }
    static func classifyStatus(_ code: Int) -> ValidationResult {
        switch code {
        case 200...399: .init(kind: .reachable)
        case 401: .init(kind: .rejected)
        case 403: .init(kind: .blocked)
        case 404: .init(kind: .notFound)
        default: .init(kind: .networkUnreachable)
        }
    }
}

private final class ValidationDelegate: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    // A 303 is the expected DSH exchange result. Do not follow redirects with credentials.
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
    func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        if challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust {
            completionHandler(.performDefaultHandling, nil)
        } else {
            completionHandler(.cancelAuthenticationChallenge, nil)
        }
    }
}
