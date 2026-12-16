# Proposal

## Why

DSH 发布频繁，目前升级需要先停止 DSH、再 `dshctl dsh install`、再启动。把三步合成一个按钮时，不能把 `npm install` 放进停机窗口：实测把 `@deepseek-ai/dsh@0.3.0-rc.3` 装到独立目录约需 370 秒、751 MB，用户会断线数分钟。需要把"下载安装"挪到旧服务仍可用的时间，切换只保留一次短暂重启。

## What Changes

- CLI 新增 `dshctl dsh update [version] [--json]`：服务运行时先把目标版本安装到 `~/.dshctl/runtimes/<version>/`（`npm install --prefix`，不碰全局 npm 前缀），校验 `dsh --version` 后停止网关、选中新运行时并启动；新版本启动失败自动切回原运行时重启。
- `dshctl dsh install <version>` 改为安装到同一运行时目录并选中（仍需服务已停止），不再改写全局 npm 前缀。
- `dshctl` 解析生效二进制：显式 `--dsh-bin`/`DSHCTL_DSH_BIN` 优先，其次选中的运行时，否则 PATH 上的 `dsh`；`dsh version`、`start`、`serve` 统一使用它。
- 桌面端「DSH 更新」页新增「更新」按钮，目标是当前渠道最新版本；点击直接调用上面的 CLI 命令，安装期间旧服务继续可用，切换后刷新版本与状态。逐版本「安装」保留（仍需先停止）。
- 新增假 npm / 假 DSH 的端到端测试，覆盖 staging、切换、幂等、回滚、安装需停服务；接入 Rust CI 工作流。

## Capabilities

### New Capabilities

- `staged-dsh-update`: 在服务运行期间预装新版本、短暂切换并失败回滚的升级行为，以及桌面端与 CLI 的入口。

### Modified Capabilities

（无 —— 既有 `cli-gateway` / `desktop-shell` 规范中的安装流程描述由本能力补充。）

## Impact

- `cli/src/main.rs`、`cli/src/state.rs`、新增 `cli/src/manage.rs`、新增 `cli/tests/update_runtime.py`。
- `desktop/src/main.rs`、`desktop/src/dashboard.rs`。
- `cli/README.md`、`desktop/README.md`、`CHANGELOG.md`、`.github/workflows/rust.yml`。
- 不改变 DSH Web 本身；升级后网关监听地址与已发布 URL 保持不变。
