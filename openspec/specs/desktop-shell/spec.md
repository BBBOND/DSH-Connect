# desktop-shell Specification

## Purpose
定义 DSH Connect 桌面端（GPUI + 系统 WebView）壳层的已交付行为：本机 DSH 服务管理、托盘与窗口生命周期、工作区承载、设备配对、远程连接、语言与外观、登录项、自更新入口与安全边界。桌面端只做壳层：服务动作由 `dshctl` 执行，DSH Web 只在工作区 WebView 中加载，不改变 DSH Web、CLI 或移动端的协议。

## Requirements
### Requirement: 本机 DSH 服务启停与状态

桌面端 SHALL 通过 `dshctl` 提供本机 DSH 服务的启动与停止操作，并在管理页显示运行状态、网关监听地址、DSH Web 上游地址与 DSH 版本。状态 MUST 以 `dshctl status --json` 与 `dshctl dsh version` 的结果为准；桌面端 MUST NOT 自行持有 DSH 进程，也 MUST NOT 在本地维护第二份服务状态。

#### Scenario: 启动与停止本机服务
- **WHEN** 用户点击「启动 DSH」或「停止 DSH」
- **THEN** 桌面端调用 `dshctl start` 或 `dshctl stop`，随后重新读取状态并更新运行指示、按钮与监听地址

#### Scenario: 识别外部启动的服务
- **WHEN** DSH 已由 CLI 启动，用户在桌面端刷新
- **THEN** 管理页显示运行中，并展示该服务的网关监听地址与 DSH 版本

#### Scenario: 服务操作失败
- **WHEN** `dshctl` 以非零状态退出
- **THEN** 桌面端显示错误信息，且不把状态改成成功或隐藏仍在运行的服务

### Requirement: 监听地址切换与重启提示

设置页 SHALL 在仅本机监听 `127.0.0.1` 与所有 IPv4 网卡监听 `0.0.0.0` 之间切换。保存 MUST 通过 `dshctl gateway listen local` 或 `dshctl gateway listen all`，且 MUST 保留端口与网关其余设置。当已保存的监听地址与运行中服务实际监听地址不同时，界面 MUST 显示重启提示；重启 MUST 由用户显式触发，桌面端 MUST NOT 自动重启服务。

#### Scenario: 运行中切换监听地址
- **WHEN** 服务运行在 `127.0.0.1`，用户开启「对外开放」
- **THEN** 桌面端保存 `0.0.0.0` 监听设置，并显示「重启 DSH 以应用」，但不自动重启

#### Scenario: 用户确认重启
- **WHEN** 用户点击重启提示中的操作
- **THEN** 桌面端先停止再启动 DSH，刷新后显示新的实际监听地址；启动失败时保留错误信息与可重试入口

#### Scenario: 停止状态切换监听地址
- **WHEN** 服务已停止，用户切换监听地址
- **THEN** 设置被保存，界面显示已保存的监听地址，不显示运行中重启提示；下次启动使用该设置

#### Scenario: 无法读取监听设置
- **WHEN** `dshctl gateway listen` 没有返回可用的监听地址
- **THEN** 桌面端显示「无法读取监听设置」，不显示一个可操作但状态未知的开关

### Requirement: 外部访问地址编辑

管理页 SHALL 显示手动设置的外部访问地址与服务上报的网络地址，并对重复地址去重。编辑框 MUST 预填当前值；保存值 MUST 是 HTTP(S) 根地址，MUST 有 scheme 与 host，MUST NOT 含 userInfo、路径（除 `/`）、查询参数或 fragment；空输入 MUST 清除手动地址。保存 MUST 调用 `dshctl gateway address URL`，清除 MUST 调用 `dshctl gateway address --clear`。

#### Scenario: 保存反向代理地址
- **WHEN** 用户输入 `https://dsh.example.com:8443/` 并保存
- **THEN** 桌面端保存该地址，工作区外部地址列表显示它，并可用于配对

#### Scenario: 拒绝带凭据或路径的地址
- **WHEN** 用户输入 `https://admin@dsh.example.com/`、`https://dsh.example.com/dsh/` 或带查询串的地址
- **THEN** 保存被拒绝，界面提示输入 HTTP(S) 根地址，原有地址不变

