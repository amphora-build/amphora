package build.amphora.sdk.internal.session

import android.view.Choreographer
import build.amphora.sdk.internal.window.PointerProtocol
import build.amphora.sdk.internal.window.TrackpadCursorState
import build.amphora.sdk.internal.window.WinVKey
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.truncate

/** Output sink for [GamepadToKbmEngine] (decoupled from Android/Wine for pure-JVM testing). */
internal interface GamepadKbmSink {
    fun keyDown(vkey: Int, source: String)

    fun keyUp(vkey: Int, source: String)

    fun comboDown(vkeys: List<Int>, source: String)

    fun comboUp(vkeys: List<Int>, source: String)

    fun tapCombo(vkeys: List<Int>)

    fun cycleModifier(vkey: Int)

    fun pointerMoveAbs(x: Int, y: Int)

    fun pointerMoveRel(dx: Int, dy: Int)

    fun pointerButtonDown(button: Int)

    fun pointerButtonUp(button: Int)

    fun pointerTap(button: Int)

    fun pointerWheel(vdelta: Int)

    fun onCursorChanged(state: TrackpadCursorState)

    fun onRadialChanged(state: RadialMenuUiState?)

    fun releaseAllGamepadInputs()
}

/**
 * Pure-JVM physical controller -> keyboard/mouse translator modeled on Steam Input, AntiMicroX,
 * JoyShockMapper, and PadForge:
 *
 * - **Left stick**: 8-way `WASD` normally; when `LB` is held, switches to the shared 8-sector
 *   radial menu (release `LB` to commit, return stick to center deadzone to cancel).
 * - **Right stick**: radial inner/outer deadzone remapping (`0.12..0.95`) + AntiMicroX
 *   `EnhancedPrecisionCurve` 3-segment piecewise curve + outer-ring linear accel ramp +
 *   same-direction sub-pixel accumulator. Emits `REL_MOVE` when Wine hides the cursor or `RB`
 *   (camera orbit) is held; otherwise moves the synchronized virtual cursor (`ABS_MOVE`).
 * - **Triggers**: `RT` = LMB, `LT` = RMB with low-threshold hysteresis (`0.15 / 0.08`).
 * - **Buttons**: `A/B/X/Y` + `D-pad L/R` from active [KbmPreset] (with per-button release
 *   snapshot so mid-hold preset changes never stick keys); `D-pad U/D` repeating wheel zoom
 *   (90 ms interval); `RB` holds camera orbit button; `R3` taps MMB; `L3` cycles 3-state Shift.
 */
