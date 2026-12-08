# 15 · M6 轻量 Steam 集成：设计与可行性调研

日期：2026-12-05（2026-12-07 边界修订）  
范围：在 **D3（不做完整 Steam 客户端，只实现需要的部分）**、**D1（不留第二实现之前的抽象）** 与 **M4 SDK 边界**不变的前提下，评估"登录 + 按需拉取 depot + 运行期 Steamworks 依赖 + 云存档"的最小可行切面、边界与风险。本文是调研与设计基线，不是实施记录；拍板后决策条目回写 `12-REWRITE-DESIGN.md`，实施证据进 `TRACKING.md`。

> **2026-12-07 架构与隔离边界修订**：
> 1. **彻底进程外隔离**：Steam 集成已由下文最初设想的"仓库内 `:steam` 模块"全面迁移为独立组织、独立仓库的伴生插件 **`depotcore`**（消费 `build.amphora:amphora-plugin-api`），Amphora 主仓与 `:sdk` **零 Steam 代码、零第三方二进制**。
> 2. **补入 2026 社区主流运行期路线**：在 §3.2 原有 A/B/C/D 之外，社区已验证**路线 E（无头宿主直驱官方 `steamclient(64).dll`，代表：`125hz/madeira-dock`、`GameNative steamhost`）**——无 CEF 开销、直接运行在 Bionic Proton-Wine + FEX 内、完整覆盖 `steam_api` / SteamStub / 成就 / 联机，是当前优先 PoC 方向。
> 3. **隔离优先于过度审查**：Amphora 本体坚持零商店逻辑、零第三方二进制与零内置 DRM 工具；独立伴生插件在用户显式启用后，通过 [17-PLUGIN-ARCHITECTURE.md](17-PLUGIN-ARCHITECTURE.md) §6.3 的通用 `1.1` 运行期能力位（注册表片段、非引擎 `env`、辅助运行时/包装器、一次性只读 fd 令牌交接）接入，不在宿主协议层对外部独立插件做额外的人为封堵。

---

## 一、核心结论与边界

1. **M6 做什么**：一个**独立可选的 Gradle 模块 `:steam`**（AAR `build.amphora:amphora-steam`），只提供四件事：① Steam 账号登录（QR 优先，Refresh Token 加密持久化）；② 读取用户已拥有的游戏库（PICS）并把一款游戏的 Windows depot 按需下载到本地；③ 把下载结果以普通 `Game` 的身份注册进 `:sdk` 的游戏库（`steamAppId` 填上，`SteamGameId` 修正链路即刻生效，13 §2）；④ 启动前 / 退出后的云存档同步。
2. **Amphora 本体明确不做**：不做完整 Steam 客户端 / `steamwebhelper` / Big Picture / 商店 / 好友聊天 / 创意工坊 / 远程畅玩；不跑真实 `steam.exe`；**Amphora 主仓与 `:sdk` 不内置、不打包任何第三方商店二进制、Steamworks 模拟器或 GPL/LGPL-3.0 组件**（全部通过独立 Companion APK 物理隔离，由用户按需自行安装启用，宿主协议不做额外审查）。
3. **对 M4 边界零侵入**：`:sdk` 保持零 Steam 依赖——`AmphoraSdk` 不新增任何 Steam 类型，`:sample` 继续只依赖 `:sdk` 构建即是门禁。`:steam` 只经 `:sdk` **已有的公开 API** 工作：`GameLibrary.add(exe, rootDir, detectedAppId)`（`detectedAppId` 参数已随 G1/P1 落地，传入正值优先于 `steam_appid.txt` 推断）、`SessionController.launch()` / `state`、`SettingsRepository`。两处确实缺口（见 §五、§四）等 `:steam` 这个"第二实现"真的落地时再在 `:sdk` 开最小接口，符合 D1 与 12 §2.2 备忘表（"游戏身份 / 内容来源 / 游戏库：接 Steam 时再定"）。
4. **运行期 Steamworks 按工程效果分层解耦**：基础下载阶段先覆盖 (a) 类无 DRM 游戏；(b) 类标准 `steam_api` 与 (c-1) 类 SteamStub 游戏由**独立伴生插件**按需选用运行期方案——优先评估无头官方 `steamclient(64).dll`（路线 E，完整覆盖联机/云存档/SteamStub），必要时可与独立离线轻量运行期模式（路线 D，注意与 MIT 核心库的许可隔离）并存；(c-2) 类内核反作弊（EAC/BattlEye）与 Denuvo 仍标为不支持。
5. **合规底线**：只做 Valve 公开 Steam 网络协议上、以用户本人账号完成的**合法订阅内容下载与运行**；凭据只存 Android Keystore 包裹的 Refresh Token，不存密码，不经任何 Amphora 服务器中转（`cache.amphora.build` 只见 `(steamAppId, exeSha256)`，永不见账号信息）。

