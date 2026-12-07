# 在 Android（Compose）里落地

> 本文保留最初的 Smartisan 迁移参考。0.6.16 的当前设计与实现范围见 [Android 与 iOS 设计对齐](android-ios-alignment.md)。

这份文件把 [`references/`](references/) 里的通用规范翻译成本项目的做法。**规范本身以上游文档为准**，这里只回答「在 Jetpack Compose + Material 3 的项目里具体怎么写」。

## 先定范围

当前 App 是 Material 3 Expressive：ripple、线框图标、下划线 Tab、Snackbar、动态色。锤子规范与这些是互斥的，全量替换会牵动所有界面和测试。

建议顺序：

1. **设置页 + 连接列表**（静态为主，最能体现风格，改动可控）；
2. 确认手感后再决定是否覆盖绑定页、对话框、Toast；
3. **工作区（WebView）不参与**——页面内容由 DSH Web 决定，原生只保留状态栏与返回。

下面给出的代码按「独立的一层设计系统」写，不覆盖现有 `MaterialTheme`，这样两张皮可以并存，按页面切换。

## 1. Token

把规范里的数值固定成一组常量，**不要在页面里写魔法数字**。

```kotlin
object S {
    // 底色与描边
    val Page = Color(0xFFF5F5F5)          // [R2] 真机 #F0F0F0 + 竖条纹
    val Card = Color(0xFFFFFFFF)
    val Divider = Color(0xFFF2F2F2)
    val Border = Color(0xFFE2E2E2)
    val BorderLight = Color(0xFFEEEEEE)

    // 文字：灰阶，从不用纯黑
    val TextBody = Color(0xFF333333)
    val TextTitle = Color(0xFF636363)
    val TextSubtitle = Color(0xFF7F7F7F)
    val TextSecondary = Color(0xFF9D9D9D)
    val TextDisabled = Color(0xFFBABABA)

    // 主蓝
    val BlueTop = Color(0xFF5B87EB)
    val BlueBottom = Color(0xFF5883EB)
    val BlueStroke = Color(0xFF3F68E2)
    val BluePressed = Color(0xFF4772E6)
    val BlueText = Color(0xFF5079D9)
    val ListPressed = Color(0xFF5985EB)

    // 品牌与状态
    val RedTop = Color(0xFFCD3F3A)
    val RedBottom = Color(0xFFC83530)
    val RedStroke = Color(0xFFB7241F)
    val RedIcon = Color(0xFFE5645A)
    val ToastBg = Color(0xFFFCF6E6)
    val ToastText = Color(0xFFAD8A67)
    val IconGray = Color(0xFF929292)

    // 6dp 网格
    val S6 = 6.dp;  val S12 = 12.dp; val S18 = 18.dp; val S24 = 24.dp
    val S30 = 30.dp; val S36 = 36.dp; val S48 = 48.dp; val S54 = 54.dp; val S60 = 60.dp

    // 尺寸
    val AppBarHeight = 48.dp
    val ListRowHeight = 60.dp
    val ButtonHeight = 60.dp
    val DialogWidth = 368.dp
    val DialogActionHeight = 54.dp
    val SwitchWidth = 52.dp
    val SwitchHeight = 24.dp

    // 圆角
    val RadiusSegment = 3.dp
    val RadiusSmall = 4.dp
    val RadiusControl = 6.dp
    val RadiusSheetButton = 8.dp
    val RadiusCard = 10.dp
    val RadiusDialog = 12.dp
}
```

> **字号有坑**：框架 sp 是 20/17/16/15/13.5/12/8，但真机 `font_scale` 是 **0.91**，Figma 里的 px 已经含这层缩放。原生直接用 sp 时就按框架值写，不要再乘 0.91。

字号与用途：App Bar 标题 16sp 粗 · 列表标题 16sp 常规 · 副标题 12sp · 分组标题 14sp 半粗 · 对话框标题 18sp 粗 · 对话框操作 14sp 粗 · 底部导航 8sp（Kit 尺度）。

## 2. 按压态：不要 ripple

这是整套规范里最容易翻车的一条。Material 的 `Modifier.clickable` 默认带 ripple，锤子要的是**按下那一刻整块换色**，没有扩散动画。

```kotlin
@Composable
fun SPressable(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable (pressed: Boolean) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier.clickable(
            interactionSource = interaction,
            indication = null,           // 关键：去掉 ripple
            enabled = enabled,
            onClick = onClick,
        )
    ) { content(pressed) }
}
```

