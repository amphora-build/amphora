package build.amphora.sdk.internal.session

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.amphora.ui.theme.Amphora
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Layer 2 — On-screen virtual Xbox controller overlay wired to [SessionHost]'s D17
 * virtual gamepad backend. Each control tracks its own pointer ID via [pointerInput]
 * so multi-touch across sticks/buttons works simultaneously while untouched areas
 * pass straight through to the game surface underneath.
 *
 * Every surface is drawn with the shared [OverlayPalette] / [overlayKeySurface] language of the
 * KBM docks (top-lit gradient face, dual rim, soft outer shade, spring press), so switching
 * between the two overlays never changes the material, only the layout.
 */
@Composable
internal fun VirtualGamepadOverlay(
    scaleFactor: Float = 1.0f,
    surfaceAlpha: Float = GamepadOpacity.Balanced.surfaceAlpha,
    onUpdate: (
        buttons: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
        lt: Int,
        rt: Int,
        hatX: Int,
        hatY: Int,
    ) -> Unit,
) {
    val pad = remember(onUpdate) { VirtualPadState(onUpdate) }
    val palette = rememberOverlayPalette(surfaceAlpha)
    DisposableEffect(pad) {
        onDispose { pad.reset() }
    }

    // Layout follows Moonlight Android's 72-unit height grid (u = height / 72) with
    // vertical thumb-arc edge clusters so controls feel natural on both phones and 8–11"
    // tablets while keeping the center 3D viewport unobstructed.
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(start = PAD_SIDE_DP.dp, end = PAD_SIDE_DP.dp, top = PAD_TOP_DP.dp, bottom = PAD_BOTTOM_DP.dp),
    ) {
        val unitDp = gamepadUnitDp(maxHeight.value, scaleFactor)
        fun u(units: Float): Dp = (units * unitDp).dp

        // Shoulders: triggers sit outboard (taller, rounder top like the real trigger), bumpers inboard.
        // Positioned individually (not in a Row) so hiding one shoulder never shifts its sibling.
        LayoutSlot(
            LayoutTarget.Gamepad,
            "lt",
            Modifier.align(Alignment.TopStart).padding(top = u(7f)),
        ) {
            TriggerButton("LT", unitDp, palette) { pressed -> pad.setLeftTrigger(pressed) }
        }
        LayoutSlot(
            LayoutTarget.Gamepad,
            "lb",
            Modifier.align(Alignment.TopStart).padding(start = u(SHOULDER_WIDTH_U + SHOULDER_GAP_U), top = u(7f)),
        ) {
            BumperButton("LB", unitDp, palette) { pressed -> pad.setButton(SessionGamepad.BTN_LB, pressed) }
        }
        LayoutSlot(
            LayoutTarget.Gamepad,
            "rb",
            Modifier.align(Alignment.TopEnd).padding(end = u(SHOULDER_WIDTH_U + SHOULDER_GAP_U), top = u(7f)),
        ) {
            BumperButton("RB", unitDp, palette) { pressed -> pad.setButton(SessionGamepad.BTN_RB, pressed) }
        }
        LayoutSlot(
            LayoutTarget.Gamepad,
            "rt",
            Modifier.align(Alignment.TopEnd).padding(top = u(7f)),
        ) {
            TriggerButton("RT", unitDp, palette) { pressed -> pad.setRightTrigger(pressed) }
        }

        // Left thumb arc: D-pad stacked cleanly above floating Left Analog Stick + L3
        LayoutSlot(
            LayoutTarget.Gamepad,
            "dpad",
            Modifier.align(Alignment.BottomStart).padding(start = u(3f), bottom = u(26.5f)),
        ) {
            VirtualDpad(
                palette = palette,
                size = u(18f),
                onDirection = { hx, hy -> pad.setHat(hx, hy) },
            )
        }
        LayoutSlot(
            LayoutTarget.Gamepad,
            "lstick",
            Modifier.align(Alignment.BottomStart).padding(start = u(0.5f), bottom = u(0.5f)),
        ) {
            VirtualAnalogStick(
                label = "L",
                floating = true,
                palette = palette,
                size = u(24.5f),
                labelDp = unitDp * 1.8f,
                onVector = { nx, ny -> pad.setLeftStick(nx, ny) },
            )
        }
        LayoutSlot(
            LayoutTarget.Gamepad,
            "l3",
            Modifier.align(Alignment.BottomStart).padding(start = u(26f), bottom = u(2f)),
        ) {
            PillButton(
                unitDp = unitDp,
                palette = palette,
                widthU = 6.4f,
                onPressed = { pressed -> pad.setButton(SessionGamepad.BTN_L3, pressed) },
            ) { color -> PadLabel("L3", unitDp * 1.7f, color, palette) }
        }

        // Right thumb arc: ABXY diamond at natural right-thumb rest + Right Stick tucked diagonally inward + R3
        LayoutSlot(
            LayoutTarget.Gamepad,
            "abxy",
            Modifier.align(Alignment.BottomEnd).padding(end = u(1f), bottom = u(14f)),
        ) {
            AbxyDiamond(
                unitDp = unitDp,
                palette = palette,
                onButton = { bit, pressed -> pad.setButton(bit, pressed) },
            )
        }
        LayoutSlot(
            LayoutTarget.Gamepad,
            "rstick",
            Modifier.align(Alignment.BottomEnd).padding(end = u(23.5f), bottom = u(0.5f)),
        ) {
            VirtualAnalogStick(
                label = "R",
                floating = false,
                palette = palette,
                size = u(21.5f),
                labelDp = unitDp * 1.8f,
                onVector = { nx, ny -> pad.setRightStick(nx, ny) },
            )
        }
        LayoutSlot(
            LayoutTarget.Gamepad,
            "r3",
            Modifier.align(Alignment.BottomEnd).padding(end = u(10f), bottom = u(2f)),
        ) {
            PillButton(
                unitDp = unitDp,
                palette = palette,
                widthU = 6.4f,
                onPressed = { pressed -> pad.setButton(SessionGamepad.BTN_R3, pressed) },
            ) { color -> PadLabel("R3", unitDp * 1.7f, color, palette) }
        }

        // Bottom-center system buttons drawn as the Xbox View / Menu glyphs instead of shouted words.
        // Anchored inside a fixed-width Box so hiding one pill never shifts its partner.
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = u(1.5f))
                .size(width = u(15.2f), height = u(4.8f)),
        ) {
            LayoutSlot(LayoutTarget.Gamepad, "view", Modifier.align(Alignment.CenterStart)) {
                PillButton(
                    unitDp = unitDp,
                    palette = palette,
                    widthU = 6.4f,
                    onPressed = { pressed -> pad.setButton(SessionGamepad.BTN_BACK, pressed) },
                ) { color -> ViewGlyph(color, Modifier.size(u(2.6f))) }
            }
            LayoutSlot(LayoutTarget.Gamepad, "menu", Modifier.align(Alignment.CenterEnd)) {
                PillButton(
                    unitDp = unitDp,
                    palette = palette,
                    widthU = 6.4f,
                    onPressed = { pressed -> pad.setButton(SessionGamepad.BTN_START, pressed) },
                ) { color -> MenuGlyph(color, Modifier.size(u(2.6f))) }
            }
        }
    }
}

