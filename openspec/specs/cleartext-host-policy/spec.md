# cleartext-host-policy Specification

## Purpose
定义明文 HTTP 的授权边界：谁能用、什么时候拒绝、放开地址范围后哪些安全约束保持不变。 未授权的非回环 HTTP 仍拒绝，HTTPS 证书校验与逐跳同源约束保持不变。

## Requirements
### Requirement: 授权后可使用任意合法 HTTP 主机

当连接显式开启明文 HTTP 授权时，应用 SHALL 允许该连接访问任意合法的 http 地址，包括公网与内网 IPv4、IPv6 以及任意域名，MUST NOT 再按 IP 段或域名后缀拒绝。

#### Scenario: 公网域名使用明文
- **WHEN** 用户为连接 `http://dsh.example.net/` 开启「允许此连接使用明文 HTTP」
- **THEN** 应用允许打开该地址并在工作区加载，不再提示地址不在允许范围

#### Scenario: 公网 IPv6 使用明文
- **WHEN** 用户为 `http://[2001:db8::10]:8080/` 开启授权
- **THEN** 应用允许访问该地址

### Requirement: 未授权时拒绝非回环 HTTP

当连接未开启明文授权时，应用 MUST 拒绝所有非回环的 http 地址，并提示用户到编辑页确认。

#### Scenario: 未授权连接被拒绝
- **WHEN** 用户保存或打开一个未授权的 `http://192.168.1.20:8080/`
- **THEN** 应用不发起请求，提示需要在编辑页开启明文访问

### Requirement: 回环地址免授权

回环地址（`127.0.0.0/8`、`::1`、`localhost`）SHALL 无需明文授权即可访问。

#### Scenario: 本机网关直接可用
- **WHEN** 用户添加 `http://127.0.0.1:8048/` 且未开启授权
- **THEN** 应用允许打开该地址

### Requirement: 保存与授权分离

扫码与手动输入 SHALL 能保存任意合法 HTTP 地址，但 MUST NOT 自动开启明文授权，也 MUST NOT 自动把该连接设为默认或打开工作区。

#### Scenario: 扫码保存 HTTP 连接
- **WHEN** 用户扫描一个公网 HTTP 启动二维码
- **THEN** 连接被保存，授权保持关闭，列表中标记需要确认明文访问

### Requirement: 同源边界保持不变

放开地址范围 MUST NOT 改变凭据与 Cookie 的边界：下载逐跳校验、WebView 子资源、Cookie 与令牌发送仍要求与已选连接精确同源。

#### Scenario: 跨源重定向不带凭据
- **WHEN** 已授权连接下载时被重定向到另一主机
- **THEN** 应用中止下载且不转发 Cookie 或 Authorization

### Requirement: 旧配置语义兼容

已有连接的授权值 MUST 原样保留；此前已开启的私有网段连接在新语义下继续可用，未开启的连接行为不变，无需重建连接。

#### Scenario: 升级后旧连接可用
- **WHEN** 用户升级前已为 `http://192.168.1.5/` 开启明文访问
- **THEN** 升级后该连接仍可直接打开，授权状态显示为开启

