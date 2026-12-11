package build.amphora.sdk.internal.window

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.truncate

/**
 * Pure-JVM multi-touch state machine tailored for PC RTS, factory-builder, and strategy
 * games (Dyson Sphere Program, Factorio, RimWorld, Red Alert, Civilization) on tablets:
 *
 * - **1-finger tap / drag**: direct touch left-click (45 ms dwell avoids false LMB when
 *   landing a second finger; 260 ms / 18 dp double-tap lock; drag emits LMB marquee/belt drag).
 * - **Context-aware 1-finger camera orbit**: when an external KBM button holds MMB/RMB OR
 *   Wine hides the cursor (`cursorHidden`), 1-finger drag emits sub-pixel-accumulated
 *   `REL_MOVE` instead of `BUTTON_PRIMARY`.
 * - **2-finger tap**: right-click (`BUTTON_SECONDARY`, 50 ms hold).
 * - **2-finger disambiguation** (120 ms settle window, 1.5x pinch/pan ratio, 100 ms
 *   reclassification guard, 200 ms post-gesture guard):
 *   - **Pinch / spread**: anchors pointer at finger midpoint and emits proportional wheel zoom.
 *   - **2-finger pan**: holds [cameraDragButton] (default `BUTTON_TERTIARY` / MMB) and streams
 *     `REL_MOVE` for infinite 360° 3D camera orbit or 2D map panning without edge clamping.
 * - **3-finger quick tap**: toggle soft keyboard.
 */
