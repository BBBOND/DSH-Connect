# Tasks

## 1. 运行时选择与版本管理

- [ ] 1.1 核对官方 DSH 包再分发条件、Node/npm 版本、amd64/arm64 依赖和 DSH_HOME、工作区、凭据读写约定。记录每个目标的真实 `dsh --version` 与 DSH Web 引导结果，无法验证的目标留在待支持状态。
  - 已完成部分：npm 元数据显示 `@deepseek-ai/dsh@0.3.0-rc.4` 为 MIT、Node engines `^24.22.3 || >=26.13.1`，`docker/package-lock.json` 锁定 738 个传递依赖与 integrity。本机无 Docker/目标 Linux 架构环境，未记录各目标真实 `dsh --version` 与 DSH Web 启动，保留未勾。
- [x] 1.2 在 CLI 的镜像管理模式固定运行时、屏蔽卷内宿主二进制路径，拒绝本地 `self update`、`dsh install/update` 和 worker 写入。用隔离状态验证在联网/写盘前拒绝、显式版本查看和原生更新回归通过。
  - 完成：`container` 编译 feature（debug/测试构建支持隔离测试根，发行镜像 release 始终固定 `/opt/dsh`）固定 `/opt/dsh/bin/dsh`、忽略 `runtime.json` 与宿主导入的 `gateway-address.json`、拒绝 `self update`/`dsh install|update|update-worker`/`start`/`stop`/`gateway address`；`cli/tests/container_mode.rs` 进程级验证拒绝发生在建状态目录与调用 npm 前、忽略旧运行时与旧地址、原生 `cargo test` 与 `cargo test --features container` 全部通过；CI 增加 container feature 测试与 release 构建步骤。
- [x] 1.3 接入容器远程更新能力及关闭后台 npm 探测。以旧任务状态、有效及无效 Bearer、Host/Origin fixture 验证 GET 的 v1 契约、POST 拒绝、不启 worker，及普通代理仍可访问。
  - 完成：镜像模式 `UpdateContext`/`view` 固定 `supported:false`、`updateAvailable:false`、`job:null` 与镜像提示，POST 返回 400 `unsupported`，禁用启动/周期 npm 检查与状态写入、不启动 watchdog；`container_mode.rs` 覆盖旧任务/状态保留、有效与缺失 Bearer、错误 Host、POST 拒绝、普通代理登录与首页、npm 未被调用。

## 2. Docker 构建、Compose 和持久化

- [ ] 2.1 实现 Dockerfile 与精确构建上下文，固定基础镜像、Rust 锁文件及 npm 依赖。验收两架构构建、CLI/DSH 版本、非 root UID、无运行时 npm 安装及镜像层/构建日志无秘密，记录版本与上游许可。
  - `Dockerfile`、`.dockerignore`、`docker/package.json`+lock 已实现（固定 Rust/Node 镜像摘要与 DSH 版本，`npm ci` 校验 integrity；`allowScripts` 显式批准 dsh-subprocess-local/koffi/node-pty/protobufjs 四个精确版本；构建期核对 DSH_VERSION 与 package.json 一致、`dsh --version`、koffi 可加载、node-pty 可建 PTY（Linux 不检查 spawn-helper）；UID 10001、`--features container`；声明文件随镜像复制）。本机 npm 11 已验证同版本依赖可安装及断言命令，但无 Docker，两架构实际构建与镜像层验收未执行，保留未勾。
- [ ] 2.2 实现 Compose 前台启动、init、私有默认端口和对外 URL 配置。用 `docker compose config` 和 `docker compose ps` 核对默认只发布回环，验证改宿主端口、显式 TLS 代理、配对二维码及 WebSocket。记录旧 Docker Engine 的网络限制和替代配置。
  - `compose.yaml` 与 HTTPS/工作区示例、旧 Engine 限制说明已实现；容器内禁用网卡自动广告、显式要求 `DSHCTL_PUBLIC_URL` 且忽略旧 `gateway-address.json`（集成测试验证只广告显式地址）；HTTPS 示例用 `!override` 替换 ports、改用 `DSH_HTTPS_PORT`，文档反代示例用 `!override []`，避免追加发布 8048 与变量冲突。本机无 Docker，`docker compose config/ps` 与真实端口/代理/WebSocket 验收未执行，保留未勾。
- [ ] 2.3 实现网关和 DSH 独立命名卷、独立工作区路径及可选 bind mount、文件型秘密注入。用新卷和已有卷实测权限、UID 不符、重复实例，以及容器重建后令牌签发与撤销、登录及工作区数据保留。文档记录备份范围及访问控制。
  - 三个命名卷/`DSH_HOME`/工作区路径、入口权限校验、bind 与 Compose secrets 示例、备份/权限说明已实现；真实卷初始化、权限错误与重建保留数据的容器实测未执行，保留未勾。

## 3. 健康、诊断和升级

- [ ] 3.1 实现有时间界限的同容器健康探针和脱敏日志。分别用启动未完成、上游异常、伪健康响应、正常运行及 `docker compose stop` 测试状态转变、退出和再次启动。
  - `dshctl health` 已实现（控制读取 1 秒完成，探针在独立任务运行：内部 8 秒/客户端 10 秒/Compose 12 秒；作为普通客户端连接真实监听器验证挑战与已鉴权上游首页，不阻塞也不竞争 accept 循环）；进程级测试覆盖正常运行、停止后失败以及 1.5 秒延迟上游期间 health 成功且并发请求即时响应，日志不输出令牌/会话。启动未完成/伪健康与 `docker compose stop` 的容器实测未执行，保留未勾。
- [ ] 3.2 编写固定 tag/digest、停机冷备、镜像替换和旧宿主迁移的操作说明。用一次含不兼容宿主绝对路径的迁移验证保留配对关系。用一次故意失败的候选升级验证旧镜像及备份成对恢复。
  - `docs/docker.md` 已记录固定镜像版本、冷备/恢复、镜像替换、旧宿主迁移与 `runtime.json`/gateway-address/绝对路径处理、DSH_VERSION 与 package-lock 同步、声明清单；真实迁移与故意失败升级恢复演练需 Docker 环境，未执行，保留未勾。
- [ ] 3.3 用真实 DSH 在 Linux 上完成 amd64 和 arm64 的 Compose 端到端，在 Docker Desktop 至少验证宿主访问和工作区路径。覆盖令牌登录、WebSocket、文件访问、撤销与重建，并核对不暴露控制 socket、DSH 上游入口和宿主秘密。
  - 本机无 Docker 守护进程，未执行真实 DSH 的 amd64/arm64 Compose 端到端与 Docker Desktop 验证，保留未勾。
