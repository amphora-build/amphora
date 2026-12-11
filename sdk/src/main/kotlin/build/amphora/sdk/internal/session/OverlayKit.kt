package build.amphora.sdk.internal.session

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import build.amphora.ui.theme.Amphora
import build.amphora.ui.theme.AmphoraColors

/**
 * Shared low-noise surface palette for the in-session touch overlays. Every alpha scales with
 * the user's `GamepadOpacity` so rims, labels, and fills dim together (never a fixed bright
 * hairline), and the dual rim (soft top highlight + dark outer shade) keeps edges legible on
 * both bright desktops and dark 3D scenes without a heavy backplate.
 */
@Immutable
internal data class OverlayPalette(
    val fillTop: Color,
    val fillBottom: Color,
    val rimTop: Color,
    val rimBottom: Color,
    val shade: Color,
    val tick: Color,
    val label: Color,
    val labelMuted: Color,
    val badgeText: Color,
    val badgeFill: Color,
    val badgeRim: Color,
    val accent: Color,
    val onAccent: Color,
    val textShadow: Color,
) {
    companion object {
        fun of(surfaceAlpha: Float, colors: AmphoraColors): OverlayPalette {
            val a = surfaceAlpha.coerceIn(0.20f, 0.85f)
            return OverlayPalette(
                fillTop = colors.surfaceRaised.copy(alpha = (a + 0.06f).coerceAtMost(0.92f)),
                fillBottom = colors.surfaceSunken.copy(alpha = (a + 0.16f).coerceAtMost(0.95f)),
                rimTop = colors.text.copy(alpha = (0.10f + a * 0.26f).coerceIn(0.16f, 0.30f)),
                rimBottom = colors.text.copy(alpha = (a * 0.09f).coerceIn(0.03f, 0.08f)),
                shade = colors.canvas.copy(alpha = (0.26f + a * 0.30f).coerceIn(0.32f, 0.50f)),
                tick = colors.text.copy(alpha = (a * 0.34f).coerceIn(0.10f, 0.26f)),
                label = colors.text.copy(alpha = (a + 0.44f).coerceIn(0.82f, 0.98f)),
                labelMuted = colors.textMuted.copy(alpha = (a + 0.38f).coerceIn(0.70f, 0.94f)),
                badgeText = colors.text.copy(alpha = (a + 0.12f).coerceIn(0.50f, 0.78f)),
                badgeFill = colors.canvas.copy(alpha = (0.14f + a * 0.24f).coerceIn(0.18f, 0.36f)),
                badgeRim = colors.text.copy(alpha = (a * 0.26f).coerceIn(0.08f, 0.20f)),
                accent = colors.accent,
                onAccent = colors.onAccent,
                textShadow = colors.canvas.copy(alpha = 0.88f),
            )
        }
    }
}

@Composable
internal fun rememberOverlayPalette(surfaceAlpha: Float): OverlayPalette {
    val colors = Amphora.colors
    return remember(surfaceAlpha, colors) { OverlayPalette.of(surfaceAlpha, colors) }
}

/**
 * The 72-unit height grid shared with [VirtualGamepadOverlay] (`u = usable height / 72`), read
 * from the hosting window so self-sized edge docks scale exactly like the full-screen pad.
 */
@Composable
internal fun rememberOverlayUnitDp(scaleFactor: Float): Float {
    val density = LocalDensity.current
    val windowHeightPx = LocalWindowInfo.current.containerSize.height
    val insets = WindowInsets.safeDrawing
    val insetPx = insets.getTop(density) + insets.getBottom(density)
    if (windowHeightPx <= 0) return OVERLAY_FALLBACK_UNIT_DP * scaleFactor
    val usableDp = (windowHeightPx - insetPx) / density.density - OVERLAY_FRAME_VERTICAL_DP
    return ((usableDp / 72f) * scaleFactor).coerceIn(4.6f, 10.6f)
}

/** Visual state of an overlay key surface. */
internal enum class KeyTone {
    Idle,
    Pressed,
    Armed,
    Solid,
}

/** Fill / rim pair for one [KeyTone]: `*Lit` faces the light (top / outer edge), `*Shade` faces away. */
@Immutable
internal data class ToneColors(val fillLit: Color, val fillShade: Color, val rimLit: Color, val rimShade: Color)

internal fun OverlayPalette.tone(tone: KeyTone): ToneColors = when (tone) {
    KeyTone.Idle -> ToneColors(fillTop, fillBottom, rimTop, rimBottom)
    KeyTone.Pressed -> ToneColors(
        accent.copy(alpha = 0.42f),
        accent.copy(alpha = 0.22f),
        accent,
        accent.copy(alpha = 0.55f),
    )
    KeyTone.Armed ->
        ToneColors(
            lerp(fillTop, accent.copy(alpha = fillTop.alpha), 0.24f),
            fillBottom,
            accent.copy(alpha = 0.92f),
            accent.copy(alpha = 0.42f),
        )
    KeyTone.Solid ->
        ToneColors(
            accent.copy(alpha = 0.94f),
            lerp(accent, Color.Black, 0.22f).copy(alpha = 0.94f),
            lerp(accent, Color.White, 0.35f),
            accent,
        )
}

