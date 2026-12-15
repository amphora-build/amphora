# 20 · `tiann/iDroid` 深度对照与 Amphora 可落地 Backlog

日期：2026-12-16  
对照对象：`tiann/iDroid` @ `c5efe1f5`（v0.9，711 commits，本地镜像 `../iDroid`），联合多轮代码对照与 Devin Opus 5.5 High（`brindle-saver`）跨仓复核。  
范围：提炼对 Amphora 全家桶（`:sdk`、`:ui`、`:app`、`:sample`、`amphora-engine`、`wine-arm64ec`）真正有杠杆的工程项、对既有文档/结论的纠偏、明确排除项，以及当前工作树 `--hal-so` FTL 改动审计要点与 Y700/Mac 实验玩法备忘。

> [!CAUTION]
> **许可证红线（洁净实现原则）**：`tiann/iDroid` 本体（`ikernel`、`gpu-host`、`vulkan_adapt.c`、`app/`、`tools/fwprep/`）为 **`GPL-3.0-or-later`**，且 `gpu/patches/mesa/` 补丁未单独声明宽松许可；Amphora `:sdk` 为 **`Apache-2.0`**（`12-REWRITE-DESIGN.md:316` 禁用 GPL-3/LGPL-3），`wineandroid.drv` 为 **`LGPL-2.1-or-later`**。本文所有可借鉴项**仅吸收架构思路、公开 Android/Linux API 用法与实证结论，严禁复制 iDroid 源码或直接 cherry-pick 其补丁**。

---

## 一、核心结论

1. **三轮全仓扫完 + Opus 5.5 复核后，最终收敛为 12 项值得落地的 Backlog**（6 项半小时～半天级短平快、4 项高杠杆底层/工程项、2 项中期差异化体验），另有 3 项按需备选、5 项经实证排除或确认 Amphora 现状已更优。
2. **4 处直接纠偏了 Amphora 既有认知或代码缺口**：
   - **ADPF 并非强制同 TGID**：AOSP（Android 12–14 至 main）的 `HintManagerService.checkTidValid` 明确放行**同 UID 跨进程线程**；`:wine` 可在不破坏 H6（`game.exe` 0 `libandroid.so`）前提下纳管 `game.exe` 渲染/提交线程（硬上限 ≤32 TID），此前基于「严格同 TGID」的排除前提不成立（是否带来净收益待 Y700 ABBA 实测）。
   - **SDK 嵌入约定漏了 `appCategory="game"`**：AOSP `GameManagerService.setGameState` 对非 `CATEGORY_GAME` 应用静默 return；`:app` 已声明，但 `:sample` 与 `12-REWRITE-DESIGN.md:74-86` 嵌入约定表均漏写。
   - **D3D12 `signaller_worker` 存在 Turnip KGSL `WAIT_ANY` CPU 自旋风险**：`wine-arm64ec/dlls/win32u/vulkan.c:660` 对 `sem_poll_list` 使用 `VK_SEMAPHORE_WAIT_ANY_BIT`，而 KGSL simulated timeline 缺 `wait_many`，待 Y700 `simpleperf` 取证。
   - **虚拟手柄震动被直接丢弃**：`SessionGamepad.kt:349`（`if (tracked.virtual || !tracked.hasRumble) return`）导致触屏玩家完全无震动。
3. **方法论与上游化杠杆大于单个功能**：拿真实 OS 做标准答案的差分测试（Oracle + 双向 `deviations.txt`）、ABBA 防温控漂移回归、以及将 Amphora 已有优势补丁（尤其是 `CP_REG_RMW` UBWC 根修）反向提交给 Mesa / iDroid。

---

## 二、Amphora 可落地 Backlog（12 项）

### P0 · 短平快（低风险、立即可收，6 项）

