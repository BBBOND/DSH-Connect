# 隐私与数据存放

DSH Connect 的客户端连接你填写的 DSH Web 或 `dshctl` 网关。工作区页面、会话和文件由相应的 DeepSeek Harness 服务处理。桌面端和 `dshctl` 网关查询或安装 DSH 版本时会访问 npm registry。Tailscale 和 WireGuard 的网络行为取决于所用客户端及配置。

## 本机存放的数据

| 组件 | 数据 | 存放位置与保护 |
| --- | --- | --- |
| iOS | 连接配置、启动令牌、导入的 WireGuard 配置、隐私开关、分屏排列偏好 | 连接库由 AES-GCM 加密，密钥及 VPN 凭据由 Keychain 管理。WKWebView 使用独立内存会话，Cookie 快照进入加密连接库；LocalStorage/IndexedDB 不跨会话持久化。`privacy.hideConnectionAddresses` 与分屏布局偏好保存在应用私有 `UserDefaults`（见下文）。 |
| Android | 连接地址、偏好、启动令牌、导入的 WireGuard 配置、分屏排列偏好、远程更新已读通知键 | 地址和偏好保存在应用的 DataStore。令牌和 VPN 配置由 Android Keystore 支持的加密层保护。网页数据由 WebView 管理。分屏偏好与远程更新通知键保存在应用私有 `SharedPreferences`（见下文）。 |
| 桌面端 | 语言偏好和保存的远程连接 | macOS 使用 `~/Library/Application Support/DSH Desktop/`，Linux 使用 `$XDG_CONFIG_HOME/dsh-desktop/` 或 `~/.config/dsh-desktop/`。带令牌的配对链接保存在仅当前用户可读写的 `remote-connections/connections.json`，该文件本身为明文。 |
| `dshctl` | 网关设置、令牌摘要、用于会话与桌面令牌的本机密钥、DSH 更新状态与任务文件 | 默认目录为 `~/.dshctl/`，可用 `DSHCTL_STATE_DIR` 覆盖。更新相关文件见下文「远程 DSH 更新」。DeepSeek Harness 自身的数据目录由其配置决定，默认使用 `~/.dsh/`。 |

连接列表和状态栏只显示地址。配对二维码、复制的配对链接和 `dshctl token create` 的输出含真实访问令牌。需要撤销时，在服务所在机器使用 `dshctl token list` 查找对应 ID，再运行 `dshctl token revoke TOKEN_ID`。客户端的「移除连接」会删除本机保存的条目。

iOS 与 Android 的 HTTP 访问由每个连接的明文 HTTP 开关决定；开启后不限制 IP 段或域名后缀。HTTP 不加密传输内容。扫码只保存配置，不自动授予此权限；HTTPS 仍按系统信任验证证书。

iOS 与 Android 的普通文件下载均在应用内处理，拒绝跨 Origin 的下载重定向。Blob 下载只接收当前连接来源的消息。系统文件保存界面只接收文件内容，不接收登录 Cookie 或下载地址。iOS 临时副本使用独立目录和设备文件保护，保存、取消或会话释放后清理；异常退出的残留在后续准备下载时按 24 小时阈值清理。

iOS 的「隐藏后台预览」在应用离开前台时遮盖内容，不承诺阻止系统截屏。诊断复制只包含设备、系统、网络类型、隔离策略和连接数量。

设置里的更新检查访问本仓库公开的 GitHub Release 接口，不携带工作区 Cookie、启动令牌或连接信息。iOS 只展示发布说明，安装更新仍需重新签名。

## 隐藏连接地址

Android / iOS 的「设置 → 隐私 → 隐藏连接地址」默认关闭，开关状态保存在本机偏好（Android 为 DataStore 布尔键 `hide_connection_addresses`，iOS 为 `UserDefaults` 键 `privacy.hideConnectionAddresses`）。

开启后，连接主页的连接行、分屏主窗内嵌连接主页、连接详情（含 iPad/折叠屏宽屏详情）以及设置页显示的默认连接中，服务器地址都替换为固定长度的模糊占位圆点，真实 URL 不会作为可见文本、辅助文本或无障碍标签进入界面树，无障碍描述为「连接地址已隐藏」。Android 在设置加载完成前按隐藏处理，避免加载期间闪现地址；iOS 在隐藏状态下首页搜索也不匹配服务器地址。

连接名称一般按用户填写原样显示。早期扫码曾把主机名写入名称，这类仍等于 `host`、`host:port` 或完整地址的自动名称在隐藏地址时会改显示默认的 `DSH xxxxxx` 代号，不改写已保存的名称和编辑草稿。

例外：

- 编辑连接页始终显示真实地址，保存操作也使用真实地址。
- 「复制地址」动作始终把真实地址写入系统剪贴板，不受该开关影响。
- 分屏工作区顶部运行列表和「添加到分屏」选择器只显示连接名称，不显示服务器地址；旧的主机名自动名称在这些位置始终显示为默认代号，与开关无关。