private class VirtualPadState(private val emit: (Int, Int, Int, Int, Int, Int, Int, Int, Int) -> Unit) {
    private var buttonMask = 0
    private var dpadMask = 0
    private var lx = 0
    private var ly = 0
    private var rx = 0
    private var ry = 0
    private var lt = 0
    private var rt = 0
    private var hatX = 0
    private var hatY = 0

    fun setButton(bit: Int, pressed: Boolean) {
        val next = if (pressed) buttonMask or bit else buttonMask and bit.inv()
        if (next == buttonMask) return
        buttonMask = next
        push()
    }

    fun setLeftTrigger(pressed: Boolean) {
        val next = if (pressed) TRIGGER_MAX else 0
        if (next == lt) return
        lt = next
        push()
    }

    fun setRightTrigger(pressed: Boolean) {
        val next = if (pressed) TRIGGER_MAX else 0
        if (next == rt) return
        rt = next
        push()
    }

    fun setLeftStick(nx: Float, ny: Float) {
        val nextX = SessionGamepad.scaleStick(nx, STICK_FLAT, invert = false)
        val nextY = SessionGamepad.scaleStick(ny, STICK_FLAT, invert = true)
        if (nextX == lx && nextY == ly) return
        lx = nextX
        ly = nextY
        push()
    }

