import SwiftUI
import Network

enum DSHAccent: String, CaseIterable, Identifiable {
    case blue, green, purple, orange, system
    var id: String { rawValue }
    var title: String {
        switch self {
        case .blue: String(localized: "蓝色")
        case .green: String(localized: "绿色")
        case .purple: String(localized: "紫色")
        case .orange: String(localized: "橙色")
        case .system: String(localized: "系统蓝")
        }
    }
    var color: Color {
        switch self {
        case .blue: Color(uiColor: UIColor(hex: 0x436FD0))
        case .green: Color(uiColor: UIColor(hex: 0x247953))
        case .purple: Color(uiColor: UIColor(hex: 0x7953B5))
        case .orange: Color(uiColor: UIColor(hex: 0xAD531D))
        case .system: Color(uiColor: .systemBlue)
        }
    }
}

enum AppDiagnostics {
    static func report(version: String, system: String, device: String, network: String, count: Int) -> String {
        String(localized: """
        DSH Connect 诊断
        应用：\(String(describing: version))
        iOS：\(String(describing: system))
        设备：\(String(describing: device))
        网页内核：系统 WebKit（随 iOS 更新）
        网络：\(String(describing: network))
        连接隔离：独立内存会话，加密 Cookie 快照
        已保存连接数：\(String(describing: count))
        HTTP：回环地址，或已逐连接明确允许的任意主机
        TLS：系统信任，不忽略证书错误
        说明：不含连接名称、地址、Token、Cookie 或页面内容。
        """)
    }

    static func networkUpdates() -> AsyncStream<String> {
        AsyncStream { continuation in
            let monitor = NWPathMonitor()
            monitor.pathUpdateHandler = { path in
                let label: String
                if path.status != .satisfied { label = String(localized: "离线") }
                else if path.usesInterfaceType(.wifi) { label = "Wi-Fi" }
                else if path.usesInterfaceType(.cellular) { label = String(localized: "蜂窝网络") }
                else if path.usesInterfaceType(.wiredEthernet) { label = String(localized: "有线网络") }
                else { label = String(localized: "已连接") }
                continuation.yield(label)
            }
            continuation.onTermination = { _ in monitor.cancel() }
            monitor.start(queue: DispatchQueue(label: "dsh.network-status"))
        }
    }
}
