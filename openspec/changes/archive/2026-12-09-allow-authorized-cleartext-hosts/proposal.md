# Proposal

## Why

此前移动端只在回环或私有网段上允许明文 HTTP。用户在公网域名、公网 IPv4/IPv6 或内网穿透地址后接一个未启用 TLS 的反向代理时无法连接，即使已经明确知情并愿意使用明文。需要把判断从"地址是否私有"改为"用户是否已为该连接授权明文 HTTP"。

## What Changes

- 明文 HTTP 的语义统一为逐连接布尔授权：开启「允许此连接使用明文 HTTP」后，任意合法主机（域名、公网/内网 IPv4、IPv6）都可用，不再检查 IP 段或域名后缀。
- 未开启授权时仍拒绝非回环 HTTP；设备回环地址（`127.0.0.0/8`、`::1`、`localhost`）保留原有免授权例外。
- 扫码可以保存任意合法 HTTP 地址，但不自动开启授权；已有连接的授权值与其他偏好保持原样，旧配置无需重建。
- 下载、HTTP 子资源与凭据发送继续要求已选连接的精确 Origin，不随地址范围放开而跨源转发 Cookie 或令牌；TLS 校验保持系统默认行为。
- iOS 在 ATS 中启用 `NSAllowsArbitraryLoads`，由 `ConnectionPolicy` 在请求前执行逐连接授权，WebKit 内容规则继续限制 HTTP 子资源来源；Android 保留应用层 `CleartextGate` 判断。
- 同步保存校验、工作台提示与诊断中的 HTTP 策略说明。

## Capabilities

### New Capabilities

- `cleartext-host-policy`: 逐连接明文 HTTP 授权的适用范围、拒绝条件与同源边界。

### Modified Capabilities

（无 —— `openspec/specs/` 尚无已归档能力。）

## Impact

- Android：`token/UrlNormalizer`、`web/CleartextGate`、`web/WebViewSessionPolicy`、扫码保存、连接表单与设置提示、`network_security_config` 注释。
- iOS：`Token/ConnectionPolicy`、`Info.plist` 的 ATS 配置、扫码与表单提示、`docs/PRIVACY.md`。
- 文档与测试：`docs/shared/token-url.md`、`docs/shared/acceptance.md`、`docs/shared/android-v1-conformance.md`，双端 URL 策略与扫码用例。
- 不改变连接库 schema、令牌格式与同源校验逻辑。
