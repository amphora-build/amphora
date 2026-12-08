package build.amphora.sdk.engine

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import android.os.StatFs
import android.system.Os
import android.system.OsConstants
import androidx.annotation.StringRes
import build.amphora.sdk.R
import java.io.File

/** What the SDK knows about the device, for the support check and bug reports. */
public data class DeviceInfo(
    val manufacturer: String,
    val model: String,
    /** SoC model ("SM8750"), when the platform reports it. */
    val soc: String?,
    /** GL_RENDERER, e.g. "Adreno (TM) 830". */
    val gpu: String?,
    /** Adreno model number parsed from [gpu]. */
    val adreno: Int?,
    val android: String,
    val sdk: Int,
    val kernel: String,
    val pageSize: Long,
    val totalRam: Long,
    val storageFree: Long,
    val storageTotal: Long,
    val abis: List<String>,
) {
    /**
     * Device support verdict:
     * - Verified Adreno 7xx/8xx (730/735/740/750/830) → [Support.Supported] (Turnip).
     * - Unverified Adreno 7xx/8xx → [Support.Untested] (Turnip).
     * - Other arm64-v8a GPUs (Mali, PowerVR, Xclipse, Adreno <700) → [Support.Untested]
     *   (automatically routed to the Vulkan compatibility wrapper).
     * - Non-arm64-v8a → [Support.Unsupported].
     */
    val support: Support
        get() =
            when {
                "arm64-v8a" !in abis ->
                    Support.Unsupported(
                        reason = "Requires 64-bit ARM (arm64-v8a)",
                        reasonRes = R.string.amphora_device_need_arm64,
                    )
                adreno in VERIFIED_ADRENO -> Support.Supported
                adreno != null && adreno in 700..899 ->
                    Support.Untested(
                        reason = "Adreno $adreno is supported in principle, but not yet device-verified",
                        reasonRes = R.string.amphora_device_adreno_7xx_untested,
                    )
                adreno == null ->
                    Support.Untested(
                        reason =
                        if (gpu != null) {
                            "Non-Adreno GPU ($gpu) uses the Vulkan compatibility wrapper; performance and compatibility may vary"
                        } else {
                            "Non-Adreno GPU uses the Vulkan compatibility wrapper; performance and compatibility may vary"
                        },
                        reasonRes = R.string.amphora_device_wrapper_compat,
                    )
                else ->
                    Support.Untested(
                        reason =
                        "Adreno $adreno uses the Vulkan compatibility wrapper; " +
                            "performance and compatibility may vary",
                        reasonRes = R.string.amphora_device_wrapper_compat,
                    )
            }

    private companion object {
        val VERIFIED_ADRENO = setOf(730, 735, 740, 750, 830)
    }
}

/**
 * The D4 device verdict for [DeviceInfo.support]. `reason` fields are canonical
 * English for logs and tests; host UIs should display `reason(context)` (or
 * `reasonRes`), which is localized.
 */
public sealed interface Support {
    /** Device-verified Adreno 7xx/8xx (730/735/740/750/830) running Turnip. */
    public data object Supported : Support

    /**
     * An unverified Adreno 7xx/8xx on Turnip, or a non-Adreno / older Adreno GPU
     * routed through the Vulkan compatibility wrapper.
     */
    public data class Untested(
        /** Canonical English explanation, for logs and tests; UIs use [reasonRes]. */
        val reason: String,
        /** The localized form of [reason]. */
        @get:StringRes val reasonRes: Int = R.string.amphora_device_adreno_7xx_untested,
    ) : Support {
        /** The localized explanation, for display to the user. */
        public fun reason(context: Context): String = context.getString(reasonRes)
    }

    /** The device cannot run the runtime. */
    public data class Unsupported(
        /** Canonical English explanation, for logs and tests; UIs use [reasonRes] with [reasonArgs]. */
        val reason: String,
        /** The localized form of [reason], formatted with [reasonArgs]. */
        @get:StringRes val reasonRes: Int,
        val reasonArgs: List<Any> = emptyList(),
    ) : Support {
        /** The localized explanation, for display to the user. */
        @SuppressLint("StringFormatInvalid")
        public fun reason(context: Context): String = if (reasonArgs.isEmpty()) {
            context.getString(reasonRes)
        } else {
            context.getString(reasonRes, *reasonArgs.toTypedArray())
        }
    }
}

/** Collects [DeviceInfo]. Creates a throwaway EGL context; call off the main thread. */
internal object DeviceProbe {
    fun probe(context: Context, storage: File): DeviceInfo {
        val gpu = runCatching { glRenderer() }.getOrNull()
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memory)
        val stat = StatFs(storage.path)
        return DeviceInfo(
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            soc = Build.SOC_MODEL.takeIf { it != Build.UNKNOWN },
            gpu = gpu,
            adreno = gpu?.let(::parseAdreno),
            android = Build.VERSION.RELEASE,
            sdk = Build.VERSION.SDK_INT,
            kernel = System.getProperty("os.version").orEmpty(),
            pageSize = Os.sysconf(OsConstants._SC_PAGESIZE),
            totalRam = memory.totalMem,
            storageFree = stat.availableBytes,
            storageTotal = stat.totalBytes,
            abis = Build.SUPPORTED_ABIS.toList(),
        )
    }

    /** Probes GL_RENDERER and parsed Adreno model without touching ActivityManager/StatFs. */
    internal fun probeGpu(): Pair<String?, Int?> {
        val gpu = runCatching { glRenderer() }.getOrNull()
        return gpu to gpu?.let(::parseAdreno)
    }

    /** "Adreno (TM) 830" → 830. */
    fun parseAdreno(renderer: String): Int? = Regex("""Adreno\D*(\d{3})""").find(renderer)?.groupValues?.get(1)?.toInt()

    private fun glRenderer(): String? {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return null
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null
        try {
            val attribs =
                intArrayOf(
                    EGL14.EGL_RENDERABLE_TYPE,
                    EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE,
                    EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_NONE,
                )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) || count[0] == 0) return null
            val config = configs[0]
            val ctx = EGL14.eglCreateContext(
                display,
                config,
                EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
                0,
            )
            val surface = EGL14.eglCreatePbufferSurface(
                display,
                config,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
                0,
            )
            try {
                if (!EGL14.eglMakeCurrent(display, surface, surface, ctx)) return null
                return GLES20.glGetString(GLES20.GL_RENDERER)
            } finally {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(display, surface)
                EGL14.eglDestroyContext(display, ctx)
            }
        } finally {
            EGL14.eglTerminate(display)
        }
    }
}
