# 使用 Docker / Compose 运行 DSH Connect 网关

仓库根目录提供 `Dockerfile`、`compose.yaml` 与 `.dockerignore`，`docker/` 下固定了 DSH Web 的 npm 锁文件和示例覆盖配置。镜像内包含固定版本的 `dshctl`（以 `--features container` 编译）、Node.js 与 `@deepseek-ai/dsh`，默认在前台运行 `dshctl serve`，由 Compose 管理启停。

> 当前验证状态：本仓库提交环境没有可用的 Docker 守护进程，尚未在本机实际执行 `docker build`、`docker compose config` 与真实 DSH 容器启动。CLI 的镜像管理模式（运行时固定、拒绝本地/远程更新、关闭后台 npm 检查、健康探针）已用隔离状态与假 DSH 做过进程级回归。发布前请按文末「发布前验收」在 Linux amd64 / arm64 与 Docker Desktop 上分别完成实测。

## 镜像内容与版本

- 构建工具链：`rust:1.90.0-bookworm`（固定摘要，`Dockerfile` 顶部）；使用 `cargo build --locked --release --features container`。
- 运行层：`node:24.22.3-bookworm-slim`（固定摘要），满足 `@deepseek-ai/dsh@0.3.0-rc.4` 的 `node ^24.22.3 || >=26.13.1` 要求。
- DSH：`@deepseek-ai/dsh@0.3.0-rc.4`（上游 npm 包许可证为 MIT），由 `docker/package.json` + `docker/package-lock.json` 锁定全部传递依赖与 integrity；构建时执行 `npm ci` 并校验 `dsh --version` 等于固定版本，运行时不会在线安装。
- 运行时布局：`dshctl` 在 `/usr/local/bin/dshctl`，DSH 固定在 `/opt/dsh/bin/dsh`（镜像管理模式下只允许该前缀的覆盖值）。非 root 运行用户 UID/GID 为 `10001`，HOME 为 `/home/dsh`。

## 快速开始

```sh
docker compose build
docker compose up -d
docker compose ps
docker compose exec gateway dshctl status
docker compose exec gateway dshctl token create "手机" --qr
docker compose exec gateway dshctl token list
docker compose exec gateway dshctl token revoke <TOKEN_ID>
```

- 默认只发布宿主回环：`127.0.0.1:8048 -> 容器 8048`；默认配对地址显式设为 `http://127.0.0.1:8048/`。
- 容器内网关监听 `0.0.0.0:8048`（桥接转发需要），同容器 DSH Web 只监听 `127.0.0.1` 的临时端口，不发布到宿主。控制套接字 `control.sock` 只在状态卷内（`/home/dsh/.dshctl`），不发布。
- 镜像管理模式停用容器网卡自动广告，`status` 中的地址只来自 `DSHCTL_PUBLIC_URL`。修改宿主端口时必须同步修改外部配对地址：

```sh
DSH_HOST_PORT=18048 DSH_PUBLIC_URL=http://127.0.0.1:18048/ docker compose up -d
```

- 其他设备访问请在宿主配置 VPN、反向代理或明确的防火墙规则，不要直接把端口发布到 `0.0.0.0`。移动端 HTTP 连接仍遵循客户端逐连接授权。

### 旧版 Docker Engine 的端口限制

Docker Engine 旧于 28.0.0 时，发布到回环的端口可能被同一二层网段的地址访问。受影响环境请升级 Engine，或在宿主防火墙限制 8048，或改用不发布端口、仅通过受控网络接入反代的方式。

## 反向代理与 TLS

网关保持现有的 Host、Origin、令牌与 WebSocket 校验，反代必须保留客户端实际的 Host（含非默认端口）与 Origin 并转发 WebSocket upgrade。

方式一：反代终止 TLS，网关放在受控 Compose 网络，不发布宿主端口：

```yaml
# compose.proxy.yaml（示意）
services:
  gateway:
    ports: []
    environment:
      DSHCTL_PUBLIC_URL: https://dsh.example.com/
networks: {}
```

由管理员的反向代理把 `https://dsh.example.com` 转到同一网络内的 `gateway:8048`，并将 `DSH_PUBLIC_URL` 设为该外部地址。