#### Scenario: 清空手动地址
- **WHEN** 用户清空编辑框并保存
- **THEN** 桌面端删除手动地址，列表只保留服务上报的网络地址或显示「未配置」

### Requirement: DSH 版本浏览、安装与回退

更新页 SHALL 按 Stable、RC、Beta、Alpha、Other 五个渠道展示 DSH 版本，每页最多 6 个，并显示已安装版本与当前渠道最新版本。安装 MUST 仅在服务停止时可用；用户 MUST 二次确认后才调用 `dshctl dsh install VERSION`。安装任意已发布版本（包括低于当前版本的版本）SHALL 都可用于切换或回退，桌面端 MUST NOT 只允许升级。安装完成后 MUST 重新读取已安装版本。

#### Scenario: 服务运行时禁止安装
- **WHEN** 服务正在运行，用户查看版本历史
- **THEN** 安装操作不可用，界面提示先停止 DSH；桌面端不发起安装命令

#### Scenario: 安装指定版本
- **WHEN** 服务已停止，用户选择某个版本并确认安装
- **THEN** 桌面端调用 `dshctl dsh install VERSION`，成功后已安装版本变为该版本

#### Scenario: 回退到旧版本
- **WHEN** 用户选择低于当前版本的已发布版本并确认
- **THEN** 桌面端执行安装，不回退或拒绝该选择；完成后显示旧版本为已安装

#### Scenario: 渠道与分页
- **WHEN** 用户切换渠道或翻页
- **THEN** 列表只显示该渠道的版本，每页最多 6 个，页码与「上一页 / 下一页」状态同步

### Requirement: 状态栏菜单与窗口生命周期

桌面端 SHALL 提供状态栏/托盘菜单，至少包含打开管理页、打开工作区、远程连接子菜单与退出。macOS 关闭最后一个窗口后 MUST 保持应用运行并保留状态栏图标，Dock 图标 SHALL 隐藏；从状态栏重新打开管理页或工作区时 MUST 恢复 Dock 图标与窗口。关闭窗口 MUST NOT 停止 DSH；只有菜单或托盘的退出操作 SHALL 退出桌面端。从状态栏打开工作区时，若服务未运行 SHALL 先启动服务；已有同一工作区窗口 SHALL 被聚焦而不是重复创建。

#### Scenario: 关闭最后一个窗口
- **WHEN** 用户在 macOS 关闭管理窗口和所有工作区窗口
- **THEN** 应用继续运行，状态栏图标保留，Dock 图标隐藏

#### Scenario: 从状态栏重新打开
- **WHEN** 用户点击状态栏的「打开 DSH Connect」或「打开工作区」
- **THEN** 应用恢复 Dock 图标并显示对应窗口；工作区已存在时聚焦原窗口

#### Scenario: 打开工作区时服务未运行
- **WHEN** 用户从状态栏选择「打开工作区」且 DSH 已停止
- **THEN** 桌面端先执行 `dshctl start`，再签发工作区链接并打开窗口

#### Scenario: 关闭窗口与退出应用
- **WHEN** 用户关闭窗口，或从菜单/状态栏退出应用
- **THEN** 关闭窗口不停止 DSH；退出桌面端也不停止由 CLI 启动的服务，服务仍可用 `dshctl status` 查询

### Requirement: 工作区窗口与导航边界

桌面端 SHALL 在独立窗口中承载 DSH Web，标题显示本地化的「DSH Connect 工作区」（English 下为「DSH Connect Workspace」），远程连接时追加网关 origin。启动地址 MUST 为 HTTP(S)、有 host、无 userInfo、无 fragment，且长度不超过 8192 字节。工作区 MUST 只允许精确同源导航；跨源、`blob:` 等非 HTTP(S) 地址与任何新窗口请求 MUST 被拒绝。工作区窗口的关闭 MUST NOT 影响管理窗口或本机服务。

#### Scenario: 同源页面内导航
- **WHEN** 用户在 `http://127.0.0.1:8048/` 的工作区中打开同源页面链接
- **THEN** 导航在工作区内完成，不新开窗口

