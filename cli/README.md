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

## 容器镜像（Docker / Compose）

仓库根目录提供 `Dockerfile` 与 `compose.yaml`，以非 root 用户在前台运行 `dshctl serve`，固定镜像内 CLI、Node.js 与 `@deepseek-ai/dsh` 版本，并在 `127.0.0.1:8048` 发布网关：

```sh
docker compose build
docker compose up -d
docker compose exec gateway dshctl status
docker compose exec gateway dshctl token create "手机" --qr
docker compose exec gateway dshctl health
```

镜像内 CLI 以 `container` feature 编译：只使用镜像固定运行时 `/opt/dsh/bin/dsh`（忽略状态卷遗留的 `runtime.json` 与 `gateway-address.json`），拒绝 `dsh install/update`、更新 worker、`self update`、`start/stop` 与 `gateway address`；对外地址只来自 `DSHCTL_PUBLIC_URL`/`--public-url`，`self check`、`dsh version`、令牌与状态命令可用。网关不启动周期 npm 检查，远程更新 GET 返回 `supported:false`、`updateAvailable:false`、`job:null` 与镜像升级提示，POST 返回 `400 unsupported`。`dshctl health` 是无外部令牌的本机就绪探针。完整部署、持久化、权限、TLS、备份与升级说明见 [Docker 文档](../docs/docker.md)。0.7.0 只调研并保留本地 Docker 部署说明，**不发布 GHCR 或其它镜像制品**；真实多架构 `docker build` 仍需 Docker 环境验证。

## 检查与更新

```sh
dshctl self check
dshctl self check --json
dshctl self update --check
dshctl self update
```

从 0.7.0 起，`self check` 通过 GitHub Releases API 逐页检查 `BBBOND/DSH-Connect`，只比较 `cli-vX.Y.Z` 稳定版，跳过草稿、预发布和其他组件，按语义化版本取最大值。仅当完整列表中没有 CLI 稳定版时，才依次尝试旧客户端迁移标签 `v0.7.0` 和 `v0.6.18`。

`--json` 成功时向 stdout 输出 `current`、`latest`、`available`、`release_url` 和 `assets`。版本号不带标签前缀，发布页与资产 URL 保留真实组件 tag，`assets` 列出该 CLI Release 实际提供的文件名。只有新版本严格高于本机版本时 `available` 才为 `true`。检查成功一律退出 0。查询失败、限流、分页不完整或没有可用稳定版时，向 stderr 输出含 `error` 的 JSON 并退出 1，请稍后重试。桌面端不再依赖 `dshctl self check` 发现更新，而是直接查询 `desktop-v` 组件 Release。

`--json` 成功时向 stdout 输出 `current`、`latest`、`available`、`release_url` 和 `assets`。版本号不带标签前缀，发布页保留原始标签，`assets` 只列出该 Release 实际提供的文件名。只有新版本严格高于本机版本时 `available` 才为 `true`。检查成功一律退出 0。查询失败、限流、分页不完整或没有可用稳定版时，向 stderr 输出含 `error` 的 JSON 并退出 1，请稍后重试。

每页最多 100 条，整次查询最多 20 页、30 秒。可选的 `GH_TOKEN` 或 `GITHUB_TOKEN` 仅用于固定仓库的 API 请求。检查按需执行，不缓存分页结果或 ETag，以免把不同时间的分页拼成一次完整检查。遇到限流时不自动连续重试，若提示等待秒数，请等到该时间后再检查。

`self update` 要求当前平台的 `DSH-Connect-<版本>-cli-<平台>.tar.gz` 和同名 `.sha256` 各有一份，且下载地址必须匹配该仓库、原始标签和文件名。下载只允许跳转到受信任的 GitHub 资产地址。校验通过后在同目录原子替换并沿用原权限，失败时保留原文件。位于 `.app` 包内的 `dshctl` 请随桌面端 DMG 更新。镜像内仍只支持 `self check`，升级需更换镜像。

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

`dsh update` 先在旧服务继续运行时把目标版本装进 `~/.dshctl/runtimes/<版本>/`（`npm install --prefix`，不碰旧的全局 `dsh`），校验 `dsh --version` 后由运行中的网关重启 DSH 子进程。监听端口、启动环境和网关地址保持不变。新版本启动失败会自动切回原版本并重启。服务未运行时只安装并选中，不启动。`--json` 输出 `{"updated","previous","version","restarted"}`；目标已是当前版本时不重启。

`dsh install <version>` 仍要求服务已停止；它把版本装进同一个运行时目录并设为选中版本，不再改写全局 npm 前缀。未用 `dshctl dsh install/update` 安装过版本时仍使用 `PATH` 上的 `dsh`；`--dsh-bin` / `DSHCTL_DSH_BIN` 显式指定的路径优先。

