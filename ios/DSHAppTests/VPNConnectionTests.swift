import Foundation
import NetworkExtension
import Testing
@testable import DSHApp

struct VPNConnectionTests {
    @Test func existingProfilesDecodeAsDirectAndVPNModeRoundTrips() throws {
        var profile = ConnectionProfile(name: "DSH", baseUrl: "https://dsh.example.com/")
        let encoder = JSONEncoder()
        let decoder = JSONDecoder()
        let old = try encoder.encode(profile)
        #expect(!String(decoding: old, as: UTF8.self).contains("connectionMode"))
        #expect(try decoder.decode(ConnectionProfile.self, from: old).networkMode == .direct)

        for mode in [ConnectionMode.tailscale, .wireGuard] {
            profile.connectionMode = mode
            #expect(try decoder.decode(ConnectionProfile.self, from: encoder.encode(profile)).networkMode == mode)
        }
    }

    @Test func modeChangesMarkDraftAsEdited() {
        let original = BindDraft(url: "https://dsh.example.com/", token: "", name: "NAS", makeDefault: false)
        var edited = original
        edited.networkMode = .tailscale
        #expect(!original.hasSameContent(as: edited))
    }

    @Test func probeUsesOnlyTheServerAddressAndPort() {
        let target = VPNRouteProbe.port(for: "https://dsh.example.com:8443/ui/?token=fixture")
        #expect(target?.host == "dsh.example.com")
        #expect(target?.port.rawValue == 8443)
        #expect(VPNRouteProbe.port(for: "http://[fd00::1234]/")?.host == "fd00::1234")
        #expect(VPNRouteProbe.port(for: "file:///tmp/fixture") == nil)
    }

    @Test func importsWireGuardConfigurationAndRejectsMissingRoutes() throws {
        let key = Data(repeating: 9, count: 32).base64EncodedString()
        let peer = Data(repeating: 7, count: 32).base64EncodedString()
        let configuration = """
        [Interface]
        PrivateKey = \(key)
        Address = 10.93.0.2/32

        [Peer]
        PublicKey = \(peer)
        Endpoint = 192.0.2.1:51820
        AllowedIPs = 10.93.0.1/32
        """
        _ = try WireGuardConfigStore.parse(Data(configuration.utf8))
        let broken = configuration.replacingOccurrences(of: "AllowedIPs = 10.93.0.1/32", with: "")
        #expect(throws: WireGuardConfigError.self) {
            try WireGuardConfigStore.parse(Data(broken.utf8))
        }
    }

    @Test func keychainAccountIsPerProfileStableAndFreeOfPlaintext() {
        let first = UUID().uuidString
        let second = UUID().uuidString
        #expect(WireGuardConfigStore.account(profileID: first) == "configuration:\(first)")
        #expect(WireGuardConfigStore.account(profileID: first) == WireGuardConfigStore.account(profileID: first))
        #expect(WireGuardConfigStore.account(profileID: first) != WireGuardConfigStore.account(profileID: second))
        // 相似前缀的 profile 也不能共用 account。
        #expect(WireGuardConfigStore.account(profileID: "profile-a") != WireGuardConfigStore.account(profileID: "profile-ab"))
        // account 只由 profile 标识组成，永远不等于旧全局 account，也不含配置明文。
        #expect(WireGuardConfigStore.account(profileID: first) != WireGuardConfigStore.legacyAccount)
        let privateKey = Data(repeating: 9, count: 32).base64EncodedString()
        #expect(!WireGuardConfigStore.account(profileID: first).contains(privateKey))
        #expect(!WireGuardConfigStore.account(profileID: first).contains("PrivateKey"))
    }

    @Test func migrationOnlyCopiesTheLegacyConfigurationOnce() {
        // 只有“本 profile 没有配置且旧全局配置还在”才迁移。
        #expect(WireGuardConfigStore.shouldMigrate(hasProfileConfiguration: false, hasLegacyConfiguration: true))
        #expect(!WireGuardConfigStore.shouldMigrate(hasProfileConfiguration: true, hasLegacyConfiguration: true))
        #expect(!WireGuardConfigStore.shouldMigrate(hasProfileConfiguration: true, hasLegacyConfiguration: false))
        #expect(!WireGuardConfigStore.shouldMigrate(hasProfileConfiguration: false, hasLegacyConfiguration: false))
    }

    @Test func providerConfigurationCarriesProfileID() {
        let profileID = UUID().uuidString
        let providerConfiguration = WireGuardTunnelProfile.providerConfiguration(profileID: profileID)
        #expect(WireGuardTunnelProfile.profileID(from: providerConfiguration) == profileID)

        // 真实写进 NETunnelProviderProtocol，扩展读到的仍是同一个 profile。
        let protocolConfiguration = NETunnelProviderProtocol()
        protocolConfiguration.providerConfiguration = providerConfiguration
        #expect(WireGuardTunnelProfile.profileID(from: protocolConfiguration.providerConfiguration) == profileID)

        // 缺失或为空的 profileID 视为旧版全局配置。
        let emptyDictionary: [String: Any] = [:]
        let emptyValue: [String: Any] = [WireGuardTunnelProfile.profileIDKey: ""]
        let wrongKey: [String: Any] = ["other": profileID]
        #expect(WireGuardTunnelProfile.profileID(from: nil) == nil)
        #expect(WireGuardTunnelProfile.profileID(from: emptyDictionary) == nil)
        #expect(WireGuardTunnelProfile.profileID(from: emptyValue) == nil)
        #expect(WireGuardTunnelProfile.profileID(from: wrongKey) == nil)
    }

    @Test func perProfileSaveRejectsConfigurationWithoutAllowedIPs() {
        let key = Data(repeating: 9, count: 32).base64EncodedString()
        let peer = Data(repeating: 7, count: 32).base64EncodedString()
        let broken = """
        [Interface]
        PrivateKey = \(key)
        Address = 10.93.0.2/32

        [Peer]
        PublicKey = \(peer)
        Endpoint = 192.0.2.1:51820
        """
        // save 先校验再写钥匙串：无效配置必须直接报 invalidConfig，不会落到 keychain。
        #expect(throws: WireGuardConfigError.invalidConfig) {
            try WireGuardConfigStore.save(Data(broken.utf8), profileID: UUID().uuidString)
        }
    }
}
