# device-capabilities Specification

## Purpose
定义 WebView 使用系统设备能力的契约：摄像头与麦克风权限需在原生设置中显式授予且仅限可信 DSH Origin；文件上传下载走系统文档选择器并保持同源安全边界。

## Requirements
### Requirement: 摄像头与麦克风权限入口
Android SHALL 在设置页提供摄像头与麦克风的系统权限授权入口，并在返回应用时刷新授权状态；权限请求 MUST 由用户显式触发，应用不得在启动或后台静默申请。

#### Scenario: 在设置中授予摄像头权限
- **WHEN** 用户在设置中点击摄像头授权并同意系统权限
- **THEN** 设置页显示已授权，返回应用后状态刷新

#### Scenario: 用户拒绝权限
- **WHEN** 用户在系统权限框中拒绝麦克风权限
- **THEN** 设置页显示未授权，并引导用户到系统设置手动开启

### Requirement: 可信 Origin 的设备能力放行
WebView 中摄像头、麦克风等敏感能力 MUST 只在请求来自已保存连接的可信 DSH Origin 时放行；其他站点 MUST 被拒绝，且不得因为同设备已授权而自动放行。

#### Scenario: 已保存站点请求摄像头
- **WHEN** 可信 DSH Origin 的网页请求摄像头且系统权限已授予
- **THEN** WebView 允许该次采集权限请求

#### Scenario: 第三方站点请求麦克风
- **WHEN** 非已保存 Origin 的页面请求麦克风
- **THEN** 应用拒绝该权限请求，不弹系统授权框

### Requirement: 文件上传使用系统选择器
网页文件选择 SHALL 使用系统文档选择器或照片选择器，应用 MUST NOT 申请全盘存储权限。用户取消选择时 SHALL 保持当前页面不变。

#### Scenario: 选择文件上传
- **WHEN** 网页触发文件选择且用户选择一个文档
- **THEN** 系统把该文档临时授权给 WebView，页面继续上传流程

#### Scenario: 取消文件选择
- **WHEN** 用户取消系统文件选择器
- **THEN** 页面保持原状态，不产生上传请求

### Requirement: 下载与重定向安全边界
认证 HTTP(S) 下载 SHALL 通过系统 SAF `CreateDocument` 保存；发送 Cookie 前 MUST 逐跳校验重定向目标与当前连接的 Origin 和挂载路径一致，跨站 MUST 中止且不转发 Cookie。`blob:` 等浏览器内部下载 SHALL 给出可理解的安全回退提示。

#### Scenario: 同源下载保存
- **WHEN** 用户在可信 DSH 页面下载同源文件并确认保存位置
- **THEN** 文件通过 SAF 写入用户选择的位置，Cookie 仅发送给同源目标

#### Scenario: 跨源重定向下载
- **WHEN** 下载请求重定向到第三方 Origin
- **THEN** 应用中止下载且不向第三方发送 Cookie 或启动 URL 参数

### Requirement: TLS 默认拒绝
Android V1 WebView SHALL 按系统信任验证 TLS；证书错误 MUST 默认拒绝，不提供“信任并继续”入口，也不持久化证书指纹。

#### Scenario: 自签名证书页面
- **WHEN** 用户打开使用自签名证书的 DSH 地址
- **THEN** WebView 拒绝加载并显示证书错误提示，不进入页面
