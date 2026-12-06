import SwiftUI
import AVFoundation

/// 设置：按设计范式只放原生层的可选项与数据清理，不碰网页内容。
struct SettingsView: View {
    var onWebDataClearing: () -> Void = {}
    var onWebDataCleared: () -> Void = {}
    @AppStorage(DSHAppearance.storageKey) private var appearance = DSHAppearance.system.rawValue
    @AppStorage(DSHAppearance.reduceTransparencyKey) private var reduceTransparency = false
    @AppStorage("appearance.accent") private var accent = DSHAccent.blue.rawValue
    @AppStorage("appearance.reduceMotion") private var reduceMotion = false
    @AppStorage("privacy.hidePreview") private var hidePreview = false
    @Environment(\.scenePhase) private var scenePhase
    @State private var permissionEpoch = 0
    @State private var network = "正在检查"
    @State private var diagnosticNotice: String?
    @State private var checkingUpdate = false
    @State private var updateMessage: String?
    @State private var releasePage: URL?
    @State private var repository = ProfileRepository.shared
    @State private var errorText: String?
    @State private var confirmClearAll = false
    @State private var usageText: String?
    @State private var clearing = false

    var body: some View {
        Form {
            Section {
                Picker("外观", selection: $appearance) {
                    ForEach(DSHAppearance.allCases) { mode in
                        Text(mode.title).tag(mode.rawValue)
                    }
                }
                .accessibilityIdentifier("appearanceMode")
                Picker("主题色", selection: $accent) {
                    ForEach(DSHAccent.allCases) { Text($0.title).tag($0.rawValue) }
                }.accessibilityIdentifier("accentMode")
                Toggle("减少动画", isOn: $reduceMotion).accessibilityIdentifier("reduceMotion")
                Toggle("减少透明度", isOn: $reduceTransparency)
                    .accessibilityIdentifier("reduceTransparency")
            } header: {
                Text("外观")
            } footer: {
                Text("玻璃操作区会同时遵循系统的减少透明度设置。")
            }

            Section {
                LabeledContent("连接数", value: "\(repository.profiles.count)")
                LabeledContent("默认连接", value: repository.vault.defaultProfile?.name ?? "未设置")
            } header: {
                Text("连接")
            } footer: {
                Text("连接与凭据保存在本机加密库；换机后需要重新绑定。")
            }

            Section("隐私") {
                Toggle("隐藏后台预览", isOn: $hidePreview).accessibilityIdentifier("hidePreview")
                Text("切换到后台时遮盖应用内容。此功能不会阻止 iOS 系统截屏。")
                    .font(.footnote).foregroundStyle(.secondary)
                Text("不支持 HTTP Basic/Digest 密码认证。下载在应用内完成，保存界面只接收文件内容。")
                    .font(.footnote).foregroundStyle(.secondary)
            }

            Section("权限") {
                permissionRow("摄像头", media: .video, identifier: "cameraPermission")
                permissionRow("麦克风", media: .audio, identifier: "microphonePermission")
                Button("打开系统权限设置") {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                }
                Text("网页只能在已授权后，从当前连接的可信来源使用摄像头和麦克风。")
                    .font(.footnote).foregroundStyle(.secondary)
            }

            Section("诊断") {
                LabeledContent("系统", value: "iOS " + UIDevice.current.systemVersion)
                LabeledContent("网络", value: network)
                LabeledContent("网页内核", value: "系统 WebKit")
                LabeledContent("会话隔离", value: "独立内存会话")
                Button("复制脱敏诊断") {
                    UIPasteboard.general.string = AppDiagnostics.report(version: version,
                        system: UIDevice.current.systemVersion, device: UIDevice.current.model,
                        network: network, count: repository.profiles.count)
                    diagnosticNotice = "诊断信息已复制，不含地址和凭据。"
                }.accessibilityIdentifier("copyDiagnostics")
                if let diagnosticNotice { Text(diagnosticNotice).font(.footnote).foregroundStyle(.secondary) }
            }

            Section {
                Button("清理全部网页数据", role: .destructive) { confirmClearAll = true }
                    .foregroundStyle(.red)
                    .accessibilityIdentifier("clearAllWebData")
                    .disabled(clearing)
                if let usageText { Text(usageText).font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("webDataUsage") }
            } header: {
                Text("网页数据")
            } footer: {
                Text("会清除所有连接在 WKWebView 里的 Cookie 与站点存储。连接配置保留，但下次打开可能需要重新认证。")
            }

            Section("关于") {
                LabeledContent("应用", value: Bundle.main.infoDictionary?["CFBundleDisplayName"] as? String ?? "DSH Connect")
                LabeledContent("版本", value: "\(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "-") (\(Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "-"))")
                Text("远程 DSH Web 容器。支持直连、Tailscale 和 WireGuard。")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                Button(checkingUpdate ? "正在检查…" : "检查更新") { checkUpdate() }
                    .disabled(checkingUpdate).accessibilityIdentifier("checkUpdate")
                if let updateMessage { Text(updateMessage).font(.footnote).foregroundStyle(.secondary) }
                if let releasePage { Link("查看发布说明", destination: releasePage) }
                Text("iOS 更新需要重新签名安装。深浅及着色图标跟随系统主屏幕设置。")
                    .font(.footnote).foregroundStyle(.secondary)
            }

            if let errorText {
                Section { Text(errorText).foregroundStyle(.red) }
            }
        }
        .scrollContentBackground(.hidden)
        .background(DSHTheme.page)
        .foregroundStyle(DSHTheme.text)
        .navigationTitle("设置")
        .navigationBarTitleDisplayMode(.inline)
        .task { await refreshUsage() }
        .task { for await status in AppDiagnostics.networkUpdates() { network = status } }
        .onChange(of: scenePhase) { _, phase in if phase == .active { permissionEpoch += 1 } }
        .confirmationDialog("清理全部网页数据？", isPresented: $confirmClearAll, titleVisibility: .visible) {
            Button("清理", role: .destructive) { clearAll() }
            Button("取消", role: .cancel) {}
        } message: {
            Text("只清除网页登录态与缓存，不会删除任何连接配置。")
        }
    }

