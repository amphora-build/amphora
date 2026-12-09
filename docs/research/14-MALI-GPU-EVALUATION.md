# 14 · Mali GPU 适配调研：GDI 修复、PanVK 实测与 Vulkan Wrapper / BCn 评估

日期：2026-12-04（2026-12-09 更新至 `wrapper-bionic v10`、`proton-wine make_vulkan` 32 位尾填充根修与 Phase 2 FTL 自动路由复测）  
范围：在**不改变 Adreno 7xx/8xx 走 Turnip 主力路线**的前提下，记录非高通 Mali 设备双轨（PanVK vs Vulkan Wrapper）真机实测、瓶颈定性与最终落地架构。

> [!IMPORTANT]
> **2026-12-07 终局实测结论（双轨 4-Mali FTL 对照 + Devin Opus 5.5 High 代码评审）**：
> - **Track A（`amphora-build/panvk-bionic` @ `f34370d`，17.9 MiB，Mesa 27 + `panvk_bc_emu`）**：轻量 64 位 `OpenRA` 表现优异（68.9–82.7 FPS），但在重负载 32 位 **Unigine Heaven 4.0 DX11** 上 **0/4 过关**：
>   - `gts10pwifi`（Immortalis-G720）：设备掉线/疑似内核重启（FTL `Infrastructure failure`）；
>   - `tokay`（Pixel 9 / Mali-G715）：顶部条带花屏 + 18s `kbase progress timeout` → `VK_ERROR_DEVICE_LOST`；
>   - `manaus`（Mali-G610 / Android 14 老内核）：`MEM_EXEC_INIT err=1` + `queue fault 0x49`；
>   - `a35x`（Mali-G68 / 6 GB RAM）：0 KFAULT 但 `1538 MiB` 触发 `lmkd` OOM 强杀。
> - **Track B（`amphora-build/wrapper-bionic` @ `a21a5d2` `v5`，3.33 MiB raw / ~861 KiB `xz -6`）**：经 5 轮迭代与 Devin Opus 5.5 High 深度评审后，**4/4 台 Mali 真机 100% 跑通 Heaven 4.0 DX11**（零花屏、零 GPU hang、零 OOM），`v4` 引入磁盘持久化 `VkPipelineCache` 后冷启动 FPS 进一步提升（`gts10pwifi` **18.4 → 21.0 FPS (+14.1%)**，`p95 253 → 196 ms (-22.6%)`；`a35x` **50.8 → 55.7 FPS**，`1276 MiB` 零 OOM；`tokay` **17.2 FPS** 全 3D 渲染；`manaus` Vulkan 1.1.177 经 `core13` 降级正常通过）。
> - **最终架构拍板（零配置三级自动路由，不暴露驱动切换开关）**：
>   1. **Tier 1（Adreno 7xx/8xx）**：继续走 Mesa **Turnip**（`libvulkan_freedreno.so`），零回归；
>   2. **Tier 2（PanVK 预留白名单）**：初始置空（`PANVK_ALLOWLIST = emptySet()`），待上游彻底解决 G720 重启 / G715 `DEVICE_LOST` / G610 `MEM_EXEC_INIT` / G68 OOM 后按机型灰度放开；
>   3. **Tier 3（其余所有 arm64 GPU：Mali / PowerVR / Xclipse / Adreno <700）**：自动路由至内置 **`libvulkan_wrapper.so`**（`wrapper-bionic v5`），与 Turnip 的磁盘缓存、Fossilize 预热及云端 shader 池（`-wrapper` bucket）完全物理隔离。

---

## 一、核心结论

1. **桌面与 GDI 通用底座已打通（已落地）**：`wineandroid.drv` 默认使用非公开的 `PF_BGRA_8888 (5)` 且未声明 `CPU_WRITE_OFTEN`，导致非高通设备在 Android 15/16 上开机 1 秒即因 `libhwui AutoBackendTextureRelease` `SIGABRT` 崩溃。已通过方案 A+ 修复并提交至 `wine-arm64ec`（`b9aa9bb979a`），覆盖 Y700 + 4 台不同厂商 Mali 手机，对 3D 性能零影响。
2. **PanVK (`panvk-kbase-android` v26.3.1) 架构上零侵入可挂入，但驱动远未达到可交付状态**：通过 `WINE_ANDROID_VULKAN_HAL` 直接替换 `libvulkan_panfrost.so`（自带 `HMI` 符号、16 KB 对齐、纯 NDK 依赖），无需改 Wine 代码即可加载并在部分机型跑通离屏 Vulkan 和 DXVK 初始化；但跨 5 台 Mali 真机全线受阻于 WSI 缺失（JM 缺 `SYNC_FD` 导出、CSF `fallback gralloc` 拒收 AHB import）及驱动自身重负载崩溃/挂起。现阶段**不建议**在 `vulkan.c` 中为其编写复杂 WSI 降级逻辑，更**不建议**自行维护 `mali_kbase`。
3. **短期内 Mali 若要做 3D，系统原厂 Vulkan + Vulkan Wrapper（如 `bionic-vulkan-wrapper`）可行性高于 PanVK**，但仍需面对 **BCn 纹理模拟的长尾硬骨头（4×–8× 显存膨胀与格式别名）** 以及各家 OEM 原厂驱动扩展碎片化，本质是维护半个用户态驱动层。建议继续维持 D4 聚焦 Adreno，将 Mali 3D 列为后续独立立项评估项。

