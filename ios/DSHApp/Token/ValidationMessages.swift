import SwiftUI

/// 校验分类的用户文案，与 docs/shared/validation-and-invalidation.md 一致。
enum ValidationMessages {
    static func text(_ kind: ValidationResultKind) -> String {
        switch kind {
        case .reachable: String(localized: "校验通过")
        case .rejected: String(localized: "无法登录 DSH Web：启动凭据未被接受或会话已失效，请重新绑定")
        case .blocked: String(localized: "访问被拒绝：Host/Origin 栅栏或反向代理配置问题（检查代理 Host 头），与 token 无关")
        case .notFound: String(localized: "地址无效：路径前缀可能不正确（检查是否含 /ui/ 等挂载前缀）")
        case .untrustedTls: String(localized: "证书校验失败：请修复服务器证书，或在系统中安装并信任正确的证书；应用不会忽略错误")
        case .networkUnreachable: String(localized: "网络不可达：检查地址与当前网络")
        case .unsupportedAuthentication: SessionAuthentication.unsupportedMessage
        case .invalidUrl: String(localized: "地址无效：请粘贴完整的 DSH Web 启动 URL")
        }
    }
}