---

## 二、协议与下载链路

### 2.1 登录认证

Steam 现行登录是 CM（Connection Manager）上的 Protobuf 服务 `Authentication`：`BeginAuthSessionViaQR` / `BeginAuthSessionViaCredentials` → 轮询 `PollAuthSessionStatus` → 得到长期 **Refresh Token（JWT）** 与短期 Access Token → 用 Refresh Token 作 `CMsgClientLogon.access_token` 登录 CM；之后用 `GenerateAccessTokenForApp`（带续期）刷新。QR 方式由手机 Steam App 扫码确认，**不经过我们的 UI 输入密码**，天然避免了密码与 Steam Guard 验证码落入第三方 App 的问题，是默认入口；账号密码 + Guard 码登录只作备选（Guard 仍走 Valve 自己的流程）。

| 候选 | 语言 / 许可 | 覆盖 | 评价 |
|---|---|---|---|
| **JavaSteam**（`in.dragonbra:javasteam`，SteamKit2 的 Java 移植） | Kotlin/Java，**MIT** | CM 连接（WebSocket / TCP）、`Authentication` QR / 凭据、PICS、`SteamApps`、`SteamCloud`、`SteamUserStats`，附 `javasteam-depotdownloader` 子模块 | **选用**。Android 可直接依赖的唯一成熟实现；MIT 与 AAR 嵌入零冲突；Pluvia / GameNative / Bannerlator 均在用（社区已踩过 BC provider、登录竞态等坑） |
| SteamKit2 | C#，LGPL-2.1 | 协议事实标准 | 只作协议参考（Protobuf 定义与消息语义的权威出处） |
| DepotDownloader | C#，GPL-2.0 | 完整 depot 下载流程 | 只参考流程与边界条件（manifest request code、chunk 校验、多 CDN 轮询）；GPL-2.0 代码不移植 |
| Pluvia / GameNative `SteamService.kt` | Kotlin，GPL-3.0 | Android 上的全套集成（含 Goldberg 启动） | **只读参考**（12 §4 "许可"：给人嵌入的路线不能带 GPL-3）；同时它把 4.5k 行塞进一个 Service，是反例 |

**凭据持久化**：只存 Refresh Token、Steam ID、账号名，用 **Android Keystore AES-GCM**（`setUserAuthenticationRequired(false)`，设备绑定、不可导出）包裹后写在 `:steam` 的 app-private 目录；Access Token 只留内存。`data_extraction_rules.xml` 排除备份（宿主已全排除，12 §2.2）。登出 = 调 `RevokeRefreshToken` + 本地擦除。

### 2.2 AppInfo / PICS / Manifest / Chunk

```
CM: PICSGetProductInfo(appid)       → appinfo VDF：depots、branches(public).manifests、config.installdir、launch[]、installscript 路径、common.oslist
CM: GetDepotDecryptionKey(depotid)  → 32 字节 depot key（仅拥有者可得；拿不到 = 无权，直接停）
CM: ContentServerDirectory.GetManifestRequestCode(depot, manifest, branch)   → 必填（2021 起），有效期短
CM: ContentServerDirectory.GetServersForSteamPipe(cell)                       → CDN 列表（含 Steam Cache / Akamai / 自建）
CDN: /depot/<d>/manifest/<m>/5/<code> → zip 内 protobuf：payload(文件表)+metadata+signature；文件名经 depot key AES 加密
CDN: /depot/<d>/chunk/<sha1>          → AES-256：前 16 B 为 ECB 加密的 IV，其余 CBC；解密后按头部 'VZ'(LZMA) / 'VSZ'(Zstd, 2024+) 解压；校验解压后 sha1 == chunk id，再校验整文件 sha1
```

