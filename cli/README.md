# DSH CLI

dshctl 在 Linux 和 macOS 上启动本机的 DeepSeek Harness Web，并为设备管理独立令牌。需要可在 PATH 找到的 dsh 和 Node.js，也可用 DSHCTL_DSH_BIN 指定 dsh 路径。

```sh
cargo install --locked --path cli
dshctl start
dshctl status
dshctl token create "本机浏览器"
dshctl token list
dshctl token revoke TOKEN_ID
dshctl stop
```

用浏览器打开签发的启动链接。脚本可用 `dshctl token create "脚本" --raw` 签发 Bearer 令牌。每个令牌拥有本机 DSH 工作区的权限，适合发给你信任的设备。撤销会使该令牌签发的浏览器会话和 WebSocket 失效。

后台服务默认仅监听 `127.0.0.1:8048`。`dshctl serve` 在前台运行同一个网关。DSH 使用原有的 `DSH_HOME`，从本机临时端口启动。网关重新取得 DSH 的上游会话，并用自己的设备令牌和会话 cookie 对客户端鉴权。使用原网关地址时，设备令牌和未过期、未撤销的网关会话可跨重启使用。

网关配置、会话签名密钥和令牌摘要保存在 `~/.dshctl`，可用 `DSHCTL_STATE_DIR` 更换。`dshctl token desktop` 返回桌面端复用的工作区链接。撤销该令牌后，下次打开工作区会签发新链接。手机和其他设备仍通过 `dshctl token create` 签发独立的令牌。

成功启动后，网关记住所用的监听地址、访问地址和证书路径。无参数启动会复用这些设置，监听端口 `0` 的临时启动不会保存。传入任何网络启动参数时，请一并提供这次启动需要的完整配置。要恢复默认的本机监听，可在停止后执行 `dshctl start --listen 127.0.0.1:8048`。

## 端口映射与反向代理

让其他设备或同网段的反向代理直接连接网关时，指定本机网卡地址或 `0.0.0.0`。HTTP 网关监听 `0.0.0.0` 时会报告本机网卡的 IPv4 地址，可用来生成局域网配对链接。外部访问地址可用 HTTP 或 HTTPS，由实际接入方式决定。HTTPS 可以在外部代理终止，也可以由网关配置证书提供。

```sh
dshctl start --listen 0.0.0.0:8048
dshctl gateway address https://dsh.example.com:8443/
dshctl status --json
```

`dshctl gateway listen` 查询下次启动的监听地址。`dshctl gateway listen all` 保存全 IPv4 网卡监听，`dshctl gateway listen local` 保存本机回环监听，两者均保留端口及其余网关设置。下次启动会读取设置，显式的 CLI 参数和环境变量仍可覆盖它。

将路由器端口映射或反向代理的上游指向网关监听端口。反向代理需要保留客户端使用的 Host（含非默认端口）及 Origin，并转发 WebSocket 升级。修改监听地址时先停止网关，再带 `--listen` 启动。外部地址可在运行时通过桌面端编辑，或用 `dshctl gateway address --clear` 删除这一条手动地址。DNS、端口映射和反向代理配置由各自的设备管理。

## Tailscale

安装官方 Tailscale 客户端，使 `tailscale` 在 PATH 上。在 tailnet 中启用 MagicDNS 和 HTTPS。如果本机已有服务占用对应的 Tailnet HTTPS 根路径，选一个空闲端口。

```sh
dshctl tailscale up
dshctl tailscale status
DSH_TAILNET_URL=$(dshctl tailscale url --port 8443)
dshctl start --public-url "$DSH_TAILNET_URL"
dshctl tailscale serve --port 8443
dshctl token create "手机" --url "$DSH_TAILNET_URL" --qr
```

手机连入同一个 tailnet 后，在 DSH Connect 的添加连接页面点「扫码」，确认地址和网络方式后保存。用 `dshctl tailscale unserve --port 8443` 删除这一条发布映射，之后可停止网关。

## WireGuard VPN

安装 WireGuard 工具，使用可信的 WireGuard 配置。按系统设置使用有权限的用户执行 `dshctl vpn up /path/to/office.conf`，然后用 `dshctl vpn status` 检查接口和握手。用 `dshctl vpn down /path/to/office.conf` 断开。

网关可以直接绑定服务端的 VPN 地址。下面是网关直接提供 HTTPS 时的配置，证书应由客户端信任。

```sh
dshctl start --listen 10.0.0.2:8443 \
  --public-url https://dsh.vpn.example:8443 \
  --tls-cert /path/to/fullchain.pem --tls-key /path/to/privkey.pem
dshctl token create "手机" --url https://dsh.vpn.example:8443 --qr
```

扫码内容是一个可撤销的设备启动链接，可重复用于该设备重新登录。终端二维码和原链接都包含访问凭据。

## 检查与更新

```sh
dshctl self check
dshctl self check --json
dshctl self update --check
dshctl self update
```

`self check` 报告当前版本与本仓库 GitHub Release 上的最新版本；`--json` 输出 `{"current","latest","available","release_url","assets"}`，桌面端的「关于 DSH Connect」就是用这条命令取数。

`self update` 会下载当前平台对应的 `-cli-<平台>.tar.gz`，校验同目录 `.sha256` 后用「同目录临时文件 + 原子 rename」替换自身并沿用原权限；校验失败时原文件保持不变。位于 `.app` 包内的 `dshctl` 会被拒绝替换，请改用 DMG 更新。

版本探测优先读取 `releases/latest` 的网页跳转，不需要鉴权也不占 GitHub API 配额；失败时才回退 REST API，若环境里有 `GH_TOKEN`/`GITHUB_TOKEN` 会自动带上以提高配额。

## DSH 版本

```sh
dshctl dsh version
dshctl dsh versions
dshctl dsh update 0.3.0-rc.3     # 指定版本
dshctl dsh update                # npm 上的最新版本
dshctl stop
dshctl dsh install 0.2.3-alpha.2 # 只安装并选中，要求服务已停止
dshctl start
```

`dsh update` 先在旧服务继续运行时把目标版本装进 `~/.dshctl/runtimes/<版本>/`（`npm install --prefix`，不碰旧的全局 `dsh`），校验 `dsh --version` 后再停止网关、选中新运行时并重新启动；安装耗时在服务在线期间完成，切换只有一次重启（通常几秒）。新版本启动失败会自动切回原版本并重启。服务未运行时只安装并选中，不启动。`--json` 输出 `{"updated","previous","version","restarted"}`；目标已是当前版本时不重启。

`dsh install <version>` 仍要求服务已停止；它把版本装进同一个运行时目录并设为选中版本，不再改写全局 npm 前缀。未用 `dshctl dsh install/update` 安装过版本时仍使用 `PATH` 上的 `dsh`；`--dsh-bin` / `DSHCTL_DSH_BIN` 显式指定的路径优先。

安装、升级和回退都使用 npm 上的官方 `@deepseek-ai/dsh`。网关接受当前 DSH 浏览器入口协议，使用临时目录和真实 DSH 验证的命令如下。

```sh
cargo build --locked --manifest-path cli/Cargo.toml
python3 cli/tests/real_dsh.py
python3 cli/tests/update_runtime.py cli/target/debug/dshctl   # 假 npm/假 DSH：staging、切换、回滚
```