#### Scenario: 拒绝跨源导航
- **WHEN** 页面尝试导航到不同端口、不同 scheme 或其他主机
- **THEN** 导航被阻止，工作区停留在原页面，不把请求交给系统浏览器

#### Scenario: 拒绝新窗口
- **WHEN** 页面调用 `window.open` 或使用 `target="_blank"` 链接
- **THEN** 桌面端拒绝创建新窗口，不打开外部浏览器

#### Scenario: 刷新当前页面
- **WHEN** 用户在 macOS 选择「视图 → 刷新页面」或按 ⌘R
- **THEN** 当前工作区页面重新加载，窗口与同源限制保持不变

#### Scenario: 复用同一工作区
- **WHEN** 用户再次打开同一受管工作区，或再次打开同一 origin 的同一远程连接
- **THEN** 桌面端聚焦已有窗口，不创建重复窗口；不同连接即使 origin 相同也各自独立

### Requirement: 输入守卫不修改页面内容

工作区注入的输入守卫 MUST 只取消包含被禁用字符的输入事件，MUST NOT 读取或写入页面 DOM、修改输入框 `value`、改写文本节点或选区，也 MUST NOT 补发合成事件。正常按键名、Tab、换行与输入法组合输入 MUST 保持原有行为。被禁用字符的完整范围由桌面输入能力定义，本能力只约束「只取消事件、不改页面内容」。

#### Scenario: 命中守卫
- **WHEN** 一次输入包含被禁用的函数键码或控制字符
- **THEN** 只取消这一次输入，页面的 DOM、编辑器模型与撤销栈与拦截前一致

#### Scenario: 正常输入不受影响
- **WHEN** 用户输入中英文、按 Backspace/Delete、按方向键或使用输入法组合
- **THEN** 字符、光标与撤销行为按编辑器原有语义变化，不因守卫被吞掉

#### Scenario: 守卫源码审查
- **WHEN** 审查注入脚本与 Rust 侧生成逻辑
- **THEN** 脚本不包含 `document.`、`execCommand`、`dispatchEvent`、`innerHTML`、`textContent`、`.value`、`getSelection` 等页面读写调用

### Requirement: 设备配对

设备配对面板 SHALL 仅在网关监听 `0.0.0.0` 且服务报告至少一个可被其他设备访问的地址时生成配对码。地址列表 MUST 排除 loopback、localhost、通配符、未指定、组播与广播地址。用户选定地址后，桌面端 SHALL 调用 `dshctl token create "Device pairing" --url ADDRESS --json` 为单台设备签发令牌，渲染二维码，并提供复制配对链接。若令牌已签发但二维码生成失败，MUST 撤销该令牌。对外开放未生效时，面板 MUST 提示先在设置中开启并重启 DSH，MUST NOT 生成配对码。

#### Scenario: 同一局域网自动选地址
- **WHEN** 服务监听 `0.0.0.0` 且只上报一个可访问的局域网地址
- **THEN** 桌面端自动为该地址签发配对令牌并显示二维码

#### Scenario: 多个地址由用户选择
- **WHEN** 服务上报多个可访问地址
- **THEN** 面板列出这些地址，用户选择后才生成二维码；界面不列出 loopback 或 localhost

#### Scenario: 复制配对链接
- **WHEN** 用户点击「复制配对链接」
- **THEN** 剪贴板得到 `dshctl token create` 返回的带令牌 URL，内容与该二维码一致

#### Scenario: 对外开放未生效
- **WHEN** 服务监听 `127.0.0.1`，或已保存 `0.0.0.0` 但尚未重启
- **THEN** 面板显示对应的开启/重启提示，不签发令牌、不显示二维码

#### Scenario: 服务停止或地址失效
- **WHEN** 服务停止，或当前二维码对应地址不再出现在服务上报地址中
- **THEN** 配对状态回到选择地址或隐藏，不继续展示失效的二维码

### Requirement: 远程连接管理

连接页 SHALL 列出已保存连接，只显示网关地址，MUST NOT 在列表中显示令牌。添加连接 MUST 接受配对链接或不含令牌的 HTTP(S) 根地址；编辑已保存连接 SHALL 通过再次添加同一网关的新配对链接完成，并 MUST 更新该连接的令牌，且列表中该网关仍只有一条记录；删除 MUST 二次确认后移除本机保存。连接 MUST 持久化并在重启后恢复，状态栏的远程连接子菜单 MUST 同步。