    fun setRightStick(nx: Float, ny: Float) {
        val nextX = SessionGamepad.scaleStick(nx, STICK_FLAT, invert = false)
        val nextY = SessionGamepad.scaleStick(ny, STICK_FLAT, invert = true)
        if (nextX == rx && nextY == ry) return
        rx = nextX
        ry = nextY
        push()
    }

    fun setHat(hx: Int, hy: Int) {
        if (hx == hatX && hy == hatY) return
        hatX = hx
        hatY = hy
        dpadMask = SessionGamepad.dpadMaskFromHat(hx, hy)
        push()
    }

    fun reset() {
        buttonMask = 0
        dpadMask = 0
        lx = 0
        ly = 0
        rx = 0
        ry = 0
        lt = 0
        rt = 0
        hatX = 0
        hatY = 0
        push()
    }

    private fun push() {
        emit(buttonMask or dpadMask, lx, ly, rx, ry, lt, rt, hatX, hatY)
    }

    private companion object {
        const val TRIGGER_MAX = 32767
        const val STICK_FLAT = 0.06f
    }
}

@Composable
private fun AbxyDiamond(
    unitDp: Float,
    palette: OverlayPalette,
    onButton: (bit: Int, pressed: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    val buttonSize = (9.2f * unitDp).dp
    val clusterSize = (27f * unitDp).dp
    val labelDp = unitDp * 2.3f
    Box(modifier.size(clusterSize)) {
        FaceButton("Y", buttonSize, labelDp, palette, colors.warn, Modifier.align(Alignment.TopCenter)) {
            onButton(SessionGamepad.BTN_Y, it)
        }
        FaceButton("X", buttonSize, labelDp, palette, colors.info, Modifier.align(Alignment.CenterStart)) {
            onButton(SessionGamepad.BTN_X, it)
        }
        FaceButton("B", buttonSize, labelDp, palette, colors.danger, Modifier.align(Alignment.CenterEnd)) {
            onButton(SessionGamepad.BTN_B, it)
        }
        FaceButton("A", buttonSize, labelDp, palette, colors.ok, Modifier.align(Alignment.BottomCenter)) {
            onButton(SessionGamepad.BTN_A, it)
        }
    }
}

/** A face button: neutral graphite key, letter in the Xbox hue; the hue floods the key only while held. */
@Composable
private fun FaceButton(
    label: String,
    size: Dp,
    labelDp: Float,
    palette: OverlayPalette,
    tint: Color,
    modifier: Modifier = Modifier,
    onPressed: (Boolean) -> Unit,
) {
    val idle = lerp(tint, Color.White, 0.12f).copy(alpha = palette.label.alpha)
    VirtualPadButton(
        shape = CircleShape,
        palette = palette,
        tint = tint,
        modifier = modifier.size(size),
        onPressed = onPressed,
    ) { pressed -> PadLabel(label, labelDp, if (pressed) Color.White else idle, palette, FontWeight.Bold) }
}

@Composable
private fun TriggerButton(
    label: String,
    unitDp: Float,
    palette: OverlayPalette,
    modifier: Modifier = Modifier,
    onPressed: (Boolean) -> Unit,
) {
    val top = (3.2f * unitDp).dp
    val bottom = (1.4f * unitDp).dp
    VirtualPadButton(
        shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom),
        palette = palette,
        modifier = modifier.size(width = (SHOULDER_WIDTH_U * unitDp).dp, height = (SHOULDER_HEIGHT_U * unitDp).dp),
        onPressed = onPressed,
    ) { pressed -> PadLabel(label, unitDp * 1.9f, if (pressed) palette.accent else palette.label, palette) }
}

