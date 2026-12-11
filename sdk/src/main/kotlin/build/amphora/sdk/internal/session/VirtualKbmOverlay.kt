package build.amphora.sdk.internal.session

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.amphora.sdk.internal.window.ModifierLatch
import build.amphora.sdk.internal.window.PointerProtocol
import build.amphora.sdk.internal.window.WinVKey
import build.amphora.ui.theme.Amphora
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.truncate

/** Live state of the shared 8-sector radial wheel rendered in Layer 1 (`SessionHudLayer`). */
internal data class RadialMenuUiState(
    val slots: List<KbmKeyAction>,
    val selectedIndex: Int = -1,
    val normX: Float = 0f,
    val normY: Float = 0f,
)

/** Callbacks wired from [VirtualKbmLeftDock] / [VirtualKbmRightDock] into [SessionHost]. */
internal interface KbmOverlayActions {
    fun onKeyDown(vkey: Int, source: String)

    fun onKeyUp(vkey: Int, source: String)

    fun onComboDown(vkeys: List<Int>, source: String)

    fun onComboUp(vkeys: List<Int>, source: String)

    fun onTapCombo(vkeys: List<Int>)

    fun onCycleModifier(vkey: Int)

    fun onCameraButtonDown(button: Int)

    fun onCameraButtonUp(button: Int)

    fun onCameraTap(button: Int)

    fun onCameraMoveRel(dx: Int, dy: Int)

    fun onRadialChanged(state: RadialMenuUiState?)

    fun onReleaseOverlay()
}

/**
 * Self-sized bottom-start KBM dock (hosted in its own `WRAP_CONTENT` `ComposeView` so
 * Android `FrameLayout` `splitMotionEvents` lets untouched center/right screen areas route
 * straight to the Wine game surface with zero multi-touch swallowing).
 */
@Composable
internal fun VirtualKbmLeftDock(
    preset: KbmPreset,
    scaleFactor: Float,
    surfaceAlpha: Float,
    modifierLatches: Map<Int, ModifierLatch>,
    actions: KbmOverlayActions,
) {
    val isChinese = remember { Locale.getDefault().language.startsWith("zh", ignoreCase = true) }
    val scale = scaleFactor.coerceIn(0.8f, 1.25f)
    val latestActions by rememberUpdatedState(actions)

    DisposableEffect(preset.id) {
        onDispose { latestActions.onReleaseOverlay() }
    }

    Column(
        modifier =
        Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(start = 14.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ModifierLatchChip(
                label = "Shift",
                latch = modifierLatches[WinVKey.VK_LSHIFT] ?: ModifierLatch.Off,
                surfaceAlpha = surfaceAlpha,
                width = (56f * scale).dp,
                height = (36f * scale).dp,
                onTap = { latestActions.onCycleModifier(WinVKey.VK_LSHIFT) },
            )
            ModifierLatchChip(
                label = "Ctrl",
                latch = modifierLatches[WinVKey.VK_LCONTROL] ?: ModifierLatch.Off,
                surfaceAlpha = surfaceAlpha,
                width = (50f * scale).dp,
                height = (36f * scale).dp,
                onTap = { latestActions.onCycleModifier(WinVKey.VK_LCONTROL) },
            )
            KbmActionButton(
                action = preset.leftPrimary,
                isChinese = isChinese,
                surfaceAlpha = surfaceAlpha,
                width = (66f * scale).dp,
                height = (36f * scale).dp,
                sourceTag = "kbm:leftPrimary",
                actions = latestActions,
            )
        }

        WasdStickPad(
            size = (128f * scale).dp,
            surfaceAlpha = surfaceAlpha,
            onMaskChanged = { prev, next ->
                syncBit(prev, next, WASD_W, WinVKey.VK_W, latestActions)
                syncBit(prev, next, WASD_S, WinVKey.VK_S, latestActions)
                syncBit(prev, next, WASD_A, WinVKey.VK_A, latestActions)
                syncBit(prev, next, WASD_D, WinVKey.VK_D, latestActions)
            },
        )
    }
}

