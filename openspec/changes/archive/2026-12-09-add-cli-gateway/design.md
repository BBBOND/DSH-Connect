# Design

## Context

`dshctl` 是 Linux/macOS 上的单二进制 Rust CLI，当前版本 0.6.17（随 0.6.14 首次公开发布）。它解决的是本机 DSH Web 的访问入口问题，不是替代 DSH 的协议客户端。本变更补录已经交付并验证过的能力，行为以 `cli/src/` 代码为准。

关键事实：

- DSH 以 `dsh --profile web --host 127.0.0.1 --port 0 --no-open` 启动，在临时端口打印 `dsh web: http://127.0.0.1:<port>/?token=<token>`；该 process token 在 DSH 重启后变化。
- 网关与 DSH 子进程同生命周期：前台 `serve` 直接监护，后台 `start` 以 `setsid` 派生子进程，通过 Unix 控制套接字读取 `status` / `stop` / `address`。
- 状态保存在 `~/.dshctl`，不接管 `DSH_HOME`；DSH 继续使用用户原有的目录。
- 发行包由 `.github/workflows/cli-package.yml` 构建，包名必须与 `self update` 的平台推导一致。

行为契约见 `proposal.md` 与 `specs/cli-gateway/spec.md`。本设计解释这些行为背后的取舍。

## Goals / Non-Goals

**Goals:**

- 一条命令启动/停止本机网关；网关重启后，未过期且未撤销的令牌与会话继续可用。
- 设备令牌可签发、可列出、可撤销，秘密只显示一次，状态文件泄露不等于令牌泄露。
- 手机扫码即可进入；外部接入覆盖局域网、Tailscale、WireGuard、反向代理与直接 HTTPS。
- 自检查与自更新在 GitHub API 限流时仍可用；校验失败不破坏当前二进制。
- 状态文件默认拒绝其他用户读取，所有 JSON 写入原子完成。
- 机器可读输出稳定，供桌面端「关于 DSH Connect」等调用方消费。

**Non-Goals:**

- 不实现 DSH 协议、聊天 UI 或会话管理，不修改 DSH。
- 不管理 DNS、路由器端口映射、证书签发或反向代理配置本身。
- 不替代 Tailscale/WireGuard 客户端，不读取或保存 VPN 私钥。
- 不支持 Windows；不提供图形界面。
- 不管理桌面端/移动端的嵌入式 VPN 隧道。

## Decisions

### D1. 单进程监护与同进程反向代理

`dshctl serve` 先以非阻塞方式取得 `service.lock`，再派生并监护 `dsh` 子进程；拿到启动 URL 后，在同一个进程里运行 HTTP(S) 反向代理、Unix 控制套接字和上游会话续期。`start` 只是用当前可执行文件以 `setsid` 派生子进程执行 `serve`，把 stderr 写入状态目录的私有启动日志，然后轮询控制套接字拿到服务 JSON。

理由：代理与 DSH 生命周期绑定，DSH 退出即可整体退出；单二进制避免额外守护进程和安装步骤。替代方案（systemd/launchd 单元）会引入平台差异，且无法把「DSH 临时端口」这一事实建模为单元依赖，未采用。

### D2. 状态目录即安全边界

`~/.dshctl` 由 `State::open` 校验：必须是绝对路径、由当前用户拥有、权限不向组和其他用户开放；不存在时以 0700 创建。锁文件与私钥以 0600、`O_NOFOLLOW` 打开，令牌库、网关配置与地址文件以 0600 原子写入；私钥必须恰好 32 字节且模式为 0600。JSON 统一使用同目录 `NamedTempFile`、`sync_all`、`persist`（rename）写入，并对目录做尽力而为的 fsync。`--state-dir` / `DSHCTL_STATE_DIR` 允许把状态放到独立卷或测试临时目录。

理由：令牌摘要、会话 HMAC 密钥和上游 cookie 都落在该目录，用目录权限做第一道边界，再对关键文件逐项校验，比只依赖 umask 可靠。替代方案（系统钥匙串）跨平台成本高，Linux 上没有统一实现。

### D3. 令牌摘要、按设备撤销与桌面端稳定令牌

