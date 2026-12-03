import Foundation
import Network

enum VPNRouteProbe {
    static func port(for url: String) -> (host: String, port: NWEndpoint.Port)? {
        guard let parsed = TokenURL.parse(url),
              let parts = URLComponents(string: parsed.baseURL), let host = parts.host,
              let port = NWEndpoint.Port(rawValue: UInt16(parts.port ?? (parts.scheme == "https" ? 443 : 80))) else {
            return nil
        }
        return (host.trimmingCharacters(in: CharacterSet(charactersIn: "[]")), port)
    }

    /// Check the destination's TCP path using the system's tunnel interface.
    /// WebKit performs its normal HTTPS verification after the path succeeds.
    static func waitForEndpoint(_ url: String) async -> Bool {
        guard let endpoint = port(for: url) else { return false }
        let clock = ContinuousClock()
        let deadline = clock.now + .seconds(12)
        while !Task.isCancelled && clock.now < deadline {
            if await probe(endpoint) { return !Task.isCancelled }
            do { try await Task.sleep(for: .milliseconds(400)) } catch { return false }
        }
        return false
    }

    static func tunnelStatus() -> AsyncStream<NWPath.Status> {
        let monitor = NWPathMonitor(requiredInterfaceType: .other)
        return AsyncStream { stream in
            monitor.pathUpdateHandler = { stream.yield($0.status) }
            stream.onTermination = { _ in monitor.cancel() }
            monitor.start(queue: DispatchQueue(label: "com.bbbond.dshapp.vpn-monitor"))
        }
    }

    private static func probe(_ endpoint: (host: String, port: NWEndpoint.Port)) async -> Bool {
        let parameters = NWParameters.tcp
        parameters.requiredInterfaceType = .other
        let connection = NWConnection(host: NWEndpoint.Host(endpoint.host), port: endpoint.port, using: parameters)
        let result = AsyncStream<Bool> { stream in
            connection.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    stream.yield(connection.currentPath?.usesInterfaceType(.other) == true)
                    stream.finish()
                case .failed, .cancelled:
                    stream.finish()
                default:
                    break
                }
            }
            stream.onTermination = { _ in connection.cancel() }
            connection.start(queue: DispatchQueue(label: "com.bbbond.dshapp.vpn-probe"))
        }
        return await withTaskGroup(of: Bool.self) { group in
            group.addTask {
                for await reachable in result { return reachable }
                return false
            }
            group.addTask {
                try? await Task.sleep(for: .seconds(2))
                return false
            }
            let reachable = await group.next() ?? false
            group.cancelAll()
            return reachable
        }
    }
}