实现要点（都来自 DepotDownloader 已踩的坑，不自创）：

- **只拉 Windows public 分支**，按 `oslist`/`osarch` 过滤 depot；DLC depot 按 `dlcappid` 归属，按用户拥有的许可证（`CMsgClientLicenseList` → 包 → appid）决定是否拉。
- **按需而非全量**：可以用 manifest 里的文件表先展示"安装大小 / 需要的磁盘"，并允许跳过语言包 depot（`config.language`）。这就是 D3 说的"只下载需要的部分"的全部含义，**不是**"部分游戏文件按需流式加载"——那是 Steam 客户端都没做的事。
- **断点续传**：以 chunk（典型 ≤ 1 MiB）为原子单位，文件先写 `<name>.part` 稀疏预分配，`state.json` 记录已完成 chunk 位图；进程被杀后按位图续传，不做 HTTP Range（CDN chunk 本身就是小对象）。多 CDN 轮询 + 单 CDN 连续失败降权；并发 4–8 连接即可打满手机 Wi-Fi。
- **版本更新**：保存已安装 `manifestid`，新旧 manifest 做 chunk 级 diff，只拉变化 chunk（Steam 客户端同一思路）。
- **存储落点**：**默认 app-private**（`files/amphora/steam/<appid>/`，Wine 要真实路径，这里天然满足，`D:` 映射照旧），不需要任何存储权限，也不受 SAF 的 `ParcelFileDescriptor` 性能拖累；可选"共享存储"仅在宿主已拿到 `MANAGE_EXTERNAL_STORAGE`（12 §2.2 嵌入约定）时提供，用于 100 GB 级游戏放到外置卡。磁盘预算：下载前用 `StorageManager.getAllocatableBytes()` 比对 manifest 总大小 + 10% 余量，不足就不开始；中途空间告警经 `StorageManager` 回调暂停。

**缓存与缓存键**：appinfo 按 `change_number` 缓存；depot key 与 refresh token 同级加密保存（它能解密 CDN 内容，属于敏感材料）。

---

## 三、运行期 Steamworks 依赖（最难部分）

### 3.1 分类

| 类 | 特征 | 占比与例子 | M6 立场 |
|---|---|---|---|
| **(a) 无 DRM / 纯文件** | 目录里没有 `steam_api*.dll`，或有但失败即忽略（`SteamAPI_Init` 返回 false 游戏照跑） | 大量独立游戏、所有 "DRM-free on Steam" 列表中的作品；本仓库已测的 Factorio、Cave Story、OpenRA 等属于此类 | **M6.0 起支持**。下载完等价于用户手动加 exe |
| **(b) 标准 `steam_api.dll` / `steam_api64.dll`** | 游戏启动时 `SteamAPI_Init` / `SteamAPI_RestartAppIfNecessary(appid)`；用到的接口通常是 `ISteamUser`（票据 / SteamID）、`ISteamApps`（DLC、语言、`BIsSubscribedApp`）、`ISteamUserStats`（成就）、`ISteamRemoteStorage`、`ISteamInput`/`ISteamController`、`ISteamFriends`（头像、Overlay 名）。`Init` 失败多数直接退出 | Steam 上的多数游戏 | **M6.2 评估**，见 §3.2 路线 B |
| **(c-1) SteamStub（Valve CEG 后继的 DRM 壳）** | exe 入口被 `.bind` 段包裹，运行时先经 `steam_api` 校验再解密代码段；32/64 位两套 | 相当一部分 (b) 类游戏同时带壳 | 由独立伴生插件通过运行期方案处理（优先路线 E 无头官方 `steamclient(64).dll` 原生验票，或独立外部插件自选方案）；Amphora 本体不内置相关工具 |
| **(c-2) 第三方 DRM / 反作弊 / 启动器** | Denuvo、EAC、BattlEye、Rockstar / EA / Ubisoft 启动器 | 3A 为主 | **不支持**，库页面灰显并说明：EAC/BattlEye 需要 Valve 专门的 Proton 原生模块与 Steam 客户端；Denuvo 的激活与机器指纹在 FEX 下常触发激活次数耗尽；第三方启动器各自又是一个 Web 客户端 |

