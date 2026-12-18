# Tasks

## 1. CLI 更新检查与共享规则

- [x] 1.1 从桌面端现有渠道判断中抽出可复用的 DSH 渠道与目标版本计算函数（Stable / RC / Beta / Alpha / Other，取当前渠道 semver 最高版本，严格高于当前版本才算有更新），让网关和桌面端使用同一规则；覆盖无 prerelease、rc/beta/alpha/other、当前版本已是最新或更高、渠道无版本。验证：CLI/桌面端相关单元测试通过，结果与现有桌面更新页一致
- [x] 1.2 网关启动完成后立即并在之后每 30 分钟于后台检查已发布 DSH 版本，禁止阻塞代理和 HTTP 响应；把 `protocol/current/channel/latest/updateAvailable/checkedAt` 原子写入 `<state>/update-status.json`（0600，无令牌/Cookie/地址）；检查失败保留上次成功结果，首次失败时 `latest:null,updateAvailable:false`。验证：假 npm/版本清单单元测试覆盖成功、失败保留缓存、首次失败与文件权限

## 2. 网关控制接口与更新任务

- [x] 2.1 在网关转发到上游之前处理 `GET/POST /__dshctl/v1/dsh/update`：JSON 响应、`Cache-Control: private, no-store`、`Referrer-Policy: no-referrer`、保留现有 Host/Origin 校验；GET 只读本地状态与任务文件，不触发 npm 查询。验证：GET 返回 `protocol/supported/current/channel/latest/updateAvailable/checkedAt/job`，缺失缓存时字段默认值正确
- [x] 2.2 为控制接口实现 Bearer-only 鉴权：只认有效的 `Authorization: Bearer <dshctl 设备令牌>`，只有 `dshctl_session` Cookie、撤销/非法/重复 Authorization 都必须 401，且不向上游转发；普通页面仍保持 Cookie/Bearer 双通道。验证：网关集成测试覆盖合法 Bearer、Cookie-only、已撤销、非法、重复和 Origin/Host 不匹配
- [x] 2.3 实现 `<state>/update-job.json` 的原子读写、0600 权限与状态模型（queued/staging/switching/completed/failed、target/previous/updated/restarted/error/时间）；POST 按服务端 `updateAvailable` 决定目标，`up_to_date` 返回 200 不启动任务，已有未结束任务或 `dsh-install.lock` 被占用返回 409，不接受客户端版本参数。验证：单元测试覆盖三种 POST 结果、状态文件不含秘密、并发请求只产生一个任务
- [x] 2.4 网关以独立进程（setsid）启动 worker 复用现有 `dshctl dsh update <target> --json` 流程，stage 期间旧网关继续可用并轮询到 `staging`，切换前更新 `switching`；worker 在新网关启动后把 `completed`/`failed`（含回滚错误）写回任务文件，新网关 GET 可读到终态。验证：假 npm/假 DSH 端到端测试覆盖 202→staging→网关重启→completed 与启动失败回滚
- [x] 2.5 增加 worker 中断恢复：网关启动时若任务非终态且 worker 已不存在，标记 `failed`（更新进程中断）并保留实际 `current`；与现有 `dsh-install.lock` 的桌面端/CLI 并发更新正确拒绝第二个任务，worker 快速退出或失败也写入可读错误摘要。验证：测试模拟 worker 消失、锁占用、失败退出

## 3. Android 首页与更新交互

- [x] 3.1 新增 Android 原生远程更新 API 客户端：用现有加密凭据解密出的设备令牌发送 `Authorization: Bearer`，GET/POST 同一 baseUrl 的 `__dshctl/v1/dsh/update`；约 5 秒超时，严格校验 JSON 与 `protocol==1`，404/HTML/401/失败分类为不支持/未认证/未知；无配对令牌的连接不请求。验证：JVM 测试用本地假 HTTP 服务覆盖可用、无更新、404/HTML、401、超时和 malformed JSON
- [x] 3.2 新增内存态远程更新状态持有者（按 profileId，状态 unknown/unsupported/upToDate/available/updating/failed 和 lastCheckedAt）：首页出现与 App 回到前台时为所有带令牌连接请求，并发上限 3–4，去重且不在重组/滚动重复请求；删除连接、地址变化、凭据清除时丢弃状态；单条失败不影响其他连接。验证：JVM 状态机测试覆盖并发限制、去重、生命周期刷新和清理
- [x] 3.3 在 `ProfileListScreen.ConnectionRow` 的更多按钮上实现蓝点角标：仅有效 `updateAvailable=true` 时显示，保持原点击热区并补“有可用更新”无障碍描述；更多菜单按状态增删最上方更新项——可更新“更新桌面端 DSH 至 x.y.z”、进行中禁用“正在更新桌面端 DSH…”、失败附错误摘要与重试项。验证：Compose 测试/仪器测试断言有更新、无更新、旧网关不支持、无令牌四种状态下的角标与菜单
- [x] 3.4 实现确认弹窗和更新交互：点击更新项先确认“会短暂重启对应桌面端 DSH”；确认后 POST，202/409 进入 updating，200 up_to_date 刷新为无更新；前台轮询 GET（1–2 秒起步退避），switching 或连接失败/超时按预期重连而非失败；后台停止轮询、回前台重查；completed 清蓝点并显示新版本与可选重新加载工作区，failed 保留旧版本/蓝点并显示错误可重试；不自动强刷已打开工作区。验证：状态机测试覆盖 202、409、断线重连、后台恢复、成功与失败，并在 MI6 真机做菜单/蓝点冒烟
- [x] 3.5 补齐 Android 本地化与测试标签/可访问性文本，确认新字符串进入 `values` 与 `values-zh` 且差异检查通过。验证：`scripts/check-localizations.py` 通过；JVM 测试通过

