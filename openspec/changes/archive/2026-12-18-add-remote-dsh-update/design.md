# Design

## Context

桌面端「DSH 更新」页已经会通过 `dshctl dsh versions` 取 npm 版本列表、按渠道计算目标版本，并用 `dshctl dsh update <目标版本> --json` 完成「旧服务运行时预装 → 停止网关 → 选择新运行时 → 启动新网关 → 启动失败回滚」（`desktop/src/updates.rs`、`cli/src/manage.rs`）。该入口只存在于桌面 App 进程里；只由 CLI 启动的网关没有远程入口。

`dshctl serve` 同时托管 DSH 子进程、监听网关端口并持有 `control.sock`。`dshctl dsh update` 会通过 control socket 停掉这个网关进程，然后再启动新的网关进程；监听地址与端口来自 `gateway.json`，因此重启后 URL 不变。手机连接保存了网关设备令牌和稳定 baseUrl；只有旧的 DSH 网关没有远程管理接口。

移动端首页在 Android 的 `ProfileListScreen.ConnectionRow` 与 iOS 的 `ProfileListView.connectionRow` 都有每行独立的「更多」按钮，目前菜单包含打开、编辑、添加到分屏、默认、收藏、复制地址、清除登录态、删除。移动端已有加密凭据读取能力，可取得配对令牌用于 401 恢复。

## Goals / Non-Goals

**Goals**

- 网关自行定时检查 DSH 更新，缓存结果；手机打开首页时只读网关缓存。
- 每条连接独立显示更新状态：有更新时在「更多」按钮角上显示蓝色小点，菜单内出现更新项。
- 一键触发对应桌面端当前渠道最新版本更新，并能在网关重启后继续跟踪任务结果。
- 只允许有有效设备令牌的已配对客户端触发；不开放任意版本安装、回退或降级。
- 旧网关、普通 DSH Web 地址、没有配对令牌的连接保持可用且不出现误导提示。

**Non-Goals**

- 不实现网关不重启的热切换，不改变 `staged-dsh-update` 的安装/切换/回滚语义。
- 不远程更新 DSH Connect 桌面 App 本身，也不改变手机 App 自身的更新入口。
- 不在第一版提供版本列表、渠道切换、指定版本、回退/降级或自动清理旧运行时。
- 不新增推送/中继服务，不依赖桌面 App 进程必须打开；只依赖可访问的 `dshctl` 网关。

## Decisions

### D1. 定时检查放到网关，手机只读缓存

网关在启动就绪后立即检查一次，之后每 30 分钟检查一次 DSH 可更新版本；检查在线程池/后台任务中执行，不能阻塞 HTTP 或网关主循环。网关复用 `npm view @deepseek-ai/dsh versions --json` 的版本列表与桌面端相同的 semver 排序和渠道分类规则：

- 当前版本在 `runtime.json` / `Service.dsh_version` 中；渠道由当前版本的 prerelease 前缀决定（无 prerelease 为 Stable，`rc` / `beta` / `alpha` 分别对应同名渠道，其余为 Other），与 `desktop/src/updates.rs` 的 `Channel::of` 保持一致。
- `latest` 取当前渠道中 semver 最大的已发布版本；仅当 `latest > current` 时 `updateAvailable=true`；当前版本高于所有已发布版本或渠道为空时不显示更新。
- 如果检查失败：保留上一次成功缓存（`checkedAt`、`latest`、`updateAvailable` 不变），首次失败则返回 `latest:null, updateAvailable:false`；错误不写入 DSH 日志，也不影响网关代理。
- 写入 `<state>/update-status.json`（state 目录已有 0700/0600 约束），原子替换。每次检查同时更新时间；该文件只含版本和状态，不含令牌、地址或 Cookie。

选择网关而不是手机的原因：手机不直接访问 npm；多台手机看到同一结果；桌面 App 关闭时仍然工作。桌面 App 现有的 30 分钟检查保持不变（两份缓存互不依赖）；后续可让桌面端复用同一份缓存。

### D2. 控制接口：同源路径 + 仅 Bearer

在网关转发到上游之前处理以下新增路由（路径前缀固定，不复用 DSH Web 的路由）：

- `GET /__dshctl/v1/dsh/update`
- `POST /__dshctl/v1/dsh/update`

Response 均为 `application/json`，`Cache-Control: private, no-store`，`Referrer-Policy: no-referrer`。协议版本字段 `protocol: 1`，方便以后兼容。