| # | 事项 | 落点 | 现状缺口与干净实现要点 |
|---|---|---|---|
| **1** | **诊断包补 `logcat` + 修分享 `ClipData` + 时间戳轮转** | `DiagnosticBundleBuilder.kt`、`LogScreen.kt` | `DiagnosticBundleBuilder` 目前不含 `logcat`，导致 `wineandroid.drv/present.c` 与 Vulkan HAL 日志缺失；无 root 直接采 `logcat -d -v threadtime`（1–2 MiB 环形缓冲 + `redactSensitive`）。`LogScreen.kt:499-511` 分享补 `ClipData.newRawUri`，ZIP 改时间戳临时名并在关闭后轮转防打断读取。 |
| **2** | **虚拟手柄 XInput 震动接机身线性马达** | `SessionGamepad.kt`、触觉封装 | `SessionGamepad.kt:349` 直接丢弃虚拟手柄震动。路由至机身马达：`VibrationAttributes`/`AudioAttributes` 设 **`USAGE_GAME`**（防被系统「关闭触摸震动」静默吞掉）、低强度做 `0.3 + 0.7 * sqrt(s)` 非线性抬升；国产机（OPlus/小米）可反射探测 `LinearmotorVibrator` / RichTap 并安全回退公开 `Vibrator`。 |
| **3** | **补齐 SDK 嵌入约定 `appCategory="game"`** | `12-REWRITE-DESIGN.md`、`:sample`、`SessionPerformance.kt` | 在嵌入约定表补充 `android:appCategory="game"`（否则 `GameManager.setGameState` 与部分 OEM 高刷放行静默失效）；`:sample` manifest 补齐声明；`SessionPerformance.start()` 检测到非 `CATEGORY_GAME` 时打一行明确警告。 |
| **4** | **游戏内一键系统音频输出切换** | `:app` 游戏内快捷菜单 | API 34+ 直接调用公开 API `MediaRouter2.getInstance(activity).showSystemOutputSwitcher()`（包 `SecurityException` 兜底），全屏游戏直切蓝牙/USB DAC/外放。 |
| **5** | **游戏内免权限独立亮度条** | `:app` 游戏内快捷菜单 | 仅改 `Window.LayoutParams.screenBrightness`（`BRIGHTNESS_OVERRIDE_NONE` 跟随系统，自定义下限钳到 `0.04f`），无需 `WRITE_SETTINGS`，并同步设到快捷菜单弹窗 Window 防开菜单忽明忽暗。 |
| **6** | **`profile.sh latency` 升级 + ABBA 基准框架** | `tools/device/profile.sh`、`tools/device/` | 周期性**重叠采样 + 窗口拼接**突破 SurfaceFlinger 128 帧环形缓冲上限，拆出 `ready → shown`（合成排队耗时）与 Top-5 ≥50 ms 卡顿时间戳；runtime/驱动对比改用 **ABBA 交替轮次 + median/fastest 双门槛判定**抵消手机热降频漂移。 |

### P1 · 高杠杆底层与工程化（需验证或独立推进，4 项）

| # | 事项 | 落点 | 要点与前置验证 |
|---|---|---|---|
| **7** | **跨进程 ADPF（`PerformanceHintSession`）重启实验** | `:sdk` `SessionPerformance` / `present.c` | 在 `:wine` 进程建会话，纳管 `game.exe` 的 DXVK/vkd3d 提交与渲染线程 + presenter 线程，按优先级硬截断 **`≤32` 个 TID**（某厂商 PowerHAL 128 字节定长缓冲溢出会触发 host kernel panic）；每 2 s 刷新（API 34+ `setThreads`），**同线程调用** `updateTargetWorkDuration` 与 `reportActualWorkDuration`（Android 13 内部 vector 无锁）；上报「`PRESENT_FRAME` 送达 → render fence 信号」真实工作时长（目标周期 × 3/4），空闲 >250 ms 后调 API 36 `notifyWorkloadIncrease`。**待 Y700 实测**：确认 ZUI 未魔改同 UID 校验，并用 ABBA 跑 Heaven / `aio.sh` 看在 ZUI 频控下是否有真实收益。 |
| **8** | **D3D12 `signaller_worker` `WAIT_ANY` 自旋取证与根修** | `wine-arm64ec` / `amphora-engine`（Mesa KGSL） | `win32u/vulkan.c:660` 在 `sem_poll_list` 非空时用 `VK_SEMAPHORE_WAIT_ANY_BIT` 等多个 timeline 信号量，Turnip KGSL 缺 `wait_many` 会落入 Mesa CPU 忙等分支（已在 Mesa 27.0-devel 确认，需核查 26.3.1）。先在 Y700 跑带共享 fence 的 D3D12 负载用 `simpleperf` / `top -H` 取证；若确认命中，根修在 Mesa 为 KGSL timeline 实现 `wait_many`。 |
| **9** | **差分测试、离线夹具与上游补丁飞轮** | `amphora-steam` / `amphora-engine` | ① **Oracle 差分测试**：Apple Silicon Mac 用 UTM/Parallels 跑 Windows 11 ARM 同时产出原生 ARM64EC + Prism x64 黄金基线，配合双向校验 `deviations.txt` 覆盖 SEH/unwind、fsync、`dnsapi`、AIO；② **离线 GPU 夹具**：把 FTL 机型 `vkGetPhysicalDevice*` 与 `GL_RENDERER` 落成 JSON 单测 `VulkanDriverRouter`；③ **上游化**：将 `amphora-engine/docs/UPSTREAM.md` 积压的 5 个包逐步提交上游（优先 Packet 3 `CP_REG_RMW` 与 Packet 4 FEX 死锁；注意 Mesa 禁 AI 直接开 MR，需人工提交并注 `Assisted-by: LLM`），同时可将 `CP_REG_RMW` 反向贡献给 iDroid。 |
| **10** | **CI 治理与第三方合规自动化** | `.github/workflows/`、`amphora-engine` | ① **仅学 `issues.yml` 的真读写隔离**（LLM Job 仅 `read` 权限，确定性脚本校验发布）与无诊断 ZIP 自动挂起重开逻辑（**勿抄 `pr-review.yml`**，后者同 job 混有 `pull-requests: write` + `danger-full-access`）；② 借鉴 3 段短路 Review 纪律（维护债 5 问 → 真机证据 → 以 base 为基线且多轮收敛）；③ 增加 **SPDX 许可证分区门禁**（护住 Apache-2.0 `:sdk`）+ 扫描无 SPDX 但含 `Copyright` 注释块的自动 `THIRD_PARTY_NOTICES` 生成工具。 |

