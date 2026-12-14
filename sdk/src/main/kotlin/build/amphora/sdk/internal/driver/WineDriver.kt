package build.amphora.sdk.internal.driver

import android.annotation.SuppressLint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.annotation.MainThread
import java.io.File

/**
 * The JNI surface of Wine's Android driver (`wineandroid.so`).
 *
 * The library binds itself to this class by name: `JNI_OnLoad` registers the
 * `wine_*` natives on `build/amphora/sdk/internal/driver/WineDriver`, and
 * [wine_init] keeps a reference to the object and calls its callbacks by name
 * and signature. Renaming anything here breaks the driver at runtime; R8 is
 * told to keep exactly those members (consumer-rules.pro). Kotlin `internal`
 * members get mangled names, so natives and callbacks are public members of
 * this internal object, and the Kotlin-only entry points are `internal`: every
 * public non-native method is a callback with a keep rule.
 *
 * Per process, the driver can start once: it binds the abstract socket
 * `\Device\WineAndroid` and aborts if that fails, and it `_exit`s the process
 * when the Wine desktop disconnects. Hence one `:wine` process per session.
 *
 * Callbacks arrive on the main thread (the driver's fd is on the main
 * looper) and are posted, not run inline, so that the window tree is never
 * re-entered from inside a native call.
 */
@Suppress("ktlint:standard:function-naming", "FunctionName")
internal object WineDriver {
    /** Receives the driver's callbacks, on the main thread. */
    interface Listener {
        fun onCreateDesktopView()

        fun onCreateWindow(hwnd: Int, isDesktop: Boolean, opengl: Boolean, parent: Int)

        fun onDestroyWindow(hwnd: Int)

        fun onWindowPosChanged(
            hwnd: Int,
            flags: Int,
            insertAfter: Int,
            owner: Int,
            style: Int,
            window: Rect,
            client: Rect,
            visible: Rect,
        )

        fun onSetParent(hwnd: Int, parent: Int)

        fun onSetCursor(id: Int, width: Int, height: Int, hotspotX: Int, hotspotY: Int, bits: IntArray?)

        /** Wine moved/warped the Windows cursor programmatically (e.g. `SetCursorPos`). */
        fun onSetCursorPos(x: Int, y: Int) = Unit

        fun onSetPointerCapture(capture: Boolean) = Unit

        fun onGamepadRumble(id: Int, lowFreq: Int, highFreq: Int, durationMs: Int) = Unit

        /** First 3D swapchain frame committed to SurfaceFlinger by the native presenter. */
        fun onFramePresented() = Unit

        /** Wine copied plain text to its clipboard; host should mirror it to Android's clipboard. */
        fun onSetClipboardText(text: String) = Unit
    }

    private val main = Handler(Looper.getMainLooper())

    /** Unix libraries, in dependency order. */
    private val libraries = listOf("ntdll.so", "win32u.so", "wineandroid.so")

    @Volatile private var loaded: Boolean = false

    private var started: Boolean = false

    @Volatile private var listener: Listener? = null

    @Volatile private var nativePresentsProbe: Boolean? = null

    @Volatile private var pointerEventsProbe: Boolean? = null

    @Volatile private var clipboardProbe: Boolean? = null

    @Volatile private var vramStatsProbe: Boolean? = null

    @Volatile private var renderApiProbe: Boolean? = null

    @Volatile private var vkeyEventsProbe: Boolean? = null

    private val emptyTimestamps = LongArray(0)

    /** Current and peak Vulkan GPU memory allocated across active Wine processes, in MiB. */
    internal data class VramStatsMiB(val currentMiB: Long, val peakMiB: Long)

    /**
     * Loads the driver's Unix libraries from [unixLibDir]. Blocking; call off
     * the main thread. They come from the installed runtime, not the APK: the
     * installer checked the archive's SHA-256 against the recipe and every
     * file against its manifest.
     */
    @SuppressLint("UnsafeDynamicallyLoadedCode")
    @Synchronized
    internal fun load(unixLibDir: File) {
        if (loaded) return
        for (lib in libraries) System.load(File(unixLibDir, lib).path)
        loaded = true
    }

    /** Starts the driver's IPC on the main looper. Once per process. */
    @MainThread
    internal fun start(listener: Listener) {
        check(loaded) { "driver not loaded" }
        check(!started) { "driver already started in this process" }
        this.listener = listener
        wine_init()
        started = true
    }

