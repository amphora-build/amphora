# Amphora UI 设计标准与组件规范

本规范约束 `:ui` 设计系统与 `:app` 壳层的所有界面实现。**核心铁律：`:ui` 是唯一组件真相源，禁止在 `:app` 业务页里重复手写基础控件、输入框、卡片按压动效或封面占位逻辑。**

---

## 1. 模块边界

| 模块 | 职责 | 约束 |
|---|---|---|
| `:ui` | 视觉 Token（色彩 / 排版 / 圆角）+ 通用无业务组件 | 零 `:sdk` 依赖、零 `material-icons-extended` 依赖（小图标用精简 `Canvas` 或由调用方传入 `ImageVector`），保持可独立发布 AAR |
| `:app` | 业务编排、路由与数据绑定 | 必须优先复用 `:ui` 组件；当同一 UI 模式在 `:app` 出现第 2 次时，立刻下沉到 `:ui` |

---

## 2. 视觉 Token（一律走 `Amphora.colors` / `Amphora.type` / `MaterialTheme.shapes`）

- **明暗层次（Graphite 暗色体系）**：`canvas`（`#0B0C0E`）→ `surface`（`#131518`）→ `surfaceRaised`（`#1B1E23`）；凹陷输入槽用 `surfaceSunken`（`#0E1012`）；描边只用 `hairline` / `hairlineStrong`，禁止随意硬编码 `Color(0xFF...)`。
- **强调色与语义色**：主强调 `accent`（`#F2784B` 陶橙），状态色严格走 `Tone`（`Ok` / `Warn` / `Danger` / `Info` / `Neutral`）。
- **字体与圆角**：技术数值、计数、账号、路径与延迟读数统一用 `Amphora.type.mono` / `monoSmall`；圆角走 `MaterialTheme.shapes`（自动适配平板与 `< 600dp` 手机紧凑圆角）。
- **Overline 大小写**：小标题 / 眉标一律经 `String.overlineCase()`（`SectionLabel`、`Callout`、`AmphoraMenuLabel` 等已内置）：纯拉丁文本转大写，含中日韩文字的保持原样，中文界面不出现 `常用 WINDOWS 运行库` 这类混排大写。

---

## 3. `:ui` 官方组件清单（复用前必查）

