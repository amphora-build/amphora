package build.amphora.sdk.internal.session

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import build.amphora.sdk.R
import build.amphora.sdk.internal.window.ModifierLatch
import build.amphora.sdk.internal.window.PointerProtocol
import build.amphora.sdk.internal.window.WinVKey
import build.amphora.ui.theme.Amphora
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.truncate

/** Live state of the shared 8-sector radial wheel rendered in Layer 1 (`SessionHudLayer`). */
internal data class RadialMenuUiState(
    val slots: List<KbmKeyAction>,
    val selectedIndex: Int = -1,
    val normX: Float = 0f,
    val normY: Float = 0f,
    /** Window-space px center of the touch trigger; `null` (physical gamepad `LB`) centers the wheel. */
    val anchor: Offset? = null,
    /** Window-space px left edge of the right KBM dock, so a touch-anchored wheel never slides under it. */
    val avoidLeftPx: Float? = null,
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
 *
 * A concentric instrument on the [VirtualGamepadOverlay] 72-unit grid: the floating WASD
 * stick, crowned by a segmented thumb-arc bank (`SHIFT` · `CTRL` · preset primary) whose
 * sectors share the radial wheel's geometry. Each sector hit-tests by its own shape, so
 * neighbours never steal touches and the dock box stays compact (≈ 24u × 26u).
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
    val u = rememberOverlayUnitDp(scaleFactor)
    val palette = rememberOverlayPalette(surfaceAlpha)
    val latestActions by rememberUpdatedState(actions)
    val frame = rememberDockFrame(u, LEFT_DOCK_W_U, LEFT_DOCK_H_U, fromEnd = false)

    DisposableEffect(preset.id) {
        onDispose { latestActions.onReleaseOverlay() }
    }

    Box(
        modifier =
        Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(start = DOCK_EDGE_PAD.dp, bottom = DOCK_BOTTOM_PAD.dp)
            .size(width = (LEFT_DOCK_W_U * u).dp, height = (LEFT_DOCK_H_U * u).dp),
    ) {
        val bank = BankGeometry(frame.point(LEFT_CX, LEFT_CY), LEFT_BANK_IN_U, LEFT_BANK_OUT_U)
        val spans = bankSpans(LEFT_BANK_FROM_DEG, LEFT_BANK_TO_DEG, 3)
        BankShade(frame, bank, spans, palette)
        WasdStick(
            unitDp = u,
            palette = palette,
            modifier = Modifier.discSlot(bank.center, LEFT_STICK_TOUCH_U * frame.unitPx),
            onMaskChanged = { prev, next ->
                syncBit(prev, next, WASD_W, WinVKey.VK_W, latestActions)
                syncBit(prev, next, WASD_S, WinVKey.VK_S, latestActions)
                syncBit(prev, next, WASD_A, WinVKey.VK_A, latestActions)
                syncBit(prev, next, WASD_D, WinVKey.VK_D, latestActions)
            },
        )
        LatchSegment(
            frame = frame,
            bank = bank,
            span = spans[0],
            label = "Shift",
            latch = modifierLatches[WinVKey.VK_LSHIFT] ?: ModifierLatch.Off,
            unitDp = u,
            palette = palette,
            onTap = { latestActions.onCycleModifier(WinVKey.VK_LSHIFT) },
        )
        LatchSegment(
            frame = frame,
            bank = bank,
            span = spans[1],
            label = "Ctrl",
            latch = modifierLatches[WinVKey.VK_LCONTROL] ?: ModifierLatch.Off,
            unitDp = u,
            palette = palette,
            onTap = { latestActions.onCycleModifier(WinVKey.VK_LCONTROL) },
        )
        ActionSegment(
            frame = frame,
            bank = bank,
            span = spans[2],
            action = preset.leftPrimary,
            isChinese = isChinese,
            unitDp = u,
            palette = palette,
            sourceTag = "kbm:leftPrimary",
            actions = latestActions,
        )
    }
}

/**
 * Self-sized bottom-end KBM dock: a circular camera trackball (`MMB/RMB + REL_MOVE`) at the
 * natural right-thumb rest, wrapped by a 5-sector thumb-arc bank running from the screen edge
 * (upper right) round to the inner side: quick keys first, the 8-sector Radial Menu trigger
 * last. One concentric shape family, edges aligned by construction.
 */
@Composable
internal fun VirtualKbmRightDock(
    preset: KbmPreset,
    scaleFactor: Float,
    surfaceAlpha: Float,
    actions: KbmOverlayActions,
) {
    val isChinese = remember { Locale.getDefault().language.startsWith("zh", ignoreCase = true) }
    val u = rememberOverlayUnitDp(scaleFactor)
    val palette = rememberOverlayPalette(surfaceAlpha)
    val latestActions by rememberUpdatedState(actions)
    val latestPreset by rememberUpdatedState(preset)
    val frame = rememberDockFrame(u, RIGHT_DOCK_W_U, RIGHT_DOCK_H_U, fromEnd = true)
    var dockLeftPx by remember { mutableStateOf<Float?>(null) }

    DisposableEffect(preset.id) {
        onDispose {
            latestActions.onRadialChanged(null)
            latestActions.onReleaseOverlay()
        }
    }

    Box(
        modifier =
        Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(end = DOCK_EDGE_PAD.dp, bottom = DOCK_BOTTOM_PAD.dp)
            .size(width = (RIGHT_DOCK_W_U * u).dp, height = (RIGHT_DOCK_H_U * u).dp)
            .onGloballyPositioned { dockLeftPx = it.boundsInWindow().left },
    ) {
        val bank = BankGeometry(frame.point(RIGHT_CX, RIGHT_CY), RIGHT_BANK_IN_U, RIGHT_BANK_OUT_U)
        val spans = bankSpans(RIGHT_BANK_FROM_DEG, RIGHT_BANK_TO_DEG, RIGHT_BANK_SLOTS.size + 1)
        BankShade(frame, bank, spans, palette)
        CameraTrackball(
            unitDp = u,
            palette = palette,
            cameraButton = latestPreset.cameraDragButton,
            actions = latestActions,
            modifier = Modifier.discSlot(bank.center, RIGHT_BALL_TOUCH_U * frame.unitPx),
        )
        RIGHT_BANK_SLOTS.forEachIndexed { sector, quickIdx ->
            val act = preset.rightQuickKeys.getOrNull(quickIdx) ?: return@forEachIndexed
            ActionSegment(
                frame = frame,
                bank = bank,
                span = spans[sector],
                action = act,
                isChinese = isChinese,
                unitDp = u,
                palette = palette,
                sourceTag = "kbm:quick:$quickIdx",
                actions = latestActions,
            )
        }
        WheelSegment(
            frame = frame,
            bank = bank,
            span = spans.last(),
            unitDp = u,
            palette = palette,
            slots = latestPreset.radialSlots,
            avoidLeftPx = { dockLeftPx },
            onRadialChanged = { latestActions.onRadialChanged(it) },
            onCommit = { action -> latestActions.onTapCombo(action.vkeys) },
        )
    }
}

