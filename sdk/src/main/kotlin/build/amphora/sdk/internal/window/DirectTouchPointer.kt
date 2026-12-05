package build.amphora.sdk.internal.window

import kotlin.math.hypot
import kotlin.math.max

/** Single touch sample carrying both clamped desktop coordinates and logical dp coordinates. */
internal data class DirectTouchSample(
    val id: Int,
    val desktopX: Int,
    val desktopY: Int,
    val xDp: Float,
    val yDp: Float,
)

/**
 * Pure-JVM direct-touch state machine matching modern game-streaming & X11 hosts:
 *
 * - **Pre-hover before click**: Moving the cursor immediately on finger-down lets hover-sensitive
 *   game UIs highlight before button-down arrives.
 * - **Zero-deadzone click dwell**: A short 45 ms press delay lets a second finger land cleanly
 *   for 2-finger right-click/scroll without firing a stray left-click. Quick taps (< 45 ms) emit
 *   a synthetic tap held for 50 ms; longer presses enforce >= 50 ms minimum hold; holds past 95 ms
 *   release immediately on lift.
 * - **Double-tap stabilization**: A second tap within 260 ms and 18 dp locks to the first tap's
 *   desktop pixel so finger jitter never breaks Windows double-clicks.
 * - **Unified multi-finger gestures**: 2-finger tap = right-click (50 ms hold), 2-finger vertical
 *   drag = mouse wheel scroll, 3-finger quick tap = toggle soft keyboard.
 */