| 类别 | `:ui` 组件 | 规范 |
|---|---|---|
| **输入与搜索** | `TextInput`、`SearchField`、`Modifier.clearFocusOnKeyboardDismiss()` | **严禁在 `:app` 里直接写裸 `BasicTextField`**。所有搜索栏统一用 `SearchField`，所有文本输入必须带 `clearFocusOnKeyboardDismiss()` |
| **按钮与操作** | `AmphoraButton`（`Primary` / `Secondary` / `Ghost` / `Danger`，支持可选 `badge` 角标，`Compact` 高 `36dp`）、`IconAction`（外框 `36dp` / 触控 `48dp`） | 顶栏图标操作一律用 `IconAction`（与同行 `Compact` 按钮 `36dp` 视觉齐平），避免手搓不同尺寸的 `IconButton` |
| **切换与筛选** | `Segmented`（2–4 项同级互斥切换，内置弹簧滑块）、`Chip`（横向多选/频道/开关）、`AmphoraSwitch` | `Segmented` 只用于 2–4 项固定维度（如排序、配置档位），**禁止用来承接可扩展的动态列表（如插件来源）**；占满一整行的页签 / 档位传 `stretch = true` 均分，不要只给容器 `fillMaxWidth` 而让选项挤在左侧 |
| **容器与列表** | `Backdrop`、`Panel`、`SectionHeader`、`ListRow`、`Hairline`、`EmptyState`、`AmphoraSideSheet` | 列表区块标题统一 `SectionHeader`；辅助预览/操作用 `AmphoraSideSheet`（内置判空 `BackHandler`、初始焦点与 `focusGroup` 出口拦截，B 键只关面板不穿透到底层；初始焦点只在按键/手柄模式请求，触控打开后第一次按键再把焦点吸入抽屉） |
| **封面与状态** | `GameCover(aspectRatio = ...)`、`GameCoverBackdrop`、`StatusPill`、`StatusDot`、`Tag`、`ProgressTrack`、`Readout`、`KeyValueRow` | 竖版游戏库卡片默认 `3f / 4f`，商店来源卡片按 Steam 头图原比例 `460f / 215f`，不裁掉 Logo；禁止在 `:app` 复制 `GameCover` 占位/暗角实现。`Readout` 标签用原大小写（`Wine`、`GPU`），宽面板里的 `KeyValueRow` 传 `labelWidth` 让值紧跟键名，不推到屏幕另一侧 |
| **封面卡片** | `CoverCard`、`CoverBadge`、`CoverCardSkeleton` | 游戏库 / 商店网格统一用 `CoverCard`（封面槽 + 固定高页脚 + 状态描边）；安装 / 价格等状态走页脚 `metaTone`（“● 已安装”），不压在封面 Logo 上；封面上的文字标签一律 `CoverBadge`（暗玻璃底），禁止手写 `canvas.copy(alpha=…)` 底色；首屏加载用同比例 `CoverCardSkeleton` 占位，不留空白进度条。`GameCover` 对横竖错配的商店图自动羽化长边并叠暗角，不出现硬接缝 |
| **布局与断点** | `MasonryColumns`、`AmphoraLayout`（`LocalAmphoraLayout` / `amphoraLayoutFor`） | 宽屏多面板页（系统页）用瀑布流两栏：面板按粘性列槽落入较短的一栏（仅在子项数、列数或宽度变化时重排），展开任一折叠项不会触发邻卡动画中途跨列跳动；所有 `Screen` / `FixedScreen` 固定唯一外框 `ContentMaxWidth = 1120dp`，确保全局返回键 `(x, y)` 像素对齐。响应式断点统一走 `AmphoraLayout`：常规屏宽 ≥ `688dp`（`RailMinWindowWidth`）或矮横屏（高 < `480dp` `ShortMaxHeight` 且宽 ≥ `480dp` `ShortRailMinWindowWidth`）走侧栏 `Rail`，禁止各业务页散写 `maxWidth < 600.dp` |
| **启动进度** | `ProgressStep`（`StepState`）、`LaunchEta`、`drawEmber` / `EmberPaths` | 启动全程只有一套画面：`:app` 的 `LaunchProgressStage`（慢准备时盖在 flood 上）与 `:sdk` 的 `BootScreen` 逐块同构（同一背景光、Wordmark + 计时、封面 + 余烬描边、标题与步骤表位置），交接时 `LaunchPresentation.hostShowsProgress` 让会话原地接管、不再聚拢 flood；步骤表 = SDK `Launching.steps`（首次才出现的 `Template` / `Prefix` 等）+ 启动游戏 + 等待游戏画面。预计时间一律 `LaunchEta`（有本机历史倒计时、无历史说“通常需要约…”，超时改“比平时久一点”，绝不倒数成负）；改动任一侧布局须同步另一侧 |
| **横幅与折叠** | `Callout`、`DisclosurePanel`、`InlineDisclosure` | 运行中会话、权限、设备不支持、启动失败等提示统一 `Callout`（语气描边 + 图标/状态灯 + 平板单行动作）；页面级次要详情统一 `DisclosurePanel`（`iconTint` 标危险区）；已在面板内的哈希 / 版本 / 路径用 `InlineDisclosure`（“详情 ⌄”），避免嵌套边框。路径、命令放 `CodeWell(wrap = true)`，不混在正文里断行 |
| **对话框与菜单** | `AmphoraDialog`、`AmphoraMenu` / `AmphoraMenuItem` / `AmphoraMenuLabel` / `AmphoraMenuDivider`、`ModalLayer`（`LocalModalLayers`） | 对话框正文超高自动滚动、动作按钮在窄屏自动换行（主操作放最后）；锚定弹出菜单禁止直接用 M3 `DropdownMenu`；选项标记（推荐 / 默认）放 `AmphoraMenuItem(trailing = …)`。页头次要操作（重命名、快捷方式、复制、重新加载）收进 `…` 溢出菜单，主操作独占强调色。`AmphoraDialog`、`AmphoraSideSheet` 与 `AmphoraMenu` 均自动通过 `ModalLayer` 注册到 `LocalModalLayers`，打开任意模态层时窗口级手柄快捷键与底部键位提示自动让路 |
| **触觉与动效** | `AmphoraHaptics`、`Modifier.pressScale(...)`、`rememberAnimatorScale()`、`scaledMs()` | 卡片点击统一用 `Modifier.pressScale`，禁止散写 `collectIsPressedAsState` + `graphicsLayer` |
| **焦点（手柄 / 键盘）** | `Modifier.focusRing(...)`、`Modifier.focusableClick(shape)`、`Modifier.keyActivatable(shape)`；`pressScale` / `Panel(onClick)` / `ListRow(onClick)` / `Chip` / `Segmented` 已内置 | 所有自定义可点击区域用 `focusableClick(shape)` 代替裸 `clickable`，保证 D-pad 焦点有陶橙描边；焦点环只在非触控输入模式绘制，`keyActivatable` 与 `SearchField` 外框在触控模式不可聚焦（与 `clickable` 一致），触控打开的页面/抽屉绝不出现游离焦点环；需要「手柄整行单焦点（A 主操作 / X 菜单）但触屏只点行尾按钮防误触」的行统一用 `keyActivatable(shape)` + 内部控件 `canFocus = false`。页内 `Segmented` 页签通过 `PageTabsShortcut` 显式接管 `LB/RB`；提示条有操作时 `View`（`BUTTON_SELECT`）直接触发撤销。**焦点归还（`FocusReturn.kt`）**：上述 `:ui` 焦点停靠点都自动登记；`ModalLayer`（抽屉 / 对话框 / 菜单）关闭时把焦点还给打开它的那个停靠点（菜单项打开抽屉时归还给菜单的打开者），`NavHost` 每个目的地包一层 `FocusReturnScope`（`AppUi` 的 `screen<T>`），按返回键回到该页时按 composite key 把焦点还给离开前的卡片 / 行并滚入视野；只在按键/手柄模式生效，首次进入、触控模式或焦点已在别处（`LB/RB` 后的侧栏）时不抢焦点。`:app` 禁止自行 `requestFocus` 补救返回焦点 |