/**
 * Full-screen non-interactive 8-sector Radial Menu wheel rendered inside Layer 1
 * (`SessionHudLayer` / `TouchPassthroughLayout`) so it never clips at dock boundaries and
 * serves both touchscreen radial drag and physical gamepad `LB` + left-stick selection.
 *
 * Touch-opened wheels float up-left of the trigger (clear of the thumb and the right dock);
 * gamepad-opened wheels center on screen. Segments are separate glass arcs with parallel
 * gaps; the hovered one pops outward, the hub echoes the pending command, and release
 * flashes the committed segment before the wheel fades.
 */
@Composable
internal fun RadialMenuWheelOverlay(state: RadialMenuUiState?, modifier: Modifier = Modifier) {
    val retained = remember { arrayOfNulls<RadialMenuUiState>(1) }
    if (state != null) retained[0] = state
    val shown = state ?: retained[0]
    val committed = state == null && shown != null && shown.selectedIndex in shown.slots.indices
    val appear by animateFloatAsState(
        targetValue = if (state != null) 1f else 0f,
        animationSpec =
        tween(
            durationMillis =
            when {
                state != null -> 150
                committed -> 220
                else -> 120
            },
            easing = FastOutSlowInEasing,
        ),
        label = "wheelAppear",
    )
    val flash by animateFloatAsState(
        targetValue = if (committed) 1f else 0f,
        animationSpec = tween(if (committed) 70 else 0),
        label = "wheelFlash",
    )
    if (shown == null || (state == null && appear <= 0.001f)) return

    val isChinese = remember { Locale.getDefault().language.startsWith("zh", ignoreCase = true) }
    val colors = Amphora.colors
    val palette = rememberOverlayPalette(WHEEL_PALETTE_ALPHA)
    val count = shown.slots.size.coerceAtLeast(1)
    val pops = ArrayList<State<Float>>(count)
    for (i in 0 until count) {
        key(i) {
            pops +=
                animateFloatAsState(
                    targetValue = if (i == shown.selectedIndex) 1f else 0f,
                    animationSpec = spring(dampingRatio = 0.66f, stiffness = 760f),
                    label = "wheelPop",
                )
        }
    }
    var origin by remember { mutableStateOf(Offset.Zero) }

    BoxWithConstraints(modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInWindow() }) {
        val density = LocalDensity.current
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val reach = with(density) { (WHEEL_OUTER_DP + WHEEL_POP_DP + 4f).dp.toPx() }
        val margin = with(density) { 12.dp.toPx() }
        val dockClearance = with(density) { WHEEL_DOCK_CLEARANCE_DP.dp.toPx() }
        val boxPx = with(density) { WHEEL_BOX_DP.dp.toPx() }
        val anchor = shown.anchor
        var cx: Float
        var cy: Float
        if (anchor == null) {
            cx = wPx * 0.5f
            cy = hPx * 0.5f
        } else {
            cx = anchor.x - origin.x - reach * 1.16f
            cy = anchor.y - origin.y - reach * 1.12f
            shown.avoidLeftPx?.let { left -> cx = min(cx, left - origin.x - reach - dockClearance) }
        }
        cx = cx.coerceIn(reach + margin, max(reach + margin, wPx - reach - margin))
        cy = cy.coerceIn(reach + margin, max(reach + margin, hPx - reach - margin))

        Box(
            modifier =
            Modifier
                .offset { IntOffset((cx - boxPx * 0.5f).roundToInt(), (cy - boxPx * 0.5f).roundToInt()) }
                .size(WHEEL_BOX_DP.dp)
                .graphicsLayer {
                    val p = appear.coerceIn(0f, 1f)
                    alpha = p
                    val s = if (committed) 1f + 0.035f * (1f - p) else 0.9f + 0.1f * p
                    scaleX = s
                    scaleY = s
                },
            contentAlignment = Alignment.Center,
        ) {
            val sectorPath = remember { Path() }
            Canvas(Modifier.fillMaxSize()) {
                drawWheel(
                    state = shown,
                    count = count,
                    pops = pops,
                    flash = flash,
                    path = sectorPath,
                    canvasColor = colors.canvas,
                    sunken = colors.surfaceSunken,
                    raised = colors.surfaceRaised,
                    hubBottom = colors.surface,
                    text = colors.text,
                    accent = colors.accent,
                )
            }

            val midRadiusDp = (WHEEL_OUTER_DP + WHEEL_INNER_DP) * 0.5f
            val anySelected = shown.selectedIndex in shown.slots.indices
            shown.slots.forEachIndexed { index, slot ->
                val p = pops.getOrNull(index)?.value ?: 0f
                val active = index == shown.selectedIndex
                val angle = (index * (360.0 / count) - 90.0) * PI / 180.0
                val radiusPx = with(density) { (midRadiusDp + WHEEL_POP_DP * p).dp.toPx() }
                val label = slot.label(isChinese)
                Column(
                    modifier =
                    Modifier
                        .offset {
                            IntOffset(
                                (cos(angle) * radiusPx).roundToInt(),
                                (sin(angle) * radiusPx).roundToInt(),
                            )
                        }
                        .graphicsLayer {
                            val s = 1f + 0.07f * p
                            scaleX = s
                            scaleY = s
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = label,
                        style =
                        overlayLabelStyle(
                            fitLabelDp(label, WHEEL_LABEL_MAX_W_DP, 13.5f, 9.5f),
                            if (active) FontWeight.SemiBold else FontWeight.Medium,
                            palette.textShadow,
                        ),
                        color =
                        when {
                            active -> colors.text
                            anySelected -> colors.textMuted.copy(alpha = 0.78f)
                            else -> colors.text.copy(alpha = 0.9f)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                    )
                    if (slot.keyHint != label) {
                        Spacer(Modifier.height(3.dp))
                        KeyBadge(text = slot.keyHint, unitDp = WHEEL_BADGE_UNIT, palette = palette, active = active)
                    }
                }
            }

            val hovered = shown.slots.getOrNull(shown.selectedIndex)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (hovered != null) {
                    val label = hovered.label(isChinese)
                    Text(
                        text = label,
                        style = overlayLabelStyle(
                            fitLabelDp(label, WHEEL_HUB_MAX_W_DP, 15f, 10f),
                            FontWeight.SemiBold,
                            palette.textShadow,
                        ),
                        color = colors.text,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(3.dp))
                    KeyBadge(text = hovered.keyHint, unitDp = WHEEL_BADGE_UNIT, palette = palette, active = true)
                } else {
                    Text(
                        text = stringResource(R.string.amphora_kbm_wheel_cancel),
                        style = overlayLabelStyle(10.5f, FontWeight.Medium, palette.textShadow),
                        color = colors.textMuted,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawWheel(
    state: RadialMenuUiState,
    count: Int,
    pops: List<State<Float>>,
    flash: Float,
    path: Path,
    canvasColor: Color,
    sunken: Color,
    raised: Color,
    hubBottom: Color,
    text: Color,
    accent: Color,
) {
    val c = center
    val rOut = WHEEL_OUTER_DP.dp.toPx()
    val rIn = WHEEL_INNER_DP.dp.toPx()
    val gap = WHEEL_GAP_DP.dp.toPx()
    val popPx = WHEEL_POP_DP.dp.toPx()

    val scrimR = rOut + 46.dp.toPx()
    drawCircle(
        brush =
        Brush.radialGradient(
            0f to canvasColor.copy(alpha = 0.46f),
            (rOut / scrimR) to canvasColor.copy(alpha = 0.28f),
            1f to Color.Transparent,
            center = c,
            radius = scrimR,
        ),
        radius = scrimR,
        center = c,
    )

    val sweep = 360f / count
    val innerStop = rIn / rOut
    for (i in 0 until count) {
        val selected = i == state.selectedIndex
        val p = pops.getOrNull(i)?.value ?: 0f
        val mid = i * sweep - 90f
        val rad = mid * (PI / 180.0)
        val sc = c + Offset(cos(rad).toFloat() * popPx * p, sin(rad).toFloat() * popPx * p)
        path.annularSector(sc, rIn, rOut, mid - sweep * 0.5f, sweep, gap)
        val fill =
            if (selected) {
                Brush.radialGradient(
                    innerStop to accent.copy(alpha = 0.16f + 0.30f * flash),
                    1f to accent.copy(alpha = 0.42f + 0.40f * flash),
                    center = sc,
                    radius = rOut,
                )
            } else {
                Brush.radialGradient(
                    innerStop to sunken.copy(alpha = 0.84f),
                    1f to raised.copy(alpha = 0.90f),
                    center = sc,
                    radius = rOut,
                )
            }
        drawPath(path, fill)
        drawPath(
            path,
            color = if (selected) accent.copy(alpha = 0.9f) else text.copy(alpha = 0.10f),
            style = Stroke(width = (if (selected) 1.25.dp else 1.dp).toPx(), join = StrokeJoin.Round),
        )
        if (selected) {
            val edgeR = rOut + 3.dp.toPx()
            val trim = (gap / edgeR) * (180f / PI.toFloat()) + 4f
            drawArc(
                color = accent,
                startAngle = mid - sweep * 0.5f + trim,
                sweepAngle = sweep - trim * 2f,
                useCenter = false,
                topLeft = sc - Offset(edgeR, edgeR),
                size = Size(edgeR * 2f, edgeR * 2f),
                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }

    val hubR = rIn - 9.dp.toPx()
    drawCircle(
        brush =
        Brush.verticalGradient(
            listOf(raised.copy(alpha = 0.97f), hubBottom.copy(alpha = 0.97f)),
            startY = c.y - hubR,
            endY = c.y + hubR,
        ),
        radius = hubR,
        center = c,
    )
    drawCircle(
        color = if (state.selectedIndex >= 0) accent.copy(alpha = 0.55f) else text.copy(alpha = 0.12f),
        radius = hubR,
        center = c,
        style = Stroke(width = 1.dp.toPx()),
    )

    val mag = hypot(state.normX, state.normY)
    if (mag > 0.04f) {
        val deg = (atan2(state.normY, state.normX) * (180f / PI.toFloat()))
        val strength = (mag / RadialMenuMath.DEFAULT_DEADZONE).coerceIn(0f, 1f)
        val ringR = rIn - 4.dp.toPx()
        drawArc(
            color = accent.copy(alpha = 0.30f + 0.65f * strength),
            startAngle = deg - 18f,
            sweepAngle = 36f,
            useCenter = false,
            topLeft = c - Offset(ringR, ringR),
            size = Size(ringR * 2f, ringR * 2f),
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

/** Annular sector with parallel-sided gaps of [gapPx] between neighbours. */
private fun Path.annularSector(c: Offset, rIn: Float, rOut: Float, startDeg: Float, sweepDeg: Float, gapPx: Float) {
    reset()
    val gOut = (gapPx * 0.5f / rOut) * (180f / PI.toFloat())
    val gIn = (gapPx * 0.5f / rIn) * (180f / PI.toFloat())
    arcTo(Rect(c, rOut), startDeg + gOut, sweepDeg - gOut * 2f, forceMoveTo = true)
    arcTo(Rect(c, rIn), startDeg + sweepDeg - gIn, -(sweepDeg - gIn * 2f), forceMoveTo = false)
    close()
}

/**
 * Dock-local frame: grid units measured from the dock's bottom edge and its docked side, and
 * dock angles (0° = 12 o'clock, positive away from the docked edge toward screen center).
 */
@Immutable
private data class DockFrame(val unitPx: Float, val widthPx: Float, val heightPx: Float, val fromEnd: Boolean) {
    fun point(xU: Float, yU: Float): Offset =
        Offset(if (fromEnd) widthPx - xU * unitPx else xU * unitPx, heightPx - yU * unitPx)

    /** Compose arc angle (0° = 3 o'clock, clockwise) for a dock angle. */
    fun arcDeg(theta: Float): Float = if (fromEnd) -90f - theta else theta - 90f

    fun along(center: Offset, theta: Float, radiusPx: Float): Offset {
        val rad = arcDeg(theta) * (PI / 180.0)
        return center + Offset(cos(rad).toFloat() * radiusPx, sin(rad).toFloat() * radiusPx)
    }
}

@Composable
private fun rememberDockFrame(unitDp: Float, widthU: Float, heightU: Float, fromEnd: Boolean): DockFrame {
    val density = LocalDensity.current.density
    return remember(unitDp, density, widthU, heightU, fromEnd) {
        val unitPx = unitDp * density
        DockFrame(unitPx, widthU * unitPx, heightU * unitPx, fromEnd)
    }
}

@Immutable
private data class BankGeometry(val center: Offset, val innerU: Float, val outerU: Float)

@Immutable
private data class BankSpan(val fromDeg: Float, val toDeg: Float)

private fun bankSpans(fromDeg: Float, toDeg: Float, count: Int): List<BankSpan> {
    val step = (toDeg - fromDeg) / count
    return List(count) { BankSpan(fromDeg + step * it, fromDeg + step * (it + 1)) }
}

private fun DockFrame.sectorPath(path: Path, bank: BankGeometry, span: BankSpan, gapPx: Float) {
    val a1 = arcDeg(span.fromDeg)
    val a2 = arcDeg(span.toDeg)
    path.annularSector(bank.center, bank.innerU * unitPx, bank.outerU * unitPx, min(a1, a2), abs(a2 - a1), gapPx)
}

/** Non-interactive dark shade halo under every bank sector (sectors clip their own content). */
@Composable
private fun BankShade(frame: DockFrame, bank: BankGeometry, spans: List<BankSpan>, palette: OverlayPalette) {
    val path = remember { Path() }
    Canvas(Modifier.fillMaxSize()) {
        val gap = BANK_GAP_DP.dp.toPx()
        val stroke = Stroke(width = 3.dp.toPx(), join = StrokeJoin.Round)
        for (span in spans) {
            frame.sectorPath(path, bank, span, gap)
            drawPath(path, palette.shade, style = stroke)
        }
    }
}

/** Square slot centered on [center] (px) with side `2 × radiusPx`, hit-testing as a circle. */
@Composable
private fun Modifier.discSlot(center: Offset, radiusPx: Float): Modifier {
    val side = with(LocalDensity.current) { (radiusPx * 2f).toDp() }
    return this
        .offset { IntOffset((center.x - radiusPx).roundToInt(), (center.y - radiusPx).roundToInt()) }
        .size(side)
        .clip(CircleShape)
}

/** Lays out its child centered on [p] (px) inside a full-size parent. */
private fun Modifier.centerAt(p: Offset): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    layout(constraints.maxWidth, constraints.maxHeight) {
        placeable.place((p.x - placeable.width / 2f).roundToInt(), (p.y - placeable.height / 2f).roundToInt())
    }
}

/**
 * One bank sector: a full-dock box clipped (and therefore hit-tested) to its annular sector,
 * filled with the radial glass gradient shared with the wheel, label centered on its centroid,
 * pressing it insets the sector toward its own centroid.
 */
@Composable
private fun BankSegment(
    frame: DockFrame,
    bank: BankGeometry,
    span: BankSpan,
    palette: OverlayPalette,
    tone: KeyTone,
    pressed: Boolean,
    gestureKey: Any?,
    gesture: suspend PointerInputScope.() -> Unit,
    onCentroidInWindow: ((Offset) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val gapPx = with(LocalDensity.current) { BANK_GAP_DP.dp.toPx() }
    val shape =
        remember(frame, bank, span, gapPx) {
            GenericShape { _, _ -> frame.sectorPath(this, bank, span, gapPx) }
        }
    val centroid =
        frame.along(
            bank.center,
            (span.fromDeg + span.toDeg) * 0.5f,
            (bank.innerU + bank.outerU) * 0.5f * frame.unitPx,
        )
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = if (pressed) spring(stiffness = 3000f) else spring(dampingRatio = 0.62f, stiffness = 900f),
        label = "bankPress",
    )
    val latestCentroidCb by rememberUpdatedState(onCentroidInWindow)

    Box(
        modifier =
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords -> latestCentroidCb?.invoke(coords.positionInWindow() + centroid) }
            .graphicsLayer {
                this.shape = shape
                clip = true
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(centroid.x / size.width, centroid.y / size.height)
            }
            .drawWithCache {
                val path = Path().also { frame.sectorPath(it, bank, span, gapPx) }
                val t = palette.tone(tone)
                val outerPx = bank.outerU * frame.unitPx
                val stop = (bank.innerU / bank.outerU).coerceIn(0f, 0.98f)
                val fill =
                    Brush.radialGradient(stop to t.fillShade, 1f to t.fillLit, center = bank.center, radius = outerPx)
                val rim =
                    Brush.radialGradient(stop to t.rimShade, 1f to t.rimLit, center = bank.center, radius = outerPx)
                val rimStroke = Stroke(
                    width = (
                        if (tone ==
                            KeyTone.Idle
                        ) {
                            2.dp
                        } else {
                            2.5.dp
                        }
                        ).toPx(),
                    join = StrokeJoin.Round,
                )
                onDrawBehind {
                    drawPath(path, fill)
                    drawPath(path, rim, style = rimStroke)
                }
            }
            .pointerInput(gestureKey, block = gesture),
    ) {
        Box(Modifier.centerAt(centroid)) { content() }
    }
}

@Composable
private fun LatchSegment(
    frame: DockFrame,
    bank: BankGeometry,
    span: BankSpan,
    label: String,
    latch: ModifierLatch,
    unitDp: Float,
    palette: OverlayPalette,
    onTap: () -> Unit,
) {
    val view = LocalView.current
    val latestTap by rememberUpdatedState(onTap)
    var pressed by remember { mutableStateOf(false) }
    val tone =
        when {
            latch == ModifierLatch.Locked -> KeyTone.Solid
            pressed -> KeyTone.Pressed
            latch == ModifierLatch.Once -> KeyTone.Armed
            else -> KeyTone.Idle
        }

    BankSegment(
        frame = frame,
        bank = bank,
        span = span,
        palette = palette,
        tone = tone,
        pressed = pressed,
        gestureKey = Unit,
        gesture = {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                pressed = true
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                latestTap()
                try {
                    while (true) {
                        val ev = awaitPointerEvent()
                        val change = ev.changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (change.changedToUpIgnoreConsumed()) break
                    }
                } finally {
                    pressed = false
                }
            }
        },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (latch == ModifierLatch.Locked) LockGlyph(color = palette.onAccent, sizeDp = unitDp * 1.15f)
                Text(
                    text = label.uppercase(Locale.ROOT),
                    style = overlayMonoStyle(unitDp * 1.22f).copy(letterSpacing = 0.08.em),
                    color =
                    when (latch) {
                        ModifierLatch.Locked -> palette.onAccent
                        ModifierLatch.Once -> palette.accent
                        ModifierLatch.Off -> palette.label
                    },
                    maxLines = 1,
                )
            }
            if (latch != ModifierLatch.Locked) {
                Spacer(Modifier.height((unitDp * 0.55f).dp))
                Box(
                    Modifier
                        .size(width = (unitDp * 2.2f).dp, height = 2.5.dp)
                        .clip(CircleShape)
                        .background(
                            when (latch) {
                                ModifierLatch.Off -> palette.tick
                                ModifierLatch.Once -> palette.accent
                                ModifierLatch.Locked -> palette.onAccent
                            },
                        ),
                )
            }
        }
    }
}

@Composable
private fun LockGlyph(color: Color, sizeDp: Float) {
    Canvas(Modifier.size(sizeDp.dp)) {
        val w = size.width
        val h = size.height
        val stroke = (w * 0.14f).coerceAtLeast(1.dp.toPx())
        drawArc(
            color = color,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.26f, h * 0.06f),
            size = Size(w * 0.48f, h * 0.62f),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.14f, h * 0.42f),
            size = Size(w * 0.72f, h * 0.54f),
            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
        )
    }
}

@Composable
private fun ActionSegment(
    frame: DockFrame,
    bank: BankGeometry,
    span: BankSpan,
    action: KbmKeyAction,
    isChinese: Boolean,
    unitDp: Float,
    palette: OverlayPalette,
    sourceTag: String,
    actions: KbmOverlayActions,
) {
    val view = LocalView.current
    var pressed by remember { mutableStateOf(false) }
    val latestAction by rememberUpdatedState(action)
    val latestCallbacks by rememberUpdatedState(actions)

    DisposableEffect(sourceTag) {
        onDispose {
            if (pressed) {
                pressed = false
                latestCallbacks.onComboUp(latestAction.vkeys, sourceTag)
            }
        }
    }

    BankSegment(
        frame = frame,
        bank = bank,
        span = span,
        palette = palette,
        tone = if (pressed) KeyTone.Pressed else KeyTone.Idle,
        pressed = pressed,
        gestureKey = sourceTag,
        gesture = {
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
    ) {
        val label = action.label(isChinese)
        val maxW = sectorLabelWidthDp(bank, span, unitDp)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = label,
                style =
                overlayLabelStyle(
                    fitLabelDp(label, maxW, unitDp * 1.42f, unitDp * 0.98f),
                    FontWeight.SemiBold,
                    palette.textShadow,
                ),
                color = if (pressed) Amphora.colors.text else palette.label,
                maxLines = 1,
                overflow = TextOverflow.Clip,
            )
            if (action.keyHint != label) {
                Spacer(Modifier.height((unitDp * 0.3f).dp))
                KeyBadge(text = action.keyHint, unitDp = unitDp, palette = palette, active = pressed)
            }
        }
    }
}

/** Usable label width (dp) at a sector's mid radius, leaving breathing room at its gaps. */
private fun sectorLabelWidthDp(bank: BankGeometry, span: BankSpan, unitDp: Float): Float {
    val mid = (bank.innerU + bank.outerU) * 0.5f * unitDp
    val chord = 2f * mid * sin(abs(span.toDeg - span.fromDeg) * 0.5f * (PI.toFloat() / 180f))
    return chord * 0.78f
}

/**
 * Floating-origin WASD stick drawn like [VirtualGamepadOverlay]'s analog sticks: the base
 * re-centers under the first touch (within [STICK_SHIFT_FRAC] of the box), engraved `W A S D` legends ride
 * the ring and light with their arc segment while that key is held.
 */
@Composable
private fun WasdStick(
    unitDp: Float,
    palette: OverlayPalette,
    modifier: Modifier,
    onMaskChanged: (prevMask: Int, nextMask: Int) -> Unit,
) {
    val colors = Amphora.colors
    val latestCallback by rememberUpdatedState(onMaskChanged)
    var active by remember { mutableStateOf(false) }
    var originOffset by remember { mutableStateOf(Offset.Zero) }
    var knob by remember { mutableStateOf(Offset.Zero) }
    var currentMask by remember { mutableIntStateOf(0) }
    val measurer = rememberTextMeasurer()
    val legendStyle = overlayMonoStyle(unitDp * 1.15f, shadow = palette.textShadow)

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
        modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                val center = Offset(size.width * 0.5f, size.height * 0.5f)
                val maxTravel = (size.width * STICK_TRAVEL_FRAC).coerceAtLeast(1f)
                val maxShift = size.width * STICK_SHIFT_FRAC
                val shift = down.position - center
                val dist = hypot(shift.x, shift.y)
                val origin = if (dist > maxShift && dist > 0f) center + shift * (maxShift / dist) else down.position
                originOffset = origin - center
                active = true

                fun update(pos: Offset) {
                    val d = pos - origin
                    val len = hypot(d.x, d.y)
                    val clamped = if (len > maxTravel && len > 0f) d * (maxTravel / len) else d
                    knob = clamped
                    val nextMask = computeWasdMask(clamped.x / maxTravel, clamped.y / maxTravel)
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
                    knob = Offset.Zero
                    originOffset = Offset.Zero
                    if (currentMask != 0) {
                        val prev = currentMask
                        currentMask = 0
                        latestCallback(prev, 0)
                    }
                }
            }
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val base = center + originOffset
            val outerR = size.minDimension * STICK_RING_FRAC
            val knobR = size.minDimension * STICK_KNOB_FRAC
            drawDisc(base, outerR, palette, active, colors.accent)

            val legendR = outerR * 0.70f
            val arcR = outerR - 4.dp.toPx()
            val legends = listOf(WASD_W to -90f, WASD_D to 0f, WASD_S to 90f, WASD_A to 180f)
            for ((bit, deg) in legends) {
                val lit = (currentMask and bit) != 0
                val rad = deg * (PI / 180.0)
                if (lit) {
                    drawArc(
                        color = colors.accent,
                        startAngle = deg - 28f,
                        sweepAngle = 56f,
                        useCenter = false,
                        topLeft = base - Offset(arcR, arcR),
                        size = Size(arcR * 2f, arcR * 2f),
                        style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
                val letter =
                    when (bit) {
                        WASD_W -> "W"
                        WASD_D -> "D"
                        WASD_S -> "S"
                        else -> "A"
                    }
                val layout = measurer.measure(letter, legendStyle)
                val p = base + Offset(cos(rad).toFloat() * legendR, sin(rad).toFloat() * legendR)
                drawText(
                    textLayoutResult = layout,
                    color = if (lit) {
                        colors.accent
                    } else {
                        palette.label.copy(
                            alpha = (palette.label.alpha * 0.92f).coerceIn(0.68f, 0.95f),
                        )
                    },
                    topLeft = p - Offset(layout.size.width * 0.5f, layout.size.height * 0.5f),
                )
            }

            val knobCenter = base + knob
            if (active) {
                drawCircle(color = colors.accent.copy(alpha = 0.22f), radius = knobR * 1.32f, center = knobCenter)
            }
            drawCircle(
                brush =
                Brush.verticalGradient(
                    if (active) {
                        listOf(colors.accent.copy(alpha = 0.55f), colors.accent.copy(alpha = 0.32f))
                    } else {
                        listOf(
                            colors.surfaceRaised.copy(alpha = (palette.fillTop.alpha + 0.2f).coerceAtMost(0.95f)),
                            colors.surface.copy(alpha = (palette.fillBottom.alpha + 0.12f).coerceAtMost(0.95f)),
                        )
                    },
                    startY = knobCenter.y - knobR,
                    endY = knobCenter.y + knobR,
                ),
                radius = knobR,
                center = knobCenter,
            )
            drawCircle(
                color = if (active) colors.accent else palette.rimTop,
                radius = knobR,
                center = knobCenter,
                style = Stroke(width = 1.25.dp.toPx()),
            )
        }
    }
}

/** Gradient disc with dual rim shared by the stick base and the camera trackball. */
private fun DrawScope.drawDisc(c: Offset, r: Float, palette: OverlayPalette, active: Boolean, accent: Color) {
    drawCircle(color = palette.shade, radius = r, center = c, style = Stroke(width = 2.5.dp.toPx()))
    drawCircle(
        brush = Brush.verticalGradient(listOf(palette.fillTop, palette.fillBottom), startY = c.y - r, endY = c.y + r),
        radius = r,
        center = c,
    )
    drawCircle(
        brush =
        Brush.verticalGradient(
            if (active) listOf(accent, accent.copy(alpha = 0.55f)) else listOf(palette.rimTop, palette.rimBottom),
            startY = c.y - r,
            endY = c.y + r,
        ),
        radius = r,
        center = c,
        style = Stroke(width = (if (active) 1.5.dp else 1.dp).toPx()),
    )
}

/**
 * Circular camera trackball: drag holds the preset's camera button and streams
 * `REL_MOVE` (orbit for `MMB`, map pan for `RMB`); a short tap clicks that button.
 */
@Composable
private fun CameraTrackball(
    unitDp: Float,
    palette: OverlayPalette,
    cameraButton: Int,
    actions: KbmOverlayActions,
    modifier: Modifier,
) {
    val colors = Amphora.colors
    val view = LocalView.current
    val density = LocalDensity.current.density.coerceAtLeast(1f)
    val latestActions by rememberUpdatedState(actions)
    val latestButton by rememberUpdatedState(cameraButton)
    var active by remember { mutableStateOf(false) }
    var downAt by remember { mutableStateOf(Offset.Unspecified) }
    var fingerAt by remember { mutableStateOf(Offset.Unspecified) }
    var spin by remember { mutableFloatStateOf(0f) }
    val pan = cameraButton == PointerProtocol.BUTTON_SECONDARY

    DisposableEffect(Unit) {
        onDispose {
            if (active) {
                active = false
                latestActions.onCameraButtonUp(latestButton)
            }
        }
    }

    Box(
        modifier =
        modifier.pointerInput(Unit) {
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
                downAt = down.position
                fingerAt = down.position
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
                        fingerAt = change.position
                        spin += dxDp * 1.6f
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
                    downAt = Offset.Unspecified
                    fingerAt = Offset.Unspecified
                }
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val c = center
            val r = size.minDimension * BALL_RING_FRAC
            drawDisc(c, r, palette, active, colors.accent)
            val grip = if (active) colors.accent.copy(alpha = 0.35f) else palette.tick
            drawCircle(color = grip, radius = r * 0.74f, center = c, style = Stroke(width = 1.dp.toPx()))

            val tickIn = r * 0.82f
            val tickOut = r * 0.92f
            for (i in 0 until 24) {
                val deg = i * 15f + spin
                val rad = deg * (PI / 180.0)
                val major = i % 6 == 0
                val dir = Offset(cos(rad).toFloat(), sin(rad).toFloat())
                drawLine(
                    color = if (major) grip.copy(alpha = (grip.alpha * 1.8f).coerceAtMost(1f)) else grip,
                    start = c + dir * (if (major) tickIn - 2.dp.toPx() else tickIn),
                    end = c + dir * tickOut,
                    strokeWidth = (if (major) 1.5.dp else 1.dp).toPx(),
                    cap = StrokeCap.Round,
                )
            }

            val glyphC = c - Offset(0f, r * 0.30f)
            val glyphR = r * 0.22f
            val glyphColor = if (active) colors.accent else palette.label
            if (pan) drawPanGlyph(glyphC, glyphR, glyphColor) else drawOrbitGlyph(glyphC, glyphR, glyphColor)

            if (downAt.isSpecified && fingerAt.isSpecified) {
                val v = fingerAt - downAt
                val len = hypot(v.x, v.y)
                val maxLen = r * 0.7f
                val vec = if (len > maxLen && len > 0f) v * (maxLen / len) else v
                drawLine(
                    color = colors.accent.copy(alpha = 0.75f),
                    start = c,
                    end = c + vec,
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawCircle(color = colors.accent, radius = 4.dp.toPx(), center = c + vec)
            }
        }
        Column(
            modifier = Modifier.offset(y = (RIGHT_BALL_TOUCH_U * 2f * unitDp * 0.14f).dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(if (pan) R.string.amphora_kbm_pan else R.string.amphora_kbm_orbit),
                style = overlayLabelStyle(unitDp * 1.3f, FontWeight.SemiBold, palette.textShadow),
                color = if (active) colors.text else palette.label,
                maxLines = 1,
            )
            Spacer(Modifier.height((unitDp * 0.3f).dp))
            KeyBadge(text = if (pan) "RMB" else "MMB", unitDp = unitDp, palette = palette, active = active)
        }
    }
}

private fun DrawScope.drawOrbitGlyph(c: Offset, r: Float, color: Color) {
    val stroke = Stroke(width = 1.75.dp.toPx(), cap = StrokeCap.Round)
    val box = Size(r * 2f, r * 2f)
    val tl = c - Offset(r, r)
    drawArc(color, startAngle = 200f, sweepAngle = 120f, useCenter = false, topLeft = tl, size = box, style = stroke)
    drawArc(color, startAngle = 20f, sweepAngle = 120f, useCenter = false, topLeft = tl, size = box, style = stroke)
    fun head(deg: Float, clockwise: Boolean) {
        val rad = deg * (PI / 180.0)
        val p = c + Offset(cos(rad).toFloat() * r, sin(rad).toFloat() * r)
        val tangent = (deg + if (clockwise) 90f else -90f) * (PI / 180.0)
        val t = Offset(cos(tangent).toFloat(), sin(tangent).toFloat())
        val n = Offset(-t.y, t.x)
        val len = r * 0.5f
        drawLine(color, p, p - t * len + n * len * 0.7f, stroke.width, StrokeCap.Round)
        drawLine(color, p, p - t * len - n * len * 0.7f, stroke.width, StrokeCap.Round)
    }
    head(320f, clockwise = true)
    head(140f, clockwise = true)
    drawCircle(color, radius = 2.dp.toPx(), center = c)
}

private fun DrawScope.drawPanGlyph(c: Offset, r: Float, color: Color) {
    val w = 1.75.dp.toPx()
    for (deg in listOf(-90f, 0f, 90f, 180f)) {
        val rad = deg * (PI / 180.0)
        val d = Offset(cos(rad).toFloat(), sin(rad).toFloat())
        val n = Offset(-d.y, d.x)
        val tip = c + d * r
        drawLine(color, c + d * (r * 0.35f), tip, w, StrokeCap.Round)
        drawLine(color, tip, tip - d * (r * 0.4f) + n * (r * 0.32f), w, StrokeCap.Round)
        drawLine(color, tip, tip - d * (r * 0.4f) - n * (r * 0.32f), w, StrokeCap.Round)
    }
}

@Composable
private fun WheelSegment(
    frame: DockFrame,
    bank: BankGeometry,
    span: BankSpan,
    unitDp: Float,
    palette: OverlayPalette,
    slots: List<KbmKeyAction>,
    avoidLeftPx: () -> Float?,
    onRadialChanged: (RadialMenuUiState?) -> Unit,
    onCommit: (KbmKeyAction) -> Unit,
) {
    val colors = Amphora.colors
    val view = LocalView.current
    val density = LocalDensity.current.density.coerceAtLeast(1f)
    val latestSlots by rememberUpdatedState(slots)
    val latestChanged by rememberUpdatedState(onRadialChanged)
    val latestCommit by rememberUpdatedState(onCommit)
    val latestAvoid by rememberUpdatedState(avoidLeftPx)
    var open by remember { mutableStateOf(false) }
    var hoveredIdx by remember { mutableIntStateOf(-1) }
    val centroidInWindow = remember { arrayOf(Offset.Unspecified) }

    BankSegment(
        frame = frame,
        bank = bank,
        span = span,
        palette = palette,
        tone = if (open) KeyTone.Pressed else KeyTone.Idle,
        pressed = open,
        gestureKey = density,
        onCentroidInWindow = { centroidInWindow[0] = it },
        gesture = {
            val dragRadiusPx = RADIAL_DRAG_RADIUS_DP * density
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                val origin = down.position
                val currentSlots = latestSlots
                val anchor = centroidInWindow[0].takeIf { it.isSpecified }
                val avoid = latestAvoid()
                var hovered = -1
                open = true
                hoveredIdx = -1
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                latestChanged(
                    RadialMenuUiState(slots = currentSlots, selectedIndex = -1, anchor = anchor, avoidLeftPx = avoid),
                )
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
                            hoveredIdx = next
                            if (next >= 0) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        if (change.changedToUpIgnoreConsumed()) {
                            if (hovered in currentSlots.indices) {
                                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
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
                                anchor = anchor,
                                avoidLeftPx = avoid,
                            ),
                        )
                    }
                } finally {
                    open = false
                    hoveredIdx = -1
                    latestChanged(null)
                }
            }
        },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Canvas(Modifier.size((unitDp * 1.95f).dp)) {
                val c = center
                val r = size.minDimension * 0.42f
                val tint = if (open) colors.text else palette.label
                for (i in 0 until 8) {
                    val rad = (i * 45f - 90f) * (PI / 180.0)
                    val lit = open && i == hoveredIdx
                    drawCircle(
                        color = if (lit) colors.text else tint.copy(alpha = tint.alpha * 0.85f),
                        radius = (if (lit) 2.3.dp else 1.5.dp).toPx(),
                        center = c + Offset(cos(rad).toFloat() * r, sin(rad).toFloat() * r),
                    )
                }
                drawCircle(color = tint, radius = r * 0.36f, center = c, style = Stroke(width = 1.4.dp.toPx()))
            }
            Spacer(Modifier.height((unitDp * 0.18f).dp))
            Text(
                text = stringResource(R.string.amphora_kbm_wheel),
                style = overlayLabelStyle(unitDp * 1.10f, FontWeight.SemiBold, palette.textShadow),
                color = if (open) colors.text else palette.label,
                maxLines = 1,
            )
        }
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