    // Natives, registered by wineandroid.so's JNI_OnLoad.

    private external fun wine_init()

    external fun wine_desktop_changed(width: Int, height: Int)

    external fun wine_config_changed(dpi: Int)

    external fun wine_surface_changed(hwnd: Int, surface: Surface?, opengl: Boolean)

    external fun wine_motion_event(hwnd: Int, action: Int, x: Int, y: Int, state: Int, vscroll: Int): Boolean

    external fun wine_relative_motion_event(hwnd: Int, action: Int, dx: Int, dy: Int, state: Int, vscroll: Int): Boolean

    external fun wine_keyboard_event(hwnd: Int, action: Int, keycode: Int, state: Int): Boolean

    @Suppress("LongParameterList")
    external fun wine_gamepad_connect(
        id: Int,
        vid: Int,
        pid: Int,
        version: Int,
        busType: Int,
        flags: Int,
        name: String,
    ): Boolean

    external fun wine_gamepad_disconnect(id: Int)

    @Suppress("LongParameterList")
    external fun wine_gamepad_update(
        id: Int,
        buttons: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
        lt: Int,
        rt: Int,
        hatX: Int,
        hatY: Int,
    )

    private external fun wine_drain_presents(outTimestampsNs: LongArray): Int

    private external fun wine_pointer_event(hwnd: Int, type: Int, arg1: Int, arg2: Int): Boolean

    private external fun wine_clipboard_changed(text: String?)

    private external fun wine_get_vram_stats(outBytes: LongArray): Boolean

    private external fun wine_get_render_api(outApiLayerVersion: IntArray): Boolean

    private external fun wine_vkey_event(hwnd: Int, vkey: Int, down: Boolean): Boolean