连接地址 MUST 为 HTTP(S) 根地址（路径只能是 `/`），MUST NOT 含 userInfo、fragment、通配符域名、0 端口、未指定/组播/广播地址；查询串 MUST 为空或只含一个非空 `token` 参数；长度 MUST 不超过 8192 字节，且 MUST 拒绝控制字符、空白、反斜杠与非法百分号编码。

#### Scenario: 用配对链接添加连接
- **WHEN** 用户粘贴 `https://gateway.example.org:8443/?token=example-token`
- **THEN** 列表新增一条连接，只显示 `https://gateway.example.org:8443/`；打开工作区时使用保存的令牌

#### Scenario: 更新同一网关的令牌
- **WHEN** 用户再次添加同一网关、不同令牌的配对链接
- **THEN** 桌面端替换该连接的令牌与工作区 ID，列表仍只有一条该网关记录，状态栏子菜单同步

#### Scenario: 删除连接
- **WHEN** 用户点击移除并在二次确认中确认
- **THEN** 该连接从列表、状态栏子菜单与本机存储中删除；取消确认时不删除

#### Scenario: 拒绝非法连接地址
- **WHEN** 用户输入带路径、fragment、userInfo、通配符或重复查询参数的地址
- **THEN** 添加被拒绝并显示错误，已保存的连接列表不变

#### Scenario: 读取损坏的连接文件
- **WHEN** 连接文件包含非法链接、重复 ID/地址或权限不符
- **THEN** 桌面端报告连接错误，不静默丢弃或覆盖原文件

### Requirement: 语言、主题与登录时启动

设置页 SHALL 提供界面语言（跟随系统、简体中文、English）、5 种主题色与 macOS 登录时启动开关。语言 MUST 默认跟随系统，选择 MUST 持久化；切换后 MUST 更新管理界面、macOS 原生菜单、状态栏文案与工作区窗口标题，MUST NOT 改变 DSH Web 自身的语言。主题色选择 MUST 写入 `accent.json` 并在重启后保留，浅色/深色调色板 MUST 跟随窗口外观。登录时启动 MUST 使用系统登录项，并在系统要求批准时提供打开「系统设置」的入口；不可用时 MUST 显示说明，MUST NOT 把开关显示为已启用。

#### Scenario: 切换界面语言
- **WHEN** 用户选择「English」或「简体中文」
- **THEN** 桌面端保存语言偏好并立即更新管理界面、原生菜单、状态栏和工作区标题；DSH Web 页面内容语言不变

#### Scenario: 主题色持久化
- **WHEN** 用户选择锤子蓝、锤子红、暖棕、暮紫或松绿之一
- **THEN** 选择写入 `accent.json`，主按钮、选中行与链接使用该强调色，重启后仍保留

#### Scenario: 登录项等待批准
- **WHEN** 系统把登录项状态报告为需要批准
- **THEN** 设置页显示「请在系统设置中允许此登录项」并提供打开系统设置的按钮，不声称已启用

#### Scenario: 登录项不可用
- **WHEN** 应用未安装为 `.app` 或系统版本低于 macOS 13
- **THEN** 设置页显示不可用说明，开关不显示为已启用

#### Scenario: 浅色与深色外观
- **WHEN** 系统外观在浅色与深色之间切换
- **THEN** 管理界面使用对应的 Smartisan 调色板，主题色与布局不变

### Requirement: Smartisan 桌面视觉与原生标题栏

macOS 上管理窗口 SHALL 使用透明标题栏，内容延伸到窗口顶部，红绿灯悬浮在侧栏上方；工作区窗口 MUST 使用原生标题栏（Linux 使用桌面环境的窗口装饰）。管理界面 MUST 使用 Smartisan 桌面 token：列表行高 44、按钮高 36、文字按钮高 30、卡片圆角 10、按钮圆角 8；布尔状态 MUST 使用开关而不是一对互斥按钮。正文与背景、次级文字与背景、主按钮文字与强调色 MUST 满足对应的可读性下限。