/** Font size (in dp, density-independent of system font scale) that fits [text] on one line. */
internal fun fitLabelDp(text: String, maxWidthDp: Float, maxDp: Float, minDp: Float): Float {
    var ems = 0f
    for (ch in text) {
        ems +=
            when {
                ch.code >= 0x2E80 -> 1.0f
                ch == ' ' -> 0.3f
                ch.isUpperCase() || ch.isDigit() -> 0.64f
                else -> 0.56f
            }
    }
    if (ems <= 0f) return maxDp
    return (maxWidthDp / ems).coerceIn(minDp, maxDp)
}

internal fun Density.dpToSp(dp: Float): TextUnit = dp.dp.toSp()

/** Action label style: tight leading plus a soft dark drop so labels survive bright frames. */
@Composable
internal fun overlayLabelStyle(sizeDp: Float, weight: FontWeight, shadow: Color): TextStyle {
    val density = LocalDensity.current
    return with(density) {
        TextStyle(
            fontSize = dpToSp(sizeDp),
            lineHeight = dpToSp(sizeDp * 1.18f),
            fontWeight = weight,
            shadow = Shadow(color = shadow, offset = Offset(0f, 1.dp.toPx()), blurRadius = 3.dp.toPx()),
        )
    }
}

/** Mono keycap legend style (`SHIFT`, `Esc`, `MMB`, `W A S D`). */
@Composable
internal fun overlayMonoStyle(
    sizeDp: Float,
    weight: FontWeight = FontWeight.SemiBold,
    shadow: Color? = null,
): TextStyle {
    val density = LocalDensity.current
    return with(density) {
        Amphora.type.monoSmall.copy(
            fontSize = dpToSp(sizeDp),
            lineHeight = dpToSp(sizeDp * 1.25f),
            fontWeight = weight,
            letterSpacing = 0.04.em,
            shadow = shadow?.let { Shadow(color = it, offset = Offset(0f, 1.dp.toPx()), blurRadius = 3.dp.toPx()) },
        )
    }
}

/** Small engraved keycap tag showing the physical key behind an action label. */
@Composable
internal fun KeyBadge(
    text: String,
    unitDp: Float,
    palette: OverlayPalette,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(3.dp)
    Box(
        modifier
            .clip(shape)
            .background(if (active) palette.accent.copy(alpha = 0.22f) else palette.badgeFill)
            .border(0.75.dp, if (active) palette.accent.copy(alpha = 0.7f) else palette.badgeRim, shape)
            .padding(horizontal = 4.dp),
    ) {
        Text(
            text = text,
            style = overlayMonoStyle(unitDp * 0.92f),
            color = if (active) palette.accent else palette.badgeText,
            maxLines = 1,
        )
    }
}

/**
 * The shared key face: a soft outer shade, a top-lit gradient fill and a dual rim, all taken from
 * [OverlayPalette.tone], so a gamepad button, a KBM sector and a stick base read as one family.
 * [tint] recolors the pressed state (the Xbox face colors) without changing the idle face.
 */
internal fun Modifier.overlayKeySurface(
    shape: Shape,
    palette: OverlayPalette,
    tone: KeyTone,
    tint: Color? = null,
): Modifier = drawWithCache {
    val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
    val t =
        if (tint != null && tone == KeyTone.Pressed) {
            ToneColors(tint.copy(alpha = 0.40f), tint.copy(alpha = 0.20f), tint, tint.copy(alpha = 0.55f))
        } else {
            palette.tone(tone)
        }
    val fill = Brush.verticalGradient(listOf(t.fillLit, t.fillShade))
    val rim = Brush.verticalGradient(listOf(t.rimLit, t.rimShade))
    val shadeStroke = Stroke(width = 2.5.dp.toPx())
    val rimStroke = Stroke(width = (if (tone == KeyTone.Idle) 1.dp else 1.5.dp).toPx())
    onDrawBehind {
        drawPath(path, palette.shade, style = shadeStroke)
        drawPath(path, fill)
        drawPath(path, rim, style = rimStroke)
    }
}

/** Gradient disc with dual rim shared by stick bases (gamepad and KBM) and the camera trackball. */
internal fun DrawScope.drawOverlayDisc(c: Offset, r: Float, palette: OverlayPalette, active: Boolean, accent: Color) {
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

private const val OVERLAY_FALLBACK_UNIT_DP = 9f

/** Same vertical frame padding as [VirtualGamepadOverlay] (`top = 14.dp`, `bottom = 28.dp`). */
private const val OVERLAY_FRAME_VERTICAL_DP = 42f
