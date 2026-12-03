# DSH Connect iOS 逻辑整改记录（2026-11-23）

范围：逐项修复本次只读审查确认的凭据、会话清理、草稿保护、自适应布局和测试覆盖问题。这次整改沿用现有 Bundle ID、Keychain 标识、加密库 schema 和 DSH 通信协议。

## 修改与行为

| 审查项 | 修复 |
|---|---|
| 换服务器时自动发送旧 Token | 验证请求前先执行 CredentialEditPolicy；原凭据仍预填但未被主动替换时，跨 origin（含端口变化）保存会被拦截，提示清除旧令牌或重新输入。 |
| 清理当前登录态无效 | 停止正在使用的 WebSession，等待在途 Cookie 恢复完成，再清其真实 nonPersistent store；清完回连接页，不自动带 Token 重新登录。 |
| 返回丢草稿 | 脏草稿使用带放弃确认的返回按钮；未修改时保留系统返回按钮及手势。内联取消、切连接和新增冲突共用草稿确认。 |
| 清除后再输入的新令牌被丢弃 | 用户主动输入/粘贴新值会撤销清除意图；清除意图与更多设置展开状态一同保留在瞬时 BindDraft，不进入持久化 schema。 |
| 清理全部网页数据只清快照 | 清保存的快照及所有存活会话的真实 WebKit stores；兼顾旧版本的 default store。用量统计改为实际快照与实际 stores。 |
| 半折叠窄窗 Logo+表单挤压 | 删除 halfFoldSplit 品牌列与其 50/50 兜底，半折叠独立表单一律使用可缩小的单列滚动。 |
| 窄半折叠回退跨折痕 | ConnectionsHomeLayout.workspace 成为实际页面的统一几何入口；纵向折痕双栏不达标时仅使用真实折痕较宽一侧，左右各留 12pt，不能回退到跨折痕普通双栏。 |
| 横向折痕穿过编辑表单 | 保留“全屏竖屏两列”，左栏铺满整个窗口；只把右栏详情/编辑内容按 division.frame.maxY + 12pt 推到折痕带下方。独立整页表单按同一真实 region 选较大部分避让。 |
| GeometryReader 安全区重复扣减 | 容器尺寸已在安全区内，改为只扣除实际 occlusion region；避免 Duo 内屏被再次扣掉 top/right/bottom。 |
| 内屏旋转后偶发单栏 | 旋转时侧边系统区域会把 669pt 内屏压到 545–587pt，旧的固定 600pt 双栏阈值因此误判。改为 520pt 实际可容纳阈值；窄内屏外边距 16pt、侧栏下限 170pt，详情仍保留 300pt；外边距由几何结果统一输出。 |
| 铰链状态短暂 unknown | `DuoHingeReader` 不再把旋转过程中的 nil/unknown 直接降级；保留最后一次有效体验，并在重新进入层级时请求一次当前铰链状态。 |
| 窄内屏左栏被推离左缘 | 右栏此前用 `maxWidth: .infinity` 撑开，超出计算出的 `detailWidth`，把 HStack 整体挤压并居中，表现为左侧多出一条留白。改为右栏严格使用 `workspace.detailWidth`，两列宽度精确等于容器宽度。 |
| 确认后的状态突变 | 放弃并切换、新增、取消统一经过 withAnimation；几何区域按实时安全边界落位。 |
| 测试与过时代码 | 实际 workspace 几何已覆盖窄窗、纵/横折痕、坐标、安全区域、辅助字号边界；移除旧 halfFoldColumnWidths 及未使用的详情辅助布局。 |

另外修复了内联保存后的旧会话失效通知、异步切换的过期导航/已删除目标、验证中离开编辑页后旧任务仍保存，以及异步验证结束时把清理前 Cookie 快照带回的问题。

## 当前验证

- Xcode 27.2；部署目标仍为 iOS 17.0。
- 仅使用新建的隔离 iPhone Duo（iOS 27.2）；未重置用户原有 Duo。
- 最终代码单元测试：97 PASS，0 FAIL（凭据选择策略、草稿清除意图、窄窗/横纵折痕/安全区/AX 边界、旋转后窄内屏双栏均包含）。
- 最终代码全量外屏回归：117 PASS，0 FAIL，5 SKIP；SKIP 是需要 Duo 内屏状态的分支，不计为 PASS。
- 针对性安全 UI：5 PASS，0 FAIL（跨地址拦截、新 Token 替换、脏草稿返回、清当前会话、清全部网页数据及冷启动无旧 Cookie）。
- Duo 内屏针对性：键盘/草稿 2 PASS，连接管理 1 PASS，编辑重建会话 1 PASS。
- Duo 横屏半折叠实际画面：确认 `hingeAwareDualPane`，左 419pt / 右 335pt / 间隙 64pt，右栏按钮与管理动作均避开纵向折痕带。
- Duo 内屏旋转：横/竖四个方向连续旋转逐一截图，全部保持 `expandedDualPane`；其中 587pt、545pt 两档侧边安全区仍为双栏（左 176/170，右 363/327）。
- Duo 内屏窄竖屏对齐：545×781 下左栏贴左边距、右栏到右边缘，两列宽度精确填满容器；修复了右栏 `maxWidth` 越界导致的整体右移。
- Duo 内屏原位编辑与管理回归：6 PASS，2 SKIP（SKIP 为外屏/条件分支）。
- Duo 竖屏半折叠：96 条几何单测覆盖“全屏两列 + 右栏按 division 下沿避让”；Mac 锁屏导致无法旋转出该姿态的最终视觉截图，未把几何验证冒充视觉 PASS。

## 修改文件

- App：BindView、CredentialEditPolicy、RootView、WebViewContainer、SettingsView、ProfileListView、ConnectionsHomeLayout、DuoDisplayContext。
- 测试：CredentialEditPolicyTests、BindingLayoutModeTests、ConnectionsHomeLayoutTests、CredentialEditingUITests、SessionCleanupTests，以及既有管理/WebView 测试对真实内屏操作入口的适配。

## 截图

- `dist/dshapp-logic-fixes/v30-inner-dual.png`：Duo 内屏展开，双栏详情。
- `dist/dshapp-logic-fixes/v30-half-fold-landscape.png`：Duo 半折叠横屏，纵向折痕双栏；左右各留 12pt，右栏管理动作避开折痕带。
- `dist/dshapp-logic-fixes/v30-rotation-four-directions.png`：内屏四个旋转方向，均保持双栏；含 587pt/545pt 窄安全区。
- `dist/dshapp-logic-fixes/v30-portrait-dual-aligned.png`：545×781 窄竖屏两列精确贴边对齐。
- 截图使用虚构连接与调试叠层，不含真实 Token、Cookie 或账号。

## 验证边界

测试使用回环 fixture 与虚构凭据，未使用真实 DSH 账号。真实 HTTPS/Tailscale/VPN 部署不作为本轮自动化结果。键盘与折痕的最终交互验证以隔离 Duo 实际运行结果为准；没有实测的组合必须单独标注。