#### Scenario: 管理窗口标题栏
- **WHEN** 用户打开管理窗口
- **THEN** 侧栏顶部留出红绿灯空间，内容延伸到窗口顶部，窗口可正常拖动和缩放

#### Scenario: 工作区标题栏
- **WHEN** 用户打开工作区窗口
- **THEN** 使用 macOS 原生标题栏与系统红绿灯行为，不叠加自绘拖动层

#### Scenario: 可读性回归
- **WHEN** 运行桌面端调色板测试
- **THEN** 正文/背景对比度不低于 7:1，次级文字/背景不低于 3.8:1，主按钮文字/强调色不低于 3:1

### Requirement: 自更新检查与下载页

「关于 DSH Connect」SHALL 显示当前版本并提供手动检查。进入设置页时 SHALL 自动检查；同一进程内 30 分钟内 MUST NOT 重复自动检查，手动检查 MUST 立即执行。检查 MUST 使用 `dshctl self check --json`，只有远端版本严格高于当前版本且返回安全 HTTPS 下载页时才 SHALL 提示新版本；否则 SHALL 显示已是最新或失败。发现新版本 MUST 只提供「打开下载页」，桌面端 MUST NOT 下载、解包或替换 `.app`。失败 MUST 显示通用失败提示并附带具体原因，且 MUST 区分 `dshctl` 启动/退出失败、CLI 返回的错误响应与响应解析失败三种来源。

#### Scenario: 发现新版本
- **WHEN** `dshctl self check --json` 返回严格更新的版本与 HTTPS 下载页
- **THEN** 关于区块显示新版本号与「打开下载页」，点击后用系统浏览器打开该页

#### Scenario: 已是最新
- **WHEN** 远端版本等于或低于当前版本，或响应声明无更新
- **THEN** 显示「DSH Connect 已是最新版本」，不显示下载入口

#### Scenario: 自动检查节流
- **WHEN** 用户在 30 分钟内第二次进入设置页
- **THEN** 桌面端复用上次结果，不重复启动检查；手动点击检查则立即重新检查

#### Scenario: 下载页不可信
- **WHEN** 响应中的 `release_url` 不是无凭据的 HTTPS 地址
- **THEN** 该响应按解析失败处理，不显示下载入口，也不把地址交给系统浏览器

#### Scenario: 检查失败
- **WHEN** `dshctl` 无法启动、以非零状态退出，或输出不符合契约
- **THEN** 显示「检查更新失败，请重试。」与具体原因，不显示「发现新版本」

#### Scenario: 不自动替换应用
- **WHEN** 用户点击「打开下载页」
- **THEN** 桌面端只打开系统浏览器；不下载文件、不解包、不修改正在运行的 `.app`

### Requirement: 安全边界

桌面端 MUST 以拒绝为默认：工作区启动地址只接受 HTTP(S)、有 host、无 userInfo、无 fragment 且不超过 8192 字节；导航 MUST 精确同源；新窗口请求 MUST 全部拒绝。桌面端 MUST NOT 忽略 TLS 证书错误，也 MUST NOT 提供全局或按地址的「继续访问」开关；证书失败时导航 MUST 中止。外部访问地址与远程连接 MUST 按根地址规则校验；远程连接存储 MUST 位于仅当前用户可访问的目录/文件（目录 0700、文件 0600），并 MUST 拒绝符号链接。自更新下载页 MUST 只接受无凭据的 HTTPS 地址。

#### Scenario: 跨源导航被拒绝
- **WHEN** 工作区页面导航到不同 origin 或带 userInfo 的地址
- **THEN** 导航被阻止，桌面端不放宽同源判断

#### Scenario: TLS 证书失败
- **WHEN** 网关使用无效、自签名或过期证书
- **THEN** 工作区导航按 WebView 默认行为中止；桌面端不显示忽略证书的入口，也不自动继续

#### Scenario: 连接存储被替换
- **WHEN** `remote-connections` 目录或 `connections.json` 是符号链接，或权限不是 0700/0600
- **THEN** 读取与写入都失败，桌面端报告连接错误，不跟随链接写入

#### Scenario: 不安全的下载地址
- **WHEN** 自更新响应返回 `http://`、`file://` 或含凭据的下载页
- **THEN** 桌面端拒绝该地址，不打开浏览器

