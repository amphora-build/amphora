# 16 · M4 `:sdk` 公开 API 审计（门禁 G1）

日期：2026-12-05
范围：`app.amphora:amphora-sdk`（`sdk/src/main/kotlin/app/amphora/sdk/`，`-Xexplicit-api=strict`；审计基线 `0.1.3-SNAPSHOT`，P5 落地后冻结为 `0.2.0`）。对应 15 §7.1 门禁 G1 中"`AmphoraSdk` 公开 API 审计完成，`LaunchPresentation` 形态定型"两项。本文只审计、不改代码；结论中的改动项待拍板后另行提交。

> 状态（2026-12-05）：§5 的 P1–P5 已全部落地并完成真机闭环，**门禁 G1 100% 关闭**。`GameLibrary.add(exe, rootDir, detectedAppId)` 传入正值优先于 `steam_appid.txt`；274 个公开声明 KDoc 补齐至 100%；12 §2.2 嵌入约定表补 JobScheduler 保留 ID 段与 `amphora-ui`/Compose 传递依赖两行；`sdk/consumer-rules.pro` 补齐 `WineDriver.framePresented()` 并加 `WineDriverKeepRulesTest` 反射守门；`:sample` R8 release 变体进 CI 门禁（普通 release APK 2.87 MB）并在 Galaxy S24 FTL 实机验证通过（`20261205-084738-sample-r8-verified`，零 `app.amphora.sdk.**` 额外 keep，**1/1 PASS / 25.1 s**）；`PUBLISH_VERSION` 冻结为 `0.2.0`，`tools/check-sdk-api.sh` + `tools/sdk-api-surface.sha256`（`sha256:7edaf7481f8fde126762498977902513cc3993b006d558514f46a6c0302a13c4`，274 条）纳入 `android.yml` 守护公开面。

---

## 一、结论

1. **边界成立**：公开面只有 7 个包、68 个顶层声明（259 个 `public` 成员级声明）；**没有**泄漏 `internal`、Compose、Android View 或 `:app` 专属类型。公开签名里出现的平台类型只有 `Context`、`Activity`、`Uri`、`File`、`@StringRes Int`，均属宿主必然持有的东西。`:sample` 与 `:app` 都只经 `AmphoraSdk.get(context)` 单例拿到 8 个子系统，没有第二条入口。
2. **可直接冻结的部分**（§3.1）：`AmphoraSdk` 门面、`SessionController` + `session/Session.kt` 全部状态类型、`RuntimeManager`/`RuntimeState`/`RuntimeError`、`GameLibrary`/`Game`/`AddResult`、`SettingsRepository`/`ResolvedSettings`/`SettingsCatalog` 常量、`PrefixStore`、`LogStore`、`DeviceInfo`/`Support`。这是 `:sample` 跑通 FTL E2E 实际用到的全部，也是 `:steam` 需要的全部。
3. **三处需要在 v0.2 前定型的粗糙点**（§3.2，细节见 §4）：
   - **`LaunchPresentation` 形态**：现状（`floodColor` / `hostActivity` 弱引用 / `awaitReadyToPresent` / `launchStartedAt`，全可省）可以定型，但 `floodColor` 和 `awaitReadyToPresent` 是 `:app` 的 Compose 转场专用，`:sample` 只用 `hostActivity`。结论：**保留四个字段不删**（D1：它们已有两个宿主实际消费，`:sample` 用默认值即是第二实现），只补 KDoc 说明默认行为与线程约束。
   - **`GameLibrary.add(exe, rootDir)` 没有来源/AppID 参数**：`detectedAppId` 只从 exe 旁的 `steam_appid.txt` 推断。15 §一.3 写的"`GameLibrary.add(...)`（已含 `detectedAppId`）"**不准确**：`:steam` 下载完一个 depot 后要让 `SteamGameId` 修正链路生效，只能靠 `settings.setGame(game, STEAM_APP_ID, …)` 二次写入，或在磁盘上伪造 `steam_appid.txt`。这是 M6.0 "对 `:sdk` 改动 0" 的唯一反例，需在 v0.2 前补 `add(exe, rootDir, detectedAppId: Long? = null)` 一个可选参数（§5 P1）。**已落地**：签名与语义同 §4.2，传入正值优先于文件推断。
   - **`:sdk` POM 强依赖 `amphora-ui`**：`SessionActivity` / `SessionOverlay` / `SessionHudOverlay` / `VirtualGamepadOverlay` 四个 `internal` 文件 import `app.amphora.ui`，所以"零 `:ui` 宿主" `:sample` 的 APK 仍带 Compose + `:ui`。这不是 API 泄漏，是**体积与主题约束**（宿主必须接受 `Theme.Amphora.Session` 及 Compose 运行时）。12 §2.2 已明确"暂不拆出（D1）"，本文维持该决定，只要求写进嵌入约定。