---

## 4. 导航、动效与空间预算

0. **一级导航只有 `游戏库 · 商店 · 设置`**：`商店` 根页 = 我的商店（每个已启用来源一块入口卡）+ 管理商店 + 可添加的来源，商品目录在商店 Tab 内；`设置` 根页 = 原系统页升级的设置总入口，首行 `游戏默认设置`（全局 SettingsCatalog，带返回），日志 / 许可证也归此 Tab。不得再按代码模块新增一级 Tab。

0.1 **下载入口全站唯一**：每个页头最右端是 `DownloadsEntry`（`ScreenHeader` 自动追加，自定义页头手动放；36dp，环形进度 + 领头游戏名 + 百分比 / 阶段 + `+N`，只在有进行中 / 暂停 / 失败任务时出现），点开 Shell 级唯一的 `GlobalDownloadsSheet`（网络 / 磁盘双曲线、可用空间、每项封面 + 阶段轨「下载 → 校验 → 加入游戏库」，小文件尾段与收尾校验写明原因）。列表里不再放下载汇总条；游戏详情页只在来源面板显示本游戏的 `InstallRow`。

1. **只允许两种切换动效**（保持全站手感一致，不发明第三套）：
   - **整页导航**：走 `NavHost` 统一转场（进入 `fadeIn(220ms) + slideInHorizontally(1/28)`，退出 `fadeOut(160ms)`，返回对称）；系统返回键天然正确。
   - **页内切换 / 筛选**：内容直接更新，仅由 `Segmented` 弹簧指示器（`NoBouncy, stiffness = 620f`）+ `AmphoraHaptics.tick` 表达切换。