令牌格式为 `dshctl_<24 位十六进制 id>_<64 位十六进制 secret>`；`tokens.json` 只保存 SHA-256 摘要和标签。签发时 `--raw` 输出 Bearer 秘密，否则输出带 `token` 查询参数的启动链接。浏览器首次访问 `/?token=...` 时，网关校验摘要并签发 HMAC 会话 cookie；claims 绑定令牌 id、过期时间与访问 origin。每个请求都复查令牌记录是否仍存在；`token revoke` 删除记录后 cookie、Bearer 与 WebSocket 同时失效（WebSocket 每 2 秒复查一次）。

桌面端使用 `desktop.key` 做 HMAC 派生稳定秘密，因此 `token desktop` 重复调用返回同一链接，撤销后才重建。理由：秘密只出现一次，状态文件泄露不等于可用令牌；HMAC 绑定 origin 让 cookie 不能跨已广告地址重放。替代方案（明文保存秘密）不满足一次性展示约束。

### D4. 地址模型：显式广告与 Host/Origin 精确匹配

网关维护一组已广告 URL：显式 `--public-url`、监听地址推导的 URL、保存的外部地址，以及 HTTP 通配监听时发现的局域网 IPv4。请求的 Host 必须命中某个 URL 的 authority；若带 Origin，必须与该 URL 的 origin 完全一致，否则 403。HTTP 与 HTTPS 不允许共用同一 authority。认证通过后 `/connect` 一律 404。非法请求目标（绝对 URI、非 `/` 开头路径、CONNECT、TRACE）返回 400。

理由：DSH Web 的 cookie 与 WebSocket 不区分来源，网关必须自己阻断 DNS rebinding 和跨源请求。替代方案（只校验 Host）无法阻止恶意 Origin 发起的浏览器请求。

### D5. 设置分层：显式参数 > 已保存 > 默认

无网络参数时 `serve` 读取 `gateway.json`；只要提供任一网络参数（`--listen`、`--public-url`、`--tls-cert`、`--tls-key`），本次启动完整使用显式配置，并在成功监听非 0 端口后保存。监听端口 0 的临时启动不保存。`gateway listen all|local` 只写「下次启动」的设置，正在运行的网关不变；`gateway address` 则在运行中通过控制套接字即时生效并持久化。TLS 证书路径在保存前转为绝对路径。

理由：临时端口启动常用于测试，不应污染下次启动；监听改动必须重新 bind，只能下次生效；外部地址只是允许列表，可以热更新。替代方案（监听地址热切换）需要重建 listener 与全部连接，收益不足。

### D6. 外部命令只做安全封装

Tailscale、WireGuard、npm 都交给官方 CLI。`tailscale serve` 先读取 `tailscale serve status --json`，只发布或解除本网关的映射；拒绝已启用 Funnel 的端口、拒绝非回环且非通配的网关、拒绝未广告的 Tailnet URL、拒绝占用他人根路径，重复发布同一映射则幂等。WireGuard 只接受规范化后存在的 `.conf` 文件并调用 `wg-quick up|down`，`vpn status` 调用 `wg show`。所有外部命令的退出状态都转成错误。

理由：网络工具的配置语义（ACL、路由、密钥）不属于本工具；封装比重新实现安全。替代方案（直接写 Tailscale 配置或调用 netlink）会绑定平台细节并放大权限面。

### D7. 自更新：网页跳转优先、摘要校验、原子替换

`self check` 先读 `releases/latest` 的 `Location`（不跟随跳转、不需要鉴权、不占 GitHub API 配额），失败才回退 REST API（`GH_TOKEN` / `GITHUB_TOKEN` 可选）。发行包按编译平台推导：macOS 两个架构共用 `macos-universal`，Linux 分 `x86_64` / `aarch64`；资产地址必须位于 `https://github.com/`。更新流程：先取 `.sha256` 并校验格式与文件名，再下载（512 MiB 上限）并边下边算 SHA-256；摘要匹配后才解包，只提取 basename 为 `dshctl` 的普通文件（256 MiB 上限），再写同目录 `.dshctl-update-*` 临时文件、沿用原权限、fsync 后 rename。任何一步失败都保留原文件。目标路径任一段以 `.app` 结尾时拒绝替换。

理由：网页跳转路径让共享出口 IP 的用户在 API 限流时仍能检查更新；摘要加原子替换保证中断不破坏可执行文件；`.app` 保护 macOS 应用签名。替代方案（直接覆盖写目标文件）在中断时会留下半个二进制。