    /** True when the loaded `wineandroid.so` exposes bidirectional clipboard syncing. */
    internal fun supportsClipboard(): Boolean {
        if (!loaded) return false
        clipboardProbe?.let { return it }
        val ok =
            try {
                wine_clipboard_changed(null)
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        clipboardProbe = ok
        return ok
    }

    /** Notifies `wineandroid.so` that Android's system clipboard text changed. */
    internal fun clipboardChanged(text: String?) {
        if (!supportsClipboard()) return
        try {
            wine_clipboard_changed(text)
        } catch (_: UnsatisfiedLinkError) {
            clipboardProbe = false
        }
    }

    /** True when the loaded `wineandroid.so` exposes stateless `wine_pointer_event`. */
    internal fun supportsPointerEvents(): Boolean {
        if (!loaded) return false
        pointerEventsProbe?.let { return it }
        val ok =
            try {
                wine_pointer_event(0, 0, 0, 0)
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        pointerEventsProbe = ok
        return ok
    }

    /** Sends a stateless pointer primitive to `wineandroid.so`. */
    internal fun pointerEvent(hwnd: Int, type: Int, arg1: Int, arg2: Int): Boolean {
        if (!supportsPointerEvents()) return false
        return try {
            wine_pointer_event(hwnd, type, arg1, arg2)
        } catch (_: UnsatisfiedLinkError) {
            pointerEventsProbe = false
            false
        }
    }

    /** True when the loaded `wineandroid.so` exposes native 3D present timestamps and first-frame wakeup. */
    internal fun supportsNativePresents(): Boolean {
        if (!loaded) return false
        nativePresentsProbe?.let { return it }
        val ok =
            try {
                wine_drain_presents(emptyTimestamps)
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        nativePresentsProbe = ok
        return ok
    }

    /** Drains queued 3D present timestamps (CLOCK_MONOTONIC ns) into [outTimestampsNs]; returns count written. */
    internal fun drainPresents(outTimestampsNs: LongArray): Int {
        if (!supportsNativePresents()) return 0
        return try {
            wine_drain_presents(outTimestampsNs)
        } catch (_: UnsatisfiedLinkError) {
            nativePresentsProbe = false
            0
        }
    }

    /**
     * Reads current and session-peak Vulkan GPU memory allocations (MiB) reported by
     * `wineandroid.drv`'s `vkAllocateMemory`/`vkFreeMemory` tracker, or null when unsupported
     * or no Vulkan memory has been allocated yet.
     */
    internal fun vramStatsMiB(): VramStatsMiB? {
        if (!loaded || vramStatsProbe == false) return null
        val buf = LongArray(2)
        val active =
            try {
                val ok = wine_get_vram_stats(buf)
                vramStatsProbe = true
                ok
            } catch (_: UnsatisfiedLinkError) {
                vramStatsProbe = false
                return null
            }
        if (!active && buf[0] <= 0L && buf[1] <= 0L) return null
        return VramStatsMiB(
            currentMiB = buf[0].coerceAtLeast(0L) / (1024L * 1024L),
            peakMiB = buf[1].coerceAtLeast(0L) / (1024L * 1024L),
        )
    }

    /**
     * What drew the frame presented last (API and translation layer, see [RenderInfo]), or null
     * when nothing has presented yet or the loaded `wineandroid.so` predates the query.
     */
    internal fun renderInfo(): RenderInfo? {
        if (!loaded || renderApiProbe == false) return null
        val buf = IntArray(3)
        val known =
            try {
                wine_get_render_api(buf).also { renderApiProbe = true }
            } catch (_: UnsatisfiedLinkError) {
                renderApiProbe = false
                return null
            }
        return if (known) RenderInfo.of(buf[0], buf[1], buf[2]) else null
    }

    /** True when the loaded `wineandroid.so` exposes direct Windows `VK_*` key injection. */
    internal fun supportsVKeyEvents(): Boolean {
        if (!loaded) return false
        vkeyEventsProbe?.let { return it }
        val ok =
            try {
                wine_vkey_event(0, 0, false)
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        vkeyEventsProbe = ok
        return ok
    }

    /** Sends a direct Windows `VK_*` key down/up without perturbing physical lock-key states. */
    internal fun vkeyEvent(hwnd: Int, vkey: Int, down: Boolean): Boolean {
        if (!supportsVKeyEvents()) return false
        return try {
            wine_vkey_event(hwnd, vkey, down)
        } catch (_: UnsatisfiedLinkError) {
            vkeyEventsProbe = false
            false
        }
    }

    // Callbacks, looked up by name and signature by wine_init.

    fun createDesktopView() {
        post { it.onCreateDesktopView() }
    }

    fun createWindow(hwnd: Int, isDesktop: Boolean, opengl: Boolean, parent: Int) {
        post { it.onCreateWindow(hwnd, isDesktop, opengl, parent) }
    }

    fun destroyWindow(hwnd: Int) {
        post { it.onDestroyWindow(hwnd) }
    }

    fun setParent(hwnd: Int, parent: Int) {
        post { it.onSetParent(hwnd, parent) }
    }

    fun setCursor(id: Int, width: Int, height: Int, hotspotX: Int, hotspotY: Int, bits: IntArray?) {
        post { it.onSetCursor(id, width, height, hotspotX, hotspotY, bits) }
    }

    fun setCursorPos(x: Int, y: Int) {
        post { it.onSetCursorPos(x, y) }
    }

    fun setPointerCapture(capture: Boolean) {
        post { it.onSetPointerCapture(capture) }
    }

    fun gamepadRumble(id: Int, lowFreq: Int, highFreq: Int, durationMs: Int) {
        post { it.onGamepadRumble(id, lowFreq, highFreq, durationMs) }
    }

    fun framePresented() {
        post { it.onFramePresented() }
    }

    fun setClipboardText(text: String) {
        post { it.onSetClipboardText(text) }
    }

    @Suppress("LongParameterList")
    fun windowPosChanged(
        hwnd: Int,
        flags: Int,
        insertAfter: Int,
        owner: Int,
        style: Int,
        windowLeft: Int,
        windowTop: Int,
        windowRight: Int,
        windowBottom: Int,
        clientLeft: Int,
        clientTop: Int,
        clientRight: Int,
        clientBottom: Int,
        visibleLeft: Int,
        visibleTop: Int,
        visibleRight: Int,
        visibleBottom: Int,
    ) {
        val window = Rect(windowLeft, windowTop, windowRight, windowBottom)
        val client = Rect(clientLeft, clientTop, clientRight, clientBottom)
        val visible = Rect(visibleLeft, visibleTop, visibleRight, visibleBottom)
        post { it.onWindowPosChanged(hwnd, flags, insertAfter, owner, style, window, client, visible) }
    }

    private inline fun post(crossinline call: (Listener) -> Unit) {
        main.post { listener?.let(call) }
    }
}
