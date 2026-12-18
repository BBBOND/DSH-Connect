# connection-profiles Specification

## Purpose
管理多个 DSH Web 连接配置：支持添加、编辑、删除、重命名多个链接，并为每台设备指定默认启动的链接，使多环境（家庭内网、远程隧道等）切换有序且可持久化。

## Requirements
### Requirement: 添加连接配置
系统 SHALL 提供添加连接配置的入口，用户通过粘贴 DSH Web 的完整启动 URL（含 token 查询参数）创建一条连接配置。含 token 的配置保存前 MUST 按 `token-validation` 能力发起校验并展示结果；校验失败时允许用户确认后仍保存（与 `token-validation` 的保存契约一致）。

#### Scenario: 从粘贴的启动 URL 创建配置
- **WHEN** 用户在添加页粘贴一个包含 token 查询参数的 DSH Web 启动 URL 并点击保存，且校验通过
- **THEN** 系统创建一条新的连接配置，包含可读名称、去掉 token 的基础 URL 与单独存储的 token，并将其显示在连接列表中

#### Scenario: 粘贴的 URL 缺少 token
- **WHEN** 用户粘贴的 URL 不含 token 查询参数并尝试保存
- **THEN** 系统 SHALL 允许用户仅以该基础 URL 保存配置，token 留空待后续补填；保存前校验 MUST 跳过

### Requirement: 连接配置列表
系统 SHALL 展示全部已保存的连接配置列表，每条至少显示名称与基础 URL，并标记出当前设备的默认启动配置。

#### Scenario: 查看列表
- **WHEN** 用户进入连接管理页
- **THEN** 系统按保存顺序展示所有连接配置，默认启动配置带有明确标识

### Requirement: 编辑连接配置
系统 SHALL 允许编辑任一连接配置的名称与基础 URL，并允许重新粘贴新的 token 覆盖旧值；含 token 的编辑保存 MUST 重新发起校验并展示结果，失败时允许用户确认后仍保存（与 `token-validation` 契约一致）。

#### Scenario: 修改名称与 URL
- **WHEN** 用户修改某连接配置的名称或基础 URL 并保存，校验通过
- **THEN** 列表与后续启动行为立即使用更新后的值

#### Scenario: 更换 token
- **WHEN** 用户在某连接配置的编辑页粘贴新 token 并保存
- **THEN** 系统 SHALL 用新 token 替换旧 token，旧 token 值 MUST 从存储中清除

### Requirement: 删除连接配置
系统 SHALL 允许删除任一连接配置；删除前系统 MUST 请求用户确认，删除后该配置的全部数据（含 token）MUST 从存储中移除。

#### Scenario: 删除默认配置
- **WHEN** 用户删除当前设备的默认启动配置并确认
- **THEN** 该配置被移除；若仍存在其他配置，系统将默认标记转移到列表中的第一条配置，否则回到绑定流程

#### Scenario: 删除普通配置
- **WHEN** 用户删除一个非默认配置并确认
- **THEN** 该配置及其 token 被移除，其余配置与默认标记不受影响

### Requirement: 设置默认启动配置
系统 SHALL 允许用户将任一已保存的连接配置设为当前设备的默认启动配置；任一时刻当前设备至多存在一个默认配置。

#### Scenario: 切换默认配置
- **WHEN** 用户将配置 B 设为默认启动配置，而原默认为配置 A
- **THEN** 默认标记移动到 B，A 保留为普通配置，下次冷启动加载 B 对应的 DSH Web

### Requirement: 配置在本地持久化
连接配置（名称、基础 URL、默认标记、token 引用）MUST 持久化在设备本地，应用重启与系统重启后保持不变；配置数据不得同步到任何外部服务器。

#### Scenario: 重启后保留
- **WHEN** 用户添加并配置好多个连接后重启应用或重启设备
- **THEN** 全部连接配置、编辑结果与默认启动标记保持原样

### Requirement: 保存并打开连接
添加或编辑连接表单的主操作文案 SHALL 与实际导航一致，当前实现为「保存并打开」。保存成功后系统 MUST 直接进入该连接对应的 DSH Web 工作区；编辑当前活动连接时 MUST 重建会话，避免复用旧地址或旧凭据的站点数据。

#### Scenario: 新建连接后打开
- **WHEN** 用户填写有效服务器地址并点击「保存并打开」
- **THEN** 连接配置被保存，应用进入该连接的工作区并开始加载 DSH Web

#### Scenario: 编辑当前连接后重新打开
- **WHEN** 用户在当前工作区进入连接编辑页，修改地址或令牌后点击保存
- **THEN** 配置被更新，旧会话被释放，工作区按新配置重新加载且不残留上一地址 Cookie

### Requirement: 通过分享面板添加
系统 SHALL 注册为 http/https URL 的系统分享目标。Android 接收分享后 SHALL 打开添加页预填 URL；iOS 分享扩展 SHALL 在用户确认后将 URL 加密保存到本地收件箱，下次打开主 App 时自动预填添加页。两端均须在添加页确认后才创建连接配置。

#### Scenario: 从浏览器分享启动 URL
- **WHEN** 用户在系统浏览器中通过分享面板将含 token 的 DSH Web URL 分享给本应用
- **THEN** Android 打开添加页；iOS 扩展确认接收后提示用户打开主 App，主 App 下次打开时进入添加页；URL 已预填且等待用户确认保存