// Dock frame padding mirrors VirtualGamepadOverlay (start/end 20dp, bottom 28dp).
private const val DOCK_EDGE_PAD = 20
private const val DOCK_BOTTOM_PAD = 28

// Left dock (grid units from the dock's bottom-start corner): WASD stick crowned by a 3-sector bank.
private const val LEFT_CX = 12.4f
private const val LEFT_CY = 11.6f
private const val LEFT_STICK_TOUCH_U = 8.6f
private const val LEFT_BANK_IN_U = 9.2f
private const val LEFT_BANK_OUT_U = 14.0f
private const val LEFT_BANK_FROM_DEG = -56f
private const val LEFT_BANK_TO_DEG = 56f
private const val LEFT_DOCK_W_U = 24.2f
private const val LEFT_DOCK_H_U = 25.9f

// Right dock (grid units from the dock's bottom-end corner): trackball wrapped by a 5-sector bank
// running from the screen edge (upper right) round toward screen center.
private const val RIGHT_CX = 12.0f
private const val RIGHT_CY = 11.2f
private const val RIGHT_BALL_TOUCH_U = 7.4f
private const val RIGHT_BANK_IN_U = 8.2f
private const val RIGHT_BANK_OUT_U = 13.0f
private const val RIGHT_BANK_FROM_DEG = -44f
private const val RIGHT_BANK_TO_DEG = 118f

