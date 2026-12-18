# cli-gateway Specification

## Purpose
定义 `dshctl` 本机 DSH Web 网关的能力边界：服务生命周期、监听与外部地址、设备令牌与浏览器会话、启动链接与二维码、Tailscale/WireGuard/反向代理接入、直接 HTTPS、状态文件与权限、自检查与自更新，以及错误分类与退出码。所有行为以已交付的 `cli/src/` 实现为准。

## Requirements
### Requirement: 网关生命周期与单实例

`dshctl serve` SHALL 在前台托管 DSH Web 与网关；就绪后 MUST 在标准输出打印一行包含 `listen`、`urls`、`dsh_version`、`upstream` 的 JSON。同一状态目录 MUST 同时只允许一个网关实例，无法取得服务锁时 `serve` SHALL 以非零状态退出。`dshctl start` SHALL 以脱离终端的方式运行 `serve` 并返回同一服务 JSON；已有实例时 SHALL 返回现有服务而不重复启动。`dshctl status` SHALL 报告运行状态，`--json` MUST 输出服务对象或 `null`。`dshctl stop` SHALL 请求网关停止并等待服务锁释放，最长等待 8 秒。`serve` 收到 SIGINT 或 SIGTERM 时 MUST 终止 DSH 子进程并删除控制套接字。

#### Scenario: 前台启动并报告就绪

- **WHEN** 用户执行 `dshctl serve --listen 127.0.0.1:8048`
- **THEN** 标准输出出现包含监听地址、对外 URL、DSH 版本与上游地址的 JSON，网关开始接受连接

#### Scenario: 重复实例被拒绝

- **WHEN** 同一状态目录已有网关运行，用户再次执行 `dshctl serve`
- **THEN** 命令以非零状态退出并提示状态目录已被占用

#### Scenario: 后台启动与停止

- **WHEN** 用户执行 `dshctl start`，随后执行 `dshctl stop`
- **THEN** `start` 返回服务 JSON，`stop` 成功退出，随后 `status --json` 输出 `null`

#### Scenario: 已运行时幂等

- **WHEN** 网关正在运行，用户再次执行 `dshctl start`
- **THEN** 命令返回现有服务 JSON，不新建监听或 DSH 子进程

#### Scenario: 信号退出清理

- **WHEN** 前台网关收到 SIGINT 或 SIGTERM
- **THEN** 网关停止监听、终止 DSH 子进程并删除 `control.sock`

### Requirement: 监听地址、默认端口与已保存设置

网关默认监听 `127.0.0.1:8048`。`--listen` / `DSHCTL_LISTEN`、`--public-url` / `DSHCTL_PUBLIC_URL`、`--tls-cert`、`--tls-key` 中任一提供时，本次启动 MUST 使用完整的显式配置；否则 SHALL 复用 `gateway.json` 中保存的设置。网关 MUST 拒绝绑定多播地址。监听端口为 0 的启动 SHALL NOT 保存网关设置。`gateway listen` SHALL 打印下次启动的监听地址；`gateway listen all` SHALL 保存 `0.0.0.0` 监听，`gateway listen local` SHALL 保存 `127.0.0.1` 监听，两者 MUST 保留原端口与其余网关设置，且只影响下次启动。

#### Scenario: 默认监听

- **WHEN** 状态目录没有保存过网关设置，用户执行 `dshctl serve`
- **THEN** 网关监听 `127.0.0.1:8048`

#### Scenario: 保存的监听可复用

- **WHEN** 用户先执行 `gateway listen all`，之后不带网络参数执行 `dshctl start`
- **THEN** 网关监听 `0.0.0.0:<原端口或 8048>`

#### Scenario: 临时端口不保存

- **WHEN** 用户以 `--listen 127.0.0.1:0` 启动网关
- **THEN** 本次监听系统分配的端口，`gateway.json` 不记录该临时端口

#### Scenario: 拒绝多播地址

- **WHEN** 用户以多播地址作为 `--listen` 启动网关
- **THEN** 命令以非零状态退出并提示不能绑定多播地址

### Requirement: 上游 DSH Web 与启动 URL 校验

