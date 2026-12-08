# 14 · Mali GPU 适配调研：GDI 修复、PanVK 实测与 Vulkan Wrapper / BCn 评估

日期：2026-12-04（2026-12-09 更新至 `wrapper-bionic v8`、`proton-wine make_vulkan` 32 位尾填充根修与 Phase 2 FTL 自动路由终验）  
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

- **`amphora-engine` 打包**：新增 `elements/mesa/wrapper.bst`（当前钉死 `v8` `f44a5a2b7999ca428c254295724cfa0b2ccd22ca`）与 `scripts/wrapper.sh`，随 runtime 打入 `lib/libvulkan_wrapper.so`（仅额外放行 `libhardware.so` 依赖），写入 `amphora-runtime.json` 的 `mesa.vulkanWrapper` / `mesa.wrapperCommit` 与 `ci/lint/check-pins.py` 校验。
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

#### 4.2 Phase 2 零配置自动路由 FTL 实测结果（`mali-wrapper-v8-phase2-20261209-000838`）

| 设备 | GPU / API | 自动路由 & 隔离目录 & 跳过 Turnip 池 | 持久化 `VkPipelineCache` | `Heaven High` 冷→热 `wallToWorld` | `Heaven 720p Low` | `OpenRA x64 (45s)` |
|---|---|---|---|---|---|---|
| **Galaxy A35** (`a35x`) | Mali-G68 / API 36 | ✅ 全命中（`Untested` + `libvulkan_wrapper.so`） | ✅ `1.01 MB` (`1,006,671 B`) | **42.9s → 19.3s (-55%)**（4.8 FPS） | **PASS · 16.4 FPS**（329f，p50 59.0 ms，p95 85.5 ms） | FAIL（`0 frames in 45s`） |
| **Moto Edge 40 Neo** (`manaus`) | Mali-G610 MC3 / API 34 (Vk 1.1.177) | ✅ 全命中 | ✅ `1.02 MB` (`1,017,607 B`) | **54.7s → 17.3s (-68%)**（23.1 → **25.1 FPS**） | **PASS · 17.3 FPS**（363f，p50 53.1 ms，p95 111.2 ms） | FAIL（`0 frames in 45s`） |
| **Pixel 9** (`tokay`) | Mali-G715 / API 36 | ✅ 全命中 | ✅ `1.42 MB` (`1,423,041 B`) | **79.6s → 70.7s (-11%)**（65.1 / 41.3 FPS） | **PASS · 51.7 FPS**（953f，p50 **17.18 ms**，p95 **30.53 ms**） | FAIL（`0 frames in 45s`） |
| **Galaxy Tab S10+** (`gts10pwifi`) | Immortalis-G720 / API 36 | 测试夹具未进入前台早退（`launchMainActivity` 15s 超时，非驱动问题） | — | — | — | — |

- **验收结论与遗留项**：
  1. **Phase 2 零配置自动路由与缓存隔离已验证闭环**：3/3 进入测试的 Mali 机型无需任何手动覆盖即命中 `libvulkan_wrapper.so`、独立缓存目录与 `-wrapper` 云端池隔离；持久化 `VkPipelineCache` 在二次启动将 `wallToWorld` 缩短 **11%–68%**，Pixel 9 在 `720p Low` 跑出 **51.7 FPS（p95 30.5 ms）**。
  2. **遗留待查**：`openra-x64`（OpenGL/Zink + .NET/Mono 路径）在自动路由配置下 3/3 录得 `0 frames in 45s`，需单开排查 `wrapper-mesa` / Zink 初始化日志；另 `gts10pwifi` 平板端需在测试夹具中补齐解锁/前台拉起逻辑。
