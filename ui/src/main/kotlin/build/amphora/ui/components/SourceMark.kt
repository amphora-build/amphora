package build.amphora.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.amphora.ui.theme.Amphora

/**
 * A game source's identity tile: its own [icon] full-bleed under [shape] with a hairline edge, or,
 * when the source ships none, the first letter of [title] in [tint] on a tinted wash. [enabled]
 * false dims either form (an untrusted source).
 */
@Composable
public fun SourceMark(
    title: String,
    icon: ImageBitmap?,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    tint: Color = Amphora.colors.accent,
    enabled: Boolean = true,
    shape: Shape = MaterialTheme.shapes.small,
) {
    val colors = Amphora.colors
    if (icon != null) {
        Image(
            bitmap = icon,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            filterQuality = FilterQuality.High,
            modifier = modifier
                .size(size)
                .alpha(if (enabled) 1f else 0.6f)
                .clip(shape)
                .border(1.dp, colors.hairline, shape),
        )
        return
    }
    val hue = tint.copy(alpha = if (enabled) 1f else 0.6f)
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(hue.copy(alpha = 0.15f))
            .border(1.dp, hue.copy(alpha = 0.34f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            title.trim().firstOrNull()?.uppercase() ?: "?",
            style = when {
                size >= 48.dp -> MaterialTheme.typography.headlineSmall
                size >= 32.dp -> MaterialTheme.typography.titleMedium
                else -> MaterialTheme.typography.labelLarge
            },
            color = hue,
        )
    }
}
