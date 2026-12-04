# Smartisan OS 设计规范（随工程内置）

这套文件是 [smartisan-ui-skill](https://github.com/lemonteaau/smartisan-ui-skill) 的离线副本，用来在 DSH Connect 里做「锤子风格」的界面。上游基于 Figma 社区文件 [Smartisan OS UI Kit (Unofficial)](https://www.figma.com/community/file/1419385240874679870)，并在 Smartisan R2（OS 8.5.3）真机上逐像素校对过。

> 这是**第三方非官方**资料，与锤子科技无关；Smartisan、锤子与 T 字标志是他人商标。详见 [ATTRIBUTION.md](ATTRIBUTION.md)。

## 里面有什么

| 路径 | 内容 |
| --- | --- |
| [`references/tokens.md`](references/tokens.md) | 颜色、渐变、字体、圆角、描边、阴影、尺寸全表，含真机实测值 |
| [`references/components.md`](references/components.md) | 每个组件的结构、尺寸、所有状态取值 |
| [`references/motion.md`](references/motion.md) | 6dp 网格、字号、文字色、按压时序、转场时长与曲线、手势手感 |
| [`references/device-behavior.md`](references/device-behavior.md) | 真机实测：按下态、页面推入/返回、回弹、分段 Tab、间距与分隔线 |
| [`references/inventory.md`](references/inventory.md) | Figma 节点清单与素材对应关系 |
| [`references/screenshots/`](references/screenshots/) | 17 页 Figma 参考图，核对视觉时看这里 |
| [`assets/tokens.json`](assets/tokens.json) | W3C DTCG 格式的 token，含 Figma 变量名 |
| [`assets/icons/`](assets/icons/) | 29 个 SVG 图标（含各组件实际用到的上色版本） |
| [`assets/smartisan.css`](assets/smartisan.css) · [`assets/smartisan.js`](assets/smartisan.js) · [`assets/demo.html`](assets/demo.html) | 网页参考实现；`demo.html` 可在浏览器里直接打开看全部组件与交互 |
| [`assets/flutter/`](assets/flutter/) | Flutter 的 token 与主题实现，做原生移植时当参考 |
| [`android-compose.md`](android-compose.md) | **本项目用**：把上面的规范映射到 Jetpack Compose 的落地指南 |

## 在使用前必须知道的三件事

1. **它和当前的 Material 3 体系互斥。** 现在 App 用 M3 Expressive：ripple、线框图标、下划线 Tab、Snackbar、动态色。锤子规范全部相反——无 ripple、实心灰图标、分段 Tab、暖黄 Toast、单一强调色。混着用会两头不像。
2. **锤子 OS 没有暗色模式。** 暗色版属于推导，要保持「低对比渐变 + 细描边 + 内凹」的逻辑，不能简单反色。
3. **品牌资产不能用。** 不要用 T 标、Smartisan Compact 字体、应用商店顶栏的「射灯」光斑；那些是品牌专属，不在 CC BY 授权范围内。

## 视觉要点（一屏就能记住的版本）

- 页面底 `#f5f5f5`，内容块纯白；卡片圆角 10、0.8px `#e2e2e2` 描边、极淡投影。
- 文字永远是灰色，**不用纯黑**：正文 `#333`、标题/按钮 `#666`、副标题 `#7f7f7f`。
- 可点的东西都有实体感：主按钮上浅下深渐变 + 深蓝描边 + 4px 短投影；开关、滑块、Tab 选中态是内凹。
- 渐变克制到 2–5% 明度差；描边 0.4–0.8px；投影透明度 ≤ 0.1。
- 按压是**瞬时换色或下沉**，不是涟漪，也没有淡入淡出。
- 标题一律居中；列表行 60dp；间距落在 6 的倍数上。
- 一屏只有一个强调色。

## 怎么把这些数值变成代码

- Android / Compose：看 [android-compose.md](android-compose.md)。
- iOS / SwiftUI：色值与间距可直接复用 `assets/tokens.json`；把 `.s-page--textured` 的竖条纹底换成 `Canvas` 绘制；按压态用 `ButtonStyle` 的 `isPressed`，不要用系统高亮。
- 网页 / 原型：直接引 `assets/smartisan.css` + `assets/smartisan.js`，打开 `assets/demo.html` 对照。

## 其他参考

- 锤子官方没有公开过设计规范，这份 kit 是目前最完整的事实标准；[Red Dot 2015](https://www.red-dot.org/project/smartisan-os-13350) 对该系统「界面、动效、中文排版」的评价可作为设计意图旁证。
- 社区 1:1 重写（手势与动效参数来源）：[SmartisanMusic-Revived](https://github.com/Mangi-11/SmartisanMusic-Revived)、[SmartisanWeather-Revived](https://github.com/Mangi-11/SmartisanWeather-Revived)、[SmartisanClock-Revived](https://github.com/Mangi-11/SmartisanClock-Revived)、[SmartisanOS_APP_Port](https://github.com/People-11/SmartisanOS_APP_Port)。
- 另一套轻量实现（Vue 组件库）：[Nicholas003/smartisan-ui](https://github.com/Nicholas003/smartisan-ui)。

## 更新这份副本

上游仓库：<https://github.com/lemonteaau/smartisan-ui-skill>（本文档记录在 [UPSTREAM.md](UPSTREAM.md)）。上游更新后，重新同步 `references/` 与 `assets/` 即可，`android-compose.md` 是本项目自己维护的，不要覆盖。