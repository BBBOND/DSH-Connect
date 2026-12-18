# Tasks

> 本变更为补录已交付能力，所有条目均已完成；每条末尾给出可复现或可核对的验证证据。未在当前环境验证的范围已在对应条目中明确标注。

## 1. 命令面与共享基座

- [x] 1.1 建立 `cli/` Rust crate（`dshctl` 0.6.17，edition 2024），用 clap 定义全局 `--state-dir` / `--dsh-bin` 与 `start`、`serve`、`status`、`stop`、`gateway`、`token`、`tailscale`、`vpn`、`dsh`、`self` 子命令。验证：`cli/Cargo.toml`；本机执行 `dshctl --help` 列出全部子命令（0.6.17 构建实测）。
- [x] 1.2 状态目录与文件权限：绝对路径校验、0700 创建与校验、0600 文件权限（锁与私钥另用 `O_NOFOLLOW`）、私钥 32 字节校验、JSON 临时文件 + fsync + rename。验证：`cli/src/state.rs`；实测新状态目录为 `drwx------`，`tokens.json`、`session.key` 与锁文件为 `-rw-------`；`real_dsh.py` 断言 `tokens.json` 模式为 0600。
- [x] 1.3 统一输出与退出码：`--json` 单对象、`self` 进度走 stderr、JSON 错误 `{"error"}` 加退出 1、clap 用法错误退出 2。验证：本机实测 `dshctl nope` 退出码 2；无服务时 `token create` 退出码 1；`selfupdate.rs::report` 与 `main.rs` 错误路径；`real_dsh.py` 断言 `status --json` 在停止后输出 `null`。

## 2. 网关生命周期

- [x] 2.1 `serve` 前台监护：非阻塞取得 `service.lock`、派生 `dsh --profile web --host 127.0.0.1 --port 0 --no-open`、解析 `dsh web:` 启动行、30 秒启动超时、SIGINT/SIGTERM 清理、Unix 控制套接字。验证：`cli/src/service.rs`；`real_dsh.py` 用真实 `dsh 0.2.3-alpha.3` 启动、查询与停止均通过。
- [x] 2.2 `start` / `status` / `stop`：`setsid` 派生、私有启动日志、45 秒内轮询控制套接字、停止等待服务锁最长 8 秒。验证：`real_dsh.py` 覆盖 start/stop/status，并在重启后比较 `listen`、`urls`、`dsh_version` 保持一致。
- [x] 2.3 上游会话：启动 URL 换取 `dsh-auth-` cookie，网关每小时续期，续期失败打印提示并继续。验证：`cli/src/proxy.rs` 的 `bootstrap` 与 `refresh_cookie`；`real_dsh.py` 在 stop/start 后复用旧 cookie 仍返回 200。
- [x] 2.4 监听设置：默认 `127.0.0.1:8048`、`gateway listen all|local`、端口 0 不保存、多播拒绝、显式参数覆盖保存。验证：`real_dsh.py` 断言默认监听、`listen all` 后重启生效且 TLS 登录保持；本机实测 `gateway listen` 输出 `"127.0.0.1:8048"`、`gateway listen all` 输出 `"0.0.0.0:8048"`、`gateway listen local` 输出 `"127.0.0.1:8048"`。
- [x] 2.5 地址模型：Host/Origin 精确匹配、HTTP 与 HTTPS 同 authority 冲突拒绝、HTTP 通配监听广告最多 32 个局域网 IPv4、每次 `status` 刷新。验证：`real_dsh.py` 的 401/403 断言与输出 `Wildcard HTTP gateway advertised 2 LAN address(es) and enforced exact origins`；单测 `service::tests::configured_origins_take_priority_over_discovered_addresses`、`proxy::tests::gateway_authorities_cannot_use_two_schemes`。

## 3. 设备令牌与会话

- [x] 3.1 `token create` / `list` / `revoke` / `desktop`：秘密格式、摘要存储、`--url` 必须命中广告地址、`--raw`、`--json`、标签约束。验证：`real_dsh.py` 覆盖 create/list/desktop/revoke；本机实测 `--json` 返回 `{"id","url"}`、`--raw` 返回 `dshctl_...` 秘密、`token list` 仅输出 id 与标签。
- [x] 3.2 一次性展示与撤销语义：`tokens.json` 只存 SHA-256 摘要；列表不返回秘密；撤销使 cookie、Bearer 与 WebSocket 失效；桌面令牌稳定且撤销后重建。验证：`real_dsh.py` 断言状态文件不含启动查询串或秘密、撤销后三类凭据均 401、WebSocket 被关闭、桌面令牌重复调用返回同一值。
- [x] 3.3 启动链接与二维码：追加 `token` 查询参数、终端二维码渲染、`--qr`/`--json` 与 `--raw` 冲突。验证：本机实测 `token create "手机" --qr` 输出二维码渲染结果（ANSI 块），同一链接由 `--json` 实测返回；冲突规则由 `cli/src/main.rs` 的 clap 声明保证。
- [x] 3.4 浏览器会话：30 天 HttpOnly/SameSite=Strict cookie、HTTPS 带 `Secure`、Bearer、`/connect` 404、仅 WebSocket 升级、隐藏上游 `Set-Cookie`、`no-store`/`no-referrer`。验证：`real_dsh.py` 断言 303、`Set-Cookie` 属性、200/401/403/404 与 WebSocket 101；`cli/src/proxy.rs`。

## 4. 网络接入

