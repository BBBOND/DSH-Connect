# secure-credential-storage Specification

## Purpose
保证 DSH Web 链接与 token 在设备本地的机密性：token 使用平台官方安全机制加密存储，仅本应用、仅本机可解密，落盘数据不含明文凭据。

## Requirements
### Requirement: token 加密存储
token MUST 使用操作系统官方安全存储机制加密保存：iOS 将整库以 Keychain 保护密钥做 AES-256-GCM 加密落盘；Android 将 token 以 Keystore 保护的 AES-256-GCM 密文信封保存，信封 MUST 绑定 profileId、规范化 baseUrl 与参数名。token 明文 MUST NOT 出现在普通文件、日志、剪贴板历史或任何明文落盘数据中。

#### Scenario: 保存 token 后检查落盘数据
- **WHEN** 用户保存任一含 token 的连接配置
- **THEN** 设备文件系统中不存在包含 token 明文的文件；token 仅以密文形式存在于平台安全存储中，Android 信封绑定该连接的 profileId 与规范化地址

### Requirement: 密钥不出本机
加密密钥 MUST 由平台安全硬件/系统服务管理（iOS Keychain、Android Keystore），MUST NOT 随任何备份、导出或配置数据离开设备；卸载应用后凭据 MUST 不可恢复使用。

#### Scenario: 迁移或备份不含密钥
- **WHEN** 用户通过系统备份将应用数据迁移到新设备
- **THEN** 新设备上无法解密旧 token，应用提示该配置需要重新粘贴 token 重新绑定

### Requirement: 读取仅在启动与校验时发生
token 明文 SHALL 仅在 iOS 冷启动组装 URL、Android 401 恢复、校验可达性、编辑回显掩码四种场景下被读取；系统 MUST NOT 将 token 写入任何日志或分析数据。

#### Scenario: 日常运行不泄露
- **WHEN** 应用正常启动并加载 DSH Web
- **THEN** 全部日志输出（应用内日志与系统日志）中不出现 token 明文

### Requirement: 凭据不跨连接或地址复用
保存的 token MUST 只能用于生成它的连接与规范化地址；当连接地址或 profileId 改变时，旧凭据 MUST NOT 被组装进新地址的启动 URL。

#### Scenario: 地址变更后不复用旧令牌
- **WHEN** 用户编辑某连接并把 baseUrl 指向另一台 DSH 服务后保存
- **THEN** 旧 token 不会自动用于新地址，应用按新的输入重新处理凭据

### Requirement: 失效凭据的清除
当系统判定 token 已失效且用户选择重新绑定时，旧 token MUST 在新凭据保存成功后被覆盖清除；用户放弃重新绑定时旧 token 保留但标记为失效。

#### Scenario: 重新绑定覆盖旧 token
- **WHEN** 用户在 token 失效提示中选择重新粘贴新 token 并保存成功
- **THEN** 存储中仅保留新 token，旧 token 不再可被读取