internal class RtsTouchPointer(
    desktopWidth: Int,
    desktopHeight: Int,
    private val emitter: PointerEmitter,
    private val scheduler: PointerScheduler,
    private val isExternalCameraActive: () -> Boolean = { false },
    var cameraDragButton: Int = PointerProtocol.BUTTON_TERTIARY,
    private val pinchStepDp: Float = DEFAULT_PINCH_STEP_DP,
    private val panSensitivity: Float = DEFAULT_PAN_SENSITIVITY,
) {
    private enum class TwoFingerMode {
        Undecided,
        PinchZoom,
        CameraPan,
    }

    private var width: Int = desktopWidth.coerceAtLeast(1)
    private var height: Int = desktopHeight.coerceAtLeast(1)

    private val activeIds = IntArray(MAX_POINTERS)
    private val activeXDp = FloatArray(MAX_POINTERS)
    private val activeYDp = FloatArray(MAX_POINTERS)
    private val activeDesktopX = IntArray(MAX_POINTERS)
    private val activeDesktopY = IntArray(MAX_POINTERS)
    private var activeCount = 0

    private var primaryId = INVALID_POINTER_ID
    private var primaryDesktopX = 0
    private var primaryDesktopY = 0
    private var gestureStartMs = 0L
    private var maxPointers = 0
    private var totalTravelDp = 0f

    private var holdingPrimary = false
    private var primaryPressedAtMs = 0L
    private var pendingPressTask: DelayedTask? = null
    private var singleCameraRelMode = false
    private var relRemX = 0f
    private var relRemY = 0f

    private var lastTapUpMs = 0L
    private var lastTapXDp = 0f
    private var lastTapYDp = 0f
    private var lastTapDesktopX = 0
    private var lastTapDesktopY = 0

    private var twoFingerStartMs = 0L
    private var twoFingerStartSpanDp = 0f
    private var twoFingerLastSpanDp = 0f
    private var twoFingerStartMidXDp = 0f
    private var twoFingerStartMidYDp = 0f
    private var twoFingerLastMidXDp = 0f
    private var twoFingerLastMidYDp = 0f
    private var twoFingerMode = TwoFingerMode.Undecided
    private var twoFingerLockedAtMs = 0L
    private var twoFingerHoldingCamera = false
    private var pinchAccumDp = 0f
    private var rightClickFired = false
    private var postGestureGuardUntilMs = 0L
    private var guardSuppressed = false

    private var threeFingerStartMs = 0L
    private var threeFingerTravelDp = 0f
    private var threeFingerFired = false

    val isHoldingPrimary: Boolean get() = holdingPrimary
    val isPanningCamera: Boolean get() = twoFingerHoldingCamera

    fun resize(desktopWidth: Int, desktopHeight: Int) {
        width = desktopWidth.coerceAtLeast(1)
        height = desktopHeight.coerceAtLeast(1)
    }

    fun onDown(sample: DirectTouchSample, timeMs: Long) {
        cancelPendingPress()
        releaseHeldCameraPan()
        if (holdingPrimary) {
            holdingPrimary = false
            emitter.buttonUp(PointerProtocol.BUTTON_PRIMARY)
        }
        activeCount = 1
        storeAt(0, sample)

        primaryId = sample.id
        gestureStartMs = timeMs
        maxPointers = 1
        totalTravelDp = 0f
        relRemX = 0f
        relRemY = 0f
        twoFingerMode = TwoFingerMode.Undecided
        pinchAccumDp = 0f
        rightClickFired = false
        threeFingerFired = false
        threeFingerTravelDp = 0f
        guardSuppressed = timeMs < postGestureGuardUntilMs

        if (guardSuppressed) return

        singleCameraRelMode = isExternalCameraActive()
        if (singleCameraRelMode) {
            return
        }

        val snapToLastTap =
            lastTapUpMs > 0L &&
                (timeMs - lastTapUpMs) in 0L..DOUBLE_TAP_WINDOW_MS &&
                hypot(sample.xDp - lastTapXDp, sample.yDp - lastTapYDp) <= DOUBLE_TAP_LOCK_DP
        primaryDesktopX = clampX(if (snapToLastTap) lastTapDesktopX else sample.desktopX)
        primaryDesktopY = clampY(if (snapToLastTap) lastTapDesktopY else sample.desktopY)

        emitter.moveAbs(primaryDesktopX, primaryDesktopY)
        pendingPressTask =
            scheduler.schedule(PRESS_DELAY_MS) {
                pendingPressTask = null
                if (activeCount == 1 && maxPointers == 1 && !holdingPrimary && !singleCameraRelMode &&
                    !guardSuppressed
                ) {
                    holdingPrimary = true
                    primaryPressedAtMs = timeMs + PRESS_DELAY_MS
                    emitter.buttonDown(PointerProtocol.BUTTON_PRIMARY)
                }
            }
    }

    fun onPointerDown(sample: DirectTouchSample, timeMs: Long) {
        if (indexOfPointer(sample.id) < 0 && activeCount < MAX_POINTERS) {
            storeAt(activeCount, sample)
            activeCount++
        }
        cancelPendingPress()
        if (holdingPrimary) {
            holdingPrimary = false
            emitter.buttonUp(PointerProtocol.BUTTON_PRIMARY)
        }
        singleCameraRelMode = false
        guardSuppressed = false
        maxPointers = max(maxPointers, activeCount)

        if (activeCount == 2) {
            twoFingerStartMs = timeMs
            twoFingerMode = TwoFingerMode.Undecided
            twoFingerLockedAtMs = 0L
            pinchAccumDp = 0f
            relRemX = 0f
            relRemY = 0f
            twoFingerStartSpanDp = currentSpanDp()
            twoFingerLastSpanDp = twoFingerStartSpanDp
            twoFingerStartMidXDp = (activeXDp[0] + activeXDp[1]) * 0.5f
            twoFingerStartMidYDp = (activeYDp[0] + activeYDp[1]) * 0.5f
            twoFingerLastMidXDp = twoFingerStartMidXDp
            twoFingerLastMidYDp = twoFingerStartMidYDp
        } else if (activeCount >= 3) {
            releaseHeldCameraPan()
            twoFingerMode = TwoFingerMode.Undecided
            if (activeCount == 3) {
                threeFingerStartMs = timeMs
                threeFingerTravelDp = 0f
            }
        }
    }

    fun onMove(samples: List<DirectTouchSample>, timeMs: Long) {
        if (activeCount <= 0 || samples.isEmpty()) return

        if (activeCount == 1 && maxPointers == 1) {
            if (guardSuppressed) return
            val sample = samples.firstOrNull { it.id == primaryId } ?: return
            val dxDp = sample.xDp - activeXDp[0]
            val dyDp = sample.yDp - activeYDp[0]
            storeAt(0, sample)
            totalTravelDp += hypot(dxDp, dyDp)

            if (singleCameraRelMode) {
                emitScaledRel(dxDp * panSensitivity, dyDp * panSensitivity)
                return
            }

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

        for (i in 0 until activeCount) {
            val sample = samples.firstOrNull { it.id == activeIds[i] } ?: continue
            if (activeCount == 3) {
                threeFingerTravelDp += hypot(sample.xDp - activeXDp[i], sample.yDp - activeYDp[i])
            }
            storeAt(i, sample)
        }

        if (activeCount == 2 && maxPointers == 2) {
            handleTwoFingerMove(timeMs)
        }
    }

    fun onPointerUp(pointerId: Int, timeMs: Long) {
        val idx = indexOfPointer(pointerId)
        if (idx < 0) return
        val wasTwoFingerGesture = twoFingerMode != TwoFingerMode.Undecided
        if (activeCount == 2 && twoFingerHoldingCamera) {
            releaseHeldCameraPan()
        }
        if (wasTwoFingerGesture) {
            postGestureGuardUntilMs = timeMs + POST_GESTURE_GUARD_MS
        }
        for (i in idx until activeCount - 1) {
            activeIds[i] = activeIds[i + 1]
            activeXDp[i] = activeXDp[i + 1]
            activeYDp[i] = activeYDp[i + 1]
            activeDesktopX[i] = activeDesktopX[i + 1]
            activeDesktopY[i] = activeDesktopY[i + 1]
        }
        activeCount = (activeCount - 1).coerceAtLeast(0)
    }

    fun onUp(pointerId: Int, timeMs: Long) {
        cancelPendingPress()
        releaseHeldCameraPan()
        when {
            guardSuppressed || singleCameraRelMode -> {
                lastTapUpMs = 0L
            }
            holdingPrimary -> {
                holdingPrimary = false
                val elapsed = (timeMs - primaryPressedAtMs).coerceAtLeast(0L)
                val remaining = (MIN_CLICK_HOLD_MS - elapsed).coerceAtLeast(0L)
                emitter.buttonUp(PointerProtocol.BUTTON_PRIMARY, minRemainingHoldMs = remaining)
                if (totalTravelDp <= DRAG_SLOP_DP) recordTap(timeMs) else lastTapUpMs = 0L
            }
            maxPointers == 1 && totalTravelDp <= TAP_SLOP_DP -> {
                emitter.moveAbs(primaryDesktopX, primaryDesktopY)
                emitter.tap(PointerProtocol.BUTTON_PRIMARY)
                recordTap(timeMs)
            }
            maxPointers == 2 &&
                twoFingerMode == TwoFingerMode.Undecided &&
                !rightClickFired &&
                (timeMs - twoFingerStartMs) in 0L..TAP_MAX_DURATION_MS -> {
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
            else -> {
                lastTapUpMs = 0L
            }
        }
        if (twoFingerMode != TwoFingerMode.Undecided) {
            postGestureGuardUntilMs = timeMs + POST_GESTURE_GUARD_MS
        }
        activeCount = 0
        primaryId = INVALID_POINTER_ID
        singleCameraRelMode = false
        twoFingerMode = TwoFingerMode.Undecided
        guardSuppressed = false
    }

    fun onCancel() {
        cancelPendingPress()
        releaseHeldCameraPan()
        if (holdingPrimary) {
            holdingPrimary = false
            emitter.buttonUp(PointerProtocol.BUTTON_PRIMARY)
        }
        activeCount = 0
        primaryId = INVALID_POINTER_ID
        singleCameraRelMode = false
        twoFingerMode = TwoFingerMode.Undecided
        guardSuppressed = false
        relRemX = 0f
        relRemY = 0f
    }

    private fun handleTwoFingerMove(timeMs: Long) {
        val curSpan = currentSpanDp()
        val midX = (activeXDp[0] + activeXDp[1]) * 0.5f
        val midY = (activeYDp[0] + activeYDp[1]) * 0.5f
        val dSpan = curSpan - twoFingerLastSpanDp
        val dMidX = midX - twoFingerLastMidXDp
        val dMidY = midY - twoFingerLastMidYDp
        twoFingerLastSpanDp = curSpan
        twoFingerLastMidXDp = midX
        twoFingerLastMidYDp = midY

        val totalSpanDelta = abs(curSpan - twoFingerStartSpanDp)
        val totalPanDelta = hypot(midX - twoFingerStartMidXDp, midY - twoFingerStartMidYDp)
        val elapsed = (timeMs - twoFingerStartMs).coerceAtLeast(0L)

        if (twoFingerMode == TwoFingerMode.Undecided) {
            val maxMove = max(totalSpanDelta, totalPanDelta)
            if (maxMove <= TWO_FINGER_SLOP_DP) return

            val pinchDominant = totalSpanDelta > totalPanDelta * PINCH_RATIO_THRESHOLD
            val panDominant = totalPanDelta > totalSpanDelta * PINCH_RATIO_THRESHOLD
            if (elapsed < TWO_FINGER_SETTLE_MS && !pinchDominant && !panDominant) {
                return
            }

            if (pinchDominant || (elapsed >= TWO_FINGER_SETTLE_MS && totalSpanDelta >= totalPanDelta * 1.15f)) {
                enterPinchZoom(timeMs, curSpan - twoFingerStartSpanDp)
            } else {
                enterCameraPan(timeMs)
            }
            return
        }

        // Brief reclassification window: if a pinch started slightly asynchronously after pan locked,
        // promote cleanly to pinch-zoom so users never get stuck orbiting when trying to zoom.
        if (
            twoFingerMode == TwoFingerMode.CameraPan &&
            (timeMs - twoFingerLockedAtMs) <= RECLASSIFY_WINDOW_MS &&
            totalSpanDelta > TWO_FINGER_SLOP_DP &&
            totalSpanDelta > totalPanDelta * RECLASSIFY_PINCH_RATIO
        ) {
            releaseHeldCameraPan()
            enterPinchZoom(timeMs, curSpan - twoFingerStartSpanDp)
            return
        }

        when (twoFingerMode) {
            TwoFingerMode.PinchZoom -> emitPinchDelta(dSpan)
            TwoFingerMode.CameraPan -> emitScaledRel(dMidX * panSensitivity, dMidY * panSensitivity)
            TwoFingerMode.Undecided -> Unit
        }
    }

    private fun enterPinchZoom(timeMs: Long, initialSpanDelta: Float) {
        twoFingerMode = TwoFingerMode.PinchZoom
        twoFingerLockedAtMs = timeMs
        pinchAccumDp = 0f
        val midDesktopX = clampX((activeDesktopX[0] + activeDesktopX[1]) / 2)
        val midDesktopY = clampY((activeDesktopY[0] + activeDesktopY[1]) / 2)
        emitter.moveAbs(midDesktopX, midDesktopY)
        emitPinchDelta(initialSpanDelta)
    }

    private fun enterCameraPan(timeMs: Long) {
        twoFingerMode = TwoFingerMode.CameraPan
        twoFingerLockedAtMs = timeMs
        relRemX = 0f
        relRemY = 0f
        if (!twoFingerHoldingCamera) {
            twoFingerHoldingCamera = true
            emitter.buttonDown(cameraDragButton)
        }
    }

    private fun emitPinchDelta(deltaSpanDp: Float) {
        pinchAccumDp += deltaSpanDp
        while (pinchAccumDp >= pinchStepDp) {
            pinchAccumDp -= pinchStepDp
            emitter.scroll(PointerProtocol.WHEEL_DELTA, 0)
        }
        while (pinchAccumDp <= -pinchStepDp) {
            pinchAccumDp += pinchStepDp
            emitter.scroll(-PointerProtocol.WHEEL_DELTA, 0)
        }
    }

    private fun emitScaledRel(dx: Float, dy: Float) {
        // Same-direction remainder accumulation prevents overshoot on direction reversal.
        relRemX = if ((relRemX >= 0f) == (dx >= 0f)) relRemX + dx else dx
        relRemY = if ((relRemY >= 0f) == (dy >= 0f)) relRemY + dy else dy
        val ix = truncate(relRemX).toInt()
        val iy = truncate(relRemY).toInt()
        relRemX -= ix
        relRemY -= iy
        if (ix != 0 || iy != 0) {
            emitter.moveRel(ix, iy)
        }
    }

    private fun releaseHeldCameraPan() {
        if (!twoFingerHoldingCamera) return
        twoFingerHoldingCamera = false
        emitter.buttonUp(cameraDragButton)
    }

    private fun currentSpanDp(): Float =
        if (activeCount >= 2) hypot(activeXDp[1] - activeXDp[0], activeYDp[1] - activeYDp[0]) else 0f

    private fun storeAt(index: Int, sample: DirectTouchSample) {
        activeIds[index] = sample.id
        activeXDp[index] = sample.xDp
        activeYDp[index] = sample.yDp
        activeDesktopX[index] = sample.desktopX
        activeDesktopY[index] = sample.desktopY
    }

    private fun recordTap(timeMs: Long) {
        lastTapUpMs = timeMs
        lastTapXDp = activeXDp[0]
        lastTapYDp = activeYDp[0]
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
        const val DOUBLE_TAP_WINDOW_MS: Long = 260L
        const val THREE_FINGER_TAP_MAX_MS: Long = 300L
        const val TWO_FINGER_SETTLE_MS: Long = 120L
        const val RECLASSIFY_WINDOW_MS: Long = 100L
        const val POST_GESTURE_GUARD_MS: Long = 200L
        const val TAP_SLOP_DP: Float = 14f
        const val DRAG_SLOP_DP: Float = 10f
        const val TWO_FINGER_SLOP_DP: Float = 10f
        const val DOUBLE_TAP_LOCK_DP: Float = 18f
        const val THREE_FINGER_SLOP_DP: Float = 36f
        const val PINCH_RATIO_THRESHOLD: Float = 1.5f
        const val RECLASSIFY_PINCH_RATIO: Float = 1.75f
        const val DEFAULT_PINCH_STEP_DP: Float = 16f
        const val DEFAULT_PAN_SENSITIVITY: Float = 1.6f

        private const val MAX_POINTERS: Int = 10
        private const val INVALID_POINTER_ID: Int = -1
    }
}
