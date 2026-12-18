# Spec Delta

## MODIFIED Requirements

### Requirement: 网关周期检查 DSH 更新并按渠道缓存

非镜像管理模式下，`dshctl` 网关 SHALL 在启动完成后立即检查一次 `@deepseek-ai/dsh` 已发布版本，并在此后每隔 30 分钟检查一次。检查 MUST 在后台进行，MUST NOT 阻塞网关代理或 HTTP 响应。网关 MUST 按当前渠道计算与桌面端一致的最新版本：无 prerelease 为 Stable，`rc`、`beta`、`alpha` 前缀分别为对应渠道，其余为 Other。`latest` 取渠道内 semver 最大的已发布版本，仅当严格高于当前版本且支持托管更新时 `updateAvailable` 为 `true`。镜像管理模式 MUST NOT 自动执行启动与周期 npm 检查。

#### Scenario: 启动后检查到更新
- **WHEN** 支持托管更新的网关启动完成，当前运行 DSH 为 `0.3.0-rc.3`，npm 的 RC 渠道最高版本为 `0.3.0-rc.4`
- **THEN** `update-status.json` 的 `channel` 为 `rc`、`latest` 为 `0.3.0-rc.4`、`updateAvailable` 为 `true`，并记录成功检查时间

#### Scenario: 切换渠道判断
- **WHEN** 支持托管更新的网关运行 `0.3.0-rc.3`，npm 上存在更高的 Stable 版本但没有更高的 RC 版本
- **THEN** `latest` 仍是当前 RC 渠道的最高版本，`updateAvailable` 不因 Stable 版本变为 `true`

#### Scenario: 已是最新或本地版本更高
- **WHEN** 支持托管更新的网关当前版本等于或高于当前渠道最高已发布版本
- **THEN** `updateAvailable` 为 `false`，`latest` 仍为可解析的当前渠道最高版本或 `null`

#### Scenario: 容器版本由镜像管理
- **WHEN** 发行镜像启动网关
- **THEN** 镜像内网关不自动查询 npm，也不发布可用更新状态

### Requirement: 远程更新请求由服务端决定目标并拒绝并发

支持托管更新时，合法 POST SHALL 由服务端决定目标为当前渠道最新版本。客户端 MUST NOT 能指定任意版本、回退或降级。若无可用更新，返回 `200`、`accepted:false`、`reason:"up_to_date"`。尚有任务或 `dsh-install.lock` 被占用时 MUST 返回 `409`，附当前任务或错误摘要，不启动第二个 worker。否则 MUST 原子写入 `<state>/update-job.json`（`queued`），启动独立 worker 并立即返回 `202` 与任务对象。镜像管理模式下经鉴权的 POST MUST 返回 `400` 与 `reason:"unsupported"`，且不创建任务。

#### Scenario: 接受更新请求
- **WHEN** 支持托管更新的网关中 GET 显示 `updateAvailable=true`、没有进行中的任务，合法 POST 到达
- **THEN** 网关写入 `queued` 任务并启动独立 worker，立即返回 202 与任务 id

#### Scenario: 并发更新被拒绝
- **WHEN** 已有一个非终态远程任务或 `dsh-install.lock` 被占用时再次 POST
- **THEN** 返回 409，原任务不受影响，不启动第二个 worker

#### Scenario: 已无可用更新
- **WHEN** 支持托管更新的网关中 `updateAvailable=false` 时收到合法 POST
- **THEN** 返回 200 `accepted:false` 与 `reason:"up_to_date"`，不写入新任务、不重启网关

#### Scenario: 容器远程更新不可用
- **WHEN** 具有有效 Bearer 令牌的客户端调用镜像网关的更新接口，即使状态卷中还留有旧任务
- **THEN** GET 返回协议 v1 的 `supported:false`、`updateAvailable:false`、`job:null` 和镜像升级提示；POST 拒绝请求，未授权请求继续经过 Host/Origin 与 Bearer 校验