/** Quick-key index per right-bank sector (edge → center); the last sector is the wheel trigger. */
private val RIGHT_BANK_SLOTS = intArrayOf(3, 0, 1, 2)
private const val RIGHT_DOCK_W_U = 25.4f
private const val RIGHT_DOCK_H_U = 24.6f
private const val BANK_GAP_DP = 4f

// Disc proportions as fractions of their touch box (stick ring 7.3u / knob 3.1u inside an 8.6u-radius box).
private const val STICK_RING_FRAC = 0.424f
private const val STICK_KNOB_FRAC = 0.18f
private const val STICK_TRAVEL_FRAC = 0.343f
private const val STICK_SHIFT_FRAC = 0.075f
private const val BALL_RING_FRAC = 0.46f

// Radial wheel geometry (dp).
private const val WHEEL_OUTER_DP = 122f
private const val WHEEL_INNER_DP = 54f
private const val WHEEL_GAP_DP = 5f
private const val WHEEL_POP_DP = 7f
private const val WHEEL_DOCK_CLEARANCE_DP = 28f
private const val WHEEL_BOX_DP = 340f
private const val WHEEL_LABEL_MAX_W_DP = 58f
private const val WHEEL_HUB_MAX_W_DP = 66f
private const val WHEEL_BADGE_UNIT = 9.6f
private const val WHEEL_PALETTE_ALPHA = 0.75f