时序按规范补：`ViewConfiguration.getPressedStateDuration()` 默认就是 64ms，Compose 的 `collectIsPressedAsState` 已经遵循它。列表行要「过 100ms 才变蓝、一滚动就取消」，用 `tapTimeout` 自行加延时；实在不便就先用瞬时变色，视觉差异很小。

## 3. 分组卡片与列表行

```kotlin
@Composable
fun SListCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(S.RadiusCard)
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)                 // 卡片左右 12dp
            .shadow(
                elevation = 10.dp, shape = shape,
                ambientColor = Color.Black.copy(alpha = 0.04f),
                spotColor = Color.Black.copy(alpha = 0.04f),
            )
            .clip(shape)
            .background(S.Card)
            .border(0.8.dp, S.Border, shape),            // 2.5x 屏上正好 2 物理像素
        content = content,
    )
}

@Composable
fun SListItem(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    showDivider: Boolean = true,
    onClick: () -> Unit,
) {
    SPressable(onClick = onClick) { pressed ->
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = S.ListRowHeight)
                    .background(if (pressed) S.ListPressed else Color.Transparent)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 16.sp, color = if (pressed) Color.White else S.TextBody)
                    subtitle?.let {
                        Text(it, fontSize = 12.sp, color = if (pressed) Color.White else S.TextSubtitle)
                    }
                }
                trailing?.invoke()
            }
            if (showDivider) HorizontalDivider(color = S.Divider, thickness = 0.8.dp)
        }
    }
}
```

分隔线规则：卡片内贯穿全宽、最后一行没有线；通栏图文列表左右各缩进 12dp。

## 4. App Bar 与主按钮

App Bar 48dp、**标题居中**、左边返回右边操作、**下方没有细线**而是一道约 14dp 的渐隐阴影：

```kotlin
@Composable
fun SAppBar(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}) {
    Column {
        Row(
            Modifier.fillMaxWidth().height(S.AppBarHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(56.dp), contentAlignment = Alignment.Center) {
                onBack?.let { SAppBarIcon(Icons.Rounded.ChevronLeft, it) }
            }
            Text(
                title, Modifier.weight(1f),
                textAlign = TextAlign.Center, fontSize = 16.sp,
                fontWeight = FontWeight.Bold, color = S.TextTitle,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Row(Modifier.widthIn(min = 56.dp), horizontalArrangement = Arrangement.End) { actions() }
        }
        Box(
            Modifier.fillMaxWidth().height(14.dp).drawBehind {
                drawRect(
                    Brush.verticalGradient(listOf(Color(0xFFDFDFDF), Color.Transparent)),
                )
            }
        )
    }
}
```

主按钮：上浅下深渐变 + 0.8dp 深蓝描边 + 4dp 短投影；按下直接变纯色 `#4772E6`。

```kotlin
@Composable
fun SPrimaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(S.RadiusCard)
    SPressable(onClick = onClick, enabled = enabled) { pressed ->
        Box(
            Modifier
                .fillMaxWidth().height(S.ButtonHeight)
                .alpha(if (enabled) 1f else 0.3f)
                .shadow(4.dp, shape)
                .clip(shape)
                .background(
                    if (pressed) SolidColor(S.BluePressed)
                    else Brush.verticalGradient(listOf(S.BlueTop, S.BlueBottom))
                )
                .border(0.8.dp, if (pressed) Color(0xFF2F54D7) else S.BlueStroke, shape),
            contentAlignment = Alignment.Center,
        ) {
            Text(text, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}
```

## 5. 开关与分段 Tab

- **开关**：52×24dp 的白色凹槽里一颗白色拨钮；开时拨钮在右、左侧露蓝点，关时拨钮在左、右侧露灰点。不要用 M3 那种绿色胶囊。可拖动，归位用线性约 70ms。
- **Tab**：分段控件——整宽浅色框、圆角 6，选中段是**内凹的灰块 + 白字**，不是下划线。

这两者用 `Canvas` 绘制内凹（`drawRoundRect` 叠一层上暗下亮的细渐变）比硬拼 Material 组件省事。

## 0. 与规范的差异（本项目）

- 规范只定义浅色界面；本项目按用户要求在 `SmartisanPalette` 里推导了一套深色调色板（页底 `#141414`、卡片 `#1E1E1E`、正文 `#E6E6E6`），结构、圆角、间距仍遵循规范。
- 强调色可由用户在 5 种内置色与 Android 12+ 系统动态色（仅取 `primary`）之间选择；一屏仍只有一个强调色。
- 设置卡片内的操作按钮统一 48dp，页面级主按钮仍为 60dp。
- 分段控件（连接方式、主题色等）选中态改为强调色实心 + 白字，替代规范里的灰色内凹；灰色选中容易被误读为不可用。