@Composable
private fun BumperButton(
    label: String,
    unitDp: Float,
    palette: OverlayPalette,
    modifier: Modifier = Modifier,
    onPressed: (Boolean) -> Unit,
) {
    VirtualPadButton(
        shape = RoundedCornerShape((1.6f * unitDp).dp),
        palette = palette,
        modifier = modifier.size(width = (SHOULDER_WIDTH_U * unitDp).dp, height = (SHOULDER_HEIGHT_U * unitDp).dp),
        onPressed = onPressed,
    ) { pressed -> PadLabel(label, unitDp * 1.9f, if (pressed) palette.accent else palette.label, palette) }
}

@Composable
private fun PillButton(
    unitDp: Float,
    palette: OverlayPalette,
    widthU: Float,
    onPressed: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (color: Color) -> Unit,
) {
    VirtualPadButton(
        shape = RoundedCornerShape(50),
        palette = palette,
        modifier = modifier.size(width = (widthU * unitDp).dp, height = (4.8f * unitDp).dp),
        onPressed = onPressed,
    ) { pressed -> content(if (pressed) palette.accent else palette.label) }
}

@Composable
private fun PadLabel(
    text: String,
    sizeDp: Float,
    color: Color,
    palette: OverlayPalette,
    weight: FontWeight = FontWeight.SemiBold,
) {
    Text(text = text, style = overlayMonoStyle(sizeDp, weight, palette.textShadow), color = color, maxLines = 1)
}

/** Xbox "View": two overlapping rounded windows, with a soft drop so it holds over bright frames. */
@Composable
private fun ViewGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension
        val stroke = Stroke(width = s * 0.12f)
        val r = CornerRadius(s * 0.12f)
        val drop = Offset(0f, s * 0.06f)
        listOf(GLYPH_SHADOW to drop, color to Offset.Zero).forEach { (c, d) ->
            drawRoundRect(c, Offset(s * 0.06f, s * 0.10f) + d, Size(s * 0.58f, s * 0.48f), r, style = stroke)
            drawRoundRect(c, Offset(s * 0.36f, s * 0.42f) + d, Size(s * 0.58f, s * 0.48f), r, style = stroke)
        }
    }
}

