import Foundation
import Security

enum ValidationResultKind: String, Sendable {
    case reachable, rejected, blocked, notFound, untrustedTls, networkUnreachable, invalidUrl
}
struct ValidationResult: Sendable {
    var kind: ValidationResultKind
    var detail: String?
    var fingerprint: String? = nil
    var origin: String? = nil
    var isReachable: Bool { kind == .reachable }
}

struct TokenValidator {
    var timeout: TimeInterval = 10
    func validate(_ url: String, profile: ConnectionProfile? = nil) async throws -> ValidationResult {
        guard TokenURL.parse(url) != nil, let requestURL = URL(string: url) else { return .init(kind: .invalidUrl) }
        let delegate = ValidationDelegate(profile: profile)
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil; config.urlCache = nil; config.httpShouldSetCookies = false
        let session = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: requestURL, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: timeout)
        request.httpMethod = "GET"
        do {
            let (_, response) = try await session.data(for: request)
            return Self.classifyStatus((response as? HTTPURLResponse)?.statusCode ?? 0)
        } catch {
            if let fingerprint = delegate.fingerprint {
                return .init(kind: .untrustedTls, fingerprint: fingerprint, origin: delegate.origin)
            }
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
    let profile: ConnectionProfile?
    var fingerprint: String?
    var origin: String?
    init(profile: ConnectionProfile?) { self.profile = profile }
    // A 303 is the expected DSH exchange result. Do not follow redirects with credentials.
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
    func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
              let trust = challenge.protectionSpace.serverTrust else { completionHandler(.performDefaultHandling, nil); return }
        if SecTrustEvaluateWithError(trust, nil) { completionHandler(.performDefaultHandling, nil); return }
        guard let fp = TLSTrust.fingerprint(trust) else { completionHandler(.cancelAuthenticationChallenge, nil); return }
        let source = TLSTrust.origin(challenge.protectionSpace)
        if let profile, TLSTrust.matches(profile: profile, origin: source, fingerprint: fp) {
            completionHandler(.useCredential, URLCredential(trust: trust))
        } else {
            fingerprint = fp; origin = source
            completionHandler(.cancelAuthenticationChallenge, nil)
        }
    }
}