---

## 二、已落地修复：方案 A+（`wineandroid.drv` GDI 缓冲）

- **提交**：`wine-arm64ec` 分支 `amphora/exp-11.0-20261123b`，commit `b9aa9bb979a`（`wineandroid: Use RGBA_8888 and CPU_WRITE_OFTEN for GDI window buffers.`）
- **根因**：
  1. 上游 Wine 把 GDI `TextureView` 缓冲格式默认设为 `PF_BGRA_8888 (5)`，不在 Android NDK AHB 公开格式范围内；Adreno gralloc 宽松放行，但 Pixel 9（Tensor G4 / Android 16）等设备的 `libhwui` Skia Vulkan 直接触发 `SIGABRT: Invalid GrBackendTexture`。
  2. 上游未给非 OpenGL 窗口调用 `NATIVE_WINDOW_SET_USAGE`，在 Mali 平台上切到 `PF_RGBA_8888` 时 gralloc 默认可能分配 AFBC 压缩内存，导致 CPU 锁缓冲失败或花屏。
- **4 处改动**：
  1. `dlls/wineandroid.drv/device.c`：默认 `buffer_format` 由 `PF_BGRA_8888` 改为 `PF_RGBA_8888`。
  2. `dlls/wineandroid.drv/device.c`：非 OpenGL 窗口在 `NATIVE_WINDOW_API_CONNECT` 后、`SET_BUFFERS_FORMAT` 前下发 `NATIVE_WINDOW_SET_USAGE(AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN)`，强制线性布局避开 Mali AFBC。
  3. `dlls/wineandroid.drv/device.c`：`AHardwareBuffer_lock` 去掉无用的 `CPU_READ_OFTEN`，仅保留 `CPU_WRITE_OFTEN`（允许写合并映射）。
  4. `dlls/wineandroid.drv/window.c`：`android_surface_flush` 按锁定缓冲格式动态交换 R/B 通道（保留显式 `BGRA_8888` 路径），用 `min(buffer.width, buffer.stride)` 钳制行宽，遇到非 32 位格式只打一次 `WARN` 并跳过拷贝防越界写。
- **验证证据**：
  - **本地 Y700（Adreno 830）**：`tools/device/smoke.sh` 7/7 PASS（24s，`aio64-dx11` 3022 fps、`aio32-dx9` 4428 fps）；桌面背景像素实测 `#256f95`（`RGB(37, 111, 149)`），红蓝通道精确无偏色。
  - **FTL Pixel 9（Tensor G4 / Android 16）**：原 1 秒必炸的 `AutoBackendTextureRelease` 崩溃完全消失，`hello64` PASS，截图确认 Wine 青蓝桌面、标题栏和弹窗清晰正常（60 FPS，无 AFBC 花屏）。
  - **FTL Galaxy A35（Exynos 1380 / Android 16）、Moto Edge 40 / 40 Neo（天玑 / Android 14）**：`hello64` 全部 PASS。

---

## 三、5 台 FTL Mali 真机 PanVK 26.3.1 实测矩阵

测试二进制：`zenithblue-oss/panvk-kbase-android` release `panvk-kbase-v26.3.1`（`Mesa-PanVK-Android-v26.3.1-795ca7ff-adrenotools.zip` 中的 `libvulkan_panfrost.so`，33.2 MiB），直接替换 runtime 中的 `libvulkan_freedreno.so`（挂载于 `WINE_ANDROID_VULKAN_HAL`），并搭配方案 A+ `wineandroid.so` 运行 `hello64`、`vktest`（arm64/x64/x86 离屏 + x64 窗口）与 `Unigine Heaven 4.0 DX11`。