/** Xbox "Menu": three rounded bars. */
@Composable
private fun MenuGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension
        val w = s * 0.12f
        val drop = s * 0.06f
        listOf(GLYPH_SHADOW to drop, color to 0f).forEach { (c, d) ->
            listOf(0.22f, 0.5f, 0.78f).forEach { y ->
                drawLine(c, Offset(s * 0.12f, s * y + d), Offset(s * 0.88f, s * y + d), w, StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun VirtualPadButton(
    shape: Shape,
    palette: OverlayPalette,
    modifier: Modifier = Modifier,
    tint: Color? = null,
    onPressed: (Boolean) -> Unit,
    content: @Composable (pressed: Boolean) -> Unit,
) {
    val view = LocalView.current
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = if (pressed) spring(stiffness = 3000f) else spring(dampingRatio = 0.62f, stiffness = 900f),
        label = "padPress",
    )
    val currentOnPressed by rememberUpdatedState(onPressed)

    Box(
        modifier =
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .overlayKeySurface(shape, palette, if (pressed) KeyTone.Pressed else KeyTone.Idle, tint)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    var activeId: PointerId? = null
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (activeId == null) {
                                val down =
                                    event.changes.firstOrNull {
                                        it.changedToDownIgnoreConsumed() && !it.isConsumed
                                    }
                                if (down != null) {
                                    down.consume()
                                    activeId = down.id
                                    pressed = true
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    currentOnPressed(true)
                                }
                            } else {
                                val change = event.changes.firstOrNull { it.id == activeId }
                                if (change == null || !change.pressed) {
                                    change?.consume()
                                    activeId = null
                                    pressed = false
                                    currentOnPressed(false)
                                } else {
                                    change.consume()
                                }
                            }
                        }
                    } finally {
                        if (activeId != null || pressed) {
                            pressed = false
                            currentOnPressed(false)
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        content(pressed)
    }
}

@Composable
private fun VirtualAnalogStick(
    label: String,
    floating: Boolean,
    palette: OverlayPalette,
    onVector: (nx: Float, ny: Float) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 156.dp,
    labelDp: Float = 12f,
) {
    val colors = Amphora.colors
    var active by remember { mutableStateOf(false) }
    var originOffset by remember { mutableStateOf(Offset.Zero) }
    var knobOffset by remember { mutableStateOf(Offset.Zero) }
    val currentFloating by rememberUpdatedState(floating)
    val currentOnVector by rememberUpdatedState(onVector)

    Box(
        modifier =
        modifier
            .size(size)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    var activeId: PointerId? = null
                    var origin = Offset.Zero

                    fun reset() {
                        activeId = null
                        active = false
                        originOffset = Offset.Zero
                        knobOffset = Offset.Zero
                        currentOnVector(0f, 0f)
                    }

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val center = Offset(this.size.width / 2f, this.size.height / 2f)
                            val maxTravel = (this.size.width * 0.30f).coerceAtLeast(1f)
                            val maxFloatShift = if (currentFloating) this.size.width * 0.14f else 0f
                            if (activeId == null) {
                                val down =
                                    event.changes.firstOrNull {
                                        it.changedToDownIgnoreConsumed() && !it.isConsumed
                                    }
                                if (down != null) {
                                    down.consume()
                                    activeId = down.id
                                    active = true
                                    origin =
                                        if (currentFloating) {
                                            val shift = down.position - center
                                            val dist = hypot(shift.x, shift.y)
                                            if (dist > maxFloatShift && dist > 0f) {
                                                center + shift * (maxFloatShift / dist)
                                            } else {
                                                down.position
                                            }
                                        } else {
                                            center
                                        }
                                    originOffset = origin - center
                                    val clamped = clampVector(down.position - origin, maxTravel)
                                    knobOffset = clamped
                                    currentOnVector(clamped.x / maxTravel, clamped.y / maxTravel)
                                }
                            } else {
                                val change = event.changes.firstOrNull { it.id == activeId }
                                if (change == null || !change.pressed) {
                                    change?.consume()
                                    reset()
                                } else {
                                    change.consume()
                                    val clamped = clampVector(change.position - origin, maxTravel)
                                    knobOffset = clamped
                                    currentOnVector(clamped.x / maxTravel, clamped.y / maxTravel)
                                }
                            }
                        }
                    } finally {
                        if (activeId != null || active) reset()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val baseCenter = Offset(this.size.width / 2f, this.size.height / 2f) + originOffset
            val outerRadius = this.size.minDimension * 0.37f
            val knobRadius = this.size.minDimension * 0.18f

            drawOverlayDisc(baseCenter, outerRadius, palette, active, colors.accent)

            // Cardinal precision ticks inside the ring.
            val tickInner = outerRadius - 6.dp.toPx()
            val tickOuter = outerRadius - 2.dp.toPx()
            val tickStroke = 1.dp.toPx()
            listOf(Offset(0f, -1f), Offset(0f, 1f), Offset(-1f, 0f), Offset(1f, 0f)).forEach { d ->
                drawLine(palette.tick, baseCenter + d * tickInner, baseCenter + d * tickOuter, tickStroke)
            }

            // Thumbstick knob: a raised cap of the same material, lit by the accent while held.
            val knobCenter = baseCenter + knobOffset
            if (active) {
                drawCircle(color = colors.accent.copy(alpha = 0.22f), radius = knobRadius * 1.3f, center = knobCenter)
            }
            // The cap is the one solid thing on the stick: a drop shadow lifts it off the glass base.
            drawCircle(
                color = Color.Black.copy(alpha = 0.32f),
                radius = knobRadius * 1.06f,
                center = knobCenter + Offset(0f, 2.5.dp.toPx()),
            )
            drawCircle(color = palette.shade, radius = knobRadius, center = knobCenter, style = Stroke(2.5.dp.toPx()))
            val knobTone = palette.tone(if (active) KeyTone.Pressed else KeyTone.Idle)
            drawCircle(
                brush =
                Brush.verticalGradient(
                    if (active) {
                        listOf(knobTone.fillLit, knobTone.fillShade)
                    } else {
                        listOf(
                            knobTone.fillLit.copy(alpha = (knobTone.fillLit.alpha * 2.2f).coerceAtMost(0.82f)),
                            knobTone.fillShade.copy(alpha = (knobTone.fillShade.alpha * 2.0f).coerceAtMost(0.88f)),
                        )
                    },
                    startY = knobCenter.y - knobRadius,
                    endY = knobCenter.y + knobRadius,
                ),
                radius = knobRadius,
                center = knobCenter,
            )
            drawCircle(
                brush =
                Brush.verticalGradient(
                    listOf(knobTone.rimLit, knobTone.rimShade),
                    startY = knobCenter.y - knobRadius,
                    endY = knobCenter.y + knobRadius,
                ),
                radius = knobRadius,
                center = knobCenter,
                style = Stroke(width = (if (active) 1.5.dp else 1.dp).toPx()),
            )
        }
        if (!active) {
            Text(text = label, style = overlayMonoStyle(labelDp, FontWeight.Medium), color = palette.labelMuted)
        }
    }
}