网关 SHALL 以 `dsh --profile web --host 127.0.0.1 --port 0 --no-open` 启动上游，并且 MUST 只接受形如 `dsh web: http://127.0.0.1:<非零端口>/?token=<非空>` 的启动行：路径为 `/`、只有一个 `token` 参数、无用户名密码、无片段、无多余参数。30 秒内未取得启动 URL SHALL 失败。上游地址 MUST 固定为该启动行中的回环地址与端口；DSH 在就绪前退出 SHALL 报错。启动成功后网关 SHALL 用启动 URL 换取上游 `dsh-auth-` 会话 cookie，并每小时续期；续期失败 MUST 打印提示后继续重试。

#### Scenario: 取得上游并完成会话引导

- **WHEN** DSH 在 30 秒内打印合法的 `dsh web:` 启动行
- **THEN** 网关记录回环上游地址、换取 `dsh-auth-` cookie，并报告包含 `upstream` 的服务 JSON

#### Scenario: 非法启动行不采纳

- **WHEN** 启动行不是 `dsh web: http://127.0.0.1:<端口>/?token=<非空>` 形式（含额外参数、非回环主机或不是 `dsh web:` 前缀）
- **THEN** 网关忽略该行；在超时前没有合法行时启动失败

#### Scenario: 启动超时

- **WHEN** DSH 在 30 秒内没有报告合法启动 URL 且仍在运行
- **THEN** `serve` 以非零状态退出并提示等待启动 URL 超时

### Requirement: 对外地址与 Host/Origin 校验

网关 SHALL 只接受 Host 命中某个已广告 URL authority 的请求；请求带 Origin 时必须与对应 URL 的 origin 完全一致，否则 MUST 返回 403。HTTP 与 HTTPS SHALL NOT 共用同一 authority，配置冲突时 MUST 拒绝启动或保存。非法请求目标（带 authority 的绝对 URI、路径不以 `/` 开头、CONNECT、TRACE）MUST 返回 400。上游不可用时 SHALL 返回 502。

#### Scenario: 未广告的 Host

- **WHEN** 请求的 Host 不是任何已广告地址
- **THEN** 网关返回 403

#### Scenario: Origin 不匹配

- **WHEN** 请求的 Origin 与 Host 对应地址的 origin 不一致
- **THEN** 网关返回 403

#### Scenario: 同一 authority 使用两种协议

- **WHEN** 配置中同一 authority 同时以 HTTP 与 HTTPS 出现
- **THEN** 网关拒绝该配置并报错

#### Scenario: 非法请求目标

- **WHEN** 客户端发送 CONNECT、TRACE 或带 authority 的绝对 URI
- **THEN** 网关返回 400

### Requirement: 局域网 IPv4 地址发现

HTTP 网关监听 IPv4 通配地址时 SHALL 枚举本机活动 IPv4 地址并广告局域网 URL：排除回环、未指定、多播、链路本地与广播地址，最多广告 32 条，按 authority 去重。每次 `status` SHALL 重新枚举并更新广告列表。TLS 监听或非通配监听 SHALL NOT 广告局域网地址。

#### Scenario: 通配 HTTP 监听广告局域网地址

- **WHEN** 网关以 `--listen 0.0.0.0:8048` 且未启用 TLS 启动
- **THEN** 服务 JSON 的 `urls` 包含本机活动网卡对应的 `http://<IPv4>:8048/` 地址

#### Scenario: 网络变化后刷新

- **WHEN** 网关运行中 `status` 被再次调用
- **THEN** 网关重新枚举 IPv4 地址并按新的结果更新广告列表

#### Scenario: TLS 监听不广告局域网地址

- **WHEN** 网关启用 TLS 或监听具体地址而非 IPv4 通配地址
- **THEN** 服务 JSON 不包含自动发现的局域网地址

### Requirement: 设备令牌签发与一次性秘密

`token create <label>` SHALL 在运行中的网关上签发设备令牌；服务未运行且未指定 `--raw` 时 MUST 失败并提示先启动服务。秘密格式 MUST 为 `dshctl_<24 位十六进制 id>_<64 位十六进制 secret>`。`--url` MUST 命中网关当前已广告的地址，否则拒绝。`--raw`（未配合 `--json`）SHALL 只输出 Bearer 秘密，且不要求服务运行。`--json` SHALL 输出 `{"id", "url"}`，使用 `--raw` 时输出 `{"id", "token"}`。标签 MUST 去除首尾空白后非空、不超过 100 字节且不含控制字符。`token create` MUST NOT 接受过期时间参数；设备令牌在撤销前持续有效，签发链接换取的浏览器会话为 30 天。令牌库 MUST 只保存秘密的 SHA-256 摘要；`token list` MUST NOT 返回秘密或摘要，任何命令 SHALL NOT 通过列表、状态或日志再次输出秘密。

