package build.amphora.sdk.internal.window

/** Cancellable delayed callback handle for pure-JVM testable input timers. */
internal fun interface DelayedTask {
    fun cancel()
}

/** Schedules delayed input work (backed by Android main Handler at runtime, fake clock in JVM tests). */
internal fun interface PointerScheduler {
    fun schedule(delayMs: Long, task: Runnable): DelayedTask
}

/** Semantic pointer output shared by [TrackpadPointer] and [DirectTouchPointer]. */
internal interface PointerEmitter {
    fun moveAbs(x: Int, y: Int)

    fun buttonDown(button: Int)

    fun buttonUp(button: Int, minRemainingHoldMs: Long = 0L)

    fun tap(button: Int)

    fun scroll(vdelta: Int, hdelta: Int = 0)

    fun onThreeFingerTap() = Unit
}

/**
 * Single source of truth for Wine mouse button state across direct touch, trackpad,
 * and physical mice.
 *
 * Guarantees:
 * - Synthetic tap clicks hold the button down for [tapHoldMs] (~50 ms) before releasing so
 *   frame-polled games (`GetAsyncKeyState`, DirectInput `GetDeviceState`) never drop clicks.
 * - Any subsequent move, button transition, or scroll calls [flushPendingRelease] first so
 *   delayed releases never reorder past newer input or turn a quick tap into an accidental drag.
 * - Hardware button mask sync is idempotent (no duplicate press/release when Android delivers
 *   a button through both `onGenericMotionEvent` and `onTouchEvent`).
 * - [releaseAll] cleanly clears every held button on focus loss, mode switch, or capture change.
 */
