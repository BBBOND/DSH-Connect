# remote-dsh-update Specification

## Purpose
让手机通过已配对的 `dshctl` 网关查看并触发桌面端 DSH 更新：网关按渠道周期检查版本、缓存状态并以仅 Bearer 令牌保护的控制接口接受更新任务，手机在首页展示可用更新、确认后发起并跨重启跟踪任务状态。
## Requirements
### Requirement: 网关周期检查 DSH 更新并按渠道缓存

`dshctl` 网关 SHALL 在启动完成后立即检查一次 `@deepseek-ai/dsh` 已发布版本，并在此后每隔 30 分钟检查一次。检查 MUST 在后台进行，MUST NOT 阻塞网关代理或 HTTP 响应。网关 MUST 以当前运行的 DSH 版本所属渠道，按与桌面端相同的规则计算该渠道最新版本：无 prerelease 为 Stable，`rc`、`beta`、`alpha` 前缀分别为对应渠道，其余为 Other；`latest` 取该渠道内 semver 最大的已发布版本。仅当 `latest` 严格高于当前版本时 `updateAvailable` SHALL 为 `true`，否则 MUST 为 `false`。

#### Scenario: 启动后检查到更新
- **WHEN** 网关启动完成，当前运行 DSH 为 `0.3.0-rc.3`，npm 的 RC 渠道最高版本为 `0.3.0-rc.4`
- **THEN** `update-status.json` 的 `channel` 为 `rc`、`latest` 为 `0.3.0-rc.4`、`updateAvailable` 为 `true`，并记录成功检查时间

#### Scenario: 切换渠道判断
- **WHEN** 当前版本为 `0.3.0-rc.3`，npm 上存在更高的 Stable 版本但没有更高的 RC 版本
- **THEN** `latest` 仍是当前 RC 渠道的最高版本，`updateAvailable` 不因 Stable 版本变为 `true`

#### Scenario: 已是最新或本地版本更高
- **WHEN** 当前版本等于或高于当前渠道最高已发布版本
- **THEN** `updateAvailable` 为 `false`，`latest` 仍为可解析的当前渠道最高版本或 `null`

### Requirement: 更新状态缓存原子写入且失败保留上次结果

网关 MUST 把检查结果原子写入状态目录下的 `update-status.json`，至少包含 `protocol`、`current`、`channel`、`latest`、`updateAvailable`、`checkedAt`，且 MUST NOT 包含设备令牌、Cookie 或连接地址。检查失败时 MUST 保留上一次成功结果；若从未成功，则 `latest` 为 `null` 且 `updateAvailable` 为 `false`。

#### Scenario: 检查失败保留上次结果
- **WHEN** 定时检查时 npm 查询失败，且此前存在成功的检查结果
- **THEN** `update-status.json` 的 `latest`、`updateAvailable` 和 `checkedAt` 保持上一次成功值，网关照常工作

#### Scenario: 从未成功检查
- **WHEN** 网关启动后首次检查失败且没有缓存
- **THEN** 状态中的 `latest` 为 `null`、`updateAvailable` 为 `false`，不提示更新

### Requirement: 受 Bearer 保护的远程更新状态接口

网关 SHALL 在转发 DSH Web 之前处理 `GET /__dshctl/v1/dsh/update` 与 `POST /__dshctl/v1/dsh/update`。两个接口 MUST 只接受有效的 `Authorization: Bearer <dshctl 设备令牌>`；只有 `dshctl_session` Cookie 而没有 Bearer 的请求 MUST 返回 401，Bearer 令牌已撤销或非法时也 MUST 返回 401。接口 MUST 先经过网关现有的 Host 与 Origin 校验规则；不匹配时 MUST 返回 403。带重复 Authorization 或非 Bearer scheme 的请求 MUST 视为未认证。

#### Scenario: 只有网页会话 Cookie
- **WHEN** 请求只携带有效的 `dshctl_session` Cookie 而没有 Authorization Bearer
- **THEN** 返回 401，不返回任务状态或触发更新

