# xattr 0.2.3（本地补丁）

这是 crates.io 上 [xattr 0.2.3](https://crates.io/crates/xattr/0.2.3) 的原样副本，只改了一处，用于让桌面端在 Linux 上可以构建。

## 为什么需要补丁

上游 0.2.3 在 `src/sys/mod.rs` 里对**所有**支持的平台都写：

```rust
pub const ENOATTR: ::libc::c_int = ::libc::ENOATTR;
```

但 Linux 与 Android 的 `libc` 不提供 `ENOATTR`（「扩展属性不存在」在这两个平台是 `ENODATA`），所以在 Linux 上编译会报：

```
error[E0425]: cannot find value `ENOATTR` in crate `::libc`
```

这条依赖链是 `gpui 0.2.2 → gpui_http_client → zed-async-tar → xattr 0.2.3`，本项目不能只靠升级 `xattr` 解决（`zed-async-tar` 要求 `^0.2`）。因此用 `desktop/Cargo.toml` 的 `[patch.crates-io]` 指向本目录。

## 改了什么

`src/sys/mod.rs` 新增平台相关的常量，并把宏里的取值改为引用它：

- Linux / Android：`libc::ENODATA`
- macOS / BSD：仍是 `libc::ENOATTR`

macOS 行为与上游完全一致。

## 来源与许可

- 上游：https://github.com/Stebalien/xattr，版本 0.2.3
- 许可：MIT / Apache-2.0（见同目录 `LICENSE-MIT` 与 `LICENSE-APACHE`）

当 `zed-async-tar` 升级到使用 `xattr` 1.x 后，本目录与 `desktop/Cargo.toml` 中的 `[patch.crates-io]` 都可以删除。