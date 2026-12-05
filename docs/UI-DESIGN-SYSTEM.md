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

---

## 3. `:ui` 官方组件清单（复用前必查）

| 类别 | `:ui` 组件 | 规范 |
|---|---|---|
| **输入与搜索** | `TextInput`、`SearchField`、`Modifier.clearFocusOnKeyboardDismiss()` | **严禁在 `:app` 里直接写裸 `BasicTextField`**。所有搜索栏统一用 `SearchField`，所有文本输入必须带 `clearFocusOnKeyboardDismiss()` |
| **按钮与操作** | `AmphoraButton`（`Primary` / `Secondary` / `Ghost` / `Danger`）、`IconAction` | 顶栏图标操作一律用 `IconAction`，避免手搓不同尺寸的 `IconButton` |
| **切换与筛选** | `Segmented`（2–4 项同级互斥切换，内置弹簧滑块）、`Chip`（横向多选/频道/开关）、`AmphoraSwitch` | `Segmented` 只用于 2–4 项固定维度（如排序、配置档位），**禁止用来承接可扩展的动态列表（如插件来源）** |
| **容器与列表** | `Backdrop`、`Panel`、`SectionHeader`、`ListRow`、`Hairline`、`EmptyState`、`AmphoraSideSheet` | 列表区块标题统一 `SectionHeader`；辅助预览/操作用 `AmphoraSideSheet` |
| **封面与状态** | `GameCover(aspectRatio = ...)`、`GameCoverBackdrop`、`StatusPill`、`StatusDot`、`Tag`、`ProgressTrack`、`Readout`、`KeyValueRow` | 竖版游戏库卡片默认 `3f / 4f`，横版商店来源卡片传 `aspectRatio = 4f / 3f`，禁止在 `:app` 复制 `GameCover` 占位/暗角实现 |
| **触觉与动效** | `AmphoraHaptics`、`Modifier.pressScale(...)`、`rememberAnimatorScale()`、`scaledMs()` | 卡片点击统一用 `Modifier.pressScale`，禁止散写 `collectIsPressedAsState` + `graphicsLayer` |

---

## 4. 导航、动效与空间预算

1. **只允许两种切换动效**（保持全站手感一致，不发明第三套）：
   - **整页导航**：走 `NavHost` 统一转场（进入 `fadeIn(220ms) + slideInHorizontally(1/28)`，退出 `fadeOut(160ms)`，返回对称）；系统返回键天然正确。
   - **页内切换 / 筛选**：内容直接更新，仅由 `Segmented` 弹簧指示器（`NoBouncy, stiffness = 620f`）+ `AmphoraHaptics.tick` 表达切换。
2. **顶栏与首屏空间预算**：
   - 标准列表页走 `Screen(...)`（头部随列表整体滚动，不钉死硬裁切内容）。
   - 浏览/搜索类列表页顶部工具区不超过 **2 行（总高 ≤ 96dp）**：第 1 行「返回 + 标题 + 弹性搜索框 + 操作图标」，第 2 行「频道/筛选 + 计数」；保证横屏平板首屏可见 ≥ 2 整行内容卡片。
3. **输入框与 IME 焦点契约**：
   - `BasicTextField` 必须在最外层配合 `decorationBox` 铺满整个可点击区域，**禁止把输入框嵌套在 `LazyColumn` 内部的 `BoxWithConstraints` 中**（会触发 `adjustResize` 子组合打断第三方输入法展开）。
   - 收起软键盘（返回键 / 输入法折叠键）、按键盘完成键、开始滚动列表、或点击空白画布时，必须自动 `focusManager.clearFocus()`，**禁止失焦后光标残留闪烁**。
   - 第三方插件伴生 `Activity`（如账号设置弹窗）若无法直接依赖 `:ui`，也须严格复用上述同一套暗色 Token、全屏隐藏状态栏与密码掩码规范。