鉴权规则（与现有 `proxy.rs` 的普通页面鉴权不同）：

- 仅接受 `Authorization: Bearer <dshctl_... 设备令牌>`，必须命中未撤销的网关令牌。
- 明确拒绝只有 `dshctl_session` Cookie 的请求（返回 401）。这样 DSH Web 页面脚本即使同源也不能用浏览器会话触发主机软件更新；普通页面访问仍沿用原有 Cookie/Bearer 双通道。
- 保留现有 Host / Origin 校验（不匹配 403）；缺失或重复 Authorization 按未认证处理；控制接口本身不向 DSH 上游转发，也不把 Authorization 传给上游。
- GET 只读本地缓存和任务文件，不发起 npm / 网络请求，保证手机打开首页时响应稳定。

GET 返回的最小结构：

```json
{
  "protocol": 1,
  "supported": true,
  "current": "0.3.0-rc.3",
  "channel": "rc",
  "latest": "0.3.0-rc.4",
  "updateAvailable": true,
  "checkedAt": 1766000000,
  "job": { "id": "...", "state": "staging", "target": "0.3.0-rc.4" }
}
```

`job` 为 `null` 或最近/当前任务。若当前运行方式无法管理运行时（例如显式自定义 dsh 二进制），返回 `supported:false` 及说明字段，客户端不显示更新提示。

POST 请求体可为空或 `{}`；第一版不接受版本参数（即使收到也忽略或返回 400），由服务端按 D1 的当前渠道最新版本决定目标：

- 无可用更新：`200 {"accepted":false,"reason":"up_to_date","current":"...","latest":"..."}`。
- 已有未结束任务：`409 {"accepted":false,"job":{...}}`，不产生第二个 worker。
- 否则写任务文件并启动 worker，立即返回 `202 {"accepted":true,"job":{...}}`。

鉴权失败的 401 优先于任务状态判断；HTTP 方法与路径不匹配返回 405/404，不泄露状态。

### D3. 任务状态独立于网关进程，更新复用现有 update 流程

新增 `<state>/update-job.json`（权限 0600，原子写），字段至少包含：

- `id`、`state`（`queued` / `staging` / `switching` / `completed` / `failed`）、`target`、`previous`、`updated`、`restarted`、`error`、`startedAt`、`finishedAt`。

状态迁移：

1. 网关收到合法 POST 后生成 id、写入 `queued`，用 `setsid` 启动独立的 dshctl worker（不共享网关进程生命周期）。
2. worker 取得现有 `dsh-install.lock`，通过 `manage::update` 先做 `stage_runtime`（此阶段写 `staging`，旧网关继续服务）；校验成功后写 `switching`，再停旧网关、切换运行时、启动新网关。
3. 新网关启动后 GET 读取同一 `update-job.json`；worker 把结果写为 `completed`（含 `updated` / `restarted` / 新版本）或 `failed`（含可展示的错误摘要）。由于 worker 独立，旧网关退出不会中断写入与回滚。
4. 启动失败时 `manage::update` 的既有回滚逻辑保持不变；任务记为 `failed`，`previous` 恢复，GET 的 `current` 仍是旧版本。

并发与恢复：

- 与桌面端/CLI 更新共用 `dsh-install.lock`；远程 POST 先检查当前任务与非阻塞锁，已被占用时返回 409；worker 抢锁失败也写 `failed`，不修改运行时。
- 网关启动时若读到非终态任务，检查原 worker 的存活标志（或专用锁）；确认已不存在时标为 `failed`（“更新进程中断，请重试”），避免蓝点永久停在 switching。
- 已完成/失败的任务保留到下一次 POST 被接受时覆盖；手机关闭不受影响。任务文件与响应不包含令牌、Cookie、完整 URL。

worker 需要以 `dshctl` 自身可执行文件启动，显式传 `--state-dir`，复用现有 `dshctl dsh update <target> --json` 的安装、选择、启动逻辑；为写入阶段进度可增加内部参数或隐藏子命令，不改变公开 CLI 现有参数与输出约定。worker 的 stdout/stderr 写私有日志文件，失败摘要截断后写入任务状态。

### D4. 移动端：每连接的更新状态与菜单入口

在 Android/iOS 各增加一个内存中的远程更新状态存储（随列表生命周期，不写数据库），以 profile id 为键保存：`unknown / unsupported / upToDate / available(latest, current) / updating(job) / failed(message)`，并记录上次请求时间。

