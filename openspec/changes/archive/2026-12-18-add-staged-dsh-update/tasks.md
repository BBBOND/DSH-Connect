# Tasks

## 1. CLI 运行时管理

- [x] 1.1 state 增加 `runtime.json`（`ActiveDsh { version, binary }`）的读写与清除。验证：`manage::tests` 覆盖往返与清除；`cargo test --manifest-path cli/Cargo.toml` 通过
- [x] 1.2 `stage_runtime` 安装到 staging → 校验 → rename 到 `runtimes/<version>`；同版本可复用。验证：假 npm/假 DSH 端到端脚本完成 0.2.0 安装
- [x] 1.3 `effective_dsh_bin` 优先级：显式 > 选中运行时 > PATH。验证：`explicit_binary_wins_over_the_selected_runtime`、`without_a_selected_runtime_falls_back_to_path_dsh`

## 2. update 命令

- [x] 2.1 `dshctl dsh update [version] [--json]`：解析目标（参数或 npm latest）→ 预装 → 停 → 选中 → 起。验证：`cli/tests/update_runtime.py` 断言版本、listen 不变、json 报告
- [x] 2.2 失败回滚：新版本启动失败时恢复旧 `runtime.json` 并重启旧版本。验证：端到端脚本用 `FAKE_DSH_FAIL_VERSION=0.9.0` 触发并断言 `status` 仍为 0.2.0
- [x] 2.3 幂等：目标已运行/已选中时不重启。验证：端到端重复 update 返回 `updated:false`
- [x] 2.4 `dsh install` 改走运行时目录且要求服务已停止。验证：端到端 `install` 在运行时失败、停止后成功并启动生效
- [x] 2.5 并发保护：`dsh-install.lock` 非阻塞互斥。验证：代码审查；安装锁由 install/update 共同获取

## 3. 桌面端

- [x] 3.1 `Work::Update` 调用 `dshctl dsh update <version> --json` 并刷新快照；失败也刷新。验证：`cargo check/test --manifest-path desktop/Cargo.toml` 通过
- [x] 3.2 更新页新增「更新」按钮（`update-dsh`），目标为当前渠道最新版本；已是最新不显示，busy 时禁用；提示文案说明会自动重启。验证：代码审查 + 桌面端编译通过

## 4. 文档与 CI

- [x] 4.1 更新 `cli/README.md`、`desktop/README.md`、`CHANGELOG.md`。验证：文档描述与实现一致
- [x] 4.2 `rust.yml` 增加 `python3 cli/tests/update_runtime.py cli/target/debug/dshctl`。验证：本地运行脚本通过
