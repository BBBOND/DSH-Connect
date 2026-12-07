# DSH Connect 宣传素材

当前版本以 Android Compose 和 iOS SwiftUI 的实际布局为依据，使用 HTML/CSS/SVG 绘制界面，通过时间线逐帧导出。手机屏幕与机身等比缩放，Android 使用全面屏打孔机型外观，iPhone 使用独立屏幕与机身比例。

## 成片

| 文件 | 用途 | 规格 |
| --- | --- | --- |
| [45 秒完整版](../media/dsh-connect-1080p60.mp4) | README、项目介绍 | 1440×1080，4:3，60fps，2700 帧 |
| [15 秒短版](../media/dsh-connect-short-1080p60.mp4) | 社交媒体 | 1440×1080，4:3，60fps，900 帧 |
| [封面](../media/dsh-connect-cover.png) | 视频封面与链接预览 | 1440×1080 |
| [HTML 播放器](index.html) | 本地播放、逐帧检查 | 播放 / 暂停、时间轴、方向键、音乐开关 |
| [中文](../media/dsh-connect.zh-CN.srt) / [英文](../media/dsh-connect.en.srt) | 完整版外挂字幕 | 与成片时间线对应 |
| [短版中文](../media/dsh-connect-short.zh-CN.srt) / [短版英文](../media/dsh-connect-short.en.srt) | 短版外挂字幕 | 对应重新剪辑后的 15 秒 |

配乐为本项目合成的原创音轨，没有旁白。界面中的地址、输入内容、配对图案均为演示数据；配对图案不包含真实 Token。iOS 玻璃材质在 HTML 中近似表现，原生 App 的材质由系统渲染。

## 分镜

| 时间 | 内容 | 对应当前交互 |
| --- | --- | --- |
| 0–5.8 秒 | Android 与 iPhone 连接主页 | 「连接」大标题、默认卡片、品牌方牌、横向更多、长标题省略 |
| 5.8–12.3 秒 | 桌面启动 DSH | 启动服务与设备接入入口 |
| 12.3–19.3 秒 | Android 长按扫码 | 空态添加按钮长按、竖屏扫码、保存后停留首页；不隐式设为默认 |
| 19.3–29 秒 | 桌面工作区与 iOS 工作台 | 无标题、上方更多与下方返回、约 4 秒后贴边、轻点唤出 |
| 29–35.5 秒 | Android 连接管理 | 默认卡片保持置顶，收藏的普通连接前移 |
| 35.5–40.3 秒 | iPad 与 iPhone 编辑页 | 双栏详情与 Liquid Glass「保存修改」 |
| 40.3–45 秒 | 项目入口 | 开源项目地址 |

Android 仍使用系统返回操作；视频只在 iOS 工作台展示贴边控件。扫码镜头中的相机画面是绘制的示意，不作为真实二维码识别的验收证据。Tailscale / WireGuard 的真实隧道不在视频中演示。

## 重新导出

需要 Node.js 22+、本地 Chrome / Chromium、`ffmpeg` 与 `ffprobe`，不需要安装 npm 依赖。所有字体、图标与配乐均从本地加载。

在仓库根目录执行：

```sh
# 更新 README 配图并检查当前 UI 尺寸、标题省略与关键时间线状态
node scripts/check-promo-ui.mjs

# 先导出样帧：检查画面边界、手机比例、图片加载与随机跳转一致性
node scripts/render-promo.mjs --samples

# 逐帧导出完整视频，并生成短版；完成后自动核验帧数、规格和全片解码
node scripts/render-promo.mjs --workers=3
```

Chromium 无法自动定位时，用 `PROMO_CHROME` 指定可执行文件。中间样帧与校验结果放在已忽略的 `docs/promo/.render/`；最终文件放在 `docs/media/`。导出元数据记录在 [dsh-connect-render.json](../media/dsh-connect-render.json)。

README 的移动端配图位于 `docs/media/current-ui/`，由视频相同的界面组件生成，属于界面重建图，不是设备截图。修改 UI 后应同时重跑配图和视频导出。

界面对照来源：

- Android：`ProfileListScreen.kt`、`BindScreen.kt`、`SettingsScreen.kt`、`ui/smartisan/SmartisanUi.kt`。
- iOS：`ProfileListView.swift`、`BindView.swift`、`BindingTheme.swift`、`FloatingWebControls.swift`、`WebControlsPlacement.swift`。
- 品牌字形沿用项目现有 SVG；字体与工作区图形的许可见 [assets/NOTICE.txt](assets/NOTICE.txt)。

## 社交媒体介绍文案

**完整版配文**

电脑上的 DSH，手机也能用。DSH Connect 用原生界面管理你的工作区：长按添加即可扫码保存，常用连接一键打开，iOS 玻璃控件闲置后自动贴边。支持 Android、iOS，以及 macOS / Linux 桌面与 CLI。项目开源，iOS 需自行构建签名。

https://github.com/BBBOND/DSH-Connect

**短版配文**

长按、扫码、保存，把电脑上的 DSH 带到手机上。新版 DSH Connect 统一了连接界面，还加入 iOS 自动贴边玻璃控件。

https://github.com/BBBOND/DSH-Connect