识别方式：下载完成后扫描安装目录（`steam_api*.dll` 是否存在、PE 是否有 `.bind` 段、是否存在 `EasyAntiCheat/`、`BattlEye/`、`*.dll` 导入 `denuvo` 特征不做——只看上述目录与段名，不做签名扫描），结合 appinfo `common.eulas` / `extended.*` 字段；结果写进 `Game` 的只读元数据供 UI 展示，不进入设置层级。

### 3.2 路线对比

| 路线 | 做法 | 优点 | 代价 / 风险 | 结论 |
|---|---|---|---|---|
| **A. 只做 (a) 类** | 下载 = 文件落地，运行 = 现有 `SessionController` | 零新运行期组件；完全在 D1/D3 内 | 覆盖面有限；(b) 类游戏一启动就退 | **M6.0–M6.1 基线** |
| **B. 自研最小 `steam_api` 兼容 DLL（"shim"）** | 在游戏目录以 `steam_api(64).dll` 同名 DLL 提供 Steamworks 扁平 C 导出（`SteamAPI_Init`、`SteamInternal_CreateInterface`、`SteamAPI_RegisterCallback`…），接口按版本字符串（`SteamUser023`、`STEAMAPPS_INTERFACE_VERSION008`…）返回 vtable；所有需要服务器真相的数据（SteamID、App Ownership Ticket、DLC 拥有列表、成就定义与进度、云文件）由宿主 `:steam` 进程经已登录的 CM 会话取得，经 `WINE_ANDROID_SOCKET` 风格的本地信道（D17 已有 `SCM_RIGHTS` + `SOCK_SEQPACKET` 模板）喂给 DLL；拿不到票据就让 `Init` 失败 | 内存开销几乎为零；无 `steamclient.dll` IPC 的版本脆弱性（我们只实现扁平 API，不模拟 Steam 客户端进程）；SteamInput 可直接桥到 D17 的原生手柄；成就 / 云存档走真账号，和 PC 互通 | 工作量大且长尾（Steamworks 接口 30+ 个、数百方法，按需增长）；**法律灰度**：功能上与 Goldberg 同形，必须靠"真账号、真票据、无票据即失败"与 Goldberg 划清界限并写进许可与文档；SteamStub 壳对 `steam_api` 的调用序列有隐式假设，需逐壳版本实测；Overlay、好友、语音永远不做 | **M6.2 评估项**：先在 3 款已拥有的 (b) 类免费 / 低价游戏上做 PoC，PoC 失败则 M6 止步于 A |
| **C. 跑真实精简 `steam.exe`** | 像 DroidDeck 一样跑 Windows Steam 客户端（或 Proton `lsteamclient` + 原生 `libsteamclient.so`），游戏的 `steam_api` 与之正常 IPC | 100% 行为正确；(c-1) 与部分 (c-2) 自然可用 | `steamwebhelper`（CEF）在 ARM64EC/FEX 下常驻 **1–2 GB** 内存、启动 30–60 s、JIT 吃掉手机大核；Steam 客户端自更新会随时破坏我们的 patch 假设；Linux `libsteamclient.so` 是 glibc x86_64，Android Bionic 下得再套 proot + Box64 式翻译，正是 D5 / D11 拒绝的那条路；与 D3"不做完整客户端"直接冲突 | **淘汰**（12 §4 已记 DroidDeck 约 3 GB 体量） |
| **E. 无头宿主直驱官方 `steamclient(64).dll`（2026-12-07 补入）** | 由独立伴生插件在用户设备上按 SHA-256 锁定版本从 Valve CDN 拉取官方 `steamclient(64).dll` / `tier0_s*` / `vstdlib_s*`，在 Wine 前缀内以轻量无头程序（参考 `125hz/madeira-dock`、`GameNative steamhost`）加载并驱动 `IClientEngine` / `IClientUser` / `IClientAppManager`，复用插件已有 SteamClient Refresh Token 建真实 IPC 管道 | 无 CEF（约 50–150 MB 内存、秒级启动）；100% 官方行为，覆盖标准 `steam_api`、SteamStub、云存档、成就、联机与二级启动器；直接跑在纯 Bionic Wine + FEX 内，零 glibc/proot | 需按 SHA-256 锁定 `steamclient` 版本与 vtable 偏移；需实测 32 位 WoW64 IPC 与 Bionic TLS/DNS；Refresh Token 需经一次性只读 fd 交给 `:wine` 内官方 DLL | **当前优先 PoC 路线**（在独立插件侧实现，Amphora 本体零代码、零二进制） |
| D. 社区 Steamworks 模拟器（Goldberg / `gbe_fork` / `ColdClientLoader`） | 伴生/第三方方案中常见的轻量运行期兼容层 | 极低开销、离线瞬启、单机覆盖率高 | 不进 Amphora 本体或官方 recipe（同时注意 LGPL-3.0 与 AAR 嵌入许可边界）；无官方联机与真实云存档 | **Amphora 本体不内置**；物理隔离由独立外部插件自行边界负责，宿主协议不做额外审查 |