4. **KDoc 覆盖率 50%**（259 个公开声明中 129 个无文档；68 个顶层类型中 20 个无文档），不达"全部带 KDoc"。缺口集中在 sealed 子类与数据类字段，补齐是纯文档工作（§5 P2）。
5. **`DiagnosticReport` 与 `AmphoraLocale` 是两个边缘公开对象**：前者是纯函数（`format(logText, …): String`）且 `:app` 在用，可留；后者是宿主级语言切换工具，和引擎无关，但 `:app` 的 5 处调用都依赖它，且它控制 SDK 字符串资源（错误文案、`labelRes`）的本地化，**留在 v0.2 但标记为"宿主辅助"**，不算引擎契约。

---

## 二、公开 API 全景清单

统计口径：`rg '^\s*(@\w+\s+)*public '`，排除 `internal/` 目录；`internal/` 下无任何 `public` 声明（`rg -l` 为空）。

| 包 | 顶层公开类型 | 说明 |
|---|---|---|
| `app.amphora.sdk` | `AmphoraSdk`、`AmphoraLocale`、`AppLanguage` | 门面单例（`get(context)`；`recipe`/`runtime`/`settings`/`mono`/`prefixes`/`library`/`logs`/`sessions`、`dataDir`、`sideloadDir`、`suspend device()`）；语言工具 |
| `engine` | `DeviceInfo`、`Support`、`RuntimeManager`、`VerifyResult`、`RuntimeState`、`InstallPhase`、`InstalledRuntime`、`RuntimeError`、`Recipe`、`RuntimeArtifact`、`AddonArtifact`、`Component`、`GameFix`、`FixMatch`、`MonoManager`、`AddonState`、`AddonResult`、`RuntimeManifest`、`WineInfo`、`D3dInfo`、`MesaInfo`、`WglInfo`、`FexInfo`、`MediaInfo`、`FossilizeInfo` | 25 个，占公开面的 37%；其中 `RuntimeManifest` 及 7 个 `*Info` 只是 runtime 清单 JSON 的镜像 |
| `container` | `PrefixStore`、`PrefixInfo`、`PrefixRecord`、`TemplateInfo` | `info/list/template/reset/delete`；`prepare()` 已是 `internal` |
| `library` | `GameLibrary`、`Game`、`PeArch`、`BuiltinTool`、`AddResult` | `games: StateFlow<List<Game>?>`、`find/iconFile/ensureIcon/inspect/add/rename/remove/refresh` |
| `logs` | `LogStore`、`LogFile`、`DiagnosticReport` | `list/file/shareUri/tail/delete/clear`；`prune()` 已 `internal` |
| `session` | `SessionController`、`LaunchTarget`、`LaunchPresentation`、`SessionPhase`、`LaunchStep`、`SessionState`、`LiveSession`、`SessionProblem`、`EndedSession`、`LaunchResult`、`LaunchPreview` | `state: StateFlow<SessionState>`、`preview/launch/resume/end/refresh` |
| `settings` | `SettingsCatalog`、`SettingsRepository`、`SettingSpec`、`SettingGroup`、`SettingLevel`、`SettingScope`、`SettingType`、`ChoiceOption`、`SettingDoc`、`ValueSource`、`Availability`、`ResolvedSetting`、`ResolvedSettings`、`EffectiveConfig`、`ConfigEntry`、`Resolution`、顶层 `fun splitArgs` | 17 个；`SettingsStore`、`ConfigBuilder`、`Catalog*.kt` 的 `add*Settings()` 均 `internal` |

**合计 68 个顶层声明（67 类型 + 1 顶层函数），259 个 `public` 声明。**

核对项：