/**
 * Self-sized bottom-end KBM dock containing compact game quick-keys, a dedicated Camera Orbit
 * pad (`MMB/RMB + REL_MOVE`), and the touch-release 8-sector Radial Menu trigger.
 */
@Composable
internal fun VirtualKbmRightDock(
    preset: KbmPreset,
    scaleFactor: Float,
    surfaceAlpha: Float,
    actions: KbmOverlayActions,
) {
    val isChinese = remember { Locale.getDefault().language.startsWith("zh", ignoreCase = true) }
    val scale = scaleFactor.coerceIn(0.8f, 1.25f)
    val latestActions by rememberUpdatedState(actions)
    val latestPreset by rememberUpdatedState(preset)

    DisposableEffect(preset.id) {
        onDispose {
            latestActions.onRadialChanged(null)
            latestActions.onReleaseOverlay()
        }
    }

    Column(
        modifier =
        Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(end = 14.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.End,
    ) {
        val quick = preset.rightQuickKeys
        if (quick.isNotEmpty()) {
            val topRow = quick.take(2)
            val botRow = quick.drop(2).take(2)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                topRow.forEachIndexed { idx, act ->
                    KbmActionButton(
                        action = act,
                        isChinese = isChinese,
                        surfaceAlpha = surfaceAlpha,
                        width = (68f * scale).dp,
                        height = (38f * scale).dp,
                        sourceTag = "kbm:quick:$idx",
                        actions = latestActions,
                    )
                }
            }
            if (botRow.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    botRow.forEachIndexed { idx, act ->
                        KbmActionButton(
                            action = act,
                            isChinese = isChinese,
                            surfaceAlpha = surfaceAlpha,
                            width = (68f * scale).dp,
                            height = (38f * scale).dp,
                            sourceTag = "kbm:quick:${idx + 2}",
                            actions = latestActions,
                        )
                    }
                }
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadialMenuTriggerButton(
                size = (64f * scale).dp,
                surfaceAlpha = surfaceAlpha,
                isChinese = isChinese,
                slots = latestPreset.radialSlots,
                onRadialChanged = { latestActions.onRadialChanged(it) },
                onCommit = { action -> latestActions.onTapCombo(action.vkeys) },
            )
            CameraOrbitPad(
                size = (82f * scale).dp,
                surfaceAlpha = surfaceAlpha,
                isChinese = isChinese,
                cameraButton = latestPreset.cameraDragButton,
                actions = latestActions,
            )
        }
    }
}

/**
 * Full-screen non-interactive 8-sector Radial Menu wheel rendered inside Layer 1
 * (`SessionHudLayer` / `TouchPassthroughLayout`) so it never clips at dock boundaries and
 * serves both touchscreen radial drag and physical gamepad `LB` + left-stick selection.
 */
