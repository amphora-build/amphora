package build.amphora.sdk.internal.window

/** Cancellable delayed callback handle for pure-JVM testable input timers. */
internal fun interface DelayedTask {
    fun cancel()
}

/** Schedules delayed input work (backed by Android main Handler at runtime, fake clock in JVM tests). */
internal fun interface PointerScheduler {
    fun schedule(delayMs: Long, task: Runnable): DelayedTask
}

/** Semantic pointer output shared by [TrackpadPointer], [DirectTouchPointer], and [RtsTouchPointer]. */
internal interface PointerEmitter {
    fun moveAbs(x: Int, y: Int)

    fun moveRel(dx: Int, dy: Int) = Unit

    fun buttonDown(button: Int)

    fun buttonUp(button: Int, minRemainingHoldMs: Long = 0L)

    fun tap(button: Int)

    fun scroll(vdelta: Int, hdelta: Int = 0)

    fun onThreeFingerTap() = Unit
}

/**
 * Single source of truth for Wine mouse button state across direct touch, trackpad, RTS touch,
 * KBM overlay buttons, physical mice, and gamepad-to-KBM mapping.
 *
 * Guarantees:
 * - **Multi-source button union**: each input source (`touch`, `hardware`, `kbm`, `gamepad`)
 *   owns its own button bitmask; a physical mouse hover (`syncHardwareButtons`) never releases
 *   a button held by the KBM overlay or gamepad.
 * - Synthetic tap clicks hold the button down for [tapHoldMs] (~50 ms) before releasing so
 *   frame-polled games (`GetAsyncKeyState`, DirectInput `GetDeviceState`) never drop clicks.
 * - Any subsequent move, button transition, or scroll calls [flushPendingRelease] first so
 *   delayed releases never reorder past newer input or turn a quick tap into an accidental drag.
 * - [releaseAll] cleanly clears every source and held button on focus loss, mode switch, or capture change.
 */