- **何时请求**：首页出现（App 冷启动进入或返回首页）以及 App 回到前台时，对所有拥有配对令牌的连接发 GET；不因重组合或滚动反复请求。调用现有加密凭据读取得到令牌，放入内存中的 `Authorization` 头，不写日志、不拼进 URL。
- **并发与超时**：每条连接单独请求，Android/iOS 都限制同时请求数（3–4）和单次超时（约 5 秒）；失败只把该连接视为未知，不阻塞列表、不弹全局错误。支持用「重新检查」动作清掉未知状态再查。
- **兼容判断**：只有 HTTP 200 且 JSON 带可识别的 `protocol: 1` / `supported: true` 才认为该连接支持；404、HTML（旧网关把路径代理给 DSH Web）、非 JSON、`supported:false`、无保存令牌的连接不显示蓝点和更新项，且不影响其他连接。
- **蓝点**：仅 `updateAvailable == true` 且拿到有效任务外状态时显示在该行「更多」按钮右上角（小蓝圆点，保持可点击区域不变）；同时更新无障碍描述（如“有可用更新”）。`updating` 状态不显示蓝点（可在行/菜单显示进行中），成功后清除，失败后若 `updateAvailable` 仍为真则保留蓝点。
- **菜单**：有可用更新时在更多菜单最上方插入 `更新桌面端 DSH 至 x.y.z`（Android `SMenuItem`、iOS `Menu` 的 `Button`），并显示当前版本作为说明或副文案；`updating` 时显示禁用项“正在更新桌面端 DSH…”，失败后菜单显示错误摘要并提供重试。蓝点状态与菜单读取同一个状态对象。
- **确认与触发**：点击菜单项先弹确认：“会更新这台电脑上的 DSH 并短暂重启服务，当前工作区会断开”；确认后 POST。POST 的 202 立即把状态转为 `updating`，若 409 则沿用返回的任务；若 200 `up_to_date` 则刷新为无更新。
- **进度与重连**：状态为 `updating` 且 App 在前台时，以 1–2 秒起步的退避轮询 GET；staging 阶段继续显示“正在下载安装，旧工作区仍可用”，switching 阶段连接报错属于预期，不得当成失败，显示“正在切换并重启桌面端，等待重新连接…”。每次请求带 5 秒超时，总等待时间经验上由 staging 决定（可数分钟）；只有服务端任务 `failed` 或新任务明确超时才失败。App 进入后台停止轮询，回到前台重新 GET。
- **完成反馈**：任务 `completed` 时刷新该连接状态 -> 蓝点消失、菜单不再显示更新项；用 Snackbar/提示显示“桌面端 DSH 已更新到 x.y.z”。不自动强刷该连接已打开的全部工作区（重启本身会断开页面，自动重载可能丢未提交输入）；给出“重新加载工作区”的提示/操作，或在用户重新打开时加载新版本。失败时保留旧版本信息并显示任务错误，允许重试。
- **显示地址隐私开关不影响**：更新状态请求和菜单项不展示连接 URL；菜单项只显示目标版本。
- **生命周期清理**：删除连接或凭据被替换时清掉对应状态；凭据被清除/地址改变后不沿用旧蓝点。

### D5. 为什么不用其他方案

- WebView 注入 `fetch`：依赖页面会话 Cookie，无法满足“仅 Bearer”，且页面重载/网关重启时进度易丢。原生客户端直接发 HTTP 更可靠。
- 让 DSH Agent 执行 `dshctl dsh update`：依赖 Agent 会话是否开启，DSH 重启会中断；更新耗时数分钟，无法保证回滚结果回报。
- 让桌面 App 轮询指令：桌面 App 不一定运行，只有 CLI 启动网关时不可用。
- 在网关进程内直接调用 `manage::update`：`service::stop` 会终止当前网关进程，异步任务随运行时消失；必须由独立 worker 执行。
- 改造网关为不重启的热切换：体验更好但需要重构上游地址/Cookie/WebSocket，超出本次范围。

### D6. 提醒状态不能只靠一次性的 Snackbar 事件

实现过程中补充的体验修正：确认后发布一次性的 Started 提示，同时把更新中、完成、失败都做成首页顶部持续可见的横幅。Android 的 `RemoteUpdateStore.notices` / iOS 的 `RemoteDshUpdateStore.notices` 是由状态驱动的可观察对象，用户关闭前一直保留；完成/失败通知按 job id 去重。Android 还把已关闭通知的 key 存入 SharedPreferences，避免同一 job 在进程重启后反复出现；未关闭的终态 job 在进程重建后可通过首次 GET 重新展示。完成横幅带“重新加载工作区”，但不自动重载用户正在编辑的页面。