@Composable
internal fun RadialMenuWheelOverlay(state: RadialMenuUiState, modifier: Modifier = Modifier) {
    val isChinese = remember { Locale.getDefault().language.startsWith("zh", ignoreCase = true) }
    val colors = Amphora.colors
    val type = Amphora.type
    val count = state.slots.size.coerceAtLeast(1)
    val wheelSize = 264.dp
    val density = LocalDensity.current

    Box(
        modifier = modifier.size(wheelSize),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(wheelSize)) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val outerR = size.minDimension * 0.48f
            val innerR = outerR * RadialMenuMath.DEFAULT_DEADZONE
            val ringStroke = outerR - innerR
            val midR = (outerR + innerR) * 0.5f
            val sectorSweep = 360f / count

            // Outer translucent dark glass backdrop
            drawCircle(
                color = colors.canvas.copy(alpha = 0.86f),
                radius = outerR,
                center = Offset(cx, cy),
            )

            // Active hovered sector arc highlight
            if (state.selectedIndex in 0 until count) {
                val startDeg = state.selectedIndex * sectorSweep - 90f - sectorSweep * 0.5f
                drawArc(
                    color = colors.accent.copy(alpha = 0.34f),
                    startAngle = startDeg,
                    sweepAngle = sectorSweep,
                    useCenter = false,
                    topLeft = Offset(cx - midR, cy - midR),
                    size = Size(midR * 2f, midR * 2f),
                    style = Stroke(width = ringStroke),
                )
                drawArc(
                    color = colors.accent,
                    startAngle = startDeg + 1f,
                    sweepAngle = (sectorSweep - 2f).coerceAtLeast(1f),
                    useCenter = false,
                    topLeft = Offset(cx - outerR, cy - outerR),
                    size = Size(outerR * 2f, outerR * 2f),
                    style = Stroke(width = 2.5.dp.toPx()),
                )
            }

            // Sector divider spokes
            for (i in 0 until count) {
                val angleRad = ((i * sectorSweep - 90f - sectorSweep * 0.5f) * PI / 180.0)
                val sx = cx + cos(angleRad).toFloat() * innerR
                val sy = cy + sin(angleRad).toFloat() * innerR
                val ex = cx + cos(angleRad).toFloat() * outerR
                val ey = cy + sin(angleRad).toFloat() * outerR
                drawLine(
                    color = colors.hairlineStrong.copy(alpha = 0.55f),
                    start = Offset(sx, sy),
                    end = Offset(ex, ey),
                    strokeWidth = 1.dp.toPx(),
                )
            }

            // Outer & inner rings
            drawCircle(
                color = colors.hairlineStrong.copy(alpha = 0.75f),
                radius = outerR,
                center = Offset(cx, cy),
                style = Stroke(width = 1.25.dp.toPx()),
            )
            drawCircle(
                color = colors.surface.copy(alpha = 0.94f),
                radius = innerR,
                center = Offset(cx, cy),
            )
            drawCircle(
                color = if (state.selectedIndex < 0) colors.hairlineStrong else colors.accent.copy(alpha = 0.7f),
                radius = innerR,
                center = Offset(cx, cy),
                style = Stroke(width = 1.25.dp.toPx()),
            )

            // Live thumb/stick indicator dot
            val mag = hypot(state.normX, state.normY).coerceAtMost(1f)
            if (mag > 0.05f) {
                val px = cx + state.normX.coerceIn(-1f, 1f) * (innerR * 0.75f)
                val py = cy + state.normY.coerceIn(-1f, 1f) * (innerR * 0.75f)
                drawCircle(
                    color = colors.accent,
                    radius = 4.dp.toPx(),
                    center = Offset(px, py),
                )
            }
        }

        // Radial slot labels positioned around the ring
        val labelRadiusPx = with(density) { (wheelSize * 0.33f).toPx() }
        state.slots.forEachIndexed { index, slot ->
            val angleRad = ((index * (360.0 / count) - 90.0) * PI / 180.0)
            val ox = (cos(angleRad) * labelRadiusPx).roundToInt()
            val oy = (sin(angleRad) * labelRadiusPx).roundToInt()
            val active = index == state.selectedIndex
            Column(
                modifier = Modifier.offset { IntOffset(ox, oy) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = slot.label(isChinese),
                    color = if (active) colors.text else colors.textMuted,
                    fontSize = 11.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = slot.keyHint,
                    style = type.monoSmall,
                    color = if (active) colors.accent else colors.textFaint,
                    fontSize = 9.sp,
                    maxLines = 1,
                )
            }
        }

        // Center readout (active command or cancel hint)
        val hovered = state.slots.getOrNull(state.selectedIndex)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = hovered?.label(isChinese) ?: if (isChinese) "取消" else "Cancel",
                color = if (hovered != null) colors.text else colors.textFaint,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            if (hovered != null) {
                Text(
                    text = hovered.keyHint,
                    style = type.monoSmall,
                    color = colors.accent,
                    fontSize = 10.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ModifierLatchChip(
    label: String,
    latch: ModifierLatch,
    surfaceAlpha: Float,
    width: Dp,
    height: Dp,
    onTap: () -> Unit,
) {
    val colors = Amphora.colors
    val view = LocalView.current
    val latestTap by rememberUpdatedState(onTap)
    val shape = RoundedCornerShape(10.dp)
    val fill =
        when (latch) {
            ModifierLatch.Off -> colors.canvas.copy(alpha = (surfaceAlpha * 0.85f).coerceIn(0.24f, 0.72f))
            ModifierLatch.Once -> colors.accent.copy(alpha = 0.22f)
            ModifierLatch.Locked -> colors.accent.copy(alpha = 0.72f)
        }
    val borderColor =
        when (latch) {
            ModifierLatch.Off -> colors.hairlineStrong.copy(alpha = 0.65f)
            ModifierLatch.Once -> colors.accent
            ModifierLatch.Locked -> colors.accent
        }
    val textColor =
        when (latch) {
            ModifierLatch.Off -> colors.text.copy(alpha = 0.88f)
            ModifierLatch.Once -> colors.accent
            ModifierLatch.Locked -> colors.canvas
        }
    val suffix =
        when (latch) {
            ModifierLatch.Off -> ""
            ModifierLatch.Once -> " 1×"
            ModifierLatch.Locked -> " ●"
        }

    Box(
        modifier =
        Modifier
            .size(width = width, height = height)
            .clip(shape)
            .background(fill)
            .border(if (latch == ModifierLatch.Off) 1.dp else 1.5.dp, borderColor, shape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    latestTap()
                    while (true) {
                        val ev = awaitPointerEvent()
                        val change = ev.changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (change.changedToUpIgnoreConsumed()) break
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "$label$suffix",
            color = textColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun KbmActionButton(
    action: KbmKeyAction,
    isChinese: Boolean,
    surfaceAlpha: Float,
    width: Dp,
    height: Dp,
    sourceTag: String,
    actions: KbmOverlayActions,
) {
    val colors = Amphora.colors
    val type = Amphora.type
    val view = LocalView.current
    var pressed by remember { mutableStateOf(false) }
    val latestAction by rememberUpdatedState(action)
    val latestCallbacks by rememberUpdatedState(actions)
    val shape = RoundedCornerShape(10.dp)

    DisposableEffect(sourceTag) {
        onDispose {
            if (pressed) {
                pressed = false
                latestCallbacks.onComboUp(latestAction.vkeys, sourceTag)
            }
        }
    }

    val fill =
        if (pressed) {
            colors.accent.copy(alpha = 0.36f)
        } else {
            colors.canvas.copy(alpha = (surfaceAlpha * 0.85f).coerceIn(0.24f, 0.72f))
        }
    val stroke = if (pressed) colors.accent else colors.hairlineStrong.copy(alpha = 0.65f)

    Box(
        modifier =
        Modifier
            .size(width = width, height = height)
            .clip(shape)
            .background(fill)
            .border(if (pressed) 1.5.dp else 1.dp, stroke, shape)
            .pointerInput(sourceTag) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    pressed = true
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    if (latestAction.holdable) {
                        latestCallbacks.onComboDown(latestAction.vkeys, sourceTag)
                    } else {
                        latestCallbacks.onTapCombo(latestAction.vkeys)
                    }
                    try {
                        while (true) {
                            val ev = awaitPointerEvent()
                            val change = ev.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (change.changedToUpIgnoreConsumed()) break
                        }
                    } finally {
                        if (pressed) {
                            pressed = false
                            if (latestAction.holdable) {
                                latestCallbacks.onComboUp(latestAction.vkeys, sourceTag)
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 4.dp),
        ) {
            Text(
                text = action.label(isChinese),
                color = if (pressed) colors.text else colors.text.copy(alpha = 0.9f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (action.keyHint.length <= 3 && action.keyHint != action.label(isChinese)) {
                Spacer(Modifier.width(3.dp))
                Text(
                    text = action.keyHint,
                    style = type.monoSmall,
                    color = if (pressed) colors.accent else colors.textFaint,
                    fontSize = 9.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun WasdStickPad(size: Dp, surfaceAlpha: Float, onMaskChanged: (prevMask: Int, nextMask: Int) -> Unit) {
    val colors = Amphora.colors
    val latestCallback by rememberUpdatedState(onMaskChanged)
    var active by remember { mutableStateOf(false) }
    var thumbX by remember { mutableFloatStateOf(0f) }
    var thumbY by remember { mutableFloatStateOf(0f) }
    var currentMask by remember { mutableStateOf(0) }

    DisposableEffect(Unit) {
        onDispose {
            if (currentMask != 0) {
                latestCallback(currentMask, 0)
                currentMask = 0
            }
        }
    }

    Box(
        modifier =
        Modifier
            .size(size)
            .clip(CircleShape)
            .pointerInput(Unit) {
                val radius = (this.size.width.coerceAtMost(this.size.height) * 0.42f).coerceAtLeast(1f)
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val center = Offset(this.size.width * 0.5f, this.size.height * 0.5f)
                    active = true

                    fun update(pos: Offset) {
                        val dx = pos.x - center.x
                        val dy = pos.y - center.y
                        val dist = hypot(dx, dy)
                        val clamped = dist.coerceAtMost(radius)
                        val scale = if (dist > 0.001f) clamped / dist else 0f
                        thumbX = (dx * scale) / radius
                        thumbY = (dy * scale) / radius
                        val nextMask = computeWasdMask(thumbX, thumbY)
                        if (nextMask != currentMask) {
                            val prev = currentMask
                            currentMask = nextMask
                            latestCallback(prev, nextMask)
                        }
                    }

                    update(down.position)
                    try {
                        while (true) {
                            val ev = awaitPointerEvent()
                            val change = ev.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (change.changedToUpIgnoreConsumed()) break
                            update(change.position)
                        }
                    } finally {
                        active = false
                        thumbX = 0f
                        thumbY = 0f
                        if (currentMask != 0) {
                            val prev = currentMask
                            currentMask = 0
                            latestCallback(prev, 0)
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size)) {
            val cx = this.size.width * 0.5f
            val cy = this.size.height * 0.5f
            val outerR = this.size.minDimension * 0.47f
            val puckR = outerR * 0.34f
            val travel = outerR - puckR * 0.85f

            drawCircle(
                color = colors.canvas.copy(alpha = (surfaceAlpha * 0.72f).coerceIn(0.2f, 0.62f)),
                radius = outerR,
                center = Offset(cx, cy),
            )
            drawCircle(
                color = if (active) colors.accent.copy(alpha = 0.78f) else colors.hairlineStrong.copy(alpha = 0.6f),
                radius = outerR,
                center = Offset(cx, cy),
                style = Stroke(width = if (active) 1.5.dp.toPx() else 1.dp.toPx()),
            )

            // Directional tick marks (W / S / A / D)
            val tickOffset = outerR * 0.72f
            val activeDot = colors.accent
            val idleDot = colors.textFaint.copy(alpha = 0.45f)
            drawCircle(
                if ((currentMask and WASD_W) !=
                    0
                ) {
                    activeDot
                } else {
                    idleDot
                },
                2.5.dp.toPx(),
                Offset(cx, cy - tickOffset),
            )
            drawCircle(
                if ((currentMask and WASD_S) !=
                    0
                ) {
                    activeDot
                } else {
                    idleDot
                },
                2.5.dp.toPx(),
                Offset(cx, cy + tickOffset),
            )
            drawCircle(
                if ((currentMask and WASD_A) !=
                    0
                ) {
                    activeDot
                } else {
                    idleDot
                },
                2.5.dp.toPx(),
                Offset(cx - tickOffset, cy),
            )
            drawCircle(
                if ((currentMask and WASD_D) !=
                    0
                ) {
                    activeDot
                } else {
                    idleDot
                },
                2.5.dp.toPx(),
                Offset(cx + tickOffset, cy),
            )

            // Thumb puck
            val puckCenter = Offset(cx + thumbX * travel, cy + thumbY * travel)
            drawCircle(
                color = if (active) colors.accent.copy(alpha = 0.35f) else colors.surfaceRaised.copy(alpha = 0.72f),
                radius = puckR,
                center = puckCenter,
            )
            drawCircle(
                color = if (active) colors.accent else colors.hairlineStrong.copy(alpha = 0.8f),
                radius = puckR,
                center = puckCenter,
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }
        if (!active) {
            Text(
                text = "WASD",
                style = Amphora.type.monoSmall,
                color = colors.textFaint,
                fontSize = 10.sp,
            )
        }
    }
}

@Composable
private fun CameraOrbitPad(
    size: Dp,
    surfaceAlpha: Float,
    isChinese: Boolean,
    cameraButton: Int,
    actions: KbmOverlayActions,
) {
    val colors = Amphora.colors
    val view = LocalView.current
    val density = LocalDensity.current.density.coerceAtLeast(1f)
    val latestActions by rememberUpdatedState(actions)
    val latestButton by rememberUpdatedState(cameraButton)
    var active by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)

    DisposableEffect(Unit) {
        onDispose {
            if (active) {
                active = false
                latestActions.onCameraButtonUp(latestButton)
            }
        }
    }

    val fill =
        if (active) {
            colors.accent.copy(alpha = 0.30f)
        } else {
            colors.canvas.copy(alpha = (surfaceAlpha * 0.82f).coerceIn(0.24f, 0.70f))
        }
    val stroke = if (active) colors.accent else colors.hairlineStrong.copy(alpha = 0.68f)

    Box(
        modifier =
        Modifier
            .size(size)
            .clip(shape)
            .background(fill)
            .border(if (active) 1.5.dp else 1.dp, stroke, shape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val btn = latestButton
                    val startMs = down.uptimeMillis
                    var lastPos = down.position
                    var totalDp = 0f
                    var dragging = false
                    var remX = 0f
                    var remY = 0f
                    active = true
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    try {
                        while (true) {
                            val ev = awaitPointerEvent()
                            val change = ev.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (change.changedToUpIgnoreConsumed()) {
                                val elapsed = change.uptimeMillis - startMs
                                if (dragging) {
                                    dragging = false
                                    latestActions.onCameraButtonUp(btn)
                                } else if (elapsed <= 220L && totalDp <= 8f) {
                                    latestActions.onCameraTap(btn)
                                }
                                break
                            }
                            val dxDp = (change.position.x - lastPos.x) / density
                            val dyDp = (change.position.y - lastPos.y) / density
                            lastPos = change.position
                            totalDp += hypot(dxDp, dyDp)
                            if (!dragging && totalDp > 4f) {
                                dragging = true
                                latestActions.onCameraButtonDown(btn)
                            }
                            if (dragging) {
                                val sx = dxDp * CAMERA_ORBIT_SENSITIVITY
                                val sy = dyDp * CAMERA_ORBIT_SENSITIVITY
                                remX = if ((remX >= 0f) == (sx >= 0f)) remX + sx else sx
                                remY = if ((remY >= 0f) == (sy >= 0f)) remY + sy else sy
                                val ix = truncate(remX).toInt()
                                val iy = truncate(remY).toInt()
                                remX -= ix
                                remY -= iy
                                if (ix != 0 || iy != 0) latestActions.onCameraMoveRel(ix, iy)
                            }
                        }
                    } finally {
                        if (dragging) latestActions.onCameraButtonUp(btn)
                        active = false
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = if (isChinese) "转视角" else "Orbit",
                color = if (active) colors.text else colors.text.copy(alpha = 0.9f),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (cameraButton == PointerProtocol.BUTTON_SECONDARY) "RMB" else "MMB",
                style = Amphora.type.monoSmall,
                color = if (active) colors.accent else colors.textFaint,
                fontSize = 9.sp,
            )
        }
    }
}

@Composable
private fun RadialMenuTriggerButton(
    size: Dp,
    surfaceAlpha: Float,
    isChinese: Boolean,
    slots: List<KbmKeyAction>,
    onRadialChanged: (RadialMenuUiState?) -> Unit,
    onCommit: (KbmKeyAction) -> Unit,
) {
    val colors = Amphora.colors
    val view = LocalView.current
    val density = LocalDensity.current.density.coerceAtLeast(1f)
    val latestSlots by rememberUpdatedState(slots)
    val latestChanged by rememberUpdatedState(onRadialChanged)
    val latestCommit by rememberUpdatedState(onCommit)
    var open by remember { mutableStateOf(false) }

    val fill =
        if (open) {
            colors.accent.copy(alpha = 0.34f)
        } else {
            colors.canvas.copy(alpha = (surfaceAlpha * 0.85f).coerceIn(0.24f, 0.72f))
        }
    val stroke = if (open) colors.accent else colors.hairlineStrong.copy(alpha = 0.68f)

    Box(
        modifier =
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(fill)
            .border(if (open) 1.5.dp else 1.dp, stroke, CircleShape)
            .pointerInput(Unit) {
                val dragRadiusPx = RADIAL_DRAG_RADIUS_DP * density
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val origin = down.position
                    val currentSlots = latestSlots
                    var hovered = -1
                    open = true
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    latestChanged(RadialMenuUiState(slots = currentSlots, selectedIndex = -1))
                    try {
                        while (true) {
                            val ev = awaitPointerEvent()
                            val change = ev.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            val nx = ((change.position.x - origin.x) / dragRadiusPx).coerceIn(-1.2f, 1.2f)
                            val ny = ((change.position.y - origin.y) / dragRadiusPx).coerceIn(-1.2f, 1.2f)
                            val next =
                                RadialMenuMath.selectSector(
                                    normX = nx,
                                    normY = ny,
                                    sectorCount = currentSlots.size,
                                    previousIndex = hovered,
                                )
                            if (next != hovered) {
                                hovered = next
                                if (next >= 0) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            if (change.changedToUpIgnoreConsumed()) {
                                if (hovered in currentSlots.indices) {
                                    latestCommit(currentSlots[hovered])
                                }
                                break
                            }
                            latestChanged(
                                RadialMenuUiState(
                                    slots = currentSlots,
                                    selectedIndex = hovered,
                                    normX = nx,
                                    normY = ny,
                                ),
                            )
                        }
                    } finally {
                        open = false
                        latestChanged(null)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (isChinese) "轮盘" else "Wheel",
            color = if (open) colors.accent else colors.text.copy(alpha = 0.9f),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

private fun syncBit(prev: Int, next: Int, bit: Int, vk: Int, actions: KbmOverlayActions) {
    val was = (prev and bit) != 0
    val now = (next and bit) != 0
    if (now && !was) actions.onKeyDown(vk, WASD_SOURCE)
    if (!now && was) actions.onKeyUp(vk, WASD_SOURCE)
}

internal fun computeWasdMask(normX: Float, normY: Float, deadzone: Float = WASD_DEADZONE): Int {
    if (hypot(normX, normY) < deadzone) return 0
    var mask = 0
    if (normY <= -WASD_AXIS_THRESHOLD) mask = mask or WASD_W
    if (normY >= WASD_AXIS_THRESHOLD) mask = mask or WASD_S
    if (normX <= -WASD_AXIS_THRESHOLD) mask = mask or WASD_A
    if (normX >= WASD_AXIS_THRESHOLD) mask = mask or WASD_D
    return mask
}

internal const val WASD_W: Int = 1 shl 0
internal const val WASD_S: Int = 1 shl 1
internal const val WASD_A: Int = 1 shl 2
internal const val WASD_D: Int = 1 shl 3

private const val WASD_SOURCE = "kbm:wasd"
private const val WASD_DEADZONE = 0.24f
private const val WASD_AXIS_THRESHOLD = 0.34f
private const val CAMERA_ORBIT_SENSITIVITY = 2.0f
private const val RADIAL_DRAG_RADIUS_DP = 76f
