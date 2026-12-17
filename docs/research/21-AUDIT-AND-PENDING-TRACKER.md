# 21 · 全仓深度审计与待定项推进清单

日期：2026-12-17  
范围：`amphora`（`amphora-steam`）、`amphora-engine`、`amphora-cache`、`depotcore`、`wine-arm64ec`、`wrapper-bionic`、`amphora-plugin-{itch,vapor}`。  
推进纪律：**一次只推进 1 个主题，先充分调研与对齐再改动，不跨仓并发铺摊子；每项完成后勾选并附验证证据。**

---

## 一、深度审计 4 批串行修复队列（代码缺陷）

### Batch 1 · 高危止血包（安全 + 删数据 P0，4 项）
- [x] **B1.1 `amphora-cache` `repository_dispatch` 信任边界加固**：已轻量收口（删私钥前执行外部 `sync-fixes.py`、dispatch 锁定 `amphora-build/amphora` + 固定路径 + `main` 祖先 SHA 校验、`permissions: contents: read`）。
- [x] **B1.2 `amphora-engine` Fork PR 逃逸 Blacksmith 算力封口**：已轻量收口（`build.yml`/`lavapipe.yml` `plan` 顶层加原生 `if:` 拦截 Fork PR、下游强制回落 `ubuntu-24.04`、`macos_runner` 锁 `choice: [xcode-27]`、收紧 4 个 workflow `permissions`）。
- [x] **B1.3 `amphora-steam` 存档恢复崩溃安全闭环**：已完整修透（`GameBackup.beginImport()` 两阶段提交/回滚 + `sweepStaging()` 缺失 `userdata/<id>` 时按数值时间戳自动扶正 `.prev-*` + 启动等待清理完毕 + `PrefixBuilder.importRegistry()` 预校验双 hive + `SettingsRepository.replaceGame()` 优先处理 `wine.steamAppId` 单次原子落盘 + 9 条回归单测）。
- [x] **B1.4 `depotcore` Steam Cloud 路径键归一化**：已完整修透（`SteamCloudPathMapper.normalizeKey()` 规范化 root 别名/展开 `{64BitSteamID}` 与 `{Steam3AccountID}` + `CloudSyncPlanner` 按 `brokerRelPath` 禁止同轮下载后误删且上传复用 Valve 原路径防重复副本 + `SteamCloudSyncManager` 执行期底线守卫 + `SteamCloudStateStore` 按 `steamId64` 归一化 + 跨模块回归单测）。

### Batch 2 · `amphora-engine` 构建底座、R2 缓存与 macOS 底层崩溃
- [x] **B2.1 R2 缓存回收与并发安全**：`ci/nix/prune-r2-cache.py` 校验 `DeleteObjects` `"Errors"`、兄弟 `roots/*.json` 异常即中止（fail-closed）、先列桶再读 root 防并发反转、保护宽限期内 `.narinfo` 引用的旧共享 NAR、宽限期拉至 24h，并补 6 条单测且接入 `lint.yml`。
- [x] **B2.2 Android 构建门禁补齐**：`wrapper` 补 `pkgs.patchelf` + `patchShebangs` + `--page-size 16384`；`runtime.sh` 增最终 ELF 零绝对路径 RPATH 门禁并将 `$STAGE` 全量内容哈希入 `$graphics` 防同名 Release 撞车；`lavapipe.sh` 补 `--page-size 16384` 与双 `.so` 16 KB/`SONAME` 校验；`pcre2` 迁至 `mkAndroidAutotools` 并彻底删除无二号用户的 `mkAndroidCmake`。
- [x] **B2.3 CI Workflow 收口**：`lavapipe.yml` `main` 禁 `cancel-in-progress`；`macos.yml` 补全 6 个缺失 `paths:` 并在 PR 上独立跑 `.#amphora-mac` Rust 单测；`nix/macos/fex.nix` 经 `amphora_ccache_wrap` 真正接通 ccache；`build.yml` 保留直推 `amphora/main` 但去掉 `continue-on-error: true` 吞错并统一命名。
- [ ] **B2.4 macOS 底层 3 处 C/C++ 崩溃修复**：
  - `nix/macos/fex-unixlib.cpp:50-53`：`MadviseHandler` 改用真清零语义（修复 Darwin `MADV_DONTNEED` 不清零导致 FEX L1 悬空跳转）。
  - `patches/macos/wine/0007-winemac-dxmt-metal-view-bridge.patch`：消除 `get_win_data` NULL 返回、修复懒初始化竞态误删胜出活视图 `old`、修复持 `win_data_mutex` 调 `OnMainThread` ABBA 死锁。
  - `patches/macos/wine/0004-darwin-inproc-sync-fsync-wtab.patch`：修 SHM 索引 ABA 复用与 `waiters` 下溢、>4096 释放泄漏、`u64 * 100ULL` 超时溢出、`TerminateThread` `wtab` 槽泄漏。