internal class PointerDispatcher(
    private val port: DriverPort,
    private val scheduler: PointerScheduler,
    private val tapHoldMs: Long = DEFAULT_TAP_HOLD_MS,
) {
    private var heldMask: Int = 0
    private var pendingReleaseButton: Int = 0
    private var pendingReleaseHwnd: Int = 0
    private var pendingReleaseTask: DelayedTask? = null

    val hasHeldButtons: Boolean get() = heldMask != 0

    fun isButtonHeld(button: Int): Boolean = (heldMask and bitOf(button)) != 0

    /** Synchronously completes any scheduled synthetic tap release before newer input runs. */
    fun flushPendingRelease() {
        val button = pendingReleaseButton
        if (button == 0) return
        val hwnd = pendingReleaseHwnd
        pendingReleaseTask?.cancel()
        pendingReleaseTask = null
        pendingReleaseButton = 0
        pendingReleaseHwnd = 0
        emitButtonUp(hwnd, button)
    }

    fun moveAbs(hwnd: Int, x: Int, y: Int): Boolean {
        flushPendingRelease()
        return port.pointerMoveAbs(hwnd, x, y)
    }

    fun moveRel(hwnd: Int, dx: Int, dy: Int): Boolean {
        flushPendingRelease()
        return port.pointerMoveRel(hwnd, dx, dy)
    }

    fun buttonDown(hwnd: Int, button: Int): Boolean {
        flushPendingRelease()
        val bit = bitOf(button)
        if (bit == 0) return false
        if ((heldMask and bit) != 0) return true
        heldMask = heldMask or bit
        return port.pointerButton(hwnd, button, down = true)
    }

    fun buttonUp(hwnd: Int, button: Int, minRemainingHoldMs: Long = 0L): Boolean {
        val bit = bitOf(button)
        if (bit == 0) return false
        if ((heldMask and bit) == 0) return true
        if (minRemainingHoldMs > 0L) {
            scheduleRelease(hwnd, button, minRemainingHoldMs)
            return true
        }
        if (pendingReleaseButton == button) {
            pendingReleaseTask?.cancel()
            pendingReleaseTask = null
            pendingReleaseButton = 0
            pendingReleaseHwnd = 0
        }
        return emitButtonUp(hwnd, button)
    }

    fun tap(hwnd: Int, button: Int, holdMs: Long = tapHoldMs): Boolean {
        flushPendingRelease()
        val ok = buttonDown(hwnd, button)
        if (!ok) return false
        if (holdMs <= 0L) {
            return emitButtonUp(hwnd, button)
        }
        scheduleRelease(hwnd, button, holdMs)
        return true
    }

    fun wheel(hwnd: Int, vdelta: Int, hdelta: Int = 0): Boolean {
        if (vdelta == 0 && hdelta == 0) return true
        flushPendingRelease()
        return port.pointerWheel(hwnd, vdelta, hdelta)
    }

    /**
     * Synchronizes Wine's pressed buttons against Android's `MotionEvent.buttonState` bitmask
     * (`BUTTON_PRIMARY=1`, `SECONDARY=2`, `TERTIARY=4`, `BACK=8`, `FORWARD=16`).
     */
    fun syncHardwareButtons(hwnd: Int, androidButtonState: Int) {
        flushPendingRelease()
        syncOne(hwnd, PointerProtocol.BUTTON_PRIMARY, (androidButtonState and ANDROID_BUTTON_PRIMARY) != 0)
        syncOne(hwnd, PointerProtocol.BUTTON_SECONDARY, (androidButtonState and ANDROID_BUTTON_SECONDARY) != 0)
        syncOne(hwnd, PointerProtocol.BUTTON_TERTIARY, (androidButtonState and ANDROID_BUTTON_TERTIARY) != 0)
        syncOne(hwnd, PointerProtocol.BUTTON_BACK, (androidButtonState and ANDROID_BUTTON_BACK) != 0)
        syncOne(hwnd, PointerProtocol.BUTTON_FORWARD, (androidButtonState and ANDROID_BUTTON_FORWARD) != 0)
    }

    /** Releases every held button and cancels any pending synthetic tap timer. */
    fun releaseAll(hwnd: Int) {
        pendingReleaseTask?.cancel()
        pendingReleaseTask = null
        pendingReleaseButton = 0
        pendingReleaseHwnd = 0
        for (button in PointerProtocol.BUTTON_PRIMARY..PointerProtocol.BUTTON_FORWARD) {
            emitButtonUp(hwnd, button)
        }
    }

    private fun syncOne(hwnd: Int, button: Int, pressed: Boolean) {
        val held = isButtonHeld(button)
        if (pressed && !held) {
            heldMask = heldMask or bitOf(button)
            port.pointerButton(hwnd, button, down = true)
        } else if (!pressed && held) {
            emitButtonUp(hwnd, button)
        }
    }

    private fun scheduleRelease(hwnd: Int, button: Int, delayMs: Long) {
        if (pendingReleaseButton != 0 && pendingReleaseButton != button) {
            flushPendingRelease()
        } else {
            pendingReleaseTask?.cancel()
        }
        pendingReleaseButton = button
        pendingReleaseHwnd = hwnd
        pendingReleaseTask =
            scheduler.schedule(delayMs) {
                if (pendingReleaseButton == button) {
                    pendingReleaseTask = null
                    pendingReleaseButton = 0
                    pendingReleaseHwnd = 0
                    emitButtonUp(hwnd, button)
                }
            }
    }

    private fun emitButtonUp(hwnd: Int, button: Int): Boolean {
        val bit = bitOf(button)
        if ((heldMask and bit) == 0) return true
        heldMask = heldMask and bit.inv()
        return port.pointerButton(hwnd, button, down = false)
    }

    private fun bitOf(button: Int): Int =
        if (button in PointerProtocol.BUTTON_PRIMARY..PointerProtocol.BUTTON_FORWARD) 1 shl button else 0

    companion object {
        const val DEFAULT_TAP_HOLD_MS: Long = 50L

        // Android MotionEvent.BUTTON_* bit values mirrored for pure-JVM testing.
        const val ANDROID_BUTTON_PRIMARY: Int = 1 shl 0
        const val ANDROID_BUTTON_SECONDARY: Int = 1 shl 1
        const val ANDROID_BUTTON_TERTIARY: Int = 1 shl 2
        const val ANDROID_BUTTON_BACK: Int = 1 shl 3
        const val ANDROID_BUTTON_FORWARD: Int = 1 shl 4
    }
}