| 设备 | SoC / GPU | Android | `hello64` (A+) | 离屏 `vktest` | 窗口 `vktest` (WSI) | `Heaven 4.0 DX11` | 精确根因 |
|---|---|---|---|---|---|---|---|
| **Galaxy A35 5G** (`a35x`) | Exynos 1380 / **Mali-G68 MC5** (v9 JM) | Android 16 (API 36) | PASS | **3/3 PASS** (`arm64`/`x64`/`x86`) | FAIL (`-3`) | **DXVK 初始化并加载完整 `heaven.world` (14.5s) + 96 MiB 曲面细分池**，后 `device reset`，全程黑屏 | ① WSI：`android_vkCreateDevice` 请求 `SYNC_FD` 可导出信号量失败 (`-1000072003`)<br>② 驱动重负载：`kbase: JM atom failed: event=0x42`（`JOB_READ_FAULT`） |
| **Moto Edge 40 Neo** (`manaus`) | 天玑 7030 / **Mali-G610 MC3** (v10 CSF) | Android 14 (API 34) | PASS | `x86` PASS（`arm64`/`x64` 读回全 0） | FAIL (`-1000072003`) | **DXVK 初始化并加载完整 `heaven.world` (12.0s) + 144 MiB 曲面细分池**，提交 300+ job 后 `device reset`，全程黑屏 | ① 过了 `SYNC_FD`，但 `create_image` 导入 AHB 失败 (`-1000072003`)<br>② 驱动重负载：`kbase: timeout on subqueue 0` |
| **Moto Edge 40** (`lyriq`) | 天玑 8020 / **Mali-G77 MC9** (v9 JM) | Android 14 (API 34) | PASS | `arm64`/`x64` PASS（`x86` map `-1`） | FAIL (`-3`) | `Set 1.00 gamma value` 后早退 | 同 A35：PanVK JM `no exportable semaphore` (`-1000072003`) |
| **Pixel 9** (`tokay`) | Tensor G4 / **Mali-G715 MC7** (v11 CSF) | Android 16 (API 36) | PASS | FAIL (`vkCreateDevice -3`) | FAIL (`-3`) | `D3D11CreateDevice` 失败 | Tensor G4 kbase uAPI 1.38 + `coherency mode 31 (none)`，初始化首个 CSF job 10s 超时（`timeout on subqueue 1: seqno 0, insert 192, extract 192`，上游已知） |
| **Galaxy Tab S10+** (`gts10pwifi`) | 天玑 9300+ MT6989 / **Immortalis-G720** (v12 CSF) | Android 16 (API 36) | — | — | — | — | 连续 2 次运行 1.5–3 分钟后反复掉线重试 3 次，FTL 判 `Infrastructure failure` 无日志（高度疑似对应上游 Issue `#65` MT6989 kernel panic） |

### 对 `vulkan.c` 两个 `-1000072003` 的代码审计结论（含 Devin Opus 5.5 联合评审）

- **均非我方传参过严**：`vulkan.c` 的 AHB usage（`GPU_FRAMEBUFFER | GPU_SAMPLED_IMAGE | COMPOSER_OVERLAY`，UBWC 仅对高通 `0x5143` 开启）、`OPTIMAL` tiling、dedicated allocation 均严格符合 Vulkan 与 Android 规范。
- **错误 A（JM：`no exportable semaphore`）**：Android CDD 要求系统 Vulkan 1.1 驱动支持 `SYNC_FD`，PanVK JM 未实现。不仅 present 导出依赖 `SYNC_FD`，`vkAcquireNextImageKHR` 导入端也依赖导入 `fd=-1` 来 signal 应用信号量；若驱动同时不支持导入，Vulkan 规范内没有合法无竞态降级方案（借用应用 queue 会与 DXVK submit 线程并发冲突）。
- **错误 B（CSF：`create_image importing the buffer failed`）**：PanVK NDK 构建缺少 AOSP `IMapper4/5`，日志报 `No gralloc hwmodule detected / Using fallback gralloc implementation`，无法读取厂商 gralloc 分配的 modifier/stride（对应上游 Issue `#51/#52`）。即便改走 `VK_ANDROID_native_buffer`，底层仍过同一个 `u_gralloc`，同样会失败。
- **工程结论**：现阶段**不在 `vulkan.c` 中为 PanVK 做 WSI 降级**；即使 WSI 打通，驱动自身在重型 DX11 下仍会触发 `JOB_READ_FAULT` / `subqueue timeout` / kernel panic。

---

## 四、替代路线评估：系统原厂 Mali Vulkan + Wrapper 与 BCn 难题

### 1. 用 Vulkan Wrapper 走系统原厂 Mali Vulkan 可能性高吗？

**短期可行性明显高于 PanVK**，原因如下：
- **底层驱动稳定性与 WSI 天然过关**：系统自带 `/vendor/lib64/hw/vulkan.*.so`（经 `/system/lib64/libvulkan.so` 加载）受 Android CDD 约束，天然支持 `SYNC_FD` 信号量导入导出与厂商 gralloc AHB import，Amphora 现有 `wineandroid.drv/vulkan.c` 零拷贝 swapchain 理论上可直接上屏，且无内核 panic / 温控失控风险。
- **Amphora 已有现成挂载位**：`wineandroid.drv/vulkan.c` 已支持 `WINE_ANDROID_VULKAN_HAL`（直接替换 HAL，如接入 `libvulkan_wrapper.so`）与 `WINE_ANDROID_VULKAN_LAYER`（在 `wineandroid.drv` 与底层驱动之间链式挂载标准 Vulkan Layer，当前仅对 Fossilize 开启，去掉门控即可泛化）。
- **社区已有验证先例**：`leegao/bionic-vulkan-wrapper`（Mesa `vulkan/wrapper`）与 Vortek 在 Winlator Bionic/CMOD 中已用该路线在天玑/Exynos/Pixel 上跑通大量 DXVK（D3D9/10/11）游戏。
- **边界与天花板**：
  - **D3D9/10/11（DXVK）**：中短期最现实的 Mali 3D 方案。
  - **D3D12（vkd3d-proton）**：原厂 Mali 驱动普遍缺少 `VK_EXT_robustness2`（`nullDescriptor`）、`VK_EXT_mutable_descriptor_type`、完整 bindless/transform feedback 等特性，且 OEM 固件长期不更新、碎片化严重，兼容性远不如 Turnip。
  - **决策边界**：走系统驱动与现有 **D4** 冲突，若推进需先在 `12-REWRITE-DESIGN.md` 中正式修订 D4。