- [ ] **B2.5 `amphora-mac` 与 Mach-O 打包收口**：`runner.rs`/`main.rs` 存档导入导出前静默等待 `wineserver -w/-k`；`relocate-macho.py` 清理 `/private/tmp/` RPATH 并校验 `@rpath` 目标存在；`macos/runtime.nix` `runtimeName` 纳入 DXMT/Mullion/DXVK/vkd3d 哈希并统一确定性 `xz`。

### Batch 3 · `amphora-steam` Android SDK / App 健壮性
- [ ] **B3.1 Runtime OTA 并发与下载校验**：`RuntimeManager.kt` 修复 `applyUpdate()` 锁判定、`install()` 锁边界、取消 `NonCancellable`、与 `checkForUpdates()` TOCTOU 及 `rollback()` 顺序；`Downloader.kt` 强制写入字节上限并校验 HTTP 206 `Content-Range`。
- [ ] **B3.2 前缀恢复与游戏修复链**：`PrefixBuilder.kt` `recoverStagingFiles()` 防止冲突永久锁死前缀；`syncCloudSavesNow()` / `installRedist()` 持 `reserveSaves()`；`GameFixSync` 增加单调 `channelSeq` 防降级；`GameFixActions.resolveExeRewrite()` 修复裸文件名目录拼接。
- [ ] **B3.3 会话生命周期与诊断脱敏**：`SessionController.end()` / `WineProcesses.sweep()` 对 `SIGSTOP` 进程先发 `SIGCONT` 防丢注册表落盘；`SessionHost.begin()` 锁前失败防卡死 `:wine`；`SessionController.kt` `finalize` 幂等防重复落盘；`DiagnosticBundleBuilder` 脱敏 `session.log`/`report.md` 并补全敏感正则。
- [ ] **B3.4 插件宿主安全隔离与 CI 修复**：`CloudSaveFileBroker.kt` 补 `ReentrantReadWriteLock`、`rename()` 符号链接/受保护目录校验、`list()` `NOFOLLOW_LINKS`；`SandboxPath.kt` 改先真实路径解析再防穿越；补全 `PluginHost` 吊销与锁边界；`sync-upstream-fixes.yml:66` 升级 JDK 21。

### Batch 4 · `depotcore` 并发可靠性 + 跨仓 D21 统一
- [ ] **B4.1 `depotcore` 下载器防死锁与资源隔离**：`SteamDepotDownloader.kt` 修复跨任务共享 `writeSemaphore`/`verifyExecutor`/`chunkExecutor` 在 `changed.await()` 导致的死锁，封堵终态后 zombie `verifyExecutor` 写盘/回调。
- [ ] **B4.2 `depotcore` 云存档与会话加固**：Steam Cloud 改为流式传输防 OOM 并补 429/5xx 重试；`AmphoraInstallCoordinator.attach()` 去 TOCTOU；`SteamSessionManager` 隔离单调用中断与 `LOGON_STALL_MS`；`JavaSteamDepotSource` 修 429 风暴与 `CancellationException` 误重试；修 delta 更新多 depot 覆盖优先级；`sharedVault()` 改为真单例；`amphora-cache` 补 `Cache-Control: no-cache`、`merge-inbox.py` 禁无私钥静默降级、Worker 校验 `?sha=` 返回 `409`。
- [ ] **B4.3 跨仓 D21 统一 `amphora-runtime.json`**：统一为单一 `format: 1` + 必填 `target`（`android-arm64-bionic` / `macos-arm64-darwin`）+ 统一 `files`/`bytes` 计数（同步修复 `nix/macos/runtime.nix` 计数字段差 1，更新 `RuntimeInstaller.kt` 与 `amphora-mac/manifest.rs`）。