#### Scenario: 令牌已撤销
- **WHEN** 请求携带已被 `dshctl token revoke` 撤销的 Bearer 令牌
- **THEN** 返回 401

#### Scenario: Host 或 Origin 不匹配
- **WHEN** 请求的 Host 未命中网关广告地址，或 Origin 与对应 origin 不同
- **THEN** 返回 403

### Requirement: 远程更新状态接口只读返回缓存与任务状态

GET SHALL 只读取本地状态与任务文件，MUST NOT 触发 npm 查询、更新或阻塞等待 worker；成功时返回 `application/json` 与 `Cache-Control: private, no-store`、`Referrer-Policy: no-referrer`。响应 MUST 含 `protocol`（当前为 `1`）、`supported`、`current`、`channel`、`latest`、`updateAvailable`、`checkedAt` 与 `job`（`null` 或任务对象）。当当前启动方式无法由 dshctl 更新运行时，`supported` SHALL 为 `false` 并可带原因，`updateAvailable` MUST 为 `false`。响应 MUST NOT 包含设备令牌、Cookie、上游地址或连接 URL。

#### Scenario: 读取更新状态
- **WHEN** 手机以有效设备令牌请求 GET，网关缓存显示有更新
- **THEN** 返回 200 JSON，`protocol` 为 1、`supported` 为 `true`、`updateAvailable` 为 `true`，且响应带 `private, no-store`

#### Scenario: 未执行过检查
- **WHEN** 网关尚无任何成功检查且 GET 被合法鉴权
- **THEN** 返回 200 JSON，`latest` 为 `null`、`updateAvailable` 为 `false`，`checkedAt` 为 `null`

### Requirement: 远程更新请求由服务端决定目标并拒绝并发

合法 POST 请求 SHALL 由服务端决定目标版本为当前渠道最新版本；客户端 MUST NOT 能指定任意版本、回退或降级。若当前无可用更新，返回 `200` 与 `accepted:false`、`reason:"up_to_date"`，不启动 worker。若已有未结束任务或 `dsh-install.lock` 被占用，MUST 返回 `409` 与当前任务或错误摘要，不启动第二个 worker。否则网关 MUST 原子写入 `<state>/update-job.json`（`queued`）并启动脱离网关进程生命周期的 worker，然后立即返回 `202` 与任务对象；响应 MUST NOT 等待 npm 安装完成。

#### Scenario: 接受更新请求
- **WHEN** GET 显示 `updateAvailable=true` 且没有进行中的任务，合法 POST 到达
- **THEN** 网关写入 `queued` 任务并启动独立 worker，立即返回 202 与任务 id

#### Scenario: 并发更新被拒绝
- **WHEN** 已有一个非终态远程任务或 `dsh-install.lock` 被占用时再次 POST
- **THEN** 返回 409，原任务不受影响，不启动第二个 worker

#### Scenario: 已无可用更新
- **WHEN** `updateAvailable=false` 时收到合法 POST
- **THEN** 返回 200 `accepted:false` 与 `reason:"up_to_date"`，不写入新任务、不重启网关

### Requirement: 远程更新任务文件与 worker 生命周期

任务文件至少包含 `id`、`state`、`target`、`previous`、`updated`、`restarted`、`error`、`startedAt`、`finishedAt`，权限 MUST 限制为当前用户可读写（0600），内容 MUST NOT 包含令牌或 Cookie。worker SHALL 复用现有 `dshctl dsh update <target> --json` 的预装、选择运行时、停止/启动网关和失败回滚逻辑，并至少报告 `queued`、`staging`、`switching`、`completed`、`failed` 状态。进入 `switching` 前旧网关仍须可用；worker 完成或失败后 MUST 把终态原子写入任务文件。新网关启动后 MUST 从同一任务文件读取结果并通过 GET 返回。