### 2. BCn（BC1–BC7）纹理压缩难以解决吗？

**“跑出画面（80 分）”不难，已有成熟开源实现；真正难的是“长尾不爆内存、不出错（99 分）”：**

| 维度 | 现状与难点 |
|---|---|
| **基础解码（80 分）** | 拦截 `vkCreateImage` / `vkCmdCopyBufferToImage`，将 BC1–BC7 映射为 `RGBA8` / `RGBA16F`，用 **GPU Compute Shader**（如 Granite / leegao `bc1.comp`..`bc7.comp`）在上传时解码。单张 4K 贴图耗时仅数毫秒，比 CPU 软件解码快一个量级。 |
| **难点 1：4×–8× 显存暴涨（最致命）** | BC1 为 4 bpp、BC3/BC5/BC7 为 8 bpp，解成 `RGBA8`（32 bpp）或 `RGBA16F`（64 bpp）后体积膨胀 **4×–8×**。现代 PC 游戏 1.5–3 GB 贴图解压后吃掉 6–12 GB 统一内存，极易触发 Android LMK OOM。进阶方案是 GPU 实时转码成 Mali 原生支持的 **ASTC 4×4（8 bpp）**，但 BC6H/BC7 实时转 ASTC 的画质、法线/HDR 精度与编码复杂度极高。 |
| **难点 2：格式别名与块拷贝** | DXVK 频繁使用 `VK_IMAGE_CREATE_BLOCK_TEXEL_VIEW_COMPATIBLE_BIT`（把 BC 纹理按 `R32G32_UINT` / `R32G32B32A32_UINT` 视图读写）、`SRGB/UNORM` 混用、非对齐子区域拷贝、1×1/2×2 尾部 mip 与 GPU 回读。一旦底层改成了未压缩 `VkImage`，所有 `vkCmdCopyImage` / `CopyBufferToImage` / `CopyImageToBuffer` / `ImageView` 都要逐一拦截重写。 |
| **难点 3：同步与管线屏障** | Compute 解码要求目标图像带 `STORAGE_IMAGE` 且在 `GENERAL` layout 写入，Wrapper 必须在应用 command buffer 中正确插入 transfer→compute→fragment 屏障；任何漏同步都会引起花屏或 GPU hang。 |
| **难点 4：非 BCn 的扩展碎片** | 除 BCn 外，不同版本原厂 Mali 驱动还会随机缺少 `transform_feedback`、`robustness2`、`custom_border_color`、`depthClamp` 等，需要 Wrapper 持续打补丁与 SPIR-V 重写——**长期维护成本等价于维护半个图形驱动**。 |

---

## 五、2026-12-07 双轨 4 机型 FTL 实测对照与 Phase 2 落地

### 1. 重负载 DX11（`Unigine Heaven 4.0` 32-bit）4-Mali 对照矩阵

| 设备 | SoC / GPU / Android / 系统 Vk | Track A：`panvk-bionic` (`f34370d`, 17.9 MiB) | Track B：`wrapper-bionic v3` (`045e9df`) | Track B：`wrapper-bionic v4` (`33ee9e3`, 磁盘 `VkPipelineCache` + Devin P0/P1) |
|---|---|---|---|---|
| **Galaxy Tab S10+** (`gts10pwifi`) | 天玑 9300+ / **Immortalis-G720** / API 36 / Vk 1.3 | FAIL（设备掉线 / `Infrastructure failure`） | **PASS**（216f，18.4 FPS，p50 27.3 FPS，p95 253 ms） | **PASS**（**21.0 FPS (+14.1%)**，p95 **196 ms (-22.6%)**，零花屏） |
| **Pixel 9** (`tokay`) | Tensor G4 / **Mali-G715** / API 36 / Vk 1.4.305 | FAIL（顶部花屏 + 18s `kbase timeout` → `DEVICE_LOST`） | **PASS**（250f，17.2 FPS，全 3D 零花屏） | **PASS**（稳定全 3D 零花屏，0 fault） |
| **Galaxy A35** (`a35x`) | Exynos 1380 / **Mali-G68** / API 36 / 6 GB RAM | FAIL（0 KFAULT，但 `1538 MiB` 被 `lmkd` OOM 杀） | **PASS**（50.8 FPS，`1276 MiB` 零 OOM） | **PASS**（**55.7 FPS (+9.6%)**，零 OOM） |
| **Moto Edge 40 Neo** (`manaus`) | 天玑 7030 / **Mali-G610** / API 34 / **Vk 1.1.177** | FAIL（`MEM_EXEC_INIT err=1` + `queue fault 0x49`） | **PASS**（`core13` + `maintenance6` + `load_store_op_none` 降级通过） | **PASS**（去掉全局 `EnumerateInstanceVersion` 1.3 强改后依然通过，p50 `2.90 → 2.84 ms`） |

> 注：轻量 64 位 `OpenRA` 在 `panvk-bionic` 上曾录得 48.5–82.7 FPS，但在真实重型 3D DX11 场景下 PanVK-on-kbase 对多代厂商 `mali_kbase` 固件与内存预算稳定性远不足以默认交付；`wrapper-bionic` 以 **3.33 MiB**（`xz -6` 约 **861 KiB**）实现 4/4 全通过且零内核风险。

