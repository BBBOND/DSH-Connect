import SwiftUI
import AVFoundation
import VisionKit

/// Only recognition happens here. The home screen commits the result after dismissal.
struct QuickConnectionScanner: View {
    let onResult: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var ready = false
    @State private var unavailable: String?
    @State private var needsSettings = false

    var body: some View {
        NavigationStack {
            Group {
                if let unavailable {
                    ContentUnavailableView {
                        Label(String(localized: "暂时无法扫描"), systemImage: "qrcode.viewfinder")
                    } description: { Text(unavailable) } actions: {
                        if needsSettings {
                            Button(String(localized: "前往设置")) {
                                if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                            }
                        }
                    }
                } else if ready {
                    LaunchQRScanner { raw in
                        if let raw { onResult(raw) }
                        else { unavailable = String(localized: "扫描暂不可用，请稍后重试，或通过普通点击手动添加连接。") }
                    }
                    .ignoresSafeArea(edges: .bottom)
                } else {
                    ProgressView(String(localized: "正在准备扫描…"))
                }
            }
            .navigationTitle(String(localized: "扫码添加连接"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(String(localized: "取消")) { dismiss() }.accessibilityIdentifier("cancelQuickScan")
                }
            }
            .safeAreaInset(edge: .bottom) {
                Text(String(localized: "扫描 DSH 启动二维码后直接保存连接配置"))
                    .font(.footnote).foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity).padding().background(.regularMaterial)
            }
        }
        .task { await prepare() }
    }

    @MainActor private func prepare() async {
        #if DEBUG
        // Deterministic UI fixtures exercise the same dismissal/import path, without a camera.
        if let result = ProcessInfo.processInfo.environment["DSH_TEST_SCAN_RESULT"] {
            do { try await Task.sleep(for: .seconds(0.8)) } catch { return }
            guard !Task.isCancelled else { return }
            onResult(result)
            return
        }
        if ProcessInfo.processInfo.environment["DSH_TEST_SCAN_HOLD"] == "1" { return }
        #endif
        guard DataScannerViewController.isSupported else {
            unavailable = String(localized: "此设备不支持系统扫码，请通过普通点击手动添加连接。"); return
        }
        if AVCaptureDevice.authorizationStatus(for: .video) == .notDetermined {
            _ = await AVCaptureDevice.requestAccess(for: .video)
        }
        guard !Task.isCancelled else { return }
        guard AVCaptureDevice.authorizationStatus(for: .video) == .authorized else {
            needsSettings = true
            unavailable = String(localized: "请在系统设置中允许相机访问，或通过普通点击手动添加连接。"); return
        }
        guard DataScannerViewController.isAvailable else {
            unavailable = String(localized: "相机当前不可用，请稍后重试。"); return
        }
        ready = true
    }
}

struct QuickConnectionScanGesture: ViewModifier {
    let scan: () -> Void

    func body(content: Content) -> some View {
        content
            .highPriorityGesture(LongPressGesture(minimumDuration: 0.5, maximumDistance: 12).onEnded { _ in scan() })
            .accessibilityHint(String(localized: "轻点手动添加，长按扫描二维码并创建连接"))
            .accessibilityAction(named: String(localized: "扫码添加连接"), scan)
    }
}