#### Scenario: 更新中旧服务仍可用
- **WHEN** worker 处于 `staging` 阶段（安装期间）
- **THEN** 网关仍可响应 GET，GET 的 `job.state` 为 `staging`，旧 DSH 工作区继续服务

#### Scenario: 网关重启后读取完成结果
- **WHEN** worker 成功停止旧网关、切换运行时并启动新网关
- **THEN** 新网关的 GET 返回 `job.state` 为 `completed`、`updated` 为 `true`、`restarted` 为 `true`，`current` 为新版本

#### Scenario: 新版本启动失败回滚
- **WHEN** 新版本安装成功但启动失败，worker 按既有逻辑恢复旧运行时并重启
- **THEN** 新网关的 GET 返回 `job.state` 为 `failed`，`current` 仍为旧版本，`error` 包含失败与回滚摘要

#### Scenario: worker 中断后的恢复
- **WHEN** 网关启动时任务文件仍为非终态，但对应 worker 已不存在
- **THEN** 网关把任务标为 `failed`（更新进程中断），GET 返回的 `current` 仍为实际运行版本，之后可重新发起更新

### Requirement: 移动端首页并发探测各连接的更新状态

Android 与 iOS 首页 SHALL 在首页出现（冷启动进入或返回首页）及 App 回到前台时，为每条拥有已保存配对令牌的连接请求 GET 更新状态；请求 MUST 使用原生 HTTP 客户端并发执行，限制并发数（3–4）与单次超时（约 5 秒），MUST NOT 阻塞列表显示，也 MUST NOT 在每次重组或滚动时重复请求。令牌 MUST 通过现有加密凭据读取取得，仅在内存中放入 Authorization 头，MUST NOT 写入日志或 URL。

#### Scenario: 多条连接中的离线设备
- **WHEN** 首页同时有多条连接，其中一条超时或离线
- **THEN** 列表立即正常显示，只有该连接保持未知状态，其他连接的更新状态继续正常返回

### Requirement: 首页按连接显示更新蓝点与更新入口

仅当响应为有效 JSON、`protocol` 为客户端支持的版本、`supported=true` 且 `updateAvailable=true`，并且该连接有配对令牌时，该连接「更多」按钮右上角 SHALL 显示蓝色小点。旧网关返回 404/HTML、普通 DSH Web 连接、无保存令牌、非 JSON 或非 200 响应 MUST NOT 显示蓝点或更新菜单项，且不得影响其他连接。蓝点 MUST 保持原按钮可点击热区，并提供“有可用更新”的无障碍描述。任务成功或状态变为无更新时必须清除蓝点；任务失败但 `updateAvailable` 仍为 `true` 时 SHALL 保留蓝点。删除连接、地址变化或令牌被清除后 MUST 丢弃对应状态。

#### Scenario: 连接有更新显示蓝点
- **WHEN** 首页加载完成，某连接 GET 返回有效状态且 `updateAvailable=true`
- **THEN** 该连接「更多」按钮右上角显示蓝点，其他连接不受影响

#### Scenario: 无更新或没有配对令牌
- **WHEN** GET 返回 `updateAvailable=false`，或连接没有保存的配对令牌
- **THEN** 不显示蓝点，该行菜单不出现更新项

#### Scenario: 旧网关或普通 DSH Web
- **WHEN** GET 返回 404，或返回 200 HTML/缺少 `protocol: 1`
- **THEN** 客户端把该连接视为不支持，不显示蓝点或更新项，不弹全局错误

#### Scenario: 无障碍与清除
- **WHEN** 某连接有可用更新后完成更新
- **THEN** 蓝点有“有可用更新”描述，完成后蓝点消失，菜单不再出现更新项

### Requirement: 移动端从更多菜单确认并触发远程更新