---

## 二、8 项历史待定决策（2026-12-17 已全部拍板）

- [x] **D-Pending 1 · 三插件仓固定 `debug.keystore` + `vapor` Release 签名**：**已落地**——为 `depotcore`、`amphora-plugin-itch`、`amphora-plugin-vapor` 生成并固定公开密码 `app/debug.keystore`，同步补齐 `vapor`/`depotcore` Release 签名与 `amphora.requireReleaseSigning` 校验。
- [x] **D-Pending 2 · `docs/multiplatform-plan` 分支与 `stash@{0}` 处置**：**已落地**——抽出 SIP/AMFI 4 层矩阵与 macOS 27.2.1 实证落成 `docs/research/22-MACOS-AMFI-SIP-DEV-GUIDE.md`，已删除 `docs/multiplatform-plan`（本地+远端）、`stash@{0}`、旧本地分支与 `amphora-engine-nix` worktree。
- [x] **D-Pending 3 · Wine Gecko (`mshtml`) 策略 + 无运行时 UX**：**已落地**——`EngineEnv.kt` 默认禁用 `mshtml=` 抑制 Wine Gecko 明文 HTTP 弹窗，`GameScreen.kt` 缺运行时时主按钮直接切换为一键「安装运行时」并展示实时进度（`msg_runtime_update_started` 核实此前已修）。
- [x] **D-Pending 4 · Android 下一主线排序**：**已拍板**——审计 Batch 2–4 清完后，以 **10–20 款真实商业游戏压测驱动** 优先（撞到真问题再修）；iDroid 剩余 7 项与底层微调降为按需触发。
- [x] **D-Pending 5 · 不插电默认帧率与 `SEVERE` 温控降帧**：**已拍板**——保持现状（默认跟屏幕高刷、`SEVERE` 仅 HUD 提示不强降），避免替玩家擅自锁帧。
- [x] **D-Pending 6 · macOS 对外口径三项**：**已拍板**——仅支持 macOS 26/27+（正式放弃 macOS 14–15 / MoltenVK）+ D12 写明按平台锁版本待 Valve Proton 12 收敛（已写入 `12-REWRITE-DESIGN.md`）；面对 `amphoraformac.com` 的对外命名待公开发布前再定。
- [x] **D-Pending 7 · `wrapper-bionic` `exp/bcn-etc2`（`4019e2d`）去留**：**已拍板**——彻底封存归档，不再继续微调闭源 Mali 驱动，等上游 PanVK 成熟接管。
- [x] **D-Pending 8 · OCI Always Free（10 TB/月流量）定位**：**已拍板**——暂不折腾，仅作 R2 逼近 10 GB 免费上限时的溢出备选。

---

## 三、已记录的中期技术债与功能 Backlog（按序推进）

### A. 底层与安全补漏（排在 Batch 1–4 之后）
- [ ] `wine-arm64ec/dlls/wineandroid.drv/device.c:1504`：自然退出 `_exit(0)` 导致 `killProcessGroup` 抢杀 `wineserver` 注册表落盘竞态的底座根修。
- [ ] `llvm-mingw 20260721`（LLVM 22.1.8）：核查 ARM64EC 变参 exit-thunk 缺陷（`llvm#208453`）影响面。
- [ ] `wine-arm64ec` 遗留缺陷：`win32u/vulkan.c:4903` 非 `STATUS_NOT_IMPLEMENTED` 失败无限递归爆栈、`WS_EX_LAYERED` 锁竞争（`196c273026`）、清理泄漏至通用层的 Android 假定。
- [ ] `depotcore` N3：`auth.bin` 改为 `ParcelFileDescriptor`/`memfd` 零落盘（见 `18-CORE-CODE-AUDIT.md`）。
- [ ] 戴森球计划「继续游戏」`GameMain.End()` `futex` 死锁 A/B（不切虚拟手柄 / 关 `WINEFSYNC`）。