@Composable
private fun VirtualDpad(
    palette: OverlayPalette,
    onDirection: (hatX: Int, hatY: Int) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 114.dp,
) {
    var hatX by remember { mutableIntStateOf(0) }
    var hatY by remember { mutableIntStateOf(0) }
    val currentOnDirection by rememberUpdatedState(onDirection)

    Box(
        modifier =
        modifier
            .size(size)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    var activeId: PointerId? = null

                    fun updateFrom(pos: Offset) {
                        val center = Offset(this.size.width / 2f, this.size.height / 2f)
                        val radius = minOf(this.size.width, this.size.height) / 2f
                        val deadzone = radius * 0.18f
                        val dx = pos.x - center.x
                        val dy = pos.y - center.y
                        val dist = hypot(dx, dy)
                        val (nx, ny) =
                            if (dist < deadzone) {
                                0 to 0
                            } else {
                                val unitX = dx / dist
                                val unitY = dy / dist
                                val hx = if (abs(unitX) >= DPAD_SECTOR_THRESHOLD) (if (unitX > 0f) 1 else -1) else 0
                                val hy = if (abs(unitY) >= DPAD_SECTOR_THRESHOLD) (if (unitY > 0f) 1 else -1) else 0
                                hx to hy
                            }
                        if (nx != hatX || ny != hatY) {
                            hatX = nx
                            hatY = ny
                            currentOnDirection(nx, ny)
                        }
                    }

                    fun reset() {
                        activeId = null
                        if (hatX != 0 || hatY != 0) {
                            hatX = 0
                            hatY = 0
                            currentOnDirection(0, 0)
                        }
                    }

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (activeId == null) {
                                val down =
                                    event.changes.firstOrNull {
                                        it.changedToDownIgnoreConsumed() && !it.isConsumed
                                    }
                                if (down != null) {
                                    down.consume()
                                    activeId = down.id
                                    updateFrom(down.position)
                                }
                            } else {
                                val change = event.changes.firstOrNull { it.id == activeId }
                                if (change == null || !change.pressed) {
                                    change?.consume()
                                    reset()
                                } else {
                                    change.consume()
                                    updateFrom(change.position)
                                }
                            }
                        }
                    } finally {
                        if (activeId != null || hatX != 0 || hatY != 0) reset()
                    }
                }
            },
    ) {
        // One continuous cross (not four floating tiles) in the shared key material; the held arm lights.
        Canvas(Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            val arm = w * 0.34f
            val inset = 2.dp.toPx()
            val corner = CornerRadius(arm * 0.28f)
            val vertical = Rect(w / 2f - arm / 2f, inset, w / 2f + arm / 2f, h - inset)
            val horizontal = Rect(inset, h / 2f - arm / 2f, w - inset, h / 2f + arm / 2f)
            val cross =
                Path().apply {
                    op(
                        Path().apply { addRoundRect(RoundRect(vertical, corner)) },
                        Path().apply { addRoundRect(RoundRect(horizontal, corner)) },
                        PathOperation.Union,
                    )
                }
            val idle = palette.tone(KeyTone.Idle)
            drawPath(cross, palette.shade, style = Stroke(width = 2.5.dp.toPx()))
            drawPath(cross, Brush.verticalGradient(listOf(idle.fillLit, idle.fillShade)))

            val reach = (h - inset * 2f - arm) / 2f
            val arms =
                listOf(
                    Triple(Rect(vertical.left, vertical.top, vertical.right, vertical.top + reach), 0, -1),
                    Triple(Rect(vertical.left, vertical.bottom - reach, vertical.right, vertical.bottom), 0, 1),
                    Triple(Rect(horizontal.left, horizontal.top, horizontal.left + reach, horizontal.bottom), -1, 0),
                    Triple(Rect(horizontal.right - reach, horizontal.top, horizontal.right, horizontal.bottom), 1, 0),
                )
            arms.forEach { (r, dx, dy) ->
                val lit = (dx != 0 && hatX == dx) || (dy != 0 && hatY == dy)
                if (lit) {
                    clipPath(cross) { drawRect(palette.accent.copy(alpha = 0.40f), r.topLeft, r.size) }
                }
                val c = r.center
                val tri = arm * 0.16f
                val chevron =
                    Path().apply {
                        moveTo(c.x + dx * tri, c.y + dy * tri)
                        lineTo(c.x - dx * tri * 0.7f - dy * tri * 1.1f, c.y - dy * tri * 0.7f - dx * tri * 1.1f)
                        lineTo(c.x - dx * tri * 0.7f + dy * tri * 1.1f, c.y - dy * tri * 0.7f + dx * tri * 1.1f)
                        close()
                    }
                drawPath(chevron, if (lit) palette.accent else palette.labelMuted)
            }
            drawPath(
                cross,
                Brush.verticalGradient(listOf(idle.rimLit, idle.rimShade)),
                style = Stroke(width = 1.dp.toPx(), join = StrokeJoin.Round),
            )
            // Center dimple: the pivot, recessed.
            drawCircle(palette.fillBottom, radius = arm * 0.22f, center = Offset(w / 2f, h / 2f))
            drawCircle(
                palette.rimBottom,
                radius = arm * 0.22f,
                center = Offset(w / 2f, h / 2f),
                style = Stroke(1.dp.toPx()),
            )
        }
    }
}

