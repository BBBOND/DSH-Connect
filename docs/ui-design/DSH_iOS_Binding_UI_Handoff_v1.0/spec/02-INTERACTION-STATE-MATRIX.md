# DSH 绑定页：交互状态矩阵与行为契约

本文件的目标是让编码 Agent **不得擅自“推断业务”**。实现必须调用现有的 Repository / Auth / URL parser；本文只规定 UI 交互和可观测结果。

## A. 页面状态图

```mermaid
flowchart TD
 A[进入添加连接] --> B[编辑草稿]
 B --> C{URL 格式可用?}
 C -- 否 --> D[显示内联错误或保持不可提交]
 D --> B
 C -- 是 --> E[点击保存]
 E --> F[保存中, 禁止重复提交]
 F --> G{结果}
 G -- 成功 --> H{已存在保存并打开行为?}
 H -- 是 --> I[打开对应 DSH Web]
 H -- 否 --> J[返回连接列表]
 G -- 失败 --> K[保持草稿+显示具体错误]
 K --> B
 B --> P[点击粘贴]
 P --> Q{剪贴板内容}
 Q -- 完整已知启动链接 --> R[复用既有解析器,填URL/Token]
 Q -- 普通URL --> S[填充URL,保持原Token]
 Q -- 不可识别 --> T[提示不可用,保留草稿]
 R --> B
 S --> B
 T --> B
```

## B. 输入模型建议（UI 层）

```swift
struct ConnectionDraft {
    var urlInput: String = ""
    var tokenInput: String = ""
    var displayName: String = ""
    var isDefault: Bool = false
    var isAdvancedExpanded: Bool = false
    var isTokenVisible: Bool = false
    var touchedURL: Bool = false
    var validationMessage: String? = nil
    var actionState: ActionState = .idle
}

enum ActionState {
    case idle
    case saving
    case failed(String)
}
```

这不是要求新增重复业务模型；可作为 ViewModel 当前状态的映射或参考。

## C. 粘贴处理判定表

| 粘贴内容 | 预期 UI 变化 | 不能发生 |
|---|---|---|
| `https://dsh.example.com` | URL 更新，Token 不动 | 擅自清空已有 Token |
| 已知完整启动 URL（含凭据） | 使用**现有解析逻辑**分离 URL/Token，轻量提示 | 擅自实现另一个新的 parser |
| 普通 URL，包含非 Token 查询参数 | 按原有 URL 语义处理，不丢未知参数 | 自动删除 query 或 fragment |
| 非 HTTP(S) 文本 | 保留原输入、显示“剪贴板中没有可用链接” | 把非法字符串覆盖字段 |
| 空剪贴板 | 保留页面状态，提示可手动输入 | 页面崩溃 / 抛异常 |
| URL 中含敏感 token | 输入框可展示**脱敏或已规范化地址**，凭据安全处理 | 把原始含 token URL 输出到日志和 Analytics |

### 安全规则

1. 只有用户点击粘贴按钮时读取剪贴板，系统粘贴控件可优先考虑。
2. 点击「显示 Token」仅改变 `SecureField` 显隐，不改变凭据内容。
3. 不把一次性令牌当作永久认证凭据：尊重现有 Repository 定义。
4. 不对 URL 进行强制小写的整串转换——路径和查询参数可能区分大小写。
5. 不在网络回调错误信息中回显完整访问令牌。

## D. CTA 设计契约

| 条件 | CTA 可用 | 文字 | 结果 |
|---|---|---|---|
| URL 为空 | 否（或点击时内联提示） | 保存并打开/保存连接 | 不调用保存 |
| URL 有效 / Token 空 | **是** | 与现有功能一致 | 可以保存 Profile |
| URL 有效 / Token 非空 | 是 | 与现有功能一致 | 交给既有保存与鉴权逻辑 |
| 保存中 | 否 | 正在保存… | 显示进度，避免二次提交 |
| 保存失败 | 是（允许重试） | 重试保存 | 保留所有输入 |
| 保存成功 | — | — | 旧行为打开网页或返回列表 |

### `保存并打开` 与 `仅保存`

截图没有展示页面底部，因此请**先查看现有实际代码**：

- 若已有 `保存并打开` 这条行为，只修改按钮外观和位置。
- 若原功能只是保存，则主操作仍应叫 `保存连接`，不要擅自创建打开网页的额外动作。
- 若已有两个动作，可保留主次按钮，但不能让 `仅保存` 变成不可见的长按手势。

## E. 导航与草稿

- 输入未保存时按返回：遵循工程现有草稿策略；如果没策略可提示“放弃未保存更改？”并经产品确认后实现。
- 旋转/折叠/分屏导致布局切换：不应触发 `onAppear` 再次初始化草稿。
- 页面后台恢复：应恢复非敏感编辑状态；密钥回填按现有安全策略。
- 编辑既有连接时，不允许因 UI 重构导致 ID 改变、默认连接丢失或其他连接受影响。

## F. 表单文案一览（需要本地化）

| key | 简体中文默认文案 |
|---|---|
| `connection.add.title` | 添加连接 |
| `connection.edit.title` | 编辑连接 |
| `connection.hero.title` | 连接到 DSH |
| `connection.hero.subtitle` | 安全访问你的远程 DeepSeek Harness 工作空间 |
| `connection.url.label` | 服务器地址 |
| `connection.url.placeholder` | https://dsh.example.com |
| `connection.url.paste` | 粘贴 |
| `connection.url.hint` | 支持直连、Tailscale 和系统 VPN |
| `connection.token.label` | 访问令牌 |
| `connection.optional` | 可选 |
| `connection.token.placeholder` | 输入访问令牌 |
| `connection.token.hint` | 可留空保存连接，稍后完成鉴权 |
| `connection.token.reveal` | 显示令牌 |
| `connection.token.hide` | 隐藏令牌 |
| `connection.advanced.title` | 更多设置 |
| `connection.name.label` | 连接名称 |
| `connection.name.placeholder` | 例如：家用服务器 |
| `connection.default.title` | 默认启动此连接 |
| `connection.action.save` | 保存连接 |
| `connection.action.saveAndOpen` | 保存并打开 |
| `connection.action.saving` | 正在保存… |
| `connection.error.urlEmpty` | 请输入 DSH Web 地址 |
| `connection.error.urlMalformed` | 地址格式不正确，请输入完整 URL |
| `connection.error.clipboard` | 剪贴板中没有可用的链接 |
| `connection.feedback.parsed` | 已识别启动链接 |
| `connection.feedback.saved` | 连接已保存 |

## G. 待开发团队确认，不可擅自猜测

- 当前启动 URL 的确切 token 参数名称、认证跳转路径和保存策略。
- Token 为空时，保存后是否自动进入网页登录；如果没有就回连接列表。
- 编辑已保存连接时是否需要密码确认/保留旧值。
- 「默认启动此连接」当多 Profile 共存时的互斥规则。
- HTTP 私网地址允许范围、网络错误归类以及证书告警的原有实现。