#### Scenario: 签发启动链接

- **WHEN** 网关运行中执行 `dshctl token create "手机" --json`
- **THEN** 标准输出返回令牌 id 与带 `token` 查询参数的启动链接

#### Scenario: 未启动服务

- **WHEN** 网关未运行且未指定 `--raw`，用户执行 `dshctl token create "手机"`
- **THEN** 命令以非零状态退出并提示先启动服务

#### Scenario: 非广告地址被拒绝

- **WHEN** `--url` 指定的地址不在网关当前广告列表中
- **THEN** 命令拒绝签发并提示该地址未被网关广告

#### Scenario: Bearer 秘密

- **WHEN** 用户执行 `dshctl token create "脚本" --raw`
- **THEN** 命令只输出 `dshctl_...` 秘密，不要求网关运行

#### Scenario: 状态文件不含秘密

- **WHEN** 令牌签发成功后检查 `tokens.json`
- **THEN** 文件中只有 id、标签与 SHA-256 摘要，不含启动链接查询串或秘密

#### Scenario: 标签约束

- **WHEN** 网关运行中，用户以空标签、超过 100 字节或包含控制字符的标签执行 `token create`
- **THEN** 签发失败并报错

### Requirement: 令牌列出、撤销与桌面端令牌

`token list [--json]` SHALL 输出令牌 id 与标签；桌面端令牌的标签 MUST 固定为 `DSH Connect`。`token revoke <id>` SHALL 删除令牌记录，id 不存在时 MUST 失败。撤销后该令牌的会话 cookie、Bearer 与 WebSocket MUST 失效。`token desktop [--json]` SHALL 返回稳定的工作区启动链接；重复调用 MUST 返回同一令牌，除非该令牌已被撤销；撤销后下一次调用 SHALL 生成新令牌。

#### Scenario: 列出令牌

- **WHEN** 用户执行 `dshctl token list`
- **THEN** 每行输出一个令牌的 id 与标签，不输出秘密

#### Scenario: 撤销后会话失效

- **WHEN** 用户撤销某设备令牌，随后用该令牌签发的 cookie 或 Bearer 访问网关
- **THEN** 网关返回 401，已建立的 WebSocket 被关闭

#### Scenario: 撤销不存在的令牌

- **WHEN** 用户撤销一个不存在的令牌 id
- **THEN** 命令以非零状态退出并提示令牌不存在

#### Scenario: 桌面端令牌稳定复用

- **WHEN** 网关运行中连续两次执行 `dshctl token desktop --json`
- **THEN** 两次返回相同的 id 与启动链接

#### Scenario: 撤销后重建桌面令牌

- **WHEN** 用户撤销桌面端令牌后再次执行 `dshctl token desktop --json`
- **THEN** 网关返回新的 id 与启动链接

### Requirement: 启动链接与二维码

启动链接 SHALL 由所选网关地址追加 `token` 查询参数组成。`--qr` SHALL 在终端渲染该链接的二维码，并随后打印链接本身。`--qr` 与 `--json` SHALL 互斥，`--raw` 与 `--url` / `--qr` SHALL 互斥；冲突时命令 MUST 以用法错误退出。

#### Scenario: 二维码与链接一致

- **WHEN** 用户执行 `dshctl token create "手机" --qr`
- **THEN** 终端显示二维码，随后打印带 `token` 参数的启动链接

#### Scenario: 冲突参数

- **WHEN** 用户同时指定 `--qr` 与 `--json`，或同时指定 `--raw` 与 `--url`
- **THEN** 命令以退出码 2 结束并提示参数冲突

### Requirement: 浏览器会话与 Bearer 鉴权