安装、升级和回退都使用 npm 上的官方 `@deepseek-ai/dsh`。网关接受当前 DSH 浏览器入口协议，使用临时目录和真实 DSH 验证的命令如下。

```sh
cargo build --locked --manifest-path cli/Cargo.toml
python3 cli/tests/real_dsh.py
python3 cli/tests/update_runtime.py cli/target/debug/dshctl   # 假 npm/假 DSH：staging、切换、回滚
python3 cli/tests/update_gateway.py cli/target/debug/dshctl   # 假 npm/假 DSH：远程更新接口、重启恢复
```

## 远程 DSH 更新

运行中的网关会在启动后立即、之后每 30 分钟在后台执行一次 `npm view @deepseek-ai/dsh versions --json`，不阻塞代理或 HTTP 响应。渠道与桌面端规则一致：无 prerelease 为 `stable`，`rc`/`beta`/`alpha` 前缀分别为同名渠道，其余为 `other`；`latest` 只取当前运行版本所属渠道中 semver 最大的已发布版本，仅当它严格高于当前版本时 `updateAvailable` 为 `true`。

最近一次成功检查缓存在 `~/.dshctl/update-status.json`（原子替换，权限 0600），字段为 `protocol`、`current`、`channel`、`latest`、`updateAvailable`、`checkedAt`（Unix 秒）。检查失败会保留上次成功结果；从未成功时 `latest` 为 `null`、`updateAvailable` 为 `false`、`checkedAt` 为 `null`。网关启动时会按实际运行版本校正 `current` 和 `updateAvailable`，因此完成切换或回滚后无需等待下一次 npm 查询。文件只含版本和状态，不含令牌、Cookie、地址或 URL。

网关在把请求转发给 DSH Web 之前处理同源控制接口：

- `GET /__dshctl/v1/dsh/update`：只读取本地状态和任务文件，不访问 npm、不启动更新。返回 `protocol`(1)、`supported`、`current`、`channel`、`latest`、`updateAvailable`、`checkedAt`、`job`（`null` 或任务对象）。以自定义 `--dsh-bin`/`DSHCTL_DSH_BIN` 启动、dshctl 无法管理运行时，`supported` 为 `false` 并附 `reason`，此时 `updateAvailable` 恒为 `false`。
- `POST /__dshctl/v1/dsh/update`：请求体为空或 `{}`，最多 16 KiB，总读取时限 5 秒，超时返回 HTTP 408 与 `body_timeout`。目标始终由服务端按当前渠道最新版本决定，客户端指定的版本参数会被忽略。已有未结束任务或 `dsh-install.lock` 被占用优先返回 `409 {"accepted":false,"job":...,"error":"..."}`；无可用更新返回 `200 {"accepted":false,"reason":"up_to_date","current":"...","latest":"..."}`；接受请求返回 `202 {"accepted":true,"job":{...}}`，不等待安装完成。

两个接口都只接受有效的 `Authorization: Bearer <dshctl 设备令牌>`。只有 `dshctl_session` Cookie、缺失/重复/非 Bearer/非法 Authorization、已撤销令牌均返回 401；请求仍先经过网关现有 Host/Origin 校验，不匹配返回 403。响应为 `application/json`，带 `Cache-Control: private, no-store` 与 `Referrer-Policy: no-referrer`。普通 DSH 页面仍保持原有的 Cookie/Bearer 双通道。

任务文件 `~/.dshctl/update-job.json` 同样原子写入且权限为 0600，字段为 `id`、`state`、`target`、`previous`、`updated`、`restarted`、`error`、`startedAt`、`finishedAt`；`state` 为 `queued`、`staging`、`switching`、`completed`、`failed` 之一。接受 POST 后，独立 worker 在安装锁内预装目标版本，安装超时为 15 分钟。常驻网关仅接受与当前实例、任务和目标版本相符的交接。它将实际运行路径、所选版本、监听地址、启动参数和目标写入私有的 `runtime-switch.json`，写入 `switching` 成功后才停止旧子进程。此后即使 worker 退出，网关仍会独立完成切换或回滚。网关核对实际启动版本，在原监听端口验证 HTTP 或 TLS 鉴权响应，并用已建立的会话检查 DSH 首页。失败时优先恢复原进程，即使保存旧版本选择失败也会尝试启动。旧版网关请手工停止并使用新版 CLI 重新启动。

远程和本地更新共用 `dsh-install.lock`，切换期间 `switch.lock` 阻止并发启停和看门狗误判。任务在交接前中断且超过 5 秒无人持锁，网关会标记失败并允许重试。worker 日志 `update-worker.log` 和切换记录仅限本机用户读取。若整个网关进程或主机意外退出，请核对切换记录和 `runtime.json`，手工启动并通过 `status --json` 核对实际版本和监听地址。