## 5.1 按钮尺寸规则（本项目）

| 场景 | 高度 | 圆角 | 字号 |
| --- | --- | --- | --- |
| 页面级主/次按钮（底栏、卡片内、空态） | **60dp** | 10dp（`SShape.Card`） | 16sp 700 |
| 相邻配对按钮 | **必须同高、同圆角、同字号**，只靠填充色与字重区分 | 10dp | 16sp |
| 对话框动作条 | 54dp | 无（贴在对话框底部） | 14sp 700 |
| 文字按钮 | 最小 44dp 触摸区 | 6dp（视觉不可见） | 14sp |

`SButtonBar` 内部两个按钮都固定传 `SDimen.BigButton`，不要再在页面里传 `height` 覆盖其中一个。

## 6. 动效

| 场景 | 实现 |
| --- | --- |
| 层级页推入 | `slideInHorizontally(tween(300, easing = SmoothEase)) + fadeIn(tween(120, delayMillis = 180))` |
| 层级返回 | 镜像，`tween(270, easing = FastOutLinearInEasing)` |
| 全屏页（设置/编辑器） | `slideInVertically(tween(300, easing = CubicBezierEasing(0.33f, 1f, 0.68f, 1f)))`（decelerate cubic） |
| 对话框 | 卡片 `scaleIn(0.88→1, tween(120))` + `fadeIn`，遮罩 `tween(200)` 到 60% |
| 底部菜单 | 进 300ms decelerate，出 250ms accelerate |

```kotlin
private val SmoothEase = CubicBezierEasing(0.4f, 0f, 0.6f, 1f) // ≈ (1 − cos πt)/2
```

**预测性返回要保住**：现在 `BackHandler` 只在草稿有改动时才启用，自定义转场时不要无条件拦截返回，否则 Android 14+ 的手势预览会失效。

## 7. 图标

`assets/icons/*.svg` 是灰色细线风格（2px 圆头）。Android 侧：

1. Android Studio → `New → Vector Asset` → 选 SVG → 尺寸 24dp，颜色留空由 `tint` 控制；
2. 列表图标用 `S.IconGray` 着色，箭头 `>` 用 `#B2B2B2`；
3. 不要混用 `Icons.*_outlined`——留一个线框图标就会有混搭感。

## 8. 暗色

锤子 OS 没有暗色模式。要做就按同一套逻辑推导：

- 页面底换成 `#1A1A1A` 一档，卡片 `#242424`，描边 `#333333`，分隔线 `#2A2A2A`；
- 文字改用**带透明度的白**（`#E6FFFFFF` / `#99FFFFFF` / `#80FFFFFF`），不要直接调灰值；
- 渐变、内凹、按压换色的规则完全不变，只是基准色变深；
- 明暗都不能出现纯黑纯白的大面积对撞。

## 9. 上线前自检

- [ ] 页面底 `#F5F5F5`，卡片纯白，没有纯黑文字
- [ ] 描边 ≤ 0.8dp，颜色在 `#E2E2E2` / `#EEE` / `#F2F2F2` 这一档
- [ ] 主按钮、开关、滑块、Tab 选中态有渐变或内凹，不是纯平色块
- [ ] 所有可点元素都有按下态（换色或下沉），**没有 ripple**
- [ ] 标题居中；列表行 60dp；对话框宽 368、按钮高 54、主操作在最右
- [ ] 分段 Tab，不是下划线 Tab
- [ ] 间距落在 6dp 网格上（6 / 12 / 18 / 24 / 30 / 36 / 48 / 60）
- [ ] 一屏只有一个强调色
- [ ] 分隔线规则正确（卡片内全宽、图文列表缩进 12、末行无线）
- [ ] 预测性返回仍然可用

## 10. 不要做

- 不要大圆角卡片、大面积彩色渐变、毛玻璃——那是 iOS / 现代 Web 的路子。
- 不要高饱和色、纯黑文字、粗边框、重投影（透明度 ≤ 0.1）。
- 不要 Material ripple、FAB、浮动标签输入框、底部 Snackbar。
- 不要 iOS 式绿色开关胶囊、不要左滑删除（锤子是向右滑）。
- 商标与品牌素材（T 标、Smartisan Compact 字体、商店顶栏光斑）不得用于产品，见 [ATTRIBUTION.md](ATTRIBUTION.md)。