访问 `/?token=<secret>` 时网关 SHALL 校验摘要并返回 303 与 `dshctl_session` cookie；cookie MUST 为 HttpOnly、SameSite=Strict、30 天有效，并在 HTTPS 地址下带 `Secure`。会话 claims MUST 绑定令牌 id、过期时间与访问 origin。请求带合法 Bearer 秘密时 SHALL 直接通过鉴权。缺少或无效凭据 MUST 返回 401。已认证的 `/connect` MUST 返回 404。带 Upgrade 头但不是 GET + `Upgrade: websocket` + `Connection` 含 `upgrade` 的请求 MUST 返回 400。网关 MUST 隐藏上游 `Set-Cookie`，并为响应设置 `Cache-Control: private, no-store` 与 `Referrer-Policy: no-referrer`。未撤销且未过期的会话 SHALL 在网关重启后继续有效。

#### Scenario: 交换启动链接

- **WHEN** 浏览器访问带合法 `token` 参数的启动链接
- **THEN** 网关返回 303、`Location: ./` 与 HttpOnly 会话 cookie，且响应不包含秘密

#### Scenario: Bearer 直接访问

- **WHEN** 请求带 `Authorization: Bearer <secret>` 且令牌有效
- **THEN** 网关放行请求

#### Scenario: 会话跨重启有效

- **WHEN** 网关停止并用相同设置重新启动，客户端继续携带未撤销、未过期的会话 cookie
- **THEN** 网关返回 200，不要求重新交换启动链接

#### Scenario: 无效凭据

- **WHEN** 请求没有凭据、令牌无效、令牌已撤销或会话已过期
- **THEN** 网关返回 401

#### Scenario: 已认证的 /connect

- **WHEN** 已认证客户端访问 `/connect` 或 `/connect/`
- **THEN** 网关返回 404

#### Scenario: 非 WebSocket 升级

- **WHEN** 请求带 `Upgrade` 头但不是合法的 WebSocket 升级请求
- **THEN** 网关返回 400

### Requirement: 外部网关地址与反向代理

`gateway address <url>` SHALL 保存并立即应用外部访问地址；`gateway address --clear` SHALL 删除该地址；不带参数 SHALL 打印当前保存值，未设置时输出 `null`。地址 MUST 是具体的 HTTP 或 HTTPS origin：不得包含通配符域名、未指定或多播 IP、端口 0、用户名密码、路径、查询或片段。反向代理接入时，代理 MUST 保留客户端使用的 Host（含非默认端口）与 Origin，并转发 WebSocket 升级。

#### Scenario: 设置并即时生效

- **WHEN** 网关运行中执行 `dshctl gateway address https://dsh.example.com:8443/`
- **THEN** 命令输出该地址，网关随即接受 Host 为 `dsh.example.com:8443`、Origin 为该 origin 的请求

#### Scenario: 清除外部地址

- **WHEN** 用户执行 `dshctl gateway address --clear`
- **THEN** 命令输出 `null`，网关不再接受该外部地址的请求

#### Scenario: 非法地址被拒绝

- **WHEN** 用户设置带路径、查询、通配符域名、凭据或端口 0 的地址
- **THEN** 命令以非零状态退出并提示地址必须是具体的 HTTP/HTTPS origin

### Requirement: Tailscale 接入

`tailscale status|up|url|serve|unserve` SHALL 委托官方 `tailscale` CLI。`url` MUST 要求 Tailscale 后端处于 `Running` 且端口非 0，并输出 `https://<Self.DNSName>:<port>/`（默认端口按 URL 规范化）。`serve` MUST 要求网关监听回环或通配地址、本地 origin 已广告、目标 Tailnet URL 已广告，并拒绝已启用 Funnel 的端口与已被其他应用占用的根路径；重复发布同一映射 SHALL 幂等。`unserve` MUST 只解除属于本网关的映射，其他映射 MUST 拒绝。

#### Scenario: 生成 Tailnet URL

- **WHEN** Tailscale 已连接，用户执行 `dshctl tailscale url --port 8443`
- **THEN** 命令输出本机 MagicDNS 名称对应的 `https://<host>:8443/`

#### Scenario: 发布私有 Tailnet 映射

- **WHEN** 网关监听回环地址，且 Tailnet URL 已在网关广告地址中
- **THEN** `dshctl tailscale serve --port 8443` 在后台发布该映射并输出 Tailnet URL

#### Scenario: 拒绝 Funnel 端口

- **WHEN** 目标端口在 `tailscale serve status --json` 中 `AllowFunnel` 为真
- **THEN** 命令拒绝发布并提示选择私有端口