首页「更多」菜单在连接状态为可更新时 SHALL 在最上方显示“更新桌面端 DSH 至 <目标版本>”菜单项（可附当前版本说明）；状态为进行中时显示禁用的“正在更新桌面端 DSH…”项；失败时显示错误摘要与可重试的更新项。点击可更新菜单项 MUST 先弹出确认，明确提示会更新对应桌面端 DSH、短暂重启服务并断开工作区；用户确认后才可 POST。

#### Scenario: 菜单显示更新项
- **WHEN** 某连接状态为 `updateAvailable=true`，`latest=0.3.0-rc.4`
- **THEN** 该连接更多菜单顶部出现“更新桌面端 DSH 至 0.3.0-rc.4”，并可看到当前版本

#### Scenario: 确认后触发
- **WHEN** 用户点击更新项并在确认框选择更新，POST 返回 202
- **THEN** 菜单项变为“正在更新桌面端 DSH…”，开始轮询，不再允许重复 POST

### Requirement: 移动端跟踪远程更新任务并在断线时重连

POST 返回 202 或 409 时，客户端 MUST 立即进入该任务的进行中状态并停止重复触发；返回 200 `up_to_date` 时 MUST 刷新为无更新。进行中且 App 在前台时，客户端 SHALL 轮询 GET（约 1–2 秒起步的退避）；`switching` 阶段或轮询遇到连接失败、超时、网关重启 MUST 视为预期重连，MUST NOT 直接判定失败；App 进入后台时 MUST 停止轮询，回到前台 MUST 重新查询任务。只有服务端返回 `job.state=failed` 时客户端才显示失败摘要并允许重试。

#### Scenario: 切换版本时短暂断线
- **WHEN** 任务进入 `switching` 后手机连续几次 GET 超时或连接被拒绝，随后新网关恢复
- **THEN** 界面保持“正在重启，等待重新连接…”而不显示失败，恢复后读到 `completed`

#### Scenario: App 后台与恢复
- **WHEN** 更新进行中用户把 App 切到后台，随后回到前台
- **THEN** 后台期间停止轮询，回到前台立即重新请求状态并接着显示该任务进度或最终结果

#### Scenario: 另一客户端已发起更新
- **WHEN** POST 返回 409 且带已有任务
- **THEN** 客户端采用该任务状态继续跟踪，不显示新的失败提示，也不自动再次 POST

### Requirement: 远程更新完成后清除蓝点并提示，失败可重试

任务 `completed` 时客户端 MUST 清除蓝点与更新项，并显示更新到的新版本（Snackbar/提示或同级提示）；不得自动强行刷新该连接已打开的全部工作区，可在提示中提供“重新加载工作区”或由用户重新打开加载新版本。`failed` 时 MUST 保留当前实际版本信息并显示服务端错误摘要，允许再次发起更新；若仍可更新则蓝点保留。

#### Scenario: 更新完成
- **WHEN** 新网关恢复后的 GET 返回任务 `completed`、`current=0.3.0-rc.4`
- **THEN** 客户端显示更新成功版本，清除该连接蓝点和更新菜单项

#### Scenario: 更新失败
- **WHEN** GET 返回任务 `failed` 与错误摘要，且 `updateAvailable` 仍为 `true`
- **THEN** 客户端显示错误摘要与重试入口，保留蓝点，当前版本保持旧版本

### Requirement: 移动端远程更新提醒持续可见且可关闭

Android / iOS 在用户确认并接受远程更新任务后 SHALL 立即显示可见的启动提示，并在首页顶部提供不依赖菜单打开的持续进行中横幅，显示连接名、目标版本与阶段；切换/重连期间 MUST 保持显示并提示“正在重连”。任务完成后 SHALL 显示包含新版本与“重新加载工作区”动作的持久完成提醒；失败 SHALL 显示持久失败提醒、错误摘要和重试入口（仍可更新时）。完成/失败提醒 MUST 保持到用户关闭、开始新任务或连接/凭据变化；Android MUST 持久化已关闭的 job key，避免同一已完成任务在进程重启后重复提醒；未关闭的结果提醒 SHALL 在进程重建后通过服务端终态任务继续展示。客户端 MUST NOT 因更新完成自动强行刷新已打开工作区。