| 检查 | 结果 |
|---|---|
| 泄漏 `internal` 类型到公开签名 | 无。所有 `internal constructor` 的类（`RuntimeManager`、`MonoManager`、`PrefixStore`、`GameLibrary`、`LogStore`、`SessionController`、`SettingsRepository`、`SettingSpec`、`SettingType.Text`）都只能经 `AmphoraSdk` 或目录拿到，宿主不能自行构造 |
| 泄漏 Compose / `:ui` 类型 | 无。`LaunchPresentation.floodColor` 是 ARGB `Int?`，不是 `androidx.compose.ui.graphics.Color` |
| 泄漏 Android View 类型 | 无。嵌入单元是 `SessionActivity`（`internal`、`exported=false`），宿主不持有任何 View |
| `:app` 专属类型 | 无。`LaunchPresentation` 四字段是唯一为 `:app` 转场加的东西，但 `:sample` 以默认值使用，属"同一接口两种用法" |
| 公开 `@Serializable` 类型 | `Recipe`、`RuntimeArtifact`、`AddonArtifact`、`Component`、`GameFix`、`FixMatch`、`RuntimeManifest` 系列、`Game`、`PeArch`、`PrefixRecord`、`SessionPhase`。`kotlinx-serialization` 是 `implementation` 依赖，宿主编译不需要它；但 `Game` / `PrefixRecord` 同时是磁盘格式（`library.json`、`.amphora/prefix.json`），字段演进受 D11 迁移边界约束 |
| 硬编码英文 + `labelRes` 双轨 | `SessionPhase`、`LaunchStep`、`SessionProblem`、`InstallPhase`、`Component`、`PeArch`、`BuiltinTool`、`SettingGroup/Level/Scope`、`Support.*reason` 都同时带英文 `label` 与 `@StringRes labelRes`。英文串是日志与测试用，宿主应只用 `labelRes`；需 KDoc 写明 |
| KDoc | 259 中 130 有、129 无（50%）；20 个顶层类型无 KDoc：`AddResult`、`LiveSession`、`EndedSession`、`LaunchResult`、`SessionPhase`、`Support`、`InstallPhase`、`VerifyResult`、`WineInfo`、`PrefixInfo`、`LogFile`、`SettingGroup`、`SettingScope`、`SettingType`、`ChoiceOption` 等 |
| 公开面被谁使用 | `:app` 使用 68 个类型中的 56 个；`:sample` 使用 11 个（`AmphoraSdk`、`DeviceInfo`、`RuntimeState`、`Support`、`AddResult`、`BuiltinTool`、`Game`、`LaunchPresentation`、`LaunchResult`、`LaunchTarget`、`SessionState`）。`:app` 与 `:sample` 都不用的：`RuntimeManifest` 的 7 个 `*Info`、`PrefixRecord`、`Resolution`、`splitArgs`、`SettingDoc`、`ConfigEntry.ENGINE`、`FixMatch` |

---

## 三、宿主与 `:steam` 视角

### 3.1 可冻结为 v0.2 契约（不改签名）

| API | 判据 |
|---|---|
| `AmphoraSdk.get(context)` 及 8 个子系统属性、`dataDir`、`sideloadDir`、`device()` | 两个宿主唯一入口；`:wine` 进程懒加载约束已写进 12 §2.2 |
| `SessionController.state/preview/launch/resume/end/refresh` + `SessionState/LiveSession/EndedSession/LaunchResult/LaunchStep/SessionPhase/SessionProblem/LaunchPreview` | `:sample` E2E 已走通 `Idle → Launching → Live(Running) → Idle(last)`；sealed 类型新增子类对 Kotlin 宿主是源码级破坏，但 `when` 分支在 `-Xexplicit-api` 下必然穷举，可接受 |
| `RuntimeManager.state/current/artifact/install/cancel/refresh/uninstall/verify` + `RuntimeState/RuntimeError/InstallPhase/InstalledRuntime` | 状态机完整，错误类型带 `message(context)` 本地化 |
| `GameLibrary.games/find/add/rename/remove/refresh/inspect/iconFile/ensureIcon` + `Game/PeArch/AddResult` | 返回值用 `String?` 错误文案（`rename/remove/refresh`）与 sealed（`add`）两种风格并存，功能完整；`add` 签名见 §4.2 |
| `SettingsRepository.specs/global/game/resolve/setGlobal/setGame/resetGlobal/resetGame` + `ResolvedSettings/ResolvedSetting/ValueSource/Availability/SettingSpec` 族 + `SettingsCatalog` 15 个 id 常量 | D6/D15 全部可从公开面读到（分组、说明、默认值、理由、来源层、可用性） |
| `PrefixStore.info/list/template/reset/delete` + `PrefixInfo/TemplateInfo` | `prepare()` 已收回 `internal`，宿主只能看和删 |
| `LogStore.*` + `LogFile` | `shareUri` 走 `${applicationId}.amphora.logs`，按宿主应用 ID 隔离 |
| `DeviceInfo/Support` | D4 判定在 SDK 内，宿主不能也不需要重写 |
| `Recipe/RuntimeArtifact/AddonArtifact/Component/GameFix/FixMatch` | 只读数据，宿主用来展示 |