### B. `20-IDROID-COMPARISON-AND-BACKLOG.md` 剩余 7 项（P0 #1–#5 已合入）
- [ ] P0 #6：`tools/device/profile.sh latency` 突破 128 帧 + ABBA 防热降频基准框架。
- [ ] P1 #7：跨进程 ADPF（`:wine` 纳管 `≤32` 个 `game.exe` TID）Y700 ZUI ABBA 实证。
- [ ] P1 #8：D3D12 `signaller_worker` KGSL `WAIT_ANY` 自旋 `simpleperf` 取证与 Mesa `wait_many` 根修。
- [ ] P1 #9：Win11 ARM Oracle 差分测试 + FTL 离线 GPU 夹具 + 向上游提交 `amphora-engine/docs/UPSTREAM.md` 5 个补丁包（优先 `CP_REG_RMW` 与 FEX 死锁）。
- [ ] P1 #10：CI 治理（无诊断包自动挂起、SPDX 许可证分区门禁、自动生成 `THIRD_PARTY_NOTICES`）。
- [ ] P2 #11：USB-C 外接显示器 `Presentation` 原生分辨率输出 + 等距触控板/控制器。
- [ ] P2 #12：`WindowTree.kt` API 31+ `CHANGE_FRAME_RATE_ALWAYS` + `presenter_thread` `nice -8`。
- [ ] 附：FTL PanVK `VK_DRIVER_ID_MESA_PANVK` 断言；Wave 3 PowerVR（Pixel 10/11）DXVK 3.2 纯色屏修复。

### C. macOS CLI 商业游戏达标缺口（进入 SwiftUI 阶段前）
- [ ] 真实重度商业 Steam 游戏（UE5/DX11/DX12）与 32 位 `ColdClientLoader` 在 `MAP_JIT`/FEX 下端到端验证。
- [ ] 图形：`keyedmutex64`（KosmicKrisp `VK_KHR_external_memory_fd`）、Mullion D3D11 Tessellation `exit=5`、动态 `LoadLibrary("d3d12.dll")` 路由、是否跟进 `vkd3d-proton + KosmicKrisp`、~50% VRAM 上限、云端 Fossilize `.foz` 跨进程 Metal Pipeline Archive 命中。
- [ ] FEX / Wine 12 macOS：`FEX_DISKCACHE` 容量淘汰、`MAP_JIT`/SMC race/64 KB segmented commit、`winebus.sys` 手柄震动、`winemac.drv` CrossOver 体验补丁、`winecoreaudio` 蓝牙保护、VideoToolbox 过场硬解验证。
- [ ] 跨平台前置：`fixes/` 分平台过滤（`target/os/arch/driver`）、`amphora-cache` 分 `target` 签名通道与池容量扩容、`GameLibrary` 4 层 ID、Android `BoltFFI` vs 标准 `UniFFI` 半天 POC。

### D. Android 体验与兼容长尾（按真实游戏需求触发）
- [ ] 触屏 KBM 浮层二期（自定义单键 / `1–6` 编队条、`toggleSwitch` 锁定键、无操作自动淡出）。
- [ ] 10–20 款商业游戏 Y700 + 主流旗舰批测扩充 `fixes/` 与 `.foz`；`.foz` `steamAppId` 兜底；Mod 代理 DLL 自动 `n,b`；`Ludusavi`/`AreWeAntiCheatYet`/`UMU-Database`；10-bit HDR；补跑 Mali FP16 真 `dxc` SM 6.2、`wineaaudio` `SIGSTOP/SIGCONT`、Steam Cloud `siblings` 真账号测试。

---

## 四、明确延后（Phase 2–3 / 上游门控，现阶段不投入）

- macOS 原生 SwiftUI App、正式 Cargo `amphora-core` 抽离、Apple Developer ID + `cross-architecture-support` 官方申请（待 macOS CLI 跑稳商业游戏）。
- Linux GTK4/Libadwaita App、`amphorad`、桌面端 UDS 插件协议、跨平台 HUD Vulkan Layer、`UserSnapshot` Merkle 同步（Phase 2–3）。
- Android + macOS Wine 统一收敛到 Valve Proton 12（待 ~2027-04 上游发布）。
- 实体 Mac mini 自托管 GPU 冒烟机（暂由 M4 Pro 手测 + `xcode-27` CI 承担）。
- 跨进程 `MediaCodec` 硬解桥接、PanVK Tier 2 放开、闭源 Mali 驱动继续微调（按真实瓶颈或上游修复触发）。