## 4. iOS 首页与更新交互

- [x] 4.1 新增 iOS URLSession 远程更新 API 客户端：从现有加密凭据/配置读取设备令牌放入 Bearer 头，GET/POST 同源 `__dshctl/v1/dsh/update`，5 秒超时，校验 `protocol==1` 与 JSON；404/HTML/401/无令牌分类。验证：DSHAppTests 用 URLProtocol stub 覆盖可用、无更新、不支持、未认证、超时
- [x] 4.2 新增 iOS `ObservableObject` 远程更新状态存储：按连接维护 unknown/unsupported/upToDate/available/updating/failed，首页出现/回前台时并发（3–4）请求，防重复；连接删除/地址/令牌变化时清理；单条失败不影响其他连接。验证：DSHAppTests 状态机测试覆盖并发、去重、生命周期与清理
- [x] 4.3 在 `ProfileListView.connectionRow` 的更多按钮增加仅更新时显示的蓝点与“有可用更新”无障碍标签；`menuItems` 按状态在最上方显示更新项、更新进行中禁用项或失败重试项，显示目标/当前版本。验证：构建并新增/更新测试可定位 `menuRow_`/菜单项与蓝点标识，状态由 stub 驱动
- [x] 4.4 实现 iOS 确认弹窗与更新交互：确认后 POST 202/409→updating，200→无更新；前台轮询、switching 断线重连、后台停止/恢复、completed 清蓝点显示新版本与可选重新加载，failed 保留错误与重试；不自动强刷已打开工作区。验证：状态机/模型测试与模拟器 UI 冒烟；确认没有破坏现有首页菜单和角色按钮
- [x] 4.5 补齐 iOS 本地化键（中文/English）与无障碍标识，确认 xcstrings 完整。验证：`scripts/check-localizations.py` 通过，`xcodegen generate` 后 DSHAppTests 通过

## 5. 文档与整体验证

- [x] 5.1 更新 `cli/README.md`，说明网关定时检查、控制接口路径、Bearer-only、任务状态文件与单任务约束；更新 `README.md`/`README.en.md` 与 `CHANGELOG.md`，说明手机首页蓝点/更新菜单/确认/重连行为及旧网关兼容。验证：文档中的接口字段、状态和限制与实现一致
- [x] 5.2 用隔离的 `DSHCTL_STATE_DIR` + 假 npm/假 DSH 启动真实网关做端到端验证：定时检查/缓存 GET、Cookie-only 被拒、Bearer POST、staging 状态、网关重启后 completed、坏版本回滚 failed、并发 409、worker 中断恢复。验证：集成脚本或手动 curl 日志全部符合预期，且不触碰真实 `~/.dshctl`
- [x] 5.3 运行 `openspec validate add-remote-dsh-update --strict`、Rust 测试、Android JVM 测试、iOS DSHAppTests 与本地化检查；在真机/模拟器上验证首页蓝点、菜单更新项、确认与进度流程（无可用更新网关/离线连接时不显示）。验证：全部命令退出码为 0，并在交付说明中记录版本与验证结果


## 6. 提醒体验与桌面端自动刷新（后续补强）

- [x] 6.1 Android 首页增加即时 Started 提示与持久的进行中/完成/失败横幅；Store 暴露可观察 notices，完成/失败按 job id 去重并把已关闭 key 存入 SharedPreferences。验证：JVM 状态测试（317 项）与 MI6 仪器测试 9/9 通过，关闭后强杀重启不再弹同一 job
- [x] 6.2 iOS 首页/详情增加进行中横幅与 started/completed/failed 持久 notice，按 job/kind 去重并保留关闭能力；完成不自动刷新已有 WebView。验证：DSHAppTests 通过，本地化完整
- [x] 6.3 桌面端 Home 增加约 2 秒的轻量状态/版本探测（`StateProbe`），仅变化时取完整 snapshot 并刷新 service/installed/address/listener，静默且不覆盖 busy/编辑中的用户操作。验证：desktop 29 项测试与 `cargo check` 通过
- [x] 6.4 复核移动端“已开始/进行中/重连/成功/失败”文案与状态、已关闭提醒去重及桌面端自动刷新场景；验证说明与 CHANGELOG 一致，OpenSpec 严格校验通过


## 7. 代码审查加固（发布前）

- [x] 7.1 Android/iOS 状态机修复：旧 completed job 不再遮蔽 `updateAvailable`；POST 采纳后递增 response/state epoch 丢弃在途旧 GET；POST 超时/断网/5xx 进入确认中 GET 对账；updating 401 停止轮询。验证：两端状态机单测覆盖
- [x] 7.2 Android 轮询生命周期提升到 RootNav/Activity 前台 owner，进入工作区不再停更；iOS 仍在 RootView scenePhase 作用域。验证：Android JVM 状态机与编译通过（注：Android 单测覆盖 store 行为，Activity 生命周期未跑真机）
- [x] 7.3 Rust worker 常驻 watchdog 回收死亡任务（含旧网关存活 staging 死亡）；worker 锁有限等待且不误标失败；实际 previous binary 回滚；npm 进程组 15 分钟超时；POST 先查非终态 job 再 up_to_date。验证：CLI 46 tests、desktop 29、update_gateway e2e 通过
- [x] 7.4 汇总验证：Android JVM 326 tests 通过、release APK 构建成功；iOS 221 tests 通过；Rust/桌面测试与本地化检查通过（Android 设备未连接，未跑 androidTest）
