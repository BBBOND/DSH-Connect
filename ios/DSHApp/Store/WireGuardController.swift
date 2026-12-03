import Foundation
import NetworkExtension

@MainActor
final class WireGuardController {
    static let shared = WireGuardController()
    private static let providerID = "com.bbbond.dshapp.packet-tunnel"
    private static let disconnectTimeout: Duration = .seconds(5)

    private var manager: NETunnelProviderManager?
    private var owner: UUID?

    /// 启动指定连接的隧道。profileID 写进 providerConfiguration，
    /// 网络扩展据此读取该连接自己的配置，避免多个连接串用同一份配置。
    func start(owner requestedOwner: UUID, profileID requestedProfileID: String) async throws -> NEVPNConnection {
        guard try WireGuardConfigStore.read(profileID: requestedProfileID) != nil else {
            throw WireGuardConfigError.invalidConfig
        }
        owner = requestedOwner

        let existing = try await NETunnelProviderManager.loadAllFromPreferences().first {
            ($0.protocolConfiguration as? NETunnelProviderProtocol)?.providerBundleIdentifier == Self.providerID
        }
        try checkOwner(requestedOwner)

        let selected = existing ?? NETunnelProviderManager()
        let boundProfileID = Self.profileID(of: selected)
        let needsProviderUpdate = existing == nil
            || !selected.isEnabled
            || !(selected.protocolConfiguration is NETunnelProviderProtocol)
            || boundProfileID != requestedProfileID
        // 隧道在跑且要换绑 profile 时先停掉，否则扩展会继续读上一个 profile 的配置。
        if needsProviderUpdate, Self.isActive(selected.connection.status) {
            selected.connection.stopVPNTunnel()
            try await waitForDisconnect(selected.connection)
            try checkOwner(requestedOwner)
        }
        if needsProviderUpdate {
            let configuration = NETunnelProviderProtocol()
            configuration.providerBundleIdentifier = Self.providerID
            configuration.serverAddress = "WireGuard"
            configuration.providerConfiguration = WireGuardTunnelProfile.providerConfiguration(profileID: requestedProfileID)
            selected.protocolConfiguration = configuration
            selected.localizedDescription = "DSH Connect WireGuard"
            selected.isEnabled = true
            try await selected.saveToPreferences()
            try await selected.loadFromPreferences()
            try checkOwner(requestedOwner)
        }
        manager = selected
        let connection = selected.connection
        if connection.status == .disconnecting {
            try await waitForDisconnect(connection)
            try checkOwner(requestedOwner)
        }
        if connection.status == .disconnected || connection.status == .invalid {
            try connection.startVPNTunnel()
        }
        return connection
    }

    @discardableResult
    func stop(owner requestedOwner: UUID) -> Bool {
        guard owner == requestedOwner, let connection = manager?.connection else { return false }
        connection.stopVPNTunnel()
        manager = nil
        owner = nil
        return true
    }

    /// Wait until an owned tunnel is fully disconnected. Failure paths inside an async
    /// task use this instead of fire-and-forget cleanup, so a retry cannot race the old tunnel.
    func stopAndWait(owner requestedOwner: UUID) async throws {
        guard owner == requestedOwner, let connection = manager?.connection else { return }
        _ = stop(owner: requestedOwner)
        try await waitForDisconnect(connection)
    }

    private static func profileID(of manager: NETunnelProviderManager) -> String? {
        WireGuardTunnelProfile.profileID(from: (manager.protocolConfiguration as? NETunnelProviderProtocol)?.providerConfiguration)
    }

    private static func isActive(_ status: NEVPNStatus) -> Bool {
        switch status {
        case .connected, .connecting, .reasserting, .disconnecting: true
        default: false
        }
    }

    /// 等旧隧道完全断开再改配置/重启，避免与正在停止的隧道抢同一个扩展进程。
    private func waitForDisconnect(_ connection: NEVPNConnection) async throws {
        let clock = ContinuousClock()
        let deadline = clock.now + Self.disconnectTimeout
        while Self.isActive(connection.status) && clock.now < deadline {
            try await Task.sleep(for: .milliseconds(200))
            try Task.checkCancellation()
        }
        guard !Self.isActive(connection.status) else { throw TunnelError.busy }
    }

    private func checkOwner(_ requestedOwner: UUID) throws {
        try Task.checkCancellation()
        guard owner == requestedOwner else { throw CancellationError() }
    }

    private enum TunnelError: Error {
        case busy
    }
}
