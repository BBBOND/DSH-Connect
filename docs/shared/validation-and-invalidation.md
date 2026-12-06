# 校验错误分类、文案映射与失效判定信号

双端一致的校验结果分类与统一文案。TokenValidator 对启动 URL 发起 GET，超时 10 秒。

事实依据（DSH 0.2.2-rc.3 源码核实）：入口 `GET /?token=...` 交换成功返回 **303 + Set-Cookie + 跳转清洁 `./`**（这是成功路径，不是失效信号）；浏览器 cookie 30 天持久、签名密钥跨进程重启保留——**DSH 重启不必然使用户会话失效**；入口 index 授权不经过 Host/Origin 栅栏，首页可达不能证明 API 可用。

## 校验分类表（specs/token-validation）

| 分类 | 判定 | 中文文案 |
|---|---|---|
| `reachable` | 2xx / 3xx | 校验通过 |
| `rejected` | 入口 401（无可用会话且凭据未被接受） | 无法登录 DSH Web：启动凭据未被接受或会话已失效，请重新绑定 |
| `blocked` | 入口/API 403 | 访问被拒绝：Host/Origin 栅栏或反向代理配置问题（检查代理 Host 头），与 token 无关 |
| `notFound` | 404 | 地址无效：路径前缀可能不正确（检查是否含 `/ui/` 等挂载前缀） |
| `untrustedTls` | TLS 证书链不受信任 / 校验失败 | 证书校验失败：修复服务器证书或使用系统信任；应用不提供忽略错误入口 |
| `networkUnreachable` | DNS 解析失败 / 连接超时 / 无路由 / 其他 5xx | 网络不可达：检查地址与当前网络 |
| `unsupportedAuthentication` | Basic/Digest 等 HTTP 密码挑战 | 不支持此认证方式；使用 DSH Token 或网页登录 |
| `invalidUrl` | 非 http(s)、无法解析 | 地址无效：请粘贴完整的 DSH Web 启动 URL |

- 校验局限（接受）：入口 GET 成功不能区分真实 token 交换、已有 cookie 掩盖失效 token 与代理重定向；首页 200 不能证明 API/WebSocket 可用。以"入口可达"为保存门槛，运行期可用性由 WebView 实际使用暴露。
- 手动添加及重新绑定时，含 token 配置保存前校验并展示结果；失败时允许用户确认后"仍要保存"。无 token 配置跳过校验直接保存。iOS 首页长按扫码按已确认的快捷交互直接保存，仅做本地解析与网络安全策略校验，不发起联网校验、不自动打开，也不将扫码成功视为服务已可达。

## 运行期判定信号（specs/token-validation「运行期失效检测」）

WebView 主 frame 入口导航：

1. **401** 每次打开尝试最多自动恢复一次保存令牌；Basic/Digest 等密码挑战直接拒绝，不发送密码或恢复令牌。恢复后仍为 401（未进入 Web 界面）→ 判定"无法登录 DSH Web"，非侵入提示条提供「重新绑定」；配置 `status` 置 `invalid`。iOS 上用户明确刷新失败页，或回首页后重开失败连接，会开始新的打开尝试；正常页面与草稿继续保留，普通刷新不重放令牌。
2. **403** → 显示独立提示「访问被拒绝（栅栏/代理配置）」，**不**判定 token 失效、不触发重新绑定。
3. 会话 cookie 有效时（含 DSH 重启后 launch token 已刷新但 cookie 仍有效的情况）→ 正常进入，不提示。

放弃重新绑定时旧 token 保留但维持 invalid 标记。

`dshctl` 网关返回的 `Open a DSH URL issued for this device` 是未通过设备 Token / Cookie 认证的通用 401 文案，不代表识别到 iPhone 设备不匹配。初次打开的净化地址没有 Cookie 时也会触发这一响应，客户端应在同源边界内自动恢复一次。单凭这句文案不能判断二维码错误、设备 Token 被撤销、入口路径不符或 Cookie 未成功建立，需结合实际请求过程判断。

## 重新绑定（specs/token-validation「重新绑定引导」）

重新绑定页粘贴新的完整启动 URL → 走同一解析与校验流程 → 用户确认保存后覆盖 `token`（旧值清除，单测断言仅存新 token）与 `baseUrl`（如有变化）→ `status` 回 `ok` → 直接进入 DSH Web；名称与默认标记不变。

## 运营事实（需在产品文案中体现）

launch token 是 DSH 进程级凭据，进程重启即刷新；但浏览器会话 cookie 默认 30 天持久。因此「从 DSH 终端复制新的启动 URL 重新粘贴」仅在 App 内会话不可用（401）时才需要，多数服务器重启后 App 可直接继续使用。
