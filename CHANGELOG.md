# 更新日志

本项目的用户可见变更记录在此；格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)。

## [0.6.15] - 2026-12-06

### Android
- 完成 Smartisan 风格界面、主题色与深色模式适配
- 移除原生 HTTP 用户名/密码认证：WebView 认证挑战一律拒绝，保留 DSH Token、Cookie 与网页表单登录
- HTTP 密码挑战不再触发已保存启动令牌的自动恢复；普通 401 与 Bearer 挑战仍保留单次恢复
- Blob 下载改用同源 WebMessage 桥，要求 `WEB_MESSAGE_LISTENER` 与 `DOCUMENT_START_SCRIPT`；不再回退外部浏览器
- 原生下载不再提交 HTTP 密码凭据；保留 Cookie、逐跳同源校验与失败文件清理
- 文件打开缓存使用独立目录，避免同名文件旧 URI 读到新内容；补充文件名边界处理

### 桌面端
- 接入 Smartisan 风格管理界面与 5 种主题色
- 工作区使用原生标题栏，刷新入口移至「视图 → 刷新页面」（⌘R）
- 拦截工作区输入框中的控制字符，避免误插入不可见字符

### 文档
- README 增加 45 秒演示视频入口、当前 Smartisan 界面截图与居中的应用图标
- 同步更新 Android 安全边界、下载与验证说明

## [0.6.14] - 2026-12-04

### 首次公开发布

- 源码以 MIT 许可公开：iOS、Android、macOS/Linux 桌面端与 `dshctl`
- 提供可直接安装的包：Android APK、macOS Universal DMG、Linux x86_64/aarch64 tar.gz、独立 `dshctl` 包
- iOS 需要开发者签名，仓库只提供源码与构建说明，不提供预编译安装包
- 四个组件的版本号统一为 0.6.14（此前桌面端为 0.1.15、CLI 为 0.1.0、iOS 为 1.0）
- 0.6.13 是内部迭代版本，未对外发布

### 检查更新（新增）

- 桌面端：设置页「关于 DSH Connect」显示当前版本，可手动检查，进入设置时按 30 分钟节流自动检查
- Android：设置页「关于 → 版本更新」显示当前版本与检查结果，发现新版可直接打开 APK 下载页
- `dshctl self check` / `dshctl self update`：检查并可自助替换二进制，带 SHA-256 校验
- 更新源为本仓库的 GitHub Release；版本探测优先走网页跳转，不消耗 GitHub API 配额，
  API 仅作兜底（可用 `GH_TOKEN`/`GITHUB_TOKEN` 提高配额）
- iOS 不提供自更新：安装包需要开发者签名，无法在应用内替换

### `dshctl`（新增）

- 单独发布 CLI 安装包：macOS Universal、Linux x86_64、Linux aarch64
- `self update` 拒绝替换位于 `.app` 包内的二进制，避免破坏 macOS 应用签名

### Android
- 下载结果提示改为底部 Material Snackbar，不再遮挡状态栏
- 连接列表点击水波纹按卡片圆角裁剪
- 半折叠双栏改为等宽并避让折痕；大字号提高最小栏宽
- VPN 路线探测支持双栈任一地址可达；隧道退出清理更可靠

### iOS
- WireGuard 配置按连接隔离，旧配置自动迁移
- 编辑页只有草稿有改动时才隐藏系统返回按钮，无改动时交还系统返回手势

## [0.6.12] - 2026-12-02

### Android / iOS
- 支持 DSH Web 的 blob 下载：网页生成的文件可直接保存到本机
  （Android 走 SAF，iOS 走「存储到文件」），单文件上限 64 MB
- 修复换服务器时旧令牌可能被静默沿用的问题

## 更早版本

0.6.x 早期版本与 0.1.x 桌面端的变更记录在发布包附带的说明中。
