# 启动路由状态机与 WebView 行为约定

## 冷启动路由（specs/launch-flow）

```
读取加密库
  ├─ profiles 为空            → 连接首页空状态（添加连接入口）
  ├─ defaultProfileId != null → 直接进入 WebView(defaultProfile)   // 点开即用，无选择页
  └─ 有配置但无默认           → ProfilePicker（选择页；选择后可当场设默认）
```

- 默认标记转移规则（specs/connection-profiles「删除默认配置」）：删除默认配置后，`defaultProfileId` 转移到剩余配置中的第一条（按列表顺序）；配置删空后回到绑定流程。
- 任一时刻至多一个默认配置。

## WebView 行为（specs/web-view-hosting）

- **同源判定**：scheme 与 authority（host:port）均与该配置 baseUrl 相同 → WebView 内放行；页面内 API / WebSocket 请求不拦截不改写。
- **外部链接**：非同源 http(s) → 系统浏览器打开；非 http(s) scheme（`mailto:` 等）→ 系统对应处理器；均不得在应用内 WebView 加载。
- **导航手势**：系统返回手势/返回键先回退 WebView 历史；到达历史起点后再返回 → 退出 WebView 层（回到选择页/管理入口）。
- **会话保持**：iOS 使用内存 WebKit store，并将 cookie 快照加入本机加密库，在冷启动恢复；Android 使用 `CookieManager` 并在页面完成/进入后台时 flush。同连接冷启动先恢复会话并访问净化地址，主框架 401 时最多自动恢复一次保存的 Token；后台返回保留当前页面，正常刷新不重放 Token。iOS 明确刷新 401 失败页或回首页后重开失败连接会开始新一次认证尝试，不复用旧失败页；已成功打开的页面继续保留草稿。
- **会话隔离与清除**：iOS 切换连接前保存加密 Cookie 快照并释放原内存会话，其他连接不复用该会话。明确清理登录状态或删除连接时移除对应快照；清理动作不自动重新登录。
- **证书校验**：TLS 按系统信任验证，证书错误直接拒绝，不提供忽略错误或指纹确认放行入口。历史 `trustedCertFingerprint` 仅兼容旧库解码，加载迁移时移除。

## 分享入口（specs/connection-profiles「通过分享面板添加」）

- Android：`ACTION_SEND`（`text/plain`、http/https）intent-filter → 提取 URL → 打开添加页预填。
- iOS：Share Extension 内确认接收 → 加密 App Group 收件箱 → 用户下次打开主 App 时添加页预填；不强制拉起主 App。需要团队签名并配置 App Group/Keychain group。

## 密钥不可迁移（specs/secure-credential-storage「密钥不出本机」）

- iOS：库密钥存 Keychain，`kSecAttrAccessibleWhenUnlockedThisDeviceOnly`、`kSecAttrSynchronizable = false`。Keychain 项可能在卸载后保留；使用不参与备份的安装标记检测重新安装，清理旧密钥后生成新密钥。
- Android：Android Keystore 生成 AES-256 密钥，不可导出；卸载即销毁。
- 读取或解密失败时保留现有密文，显示恢复入口；不得把锁屏暂不可读、文件损坏或未知 schema 当成空库写回。重置须经用户明确确认；换机后重新绑定。