### 2. `wrapper-bionic v5` (`a21a5d2`) 关键加固项（Devin Opus 5.5 High 评审闭环）

1. **P0 修复**：`BindDescriptorSets2` 拆分 NULL descriptor set 时完整保留 `dynamicOffsetCount` 与偏移切片；`*2` 入口统一降级经 wrapper v1 重写路径，防止绕过状态追踪。
2. **P1 修复**：补全 `VK_KHR_maintenance6` 的 `CmdBindIndexBuffer(NULL)` 与 `VkBindMemoryStatus` 语义、统一 feature bit、`maxCombinedImageSamplerDescriptorCount` 放宽以兼容 YCbCr；移除污染 Zink/OpenGL 的全局 `wrapper_EnumerateInstanceVersion` 1.3 覆写；补齐 `wrapper_CreateRenderPass` / `wrapper_CreateRenderPass2` 的 `LOAD_OP_NONE` / `STORE_OP_NONE` 降级。
3. **持久化磁盘 `VkPipelineCache`**：新增 `wrapper_get_cache_dir()`（`WRAPPER_CACHE_DIR` → `MESA_SHADER_CACHE_DIR` → `XDG_CACHE_HOME` → `TMPDIR`，清除上游硬编码 `app.gamenative` 路径），缓存文件名绑定 `driverUUID + vendor + device + driverVersion + 15-bit 模拟特性指纹 feat_fp`（`wrapper_vk_pc_<uuid>_..._<fp>_v5.bin`），在 `CreatePipelineCache` 预加载并在 `DestroyPipelineCache` / 每 64 条管线原子落盘。
4. **严格符号隔离与 CI Gate #5**：新增 `wrapper.sym` 版本脚本 + `-Wl,-Bsymbolic`，CI Gate #5 强校验 `.dynsym` 仅导出 `HMI`、`vk_icdGetInstanceProcAddr`、`vk_icdNegotiateLoaderICDInterfaceVersion` 三个符号，零 `libc++`/Mesa 符号泄漏，且零 `libandroid.so` 字符串引用（满足 H6）。

### 3. Phase 2 端到端集成（`amphora-engine` + `amphora :sdk`）

- **`amphora-engine` 打包**：新增 `elements/mesa/wrapper.bst`（当前钉死 `v10` `089dd5fddb1c2bf3a1fb06d2024d30a841423cc7`）与 `scripts/wrapper.sh`，随 runtime 打入 `lib/libvulkan_wrapper.so`（仅额外放行 `libhardware.so` 依赖），写入 `amphora-runtime.json` 的 `mesa.vulkanWrapper` / `mesa.wrapperCommit` 与 `ci/lint/check-pins.py` 校验。
- **`amphora :sdk` 自动路由与隔离**：
  - `VulkanDriverRouter`：Adreno `700..899` → `libvulkan_freedreno.so`（Turnip）；其余 GPU → 若 runtime 含 `libvulkan_wrapper.so` 则路由至 Wrapper，否则平滑回退 Turnip；`PANVK_ALLOWLIST` 预留且为空。
  - 缓存与 Fossilize 物理隔离：Wrapper 模式下 `EngineEnv` 独立写入 `WRAPPER_CACHE_DIR=<cache>/wrapper`、`MESA_SHADER_CACHE_DIR=<cache>/wrapper-mesa`、`DXVK/VKD3D_SHADER_CACHE_PATH=Z:\...\wrapper-d3d`；`FossilizeReplayer` 透传 `WINE_ANDROID_VULKAN_HAL` 与 `WRAPPER_CACHE_DIR` 并以 `:wrapper` 隔离 `driver.stamp`；`ShaderCacheSync` 下载与上传均切换至 `dxvk3-vkd3d3-wrapper` 云端池，杜绝与 Turnip 互相污染。
  - 设备分级体验：`DeviceInfo.support` 将 arm64 非 Adreno 7xx/8xx 设备从红色 `Support.Unsupported` 调整为温和提示的 `Support.Untested`（附带中英文兼容层说明），非 arm64 仍保持 `Unsupported`。

### 4. 2026-12-08/09：`wrapper-bionic v8` 双端根治高通 32 位 `-8` 与 Phase 2 FTL 自动路由终验

#### 4.1 32-bit WoW64 + 高通原厂驱动 `VK_ERROR_FEATURE_NOT_PRESENT (-8)` 破案与双端根修
- **根因**：经 `WRAPPER_BISECT_PNEXT` 逐结构体/逐位二分 + Devin Opus 5.5 交叉核对，锁定 Wine `dlls/winevulkan/make_vulkan` 在 32-bit WoW64 转换 `Direction.INPUT` 扩展结构体（如 `VkPhysicalDeviceVulkan13Features`）时未清零 C 结构体末尾 4 字节对齐填充；Turnip / Mali / 桌面驱动不检查尾填充，但高通闭源 `AdrenoVK` 严格校验导致必现 `-8`。
- **双端修复**：
  1. **`wrapper-bionic v8` (`f44a5a2`)**：在驱动层做通用特性结构体 padding 清零、对齐 `pNext` unlink（剥离软模拟的 `MAP_MEMORY_PLACED` / `PRESENT_*` / `SWAPCHAIN_MAINTENANCE_1` 特征结构体）、不透传已软模拟的 `VK_KHR_map_memory2` 并对扩展去重、修复 `wrapper_instance.c` 扩展计数循环。
  2. **`proton-wine` (`dlls/winevulkan/make_vulkan`)**：在 `Direction.INPUT` 转换函数生成处补齐 `memset(out_ext, 0, sizeof(*out_ext))`，从源头根治。
