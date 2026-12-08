# Token URL 解析与组装规则

双端（iOS / Android）必须一致遵守。来源事实（DSH 0.2.2-rc.3 源码核实）：DSH Web 启动时打印带 process token 的启动 URL（形如 `https://host:8443/ui/?token=...`），**凭据参数名固定为 `token`**；浏览器首次访问该 URL 时 DSH 以 token 换取签名 cookie（303 跳转清洁 `./`，query 全部清除）；cookie 30 天持久、跨进程重启有效；进程重启仅刷新 token。

## 解析（绑定/编辑/重新绑定/分享入口共用）

输入：用户粘贴或分享的完整启动 URL。

1. 仅接受 `http` / `https` scheme，否则判定 `invalidUrl`。
2. 解析 query：凭据参数为固定名 **`token`**（与 DSH 实现一致，不猜测其他参数名）。参数名按大小写不敏感比较；重复 token 拒绝。其他已知敏感参数（access_token、password、code、session、signature 等）移除，不作为 DSH 启动凭据猜测。
3. 无 `token` 参数时：允许保存为基础 URL（token 留空，对应 specs/connection-profiles「粘贴的 URL 缺少 token」场景）。
4. **基础 URL** = scheme + host + port + path（如 `/ui/`）+ 非敏感 query；fragment 丢弃。规范化：空 path 记为 `/`。注意 DSH 入口交换成功后 303 跳转 `./` 会清除全部 query，非凭据参数仅在 App 存储与首个请求中保留。
5. 保存：`baseUrl`、`token` 分开存储（`credentialParamName` 固定 `token`，可随 schema 存储以兼容未来变化）；`token` 只进加密库。

## 组装（首次显式认证或 401 恢复）

```
launchUrl = baseUrl + "?" + credentialParamName + "=" + urlEncode(token)   // baseUrl 已含非凭据 query 时用 "&" 连接
```

- token 必须 URL 编码后拼入；参数名不编码。
- 冷启动先使用稳定基础 URL 与已有 Cookie。主框架同源 401 时最多用保存的令牌恢复一次，Basic/Digest 等密码挑战不触发恢复；403 不触发恢复。
- 组装结果只用于认证请求，不得写入日志或外部链接。
- 剪贴板检测（添加页）：剪贴板内容为含凭据参数的 http(s) URL 时提供一键填入。

## iOS 加密库 JSON schema v1（兼容新增可选字段）

整库单文件，AES-256-GCM 加密后落盘，文件首字段 `version`：

```json
{
  "version": 1,
  "profiles": [
    {
      "id": "UUID",
      "name": "家庭",
      "baseUrl": "https://dsh.example.com:8443/ui/",
      "credentialParamName": "token",
      "token": "...或 null",
      "status": "ok | invalid",
      "createdAt": "ISO8601",
      "updatedAt": "ISO8601",
      "trustedCertFingerprint": "sha256 hex 或 null"
    }
  ],
  "defaultProfileId": "UUID 或 null"
}
```

`status: "invalid"` 仅由运行期失效判定（见 validation-and-invalidation.md）写入；列表页据此显示失效标识。

新增可选字段为 `favorite`、`lastOpenedAt`、`desktopSite`、`openExternalLinksInBrowser`、`allowPrivateHttp`。旧记录缺失这些字段时采用安全默认值，不更改 ID、默认连接或加密库标识。历史指纹信任只用于兼容解码，加载迁移时移除，不再参与网络验证。Android 使用其独立的 DataStore schema 与凭据密文信封。


## HTTP 授权（2026-12-08）

`allowPrivateHttp` 保留原有存储键与布尔值，当前语义是“允许此连接使用明文 HTTP”。开启后不再检查 IP 段、私有网络分类或域名后缀；公网 IPv4、IPv6 与任意合法域名均适用。缺失或关闭时仍拒绝非回环 HTTP，设备回环地址继续使用原有例外。

扫码可以保存任意合法 HTTP 地址，但不会自动开启授权；已存在连接的授权与其他偏好保持原值。下载、HTTP 子资源与凭据发送继续要求已选连接的精确 Origin，不随地址范围放开而跨源转发 Cookie / Token。HTTPS 证书校验保留系统默认行为。

Android 在系统层提供明文能力，在 `CleartextGate` 与表单校验中执行逐连接授权。iOS 在主 App 配置 `NSAllowsArbitraryLoads=true`，使 URLSession 校验和 WebKit 都能访问用户授权的 HTTP 地址；`ConnectionPolicy` 在请求前执行授权检查，WebKit 内容规则继续限制 HTTP 子资源来源。不能同时保留覆盖该开关的 `NSAllowsLocalNetworking` 或 `NSAllowsArbitraryLoadsInWebContent` 键，具体见 [Apple 配置说明](https://developer.apple.com/documentation/bundleresources/information-property-list/nsapptransportsecurity/nsallowsarbitraryloads)。
