# Spec Delta

## MODIFIED Requirements

### Requirement: 原子替换与 .app 保护

在允许二进制自更新的安装环境，替换前 MUST 确认当前可执行文件是普通文件。替换 SHALL 在目标同目录创建 `.dshctl-update-*` 临时文件、写入新内容并 fsync、沿用原权限（`0o7777` 掩码内）、再 rename 覆盖目标。目标路径任一组件以 `.app` 结尾（大小写不敏感）时 MUST 拒绝替换，并提示改用 DMG 或桌面端更新。成功执行 `self update --json` SHALL 在状态字段之外输出布尔字段 `updated`。镜像管理模式 MUST 在获取更新资产或写文件前拒绝自替换并提示替换镜像。

#### Scenario: 替换并保留权限
- **WHEN** 非镜像管理模式下校验通过且目标不在 `.app` 内
- **THEN** 命令用新二进制原子替换目标，并保留原文件权限

#### Scenario: 拒绝 .app 内的二进制
- **WHEN** 当前 `dshctl` 位于 `Something.app/Contents/MacOS/`
- **THEN** 命令拒绝替换并提示下载新版 DMG 或通过桌面端更新

#### Scenario: 目标不是普通文件
- **WHEN** 当前可执行文件路径不是普通文件
- **THEN** 命令拒绝替换并提示重新安装

#### Scenario: JSON 报告 updated
- **WHEN** 用户成功执行 `self update --json`
- **THEN** 输出包含 `current`、`latest`、`available`、`release_url`、`assets` 与 `updated`

#### Scenario: 镜像管理模式调用 self update
- **WHEN** 在发行镜像内执行 `dshctl self update`
- **THEN** 命令在联网和写盘前以非零状态拒绝并提示更新方法，版本检查命令仍可显式调用

## ADDED Requirements

### Requirement: 容器中的本地运行时管理边界

用发行镜像管理的容器 SHALL 只使用镜像指定的 DSH 运行时。容器内的 `dsh install`、`dsh update` 和内部 worker MUST 拒绝修改运行时，包括旧的可写状态卷指向其他运行时时。查看 `dsh version`、管理令牌和读取服务状态 SHALL 可用。网关启停 SHALL 由容器生命周期管理。

#### Scenario: 尝试在容器内安装或切换运行时
- **WHEN** 管理员在发行镜像内运行 `dsh install` 或 `dsh update`
- **THEN** 命令拒绝并提示通过更新镜像切换 DSH 版本，原运行时选择、监听进程和持久化数据不变

#### Scenario: 状态目录包含旧运行时选择
- **WHEN** 从旧宿主导入含 `runtime.json` 的状态目录并启动发行镜像
- **THEN** 网关使用镜像固定运行时，不执行卷内引用的二进制，可继续管理原配对状态