    private var version: String {
        "\(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "-") (\(Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "-"))"
    }

    private func checkUpdate() {
        guard !checkingUpdate else { return }
        checkingUpdate = true; releasePage = nil
        Task { @MainActor in
            defer { checkingUpdate = false }
            do {
                let release = try await ReleaseUpdate.latest()
                let current = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0.0.0"
                let newer = ReleaseUpdate.isNewer(release.tag, than: current)
                updateMessage = newer ? "发现新版本 \(release.tag)，可查看源码发布说明。" : "当前未发现更新的稳定版本。"
                releasePage = release.page
            } catch { updateMessage = "检查失败，请确认网络后重试。" }
        }
    }

    private func permissionRow(_ title: String, media: AVMediaType, identifier: String) -> some View {
        let _ = permissionEpoch
        let status = AVCaptureDevice.authorizationStatus(for: media)
        return HStack {
            Text(title)
            Spacer()
            if status == .authorized {
                Text("已授权").foregroundStyle(.secondary)
            } else if status == .notDetermined {
                Button("授权") {
                    Task { _ = await AVCaptureDevice.requestAccess(for: media); permissionEpoch += 1 }
                }.accessibilityIdentifier(identifier)
            } else {
                Button("系统设置") {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                }.accessibilityIdentifier(identifier)
            }
        }
    }

    private func clearAll() {
        guard !clearing else { return }
        clearing = true
        Task { @MainActor in
            defer { clearing = false }
            do {
                onWebDataClearing()
                try await WebSession.clearAllWebData(repository: repository)
                onWebDataCleared()
                errorText = nil
                await refreshUsage()
            } catch { errorText = "清理失败，原有网页数据未改变。" }
        }
    }

    private func refreshUsage() async {
        usageText = await WebSession.webDataUsage(repository: repository)
    }
}