### D8. 输出与退出码是契约

`status --json`、`token --json`、`gateway address` / `gateway listen`、`self check` / `self update --json` 都输出单个 JSON 对象或 `null`；`self` 的 JSON 模式把进度写 stderr，错误也以 `{"error": "..."}` 写 stderr 并退出 1。成功退出 0；运行期、网络或校验失败退出 1；clap 用法错误退出 2。网关 HTTP 侧用 303（登录）、401（未授权）、403（Host/Origin）、400（非法请求目标或升级）、404（`/connect`）、502（上游不可用）表达分类。

理由：桌面端「关于 DSH Connect」直接调用 `self check --json`，字段名是下游契约；结构化错误便于脚本判断。替代方案（错误也写 stdout）会破坏单对象输出。

### D9. 验证策略：单测、真实 DSH 集成与手工抽查

单元测试覆盖 URL 校验、Tailscale 目标推导、自更新解析/校验/替换等纯逻辑，共 23 条。`cli/tests/real_dsh.py` 用真实安装的 `dsh` 做集成测试：启动/停止、重启后登录保持、设备令牌、桌面令牌、WebSocket、撤销、TLS、监听设置切换、局域网地址与反向代理。二维码、`--raw`、令牌/状态行为、退出码与文件权限用真实命令抽查。

理由：网关的大部分风险在真实 DSH 的 cookie/WebSocket 行为，纯桩测试不足；自更新的解析与替换适合本地 HTTP 桩，避免测试依赖 GitHub。

## Risks / Trade-offs

- [状态目录被其他用户读取或替换] → 目录 0700、文件 0600、锁与私钥另用 `O_NOFOLLOW`、私钥长度与属主校验；已有目录权限不符时直接报错，不自动放宽。
- [令牌秘密丢失无法找回] → 设计上只存摘要；丢失后只能 `token revoke` 并重新签发。
- [反向代理未保留 Host/Origin] → 网关按已广告地址精确匹配，配置错误会得到 403；`cli/README.md` 明确要求保留 Host（含非默认端口）、Origin 并转发 WebSocket。
- [Tailscale Funnel 意外公开] → 检测 `AllowFunnel` 为真时拒绝发布；只能选私有端口。
- [自更新替换正在运行的二进制] → 原子 rename 不破坏运行中的进程，新版本在下次启动生效；若在 `.app` 内则拒绝，改走 DMG 或桌面端更新。
- [外部命令行为随平台/版本变化] → 只透传状态与错误，Tailscale 侧仅依赖 `status --json` 与 `serve status --json` 的稳定字段。
- [JSON 字段被下游依赖] → `current` / `latest` / `available` / `release_url` / `assets` / `updated` 保持稳定，新增字段只追加。
- [局域网地址随网络变化] → 每次 `status` 重新枚举并更新广告列表；上限 32 条，按 authority 去重。
- [临时端口启动不保存设置] → 需要固定入口时应显式 `gateway listen` 或带 `--listen` 启动，文档已说明。

## Migration Plan

- 新能力，`openspec/specs/` 无既有能力，无需迁移既有规格。
- 运行时首次执行创建 `~/.dshctl`（0700）；已存在的目录必须由当前用户拥有且权限不向组/其他用户开放（通常为 0700），否则报错，需要手动 `chmod 700`。
- 已发布：`dshctl` 自 0.6.14 起随版本发布 macOS Universal、Linux x86_64 与 Linux aarch64 包；当前 crate 版本为 0.6.17。升级只替换二进制，状态目录保留。
- 回滚：停止网关后换回旧二进制；`~/.dshctl` 不自动迁移或清理。若旧版无法读取某个 JSON，按错误提示删除对应文件后重新设置或签发令牌。
- 发布前置：`CLI package` 工作流必须生成与 `self update` 推导一致的三平台包名与 `.sha256`；`docs/RELEASING.md` 已把该一致性列为检查项。

## Open Questions

- Tailscale 与 WireGuard 分支目前只有代码审查和目标地址单测覆盖；本机没有 `tailscale` / `wg` 实机环境，发布映射与隧道建立未在本轮验证。
- `self update` 的下载、校验与替换由本地 HTTP 桩单测覆盖，尚未对真实 GitHub Release 执行端到端替换（避免在开发机替换当前二进制）。
- 以上是验证范围问题，不影响已收敛的设计决策。
