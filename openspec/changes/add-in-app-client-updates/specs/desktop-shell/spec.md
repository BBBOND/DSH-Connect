# Spec Delta

## MODIFIED Requirements

### Requirement: 自更新检查与下载页

「关于 DSH Connect」SHALL 显示当前版本及手动检查。进入设置页自动检查且同一进程内 30 分钟不重复，手动检查立即执行。检查 MUST 使用 `dshctl self check --json`。只有远端版本严格更高且返回可信 HTTPS 发布页时 SHALL 显示新版。失败 MUST 区分 CLI 启动或退出失败、CLI 错误响应与解析失败。支持的 macOS 安装包 SHALL 提供应用内下载。Linux 或缺少匹配资产时 SHALL 提供可信发布说明与手工安装指引。

#### Scenario: 发现新版本
- **WHEN** CLI 返回严格更新的版本、可信发布页及匹配的 macOS 资产
- **THEN** 关于区块显示版本及下载入口；用户点击后在应用内下载

#### Scenario: 已是最新
- **WHEN** 远端版本等于或低于当前版本，或响应声明无更新
- **THEN** 显示「DSH Connect 已是最新版本」，不显示下载入口

#### Scenario: 自动检查节流
- **WHEN** 用户在 30 分钟内第二次进入设置页
- **THEN** 复用上次结果；手动点击检查则立即重新检查

#### Scenario: 下载页不可信
- **WHEN** 响应中的 `release_url` 不是无凭据的可信 HTTPS 地址
- **THEN** 检查按解析失败处理，不发起下载或浏览器跳转

#### Scenario: 检查失败
- **WHEN** CLI 无法启动、以非零状态退出，或输出不符合契约
- **THEN** 显示检查失败与具体分类，不显示发现新版本

#### Scenario: 手工安装渠道
- **WHEN** Linux 桌面或缺少匹配资产的 macOS 发现新版
- **THEN** 提供可信发布页及手工安装指引，不开启应用内替换

#### Scenario: 不自动替换应用
- **WHEN** 检查完成或安装包下载完成，用户尚未确认安装
- **THEN** 桌面端保持当前应用运行，不启动安装器或替换应用包

## ADDED Requirements

### Requirement: macOS 下载后确认并交接安装

macOS SHALL 在资产验证通过后提示用户确认安装，并显示安装器加载状态。当前交付范围只提供经校验的手工 Finder 安装交接，MUST NOT 由应用自动替换或重启应用包。应用 SHALL 以只读方式挂载对应 DMG，校验包身份、Developer ID Team、设计要求、嵌套 `dshctl`、版本、架构与装订后打开 Finder，并告知将应用拖入 Applications。桌面进程 SHALL 在 Finder 交接成功后正常退出，取消、备份失败、挂载失败或 Finder 无法打开时保留当前进程与应用。交接后 SHALL 保持磁盘映像可用直到复制完成并由用户推出。

#### Scenario: 手工交接成功
- **WHEN** 用户确认安装且已验证的 DMG 在 Finder 中成功打开
- **THEN** 桌面应用退出，Finder 提供拖入 Applications 的安装流程；用户完成复制后可推出磁盘映像

#### Scenario: 确认取消或交接失败
- **WHEN** 用户取消确认、目标包身份校验失败或 Finder 交接失败
- **THEN** 当前应用继续工作；安装状态显示取消或可恢复错误，不残留由本次失败持有的挂载

#### Scenario: 检查失败分类
- **WHEN** CLI 无法启动或非零退出、CLI 返回 `{"error":"…"}`，或成功退出但输出不符合契约
- **THEN** 分别显示启动/退出失败、CLI 错误响应、解析失败三类提示，不显示发现新版本

### Requirement: macOS 手工安装事务、旧版备份与恢复

macOS SHALL 在打开 Finder 交接前把当前已安装 `.app` 备份到应用私有 updates 目录，并在私有目录记录安装事务（目标版本、目标构建号、上一版本、备份路径、本次挂载设备与挂载点）。备份与事务记录 MUST 仅在 macOS 私有应用数据目录中，应用数据不因安装被删除。下一次启动 SHALL 用实际运行版本核对事务目标：达到目标版本才标记已更新并清理待安装候选/事务；未达到时 SHALL 保留候选与旧版备份并允许重试打开安装器。旧版备份 SHALL 保留到下一次升级覆盖或用户手动删除，设置页 SHALL 提供在 Finder 中显示备份的操作和恢复步骤。应用 MUST NOT 在仍被挂载时删除对应 DMG，并 SHALL 只清理未被挂载的空挂载目录。

#### Scenario: 交接前备份与事务记录
- **WHEN** 用户确认安装且候选 DMG 校验通过
- **THEN** 应用先备份当前已安装应用并写入安装事务，再只读挂载并打开 Finder；备份失败时停止交接且不修改当前应用

#### Scenario: 新版启动核对与清理
- **WHEN** 用户把新版本拖入 Applications 后启动新版
- **THEN** 应用读取实际运行版本与事务目标核对，成功后显示已更新并清理待安装候选与事务；旧版备份保留并可在 Finder 中显示

#### Scenario: 新版异常或安装未完成
- **WHEN** 用户未完成复制，或新版本启动异常需要回退
- **THEN** 原候选与旧版备份仍保留；用户可重试打开安装器，或在 Finder 中显示旧版备份并拖回 Applications 恢复，按文档步骤重新安装已验证旧版

#### Scenario: 挂载与清理
- **WHEN** 清理过期候选或启动对账时磁盘映像仍被挂载
- **THEN** 保留该 DMG 与挂载目录，不删除底层镜像；推出后下一轮清理再删除过期文件与空挂载目录

#### Scenario: 签名 Team 与工具不可用
- **WHEN** 发行构建固定了 `DSH_EXPECTED_TEAM_ID`，或当前安装为未固定 Team 的 ad-hoc 构建
- **THEN** 候选应用与嵌套 `dshctl` 的 Team/designated requirement 必须与固定 Team 一致；未固定 Team 时只允许同 Team 升级，ad-hoc 跨 Team 迁移 fail-closed 并提示手工安装。缺少 `stapler` 等校验工具时显示工具缺失错误，不误报为未公证
