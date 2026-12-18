# Tasks

## 1. 策略实现

- [x] 1.1 把明文判断收敛为四态策略，去掉私有网段与域名后缀判断。验证：`UrlNormalizerTest` 覆盖 secure / allowedHttp / blockedNotConfirmed / blockedInvalid
- [x] 1.2 回环地址保持免授权。验证：`CleartextGate` 与表单校验用例覆盖 `127.0.0.1`、`::1`、`localhost`
- [x] 1.3 保留地址合法性校验：非 http(s)、含 userInfo、非法端口继续拒绝。验证：`UrlNormalizerTest` 相关分支通过

## 2. 保存与打开

- [x] 2.1 扫码保存 HTTP 地址但不自动授权、不设为默认、不打开工作区。验证：`HomeQuickScanInstrumentedTest` 在 MI 6 通过
- [x] 2.2 未授权连接在列表与工作区显示确认提示，编辑页可开启授权。验证：`ProfileManagementInstrumentedTest` 与真机走查
- [x] 2.3 旧配置授权值保留，升级后连接无需重建。验证：`TrustScopeTest` 与迁移相关用例通过

## 3. 平台配置

- [x] 3.1 Android 在系统层保留明文能力，应用层用 `CleartextGate` 逐连接判断。验证：`network_security_config` 注释与实现一致，设备用例通过
- [x] 3.2 iOS 配置 `NSAllowsArbitraryLoads` 并移除冲突键，`ConnectionPolicy` 在请求前检查授权，内容规则限制 HTTP 子资源。验证：设备构建通过，`ParityPolicyTests` 覆盖授权与拒绝分支

## 4. 文档

- [x] 4.1 更新 `docs/shared/token-url.md` 的 HTTP 授权章节与隐私说明。验证：文档描述与实现一致
- [x] 4.2 更新验收记录与 Android V1 符合性说明。验证：`docs/shared/acceptance.md`、`docs/shared/android-v1-conformance.md` 已同步
