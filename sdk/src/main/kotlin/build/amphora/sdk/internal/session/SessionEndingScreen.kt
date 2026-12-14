package build.amphora.sdk.internal.session

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import build.amphora.sdk.R
import build.amphora.ui.components.AmphoraMark
import build.amphora.ui.components.Backdrop
import build.amphora.ui.components.EmberPaths
import build.amphora.ui.components.defaultCoverPalette
import build.amphora.ui.components.drawEmber
import build.amphora.ui.components.rememberAnimatorScale
import build.amphora.ui.components.rememberFilmGrain
import build.amphora.ui.theme.Amphora
import kotlinx.coroutines.delay

/**
 * Ending, in reverse of the launch: the game shrinks back into its cover, the
 * cover floods the screen in the accent color, and the session waits on that
 * flood while Wine shuts down. [onCovered] lets the session kill Wine only then.
 */
@Composable
internal fun EndingScreen(ui: SessionUi, gameRect: Rect?, onCovered: () -> Unit) {
    val colors = Amphora.colors
    val motionScale = rememberAnimatorScale()
    val grain = rememberFilmGrain()
    val seed = ui.gameId ?: ui.title
    val artwork = rememberBootArtwork(ui)
    var anchor by remember { mutableStateOf<Rect?>(null) }
    val close = remember { Animatable(if (gameRect != null && motionScale > 0f) 0f else 1f) }
    val spread = remember { Animatable(0f) }
    var showSlowEnding by remember { mutableStateOf(false) }
    val latestCovered by rememberUpdatedState(onCovered)
    LaunchedEffect(Unit) {
        withFrameNanos { }
        if (motionScale > 0f) {
            if (close.value < 1f) close.animateTo(1f, tween(ENDING_CLOSE_MS, easing = FastOutSlowInEasing))
            spread.animateTo(1f, tween(ENDING_SPREAD_MS, easing = SpreadEasing))
        } else {
            close.snapTo(1f)
            spread.snapTo(1f)
        }
        latestCovered()
        // Keep the full flood pure solid accent for the instant handoff back to MainActivity;
        // only reveal the ending copy if this activity stays up unexpectedly (e.g. standalone task).
        delay(320)
        showSlowEnding = true
    }

    Box(
        Modifier
            .fillMaxSize()
            .clickable(remember { MutableInteractionSource() }, indication = null) {},
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val c = close.value
                    if (c >= 1f || gameRect == null) return@drawWithContent
                    // Letterbox black gives way to the backdrop as the game closes in.
                    drawRect(Color.Black, alpha = (1f - c / 0.4f).coerceIn(0f, 1f))
                    val hole = lerp(gameRect, anchorOrCenter(anchor, size), c)
                    drawRoundRect(
                        Color.Black,
                        topLeft = hole.topLeft,
                        size = hole.size,
                        cornerRadius = CornerRadius(lerp(0f, AnchorCorner.toPx(), c)),
                        alpha = if (c < 0.75f) 1f else (1f - (c - 0.75f) / 0.25f).coerceIn(0f, 1f),
                        blendMode = BlendMode.DstOut,
                    )
                },
        ) {
            Backdrop(Modifier.fillMaxSize(), glow = (artwork.palette ?: defaultCoverPalette(seed)).from) {
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    BootAnchor(ui, seed, artwork, 148.dp) { anchor = it }
                    Spacer(Modifier.height(20.dp))
                    Text(
                        stringResource(R.string.amphora_session_ending),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.text,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(ui.title, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
                }
            }
        }
        val emberPaths = remember { EmberPaths() }
        Canvas(Modifier.fillMaxSize()) {
            val gap = EmberGap.toPx()
            val corner = AnchorCorner.toPx()
            val from = anchorOrCenter(anchor, size).inflate(gap)
            val c = close.value
            val s = spread.value
            if (s <= 0f) {
                val hole = if (gameRect != null) lerp(gameRect, anchorOrCenter(anchor, size), c) else from
                drawEmber(
                    hole.inflate(gap * c),
                    lerp(0f, corner + gap, c),
                    EmberWidth.toPx(),
                    colors.accent,
                    1f,
                    null,
                    c,
                    emberPaths,
                )
                return@Canvas
            }
            val rect = lerp(from, Rect(Offset.Zero, size), s)
            val radius = CornerRadius(lerp(corner + gap, 0f, s))
            drawRoundRect(colors.canvas, rect.topLeft, rect.size, radius)
            drawRoundRect(grain, rect.topLeft, rect.size, radius)
            val rimAlpha = (1f - ((s - 0.88f) / 0.12f).coerceIn(0f, 1f)) * 0.90f
            if (rimAlpha > 0.01f) {
                drawRoundRect(
                    color = colors.accent.copy(alpha = rimAlpha),
                    topLeft = rect.topLeft,
                    size = rect.size,
                    cornerRadius = radius,
                    style = Stroke(width = EmberWidth.toPx()),
                )
            }
        }
        AnimatedVisibility(
            visible = showSlowEnding,
            enter = fadeIn(tween(220)),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AmphoraMark(Modifier.width(30.dp), color = colors.accent)
                Spacer(Modifier.height(14.dp))
                Text(
                    stringResource(R.string.amphora_session_ending),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.text,
                )
                Spacer(Modifier.height(4.dp))
                Text(ui.title, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
            }
        }
    }
}