internal class GamepadToKbmEngine(
    desktopWidth: Int,
    desktopHeight: Int,
    private val sink: GamepadKbmSink,
    private val isCursorHidden: () -> Boolean = { false },
    preset: KbmPreset = KbmPresets.RtsBuilder,
    private val baseSpeedPps: Float = DEFAULT_BASE_SPEED_PPS,
) {
    private var width: Int = desktopWidth.coerceAtLeast(1)
    private var height: Int = desktopHeight.coerceAtLeast(1)
    private var activePreset: KbmPreset = preset

    private var cursorXF: Float = width * 0.5f
    private var cursorYF: Float = height * 0.5f
    private var remX: Float = 0f
    private var remY: Float = 0f
    private var outerAccel: Float = 1f

    private var lxNorm: Float = 0f
    private var lyNorm: Float = 0f // +1 = down (screen coords)
    private var rxNorm: Float = 0f
    private var ryNorm: Float = 0f // +1 = down (screen coords)

    private var wasdMask: Int = 0
    private var prevButtons: Int = 0
    private var rtPressed: Boolean = false
    private var ltPressed: Boolean = false
    private var rbHoldingCamera: Boolean = false
    private var rbHeldButton: Int = PointerProtocol.BUTTON_TERTIARY

    private var radialOpen: Boolean = false
    private var radialHovered: Int = -1
    private var radialSlotsSnapshot: List<KbmKeyAction> = emptyList()

    private var wheelDir: Int = 0 // +1 up, -1 down, 0 idle
    private var wheelRepeatAccumMs: Float = 0f

    // Snapshot of vkeys pressed by each holdable face button so preset changes never leave stuck keys.
    private val heldButtonSnapshots = HashMap<Int, List<Int>>()

    val isRadialOpen: Boolean get() = radialOpen

    val cursorState: TrackpadCursorState
        get() = TrackpadCursorState(cursorXF, cursorYF, dragging = rtPressed, lastMovedMs = 0L)

    fun setPreset(preset: KbmPreset) {
        if (activePreset.id == preset.id) return
        activePreset = preset
    }

    fun resize(desktopWidth: Int, desktopHeight: Int) {
        width = desktopWidth.coerceAtLeast(1)
        height = desktopHeight.coerceAtLeast(1)
        cursorXF = cursorXF.coerceIn(0f, maxX)
        cursorYF = cursorYF.coerceIn(0f, maxY)
    }

    fun syncCursorPos(x: Int, y: Int) {
        cursorXF = x.toFloat().coerceIn(0f, maxX)
        cursorYF = y.toFloat().coerceIn(0f, maxY)
    }

    /** Ingests the latest normalized [GamepadState] snapshot from [SessionGamepad]. */
    fun onStateChanged(state: GamepadState) {
        lxNorm = (state.lx / AXIS_NORM).coerceIn(-1f, 1f)
        // GamepadState.ly uses +32767 = UP (XInput convention); convert to +1 = DOWN for screen/radial coords.
        lyNorm = (-state.ly / AXIS_NORM).coerceIn(-1f, 1f)
        rxNorm = (state.rx / AXIS_NORM).coerceIn(-1f, 1f)
        ryNorm = (-state.ry / AXIS_NORM).coerceIn(-1f, 1f)

        val rtVal = (state.rt / AXIS_NORM).coerceIn(0f, 1f)
        val ltVal = (state.lt / AXIS_NORM).coerceIn(0f, 1f)
        updateTrigger(rtVal, isRight = true)
        updateTrigger(ltVal, isRight = false)

        val btns = state.buttons
        val changed = btns xor prevButtons
        prevButtons = btns

        if ((changed and SessionGamepad.BTN_LB) != 0) {
            val down = (btns and SessionGamepad.BTN_LB) != 0
            if (down) openRadial() else commitAndCloseRadial()
        }
        if ((changed and SessionGamepad.BTN_RB) != 0) {
            val down = (btns and SessionGamepad.BTN_RB) != 0
            if (down) {
                rbHeldButton = activePreset.cameraDragButton
                rbHoldingCamera = true
                sink.pointerButtonDown(rbHeldButton)
            } else if (rbHoldingCamera) {
                rbHoldingCamera = false
                sink.pointerButtonUp(rbHeldButton)
            }
        }
        if ((changed and SessionGamepad.BTN_R3) != 0 && (btns and SessionGamepad.BTN_R3) != 0) {
            sink.pointerTap(PointerProtocol.BUTTON_TERTIARY)
        }
        if ((changed and SessionGamepad.BTN_L3) != 0 && (btns and SessionGamepad.BTN_L3) != 0) {
            sink.cycleModifier(WinVKey.VK_LSHIFT)
        }

        handleFaceButton(changed, btns, SessionGamepad.BTN_A, activePreset.padA)
        handleFaceButton(changed, btns, SessionGamepad.BTN_B, activePreset.padB)
        handleFaceButton(changed, btns, SessionGamepad.BTN_X, activePreset.padX)
        handleFaceButton(changed, btns, SessionGamepad.BTN_Y, activePreset.padY)

        // D-pad Left / Right (combining hat + digital buttons)
        val dpadUp = state.hatY > 0 || (btns and SessionGamepad.BTN_DPAD_UP) != 0
        val dpadDown = state.hatY < 0 || (btns and SessionGamepad.BTN_DPAD_DOWN) != 0
        val nextWheelDir =
            when {
                dpadUp && !dpadDown -> 1
                dpadDown && !dpadUp -> -1
                else -> 0
            }
        if (nextWheelDir != wheelDir) {
            wheelDir = nextWheelDir
            wheelRepeatAccumMs = 0f
            if (wheelDir != 0) {
                sink.pointerWheel(wheelDir * PointerProtocol.WHEEL_DELTA)
            }
        }

        handleFaceButton(changed, btns, SessionGamepad.BTN_DPAD_LEFT, activePreset.padDpadLeft)
        handleFaceButton(changed, btns, SessionGamepad.BTN_DPAD_RIGHT, activePreset.padDpadRight)

        if (radialOpen) {
            updateRadialSelection()
        } else {
            updateWasdFromLeftStick()
        }
    }

    /**
     * Advances right-stick cursor/camera motion and D-pad scroll repeat by [dtSeconds]
     * (called once per display frame from `Choreographer.FrameCallback`).
     */
    fun tick(dtSeconds: Float, nowMs: Long = 0L) {
        val dt = dtSeconds.coerceIn(0f, MAX_TICK_DT_SECONDS)
        if (dt <= 0f) return

        if (wheelDir != 0) {
            wheelRepeatAccumMs += dt * 1000f
            while (wheelRepeatAccumMs >= SCROLL_REPEAT_INTERVAL_MS) {
                wheelRepeatAccumMs -= SCROLL_REPEAT_INTERVAL_MS
                sink.pointerWheel(wheelDir * PointerProtocol.WHEEL_DELTA)
            }
        }

        val mag = hypot(rxNorm, ryNorm)
        if (mag <= STICK_INNER_DEADZONE) {
            outerAccel = 1f
            remX = 0f
            remY = 0f
            return
        }

        val u = ((mag - STICK_INNER_DEADZONE) / (STICK_OUTER_DEADZONE - STICK_INNER_DEADZONE)).coerceIn(0f, 1f)
        val pegged = mag >= STICK_OUTER_DEADZONE
        outerAccel = if (pegged) min(outerAccel + OUTER_ACCEL_RATE * dt, OUTER_ACCEL_CAP) else 1f

        val curved = enhancedPrecisionCurve(u)
        val speed = curved * baseSpeedPps * outerAccel
        val dx = (rxNorm / mag) * speed * dt
        val dy = (ryNorm / mag) * speed * dt

        // Same-direction remainder accumulator avoids overshoot when reversing direction.
        remX = if ((remX >= 0f) == (dx >= 0f)) remX + dx else dx
        remY = if ((remY >= 0f) == (dy >= 0f)) remY + dy else dy
        val ix = truncate(remX).toInt()
        val iy = truncate(remY).toInt()
        remX -= ix
        remY -= iy
        if (ix == 0 && iy == 0) return

        if (rbHoldingCamera || isCursorHidden()) {
            sink.pointerMoveRel(ix, iy)
        } else {
            cursorXF = (cursorXF + ix).coerceIn(0f, maxX)
            cursorYF = (cursorYF + iy).coerceIn(0f, maxY)
            sink.pointerMoveAbs(cursorXF.roundToInt(), cursorYF.roundToInt())
            sink.onCursorChanged(TrackpadCursorState(cursorXF, cursorYF, dragging = rtPressed, lastMovedMs = nowMs))
        }
    }

    /** Releases all held keys/buttons/radial state cleanly (called on menu open, disconnect, mode switch). */
    fun reset() {
        lxNorm = 0f
        lyNorm = 0f
        rxNorm = 0f
        ryNorm = 0f
        remX = 0f
        remY = 0f
        outerAccel = 1f
        wasdMask = 0
        prevButtons = 0
        rtPressed = false
        ltPressed = false
        rbHoldingCamera = false
        wheelDir = 0
        wheelRepeatAccumMs = 0f
        heldButtonSnapshots.clear()
        if (radialOpen) {
            radialOpen = false
            radialHovered = -1
            radialSlotsSnapshot = emptyList()
            sink.onRadialChanged(null)
        }
        sink.releaseAllGamepadInputs()
    }

    private fun updateTrigger(value: Float, isRight: Boolean) {
        if (isRight) {
            if (!rtPressed && value >= TRIGGER_PRESS_THRESHOLD) {
                rtPressed = true
                sink.pointerButtonDown(PointerProtocol.BUTTON_PRIMARY)
            } else if (rtPressed && value <= TRIGGER_RELEASE_THRESHOLD) {
                rtPressed = false
                sink.pointerButtonUp(PointerProtocol.BUTTON_PRIMARY)
            }
        } else {
            if (!ltPressed && value >= TRIGGER_PRESS_THRESHOLD) {
                ltPressed = true
                sink.pointerButtonDown(PointerProtocol.BUTTON_SECONDARY)
            } else if (ltPressed && value <= TRIGGER_RELEASE_THRESHOLD) {
                ltPressed = false
                sink.pointerButtonUp(PointerProtocol.BUTTON_SECONDARY)
            }
        }
    }

    private fun handleFaceButton(changed: Int, btns: Int, mask: Int, action: KbmKeyAction) {
        if ((changed and mask) == 0) return
        val down = (btns and mask) != 0
        val source = "pad:btn:$mask"
        if (down) {
            if (action.holdable) {
                heldButtonSnapshots[mask] = action.vkeys
                sink.comboDown(action.vkeys, source)
            } else {
                sink.tapCombo(action.vkeys)
            }
        } else {
            val held = heldButtonSnapshots.remove(mask)
            if (held != null) {
                sink.comboUp(held, source)
            }
        }
    }

    private fun openRadial() {
        // Release WASD cleanly so the mech doesn't keep walking while picking from the wheel.
        setWasdMask(0)
        radialOpen = true
        radialHovered = -1
        radialSlotsSnapshot = activePreset.radialSlots
        updateRadialSelection()
    }

    private fun updateRadialSelection() {
        val next =
            RadialMenuMath.selectSector(
                normX = lxNorm,
                normY = lyNorm,
                sectorCount = radialSlotsSnapshot.size,
                previousIndex = radialHovered,
            )
        radialHovered = next
        sink.onRadialChanged(
            RadialMenuUiState(
                slots = radialSlotsSnapshot,
                selectedIndex = next,
                normX = lxNorm,
                normY = lyNorm,
            ),
        )
    }

    private fun commitAndCloseRadial() {
        if (!radialOpen) return
        val chosen = radialSlotsSnapshot.getOrNull(radialHovered)
        radialOpen = false
        radialHovered = -1
        radialSlotsSnapshot = emptyList()
        sink.onRadialChanged(null)
        if (chosen != null) {
            sink.tapCombo(chosen.vkeys)
        }
        updateWasdFromLeftStick()
    }

    private fun updateWasdFromLeftStick() {
        setWasdMask(computeWasdMask(lxNorm, lyNorm))
    }

    private fun setWasdMask(nextMask: Int) {
        val prev = wasdMask
        if (nextMask == prev) return
        wasdMask = nextMask
        syncWasdBit(prev, nextMask, WASD_W, WinVKey.VK_W)
        syncWasdBit(prev, nextMask, WASD_S, WinVKey.VK_S)
        syncWasdBit(prev, nextMask, WASD_A, WinVKey.VK_A)
        syncWasdBit(prev, nextMask, WASD_D, WinVKey.VK_D)
    }

    private fun syncWasdBit(prev: Int, next: Int, bit: Int, vk: Int) {
        val was = (prev and bit) != 0
        val now = (next and bit) != 0
        if (now && !was) sink.keyDown(vk, PAD_WASD_SOURCE)
        if (!now && was) sink.keyUp(vk, PAD_WASD_SOURCE)
    }

    private val maxX: Float get() = (width - 1).coerceAtLeast(0).toFloat()
    private val maxY: Float get() = (height - 1).coerceAtLeast(0).toFloat()

    companion object {
        const val DEFAULT_BASE_SPEED_PPS: Float = 860f
        const val STICK_INNER_DEADZONE: Float = 0.12f
        const val STICK_OUTER_DEADZONE: Float = 0.95f
        const val OUTER_ACCEL_RATE: Float = 1.2f
        const val OUTER_ACCEL_CAP: Float = 2.0f
        const val TRIGGER_PRESS_THRESHOLD: Float = 0.15f
        const val TRIGGER_RELEASE_THRESHOLD: Float = 0.08f
        const val SCROLL_REPEAT_INTERVAL_MS: Float = 90f
        private const val MAX_TICK_DT_SECONDS: Float = 0.05f
        private const val AXIS_NORM: Float = 32767f
        private const val PAD_WASD_SOURCE: String = "pad:wasd"

        /**
         * AntiMicroX's 3-segment piecewise `EnhancedPrecisionCurve`:
         * - `[0, 0.40]`: `0.37 * u` (fine pixel micro-aim)
         * - `(0.40, 0.75]`: `u - 0.252` (smooth linear mid-band)
         * - `(0.75, 1.0]`: `2.008 * u - 1.008` (fast full-screen sweep)
         */
        fun enhancedPrecisionCurve(u: Float): Float {
            val c = u.coerceIn(0f, 1f)
            return when {
                c <= 0.40f -> 0.37f * c
                c <= 0.75f -> c - 0.252f
                else -> 2.008f * c - 1.008f
            }.coerceIn(0f, 1f)
        }
    }
}

/** Display-refresh-synchronized `Choreographer` loop driving [GamepadToKbmEngine.tick]. */
internal class GamepadToKbmTicker(private val onTick: (dtSeconds: Float, nowMs: Long) -> Unit) :
    Choreographer.FrameCallback {
    private var running = false
    private var lastFrameNs = 0L

    fun start() {
        if (running) return
        running = true
        lastFrameNs = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun stop() {
        if (!running) return
        running = false
        lastFrameNs = 0L
        Choreographer.getInstance().removeFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val dt =
            if (lastFrameNs == 0L) {
                0.016f
            } else {
                ((frameTimeNanos - lastFrameNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
            }
        lastFrameNs = frameTimeNanos
        onTick(dt, frameTimeNanos / 1_000_000L)
        if (running) Choreographer.getInstance().postFrameCallback(this)
    }
}
