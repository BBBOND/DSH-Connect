# Tasks

## 1. 仓库基线与共享约定

- [x] 1.1 初始化仓库结构：`ios/`、`android/`、`docs/shared/`、`README.md`、`.gitignore`，完成首次提交。验证：目录齐备，`git log` 有初始提交且工作区干净
- [x] 1.2 编写 `docs/shared/`：token URL 解析/组装规则、校验错误分类表（六类）与文案映射、启动路由状态机、失效判定信号说明。验证：文档覆盖五个能力 specs 中的全部 Scenario 关键词，可据此对照双端实现

## 2. iOS 可编译基座（SwiftUI）

- [x] 2.1 用 XcodeGen 建 `project.yml` 与 SwiftUI App 入口（iOS 17+），模拟器编译运行。验证：`xcodebuild -scheme DSHApp -destination 'platform=iOS Simulator,name=iPhone 16' build` 成功，模拟器启动显示 debug 信息页
- [x] 2.2 搭 NavigationStack 占位路由：绑定页、连接列表页、WebView 占位页。验证：模拟器内三页可互相导航

## 3. Android 可编译基座（Kotlin Compose）

- [x] 3.1 建立官方 Compose 模板工程（Gradle Kotlin DSL + Version Catalog，minSdk 26）。验证：`./gradlew :app:assembleDebug` 成功，模拟器安装启动显示 debug 信息页
- [x] 3.2 搭 Compose Navigation 占位路由，与 iOS 占位页对齐。验证：模拟器内三页可互相导航

## 4. secure-credential-storage（加密存储）

- [x] 4.1 定义共享领域模型与加密库 JSON schema v1（所有 profile 整库存放，文件头带 `version`），双端镜像实现。验证：双端单元测试序列化/反序列化 round-trip 通过
- [x] 4.2 iOS：CryptoKit AES-GCM 整库加密，库密钥存 Keychain（`WhenUnlockedThisDeviceOnly`、非同步），密文文件 `NSFileProtectionComplete`。验证：单测加解密 round-trip 通过；运行后在沙盒 `hexdump` 密文文件确认不含 token 明文。补充审查：`VaultStore.load` 解密失败不再静默重置空库（已改为抛错并保留密文，防误清用户数据；换机重置提示由上层在用户确认后执行）
- [x] 4.3 Android：按 design D2 选定 Jetpack Security 或 Keystore+Cipher 直连，AES-256-GCM 整库加密落盘。验证：单测 round-trip 通过；`adb shell run-as` 检查落盘文件不含 token 明文。补充审查：同 4.2 的 load 抛错修正
- [x] 4.4 在 `docs/shared/` 记录密钥不可迁移行为（iOS 非同步 Keychain、Android Keystore 不可导出）与换机后需重新绑定的用户提示。验证：代码审查确认对应属性设置正确

## 5. connection-profiles（多链接管理）

- [x] 5.1 存储层 CRUD 与默认标记转移逻辑（删除默认配置时转移到第一条，删空后回绑定流程），双端实现。验证：单元测试覆盖删除默认转移、删除唯一配置两个分支
- [x] 5.2 连接列表页 UI：显示名称、基础 URL、默认标识、失效标识占位。验证：模拟器手动增改后列表即时更新
- [x] 5.3 添加/编辑页 UI：URL 粘贴框、名称输入、token 补填；进入添加页时检测剪贴板中的含凭据参数 URL 并提供一键填入。验证：模拟器手动操作，粘贴启动 URL 后解析出基础 URL 与参数名并回显
- [x] 5.4 删除确认对话框与删除后状态处理。验证：手动删除默认配置，观察确认弹窗与默认转移结果

## 6. token-validation（校验）

- [x] 6.1 实现 TokenValidator 与七类错误分类（reachable / rejected / blocked / notFound / untrustedTls / networkUnreachable / invalidUrl；403 独立为 blocked，依据 DSH 0.2.2-rc.3 源码核查），双端一致。验证：双端桩测试逐类断言通过（Android 24 JVM 单测 / iOS 14 Swift Testing 单测）
- [x] 6.2 添加/编辑保存流程接入校验：必须展示校验结果，失败显示分类原因并提供"仍要保存"。验证：对 stub 服务器手动走查每种失败分类的文案与两条路径
- [x] 6.3 列表失效标识接入（与 9.x 的失效判定联动，已接入主 frame 401 置 invalid）。验证：手动置某配置为失效态，列表正确显示标识

## 7. launch-flow（启动路由）

- [x] 7.1 实现启动路由状态机：无配置→绑定页；有默认→直达 WebView；有配置无默认→选择页；双端一致。验证：单元测试覆盖三种初始状态；模拟器分别构造三种数据状态观察冷启动行为
- [x] 7.2 WebView 内提供进入连接管理/选择页的入口，支持切换配置与当场设默认。验证：手动切换到另一配置后 WebView 按新配置重载

## 8. web-view-hosting（WebView 承载）

