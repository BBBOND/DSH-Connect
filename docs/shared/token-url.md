# Token URL 解析与组装规则

双端（iOS / Android）必须一致遵守。来源事实（DSH 0.2.2-rc.3 源码核实）：DSH Web 启动时打印带 process token 的启动 URL（形如 `https://host:8443/ui/?token=...`），**凭据参数名固定为 `token`**；浏览器首次访问该 URL 时 DSH 以 token 换取签名 cookie（303 跳转清洁 `./`，query 全部清除）；cookie 30 天持久、跨进程重启有效；进程重启仅刷新 token。

## 解析（绑定/编辑/重新绑定/分享入口共用）

输入：用户粘贴或分享的完整启动 URL。

1. 仅接受 `http` / `https` scheme，否则判定 `invalidUrl`。
2. 解析 query：凭据参数为固定名 **`token`**（与 DSH 实现一致，不猜测其他参数名）。其余全部为非凭据参数。
3. 无 `token` 参数时：允许保存为基础 URL（token 留空，对应 specs/connection-profiles「粘贴的 URL 缺少 token」场景）。
4. **基础 URL** = scheme + host + port + path（如 `/ui/`）+ 非凭据 query + fragment 保留原样。规范化：空 path 记为 `/`。注意 DSH 入口交换成功后 303 跳转 `./` 会清除全部 query，非凭据参数仅在 App 存储与首个请求中保留。
5. 保存：`baseUrl`、`token` 分开存储（`credentialParamName` 固定 `token`，可随 schema 存储以兼容未来变化）；`token` 只进加密库。

## 组装（每次进入 WebView）

```
launchUrl = baseUrl + "?" + credentialParamName + "=" + urlEncode(token)   // baseUrl 已含非凭据 query 时用 "&" 连接
```

- token 必须 URL 编码后拼入；参数名不编码。
- 组装结果只用于 WebView 首次加载请求；不得写入日志。
- 剪贴板检测（添加页）：剪贴板内容为含凭据参数的 http(s) URL 时提供一键填入。

## 加密库 JSON schema v1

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