private val GLYPH_SHADOW = Color.Black.copy(alpha = 0.85f)
private const val PAD_SIDE_DP = 20f
private const val PAD_TOP_DP = 14f
private const val PAD_BOTTOM_DP = 28f
private const val SHOULDER_WIDTH_U = 10.4f
private const val SHOULDER_HEIGHT_U = 5.8f
private const val SHOULDER_GAP_U = 1.4f

internal fun gamepadUnitDp(contentHeightDp: Float, scaleFactor: Float): Float =
    ((contentHeightDp / 72f) * scaleFactor).coerceIn(4.6f, 10.6f)

/**
 * Width, from either safe edge, that the shoulder cluster occupies for a safe-area height of
 * [safeHeightDp]: the performance HUD stays between the two clusters while the pad is shown.
 */
internal fun gamepadShoulderReserveDp(safeHeightDp: Float, scaleFactor: Float): Float {
    val u = gamepadUnitDp(safeHeightDp - PAD_TOP_DP - PAD_BOTTOM_DP, scaleFactor)
    return PAD_SIDE_DP + u * (2f * SHOULDER_WIDTH_U + SHOULDER_GAP_U)
}

private fun clampVector(delta: Offset, maxRadius: Float): Offset {
    if (maxRadius <= 0f) return Offset.Zero
    val dist = hypot(delta.x, delta.y)
    return if (dist <= maxRadius || dist == 0f) delta else delta * (maxRadius / dist)
}

private const val DPAD_SECTOR_THRESHOLD = 0.38f