首页标题栏（分屏主窗内嵌主页为列表上方）的「小眼睛」在开关开启时出现，点击后临时显示真实地址，再次点击恢复。临时显示只存在于页面内存，离开首页、进入后台、页面重建或重新开启隐藏开关时自动复位。

## 远程 DSH 更新

### 手机与网关的交互

手机只与自己已保存的连接地址对应的 `dshctl` 网关通信，不经过新增的中继或第三方服务。只有同时满足以下条件的连接才会被自动探测：已保存可用的启动令牌，并且连接地址为 HTTPS 或已明确开启该连接的明文 HTTP 授权。旧版网关、普通 DSH Web 地址、没有令牌或已撤销令牌的连接不发起更新请求。

自动探测（`GET <连接地址>/__dshctl/v1/dsh/update`）发生在首页出现、应用回到前台，以及保存的连接列表、地址、凭据或 HTTP 授权发生变化时；Android 在进入工作区期间只要应用仍在前台就继续轮询，iOS 在应用离开前台时暂停。请求直接发往所配置网关的同源控制路径，只把该连接的启动令牌放在内存中的 `Authorization: Bearer` 请求头里，不写日志、不拼入 URL、不携带 WebView Cookie，不跟随重定向，超时 5 秒；响应要求 JSON，401、404 或非协议响应按不支持静默处理。更新进行中会按退避间隔（Android 约 1–2 秒，iOS 约 1.5–5 秒）轮询同一接口获取任务阶段。

只有用户在确认对话框中确认后，手机才向同一地址发送 `POST /__dshctl/v1/dsh/update`（请求体为空对象 `{}`），目标版本由服务端按当前渠道最新版本决定，手机不能指定版本或降级。网关只接受设备 Bearer 令牌，拒绝 Cookie 会话与非同源请求。

手机端不持久化令牌副本或更新状态：Android 只在应用私有的 `SharedPreferences`（`remote_update_notices`）中保存「已关闭的结果提示」的不透明键（连接 ID 与任务 ID 或版本号，不含令牌、地址或错误摘要）；iOS 的远程更新状态只保存在内存中。

### 网关的版本查询

`dshctl` 网关在启动后立即、之后每 30 分钟在后台执行一次 `npm view @deepseek-ai/dsh versions --json`，向 npm registry 查询官方包的已发布版本列表以计算当前渠道的最新版本。查询不携带令牌、Cookie、连接地址或工作区数据，也不阻塞网关代理和 HTTP 响应；检查失败时保留上一次成功结果。

### 任务与日志落点

以下文件都位于 `dshctl` 状态目录（默认 `~/.dshctl/`，可用 `DSHCTL_STATE_DIR` 覆盖），仅当前用户可读写（新建文件权限 0600，原子替换），且不含令牌、Cookie、连接地址或完整 URL：

| 文件 | 内容 |
| --- | --- |
| `update-status.json` | 最近一次成功检查的缓存：`protocol`、`current`、`channel`、`latest`、`updateAvailable`、`checkedAt`。启动时会按实际运行版本校正。 |
| `update-job.json` | 最近一次远程更新任务：`id`、`state`、`target`、`previous`、`updated`、`restarted`、`error`、`startedAt`、`finishedAt`。终态保留下一次成功的 POST 覆盖。 |
| `runtime-switch.json` | 切换交接记录：实际运行路径、所选版本、监听地址、启动参数与目标版本，用于网关接管切换或回滚。 |
| `update-worker.log` | 独立更新 worker 的标准输出与错误。 |
| `dsh-install.lock`、`dsh-update-worker.lock`、`dsh-update-request.lock`、`switch.lock` | 安装、worker、请求与切换互斥锁。 |

新版本安装到状态目录下的 `runtimes/<版本>/`（由 `npm install` 获取官方 `@deepseek-ai/dsh` 包），不改写全局 npm 前缀；`runtime.json` 记录选中的运行时。

## 分屏布局偏好

分屏工作区只在本机偏好中保存连接 ID 与展示模式，不保存 URL、令牌、Cookie 或页面内容；页面状态仍依赖各会话自身的 WebView 与 Cookie 机制。

- Android：应用私有 `SharedPreferences` 文件 `workspace_split`，键为 `split_active`、`primary_profile_id`、`secondary_profile_ids`、`window_age_order`、`display_mode`（`split` / `fullscreen` / `list`）。退出分屏或阵列清空时清空该偏好。
- iOS：应用私有 `UserDefaults` 键 `workspace.split.enabled`、`workspace.split.primaryID`、`workspace.split.slotIDs`，记录是否处于分屏、主窗连接 ID 与三个槽位的连接 ID。

## 分享日志、截图或测试文件

报告问题时，用 `https://dsh.example.com:8443/` 代替真实地址，使用临时测试连接重新截图。检查画面中可见的地址、用户名、工作区名和配对码，随后检查文件元数据。日志和测试记录应移除 URL 中的令牌、Cookie、设备序列号、开发机绝对路径及内网拓扑细节。

本机签名配置、密钥、VPN 配置、连接数据和 DSH 运行目录应留在私人环境。准备公开源码和安装包时，分别按[发布说明](RELEASING.md)检查。