### 3.2 粗糙点 / 隐式约束（按影响排序）

| # | 现象 | 影响 | 处置 |
|---|---|---|---|
| R1 | `GameLibrary.add(exe, rootDir)` 不能传 `detectedAppId`，只从 `steam_appid.txt` 推断 | `:steam`（M6.0）注册下载好的游戏时必须二次 `setGame(STEAM_APP_ID)` 或写假文件，与 15 §一.3 "0 改动" 矛盾 | ~~v0.2 前加可选参数（§5 P1）~~ **已落地**：`add(exe, rootDir, detectedAppId: Long? = null)`，正值优先于文件推断。**不**加 `source` 枚举或 `GameOrigin` 接口：第二来源落地前只需要一个 `Long?` |
| R2 | `:sdk` POM `implementation(project(":ui"))` → `amphora-ui` 成为传递依赖；会话内菜单/HUD/虚拟手柄皮肤不可替换 | 零 `:ui` 宿主仍打包 Compose 与 `:ui`（体积、主题继承 `Theme.Amphora.Session`） | 维持 12 §2.2 "暂不拆出（D1）"，在嵌入约定表加一行"传递依赖与体积"。不加 `SessionOverlayFactory` |
| R3 | `LaunchPresentation` 的 `floodColor`/`awaitReadyToPresent` 只有 `:app` 用；`awaitReadyToPresent` 在哪个线程/调度器调用、超时行为未写 | 第三方宿主不知道何时该用；误用会卡住启动 | 保留字段，补 KDoc：调用方 `SessionController.launch` 的协程上下文、无超时、宿主需自行 `withTimeout`。形态定型即满足 G1 |
| R4 | 英文 `label` 与 `labelRes` 双轨 | 宿主可能直接显示英文 `label`，绕过本地化 | KDoc 标注 `label` 仅用于日志；不删字段（`DiagnosticReport`、测试在用） |
| R5 | `MonoManager` 为具体类，但其状态类型已叫 `AddonState/AddonResult`，`Recipe.mono: AddonArtifact?` | G4（`vc_redist`/DirectX/.NET）落地时需要第二个 manager | 符合 D1：现在**不**抽 `AddonManager`；命名已为泛化留好位置，到 G4 再把 `MonoManager` 改为 `AddonManager(artifact)` 实例并保留 `sdk.mono` 作为便捷属性 |
| R6 | `DiagnosticReport` 公开但依赖 `internal const DEFAULT_WINEDEBUG` 与 `amphora:` 日志行格式 | 日志格式是 SDK 内部协议，宿主拿到的只是 Markdown 字符串 | 可留；KDoc 声明输出格式不保证稳定 |
| R7 | `RuntimeManifest` 及 7 个 `*Info` 公开且 `@Serializable`，但两宿主都未使用 | 任何 runtime 清单字段变化都变成公开 API 变化 | v0.2 先留（`InstalledRuntime.manifest` 要暴露版本号给"关于"页）；v0.3 评估是否只保留 `RuntimeManifest.name/format` |
| R8 | `GameLibrary.rename/remove/refresh` 返回 `String?` 错误文案，`add` 返回 sealed | 两种错误风格 | 不改：文案已本地化，宿主直接显示即可；统一成 sealed 要动 `:app` 四处，收益小 |
| R9 | `AmphoraLocale` 把"应用语言"存到 `noBackupFilesDir/amphora-locale`（API < 33），并要求宿主在 `attachBaseContext` 调 `wrap()` | 不是引擎职责，但 SDK 自身的 `R.string` 本地化依赖它 | 保留，归类为"宿主辅助 API"，KDoc 写明非必需 |
| R10 | `PrefixRecord` 公开且是磁盘格式 | 宿主只经 `PrefixInfo.record` 读 | 可留；字段只加不改（D11 边界） |

### 3.3 宿主接入清单（核对 `:sample` 合并清单与源码）