### D7. 桌面端后台探测并自动刷新版本

桌面端 `Home` 增加每 2 秒的轻量探测：`dshctl status --json` 与 `dshctl dsh version`，得到 `StateProbe { service, installed }`。只有 probe 与当前窗口显示不同时才抓取完整 snapshot 并应用；应用前确认没有 busy 操作/编辑对话框且窗口状态未被更新。静默刷新不设置 busy 文案、不清空用户消息、不显示错误；查询失败保留旧显示。

### D8. 终态 job 不压制新版本，POST 结果用 epoch 对账

网关会一直保留最近的终态 job 直到下一次 POST；因此客户端状态机先判断 `updateAvailable/latest`，completed/failed 只用于通知去重/重试入口。POST 结果不确定时进入 confirming 并 GET 对账；POST 产生结果时递增 per-profile response epoch，使发出更早的 GET 失效，避免旧 `job=null` 快照回滚 updating。Android 轮询挂在 Activity 级 ViewModel 与 RootNav 生命周期，iOS 挂在 RootView 的 scenePhase。updating 收到 401 直接退出任务态。

### D9. worker 自愈、超时和实际二进制回滚

`recover_stale_job` 只在“非终态 + 获取 worker 锁失败/成功后的二次校验 + mtime 超过 grace”时标记失败；gateway 每秒 watchdog 持续复查，worker 锁忙时有限等待而不是写失败。`UpdateContext` 记录实际运行 binary，并通过 `--previous-bin` 交给 worker 作为回滚目标。`run_grouped_command` 用独立进程组执行 npm，15 分钟超时/取消时 SIGKILL 整组。`request_update` 先查非终态 job 再判断 up_to_date。

## Risks / Trade-offs

- [更新会短暂断开所有已打开工作区] → 确认文案明确说明；沿用 staging 阶段旧服务可用；失败自动回滚；完成后提示重新加载。
- [设备令牌同时可打开工作区与触发更新] → 只接受 Bearer、拒绝 Cookie；不提供任意版本；不泄露令牌；用户可撤销已配对令牌。更高权限隔离（独立 update scope）留作后续，不作为第一版 blocker。
- [网关被 `service::stop` 后任务文件/worker 的可靠性] → worker 独立进程 + 原子写任务文件；启动时检测死掉的 worker 并标 failed；状态文件权限 0600。
- [旧网关或普通 DSH Web 连接被误判] → 只有有效 JSON 且 `protocol` 匹配才显示蓝点；旧网关代理返回 HTML/404 时客户端静默忽略。
- [npm 检查失败或渠道判断差异] → 保留上次成功缓存；复用/共享桌面端 `Channel::of` 规则并加单元测试，避免手机端重复实现 semver 判断。
- [首页同时请求多个离线连接拖慢体验] → 并发上限、短超时、异步读取；只影响角标出现时间，不阻塞列表。
- [桌面端与手机同时触发更新] → 共用 `dsh-install.lock`；网关任务文件拒绝重复 POST；桌面端保持现有错误反馈。
- [应用关闭后用户无法看到最终结果] → worker 在桌面端继续；下次打开首页读取持久 job 状态。

## Migration Plan

1. 先发布带定时检查、状态接口、worker 的桌面端 `dshctl`/网关；旧版手机 App 不请求新路径，行为不变。
2. 再发布 Android/iOS 新版本：对旧网关返回的 404/HTML 自动判定不支持，不显示蓝点；配对、打开工作区流程不变。
3. 回滚移动端版本只移除入口；网关新增的状态文件无破坏性，可保留。回滚网关到旧版后，新手机自动隐藏更新入口。无需数据迁移；首次启动会自动生成状态缓存（首次 npm 检查失败时 `latest:null`）。

## Open Questions

- 桌面端现有「DSH 更新」页是否在后续版本改为复用网关同一份 `update-status.json`，避免 App 与网关各自调 npm？本次不要求，先保持桌面端行为不变。
- 是否为远程更新单独增加设备令牌 scope？本次决定不做：已配对令牌本来即拥有该桌面端完整工作区权限，先以 Bearer-only + 确认 + 单任务互斥控制风险。