**路线 B 的风险清单**（进入 M6.2 前要逐条有答案）：

1. 票据：`ClientGetAppOwnershipTicket` 返回的票据能否满足 SteamStub v3.x 各小版本的本地校验（有的壳只查 `SteamAPI_Init`，有的读票据内容），要在 32/64 位各一款上验证。
2. `SteamAPI_RestartAppIfNecessary` 必须返回 false（否则游戏会尝试拉起 Steam），要确认 `steam_appid.txt` 缺失时的行为。
3. 回调模型：Steamworks 是 `SteamAPI_RunCallbacks` 轮询式，shim 要把宿主推来的异步结果排进回调队列；`CallResult` 的 `SteamAPICall_t` 句柄语义要对。
4. 接口版本矩阵：按 Steamworks SDK 1.4x–1.6x 覆盖最常见版本字符串；未知版本返回 `NULL` 并记日志，而不是返回最近似的 vtable（错位 vtable = 随机崩溃，比干净失败难查）。
5. 许可：shim 为 `wine-arm64ec` 之外的独立 LGPL-2.1 或 MIT 代码，不含 Valve SDK 头（只用公开导出名与自写结构），避免 Steamworks SDK 许可约束。
6. 与 `:sdk` 的接口：DLL 投放属于"内容来源"，宿主信道属于会话；两者都需 `:sdk` 开一个最小 hook（见 §七 M6.2），在那之前不改 `:sdk`。

---

## 四、`installscript`、运行库与前缀联动

**现状（必须如实）**：薄前缀（D13）已落地，但 12 §3.3 与 `TRACKING.md`"薄前缀没做的部分"写明：**重建前缀会丢游戏写进注册表的东西，"注册表相对模板的差异重放"还没做**。按需 `wine-mono`（`PrefixStore.applyMono`，每前缀一次 `winemono-support.msi`）与 `winecfg /v` + `.amphora/winver` 标记已是现成模式。

`installscript.vdf`（appinfo `config.installscript` 指向，随 depot 下发，亦见 Proton 通过 `steam.exe` 运行它）主要有三类指令：

| 指令 | 含义 | Amphora 处理 |
|---|---|---|
| `Registry` | `HKEY_LOCAL_MACHINE\...`（含 `Wow6432Node`）写字符串 / DWORD，带 `%INSTALLDIR%`、`%SteamClientDir%` 等变量 | 解析为 `.reg` 文本，启动前用无界面 `regedit /S` 写入前缀（与 `winecfg /v` 同一执行模式）；**不**自己解析 `system.reg` 格式 |
| `Run Process` | 跑 `vcredist_x64.exe /q`、`dxsetup.exe /silent`、`.NET` 安装器，带 `HasRunKey` 幂等键 | 按 `HasRunKey` 幂等；可识别的 redist（VC++ 2005–2022、DirectX June 2010、.NET Framework、XNA）**不跑安装器**，改为**按需组件**：像 Wine Mono 一样下载官方 redist 包一次、解包进 `files/amphora/addons/<name>/<ver>/`，前缀里链接 DLL + 写对应 `HasRunKey`（Proton 自身也是用 `PROTON_DLL_COPY` 预铺 + 跳过 redist 安装）；不认识的进程按游戏 ID 记日志并默认跳过，UI 上可手动"运行安装脚本" |
| `Firewall` / `Kill Process`、`SharedInstall` | Windows 防火墙、杀进程等 | 忽略（无意义） |