| 项 | 现状 | 核对结果 |
|---|---|---|
| 合并权限 | `INTERNET`、`ACCESS_NETWORK_STATE`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE`、`POST_NOTIFICATIONS`、`VIBRATE`（`sdk/src/main/AndroidManifest.xml`） | 与 12 §2.2 一致；`MANAGE_EXTERNAL_STORAGE` 由宿主自行声明 |
| `:wine` 进程 | `SessionActivity`（`singleTop`、`exported=false`、`Theme.Amphora.Session`）、`SessionService`、`SessionWarmup` 三者 `android:process=":wine"` | 宿主 `Application.onCreate` 在 `:wine` 里也会跑，不能构造 `AmphoraSdk`；`:app` 已懒加载，`:sample` 用 `by lazy` |
| 前台服务 | `SessionService` `foregroundServiceType="specialUse"` + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 说明 | 上架 Play 需宿主按 specialUse 填声明 |
| JobScheduler | `ShaderUploadJobService`（`BIND_JOB_SERVICE`）。API 34+ 用命名空间 `amphora_shader_upload`，ID 为 gameId 哈希全 32 位；API 31–33 落在保留段 `0x414D0000..0x414DFFFF`（`'A''M' << 16`） | 宿主在 API 31–33 上不得使用该 ID 段；此约束目前只在 `internal` 常量的 KDoc 里，**未写进 12 §2.2 嵌入约定表**（§5 P3） |
| `LogFileProvider` | authority `${applicationId}.amphora.logs`，`exported=false`、`grantUriPermissions=true` | 按应用 ID 隔离，无冲突 |
| R8 consumer rules | `sdk/consumer-rules.pro` 只 keep `internal.driver.WineDriver` 的 `native` 方法与 8 个 JNI 回调（`createDesktopView` … `gamepadRumble`） | 公开 API 本身不需要 keep（宿主直接引用即保留）；`@Serializable` 类由 kotlinx 插件生成 `$serializer`，R8 默认保留。**缺口**：`LogFileProvider` 与 `ShaderUploadJobService` 靠清单引用保留，无需规则；但 `Game`/`Recipe` 若被宿主全量 R8 且启用 `-allowaccessmodification`，`@SerialName` 字段名不受影响（序列化用注解名）。结论：现有规则足够，v0.2 只需在 `:sample` 加一个 `minifyEnabled=true` 的 release 构建做门禁（§5 P4） |
| 设备与 ABI | 仅 `arm64-v8a`、`minSdk 31`、单会话 | 由 `DeviceInfo.support` 与 `LaunchResult.Busy` 暴露 |
| 备份 | SDK 不声明 `data_extraction_rules`，宿主须自行全排除 | `:app`、`:sample` 均已做 |
| 传递依赖 | `api(kotlinx-coroutines-android)`；`amphora-ui`、`activity-compose`、`lifecycle-runtime-compose`、`core-ktx`、`serialization-json`、`xz` 为 `implementation`（经 POM 传递到运行时） | 宿主编译只需 coroutines；运行时体积含 Compose（R2） |

---

## 四、三个焦点问题

### 4.1 `LaunchPresentation` 定型（G1 显式要求）

现状四个构造参数全部可省，默认"独立任务 + SDK 进入动画"。`:app` 全用（`AppGraph.kt:230–233`），`:sample` 只给 `hostActivity`。两宿主用法不同即是 D1 要求的"第二实现"，**形态定型为现状**，v0.2 冻结：
- 不改成 `interface`/builder；不加 `exitPresentation`（返回转场由宿主观察 `SessionState.Idle(last)` 自行处理，`:app` 的 `ReturnFlood` 已证明可行）。
- 缺的只是 KDoc：`awaitReadyToPresent` 在 `launch()` 调用方的协程上下文执行、不设超时；`floodColor` 为 `null` 时使用 `Theme.Amphora.Session` 的窗口背景；`hostActivity` 弱引用在 `isFinishing/isDestroyed` 时退回独立任务（已写）。

### 4.2 `GameLibrary.add()` 对 `:steam` 的缺口

`Game.detectedAppId` 的语义是"从 `steam_appid.txt` 读到的"，`:steam` 从 PICS 拿到的是权威 AppID，两者来源不同但在 `SettingsRepository.effectiveAppId()` 里走同一条路（用户 `STEAM_APP_ID` 设置 > `detectedAppId`）。最小改动：

```kotlin
public suspend fun add(exe: File, rootDir: File? = null, detectedAppId: Long? = null): AddResult
```

传入值优先于文件推断，字段名与语义不变（"启动前已知的 AppID"）。**不**加 `source: GameSource` 枚举、**不**加 `GameProvider` 接口——`:steam` 需要"这款游戏是 Steam 装的"这一事实时，用它自己的 app-private 目录（`files/amphora/steam/<appid>/`，15 §2.2）即可反查，`:sdk` 不必知道。

**已落地（2026-12-05）**：按上述签名实现，非正值回退到文件推断；`GameLibraryTest` 新增三条（无文件时存传入值、传入值盖过文件、非正值回退），并有 `resolve → EffectiveConfig.steamAppId` 一致的单测。

### 4.3 `MonoManager` vs `AddonManager`

`AddonState`/`AddonResult`/`AddonArtifact` 已经是泛化命名，`MonoManager` 类名是唯一 Mono 专属的地方。按 D1，G4 的 `vc_redist` 落地前不抽象。到时的改动路径：`MonoManager` → `AddonManager(artifact: AddonArtifact?, …)`，`AmphoraSdk.mono` 保留为 `addons[Mono]` 的别名；`PrefixStore.syncMono()` 推广为按组件链接。这不影响 v0.2 冻结：类名变更可以用 `typealias MonoManager = AddonManager` 过渡一个版本。

---

## 五、v0.2 稳定前的最小改动（按优先级）

| 优先级 | 改动 | 判据（完成即过） | 状态 |
|---|---|---|---|
| **P1** | `GameLibrary.add(exe, rootDir, detectedAppId: Long? = null)`，传入优先于 `steam_appid.txt`；同步修正 15 §一.3 的表述 | `:sdk` 单测：传 AppID 的 `add` 结果 `detectedAppId` 等于传入值且 `resolve(game)` 的 `EffectiveConfig.steamAppId` 一致；`:app`/`:sample` 不改仍编译 | ✅ 2026-12-05 |
| **P2** | 补齐 129 处缺失 KDoc，重点：20 个无文档顶层类型、`LaunchPresentation` 线程/超时约束（§4.1）、所有 `label` 标注"仅日志用，界面用 `labelRes`"、`DiagnosticReport.format` 输出格式不稳定声明 | `rg` 复查公开声明前两行内含 `*/` 或 `/**` 的比例 = 100%；Dokka 不必引入 | ✅ 2026-12-05 |
| **P3** | 12 §2.2 嵌入约定表补两行：① API 31–33 JobScheduler 保留 ID 段 `0x414D0000..0x414DFFFF`；② `amphora-sdk` 传递依赖 `amphora-ui` + Compose，宿主必须接受 `Theme.Amphora.Session` | 文档行存在，与 `ShaderUploadJobService` 常量一致 | ✅ 2026-12-05 |
| **P4** | `:sample` 增加 `minifyEnabled = true` 的 release 变体并进 CI 嵌入性门禁（`:sample:assembleRelease -Pamphora.sample.useMavenLocal=true`） | 混淆后 APK 在 Y700 或 FTL 跑通现有 E2E（`SampleActivity` 启动 Notepad 到 `Running` 并退出） | ✅ 2026-12-05（构建门禁；FTL 首跑另记） |
| **P5** | `PUBLISH_VERSION` 由 `0.1.3-SNAPSHOT` 升到 `0.2.0`；在 `docs/TRACKING.md` 记录 v0.2 冻结的 68 个顶层声明清单哈希（`rg` 输出的 sha256） | 后续 PR 改动公开签名时 CI 比对哈希失败即提示 | ✅ 2026-12-05：`0.2.0` 冻结哈希 `7edaf7481f8fde126762498977902513cc3993b006d558514f46a6c0302a13c4`（274 条 `path:signature`，`tools/sdk-api-surface.sha256`）；实际落地为 `tools/check-sdk-api.sh`（可移植 `find`+`grep`/`sed`+`LC_ALL=C sort`，漂移时输出真实 diff，`--update` 有意更新），进 `android.yml` 紧随 Shell lint |

**不做**（D1/D5 判定为过度设计）：`SessionOverlay` 皮肤接口、`AddonManager` 抽象、`GameSource`/`GameProvider`、`LaunchPresentation` builder、错误类型统一为 sealed、Dokka 站点、Kotlin Binary Compatibility Validator（公开面只有 68 个类型，P5 的哈希比对够用；若 v0.3 公开面翻倍再引入）。

P1–P5 已于 2026-12-05 全部完成，**G1 关闭**（仅剩 R8-minified `:sample` 的 FTL 复测作为 P4 实机补证在途）；G2（注册表差异重放）与 G4 属 `:sdk` 内部演进，不改公开面。