#### Scenario: 拒绝非回环网关

- **WHEN** 网关监听具体非回环地址（如 `192.0.2.1:8048`）
- **THEN** `tailscale serve` 拒绝执行并提示需要回环或通配监听

#### Scenario: 拒绝未广告的 Tailnet URL

- **WHEN** 本次启动没有把对应 Tailnet URL 加入网关广告地址
- **THEN** `tailscale serve` 拒绝执行并提示先加入广告地址

#### Scenario: 解除映射

- **WHEN** 目标映射属于本网关，用户执行 `dshctl tailscale unserve --port 8443`
- **THEN** 命令只移除该映射

### Requirement: WireGuard 与系统 VPN 接入

`vpn status` SHALL 调用 `wg show` 报告接口与握手。`vpn up <config>` 与 `vpn down <config>` SHALL 规范化配置路径，要求目标是存在的 `.conf` 文件，并分别调用 `wg-quick up <path>` 与 `wg-quick down <path>`。CLI MUST NOT 读取、复制或保存 VPN 私钥。

#### Scenario: 拉起与断开隧道

- **WHEN** 用户以合法 `.conf` 文件执行 `dshctl vpn up /path/to/office.conf`
- **THEN** 命令调用 `wg-quick up`，并把其退出状态作为命令结果

#### Scenario: 非 .conf 文件被拒绝

- **WHEN** 传入的路径不是存在的 `.conf` 文件
- **THEN** 命令以非零状态退出并提示需要 WireGuard 配置

#### Scenario: 查看隧道状态

- **WHEN** 用户执行 `dshctl vpn status`
- **THEN** 命令输出 `wg show` 的接口与握手信息

### Requirement: 直接 HTTPS 监听

提供 `--tls-cert` 时 MUST 同时提供 `--tls-key` 与至少一个 HTTPS 外部地址；证书与私钥 MUST 能按 PEM 解析。网关 SHALL 在该监听上终止 TLS，并对 HTTPS 地址签发的会话 cookie 加 `Secure`。

#### Scenario: HTTPS 启动

- **WHEN** 用户提供可解析的 PEM 证书、私钥与 HTTPS 外部地址
- **THEN** 网关接受 TLS 连接、完成启动 URL 交换，并签发带 `Secure` 的会话 cookie

#### Scenario: 缺少密钥

- **WHEN** 只提供 `--tls-cert` 而没有 `--tls-key`
- **THEN** 命令以用法或运行错误退出并提示证书与私钥必须同时提供

#### Scenario: 没有 HTTPS 地址

- **WHEN** 提供证书和私钥，但所有外部地址都不是 HTTPS
- **THEN** 命令以非零状态退出并提示 TLS 需要 HTTPS 外部地址

### Requirement: 状态目录与文件权限

状态目录默认 `~/.dshctl`，可由 `--state-dir` 或 `DSHCTL_STATE_DIR` 覆盖，路径 MUST 为绝对路径。目录 SHALL 以 0700 创建，并且 MUST 由当前用户拥有、权限不向组或其他用户开放。令牌库、会话密钥、桌面密钥、网关配置、外部地址文件与锁文件 MUST 为 0600；锁文件与私钥打开时 MUST 禁止跟随符号链接；私钥 MUST 恰好为 32 字节且模式为 0600。JSON 写入 MUST 先写同目录临时文件、fsync 后原子替换。

#### Scenario: 首次创建目录

- **WHEN** 状态目录不存在，用户首次运行 `dshctl`
- **THEN** 目录以 0700 创建

#### Scenario: 权限不符

- **WHEN** 状态目录属于其他用户，或权限允许组/其他用户访问
- **THEN** 命令以非零状态退出并提示目录必须归当前用户且模式为 0700

#### Scenario: 私钥文件校验

- **WHEN** `session.key` 或 `desktop.key` 不是普通文件、长度不是 32 字节、属主不符或模式不是 0600
- **THEN** 命令拒绝继续并提示私钥文件无效

#### Scenario: 令牌文件权限

- **WHEN** 令牌签发后检查 `tokens.json`
- **THEN** 文件模式为 0600

### Requirement: 配置持久化与恢复