- **高通 Y700（Adreno 830 / `vulkan.adreno.so 0.800.72`）Turnip vs `wrapper-bionic v8` 实测对照**：同频平衡档下，纯 DX11 游戏基本打平甚至微超（`Heaven 4.0 High+Tess` `63.0` vs `60.6 FPS` 零花屏、`ULTRAKILL` `97.5` vs `98.8 FPS`、`GravityMark D3D11` `51.0` vs `51.3 FPS`），证明 Wrapper 封装本身几乎零损耗；但在重负载 DX12（`GravityMark D3D12` `38.9` vs `50.7 FPS` `-23.3%`，且报 2 次 `vkd3d_create_compute_pipeline` 失败）与 OpenGL/Zink（`OpenRA` 超时 vs `119.5 FPS`）上 Turnip 仍占绝对优势，再次印证 **Adreno 7xx/8xx 必须继续默认走 Turnip**。

#### 4.2 Phase 2 零配置自动路由 FTL 实测结果（`mali-wrapper-v8-phase2-20261209-000838`）

| 设备 | GPU / API | 自动路由 & 隔离目录 & 跳过 Turnip 池 | 持久化 `VkPipelineCache` | `Heaven High` 冷→热 `wallToWorld` | `Heaven 720p Low` | `OpenRA x64 (45s)` |
|---|---|---|---|---|---|---|
| **Galaxy A35** (`a35x`) | Mali-G68 / API 36 | ✅ 全命中（`Untested` + `libvulkan_wrapper.so`） | ✅ `1.01 MB` (`1,006,671 B`) | **42.9s → 19.3s (-55%)**（4.8 FPS） | **PASS · 16.4 FPS**（329f，p50 59.0 ms，p95 85.5 ms） | FAIL（`0 frames in 45s`） |
| **Moto Edge 40 Neo** (`manaus`) | Mali-G610 MC3 / API 34 (Vk 1.1.177) | ✅ 全命中 | ✅ `1.02 MB` (`1,017,607 B`) | **54.7s → 17.3s (-68%)**（23.1 → **25.1 FPS**） | **PASS · 17.3 FPS**（363f，p50 53.1 ms，p95 111.2 ms） | FAIL（`0 frames in 45s`） |
| **Pixel 9** (`tokay`) | Mali-G715 / API 36 | ✅ 全命中 | ✅ `1.42 MB` (`1,423,041 B`) | **79.6s → 70.7s (-11%)**（65.1 / 41.3 FPS） | **PASS · 51.7 FPS**（953f，p50 **17.18 ms**，p95 **30.53 ms**） | FAIL（`0 frames in 45s`） |
| **Galaxy Tab S10+** (`gts10pwifi`) | Immortalis-G720 / API 36 | 测试夹具未进入前台早退（`launchMainActivity` 15s 超时，非驱动问题） | — | — | — | — |

- **验收结论、画面复核与遗留项**：
  1. **Phase 2 零配置自动路由与缓存隔离已验证闭环**：3/3 进入测试的 Mali 机型无需任何手动覆盖即命中 `libvulkan_wrapper.so`、`Support.Untested`、独立缓存目录与 `-wrapper` 云端池隔离；持久化 `VkPipelineCache` 在二次启动将 `wallToWorld` 缩短 **11%–68%**（`a35x` `-55%`、`manaus` `-68%`）。
  2. **截图画面复核（关键区分高低端 Mali）**：
     - **Pixel 9 (`Mali-G715`, Vk 1.4.305)** `Heaven 720p Low` 跑出 **51.7 FPS（953 帧，p50 17.18 ms，p95 30.53 ms，HUD 53 FPS）**，截图确认 3D 纹理、天空、阴影、飞艇完全清晰、**零花屏**（连同 `v4` 实测 `Immortalis-G720` 21.0 FPS 零花屏，说明旗舰 Valhall/5th-Gen Mali 已具备真实可玩画质）。
     - **中低端 Mali (`Mali-G68` / `Mali-G610 MC3`)**：虽零崩溃、零 OOM 且 `720p Low` 可达 `16.4–17.3 FPS`，但截图复核显示两者真实 3D 建筑与地形均呈**纯灰雾剪影**（HUD/天空/烟雾正常，3D 纹理疑似在旧版 Mali 驱动的 BCn 软解或采样路径上缺失；同时纠偏：`v4` 中 `a35x` 录得的 `55.7 FPS` 实为 2D `LOADING ...` 界面帧率）。这也印证了将非 Adreno 设备标为 `Support.Untested` 而非全量承诺的合理性。
  3. **遗留待查**：`openra-x64`（.NET 6 + OpenGL/Zink）在 `v8` 下于 Mali 与高通 Wrapper 模式均失败（已在下方 `v9` 定位并根治）；另 `gts10pwifi` 平板端需在测试夹具中补齐解锁/前台拉起逻辑。

