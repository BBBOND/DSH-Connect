# Proposal

## Why

当前 `dshctl` 要求在宿主安装匹配的 Linux/macOS 二进制、Node.js 和 DSH 运行时。为家用服务器和测试环境提供固定版本镜像，可以通过 Compose 启停、保存工作区和配对状态，并用替换镜像明确管理升级。

## What Changes

- 提供多阶段 Dockerfile 和 Compose 配置。默认服务以非 root 用户在前台运行 `dshctl serve`，同容器启动仅监听回环的 DSH Web。通过 `docker compose exec` 使用 CLI、查看状态和管理令牌。
- 默认把网关端口发布到宿主回环。外部访问显式配置可达 URL、端口和 TLS 终止，保持现有 Host、Origin、令牌与 WebSocket 边界。
- 为网关状态、DSH 用户数据和工作区提供独立持久化位置，支持受控备份恢复与镜像替换。提供就绪探针和脱敏日志。
- 容器内通过镜像更新 CLI 和 DSH。镜像管理模式拒绝改变容器内的应用或运行时版本，远程 DSH 更新显示不支持。原生安装继续使用现有的更新方式。
- 镜像不承担宿主 VPN 配置，也不接入外部运行的 DSH Web。接入外部 DSH 需要另行设计启动凭据、生命周期与信任边界。

## Capabilities

### New Capabilities

- `container-deployment` 定义 Docker 构建、Compose 网络、持久化、容器健康和镜像生命周期。

### Modified Capabilities

- `cli-gateway` 在容器镜像管理模式下收敛本地自更新和运行时安装入口。
- `remote-dsh-update` 定义镜像管理模式的能力响应与后台更新检查行为。

## Impact

- 拟新增 `Dockerfile`、`.dockerignore`、`compose.yaml` 及容器使用文档。构建与发布矩阵增加 Linux amd64、arm64 镜像。
- CLI 涉及 `main.rs`、`service.rs`、`proxy.rs`、`selfupdate.rs`、`update.rs` 和状态初始化。移动及桌面客户端可沿用远程更新能力判定。
- 验收包括真实 DSH 启动、健康与鉴权、状态和令牌跨重建、升级回退、权限与两种 CPU 架构。
