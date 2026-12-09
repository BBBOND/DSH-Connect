import SwiftUI
import NetworkExtension
import UniformTypeIdentifiers

struct VPNWorkspaceGate<Content: View>: View {
    static var defaultShortcutName: String { "DSH Tailscale Connect" }

    let profile: ConnectionProfile
    var onReady: (UUID) -> Bool
    var onClosed: (UUID) -> Void
    var onEdit: () -> Void
    @ViewBuilder var content: () -> Content

    @Environment(\.scenePhase) private var scenePhase
    @AppStorage("tailscaleConnectShortcut") private var shortcutName = "DSH Tailscale Connect"
    @State private var owner = UUID()
    @State private var connection: NEVPNConnection?
    @State private var verified = false
    @State private var awaitingShortcut = false
    @State private var hasConfig = false
    @State private var importing = false
    @State private var confirmStart = false
    @State private var operation: Task<Void, Never>?
    @State private var message: String?

    var body: some View {
        Group {
            if verified { content() }
            else { gate }
        }
        .task {
            if profile.networkMode == .wireGuard {
                // 旧版只有一份全局配置：进入该连接时迁移到本 profile，避免多个连接共用。
                _ = try? WireGuardConfigStore.migrateLegacyConfiguration(to: profile.id)
                hasConfig = (try? WireGuardConfigStore.read(profileID: profile.id)) != nil
            }
            for await status in VPNRouteProbe.tunnelStatus() {
                if status == .unsatisfied && verified { routeLost() }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .NEVPNStatusDidChange)) { notification in
            guard verified, let connection, notification.object as? NEVPNConnection === connection else { return }
            if [.disconnecting, .disconnected, .invalid].contains(connection.status) { routeLost() }
        }
        .onChange(of: scenePhase) { _, phase in
            guard phase == .active, awaitingShortcut else { return }
            awaitingShortcut = false
            verify()
        }
        .onDisappear {
            operation?.cancel()
            operation = nil
            awaitingShortcut = false
            if verified { onClosed(owner) }
            verified = false
            connection = nil
            WireGuardController.shared.stop(owner: owner)
        }
    }