方式二：网关自身加载证书。使用 `docker/compose.https.example.yaml`，证书和私钥以 Compose secrets 文件形式只读挂入 `/run/secrets/`，不写在环境变量或镜像层里：

```sh
mkdir -p secrets
cp fullchain.pem privkey.pem secrets/
chmod 0600 secrets/privkey.pem
DSH_PUBLIC_URL=https://dsh.example.com:8443/ \
  docker compose -f compose.yaml -f docker/compose.https.example.yaml up -d
```

私钥与 DSH 凭据同样属于秘密；不要把 `.env`、证书私钥或实际令牌提交到仓库。DSH 自身凭据可通过管理员只读挂载放入 `DSH_HOME` 卷或 Compose secrets 文件，并在启动前确认上游 DSH 实际读取的路径与权限。

## 持久化数据与权限

| 数据 | 容器路径 | 默认卷 |
| --- | --- | --- |
| 网关状态（配置、令牌摘要、会话/桌面密钥、控制套接字） | `/home/dsh/.dshctl` | 命名卷 `dshctl-state` |
| DSH 用户数据（`DSH_HOME`） | `/home/dsh/.dsh` | 命名卷 `dsh-home` |
| 项目文件 / DSH 起始目录 | `/workspace` | 命名卷 `workspace` |

- 状态目录必须由运行 UID（10001）独占且模式 `0700`，私有文件沿用 `0600`；入口脚本和 `dshctl` 都会校验并拒绝过宽或归属错误的目录，不会自动 `chmod`/`chown`。
- 使用宿主目录作为工作区（仅挂入管理员选定的目录，绝不能挂载整个宿主 home）：

```sh
mkdir -p /srv/dsh-workspace && chown 10001:10001 /srv/dsh-workspace && chmod 0700 /srv/dsh-workspace
DSH_WORKSPACE_DIR=/srv/dsh-workspace \
  docker compose -f compose.yaml -f docker/compose.workspace-bind.example.yaml up -d
```

- rootless Docker 或用户命名空间映射下，宿主侧 UID 可能不是 10001；请按实际映射调整宿主目录归属，不要放宽 `0700`。
- 每份状态卷只能运行一个网关实例；不要把同一状态目录同时交给宿主 CLI 和容器。
- 备份请在 `docker compose stop gateway` 后冷备份三个卷，保留文件所有权和权限；`control.sock`、`*.lock` 等临时对象无需恢复。备份包含令牌摘要和密钥，按秘密管理。

```sh
docker compose stop gateway
docker run --rm -v dsh-connect_dshctl-state:/data:ro -v "$PWD/backup:/backup" \
  alpine tar -C /data -cf /backup/dshctl-state.tar .
# 对 dsh-connect_dsh-home、dsh-connect_workspace 同理；恢复时解包到对应卷并保持权限
docker compose start gateway
```

## 镜像管理模式边界

发行镜像在编译期启用 `container` feature，直接执行容器内 `dshctl` 也生效：

- 只使用镜像固定的 `/opt/dsh/bin/dsh`；`--dsh-bin` / `DSHCTL_DSH_BIN` 仅允许指向 `/opt/dsh` 下的路径；状态卷里旧宿主遗留的 `runtime.json` 被忽略并打印诊断，不执行其中路径。
- `dshctl self update` 在联网/写盘前拒绝并提示替换镜像；`dshctl self check` 仍可手动检查 CLI 版本。
- `dshctl dsh install`、`dshctl dsh update` 与内部更新 worker 拒绝修改运行时；`dshctl dsh version`、令牌管理与 `dshctl status` 可用。
- `dshctl start` / `dshctl stop` 被拒绝，网关启停由 Compose 生命周期管理。
- 网关不启动启动时/周期 npm 检查，不写 `update-status.json`；远程更新接口 `GET /__dshctl/v1/dsh/update` 对已鉴权请求返回协议 v1 的 `supported:false`、`updateAvailable:false`、`job:null` 与镜像升级提示，`POST` 返回 `400 {"accepted":false,"reason":"unsupported"}`，即使状态卷中残留旧任务也不执行。Host/Origin 与 Bearer 校验保持不变。
- 原生安装继续使用原有更新方式；桌面/移动端可根据远程更新能力判定切换到手工提示。

## 健康检查与日志

