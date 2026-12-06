import Foundation

struct ReleaseUpdate: Equatable {
    let tag: String
    let page: URL

    static func isNewer(_ candidate: String, than current: String) -> Bool {
        func components(_ text: String) -> [Int]? {
            let raw = text.hasPrefix("v") ? String(text.dropFirst()) : text
            let pieces = raw.split(separator: ".", omittingEmptySubsequences: false)
            guard pieces.count == 3 else { return nil }
            let values = pieces.compactMap { Int($0) }
            return values.count == 3 && values.allSatisfy({ $0 >= 0 }) ? values : nil
        }
        guard let next = components(candidate), let old = components(current) else { return false }
        return old.lexicographicallyPrecedes(next)
    }

    static func parse(_ data: Data) throws -> ReleaseUpdate {
        struct Response: Decodable { let tag_name: String; let html_url: URL; let draft: Bool; let prerelease: Bool }
        let response = try JSONDecoder().decode(Response.self, from: data)
        guard !response.draft, !response.prerelease,
              TokenURL.origin(response.html_url.absoluteString) == "https://github.com:443",
              response.html_url.user == nil, response.html_url.password == nil,
              response.html_url.path.hasPrefix("/BBBOND/DSH-Connect/releases/tag/"),
              response.tag_name.count <= 80 else { throw URLError(.badServerResponse) }
        return ReleaseUpdate(tag: response.tag_name, page: response.html_url)
    }

    static func latest(configuration: URLSessionConfiguration? = nil) async throws -> ReleaseUpdate {
        let config = configuration ?? URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil; config.urlCredentialStorage = nil
        config.httpShouldSetCookies = false; config.urlCache = nil
        let session = URLSession(configuration: config, delegate: ReleaseDelegate(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: URL(string: "https://api.github.com/repos/BBBOND/DSH-Connect/releases/latest")!)
        request.timeoutInterval = 10
        request.setValue("DSH-Connect-iOS", forHTTPHeaderField: "User-Agent")
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        let (bytes, response) = try await session.bytes(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        var data = Data()
        for try await byte in bytes {
            guard data.count < 524_288 else { throw URLError(.dataLengthExceedsMaximum) }
            data.append(byte)
        }
        return try parse(data)
    }
}

private final class ReleaseDelegate: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        let safe = request.url.map { TokenURL.origin($0.absoluteString) == "https://api.github.com:443" } ?? false
        completionHandler(safe ? request : nil)
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        completionHandler(challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust
                          ? .performDefaultHandling : .cancelAuthenticationChallenge, nil)
    }
}
