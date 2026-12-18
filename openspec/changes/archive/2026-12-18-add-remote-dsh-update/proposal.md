# Proposal

## Why

桌面端已经支持一键更新 DSH：`dshctl dsh update` 会在旧服务运行时预装新版本，再短暂停止、切换并启动；启动失败还会回滚。但手机上的连接列表目前只能打开工作区，看不到对应桌面端是否有 DSH 更新，也无法触发更新，用户必须回到那台电脑操作。

DSH Connect 已配对设备本来就能通过网关访问该桌面端的工作区。让 `dshctl` 网关负责检查更新并提供受设备令牌保护的更新接口，手机首页就能在对应连接的「更多」菜单上显示蓝色小点，并从菜单里直接发起、跟踪这次更新，不需要新增服务器或中继服务。

## What Changes

- `dshctl` 网关增加 DSH 更新检查：启动后及每隔固定周期调用现有版本查询能力，按当前运行版本所属渠道（Stable / RC / Beta / Alpha / Other）计算当前渠道最新版本与 `updateAvailable`，写入 `~/.dshctl/update-status.json` 缓存；手机只读缓存，不直接访问 npm。
- 网关新增受保护的控制接口（例如 `GET /__dshctl/v1/dsh/update`、`POST /__dshctl/v1/dsh/update`）：
  - 只接受 `Authorization: Bearer` 设备令牌，不复用浏览器会话 Cookie；沿用已有 Host / Origin 校验，令牌撤销后立即拒绝。
  - GET 返回协议版本、当前 DSH 版本、渠道、目标版本、`updateAvailable`、上次检查时间和最近更新任务状态。
  - POST 只负责接受更新到当前渠道最新版本的请求，返回 `202` 与任务信息；不接受任意版本、回退或降级。
  - 同一时间只允许一个更新任务；已有任务时返回 `409` 与当前任务状态。
- 网关拉起独立的更新 worker 执行现有 `dshctl dsh update <目标版本> --json` 流程，并把 queued / staging / switching / completed / failed 等阶段写入 `~/.dshctl/update-job.json`；网关重启后新进程继续提供同一任务状态。更新成功的判定以新网关报告的当前版本和任务结果为准；失败保留服务端错误，回滚结果不误报为成功。
- 手机首页（Android / iOS）在打开或回到前台时，为每条连接请求更新状态（有并发与超时限制，不阻塞列表）：
  - 仅当连接支持远程更新、有可用更新且有已保存的配对令牌时，该连接「更多」按钮右上角显示蓝色小点。
  - 点开菜单后，只有存在更新时显示「更新桌面端 DSH 至 x.y.z」项；点击后经确认再触发更新。
  - 更新期间菜单/连接行显示进行中状态；跨网关重启自动重连轮询；成功后清除蓝点并提示新版本，可重新加载该连接的工作区；失败保留蓝点并在菜单中给出可重试的错误信息。
  - 旧版网关返回 404/不支持、普通 DSH Web 地址或没有配对令牌的连接不显示蓝点和更新项。
  - 接受任务后立即提示，并在首页顶部显示持续的进行中横幅（阶段、重连中）；完成/失败结果保存为可关闭的持久提醒，Android 对已关闭 job 去重，进程重建后可恢复未关闭的终态结果。
  - 桌面端窗口后台轻量探测运行/安装版本，发现外部更新或网关重启后自动刷新版本显示与更新页状态，不依赖手动刷新。
- 文档与测试：补充网关接口、移动端交互和兼容性说明；覆盖定时检查、缓存、鉴权、并发拒绝、任务恢复、重启重连、失败回滚展示以及手机端状态机测试。

不包含：允许手机选择任意版本或回退、通过手机更新 DSH Connect 桌面 App 自身、改变 DSH Web、改变桌面端现有「DSH 更新」页面的功能；也不把更新能力开放给普通网页会话。

## Capabilities

### New Capabilities
- `remote-dsh-update`: 网关侧的 DSH 更新检查缓存、受设备令牌保护的远程更新控制接口与跨重启任务状态，以及 Android / iOS 首页上的更新提示、菜单入口、触发和进度恢复。

### Modified Capabilities

（无 —— 现有 `staged-dsh-update` 的预装、切换、回滚语义和 `app-updates` 的客户端自更新保持不变；远程入口作为新能力补充。）

## Impact

- CLI / 网关：`cli/src/proxy.rs`（受保护路由与鉴权）、`cli/src/service.rs`（网关生命周期内启动检查任务和更新 worker）、`cli/src/manage.rs`（阶段进度与任务记录）、`cli/src/state.rs`（状态/任务文件，0600 权限）、`cli/src/main.rs`（必要的内部 worker 入口与版本查询复用）；可能新增独立的更新检查/任务模块。
- 移动端：Android `ProfileListScreen`、新的远程更新 API 客户端与状态存储（ViewModel/状态持有者）；iOS `ProfileListView`、对应 `ObservableObject` 与 `URLSession` 客户端；复用现有加密凭据读取，不新增秘密存储。文案加入 Android 与 iOS 本地化资源。
- 接口：新增同源、仅 Bearer 的网关控制接口和两个本地状态文件；DSH Web 的 `/`、`/connect` 行为不变，旧客户端不受影响。旧网关没有该接口时，新客户端静默隐藏入口。
- 测试与文档：`cli/src` 单元测试 / `cli/tests` 网关集成测试（可用假 npm、假 DSH）；Android JVM 状态机/客户端测试与 iOS 单元测试；`README.md`、`cli/README.md`、`CHANGELOG.md`。真机验收需要一台运行新版网关的桌面端和一台已配对手机。
