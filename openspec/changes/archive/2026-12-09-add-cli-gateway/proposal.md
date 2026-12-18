# Proposal

## Why

用户把 DeepSeek Harness Web（`dsh --profile web`）部署在 Linux 或 macOS 本机后，手机、平板和桌面端需要一个稳定、可撤销的访问入口。DSH 默认只监听 `127.0.0.1` 的临时端口，启动 URL 里的 process token 随进程重启变化；手工从终端复制链接再发给其他设备既不方便，也无法按设备撤销。`dshctl` 把这些步骤收敛成本机命令行网关：托管 DSH Web、签发设备令牌、生成可扫码的启动链接，并通过 Tailscale、WireGuard 或反向代理接入。本变更把已经交付的 `dshctl` 能力补录为 OpenSpec 规格，行为以 `cli/src/` 代码为准。

## What Changes

- 新增 Rust 命令行工具 `dshctl`（`cli/`），提供 `start` / `serve` / `status` / `stop` 生命周期命令；后台 `start` 派生脱离终端的 `serve` 监护进程，前台 `serve` 就绪后在标准输出打印服务 JSON。
- 网关默认监听 `127.0.0.1:8048`，可用 `--listen`、`DSHCTL_LISTEN`、`gateway listen all|local` 与已保存设置改变；HTTP 网关监听 IPv4 通配地址时会广告本机局域网 IPv4 地址。
- 从 `dsh --profile web --host 127.0.0.1 --port 0 --no-open` 的 `dsh web:` 启动行取得上游临时端口，并在网关侧换取和续期上游会话 cookie。
- 设备令牌：`token create`（含 `--url`、`--qr`、`--raw`、`--json`）、`token list`、`token revoke`、`token desktop`；秘密只在签发时显示一次，状态文件只保存 SHA-256 摘要。
- 启动链接为网关地址追加 `token` 查询参数，终端用 `--qr` 渲染二维码；移动端扫码后由网关换取 30 天有效的 HttpOnly 会话 cookie，也可直接用 Bearer 令牌访问。
- 对外地址与接入：`gateway address` 设置或清除反向代理/NAT 的外部地址；`tailscale status|up|url|serve|unserve` 对接官方 Tailscale 客户端；`vpn status|up|down` 对接系统 WireGuard 的 `wg` / `wg-quick`。
- 直接 HTTPS：`--tls-cert` / `--tls-key` 配合 HTTPS 外部地址，由网关在 VPN 或局域网地址上终止 TLS，HTTPS 会话 cookie 带 `Secure`。
- 网关只接受已广告的 Host 与 Origin，剥离客户端 `Authorization` / `Cookie`，隐藏上游 `Set-Cookie`，并为响应加 `Cache-Control: private, no-store` 与 `Referrer-Policy: no-referrer`；已认证的 `/connect` 返回 404。
- 自检查与自更新：`self check` / `self update` 优先读取 GitHub `releases/latest` 网页跳转，失败时回退 REST API（可用 `GH_TOKEN` / `GITHUB_TOKEN`）；按平台推导 `DSH-Connect-<版本>-cli-<平台>.tar.gz`，校验同名 `.sha256` 后以同目录临时文件加原子 rename 替换自身，并拒绝替换 `.app` 包内的二进制。
- 本机 DSH 版本管理：`dsh version`、`dsh versions`、`dsh install <版本>`；安装只允许默认 `dsh` 二进制，且必须先停止网关。
- 状态统一放在 `~/.dshctl`（`--state-dir` / `DSHCTL_STATE_DIR` 可改）：目录 0700，令牌、密钥、配置和锁文件 0600，JSON 原子写入，私钥文件禁止跟随符号链接。
- 输出契约：`--json` 输出单个对象或 `null`，`self` 的 JSON 模式进度写 stderr；成功退出码 0，运行期/网络/校验失败 1，命令行用法错误 2。

## Capabilities

### New Capabilities

- `cli-gateway`: 本机 DSH Web 网关的命令行入口，覆盖服务生命周期、监听与外部地址、设备令牌与浏览器会话、启动链接与二维码、Tailscale/WireGuard/反向代理接入、直接 HTTPS、状态文件与权限、自检查/自更新，以及错误分类与退出码。

### Modified Capabilities

（无 —— `openspec/specs/` 尚无已归档能力。）

## Impact

- 新增 `cli/` Rust crate（当前 `dshctl` 0.6.17），不修改 DSH、桌面端、Android 或 iOS 源码；网关只消费 DSH 已有的 `dsh --profile web` 输出。
- 运行期依赖 `dsh` 与 Node.js；`dsh versions` / `dsh install` 依赖 `npm`；Tailscale 与 WireGuard 命令要求相应官方客户端在 `PATH`。
- 新增 `~/.dshctl` 状态目录，以及其中的 `tokens.json`、`session.key`、`desktop.key`、`gateway.json`、`gateway-address.json`、`control.sock` 与锁文件；不写入 DSH 自己的 `DSH_HOME`。
- 新增 `.github/workflows/cli-package.yml` 发布 macOS Universal、Linux x86_64 与 Linux aarch64 三个 `dshctl` 包及 `.sha256`；`docs/RELEASING.md` 规定包名必须与自更新推导一致。
- 安全影响：令牌秘密只存摘要；状态文件限当前用户读写；网关以 Host/Origin 允许列表阻断跨源与 DNS rebinding；撤销令牌会同时失效该令牌的 cookie、Bearer 与 WebSocket。
- 不支持 Windows；桌面端与移动端的嵌入式 VPN 不在本能力内，CLI 只调用系统 `wg-quick`、`tailscale` 并上报其退出状态。