    private var gate: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text(String(localized: "通过 \(String(describing: profile.networkMode.title)) 连接")).font(.title2.bold())
                if profile.networkMode == .tailscale {
                    Text(String(localized: "先在 Tailscale 登录并授权。在「快捷指令」中新建一条 Tailscale 的「连接」操作，然后从这里运行。"))
                    TextField(String(localized: "连接快捷指令名称"), text: $shortcutName)
                        .textFieldStyle(.roundedBorder)
                        .accessibilityIdentifier("tailscaleShortcutName")
                    Button(String(localized: "连接 Tailscale"), action: runShortcut)
                        .buttonStyle(.borderedProminent)
                } else {
                    Text(String(localized: "导入服务端提供的 WireGuard .conf。配置保存在此设备的钥匙串。"))
                    Button(hasConfig ? String(localized: "更换 WireGuard 配置") : String(localized: "导入 WireGuard .conf")) { importing = true }
                        .buttonStyle(.bordered)
                    if hasConfig {
                        Button(String(localized: "连接 WireGuard")) { confirmStart = true }
                            .buttonStyle(.borderedProminent)
                    }
                }
                Button(String(localized: "检查当前 VPN 并打开")) { verify() }
                    .buttonStyle(.bordered)
                Button(String(localized: "编辑连接"), action: onEdit)
                if operation != nil { ProgressView(String(localized: "正在检查到服务器的 VPN 路径")) }
                if let message { Text(message).font(.footnote).foregroundStyle(.secondary) }
            }
            .disabled(operation != nil)
            .frame(maxWidth: 520, alignment: .leading)
            .padding(24)
            .frame(maxWidth: .infinity)
        }
        .navigationTitle(profile.name)
        .navigationBarTitleDisplayMode(.inline)
        .accessibilityIdentifier("vpnConnectionGate")
        .fileImporter(isPresented: $importing, allowedContentTypes: [.data], onCompletion: importConfig)
        .confirmationDialog(String(localized: "连接 WireGuard？"), isPresented: $confirmStart, titleVisibility: .visible) {
            Button(String(localized: "连接")) { verify(startWireGuard: true) }
            Button(String(localized: "取消"), role: .cancel) {}
        } message: {
            Text(String(localized: "iOS 将按配置中的 AllowedIPs 路由设备流量，也可能替换当前的 VPN 连接。"))
        }
    }

    private func importConfig(_ selection: Result<URL, Error>) {
        do {
            let url = try selection.get()
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            let file = try FileHandle(forReadingFrom: url)
            defer { try? file.close() }
            let data = try file.read(upToCount: WireGuardConfigStore.maxSize + 1) ?? Data()
            try WireGuardConfigStore.save(data, profileID: profile.id)
            hasConfig = true
            message = String(localized: "配置已保存，可以连接。")
        } catch WireGuardConfigError.invalidConfig {
            message = String(localized: "配置无效。请使用包含 Address、Peer 和 AllowedIPs 的 WireGuard .conf。")
        } catch {
            message = String(localized: "无法读取文件或保存到钥匙串。请检查文件与应用签名后重试。")
        }
    }

    private func runShortcut() {
        var parts = URLComponents()
        parts.scheme = "shortcuts"
        parts.host = "run-shortcut"
        let name = shortcutName.trimmingCharacters(in: .whitespacesAndNewlines)
        parts.queryItems = [URLQueryItem(name: "name", value: name.isEmpty ? Self.defaultShortcutName : name)]
        guard let url = parts.url else { return }
        awaitingShortcut = true
        message = String(localized: "快捷指令结束后，请返回 DSH Connect。")
        UIApplication.shared.open(url) { opened in
            if !opened {
                awaitingShortcut = false
                message = String(localized: "无法打开快捷指令。请确认已安装「快捷指令」和 Tailscale。")
            }
        }
    }

    private func verify(startWireGuard: Bool = false) {
        guard operation == nil else { return }
        awaitingShortcut = false
        message = nil
        operation = Task { @MainActor in
            defer { operation = nil }
            do {
                if startWireGuard {
                    let started = try await WireGuardController.shared.start(owner: owner, profileID: profile.id)
                    connection = started
                    let clock = ContinuousClock()
                    let deadline = clock.now + .seconds(15)
                    while started.status != .connected && clock.now < deadline {
                        try await Task.sleep(for: .milliseconds(250))
                    }
                    guard started.status == .connected else { throw WireGuardConfigError.invalidConfig }
                }
                let reachable = await VPNRouteProbe.waitForEndpoint(profile.baseUrl)
                try Task.checkCancellation()
                guard reachable, !startWireGuard || connection?.status == .connected else {
                    try? await WireGuardController.shared.stopAndWait(owner: owner)
                    connection = nil
                    message = String(localized: "无法通过 VPN 访问服务器地址和端口。请检查隧道、路由和 DNS。")
                    return
                }
                verified = onReady(owner)
                if !verified {
                    try? await WireGuardController.shared.stopAndWait(owner: owner)
                    connection = nil
                    message = String(localized: "工作台已更新，请返回连接列表后重新打开。")
                }
            } catch is CancellationError {
                WireGuardController.shared.stop(owner: owner)
            } catch {
                try? await WireGuardController.shared.stopAndWait(owner: owner)
                connection = nil
                message = String(localized: "无法启动 WireGuard。请检查系统 VPN 授权、设备签名权限和配置。")
            }
        }
    }

    private func routeLost() {
        onClosed(owner)
        verified = false
        WireGuardController.shared.stop(owner: owner)
        connection = nil
        message = String(localized: "VPN 路径已断开，请重新连接。")
    }
}