- [x] 8.1 实现启动 URL 组装器：以记录的凭据参数名 + 保存的 token 拼 URL，不硬编码参数名；单测覆盖带路径前缀（如 `/ui/`）与非凭据 query 保留。验证：单元测试通过
- [x] 8.2 iOS WKWebView 承载：持久 cookie store、同源导航放行、跨源/非 http(s) 链接交系统打开、返回手势到历史起点后退出 WebView。验证：iPhone Air 模拟器 WebViewUITests 10/10（本地 TLS fixture 覆盖 token 交换、cookie 恢复、编辑重建、401/403、外链与返回/刷新/退出），真实 DSH 服务仍待最终联调
- [x] 8.3 Android WebView 承载：CookieManager 持久化、`shouldOverrideUrlLoading` 同源判断与外链 `ACTION_VIEW`、返回键先回退页面历史再退出 WebView。验证：MI 6 真机完整设备套件 33/33；实际点击链接后系统返回回退页面、历史起点应用返回退出；自动跳转页面没有可回退历史时也能退出。已移除根据历史索引强制回退的错误兜底，原因与证据见验收记录
- [x] 8.4 切换或删除配置时清除对应 WebView 网站数据（cookie、cache），保证不残留上一配置会话。验证：切换前后用调试手段确认 cookie store 已清空
- [x] 8.5 会话保持验证：后台数分钟返回不重新走 token 交换、页面状态保留。验证：Android MI 6 真机按 Home、后台停留 125 秒再返回，原页面保留且未新增 token 交换，专项 1/1 通过；iOS 仅有已有短暂返回与加密 cookie 快照测试，数分钟后台返回未在本轮复测

## 9. token 失效与重新绑定

- [x] 9.1 运行期失效检测：监听主 frame 导航 401（重绑）与 403（访问策略）并显示非侵入提示条，不按页面正文猜测。验证：本地 HTTP/TLS fixture 返回主 frame 401/403 的双端 UI 测试通过；真实 DSH 服务重启与有效会话延续待 12.1 联调
- [x] 9.2 重新绑定流程：从提示条进入重粘贴页，校验通过后替换 token 并直达 DSH Web，连接名称与默认标记不变。验证：端到端手动走查
- [x] 9.3 确认旧 token 在新凭据保存成功后被覆盖清除。验证：单测断言存储中仅存新 token

## 10. 自签名证书信任

- [x] 10.1 iOS：处理 server trust challenge，未信任证书暂停导航并展示 SHA-256 指纹确认页，确认后按 baseUrl 持久化信任。验证：WebViewUITests 自签 TLS fixture——默认拒绝、未确认前无凭据请求、点击确认后加载、冷启动不再弹确认
- [x] 10.2 Android：`onReceivedSslError` 仅在已有指纹匹配的信任记录时 proceed，否则走确认流程，默认 cancel。验证：同 10.1

## 11. 分享入口

- [x] 11.1 Android 注册 `ACTION_SEND` http/https intent-filter，接收分享 URL 预填添加页。验证：从系统浏览器分享启动 URL 到 App，添加页预填
- [ ] 11.2 iOS 增加 Share Extension 与加密 App Group 收件箱，扩展确认接收后在主 App 下次打开时预填。验证：从 Safari 分享启动 URL、扩展确认接收、手动打开主 App 后添加页预填；记录签名团队/App Group 要求；扩展已嵌入包体、收件箱加密单测通过，真机系统分享面板待验证

## 12. 端到端验收

- [ ] 12.1 按 `docs/shared/` 验收清单在双端逐条走查全部 spec Scenario 并记录结果。验证：清单全部勾选，失败项回修；真实 DSH 服务/API/WebSocket/文件预览待联调
- [x] 12.2 日志零明文审查：检查双端全部日志输出路径不含 token 与完整启动 URL。验证：审查记录附在验收清单
- [x] 12.3 双端 release 构建通过（iOS Archive、Android `assembleRelease`）。验证：构建命令成功退出

## 13. 原生壳层与平台适配（已实现）

- [x] 13.1 应用图标：iOS 接入浅色 / 深色 / 着色三套图标资源；Android 用 activity-alias 支持深 / 浅图标切换并保持状态持久化。验证：Android 设备 70/70 含图标切换与组件解析；iOS 编译产物确认 `UIAppearanceDark` / `ISAppearanceTintable` 变体
- [x] 13.2 Android 原生设置：主题 / 动态色 / 玻璃 / 减少动画 / 截屏保护 / 脱敏诊断 / 全量清理，且退出工作台前二次确认。验证：Android `Settings` 设备用例通过；真实 DSH 服务与 TalkBack 未验证见验收记录
- [x] 13.3 Android 摄像头 / 麦克风权限入口与可信 Origin 放行。验证：设置页授权入口与状态刷新由设备测试覆盖；网页真实采集未在真实 DSH 服务验证
- [x] 13.4 Android SAF 文件选择 / 下载与跨源重定向安全边界。验证：`DownloadPolicy` JVM 单测 + `Download` 设备测试；上传成功 / blob 端到端仍列为未验证
- [x] 13.5 iOS 导航与工作区外壳：系统返回、右上角 / 侧边工具栏图标、「更多」菜单、会话保持与去敏地址复制。验证：`DSHAppUITests` 14/14，含工作区历史 / 刷新 / 退出、会话快照、编辑重建与外链过滤
- [x] 13.6 iOS 添加连接页 v1.1 自适应布局：紧凑单栏 / 短屏 / 双栏 / 半折叠分栏，键盘聚焦滚动与布局锁定。验证：iOS 单测 49/49（其中布局模式 8 条）+ Duo 四形态与半折叠截图归档
- [x] 13.7 Android 启动令牌落库与 401 单次恢复：Keystore 密文信封绑定 profileId / baseUrl / 参数名，二次 401 停止恢复。验证：Android JVM 92/92、设备 70/70，含 SavedToken、VaultRecovery、401 单次恢复与二次 401 停止

## Workflow follow-up

- 全部任务完成后：`openspec validate dsh-web-mobile-viewer --strict` 通过，再执行 `openspec archive dsh-web-mobile-viewer` 归档并同步主 specs。
- 后续候选（不在本变更范围）：启动屏、Face ID/生物识别门禁、桌面快捷方式（App Shortcuts / 动态 shortcut）、多窗口/平板适配。
