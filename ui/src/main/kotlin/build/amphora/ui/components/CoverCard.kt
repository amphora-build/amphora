package build.amphora.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.amphora.ui.theme.Amphora

/**
 * The card every artwork grid shares (game library, store catalogs): a [cover] on top and a
 * fixed-height footer with the [title] and one [meta] line, so cards in a row always align.
 * Press scales the card; keyboard / gamepad focus lifts it and traces an accent ring outside
 * the artwork. [edge] tints the hairline for a state worth seeing from across the grid
 * (running, installed, downloading). [metaTone] turns the meta line into a status ("● Installed")
 * that never competes with the artwork's own logo. [cover] receives the top-rounded shape to clip to.
 */
@Composable
public fun CoverCard(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    meta: String? = null,
    metaTrailing: String? = null,
    metaTone: Tone? = null,
    metaPulse: Boolean = false,
    edge: Color? = null,
    dimmed: Boolean = false,
    onClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    cover: @Composable BoxScope.(Shape) -> Unit,
) {
    val colors = Amphora.colors
    val compact = Amphora.compact
    val shape = MaterialTheme.shapes.large
    val coverShape = shape.top()
    Column(
        modifier
            .fillMaxWidth()
            .pressScale(
                onClick = onClick,
                onClickLabel = onClickLabel,
                focusShape = shape,
                onLongClick = onLongClick,
                onLongClickLabel = onLongClickLabel,
            )
            .alpha(if (dimmed) 0.72f else 1f)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, edge ?: colors.hairline, shape),
    ) {
        Box(Modifier.fillMaxWidth()) { cover(coverShape) }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (compact) 50.dp else 54.dp)
                .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = if (compact) 7.dp else 8.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (metaTone != null) {
                    StatusDot(metaTone, pulse = metaPulse, size = 6.dp)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    meta.orEmpty(),
                    style = Amphora.type.monoSmall,
                    color = if (metaTone != null && metaTone != Tone.Neutral) colors.of(metaTone) else colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (metaTrailing != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(metaTrailing, style = Amphora.type.monoSmall, color = colors.textFaint, maxLines = 1)
                }
            }
        }
    }
}

/**
 * A legible label that sits on artwork: dark glass with a hairline, so it reads over any cover.
 * [dot] adds a status light (pulsing with [pulse]) for live states such as "running".
 */
@Composable
public fun CoverBadge(
    text: String,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.Neutral,
    dot: Boolean = false,
    pulse: Boolean = false,
) {
    val colors = Amphora.colors
    val toneColor = if (tone == Tone.Neutral) colors.text else colors.of(tone)
    val fg = if (dot) colors.text else toneColor
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .clip(shape)
            .background(colors.canvas.copy(alpha = 0.86f))
            .border(1.dp, if (tone == Tone.Neutral) colors.hairlineStrong else toneColor.copy(alpha = 0.45f), shape)
            .padding(start = if (dot) 7.dp else 8.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (dot) {
            StatusDot(tone, pulse = pulse, size = 6.dp)
        }
        Text(
            text,
            style = Amphora.type.monoSmall.copy(fontWeight = FontWeight.Medium),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A [CoverCard]-shaped placeholder for a grid that is still loading: same cover [aspectRatio]
 * and footer height, breathing softly (static when animations are off) so the page keeps its shape.
 */
@Composable
public fun CoverCardSkeleton(modifier: Modifier = Modifier, aspectRatio: Float = 3f / 4f) {
    val colors = Amphora.colors
    val compact = Amphora.compact
    val shape = MaterialTheme.shapes.large
    val animatorScale = rememberAnimatorScale()
    val pulse = if (animatorScale > 0f) {
        val transition = rememberInfiniteTransition(label = "skeleton")
        val value by transition.animateFloat(
            initialValue = 0.45f,
            targetValue = 0.9f,
            animationSpec = infiniteRepeatable(tween(scaledMs(900, animatorScale).toInt()), RepeatMode.Reverse),
            label = "skeletonPulse",
        )
        value
    } else {
        0.7f
    }
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.hairline, shape),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .alpha(pulse)
                .background(colors.surfaceRaised),
        )
        Column(
            Modifier
                .fillMaxWidth()
                .height(if (compact) 50.dp else 54.dp)
                .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(Modifier.fillMaxWidth(0.72f).height(10.dp).alpha(pulse).clip(shape).background(colors.surfaceRaised))
            Box(Modifier.fillMaxWidth(0.44f).height(8.dp).alpha(pulse).clip(shape).background(colors.surfaceRaised))
        }
    }
}

/** [this] with only its top corners rounded, for artwork that sits at the top of a card. */
private fun Shape.top(): Shape =
    if (this is CornerBasedShape) copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp)) else this
