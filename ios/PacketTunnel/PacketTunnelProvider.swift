import Foundation
import NetworkExtension
import WireGuardKit

final class PacketTunnelProvider: NEPacketTunnelProvider {
    private lazy var adapter = WireGuardAdapter(with: self) { _, _ in }

    override func startTunnel(options: [String: NSObject]?, completionHandler: @escaping (Error?) -> Void) {
        do {
            // providerConfiguration 由 App 写入 profileID；缺失时兼容旧版全局配置。
            let providerConfiguration = (protocolConfiguration as? NETunnelProviderProtocol)?.providerConfiguration
            let profileID = WireGuardTunnelProfile.profileID(from: providerConfiguration)
            guard let data = try WireGuardConfigStore.read(profileID: profileID) else { throw WireGuardConfigError.invalidConfig }
            let configuration = try WireGuardConfigStore.parse(data)
            adapter.start(tunnelConfiguration: configuration) { error in
                completionHandler(error == nil ? nil : TunnelError.startFailed)
            }
        } catch {
            completionHandler(error)
        }
    }

    override func stopTunnel(with reason: NEProviderStopReason, completionHandler: @escaping () -> Void) {
        adapter.stop { _ in completionHandler() }
    }

    private enum TunnelError: Error {
        case startFailed
    }
}