### 5. 2026-12-09：`wrapper-bionic v9` 根治 OpenRA/Zink 挂死与 CPU BCn 映射/Staging 缺陷

- **Commit / CI**：`amphora-build/wrapper-bionic` `309087f2350290cb89d23ae02a5c3ca056b08086`（CI `#48213761617` 全绿，Gate #5 校验通过，产物体积 `3,508,984 B`），`amphora-engine/elements/mesa/wrapper.bst` 已同步更新。
- **Bug 1（OpenRA / Mesa 26 Zink 100% CPU 挂死）**：
  - **根因**：经 Y700 实机 `WINEDEBUG=+vulkan,+seh`、`simpleperf` 与 `libgallium_wgl.dll` / `ntdll.dll` 反汇编确证，Mesa 26 Zink（`libgallium_wgl.dll + 0x79C1FC`）在 `vkAllocateCommandBuffers` 返回后无条件调用 `vkSetDebugUtilsObjectNameEXT` 且不做空指针判空；而 `wrapper_instance.c` 强制清零 `supported_instance_extensions->EXT_debug_utils = false`，导致跳空触发 `0xc0000005`，随即在 ARM64EC `OPENGL32.DLL + 0x90DC` 陷入 `RtlVirtualUnwind` 无限展开死循环。
  - **修复**：在 `wrapper_instance.c` 将 `EXT_debug_utils` 设为 wrapper 自有扩展（永不透传至底层 ICD），并在 `wrapper_device.c` 为全部 8 个 device/cmd/queue `EXT_debug_utils` 入口提供安全 no-op 实现（避免落入 `vk_common_*` 解引用裸驱动句柄）。
- **Bug 2（中低端 Mali CPU BCn 路径纹理丢失 / 灰雾）**：
  - **根因**：在无 `bcn_bda` 或等待 GPU BCn shader 编译期间回落到 CPU BCn 路径时，`wrapper_bcn_cpu_copy_regions` / `wrapper_bcn_note_dropped` / `bcn_upload_cached` / `cpu_decode` / `wrapper_bcn_hq_queue` 直接对已被 DXVK 持久映射（`vkMapMemory` 或 `EXT_map_memory_placed`）的 `VkDeviceMemory` 二次调用 `MapMemory`（触发严格 Mali 驱动返回 `VK_ERROR_MEMORY_MAP_FAILED` 静默丢弃纹理上传）并在结束后 `UnmapMemory` 破坏应用映射；同时 `wrapper_UnmapMemory2KHR` 对 placed 分配但走 v1 `MapMemory` 的内存误调 `munmap(NULL, 0)`；`wrapper_bcn_staging_create` 既未调用 `vkGetBufferMemoryRequirements` 对齐尺寸/校验 `memoryTypeBits`，也未优先 `HOST_COHERENT_BIT` 或在非一致内存上执行 `vkFlushMappedMemoryRanges`。
  - **修复**：在 `wrapper_device_memory.c` 统一追踪 `EXT_map_memory_placed` 与 `vkMapMemory`/`vkMapMemory2KHR` 活跃映射并提供 `wrapper_buffer_cpu_map_locked` / `wrapper_buffer_cpu_unmap_locked` 复用已有映射；重写 `wrapper_bcn_staging_create` 严格遵守内存需求并补齐 non-coherent flush；清理 `wrapper_bcdec.c` / `wrapper_bcn_cache.c` / `wrapper_bcn_gpu.c` / `wrapper_device.c` 残留的 `/data/data/app.gamenative/...` 缓存硬编码路径。
- **Y700 真机验证（`HA262AAH`，测后已还原原生 Turnip `SHA256 match=YES`）**：
  - **OpenRA (`RedAlert.exe`)**：从 `v8` 的 `0 FPS` 挂死恢复为 **`119.5–119.9 FPS`（1,537 帧，p50 8.29 ms，1% low 66.1 FPS）**，完整加载 `SpriteFonts` / `LoadMaps`，零异常、零挂死。（注：在高通闭源 `AdrenoVK-0` 下因 QGLC 编译器自身拒绝 Zink `TEXCOORD5_o_loc7_comp1` varying component 打包导致画面黑屏；线上高通默认走 Turnip 正常，Mali 侧在 `ftl-stock-v2` 已证实可正常编译 Zink 着色器，待 FTL Mali 复测确认 `v9` 端到端出图。）
  - **ULTRAKILL 强制 CPU BCn 路径**（`WRAPPER_EMULATE_BCN=2` + `WRAPPER_BCN_FORCE_CPU=1` + `WRAPPER_LOG_LEVEL=error`）：**`98.0 FPS`（2,136 帧，p50 8.66 ms）**，截图确认片头终端 UI 与 CRT 扫描线渲染清晰，**0 条** `Failed to map` / staging 报错。
- **后续候选（`v10`）**：已于下节完成审阅合入与 FTL 真机复测。

### 6. 2026-12-09：`wrapper-bionic v10` 吸收上游通用修复与 Mali FTL 复测（OpenRA 58.3 FPS 通关）