internal class DirectTouchPointer(
    desktopWidth: Int,
    desktopHeight: Int,
    private val emitter: PointerEmitter,
    private val scheduler: PointerScheduler,
    private val scrollStepDp: Float = DEFAULT_SCROLL_STEP_DP,
) {
    private var width: Int = desktopWidth.coerceAtLeast(1)
    private var height: Int = desktopHeight.coerceAtLeast(1)

    private val activeIds = IntArray(MAX_POINTERS)
    private val activeXDp = FloatArray(MAX_POINTERS)
    private val activeYDp = FloatArray(MAX_POINTERS)
    private var activeCount = 0

    private var primaryId = INVALID_POINTER_ID
    private var primaryDesktopX = 0
    private var primaryDesktopY = 0
    private var downXDp = 0f
    private var downYDp = 0f
    private var gestureStartMs = 0L
    private var maxPointers = 0
    private var totalTravelDp = 0f

    private var holdingPrimary = false
    private var primaryPressedAtMs = 0L
    private var pendingPressTask: DelayedTask? = null

    private var lastTapUpMs = 0L
    private var lastTapXDp = 0f
    private var lastTapYDp = 0f
    private var lastTapDesktopX = 0
    private var lastTapDesktopY = 0

    private var twoFingerStartMs = 0L
    private var twoFingerLastMidX = 0f
    private var twoFingerLastMidY = 0f
    private var twoFingerTravelDp = 0f
    private var scrollAccumDp = 0f
    private var scrolled = false
    private var rightClickFired = false

    private var threeFingerStartMs = 0L
    private var threeFingerTravelDp = 0f
    private var threeFingerFired = false

    val isHoldingPrimary: Boolean get() = holdingPrimary

    fun resize(desktopWidth: Int, desktopHeight: Int) {
        width = desktopWidth.coerceAtLeast(1)
        height = desktopHeight.coerceAtLeast(1)
    }

    fun onDown(sample: DirectTouchSample, timeMs: Long) {
        cancelPendingPress()
        if (holdingPrimary) {
            holdingPrimary = false
            emitter.buttonUp(PointerProtocol.BUTTON_PRIMARY)
        }
        activeCount = 1
        activeIds[0] = sample.id
        activeXDp[0] = sample.xDp
        activeYDp[0] = sample.yDp

        primaryId = sample.id
        downXDp = sample.xDp
        downYDp = sample.yDp
        gestureStartMs = timeMs
        maxPointers = 1
        totalTravelDp = 0f
        scrolled = false
        rightClickFired = false
        threeFingerFired = false
        twoFingerTravelDp = 0f
        threeFingerTravelDp = 0f
        scrollAccumDp = 0f

        val snapToLastTap =
            lastTapUpMs > 0L &&
                (timeMs - lastTapUpMs) in 0L..DOUBLE_TAP_WINDOW_MS &&
                hypot(sample.xDp - lastTapXDp, sample.yDp - lastTapYDp) <= DOUBLE_TAP_LOCK_DP
        primaryDesktopX = clampX(if (snapToLastTap) lastTapDesktopX else sample.desktopX)
        primaryDesktopY = clampY(if (snapToLastTap) lastTapDesktopY else sample.desktopY)

        // Pre-hover immediately so hover-sensitive buttons highlight before button-down.
        emitter.moveAbs(primaryDesktopX, primaryDesktopY)

        pendingPressTask =
            scheduler.schedule(PRESS_DELAY_MS) {
                pendingPressTask = null
                if (activeCount == 1 && maxPointers == 1 && !holdingPrimary) {
                    holdingPrimary = true
                    primaryPressedAtMs = timeMs + PRESS_DELAY_MS
                    emitter.buttonDown(PointerProtocol.BUTTON_PRIMARY)
                }
            }
    }

    fun onPointerDown(sample: DirectTouchSample, timeMs: Long) {
        if (indexOfPointer(sample.id) < 0 && activeCount < MAX_POINTERS) {
            activeIds[activeCount] = sample.id
            activeXDp[activeCount] = sample.xDp
            activeYDp[activeCount] = sample.yDp
            activeCount++
        }
        cancelPendingPress()
        if (holdingPrimary) {
            holdingPrimary = false
            emitter.buttonUp(PointerProtocol.BUTTON_PRIMARY)
        }
        maxPointers = max(maxPointers, activeCount)
        if (activeCount == 2) {
            twoFingerStartMs = timeMs
            twoFingerTravelDp = 0f
            scrollAccumDp = 0f
            twoFingerLastMidX = (activeXDp[0] + activeXDp[1]) * 0.5f
            twoFingerLastMidY = (activeYDp[0] + activeYDp[1]) * 0.5f
        } else if (activeCount == 3) {
            threeFingerStartMs = timeMs
            threeFingerTravelDp = 0f
        }
    }

    fun onMove(samples: List<DirectTouchSample>, timeMs: Long) {
        if (activeCount <= 0 || samples.isEmpty()) return

        if (activeCount == 1 && maxPointers == 1) {
            val sample = samples.firstOrNull { it.id == primaryId } ?: return
            val dx = sample.xDp - activeXDp[0]
            val dy = sample.yDp - activeYDp[0]
            activeXDp[0] = sample.xDp
            activeYDp[0] = sample.yDp
            totalTravelDp += hypot(dx, dy)

            val nx = clampX(sample.desktopX)
            val ny = clampY(sample.desktopY)
            if (!holdingPrimary && totalTravelDp > DRAG_SLOP_DP) {
                cancelPendingPress()
                holdingPrimary = true
                primaryPressedAtMs = timeMs
                emitter.buttonDown(PointerProtocol.BUTTON_PRIMARY)
            }
            if (holdingPrimary && (nx != primaryDesktopX || ny != primaryDesktopY)) {
                primaryDesktopX = nx
                primaryDesktopY = ny
                emitter.moveAbs(nx, ny)
            }
            return
        }

        // Update tracked dp positions for multi-finger gestures.
        for (i in 0 until activeCount) {
            val sample = samples.firstOrNull { it.id == activeIds[i] } ?: continue
            val dx = sample.xDp - activeXDp[i]
            val dy = sample.yDp - activeYDp[i]
            if (activeCount == 3) {
                threeFingerTravelDp += hypot(dx, dy)
            }
            activeXDp[i] = sample.xDp
            activeYDp[i] = sample.yDp
        }

        if (activeCount == 2 && maxPointers == 2) {
            val midX = (activeXDp[0] + activeXDp[1]) * 0.5f
            val midY = (activeYDp[0] + activeYDp[1]) * 0.5f
            val dMidX = midX - twoFingerLastMidX
            val dMidY = midY - twoFingerLastMidY
            twoFingerLastMidX = midX
            twoFingerLastMidY = midY
            twoFingerTravelDp += hypot(dMidX, dMidY)
            if (twoFingerTravelDp > SCROLL_SLOP_DP) {
                scrolled = true
                scrollAccumDp += dMidY
                while (scrollAccumDp >= scrollStepDp) {
                    scrollAccumDp -= scrollStepDp
                    emitter.scroll(PointerProtocol.WHEEL_DELTA, 0)
                }
                while (scrollAccumDp <= -scrollStepDp) {
                    scrollAccumDp += scrollStepDp
                    emitter.scroll(-PointerProtocol.WHEEL_DELTA, 0)
                }
            }
        }
    }

    fun onPointerUp(pointerId: Int) {
        val idx = indexOfPointer(pointerId)
        if (idx < 0) return
        for (i in idx until activeCount - 1) {
            activeIds[i] = activeIds[i + 1]
            activeXDp[i] = activeXDp[i + 1]
            activeYDp[i] = activeYDp[i + 1]
        }
        activeCount = (activeCount - 1).coerceAtLeast(0)
    }

    fun onUp(pointerId: Int, timeMs: Long) {
        cancelPendingPress()
        when {
            holdingPrimary -> {
                holdingPrimary = false
                val elapsed = (timeMs - primaryPressedAtMs).coerceAtLeast(0L)
                val remaining = (MIN_CLICK_HOLD_MS - elapsed).coerceAtLeast(0L)
                emitter.buttonUp(PointerProtocol.BUTTON_PRIMARY, minRemainingHoldMs = remaining)
                if (totalTravelDp <= DRAG_SLOP_DP) {
                    recordTap(timeMs)
                } else {
                    lastTapUpMs = 0L
                }
            }
            maxPointers == 1 && totalTravelDp <= TAP_SLOP_DP -> {
                // Quick tap finished before PRESS_DELAY_MS -> emit full synthetic tap with 50 ms hold.
                emitter.moveAbs(primaryDesktopX, primaryDesktopY)
                emitter.tap(PointerProtocol.BUTTON_PRIMARY)
                recordTap(timeMs)
            }
            maxPointers == 2 &&
                !scrolled &&
                !rightClickFired &&
                (timeMs - twoFingerStartMs) in 0L..TAP_MAX_DURATION_MS &&
                twoFingerTravelDp <= TAP_SLOP_DP -> {
                rightClickFired = true
                emitter.tap(PointerProtocol.BUTTON_SECONDARY)
                lastTapUpMs = 0L
            }
            maxPointers == 3 &&
                !threeFingerFired &&
                (timeMs - threeFingerStartMs) in 0L..THREE_FINGER_TAP_MAX_MS &&
                threeFingerTravelDp <= THREE_FINGER_SLOP_DP -> {
                threeFingerFired = true
                emitter.onThreeFingerTap()
                lastTapUpMs = 0L
            }
        }
        activeCount = 0
        primaryId = INVALID_POINTER_ID
    }

    fun onCancel() {
        cancelPendingPress()
        if (holdingPrimary) {
            holdingPrimary = false
            emitter.buttonUp(PointerProtocol.BUTTON_PRIMARY)
        }
        activeCount = 0
        primaryId = INVALID_POINTER_ID
        scrolled = false
        rightClickFired = false
        threeFingerFired = false
    }

    private fun recordTap(timeMs: Long) {
        lastTapUpMs = timeMs
        lastTapXDp = downXDp
        lastTapYDp = downYDp
        lastTapDesktopX = primaryDesktopX
        lastTapDesktopY = primaryDesktopY
    }

    private fun cancelPendingPress() {
        pendingPressTask?.cancel()
        pendingPressTask = null
    }

    private fun indexOfPointer(pointerId: Int): Int {
        for (i in 0 until activeCount) {
            if (activeIds[i] == pointerId) return i
        }
        return -1
    }

    private fun clampX(x: Int): Int = x.coerceIn(0, (width - 1).coerceAtLeast(0))

    private fun clampY(y: Int): Int = y.coerceIn(0, (height - 1).coerceAtLeast(0))

    companion object {
        const val PRESS_DELAY_MS: Long = 45L
        const val MIN_CLICK_HOLD_MS: Long = 50L
        const val TAP_MAX_DURATION_MS: Long = 260L
        const val THREE_FINGER_TAP_MAX_MS: Long = 300L
        const val DOUBLE_TAP_WINDOW_MS: Long = 260L
        const val DOUBLE_TAP_LOCK_DP: Float = 18f
        const val DRAG_SLOP_DP: Float = 10f
        const val SCROLL_SLOP_DP: Float = 12f
        const val TAP_SLOP_DP: Float = 14f
        const val THREE_FINGER_SLOP_DP: Float = 36f
        const val DEFAULT_SCROLL_STEP_DP: Float = 20f

        private const val MAX_POINTERS: Int = 10
        private const val INVALID_POINTER_ID: Int = -1
    }
}
