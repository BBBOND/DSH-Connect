import SwiftUI

/// 设置：按设计范式只放原生层的可选项与数据清理，不碰网页内容。
struct SettingsView: View {
    var onWebDataClearing: () -> Void = {}
    var onWebDataCleared: () -> Void = {}
    @State private var repository = ProfileRepository.shared
    @State private var errorText: String?
    @State private var confirmClearAll = false
    @State private var usageText: String?
    @State private var clearing = false

    var body: some View {
        Form {
            Section {
                LabeledContent("连接数", value: "\(repository.profiles.count)")
                LabeledContent("默认连接", value: repository.vault.defaultProfile?.name ?? "未设置")
            } header: {
                Text("连接")
            } footer: {
                Text("连接与凭据保存在本机加密库；换机后需要重新绑定。")
            }

            Section {
                Button("清理全部网页数据", role: .destructive) { confirmClearAll = true }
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
            }

            if let errorText {
                Section { Text(errorText).foregroundStyle(.red) }
            }
        }
        .navigationTitle("设置")
        .navigationBarTitleDisplayMode(.inline)
        .task { await refreshUsage() }
        .confirmationDialog("清理全部网页数据？", isPresented: $confirmClearAll, titleVisibility: .visible) {
            Button("清理", role: .destructive) { clearAll() }
            Button("取消", role: .cancel) {}
        } message: {
            Text("只清除网页登录态与缓存，不会删除任何连接配置。")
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