与 D13 / D1 的关系：

- 这一套复用的是"**模板 + 按需附加组件 + 每前缀幂等标记**"的既有机制，不新增前缀布局，也不新增设置项（redist 不是用户要调的东西）；需要加的只是 `PrefixStore` 内部一个"按前缀应用注册表片段 + 组件链接"的内部函数，**门禁是先把注册表差异重放做出来**——否则 recipe 升级重建前缀后 installscript 的注册表键会丢，游戏下次启动就报"未安装"。
- 注册表差异重放设计（已在 12 §3.3 预留）：模板 `system.reg`/`user.reg`（基线）× 前缀当前 × 新模板，3-way 文本合并；只保留"游戏 / installscript 相对基线新增或修改"的键，`Software\Wine`、`Microsoft\Windows NT\CurrentVersion` 等模板自身键以新模板为准。`:steam` 写入的 installscript 键天然落在"游戏新增"侧。
- `vc_redist` / DirectX 按需组件是通用能力（非 Steam 游戏同样需要），**应作为 `:sdk` 的 M6 前置项而不是 `:steam` 的私货**；`:steam` 只负责把 `installscript.vdf` 翻译成"注册表片段 + 需要的组件列表"。

---

## 五、云存档（Steam Cloud / Auto-Cloud）

两种机制并存：**Steam Cloud API**（游戏调用 `ISteamRemoteStorage::FileWrite` 等，文件名空间由游戏管）与 **Auto-Cloud**（appinfo `ufs.savefiles[]` 描述路径根 + 通配，由客户端在启动前后同步，游戏无感知）。服务端在 CM 侧是 `Cloud` 服务（`EnumerateUserFiles` / `ClientBeginFileUpload` / `CommitUpload` / `ClientFileDownload`，含 `app_change_number`、每文件 sha 与时间戳），JavaSteam 已覆盖。

**映射**：`ufs.savefiles[].root` 取值 `WinMyDocuments`、`WinAppDataLocal`、`WinAppDataRoaming`、`WinSavedGames`、`gameinstall` 等；前四者在 Amphora 里都落在 `userdata/<prefix-id>/<用户>/...`（D13，前缀外、重建不丢），`gameinstall` 落在游戏目录。`:steam` 用 `PrefixStore.info(id)` 已暴露的路径信息即可算出宿主侧真实路径，不需要 Wine 跑起来。

**流水线接入**：`SessionController.prepare()` 里已有"启动前着色器同步 → `LaunchStep.Shaders`"的位置，退出路径有 `wineserver` 注册表 flush 等待。云存档需要两个 hook：**pre-launch**（下载远端较新文件，阻塞到完成或用户选择跳过）与 **post-exit**（扫描变更并上传）。这是 `:sdk` 为 M6 开的第一个真实接口（D1：此时有了第二个使用者），形态建议为 `SessionController.launch(target, presentation, hooks = SessionHooks(beforeStart = suspend { }, afterExit = suspend { }))`，与现有 `LaunchPresentation` 平级，`:sdk` 自身不实现任何 Steam 逻辑，只提供时机与 `LaunchStep.Sync` 进度位。

**冲突策略**（对齐 Steam 客户端的行为，不自创）：

| 情形 | 处理 |
|---|---|
| 远端更新、本地未改（上次同步后无变更） | 静默下载 |
| 本地更新、远端未改 | 退出后静默上传 |
| 双方都改（远端 `change_number` 前进且本地文件 mtime/sha 变化） | **不自动选**：启动前弹"本地（时间）/ 云端（时间）"二选一，默认高亮较新者；选云端时本地先备份到 `userdata/.../.amphora-cloud-conflict/<时间>/` |
| 上传失败（离线、配额 `ufs.quota` 超限） | 记 pending 标记，下次启动前先补传再下载；连续失败只提示一次 |

