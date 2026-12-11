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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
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
                rimTop = colors.text.copy(alpha = (0.06f + a * 0.26f).coerceIn(0.12f, 0.28f)),
                rimBottom = colors.text.copy(alpha = (a * 0.09f).coerceIn(0.03f, 0.08f)),
                shade = colors.canvas.copy(alpha = (0.18f + a * 0.30f).coerceIn(0.22f, 0.42f)),
                tick = colors.text.copy(alpha = (a * 0.34f).coerceIn(0.10f, 0.26f)),
                label = colors.text.copy(alpha = (a + 0.36f).coerceIn(0.66f, 0.96f)),
                labelMuted = colors.textMuted.copy(alpha = (a + 0.30f).coerceIn(0.55f, 0.90f)),
                badgeText = colors.text.copy(alpha = (a + 0.12f).coerceIn(0.50f, 0.78f)),
                badgeFill = colors.canvas.copy(alpha = (0.14f + a * 0.24f).coerceIn(0.18f, 0.36f)),
                badgeRim = colors.text.copy(alpha = (a * 0.26f).coerceIn(0.08f, 0.20f)),
                accent = colors.accent,
                onAccent = colors.onAccent,
                textShadow = colors.canvas.copy(alpha = 0.72f),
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

private const val OVERLAY_FALLBACK_UNIT_DP = 9f

/** Same vertical frame padding as [VirtualGamepadOverlay] (`top = 14.dp`, `bottom = 28.dp`). */
private const val OVERLAY_FRAME_VERTICAL_DP = 42f