#### Scenario: 接受更新后即时提示
- **WHEN** 用户确认更新且 POST 返回 202（或 409 采用已有任务）
- **THEN** 立即出现“已开始更新桌面端 DSH 至 x.y.z”提示，同时首页顶部出现正在更新横幅，显示连接名、目标版本与阶段

#### Scenario: 更新过程中持续可见
- **WHEN** 用户关闭菜单、滚动列表或首页重组，任务处于 queued/staging/switching
- **THEN** 进行中横幅仍在首页顶部可见；切换/网络中断时阶段显示为正在重连，不误报失败

#### Scenario: 完成后保留提醒
- **WHEN** 新网关恢复、GET 返回任务 completed 与当前新版本
- **THEN** 蓝点消失，首页保留完成横幅直到用户关闭；横幅提供“重新加载工作区”，不自动刷新已打开的 WebView

#### Scenario: 失败后保留提醒
- **WHEN** 任务 failed 且 `updateAvailable` 仍为 true
- **THEN** 首页显示错误摘要与重试入口，蓝点保留；重试需再次经确认弹窗后才 POST

#### Scenario: 关闭后不重复
- **WHEN** 用户关闭某 job 的完成提醒后 App 进程被终止并重新打开，服务端仍返回同一 job
- **THEN** 不再显示该 job 的提醒；若之后出现新的 job id，则仍正常显示

#### Scenario: 进程重建后未关闭的提醒仍出现
- **WHEN** 更新完成但用户尚未关闭提醒时 App 进程重建并重新 GET 到该终态 job
- **THEN** 首次打开首页仍展示一次完成提醒；用户关闭后不再出现

### Requirement: 桌面端自动刷新远程更新后的版本显示

桌面端 Home 窗口存活期间 SHALL 在后台周期性轻量探测运行状态与已安装 DSH 版本（约每 2 秒），MUST NOT 阻塞或打断 UI；仅当探测到的服务或版本相对窗口显示发生变化时，才获取完整快照并更新 service、installed、external_address、saved_listener 等状态。该刷新 MUST NOT 设置“正在检查服务…”忙态、MUST NOT 覆盖用户正在进行的 busy 操作或编辑对话框，也 MUST NOT 因外部更新显示“操作失败”。网关在切换期间短暂下线后，版本恢复时 SHALL 继续自动刷新。

#### Scenario: 手机触发更新后桌面端自动显示新版本
- **WHEN** 手机触发远程更新完成，网关以新版本重启，桌面端 Home 窗口仍打开
- **THEN** 约 2 秒内桌面端自动更新已安装版本与运行版本，例如从 0.3.0-rc.3 变为 0.3.0-rc.4，「DSH 更新」页的更新按钮状态同步变化

#### Scenario: 用户正在操作时不覆盖
- **WHEN** 自动刷新探测到变化时桌面端存在 busy 操作或编辑对话框
- **THEN** 不应用静默快照、不清除用户消息；待空闲后按最新状态刷新

#### Scenario: 切换期间短暂下线不报错
- **WHEN** 远程更新切换期间 gateway 短暂无响应
- **THEN** 桌面端不显示失败提示；网关恢复并返回新版本后自动刷新到新版本

### Requirement: 远程更新状态机与网络对账

移动端 MUST 把“旧终态 job 的存在”与“当前是否仍有可用更新”分开判断：只要 `latest > current` 且 `updateAvailable` 为 true，旧的 completed/failed job MUST NOT 遮蔽新的蓝点、更新菜单或重试入口，终态 job 只用于完成/失败通知与去重。POST 结果不确定（超时、断网、5xx、408/429、畸形响应）时 MUST 进入确认中并通过 GET 对账，只有明确拒绝或服务端 `job.state=failed` 才显示启动失败并允许重试。POST 采纳新 job 后 MUST 用响应 epoch 使更早发出的 GET 结果失效，旧响应 MUST NOT 把 `.updating` 改回 `.available` 或停掉后续轮询。处于 updating 的 GET 返回 401 MUST 停止轮询并清空任务状态，不得按临时断网持续重连。Android 与 iOS 的轮询 MUST 跟随 App 前台生命周期（包括进入全屏工作区/分屏），不是只跟随首页可见性。