- `dshctl health` 是无外部令牌的同容器探针：通过本地控制套接字请求网关在有时间上限内验证真实监听器的挑战响应，并用已建立的会话确认上游 DSH 首页；启动未完成、DSH 退出或上游不可达时返回非零。普通 401 或控制命令单独响应都不算就绪。
- Compose 和镜像 `HEALTHCHECK` 使用该命令，`start_period` 30 秒、`timeout` 12 秒。健康失败用于诊断，容器退出由 `restart: unless-stopped` 接管；健康状态本身不触发重启。
- 日志走 stdout/stderr；`dshctl` 不打印启动令牌、会话 Cookie、工作区内容或带签名查询串的资产 URL，DSH 子进程输出只用于解析启动地址，不会转发到网关日志。不要把令牌写入 Compose 环境文件。

## 升级、回退与宿主迁移

镜像管理模式通过替换镜像升级 CLI 与 DSH：

1. 记录当前镜像版本/摘要与 DSH 版本：`docker compose exec gateway dshctl --version`、`dshctl dsh version`。
2. 停止服务并冷备份状态、DSH 与工作区卷（见上）。
3. 更新 `compose.yaml` 中的镜像 tag 或摘要（或 `DSH_VERSION` 构建参数）并重建服务：`docker compose pull && docker compose up -d --force-recreate` 或 `docker compose build --no-cache && docker compose up -d`。
4. 验收：`docker compose ps` 为 healthy、`dshctl status --json` 正常、真实配对新设备/原设备可登录并访问 WebSocket、已撤销令牌仍被拒绝、工作区文件可读写。

**升级失败回退**：停止失败部署，切回上一版镜像（与升级前相同的 tag/摘要），必要时恢复对应的冷备份卷（不要让两个镜像同时写同一状态卷），再按相同入口与配对状态验收。

**从宿主迁移**：先停止宿主服务并冷备份 `~/.dshctl`、`DSH_HOME` 与工作区；把必要状态复制到容器卷并设 `DSHCTL_STATE_DIR=/home/dsh/.dshctl`（UID 10001，0700）。宿主状态里可能残留：

- `runtime.json`：容器忽略并提示，无需迁移宿主绝对路径。
- `gateway.json` / `gateway-address.json`：若含宿主监听地址、证书绝对路径或不可达地址，请用 `DSHCTL_LISTEN` / `DSH_PUBLIC_URL` 显式覆盖，或删除不兼容配置后重新配置。证书/私钥在容器内路径要与 secrets 挂载一致。
- 令牌摘要、会话密钥、撤销记录随状态卷保留，保留原对外地址即可继续使用已签发的连接；外部 URL 改变后已有 Cookie 与链接的适用范围会变化（会话标签绑定 Origin）。
- 原宿主目录保留为迁移备份，确认通过后再清理。

## 发布前验收

每个目标架构（Linux amd64、arm64）构建后分别验证，任一架构依赖或真实运行失败则只在发布说明列出验证通过的目标：

```sh
docker build --platform linux/amd64 -t dsh-connect-gateway:verify-amd64 .
docker build --platform linux/arm64 -t dsh-connect-gateway:verify-arm64 .
docker run --rm dsh-connect-gateway:verify-amd64 dshctl --version
docker run --rm dsh-connect-gateway:verify-amd64 dsh version
docker compose config
docker compose up -d
docker compose ps
docker compose exec gateway dshctl health
```

再覆盖：宿主访问与配对二维码、HTTP/WebSocket 登录、未声明 Host/跨源/未授权/已撤销令牌拒绝、工作区文件访问、令牌跨重建保留与撤销、非 root UID 与只读根文件系统、卷权限错误启动失败、重复实例拒绝、停止后再次启动、不暴露控制套接字/DSH 上游端口/宿主秘密。Docker Desktop 上至少验证宿主访问和工作区路径映射。

## 上游许可与再分发

`@deepseek-ai/dsh` 在 npm 上的 `license` 字段为 MIT；其传递依赖及第三方声明请在发布镜像前核对，并随镜像保留 `LICENSE` 与 `THIRD_PARTY_NOTICES.md`（镜像内位于 `/usr/share/doc/dsh-connect/`）。Node.js 使用官方镜像（其许可证见 Node.js 发行版）。