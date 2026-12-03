import CryptoKit
import Foundation
import Security

enum TLSTrust {
    static func fingerprint(_ trust: SecTrust) -> String? {
        guard let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate], let leaf = chain.first else { return nil }
        return SHA256.hash(data: SecCertificateCopyData(leaf) as Data).map { String(format: "%02X", $0) }.joined(separator: ":")
    }
    static func origin(_ space: URLProtectionSpace) -> String {
        "\(space.protocol?.lowercased() ?? "https")://\(space.host.lowercased()):\(space.port)"
    }
    static func matches(profile: ConnectionProfile, origin: String, fingerprint: String) -> Bool {
        profile.trustedOrigin == origin && TokenURL.origin(profile.baseUrl) == origin && profile.trustedCertFingerprint == fingerprint
    }
}