internal class PointerDispatcher(
    private val port: DriverPort,
    private val scheduler: PointerScheduler,
    private val tapHoldMs: Long = DEFAULT_TAP_HOLD_MS,
    private val onButtonReleased: (hwnd: Int, button: Int) -> Unit = { _, _ -> },
) {
    private val sourceMasks = HashMap<String, Int>()
    private var heldMask: Int = 0
    private var pendingReleaseButton: Int = 0
    private var pendingReleaseHwnd: Int = 0
    private var pendingReleaseSource: String = SOURCE_TOUCH
    private var pendingReleaseTask: DelayedTask? = null

    val hasHeldButtons: Boolean get() = heldMask != 0

    fun isButtonHeld(button: Int): Boolean = (heldMask and bitOf(button)) != 0

    /** True when [button] is currently held by any source other than [excludedSource]. */
    fun isButtonHeldByOtherSource(button: Int, excludedSource: String): Boolean {
        val bit = bitOf(button)
        if (bit == 0) return false
        return sourceMasks.any { (src, mask) -> src != excludedSource && (mask and bit) != 0 }
    }

    /** True when an external overlay/gamepad is holding MMB or RMB for camera orbit/panning. */
    fun hasExternalCameraHold(): Boolean = isButtonHeldByOtherSource(PointerProtocol.BUTTON_TERTIARY, SOURCE_TOUCH) ||
        isButtonHeldByOtherSource(PointerProtocol.BUTTON_SECONDARY, SOURCE_TOUCH)

    /** Synchronously completes any scheduled synthetic tap release before newer input runs. */
    fun flushPendingRelease() {
        val button = pendingReleaseButton
        if (button == 0) return
        val hwnd = pendingReleaseHwnd
        val source = pendingReleaseSource
        pendingReleaseTask?.cancel()
        pendingReleaseTask = null
        pendingReleaseButton = 0
        pendingReleaseHwnd = 0
        pendingReleaseSource = SOURCE_TOUCH
        releaseSourceBit(hwnd, button, source)
    }

    fun moveAbs(hwnd: Int, x: Int, y: Int): Boolean {
        flushPendingRelease()
        return port.pointerMoveAbs(hwnd, x, y)
    }

    fun moveRel(hwnd: Int, dx: Int, dy: Int): Boolean {
        flushPendingRelease()
        return port.pointerMoveRel(hwnd, dx, dy)
    }

    fun buttonDown(hwnd: Int, button: Int, source: String = SOURCE_TOUCH): Boolean {
        flushPendingRelease()
        val bit = bitOf(button)
        if (bit == 0) return false
        val prevSourceMask = sourceMasks[source] ?: 0
        if ((prevSourceMask and bit) != 0) return true
        sourceMasks[source] = prevSourceMask or bit
        if ((heldMask and bit) != 0) return true
        heldMask = heldMask or bit
        return port.pointerButton(hwnd, button, down = true)
    }

    fun buttonUp(hwnd: Int, button: Int, minRemainingHoldMs: Long = 0L, source: String = SOURCE_TOUCH): Boolean {
        val bit = bitOf(button)
        if (bit == 0) return false
        val prevSourceMask = sourceMasks[source] ?: 0
        if ((prevSourceMask and bit) == 0) return true
        if (minRemainingHoldMs > 0L) {
            scheduleRelease(hwnd, button, source, minRemainingHoldMs)
            return true
        }
        if (pendingReleaseButton == button && pendingReleaseSource == source) {
            pendingReleaseTask?.cancel()
            pendingReleaseTask = null
            pendingReleaseButton = 0
            pendingReleaseHwnd = 0
            pendingReleaseSource = SOURCE_TOUCH
        }
        return releaseSourceBit(hwnd, button, source)
    }

    fun tap(hwnd: Int, button: Int, holdMs: Long = tapHoldMs, source: String = SOURCE_TOUCH): Boolean {
        flushPendingRelease()
        val ok = buttonDown(hwnd, button, source)
        if (!ok) return false
        if (holdMs <= 0L) {
            return releaseSourceBit(hwnd, button, source)
        }
        scheduleRelease(hwnd, button, source, holdMs)
        return true
    }

    fun wheel(hwnd: Int, vdelta: Int, hdelta: Int = 0): Boolean {
        if (vdelta == 0 && hdelta == 0) return true
        flushPendingRelease()
        return port.pointerWheel(hwnd, vdelta, hdelta)
    }

    /**
     * Synchronizes Wine's hardware-source pressed buttons against Android's `MotionEvent.buttonState`
     * bitmask without disturbing buttons held by virtual KBM overlays or gamepad mapping.
     */
    fun syncHardwareButtons(hwnd: Int, androidButtonState: Int) {
        flushPendingRelease()
        syncHardwareOne(hwnd, PointerProtocol.BUTTON_PRIMARY, (androidButtonState and ANDROID_BUTTON_PRIMARY) != 0)
        syncHardwareOne(hwnd, PointerProtocol.BUTTON_SECONDARY, (androidButtonState and ANDROID_BUTTON_SECONDARY) != 0)
        syncHardwareOne(hwnd, PointerProtocol.BUTTON_TERTIARY, (androidButtonState and ANDROID_BUTTON_TERTIARY) != 0)
        syncHardwareOne(hwnd, PointerProtocol.BUTTON_BACK, (androidButtonState and ANDROID_BUTTON_BACK) != 0)
        syncHardwareOne(hwnd, PointerProtocol.BUTTON_FORWARD, (androidButtonState and ANDROID_BUTTON_FORWARD) != 0)
    }

    /** Releases all buttons currently held by [source]. */
    fun releaseSource(hwnd: Int, source: String) {
        if (pendingReleaseSource == source && pendingReleaseButton != 0) {
            pendingReleaseTask?.cancel()
            pendingReleaseTask = null
            pendingReleaseButton = 0
            pendingReleaseHwnd = 0
            pendingReleaseSource = SOURCE_TOUCH
        }
        val mask = sourceMasks.remove(source) ?: return
        if (mask == 0) return
        val union = computeUnionMask()
        for (button in PointerProtocol.BUTTON_PRIMARY..PointerProtocol.BUTTON_FORWARD) {
            val bit = bitOf(button)
            if ((mask and bit) != 0 && (union and bit) == 0 && (heldMask and bit) != 0) {
                heldMask = heldMask and bit.inv()
                port.pointerButton(hwnd, button, down = false)
                onButtonReleased(hwnd, button)
            }
        }
    }

    /** Releases every held button across all sources and cancels any pending synthetic tap timer. */
    fun releaseAll(hwnd: Int) {
        pendingReleaseTask?.cancel()
        pendingReleaseTask = null
        pendingReleaseButton = 0
        pendingReleaseHwnd = 0
        pendingReleaseSource = SOURCE_TOUCH
        sourceMasks.clear()
        for (button in PointerProtocol.BUTTON_PRIMARY..PointerProtocol.BUTTON_FORWARD) {
            val bit = bitOf(button)
            if ((heldMask and bit) != 0) {
                heldMask = heldMask and bit.inv()
                port.pointerButton(hwnd, button, down = false)
            }
        }
    }

    private fun syncHardwareOne(hwnd: Int, button: Int, pressed: Boolean) {
        if (pressed) {
            buttonDown(hwnd, button, SOURCE_HARDWARE)
        } else {
            val mask = sourceMasks[SOURCE_HARDWARE] ?: 0
            if ((mask and bitOf(button)) != 0) {
                releaseSourceBit(hwnd, button, SOURCE_HARDWARE)
            }
        }
    }

    private fun scheduleRelease(hwnd: Int, button: Int, source: String, delayMs: Long) {
        if (pendingReleaseButton != 0 && (pendingReleaseButton != button || pendingReleaseSource != source)) {
            flushPendingRelease()
        } else {
            pendingReleaseTask?.cancel()
        }
        pendingReleaseButton = button
        pendingReleaseHwnd = hwnd
        pendingReleaseSource = source
        pendingReleaseTask =
            scheduler.schedule(delayMs) {
                if (pendingReleaseButton == button && pendingReleaseSource == source) {
                    pendingReleaseTask = null
                    pendingReleaseButton = 0
                    pendingReleaseHwnd = 0
                    pendingReleaseSource = SOURCE_TOUCH
                    releaseSourceBit(hwnd, button, source)
                }
            }
    }

    private fun releaseSourceBit(hwnd: Int, button: Int, source: String): Boolean {
        val bit = bitOf(button)
        val prev = sourceMasks[source] ?: 0
        val next = prev and bit.inv()
        if (next == 0) sourceMasks.remove(source) else sourceMasks[source] = next
        if ((computeUnionMask() and bit) != 0) return true
        if ((heldMask and bit) == 0) return true
        heldMask = heldMask and bit.inv()
        val ok = port.pointerButton(hwnd, button, down = false)
        onButtonReleased(hwnd, button)
        return ok
    }

    private fun computeUnionMask(): Int {
        var union = 0
        for (mask in sourceMasks.values) union = union or mask
        return union
    }

    private fun bitOf(button: Int): Int =
        if (button in PointerProtocol.BUTTON_PRIMARY..PointerProtocol.BUTTON_FORWARD) 1 shl button else 0

    companion object {
        const val DEFAULT_TAP_HOLD_MS: Long = 50L
        const val SOURCE_TOUCH: String = "touch"
        const val SOURCE_HARDWARE: String = "hardware"
        const val SOURCE_KBM_OVERLAY: String = "kbm"
        const val SOURCE_GAMEPAD: String = "gamepad"

        // Android MotionEvent.BUTTON_* bit values mirrored for pure-JVM testing.
        const val ANDROID_BUTTON_PRIMARY: Int = 1 shl 0
        const val ANDROID_BUTTON_SECONDARY: Int = 1 shl 1
        const val ANDROID_BUTTON_TERTIARY: Int = 1 shl 2
        const val ANDROID_BUTTON_BACK: Int = 1 shl 3
        const val ANDROID_BUTTON_FORWARD: Int = 1 shl 4
    }
}
