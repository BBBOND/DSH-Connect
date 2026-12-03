import SwiftUI

/// 校验分类的用户文案，与 docs/shared/validation-and-invalidation.md 一致。
enum ValidationMessages {
    static func text(_ kind: ValidationResultKind) -> String {
        switch kind {
        case .reachable: "校验通过"
        case .rejected: "无法登录 DSH Web：启动凭据未被接受或会话已失效，请重新绑定"
        case .blocked: "访问被拒绝：Host/Origin 栅栏或反向代理配置问题（检查代理 Host 头），与 token 无关"
        case .notFound: "地址无效：路径前缀可能不正确（检查是否含 /ui/ 等挂载前缀）"
        case .untrustedTls: "证书不受信任：如为自签名部署，可在信任确认页核对指纹后信任"
        case .networkUnreachable: "网络不可达：检查地址与当前网络"
        case .invalidUrl: "地址无效：请粘贴完整的 DSH Web 启动 URL"
        }
    }
}