2. **顶栏与首屏空间预算**：
   - 游戏库（主机式首页）：单行头部（标题+总计 / ≥ 6 个游戏时出现搜索 / `添加` 直达本机添加，手机把搜索放第 2 行）→ Spotlight 全出血舞台（`SpotlightBackdrop` 画在列表后面、铺满内容区整宽并延伸到头部与货架下方：整幅模糊氛围 + 右侧清晰主视觉（宽屏从头部下方 56dp 开始，手机为头部下方 40% 宽的横带），四边 DstIn 羽化进页面，不画边框；随滚动半速上移并淡出；文字层 `SpotlightBanner` 无底无框，宽屏舞台 248–300dp；商店封面自带 Logo 时标题降一级；会话正常结束后由它显示「刚刚结束 · 本次 时长」与日志入口，不再弹提示条）→ `最近游玩` 横版货架（焦点或首次点击切换 Spotlight，再点进详情；行尾渐隐不硬切标题）→ `全部游戏 · N` 网格（宽屏 `minCell 216dp`，Y700 横屏 4 列；手机 `168dp`）+ `全部/商店/本机` 筛选 + 排序。封面一律 Steam library header 比例 `HEADER_RATIO = 920:430`（插件缓存的商店头图本身就是这个比例，竖框会把它缩成一条细带）；Wine 工具不进首页（在 `设置 › Wine 工具`）；提示条在宽屏贴右下角。
   - 标准列表页走 `Screen(...)`（头部随列表整体滚动，不钉死硬裁切内容；顶部与底部各有画布渐隐，底部覆盖导航条 inset + 16dp）。自管滚动的 `FixedScreen` 列表（如浏览文件）用 `edgeToEdgeBottom = true` + `screenBottomInset()` 底部留白 + `verticalScrollEdgeFade(bottomFadeHeight)`，滚到手势条下方渐隐而非被硬切。
   - 浏览/搜索类列表页顶部工具区不超过 **2 行（总高 ≤ 96dp）**：第 1 行「返回 + 标题 + 弹性搜索框 + 操作图标」，第 2 行「频道/筛选 + 计数」；保证横屏平板首屏可见 ≥ 2 整行内容卡片。
3. **输入框与 IME 焦点契约**：
   - `BasicTextField` 必须在最外层配合 `decorationBox` 铺满整个可点击区域，**禁止把输入框嵌套在 `LazyColumn` 内部的 `BoxWithConstraints` 中**（会触发 `adjustResize` 子组合打断第三方输入法展开）。
   - 根部 `AppUi` 仅向 `ScreenInsets` 透传 `systemBars ∪ displayCutout`（不含 `ime`，避免软键盘动画逐帧重组整棵界面树）；含文本输入的抽屉/编辑器由 `AmphoraSideSheet` 局部 `imePadding()` 避让键盘。
   - 收起软键盘（返回键 / 输入法折叠键）、按键盘完成键、**用户手势拖动列表**（只监听 `DragInteraction.Start`，不监听 `isScrollInProgress` 以免误杀 `BringIntoView` 焦点）、或点击空白画布时，自动 `focusManager.clearFocus()`，**禁止失焦后光标残留闪烁**。
   - `SearchField` 采用主机级两段式焦点并保留 `value: String`（保护中文拼音 IME 组合态）：十字键停在 `48dp` 外框（内含 `36dp` 胶囊，与 `IconAction`、Compact 按钮、下载胶囊同为头部统一控件高度）高亮且不弹键盘，触控点按、手柄 `A` 或 `SearchFieldController.activate()`（如手柄 `Y`）切入编辑态聚焦文本并可靠拉起软键盘；编辑态下手柄 `B` / `Start` 收起键盘、保留关键词并回到外框，十字键上 / 下退出编辑并继续移动焦点（手柄永不困在输入框）；清除 `×` 占尾端 `44dp` 全高热区且支持焦点环。
   - 第三方插件伴生 `Activity`（如账号设置弹窗）若无法直接依赖 `:ui`，也须严格复用上述同一套暗色 Token、全屏隐藏状态栏与密码掩码规范。

### 手柄快捷键（shell 层）

- `ControllerInput` 在窗口层（`Window.Callback`）读取手柄键，先于 Compose 焦点路由：`LB/RB` 切换一级 Tab（焦点跟随到新 Tab 的侧栏项），`Y` 跳到游戏库并聚焦搜索；当 `LocalModalLayers` 存在活跃模态层（对话框 / 侧边抽屉 / 菜单）时自动静默，避免透传。
- 仅在最近一次输入来自手柄时，底部居中显示键位提示栏（`ControllerHints`）；任何触摸或 IME 弹出即隐藏。
