package build.amphora.sdk.internal.engine

import build.amphora.sdk.engine.InstalledRuntime
import java.io.File

/** Which bundled Vulkan HAL backend the runtime routes a device to. */
internal enum class VulkanBackend {
    /** Mesa Turnip (`libvulkan_freedreno.so`) for Adreno 7xx/8xx. */
    TURNIP,

    /** Mesa Vulkan wrapper (`libvulkan_wrapper.so`) over the vendor HAL for non-Adreno 7xx/8xx GPUs. */
    WRAPPER,
}

/** Resolved Vulkan HAL backend and on-disk library path for a session. */
internal data class SelectedVulkanDriver(val backend: VulkanBackend, val halFile: File)

/**
 * Zero-knob three-tier GPU auto-routing:
 * 1. Tier 1 — Qualcomm Adreno 7xx/8xx: Mesa Turnip (`libvulkan_freedreno.so`).
 * 2. Tier 2 — Reserved PanVK allowlist (currently empty pending upstream Mali stability fixes).
 * 3. Tier 3 — All other GPUs (Mali, PowerVR, Xclipse, Adreno <700, unknown): bundled Vulkan
 *    compatibility wrapper (`libvulkan_wrapper.so`) when present in the runtime, falling back
 *    to Turnip on older Turnip-only runtimes.
 */
internal object VulkanDriverRouter {
    internal const val DEFAULT_WRAPPER_PATH = "lib/libvulkan_wrapper.so"
    internal const val WRAPPER_SO_NAME = "libvulkan_wrapper.so"
    internal const val WRAPPER_CACHE_SUBDIR = "wrapper"
    internal const val WRAPPER_MESA_SUBDIR = "wrapper-mesa"
    internal const val WRAPPER_D3D_SUBDIR = "wrapper-d3d"

    /**
     * Tier 2 Mali PanVK allowlist (e.g. GL_RENDERER names verified against heavy DX11/DX12 loads).
     * Intentionally empty until upstream PanVK resolves kernel/device-lost/OOM regressions.
     */
    internal val PANVK_ALLOWLIST: Set<String> = emptySet()

    fun select(runtime: InstalledRuntime, gpu: String?, adreno: Int?): SelectedVulkanDriver? {
        val mesa = runtime.manifest.mesa ?: return null
        val turnipFile = File(runtime.dir, mesa.vulkanDriver)
        if (adreno != null && adreno in 700..899) {
            return SelectedVulkanDriver(VulkanBackend.TURNIP, turnipFile)
        }
        val wrapperRel = mesa.vulkanWrapper ?: DEFAULT_WRAPPER_PATH
        val wrapperFile = File(runtime.dir, wrapperRel)
        if (wrapperFile.isFile) {
            return SelectedVulkanDriver(VulkanBackend.WRAPPER, wrapperFile)
        }
        return SelectedVulkanDriver(VulkanBackend.TURNIP, turnipFile)
    }

    /** True when [halPath] points to the bundled Vulkan compatibility wrapper (`libvulkan_wrapper.so`). */
    fun isWrapperHal(halPath: String?): Boolean = halPath != null && File(halPath).name == WRAPPER_SO_NAME
}