### P2 · 中期产品体验（2 项）

| # | 事项 | 落点 | 要点 |
|---|---|---|---|
| **11** | **USB-C 外接显示器 `Presentation` + 等距触控板/控制器** | `:sdk` / `:app` | 监听 `DISPLAY_CATEGORY_PRESENTATION` 热插拔，将 Wine 游戏层通过 `Presentation` + 独立 `SurfaceView` 按外接屏原生分辨率/刷新率直出，本机切为虚拟手柄或等距归一化触控板（`min(panelAspect / viewW, 1 / viewH)` 避免竖屏/异形比拉伸）。 |
| **12** | **API 31+ `CHANGE_FRAME_RATE_ALWAYS`** | `WindowTree.kt:998-1005` | `ClientView.voteForRefreshRate()` 当前 3 参 `setFrameRate` 默认 `ONLY_IF_SEAMLESS`；API 31+ 改为 4 参 `Surface.CHANGE_FRAME_RATE_ALWAYS`（需在非 LTPO 屏实测无模式切换闪屏），另可给 `wineandroid.drv/present.c` 的 `presenter_thread` 设 `nice -8`（仅在性能簇 ≥4 核 SoC 上考虑动态 `cpufreq ∩ Cpus_allowed_list ∩ online` 绑核）。 |

---

## 三、按需备选（遇真实瓶颈再动，3 项）

1. **PanVK Tier 2 两件套**（待上游解决 G720 重启 / G715 `DEVICE_LOST` / G610 `MEM_EXEC_INIT` / G68 OOM 后重评 `PANVK_ALLOWLIST` 时启用）：
   - `u_gralloc_fallback` 动态查询 `GraphicBufferMapper::getPixelFormatModifier`（对症 `14-MALI-GPU-EVALUATION.md:63` 错误 B；引入前须校验 `libui.so` 依赖树不引入 `libandroid.so`、不违背 H6 与 Android 14–16 linker namespace）；
   - 联发科显示路径：线性无压缩 AHB（去掉 `COMPOSER_OVERLAY` 加 `CPU_READ_OFTEN`）+ CPU 侧显式 `poll(acquire_fence)`（`EINTR` 重试）。
2. **`wrapper-bionic` 老 Mali 排障对照表 & 空闲 Cache 落盘**：排查 Mali-G68/G610 灰剪影或 Vulkan 1.1/1.2 失败机时，按需对照 `vulkan_adapt.c` 的 SPIR-V 1.5/1.6→1.4 降级、workgroup zero-init、`VK_ARM_rasterization_order_attachment_access` 别名、隐藏 `shaderInt64`；另可考虑 `wrapper-bionic` 10 s 空闲 `VkPipelineCache` checkpoint 保护短会话被杀。
3. **跨进程 `MediaCodec` 硬解桥接**：当前 FFmpeg/GStreamer CPU 软解在 8 Elite 上够用；仅在真实 4K HEVC/AV1 游戏过场出现卡顿或明显发热时，再采用「App 独立进程 `MediaCodec` + Unix socket 收 NAL / 回 NV12/P010」方案（保持 Wine 进程内 `0 libandroid.so`）。

> **附加防雷备忘**：Android API <30 调 `pidfd_open`、API <31 调 `pidfd_getfd` **不会返回 `ENOSYS`，而是直接触发 seccomp `SIGSYS` 杀进程**（Amphora `target-triple` 为 API 30，native 层若用到 `pidfd_getfd` 必须先做 `android_get_device_api_level() >= 31` 运行时门控）。

---

## 四、明确排除 / Amphora 现状已更优（5 项）