与 Steam 共存：用户在 PC 上也玩同一游戏时，只要我们退出后上传及时，就是普通的双设备同步；本地同步状态（每文件 sha、远端 `timestamp`、`app_change_number`）存 `:steam` 自己的 `cloud-state.json`，不进前缀。

---

## 六、合规、安全与 ToS 边界

| 风险点 | 分析 | 处置 |
|---|---|---|
| Steam Subscriber Agreement（SSA）§2 对"Steam 客户端"与"订阅"的限定 | SSA 约束的是用户：内容只能由订阅者本人使用、不得规避内容保护。第三方 CM 客户端（SteamKit2 家族）十余年来广泛存在于机器人、交易、库管理工具中，Valve 未系统性封禁，但其状态是"容忍"而非"授权" | 文档与首启页面明示：这是非官方客户端，账号风险由用户知情承担；不做任何自动化交易 / 市场 / 社区写操作，只读库与只写云存档、成就 |
| Steam Web API Terms of Use | 只约束带 API key 的 Web API | M6 不用 Web API key；全部走 CM 会话（用户自己的身份） |
| 隔离与合规边界 | 社区同类开源项目（GameNative、Pluvia、Winlator、Madeira Dock 等）长期活跃，实际风险主要取决于是否把第三方商店/运行期工具耦合进主项目本体 | **以物理隔离为核心策略**：Amphora 主仓与 `:sdk` 零商店协议、零 Valve 二进制、零 DRM 工具；所有 Steam 下载与运行期能力全部放在独立组织/独立伴生 APK（`depotcore` 等）中由用户按需安装启用；宿主协议只提供通用运行期挂接能力，不替社区插件背书也不做无意义封堵 |
| 家庭共享 / 限区内容 | 协议上可见，但语义复杂且易被滥用 | M6 只认 `CMsgClientLicenseList` 中本账号自有许可证；家庭共享延后 |
| 凭据安全 | Refresh Token 等同长期登录态 | Keystore AES-GCM 包裹、只在 `:steam` 进程解密、永不写日志（`SessionLog.header` 不含 Steam 字段）、登出即 `RevokeRefreshToken`；**零 Amphora 中转**：没有任何 Amphora 服务器参与登录、下载或存档 |
| 开源许可 | AAR 可嵌入（12 §4） | JavaSteam MIT 可依赖；SteamKit2 / DepotDownloader / Pluvia / GameNative 只读参考，不复制代码；shim 不含 Valve SDK 头 |
| 下载流量 | CDN 流量由 Valve 承担 | 与 Steam 客户端同一 CDN 路径与 cell 选择，不绕 Steam Cache；对计费网络默认暂停（和 `cache.shaderCloud` 的 metered 规则一致） |

**与 `cache.amphora.build` 云着色器池的联动**：现池键是 `(exeSha256, dxvk/vkd3d 大版本)`。接入 Steam 后，`steamAppId` 作为**第二索引键**写进 `meta.json`（池本体不变）：同一 appid 的不同构建（Steam 更新后 `exeSha256` 变）可以命中"上一个版本"的池做**保守预热**（Fossilize 重放对不再使用的管线只是浪费时间、不会出错），新池按新 `exeSha256` 继续累积。与 Valve **Shader Pre-Caching** 的异同：Valve 下发的是按 GPU/驱动分桶的 Mesa FOZ / DXVK 状态缓存（12 §4：Y700 上只有约 5% 可用、且 DroidDeck 拦了 `d3ddriverquery64.exe` 导致分桶错误），我们交换的是 GPU 无关的 Fossilize 管线描述再本机重放（12 §5 M5 实测三代 Adreno 100% 命中）。M6 登录后可以经 CM 的 `Shader.GetBucketManifest` 拉 Valve 的 `.foz` 并落入同一 `fossilize/pool/`（M5 已预留），但那是额外来源，不替代我们的池。账号信息与池服务器之间没有任何通路：上传 `meta` 不含 SteamID。

