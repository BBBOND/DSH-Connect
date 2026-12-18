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
    @AppStorage("privacy.hideConnectionAddresses") private var hideConnectionAddresses = false
    @Environment(\.scenePhase) private var scenePhase
    @State private var permissionEpoch = 0
    @State private var network = String(localized: "正在检查")
    @State private var diagnosticNotice: String?
    @State private var checkingUpdate = false
    @State private var updateMessage: String?
    @State private var release: ReleaseUpdate?
    @State private var updateAction: ReleaseUpdateAction?
    @State private var repository = ProfileRepository.shared
    @State private var errorText: String?
    @State private var confirmClearAll = false
    @State private var usageText: String?
    @State private var clearing = false

    var body: some View {
        Form {
            Section {
                LabeledContent(String(localized: "应用语言"), value: Bundle.main.preferredLocalizations.first?.hasPrefix("zh") == true ? "简体中文" : "English")
                Button(String(localized: "更改应用语言")) {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                }
                .accessibilityIdentifier("appLanguage")
            } header: {
                Text(String(localized: "语言"))
            } footer: {
                Text(String(localized: "在系统设置的“语言”中选择简体中文或 English。未设置应用语言时跟随系统，返回应用后由 iOS 应用更改。"))
            }
            Section {
                Picker(String(localized: "外观"), selection: $appearance) {
                    ForEach(DSHAppearance.allCases) { mode in
                        Text(mode.title).tag(mode.rawValue)
                    }
                }
                .accessibilityIdentifier("appearanceMode")
                Picker(String(localized: "主题色"), selection: $accent) {
                    ForEach(DSHAccent.allCases) { Text($0.title).tag($0.rawValue) }
                }.accessibilityIdentifier("accentMode")
                Toggle(String(localized: "减少动画"), isOn: $reduceMotion).accessibilityIdentifier("reduceMotion")
                Toggle(String(localized: "减少透明度"), isOn: $reduceTransparency)
                    .accessibilityIdentifier("reduceTransparency")
            } header: {
                Text(String(localized: "外观"))
            } footer: {
                Text(String(localized: "玻璃操作区会同时遵循系统的减少透明度设置。"))
            }

            Section {
                LabeledContent(String(localized: "连接数"), value: "\(repository.profiles.count)")
                LabeledContent(String(localized: "默认连接"), value: repository.vault.defaultProfile.map { hideConnectionAddresses ? $0.privateTitle : $0.name } ?? String(localized: "未设置"))
            } header: {
                Text(String(localized: "连接"))
            } footer: {
                Text(String(localized: "连接与凭据保存在本机加密库；换机后需要重新绑定。"))
            }

            Section(String(localized: "隐私")) {
                Toggle(String(localized: "隐藏后台预览"), isOn: $hidePreview).accessibilityIdentifier("hidePreview")
                Text(String(localized: "切换到后台时遮盖应用内容。此功能不会阻止 iOS 系统截屏。"))
                    .font(.footnote).foregroundStyle(.secondary)
                Toggle(String(localized: "隐藏连接地址"), isOn: $hideConnectionAddresses).accessibilityIdentifier("hideConnectionAddresses")
                Text(String(localized: "首页、分屏主页和连接详情中的服务器地址将以模糊占位展示；首页的小眼睛可临时查看。编辑连接或复制地址时仍使用真实地址。"))
                    .font(.footnote).foregroundStyle(.secondary)
                Text(String(localized: "不支持 HTTP Basic/Digest 密码认证。下载在应用内完成，保存界面只接收文件内容。"))
                    .font(.footnote).foregroundStyle(.secondary)
            }

            Section(String(localized: "权限")) {
                permissionRow(String(localized: "摄像头"), media: .video, identifier: "cameraPermission")
                permissionRow(String(localized: "麦克风"), media: .audio, identifier: "microphonePermission")
                Button(String(localized: "打开系统权限设置")) {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                }
                Text(String(localized: "网页只能在已授权后，从当前连接的可信来源使用摄像头和麦克风。"))
                    .font(.footnote).foregroundStyle(.secondary)
            }

            Section(String(localized: "诊断")) {
                LabeledContent(String(localized: "系统"), value: "iOS " + UIDevice.current.systemVersion)
                LabeledContent(String(localized: "网络"), value: network)
                LabeledContent(String(localized: "网页内核"), value: String(localized: "系统 WebKit"))
                LabeledContent(String(localized: "会话隔离"), value: String(localized: "独立内存会话"))
                Button(String(localized: "复制脱敏诊断")) {
                    UIPasteboard.general.string = AppDiagnostics.report(version: version,
                        system: UIDevice.current.systemVersion, device: UIDevice.current.model,
                        network: network, count: repository.profiles.count)
                    diagnosticNotice = String(localized: "诊断信息已复制，不含地址和凭据。")
                }.accessibilityIdentifier("copyDiagnostics")
                if let diagnosticNotice { Text(diagnosticNotice).font(.footnote).foregroundStyle(.secondary) }
            }

            Section {
                Button(String(localized: "清理全部网页数据"), role: .destructive) { confirmClearAll = true }
                    .foregroundStyle(.red)
                    .accessibilityIdentifier("clearAllWebData")
                    .disabled(clearing)
                if let usageText { Text(usageText).font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("webDataUsage") }
            } header: {
                Text(String(localized: "网页数据"))
            } footer: {
                Text(String(localized: "会清除所有连接在 WKWebView 里的 Cookie 与站点存储。连接配置保留，但下次打开可能需要重新认证。"))
            }

            Section(String(localized: "关于")) {
                LabeledContent(String(localized: "应用"), value: Bundle.main.infoDictionary?["CFBundleDisplayName"] as? String ?? "DSH Connect")
                LabeledContent(String(localized: "版本"), value: "\(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "-") (\(Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "-"))")
                Text(String(localized: "远程 DSH Web 容器。支持直连、Tailscale 和 WireGuard。"))
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                Button(checkingUpdate ? String(localized: "正在检查…") : String(localized: "检查更新")) { checkUpdate() }
                    .disabled(checkingUpdate).accessibilityIdentifier("checkUpdate")
                if let updateMessage { Text(updateMessage).font(.footnote).foregroundStyle(.secondary) }
                if let release {
                    switch updateAction {
                    case .sourceInstructions(_, let page):
                        Link(String(localized: "查看发布说明"), destination: page)
                            .accessibilityIdentifier("releasePageLink")
                    case .openChannel(let channel, let url):
                        Button(String(localized: "前往 \(channel.displayName)")) {
                            UIApplication.shared.open(url)
                        }
                        .accessibilityIdentifier("openUpdateChannel")
                    case .channelUnavailable(let channel, let reason):
                        switch reason {
                        case .missingStoreReceipt:
                            if let channel {
                                Text(String(localized: "当前构建缺少应用商店安装凭据，无法确认 \(channel.displayName) 更新，请查看发布说明。"))
                                    .font(.footnote)
                                    .foregroundStyle(.secondary)
                            }
                        case .invalidURL:
                            if let channel {
                                Text(String(localized: "当前构建未配置可用的 \(channel.displayName) 入口，请查看发布说明。"))
                                    .font(.footnote)
                                    .foregroundStyle(.secondary)
                            }
                        case .unknownChannel:
                            Text(String(localized: "当前构建的更新渠道配置不可用，请查看发布说明。"))
                                .font(.footnote)
                                .foregroundStyle(.secondary)
                        }
                        Link(String(localized: "查看发布说明"), destination: release.page)
                            .accessibilityIdentifier("releasePageLink")
                    default:
                        EmptyView()
                    }
                }
                if case .source = ReleaseDistribution.current() {
                    DisclosureGroup(String(localized: "源码版重新签名安装说明")) {
                        Text(String(localized: "源码版不提供应用内 IPA 安装。请使用与当前安装相同的 Apple Team、Bundle ID（com.bbbond.dshapp）、App Group、Keychain 访问组、entitlements 以及 Share Extension、PacketTunnel 配置重新签名并安装新版本；从另一身份重签不会保留原有连接数据与凭据，需要重新绑定。"))
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                        Text(String(localized: "更新检查先比较版本号；若发布 tag 带有 +构建号（例如 v0.6.19+27），同一版本号下还会比较当前 CFBundleVersion，只有更大的构建号才提示更新；没有构建号的同版本重建不会提示更新。"))
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                    .accessibilityIdentifier("sourceInstallHelp")
                    Text(String(localized: "iOS 源码版更新需要重新签名安装。深浅及着色图标跟随系统主屏幕设置。"))
                        .font(.footnote).foregroundStyle(.secondary)
                } else {
                    Text(String(localized: "此构建通过 \(distributionName) 提供更新。"))
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }

            if let errorText {
                Section { Text(errorText).foregroundStyle(.red) }
            }
        }
        .scrollContentBackground(.hidden)
        .background(DSHTheme.page)
        .foregroundStyle(DSHTheme.text)
        .navigationTitle(String(localized: "设置"))
        .navigationBarTitleDisplayMode(.inline)
        .task { await refreshUsage() }
        .task { for await status in AppDiagnostics.networkUpdates() { network = status } }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active {
                permissionEpoch += 1
                // 返回应用或重启后按实际安装版本重新判断更新结果。
                refreshInstalledVersion()
            }
        }
        .confirmationDialog(String(localized: "清理全部网页数据？"), isPresented: $confirmClearAll, titleVisibility: .visible) {
            Button(String(localized: "清理"), role: .destructive) { clearAll() }
            Button(String(localized: "取消"), role: .cancel) {}
        } message: {
            Text(String(localized: "只清除网页登录态与缓存，不会删除任何连接配置。"))
        }
    }

    private var version: String {
        "\(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "-") (\(Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "-"))"
    }

    private var distributionName: String {
        switch ReleaseDistribution.current() {
        case .source: return String(localized: "源码")
        case .appStore: return "App Store"
        case .testFlight: return "TestFlight"
        case .unavailable: return String(localized: "未知渠道")
        }
    }

    private func currentBundleVersion() -> Int? {
        let raw = Bundle.main.infoDictionary?["CFBundleVersion"]
        if let number = raw as? NSNumber { return number.intValue }
        if let text = raw as? String {
            return Int(text.trimmingCharacters(in: .whitespacesAndNewlines))
        }
        return nil
    }

    private func present(release: ReleaseUpdate) {
        let current = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0.0.0"
        let action = ReleaseUpdate.action(
            current: current,
            release: release,
            distribution: ReleaseDistribution.current(),
            currentBuild: currentBundleVersion()
        )
        self.release = release
        updateAction = action
        switch action {
        case .upToDate:
            updateMessage = String(localized: "当前未发现更新的稳定版本。")
        case .sourceInstructions(let tag, _):
            updateMessage = String(localized: "发现新版本 \(tag)，可查看源码发布说明及重新签名安装指引。")
        case .openChannel(let channel, _):
            updateMessage = String(localized: "发现新版本 \(release.tag)，请通过 \(channel.displayName) 更新。")
        case .channelUnavailable:
            updateMessage = String(localized: "发现新版本 \(release.tag)，但当前构建的更新渠道不可用，请查看发布说明。")
        }
    }

    private func refreshInstalledVersion() {
        guard let release else { return }
        present(release: release)
    }

    private func checkUpdate() {
        guard !checkingUpdate else { return }
        checkingUpdate = true
        Task { @MainActor in
            defer { checkingUpdate = false }
            do {
                let latest = try await ReleaseUpdate.latest()
                present(release: latest)
            } catch {
                release = nil
                updateAction = nil
                updateMessage = String(localized: "检查失败，请确认网络后重试。")
            }
        }
    }

    private func permissionRow(_ title: String, media: AVMediaType, identifier: String) -> some View {
        let _ = permissionEpoch
        let status = AVCaptureDevice.authorizationStatus(for: media)
        return HStack {
            Text(title)
            Spacer()
            if status == .authorized {
                Text(String(localized: "已授权")).foregroundStyle(.secondary)
            } else if status == .notDetermined {
                Button(String(localized: "授权")) {
                    Task { _ = await AVCaptureDevice.requestAccess(for: media); permissionEpoch += 1 }
                }.accessibilityIdentifier(identifier)
            } else {
                Button(String(localized: "系统设置")) {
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
            } catch { errorText = String(localized: "清理失败，原有网页数据未改变。") }
        }
    }

    private func refreshUsage() async {
        usageText = await WebSession.webDataUsage(repository: repository)
    }
}