| 项 | 裁决理由 |
|---|---|
| **Swapchain 去掉 `INPUT_ATTACHMENT`** | 已查 `wine-arm64ec/dlls/wineandroid.drv/vulkan.c:1910-1912` 与 iDroid 补丁原文：iDroid 在 A830 提速 51.8% 仅因 `metal2vulkan` 自身将带该标志的 drawable 强切 `GENERAL` + 双 subpass；DXVK/vkd3d 按需申请 usage，硬删无收益且可能误伤原生 Vulkan 应用。 |
| **Y700 动态大核绑核** | Y700（8 Elite）为 `6@3.53 GHz + 2@4.32 GHz`，按 iDroid `p_set.size() < 4` 规则本就不绑；强绑 2 核反而引发争抢。仅保留 `nice -8` 与 ≥4 核性能簇 SoC 的备选逻辑。 |
| **高通闭源驱动 4 个 Bug 规避** | Adreno 7xx/8xx 在 Amphora 走 Turnip/ir3（不走 QGLC/FlexRender），工程价值接近 0，仅作为支持 D4 路线的反面证据与 Tier 3（Adreno <700）排障参考。 |
| **`TU_DEBUG=noubwc` 与手动驱动选择器** | Amphora 已有更优的 `CP_REG_RMW` 保留 `TP_UBWC_FLAG_HINT`（全速 UBWC 零花块），且 D4 / 13 §4 明确不暴露手动 GPU 驱动切换 UI。 |
| **`libadrenotools` / `BackgroundService` / `ScrollPacing` / 无 Gradle** | Amphora 直接 fail-closed `dlopen` HAL、拥有更完整的 `SessionService`（`specialUse` + `SIGSTOP` 冻结）与 `present.c` 帧步进（p95 抖动 0.11–1.05 ms），且 Compose 强依赖 Gradle。 |

---

## 五、附：工作树未提交 `--hal-so` FTL 改动审计备忘（Devin Opus 5.5 `equatorial-relation`）

涉及 `app/src/androidTest/kotlin/build/amphora/CloudMatrixTest.kt` 与 `tools/device/ftl-matrix.sh`：
1. **[Medium-High]** 非 `cloud` 套件 / `--layer ui` / 非 `CloudMatrixTest` 的 `--class` 下 `--hal-so` 会静默上传却不被读取，且与 `--turnip-so` 同传时后者静默覆盖前者 → 在 `ftl-matrix.sh` 参数校验处直接 `exit 2` 拦截。
2. **[Medium]** `replaceHal` 用 `targets.filter { it.isFile }` 后无条件 `return true`，丢失了原先 Turnip 缺目标的 `check(target.isFile)` 断言，且 `<= 1 MiB` 静默返回 `false` → 改由公开 API `sdk.runtime.current` + `manifest.mesa` 推导路径，`override.isFile` 时用 `check` 显式报错并要求 `present.isNotEmpty()`。
3. **[Low-Medium]** 替换结果未写入 `ftl-out/` 产物，且加载实验 PanVK 后未校验 `driverID == VK_DRIVER_ID_MESA_PANVK` → 写 `hal-override.txt`（名称/大小/sha256/替换目标）并在测 PanVK 时核验驱动身份防静默回落。
4. **[Low]** `ftl-matrix.sh:101` 的 `sed -n '2,35p'` 截断了 `--timeout`/`--skip-build`/`--out`（改为 `sed -n '2,/^set -euo/{/^#/p;}'`）；修正 `SHADER_CLOUD` 注释（默认 `download` 本就不上传，`off` 实际跳过下载与离线回放，Fossilize 录制层仍在）并检查 `setGlobal` 返回值；抽取 `stage_override` 去重。

---

## 六、个人实验与玩法备忘（Y700 + Apple Silicon Mac）

- **快速尝鲜与一机四系统**：先装官方 APK 验证 `adb shell run-as dev.idroid.panel id`（`build-apk.sh` 默认 `--debug-mode`，若可 `run-as` 则免自编直接解锁 `IDROID_TARGET=app` 与 `--probe`/`--poke`）。四套系统存储门槛极高（iOS/iPadOS 各需 50 GB、watchOS 24 GB、macOS 65 GB，单套运行占 6–8 GB 内存），Y700 上建议先装 1 套（注：iPadOS 主动笔透传需先确认手头 Y700 硬件是否支持主动笔）；Apple Silicon Mac Docker 版仅 CPU 渲染（≤30 FPS），适合跑内核/ABI 差分实验。
- **高产出对照实验**：通过 `TURNIP=/path/to/libvulkan_freedreno.so scripts/build-gpu.sh driver` 将 Amphora Turnip 编入自建 iDroid 分支，在 Adreno 830 上搭「**同一份 Turnip + 两套翻译器（DXVK/vkd3d vs Metal2Vulkan）**」对照台，辅助区分翻译层与驱动层问题。
- **现实天花板**：FairPlay 加密（App Store 商业包不可运行）、重度 Unity 游戏当前仍有完成等待与网络/音频瓶颈、特定 IPSW shared cache UUID 强耦合、以及 GPL-3.0 传染与商标改名限制。