#### Scenario: 旧完成记录不遮蔽新版本
- **WHEN** 网关仍保留上次 completed job，而同一 GET 返回 `updateAvailable=true` 且 `latest` 高于 `current`
- **THEN** 客户端进入 available 状态并显示蓝点/更新菜单；完成提示仍按原 job 去重

#### Scenario: POST 响应丢失后对账
- **WHEN** POST 超时/连接中断/5xx，但服务端其实已接受任务
- **THEN** 客户端先进入“确认中”，GET 读到活动/终态 job 后继续跟踪或显示结果；未读到任务且仍可更新时回到 available，不生成误导性的失败通知

#### Scenario: 在途旧 GET 不覆盖新任务
- **WHEN** 一个 POST 之前的 GET 在 POST 202 之后才返回旧快照（job=null）
- **THEN** 该 GET 被丢弃，已采纳的 updating 状态与轮询保持

#### Scenario: 前台进入工作区仍轮询
- **WHEN** 用户确认更新后立即打开全屏工作区或分屏网页，App 仍在前台
- **THEN** 客户端继续轮询到 completed/failed，不依赖返回首页

#### Scenario: 更新中令牌失效
- **WHEN** updating 期间 GET 返回 401
- **THEN** 停止该连接的轮询并清为 unknown，不继续显示“正在重连”

### Requirement: 更新 worker 存活、自愈与回滚一致性

网关 SHALL 在整个生命周期持续巡检非终态更新任务，只要任务超过交接 grace 且无人持有 worker 锁，就 MUST 标记 failed 并允许重试；MUST NOT 在 worker 正常持锁时误判，也 MUST NOT 因短暂锁竞争把新任务写为失败。worker 获取 worker 锁 SHALL 有限等待，拿到锁后若任务已是终态 MUST 直接退出而不覆盖。远程更新 worker 的 npm install MUST 有超时并终止整个子进程组，失败写入明确错误并释放锁。回滚 MUST 启动任务提交时实际运行的旧二进制（包括显式 `--dsh-bin` / 非默认 runtime），而不是重新从 `runtime.json` 推导。存在非终态任务时 POST MUST 优先返回 409 + job，再判断 up_to_date。

#### Scenario: 旧网关存活期间 worker 被杀
- **WHEN** 任务处于 staging，网关仍在运行，worker 被 SIGKILL
- **THEN** 常驻 watchdog 在 grace 后发现无人持锁并写入 failed；无需重启网关即可再次 POST 重试

#### Scenario: worker 锁短暂占用
- **WHEN** 新任务刚接受或旧 worker 尚未释放锁
- **THEN** worker/watchdog 在 grace 与有限等待内不把仍在执行或刚接受的任务覆盖为 failed

#### Scenario: npm install 挂起
- **WHEN** npm 子进程或其孙进程卡住超过 15 分钟
- **THEN** 整组进程被终止，任务写入超时 error，安装锁与 worker 锁释放

#### Scenario: 显式运行 runtime 的失败回滚
- **WHEN** 网关以 `--dsh-bin <runtimes/B>` 启动，而 `runtime.json` 选择 A，远程更新 C 启动失败
- **THEN** 回滚实际按 B 启动并报告恢复 B

#### Scenario: 切换期重复 POST
- **WHEN** 新网关已 reconcile 到目标版本但 worker 尚未写 completed，第二个客户端 POST
- **THEN** 服务端返回 409 与该非终态 job，而不是 200 up_to_date

