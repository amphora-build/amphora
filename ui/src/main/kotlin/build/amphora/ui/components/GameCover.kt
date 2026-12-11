package build.amphora.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.amphora.ui.theme.Amphora
import build.amphora.ui.theme.MonoFamily
import build.amphora.ui.theme.overlineCase
import kotlin.random.Random

/** Matte two-stop palette for a game cover and its atmospheric surfaces. */
@Immutable
public data class CoverPalette(val from: Color, val to: Color)

/** Stable fallback palette derived from [seed] when an icon has no dominant hue. */
public fun defaultCoverPalette(seed: String): CoverPalette {
    val art = CoverArt.from(seed)
    return CoverPalette(art.from, art.to)
}

/**
 * Collector-grade 3:4 game cover:
 * - Displays a [cover] image full-bleed when supplied; artwork of the other orientation (a
 *   landscape store header in a portrait sleeve) is shown whole over a blurred fill of itself
 *   ([blurredFill], a tiny pre-blurred copy, when the caller has one; a live blur otherwise).
 * - Otherwise renders a matte gradient (harmonized from [palette] or [seed]) with a
 *   quiet architectural pattern, an enlarged frosted PE [icon] medallion (or monogram),
 *   a 1dp top specular edge, and a 40% bottom vignette.
 */
@Composable
public fun GameCover(
    seed: String,
    title: String,
    modifier: Modifier = Modifier,
    label: String? = null,
    icon: ImageBitmap? = null,
    cover: ImageBitmap? = null,
    palette: CoverPalette? = null,
    shape: Shape = MaterialTheme.shapes.medium,
    bordered: Boolean = true,
    aspectRatio: Float = 3f / 4f,
    blurredFill: ImageBitmap? = null,
) {
    val colors = Amphora.colors
    // Plain Box: only the generated sleeve needs its size, so only it pays for a SubcomposeLayout.
    Box(
        modifier =
        modifier
            .aspectRatio(aspectRatio)
            .clip(shape)
            .background(colors.surfaceRaised)
            .then(if (bordered) Modifier.border(1.dp, colors.hairline, shape) else Modifier),
    ) {
        if (cover != null) {
            val imageRatio = cover.width.toFloat() / cover.height.coerceAtLeast(1)
            if (crossesOrientation(imageRatio, aspectRatio)) {
                // A landscape store header in a portrait sleeve (or the reverse): cropping would
                // keep a sliver of the middle, so show it whole over a blurred, dimmed fill of itself,
                // its long edges feathered so the art melts into the fill instead of letterboxing.
                val landscapeArt = imageRatio > aspectRatio
                Image(
                    bitmap = blurredFill ?: cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Low,
                    modifier = if (blurredFill != null) Modifier.fillMaxSize() else Modifier.fillMaxSize().blur(40.dp),
                )
                // Light enough that the feathered edge of the art and the fill meet at nearly one brightness.
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.22f)))
                Image(
                    bitmap = cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.High,
                    modifier =
                    Modifier
                        .align(Alignment.Center)
                        .then(
                            if (landscapeArt) {
                                Modifier.fillMaxWidth().aspectRatio(imageRatio)
                            } else {
                                Modifier.fillMaxHeight().aspectRatio(imageRatio, matchHeightConstraintsFirst = true)
                            },
                        )
                        .featherEdges(vertical = landscapeArt),
                )
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.radialGradient(
                                colorStops = arrayOf(
                                    0.0f to Color.Transparent,
                                    0.62f to Color.Transparent,
                                    1.0f to Color.Black.copy(alpha = 0.32f),
                                ),
                            ),
                        ),
                )
            } else {
                Image(
                    bitmap = cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.High,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color.Transparent,
                                0.60f to Color.Transparent,
                                1.0f to Color.Black.copy(alpha = 0.40f),
                            ),
                        ),
                    ),
            )
        } else {
            GeneratedSleeve(seed, title, icon, palette)
        }
        // Subtle 1dp top glass specular highlight for physical cartridge/sleeve craft.
        if (bordered) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .align(Alignment.TopCenter)
                    .background(Color.White.copy(alpha = 0.12f)),
            )
        }
        if (label != null) {
            Text(
                label.overlineCase(),
                style = Amphora.type.overline,
                color = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
            )
        }
    }
}

