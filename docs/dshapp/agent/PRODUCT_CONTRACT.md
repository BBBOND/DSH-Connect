# DSH Connect — 产品契约与命名边界

## 唯一正式名称
- **App 产品名**：**DSH Connect**（App UI、设计稿、文档、发行说明保持一致）。
- **服务端名称**：`DSH` 或 `DeepSeek Harness`，网页称 `DSH Web`。
- **产品含义**：一个 iOS 原生 Web 容器，管理远程 DSH Web 的连接与鉴权，附加必要系统能力，不改写 DSH Web 本身。

## 业务不可变量
1. 连接 URL / Token 可留空策略 / 完整启动 URL 解析规则以现有实现为准。
2. Profile、Keychain、Cookie、WKWebView、已有系统 VPN/Tailscale 接入逻辑：先测试再改；UI 不得擅自重写。
3. DSH Connect iOS 客户端不内置 DSH 运行时，不需要服务器端移动适配插件、不实现 Agent API。
4. 不重写 Web 前端，不添加不必要的 CSS/JS 注入。
5. 不展示没有验证依据的“在线”“已登录”；URL、Token、Cookie 不进日志、截图、剪贴板、埋点。
6. Duo 折叠仅影响原生列表/详情布局。切换设备形态，不应重建或无条件 reload 当前 WKWebView。

## 命名迁移不是数据迁移
- 可更新 UI 文案、文档标题、图标描述和新 Swift 类型建议。
- **不要自动重命名现有** `Bundle Identifier`、Scheme/Target 名、应用组、Keychain `service/account`、UserDefaults keys、深链 `URL scheme`、存储目录名。
- 如确实需要改这些持久标识，先报告风险和迁移测试方案，等待批准。

## 阶段优先级
- 本包 `spec/` 和合并后的 v2.1：连接主页交互及视觉规范。
- `sop/`：开发步骤和测试关卡。
- 已有“添加/编辑连接”页面的历史规范继续有效；只在本 v2.1 明确覆盖时变更。
- 真实代码或服务端行为与文档冲突：先报告、附代码证据，不擅自替换协议。