成功启动且显式提供网络参数、监听端口非 0 时，网关 SHALL 保存监听地址、公开 URL 列表与 TLS 路径，TLS 路径 MUST 为绝对路径。无参数启动 SHALL 复用已保存设置；显式参数 SHALL 覆盖已保存设置。`gateway address` 在运行中 SHALL 通过控制套接字即时生效并持久化；`gateway listen` SHALL 只影响下次启动。控制套接字 SHALL 在启动时清理同名陈旧文件，并在退出时删除。

#### Scenario: 无参数复用保存的设置

- **WHEN** 上次成功启动保存了监听与外部地址，用户再次不带参数执行 `dshctl start`
- **THEN** 网关使用保存的监听地址与外部地址

#### Scenario: 显式参数覆盖

- **WHEN** 已保存监听 `127.0.0.1:8048`，用户执行 `dshctl start --listen 127.0.0.1:9000`
- **THEN** 本次启动监听 9000，并在成功后保存新端口

#### Scenario: 运行中修改外部地址

- **WHEN** 网关运行中执行 `dshctl gateway address <url>` 或 `--clear`
- **THEN** 广告地址立即更新，无需重启

#### Scenario: 陈旧控制套接字

- **WHEN** 上次异常退出留下 `control.sock`
- **THEN** 新网关启动时删除该文件并重新绑定

### Requirement: 版本探测

`self check [--json]` SHALL 报告当前版本、最新版本、是否有更新、Release 页面与资产名。探测 MUST 优先读取 `https://github.com/BBBOND/DSH-Connect/releases/latest` 的跳转，且不得跟随重定向；跳转目标 MUST 是 `https://github.com/BBBOND/DSH-Connect/releases/tag/<tag>`，tag 允许可选 `v` 或 `V` 前缀。网页路径失败 SHALL 回退到 `https://api.github.com/repos/BBBOND/DSH-Connect/releases/latest`，并在 `GH_TOKEN` 或 `GITHUB_TOKEN` 存在时携带 Bearer 令牌。两条路径都失败时错误 MUST 同时包含网页与 API 的原因。`--json` 字段 MUST 为 `current`、`latest`、`available`、`release_url`、`assets`。

#### Scenario: 网页跳转优先

- **WHEN** `releases/latest` 返回指向 Release tag 页面的 3xx 跳转
- **THEN** 命令从 `Location` 取得 tag，不调用 REST API

#### Scenario: REST API 兜底

- **WHEN** 网页跳转失败或返回非 Release 页面
- **THEN** 命令改用 GitHub REST API 获取 tag 与资产列表

#### Scenario: 两条路径都失败

- **WHEN** 网页跳转与 REST API 都失败
- **THEN** 命令以非零状态退出，错误信息同时包含两条路径的原因

#### Scenario: JSON 契约

- **WHEN** 用户执行 `dshctl self check --json`
- **THEN** 标准输出是一个包含 `current`、`latest`、`available`、`release_url`、`assets` 的 JSON 对象

#### Scenario: 非语义化标签

- **WHEN** Release tag 不能解析为语义化版本
- **THEN** `available` 为 false，`latest` 保留原始标签，并提示无法比较版本

### Requirement: 自更新资产选择与 SHA-256 校验

`self update` SHALL 按平台与架构推导发行包名：macOS 的 `aarch64` 与 `x86_64` 使用 `macos-universal`，Linux 的 `x86_64` 与 `aarch64` 分别使用对应名称；其他组合 MUST 报「不支持自动更新」。更新 MUST 先取同名 `.sha256` 并校验其格式与文件名，再下载发行包并计算摘要；摘要不符 MUST 失败并保持当前二进制不变。下载 MUST 限制发行包不超过 512 MiB、解包出的 `dshctl` 不超过 256 MiB。资产地址 MUST 位于 `https://github.com/`。

#### Scenario: 平台包名

- **WHEN** 在 macOS 或 Linux 上检查到新版本
- **THEN** 命令按 `DSH-Connect-<版本>-cli-<平台>.tar.gz` 推导发行包并查找同名 `.sha256`

#### Scenario: 校验失败保留当前二进制

- **WHEN** 下载内容的 SHA-256 与 `.sha256` 文件不一致
- **THEN** 命令报校验失败并退出非零，当前 `dshctl` 内容与权限保持不变

#### Scenario: 不支持的平台