/** The art-less sleeve: a matte gradient, its pattern, and the icon medallion (or monogram) sized to the card. */
@Composable
private fun GeneratedSleeve(seed: String, title: String, icon: ImageBitmap?, palette: CoverPalette?) {
    val colors = Amphora.colors
    val baseArt = remember(seed) { CoverArt.from(seed) }
    val art = remember(baseArt, palette) {
        if (palette != null) baseArt.copy(from = palette.from, to = palette.to) else baseArt
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) { drawArt(art) }
        val minEdge = minOf(maxWidth, maxHeight)
        IconMedallion(
            title = title,
            icon = icon,
            glow = art.from,
            size = (minEdge * 0.62f).coerceIn(52.dp, 114.dp),
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

/** The frosted PE icon (or monogram) tile at the heart of a generated sleeve, with its palette glow. */
@Composable
private fun IconMedallion(title: String, icon: ImageBitmap?, glow: Color, size: Dp, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    val medallionRadius = (size * 0.23f).coerceIn(12.dp, 22.dp)
    val medallionShape = RoundedCornerShape(medallionRadius)
    Box(modifier.size(size * 1.48f), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .matchParentSize()
                .background(Brush.radialGradient(colors = listOf(glow.copy(alpha = 0.42f), Color.Transparent))),
        )
        Box(
            modifier =
            Modifier
                .size(size)
                .clip(medallionShape)
                .background(colors.surfaceRaised.copy(alpha = 0.88f))
                .border(1.dp, Color.White.copy(alpha = 0.14f), medallionShape)
                .padding(size * 0.15f),
            contentAlignment = Alignment.Center,
        ) {
            if (icon != null) {
                val iconShape = RoundedCornerShape((medallionRadius * 0.55f).coerceIn(6.dp, 12.dp))
                Image(
                    bitmap = icon,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.High,
                    modifier = Modifier.fillMaxSize().clip(iconShape),
                )
            } else {
                Text(
                    text = monogram(title),
                    color = Color.White.copy(alpha = 0.90f),
                    fontFamily = MonoFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = (size.value * 0.23f).sp,
                    letterSpacing = (-0.8).sp,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * The stage mark for a game with no wide art: the sleeve's palette glow and pattern, a large
 * low-contrast monogram watermark and the icon medallion at stage scale, instead of a card-sized
 * tile floating in an empty band. Transparent where it has nothing to say, so the caller's
 * feathering melts it into the page.
 */
@Composable
public fun GameStageMark(
    seed: String,
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageBitmap? = null,
    palette: CoverPalette? = null,
) {
    val baseArt = remember(seed) { CoverArt.from(seed) }
    val art = remember(baseArt, palette) {
        if (palette != null) baseArt.copy(from = palette.from, to = palette.to) else baseArt
    }
    val mark = remember(title) { monogram(title) }
    val density = LocalDensity.current
    BoxWithConstraints(modifier) {
        Canvas(Modifier.matchParentSize()) {
            drawRect(
                Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to art.from.copy(alpha = 0.30f),
                        0.6f to art.to.copy(alpha = 0.10f),
                        1.0f to Color.Transparent,
                    ),
                    center = Offset(size.width * 0.62f, size.height * 0.52f),
                    radius = size.maxDimension * 0.55f,
                ),
            )
            drawArtPattern(art, lineAlpha = 0.06f, litAlpha = 0.20f)
        }
        val markHeight = maxHeight * 0.72f
        Text(
            mark,
            color = Color.White.copy(alpha = 0.06f),
            fontFamily = MonoFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = with(density) { markHeight.toSp() },
            lineHeight = with(density) { markHeight.toSp() },
            letterSpacing = with(density) { (-markHeight * 0.06f).toSp() },
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = maxWidth * 0.10f),
        )
        IconMedallion(
            title = title,
            icon = icon,
            glow = art.from,
            size = (minOf(maxWidth, maxHeight) * 0.46f).coerceIn(72.dp, 148.dp),
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

/** True when artwork of [imageRatio] (w/h) sits in a frame of the other orientation and would crop badly. */

/** Fades the two long edges of [vertical] (top/bottom) or horizontal art to transparent. */
private fun Modifier.featherEdges(vertical: Boolean, fraction: Float = 0.24f): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            // Eased ramp (0 → 25% → 70% → 100%) so the art's edge row never reads as a seam.
            val stops = arrayOf(
                0.0f to Color.Transparent,
                fraction * 0.35f to Color.Black.copy(alpha = 0.25f),
                fraction * 0.7f to Color.Black.copy(alpha = 0.7f),
                fraction to Color.Black,
                1f - fraction to Color.Black,
                1f - fraction * 0.7f to Color.Black.copy(alpha = 0.7f),
                1f - fraction * 0.35f to Color.Black.copy(alpha = 0.25f),
                1.0f to Color.Transparent,
            )
            drawRect(
                brush = if (vertical) Brush.verticalGradient(*stops) else Brush.horizontalGradient(*stops),
                blendMode = BlendMode.DstIn,
            )
        }

internal fun crossesOrientation(imageRatio: Float, frameRatio: Float): Boolean {
    if (imageRatio <= 0f || frameRatio <= 0f) return false
    val mismatch = maxOf(imageRatio / frameRatio, frameRatio / imageRatio)
    return (imageRatio > 1f) != (frameRatio > 1f) && mismatch > 1.5f
}

/** First letters of the first two words, or the first character of CJK titles. */
private val MONOGRAM_SPLIT = Regex("[\\s_\\-.:]+")

internal fun monogram(title: String): String {
    val words = title.trim().split(MONOGRAM_SPLIT).filter { it.isNotEmpty() }
    if (words.isEmpty()) return "?"
    val first = words[0]
    if (Character.isIdeographic(first.codePointAt(0))) return String(Character.toChars(first.codePointAt(0)))
    val letters = words.take(2).map { it.first().uppercaseChar() }
    return letters.joinToString("")
}

@Immutable
internal data class CoverArt(val from: Color, val to: Color, val line: Color, val pattern: Int, val seed: Long) {
    companion object {
        // Muted pairs that sit well on graphite; no pure saturated hues.
        private val palettes =
            listOf(
                Color(0xFF8A3B24) to Color(0xFF2A1612), // clay
                Color(0xFF1F6F66) to Color(0xFF0F2422), // verdigris
                Color(0xFF3E4F8F) to Color(0xFF141A2E), // cobalt
                Color(0xFF6B4A8C) to Color(0xFF1E1528), // amethyst
                Color(0xFF8C6A2F) to Color(0xFF2A2112), // ochre
                Color(0xFF4E6B3A) to Color(0xFF172113), // moss
                Color(0xFF7A3550) to Color(0xFF241019), // garnet
                Color(0xFF3F5D6E) to Color(0xFF131C21), // slate
            )

        fun from(seed: String): CoverArt {
            val h = hash(seed)
            val (a, b) = palettes[((h ushr 8) % palettes.size).toInt()]
            return CoverArt(from = a, to = b, line = Color.White, pattern = ((h ushr 24) % 4).toInt(), seed = h)
        }

        /**
         * FNV-1a, finished with murmur3's fmix64: FNV alone mixes the last
         * bytes poorly into the high bits, so "Game 1" and "Game 2" would often
         * share a pattern.
         */
        private fun hash(s: String): Long {
            var h = 0xcbf29ce484222325uL
            for (byte in s.encodeToByteArray()) {
                h = h xor byte.toUByte().toULong()
                h *= 0x100000001b3uL
            }
            h = (h xor (h shr 33)) * 0xff51afd7ed558ccduL
            h = (h xor (h shr 33)) * 0xc4ceb9fe1a85ec53uL
            h = h xor (h shr 33)
            return (h and 0x7fffffffffffffffuL).toLong()
        }
    }
}

/**
 * Atmospheric wash behind the Hero stage. With real [art] it is the cover itself, heavily blurred
 * and veiled toward the text side; otherwise a stripe-free glow from the cover palette that
 * reaches the middle of the stage instead of pooling behind the cover.
 */
@Composable
public fun GameCoverBackdrop(
    seed: String,
    modifier: Modifier = Modifier,
    palette: CoverPalette? = null,
    art: ImageBitmap? = null,
    blurredFill: ImageBitmap? = null,
) {
    val colors = Amphora.colors
    val resolved = remember(seed, palette) { palette ?: defaultCoverPalette(seed) }
    Box(modifier) {
        Canvas(Modifier.matchParentSize()) {
            drawRect(colors.surface)
            drawRect(
                Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to resolved.from.copy(alpha = 0.18f),
                        0.5f to resolved.to.copy(alpha = 0.08f),
                        1.0f to Color.Transparent,
                    ),
                    center = Offset(size.width * 0.30f, size.height * 0.45f),
                    radius = size.maxDimension * 0.75f,
                ),
            )
        }
        if (art != null) {
            // A pre-blurred thumbnail upscaled bilinearly matches the 36dp blur without an offscreen pass.
            Image(
                blurredFill ?: art,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.42f,
                filterQuality = FilterQuality.Low,
                modifier = if (blurredFill !=
                    null
                ) {
                    Modifier.matchParentSize()
                } else {
                    Modifier.matchParentSize().blur(36.dp)
                },
            )
        }
        Canvas(Modifier.matchParentSize()) {
            drawRect(
                Brush.horizontalGradient(
                    colorStops = arrayOf(
                        0.0f to colors.surface.copy(alpha = if (art != null) 0.35f else 0f),
                        0.45f to colors.surface.copy(alpha = if (art != null) 0.62f else 0f),
                        1.0f to colors.surface.copy(alpha = if (art != null) 0.88f else 0.25f),
                    ),
                ),
            )
        }
    }
}

private fun DrawScope.drawArt(art: CoverArt) {
    drawRect(
        Brush.linearGradient(
            listOf(art.from, art.to),
            start = Offset(0f, 0f),
            end = Offset(size.width * 0.6f, size.height),
        ),
    )
    drawArtPattern(art, lineAlpha = 0.10f, litAlpha = 0.34f)
    // 40% bottom vignette grounds the card and gives archival depth.
    drawRect(
        Brush.verticalGradient(
            colorStops = arrayOf(
                0.0f to Color.Transparent,
                0.60f to Color.Transparent,
                1.0f to Color.Black.copy(alpha = 0.44f),
            ),
        ),
    )
}

private fun DrawScope.drawArtPattern(art: CoverArt, lineAlpha: Float, litAlpha: Float) {
    val random = Random(art.seed)
    val stroke = Stroke(width = 1.dp.toPx())
    val line = art.line.copy(alpha = lineAlpha)
    when (art.pattern) {
        // Contours around an off-canvas center.
        0 -> {
            val c = Offset(size.width * random.nextFloat(), size.height * (0.15f + 0.3f * random.nextFloat()))
            val step = size.minDimension / (7 + random.nextInt(5))
            var r = step
            while (r < size.maxDimension * 1.4f) {
                drawCircle(line, radius = r, center = c, style = stroke)
                r += step
            }
        }
        // Hatching at a per-game angle.
        1 -> {
            val step = size.width / (9 + random.nextInt(8))
            val slant = size.height * (0.3f + 0.6f * random.nextFloat())
            var x = -slant
            while (x < size.width + slant) {
                drawLine(line, Offset(x, 0f), Offset(x + slant, size.height), strokeWidth = stroke.width)
                x += step
            }
        }
        // Dot matrix with a few lit cells.
        2 -> {
            val cols = 8 + random.nextInt(4)
            val step = size.width / cols
            val rows = (size.height / step).toInt() + 1
            for (row in 0..rows) {
                for (col in 0..cols) {
                    val lit = random.nextInt(11) == 0
                    drawCircle(
                        if (lit) art.line.copy(alpha = litAlpha) else line,
                        radius = if (lit) step * 0.14f else step * 0.06f,
                        center = Offset(col * step + step / 2, row * step + step / 2),
                    )
                }
            }
        }
        // Bands, like the painted rings on an amphora.
        else -> {
            val bands = 5 + random.nextInt(5)
            val step = size.height / bands
            for (i in 0..bands) {
                val y = i * step + step * 0.3f
                drawLine(line, Offset(0f, y), Offset(size.width, y), strokeWidth = stroke.width)
            }
        }
    }
}