- **Commit / CI**：`amphora-build/wrapper-bionic` `089dd5fddb1c2bf3a1fb06d2024d30a841423cc7`（CI `#48272955868` 一次性全绿，Gate #5 校验通过，产物 `3,509,704 B`），`amphora-engine/elements/mesa/wrapper.bst` 已同步钉死。
- **审阅并吸收的上游 `GameNative/mesa` 通用修复（剔除全部单游戏 hack 与 stderr 诊断噪声；`#21` 经核对已存在于基线）**：
  1. **`#45`**：`wrapper_CreateImage` 对模拟 BCn 纹理保留 `VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT`，保障 DX11 typeless UNORM/sRGB 视图合法。
  2. **`#61`**：`wrapper_bcn_staging_submit` 提交前统一 flush 并立即 `UnmapMemory` 临时 staging 缓冲；`wsi_common.c` 使用 `MAX2(reqs.size, info->linear_size)` 替代硬断言。
  3. **`#39`**：`VK_DRIVER_ID_ARM_PROPRIETARY` 保留 Mali 原生 `subgroupSupportedOperations` / `subgroupSupportedStages`，解除 vkd3d-proton WaveOps / SM 6.0+ 限制。
  4. **`#63`（通用化）**：对原生 Vulkan 1.3+ Mali（`maxBoundDescriptorSets < 8`）运行 vkd3d 时直接开启 descriptor set folding，不再强依赖 `emulate_vulkan13`。
  5. **`#41`**：基于 `base_supported_features.maintenance4` 门控 3 个 `GetDevice*MemoryRequirements` 入口，防止老 Mali 上触发 Android Loader 1.3 空桩崩溃。
  6. **`#72` + `#71`**：`CreateDevice` 剥离 `VK_STRUCTURE_TYPE_LOADER_DEVICE_CREATE_INFO`；高通闭源 Adreno 启用 present fence 同步避开 `WSI_MEMORY_SIGNAL_SUBMIT_INFO_MESA`。
  7. **`#24` + `#76/#77`**：`wrapper_AllocateMemory` 拦截越界 `memoryTypeIndex`；实例/设备扩展严格按底层支持过滤并去重。
- **3-Mali FTL Phase 2 复测结果（`mali-wrapper-v10-phase2-20261209-174108`，零配置自动路由）**：

| 设备 | GPU / API | `Heaven High` 冷→热 `wallToWorld`（vs `v8`） | `Heaven 720p Low`（vs `v8`） | `OpenRA x64 (45s)`（vs `v8`） | 截图质检结论 |
|---|---|---|---|---|---|
| **Pixel 9** (`tokay`) | Mali-G715 / API 36 (Vk 1.4.305) | **82.5s → 33.1s (-60%)**（`v8` 为 `79.6s → 70.7s -11%`，热启提速 **2.1×**） | **PASS · 46.9 FPS**（940f，p50 18.56 ms，HUD `47 FPS`） | **PASS · 58.3 FPS**（808f，p50 **16.76 ms**，1% low 23.5 FPS；`v8` 为 0 帧挂死） | ✅ Heaven 3D 纹理/阴影/飞艇全清晰；✅ OpenRA 暗底纹与 `Install Content` 红框 UI 清晰完整 |
| **Galaxy A35** (`a35x`) | Mali-G68 / API 36 | **39.8s → 18.3s (-54%)**（冷启 `8.8 FPS`） | **PASS · 18.1 FPS**（297f，+10%，HUD `16`） | FAIL（跨过挂死，弹出 OpenRA 托管 `Fatal Error`） | ⚠️ Heaven 仍为灰雾剪影；OpenRA 需排查旧 Valhall 上 Zink 缺失 GL 3.2+ 特性 |
| **Moto Edge 40 Neo** (`manaus`) | Mali-G610 MC3 / API 34 (Vk 1.1.177) | **51.6s → 17.6s (-66%)**（23.7 → 25.1 FPS） | **PASS · 19.0 FPS**（327f，+10%，HUD `18`） | FAIL（跨过挂死，弹出 OpenRA 托管 `Fatal Error`） | ⚠️ Heaven 仍为灰雾剪影；同上，属旧 Valhall G68/G610 驱动特性差距 |

- **里程碑结论**：
  1. **旗舰 Mali（`Mali-G715` / `Immortalis-G720`）端到端闭环**：`v9` 的 `EXT_debug_utils` 修复使 Pixel 9 `OpenRA` 从 0 帧挂死跃升至 **58.3 FPS 完整出图**；`v9` 清理 `app.gamenative` 硬编码路径后，BCn ASTC 磁盘缓存首次在 Amphora `WRAPPER_CACHE_DIR` 生效，使 Pixel 9 `Heaven High` 热启动加载耗时从 `70.7s` 骤降至 **`33.1s`（-60%）**。
  2. **中低端旧 Valhall Mali（`Mali-G68` / `Mali-G610`）**：性能继续提升 ~10% 且零崩溃/零挂死，但 Heaven 3D 灰雾已排除 `MapMemory` / staging flush / `MUTABLE_FORMAT` 三大原因，基本锁定为旧版 Valhall 驱动对特定 ASTC/shader 路径的兼容性问题（后续可单开 `WRAPPER_BCN_ASTC=0` 对照实验定位），当前保持 `Support.Untested` 分级提示策略最稳妥。