- **WHEN** 在 Windows、Linux arm 等没有发行包的组合上检查到新版本后执行 `self update`
- **THEN** 命令报「不支持自动更新」并以非零状态退出

#### Scenario: 非 GitHub 资产地址

- **WHEN** Release 资产地址不位于 `https://github.com/`
- **THEN** 命令拒绝下载并退出非零

### Requirement: 原子替换与 .app 保护

替换前 MUST 确认当前可执行文件是普通文件。替换 SHALL 在目标同目录创建 `.dshctl-update-*` 临时文件、写入新内容并 fsync、沿用原权限（`0o7777` 掩码内）、再 rename 覆盖目标。目标路径任一组件以 `.app` 结尾（大小写不敏感）时 MUST 拒绝替换，并提示改用 DMG 或桌面端更新。`self update --json` SHALL 在状态字段之外输出布尔字段 `updated`。

#### Scenario: 替换并保留权限

- **WHEN** 校验通过且目标不在 `.app` 内
- **THEN** 命令用新二进制原子替换目标，并保留原文件权限

#### Scenario: 拒绝 .app 内的二进制

- **WHEN** 当前 `dshctl` 位于 `Something.app/Contents/MacOS/`
- **THEN** 命令拒绝替换并提示下载新版 DMG 或通过桌面端更新

#### Scenario: 目标不是普通文件

- **WHEN** 当前可执行文件路径不是普通文件
- **THEN** 命令拒绝替换并提示重新安装

#### Scenario: JSON 报告 updated

- **WHEN** 用户执行 `dshctl self update --json`
- **THEN** 输出包含 `current`、`latest`、`available`、`release_url`、`assets` 与 `updated`

### Requirement: JSON 输出与退出码

`--json` 模式 SHALL 在标准输出只写一个 JSON 对象或 `null`；`self update --json` 的进度信息 MUST 写 stderr。`self` 的 JSON 模式失败 MUST 输出 `{"error": "..."}` 到 stderr 并以 1 退出。成功退出码 SHALL 为 0；运行期、网络或校验失败 SHALL 为 1；命令行用法错误（未知命令、参数冲突、非法值）SHALL 为 2。

#### Scenario: 用法错误

- **WHEN** 用户执行不存在的子命令或互相冲突的参数
- **THEN** 命令以退出码 2 结束

#### Scenario: 运行期错误

- **WHEN** 命令因服务未启动、令牌不存在、地址非法或网络失败而失败
- **THEN** 命令以退出码 1 结束并把错误写到 stderr

#### Scenario: JSON 模式错误

- **WHEN** `self` 子命令在 `--json` 模式下失败
- **THEN** stderr 出现 `{"error": "..."}`，退出码为 1，stdout 不出现半个 JSON 对象

#### Scenario: 停止状态

- **WHEN** 网关未运行且用户执行 `dshctl status --json`
- **THEN** 标准输出为 `null`，退出码为 0

### Requirement: 本机 DSH 版本管理

`dsh version` SHALL 执行 `--dsh-bin` 指向的 `dsh --version`，8 秒超时并要求输出可解析为语义化版本。`dsh versions` SHALL 输出 npm 上 `@deepseek-ai/dsh` 的版本列表。`dsh install <version>` MUST 仅允许默认 `dsh` 二进制，MUST 要求网关已停止（服务锁可用），SHALL 执行 `npm install --global @deepseek-ai/dsh@<version>`，并在结束后复查 `dsh --version` 等于目标版本。

#### Scenario: 查看本机版本

- **WHEN** 用户执行 `dshctl dsh version`
- **THEN** 命令输出 `dsh --version` 的语义化版本号

#### Scenario: 安装指定版本

- **WHEN** 网关已停止，用户执行 `dshctl dsh install 0.2.3-alpha.2`
- **THEN** 命令通过 npm 全局安装该版本，并确认 `dsh --version` 与之相等

#### Scenario: 服务运行中拒绝安装

- **WHEN** 网关正在运行，用户执行 `dshctl dsh install <version>`
- **THEN** 命令拒绝执行并提示先停止服务

#### Scenario: 自定义 dsh 路径拒绝安装

- **WHEN** 用户通过 `--dsh-bin` 指定非默认路径后执行 `dshctl dsh install <version>`
- **THEN** 命令拒绝执行并提示 npm 版本管理只支持默认 `dsh` 二进制

