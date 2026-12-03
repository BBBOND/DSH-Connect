# DSH Connect 设计交付包 v2.1 更新说明

## 与原始文档的关系
- **连接主页 v2.0 → v2.1**：统一当时使用的产品品牌名，补充 Agent 使用指南和关键数据保护说明；默认连接卡、普通连接卡、大屏双栏、Duo 折痕适配等设计决定沿用。
- **开发 SOP v1.0 → v1.1**：保留 Gate 0–8 流程，统一名称和文件引用，增加小步可审核的 Agent 执行方式。
- **DSH / DeepSeek Harness** 继续指向服务器产品/运行时，所有 Web 登录、URL、Token、Cookie 等协议名保持不变。

## 明确不包括
- 不要求修改现有 Bundle Identifier、iOS Target/Scheme、Keychain Service、App Group 或 URL Scheme。
- 不提供新的 iOS 代码工程；Agent 必须在已有项目内盘点和逐步改动。
- 预览截图和原型仅作为布局示意，旧图中个别文字可能是历史称谓，当前 UI 使用正式名称 **DSH Connect**。

## 官网技术依据（实现前核查 SDK）
- iPhone Duo HIG：https://developer.apple.com/design/human-interface-guidelines/designing-for-iphone-duo
- Duo Reserved Region：https://developer.apple.com/documentation/swiftui/reservedregion
- WebKit 数据存储：https://developer.apple.com/documentation/webkit/wkwebsitedatastore