- [x] 4.1 `gateway address` 与反向代理：运行时即时生效、持久化、`--clear`、具体 origin 校验、反向代理保留 Host/Origin 与 WebSocket。验证：`real_dsh.py::check_reverse_proxy` 输出 `Listener opt-in and opt-out took effect after restart and kept reverse-proxy login`，并覆盖 HTTP/HTTPS 外部地址、`--clear` 与重启恢复。
- [x] 4.2 Tailscale 封装：`status|up|url|serve|unserve`、DNSName 推导、Funnel 拒绝、非回环且非通配网关拒绝、未广告 URL 拒绝、幂等与占用根路径拒绝。验证：`cli/src/network.rs`；单测 `network::tests::tailscale_proxy_uses_same_family_loopback_for_wildcard`；本机未安装 `tailscale`，实机发布映射未验证。
- [x] 4.3 WireGuard / 系统 VPN 封装：`vpn status|up|down`、`.conf` 规范化与扩展名校验、调用 `wg show` / `wg-quick`。验证：`cli/src/network.rs`；本机没有 `wg` / `wg-quick`，实机隧道建立未验证。
- [x] 4.4 直接 HTTPS：PEM 证书与私钥加载、要求 HTTPS 外部地址、TLS 终止与 `Secure` cookie。验证：`real_dsh.py` 自签证书段通过并断言 `; Secure`；`cli/src/proxy.rs` 的 `tls_acceptor`。

## 5. 自检查与自更新

- [x] 5.1 版本探测：网页跳转优先、REST API 兜底、`GH_TOKEN` / `GITHUB_TOKEN`、tag 解析、JSON 契约与错误分类。验证：单测 `release_tag_is_read_from_the_web_redirect`、`api_is_a_fallback_for_the_web_redirect`、`api_token_is_sent_only_when_configured`、`release_api_errors_are_readable`、`web_redirect_location_must_be_a_release_tag_page`。
- [x] 5.2 资产选择与校验：平台包名推导、`.sha256` 文件名匹配、下载大小上限、摘要不符保留原文件。验证：单测 `package_names_match_release_convention`、`checksum_file_requires_matching_name`、`checksum_mismatch_keeps_the_current_binary`、`unsupported_platform_is_reported`。
- [x] 5.3 原子替换与 `.app` 保护：同目录临时文件、保留权限、`.app` 拒绝、非普通文件拒绝、`updated` 字段。验证：单测 `update_replaces_binary_and_preserves_mode`（0751 权限保留）、`rejects_targets_inside_an_app_bundle`、`update_json_reports_the_status_and_flag`。
- [x] 5.4 解包安全：只提取 basename 为 `dshctl` 的普通文件、支持 GNU 长文件名与 pax 路径、tar 头校验、多二进制与缺失拒绝。验证：单测 `package_extraction_ignores_other_entries`、`package_extraction_accepts_nested_binary`、`package_extraction_requires_the_binary`、`package_extraction_honours_gnu_long_names`。

## 6. 发布与本机 DSH

- [x] 6.1 `dsh version` / `versions` / `install`：默认 `dsh` 限制、停止服务才能安装、npm 全局安装后复核版本。验证：`cli/src/main.rs` 与 `service::version`；本机实测 `dshctl dsh version` 输出 `0.2.3-alpha.3`、退出码 0；`docs/RELEASING.md` 记录真实 DSH 集成测试命令。
- [x] 6.2 CLI 发布工作流：macOS Universal（lipo）、Linux x86_64/aarch64、`tar.gz` 与 `.sha256`，包名与自更新推导一致。验证：`.github/workflows/cli-package.yml`；`docs/RELEASING.md` 的 CLI 检查项；提交 `d663b94`（增加独立 dshctl 发布包）。
- [x] 6.3 文档：`cli/README.md` 记录命令、端口映射与反向代理、Tailscale、WireGuard、检查更新与 DSH 版本管理；根 README 的组件表、安装包表与 CLI 快速开始引用 CLI。验证：`cli/README.md`、`README.md` 相关章节；提交 `8287a90`（补充自更新用法与 CLI 打包说明）。

## 7. 验证与收尾

- [x] 7.1 单元测试：执行 `cargo test --locked --manifest-path cli/Cargo.toml`，结果 `23 passed; 0 failed`。
- [x] 7.2 真实 DSH 集成：执行 `python3 cli/tests/real_dsh.py`，四条输出全部通过：重启稳定登录、桌面端令牌、WebSocket 与撤销；监听切换后 TLS 登录保持；通配 HTTP 广告 2 个局域网地址并执行精确 origin；反向代理 opt-in/opt-out 后登录保持。
- [x] 7.3 手工抽查：`token create --qr`、`token create --raw`、`token list`、`token revoke`、`gateway listen all|local`、`dsh version`、错误退出码 1/2；实测状态目录 0700 与 `tokens.json` 0600。
- [x] 7.4 OpenSpec 校验：`openspec validate add-cli-gateway` 通过（本机 openspec 1.2.0；该版本没有 `--change` 选项，使用位置参数调用）。

## Workflow follow-up

- 归档前由 reviewer 复核本变更，并在确认 `cli-gateway` 能力应进入主规格后执行 `openspec archive add-cli-gateway`，同步到 `openspec/specs/`。
- 后续候选（不在本变更范围）：Windows 发行包、Tailscale/WireGuard 实机回归清单、`self update` 对真实 Release 的端到端演练。
