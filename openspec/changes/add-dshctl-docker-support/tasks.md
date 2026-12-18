# Tasks

## 1. 运行时选择与版本管理

- [ ] 1.1 核对官方 DSH 包再分发条件、Node/npm 版本、amd64/arm64 依赖和 DSH_HOME、工作区、凭据读写约定。记录每个目标的真实 `dsh --version` 与 DSH Web 引导结果，无法验证的目标留在待支持状态。
- [ ] 1.2 在 CLI 的镜像管理模式固定运行时、屏蔽卷内宿主二进制路径，拒绝本地 `self update`、`dsh install/update` 和 worker 写入。用隔离状态验证在联网/写盘前拒绝、显式版本查看和原生更新回归通过。
- [ ] 1.3 接入容器远程更新能力及关闭后台 npm 探测。以旧任务状态、有效及无效 Bearer、Host/Origin fixture 验证 GET 的 v1 契约、POST 拒绝、不启 worker，及普通代理仍可访问。

## 2. Docker 构建、Compose 和持久化

- [ ] 2.1 实现 Dockerfile 与精确构建上下文，固定基础镜像、Rust 锁文件及 npm 依赖。验收两架构构建、CLI/DSH 版本、非 root UID、无运行时 npm 安装及镜像层/构建日志无秘密，记录版本与上游许可。
- [ ] 2.2 实现 Compose 前台启动、init、私有默认端口和对外 URL 配置。用 `docker compose config` 和 `docker compose ps` 核对默认只发布回环，验证改宿主端口、显式 TLS 代理、配对二维码及 WebSocket。记录旧 Docker Engine 的网络限制和替代配置。
- [ ] 2.3 实现网关和 DSH 独立命名卷、独立工作区路径及可选 bind mount、文件型秘密注入。用新卷和已有卷实测权限、UID 不符、重复实例，以及容器重建后令牌签发与撤销、登录及工作区数据保留。文档记录备份范围及访问控制。

## 3. 健康、诊断和升级

- [ ] 3.1 实现有时间界限的同容器健康探针和脱敏日志。分别用启动未完成、上游异常、伪健康响应、正常运行及 `docker compose stop` 测试状态转变、退出和再次启动。
- [ ] 3.2 编写固定 tag/digest、停机冷备、镜像替换和旧宿主迁移的操作说明。用一次含不兼容宿主绝对路径的迁移验证保留配对关系。用一次故意失败的候选升级验证旧镜像及备份成对恢复。
- [ ] 3.3 用真实 DSH 在 Linux 上完成 amd64 和 arm64 的 Compose 端到端，在 Docker Desktop 至少验证宿主访问和工作区路径。覆盖令牌登录、WebSocket、文件访问、撤销与重建，并核对不暴露控制 socket、DSH 上游入口和宿主秘密。