---

## 七、分阶段落地计划与前置条件

### 7.1 前置门禁（未过不开工）

| # | 门禁 | 现状（2026-12-05） |
|---|---|---|
| G1 | **M4 边界稳固**：`:sample` 只依赖 `:sdk` 构建通过且 Y700 实机启动验证；`AmphoraSdk` 公开 API 审计完成，`LaunchPresentation` 形态定型 | 构建与单测通过，**实机待验**（TRACKING "M4 首刀"） |
| G2 | **注册表差异重放**落地：recipe 升级重建前缀后，游戏 / installscript 写入的键保留 | **未做**（12 §3.3 预留，TRACKING "薄前缀没做的部分"） |
| G3 | **D2 项目定位拍板**：接 Steam 后 App 从"学习 + SDK 示例"走向"玩家向产品"的程度，决定 M6.2 shim 是否值得投入，以及是否接受非官方客户端带来的账号风险沟通成本 | 待用户拍板 |
| G4 | 通用按需组件（`vc_redist` / DirectX / .NET Framework）复用 Wine Mono 模式进入 `:sdk` | 只有 Wine Mono（`MonoManager`） |

G1、G2、G4 属于 `:sdk` 自身演进，对非 Steam 游戏同样有价值，可先于 M6 推进。

### 7.2 阶段

| 阶段 | 范围 | 验收 | 对 `:sdk` 的改动 |
|---|---|---|---|
| **M6.0 骨架 + 登录 + 单款无 DRM 免费游戏** | 新建 `:steam` 模块（AAR，依赖 `:sdk` 公开 API + JavaSteam）；QR 登录、Refresh Token Keystore 持久化、重连；PICS 读库；**一款**无 DRM 免费游戏的 Windows depot 下载（断点续传、校验）→ `GameLibrary.add(detectedAppId=…)` → 现有流程启动。`:app` 加一个入口页，`:sample` 不动 | Y700：扫码登录 → 库里看到游戏 → 下载 → 启动出画；杀进程后续传；`:sample` 构建不变；`SessionLog` 不含账号字段 | **0** |
| **M6.1 库与更新 + installscript + 云存档** | 全库浏览（按 (a)/(b)/(c) 分类灰显）、manifest diff 更新、磁盘预算；`installscript.vdf` → 注册表片段 + 组件列表（依赖 G2/G4）；Auto-Cloud pre/post 同步与冲突 UI | 2–3 款 (a) 类游戏跨 PC/Y700 存档往返一致；recipe 升级后 installscript 键仍在 | `SessionHooks`（before/after）+ `LaunchStep.Sync`；`PrefixStore` 内部"应用注册表片段 + 组件链接" |
| **M6.2 `steam_api` shim PoC（评估项，可能不做）** | 32/64 位最小 shim（`Init`、`User`、`Apps`、`UserStats`、`RemoteStorage`、`Input` 子集）+ 宿主票据 / 成就 / 云文件信道；3 款已拥有的 (b) 类游戏 PoC | 3 款中 ≥ 2 款进主菜单、成就能解锁并在 PC 上可见；无票据时 `Init` 返回 false 且游戏按预期退出；SteamStub 32/64 位各 1 款通过 | 会话 DLL 投放 hook（"内容来源"）+ 本地信道 fd 传递（复用 D17 模板） |
| **M6.3 收尾** | 账号多开 / 切换、家庭共享评估、Valve `Shader.GetBucketManifest` 作第二着色器来源、`COMPATIBILITY.md` 增加 "Steam 获取" 列 | 文档与设置目录（13）同步；M6 条目回写 12 §1 决策表 | 视 M6.2 结果定 |

### 7.3 明确不进 Amphora 本体计划的事

真实 `steam.exe` / `steamwebhelper`；在 Amphora 主仓或官方 recipe 中内置商店协议、Valve 二进制或任何第三方模拟器；EAC / BattlEye / Denuvo 支持；Steam Overlay、好友、语音、商店、创意工坊；用 Steam 登录态做 Amphora 自己的任何云服务。（独立外部伴生插件的运行期选型由插件侧自行隔离负责，宿主协议只提供中性通用能力位。）
