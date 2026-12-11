package build.amphora.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.scale
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val IMAGE_EXTENSIONS = listOf("png", "jpg", "jpeg", "webp")
private val BIN_SUBDIRS = setOf("bin", "bin64", "win64", "win32", "x64", "x86", "binaries")

/**
 * The offline artwork shapes a game folder can carry, by the names launchers already use
 * (Steam's `library_hero` / `logo`, Playnite's `background`, ES-DE's `marquee`).
 */
public enum class LocalArtKind(internal val stems: List<String>, internal val maxDim: Int) {
    /** Box art / capsule. */
    Cover(listOf("cover", "poster"), 720),

    /** Wide key art without a title, for full-bleed stages. */
    Hero(listOf("hero", "library_hero", "background"), 1920),

    /** The title mark, a transparent PNG drawn over a hero. */
    Logo(listOf("logo", "clearlogo", "marquee"), 960),
}

/**
 * Looks for an offline `cover` or `poster` image next to [exePath] (or its parent when
 * the executable lives inside a standard `bin`/`Win64` subdirectory), downsampled to <= 720px.
 */
public fun loadLocalCoverBitmap(exePath: String): Bitmap? = loadLocalArtBitmap(exePath, LocalArtKind.Cover)

/**
 * Looks for an offline image of [kind] next to [exePath] (or its parent when the executable lives
 * inside a standard `bin`/`Win64` subdirectory), downsampled to the kind's maximum dimension.
 */
public fun loadLocalArtBitmap(exePath: String, kind: LocalArtKind): Bitmap? =
    findLocalArtFile(exePath, kind)?.let { decodeArtFile(it, kind.maxDim) }

/**
 * The offline image of [kind] next to [exePath] (or its parent when the executable lives inside a
 * standard `bin`/`Win64` subdirectory), without decoding it: callers that cache the probe skip the
 * up-to-36 file stats on the next load.
 */
public fun findLocalArtFile(exePath: String, kind: LocalArtKind): File? {
    val exeDir = File(exePath).parentFile ?: return null
    val dirs = buildList {
        add(exeDir)
        val parent = exeDir.parentFile
        if (parent != null && exeDir.name.lowercase() in BIN_SUBDIRS) {
            add(parent)
            val grandParent = parent.parentFile
            if (grandParent != null && parent.name.lowercase() in BIN_SUBDIRS) add(grandParent)
        }
    }
    return dirs.firstNotNullOfOrNull { dir ->
        kind.stems.firstNotNullOfOrNull { stem ->
            IMAGE_EXTENSIONS.firstNotNullOfOrNull { ext ->
                File(dir, "$stem.$ext").takeIf { it.isFile && it.canRead() && it.length() in 1L..20_000_000L }
            }
        }
    }
}

/**
 * Decodes [file] with its longest side at most [maxDim]: a power-of-two subsample on decode, then
 * one filtered scale to the exact bound, so a 1024px cover asked for at 640 is not halved to 512.
 */
public fun decodeArtFile(file: File, maxDim: Int): Bitmap? {
    if (!file.isFile || !file.canRead() || file.length() <= 0L) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    val largest = maxOf(bounds.outWidth, bounds.outHeight)
    while (largest / (sample * 2) >= maxDim) sample *= 2
    val decoded = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: return null
    return decoded.fitWithin(maxDim)
}

/** [this] scaled down (never up) so its longest side is at most [maxDim]. */
public fun Bitmap.fitWithin(maxDim: Int): Bitmap {
    val largest = maxOf(width, height)
    if (largest <= maxDim) return this
    val f = maxDim.toFloat() / largest
    return scale((width * f).roundToInt().coerceAtLeast(1), (height * f).roundToInt().coerceAtLeast(1))
}

/**
 * A tiny, pre-blurred copy of [source] (longest side [maxSide], three box passes of [radius] ≈ a
 * Gaussian), for the soft fills behind art. Drawn upscaled with bilinear filtering it reads like a
 * live 36–40dp blur at a fraction of the cost: no offscreen layer or RenderEffect per card.
 */
public fun blurredFill(source: Bitmap, maxSide: Int, radius: Int = 4): Bitmap {
    var small = if (source.config == Bitmap.Config.HARDWARE) source.copy(Bitmap.Config.ARGB_8888, false) else source
    // Halve first so the final filtered scale averages neighbours instead of skipping them.
    while (maxOf(small.width, small.height) >= maxSide * 4) {
        val next = small.scale((small.width / 2).coerceAtLeast(1), (small.height / 2).coerceAtLeast(1))
        if (small !== source) small.recycle()
        small = next
    }
    val fitted = small.fitWithin(maxSide)
    if (fitted !== small && small !== source) small.recycle()
    val w = fitted.width
    val h = fitted.height
    val pixels = IntArray(w * h)
    fitted.getPixels(pixels, 0, w, 0, 0, w, h)
    if (fitted !== source) fitted.recycle()
    val scratch = IntArray(w * h)
    repeat(3) {
        boxBlur(pixels, scratch, w, h, radius, horizontal = true)
        boxBlur(scratch, pixels, w, h, radius, horizontal = false)
    }
    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
}

/** One separable box-blur pass of [src] into [dst], clamping at the edges. */
private fun boxBlur(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
    val lines = if (horizontal) h else w
    val len = if (horizontal) w else h
    val div = 2 * r + 1
    for (line in 0 until lines) {
        fun at(i: Int): Int {
            val c = i.coerceIn(0, len - 1)
            return src[if (horizontal) line * w + c else c * w + line]
        }
        var a = 0
        var rr = 0
        var g = 0
        var b = 0
        for (i in -r..r) {
            val p = at(i)
            a += p ushr 24
            rr += (p shr 16) and 0xFF
            g += (p shr 8) and 0xFF
            b += p and 0xFF
        }
        for (i in 0 until len) {
            dst[if (horizontal) line * w + i else i * w + line] =
                ((a / div) shl 24) or ((rr / div) shl 16) or ((g / div) shl 8) or (b / div)
            val out = at(i - r)
            val inn = at(i + r + 1)
            a += (inn ushr 24) - (out ushr 24)
            rr += ((inn shr 16) and 0xFF) - ((out shr 16) and 0xFF)
            g += ((inn shr 8) and 0xFF) - ((out shr 8) and 0xFF)
            b += (inn and 0xFF) - (out and 0xFF)
        }
    }
}

/**
 * Extracts a dominant hue from [bitmap] and clamps it into Amphora's matte graphite
 * luminance/saturation range so every game harmonizes with its icon without garish neon.
 * Returns null for grayscale or low-chroma icons so the deterministic hash palette takes over.
 */
public fun extractCoverPalette(bitmap: Bitmap): CoverPalette? {
    val sample =
        if (bitmap.width > 24 || bitmap.height > 24) {
            bitmap.scale(24, 24)
        } else {
            bitmap
        }
    val pixels = IntArray(sample.width * sample.height)
    sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)
    if (sample !== bitmap) sample.recycle()

    val bins = FloatArray(36)
    val sinSum = FloatArray(36)
    val cosSum = FloatArray(36)
    val hsv = FloatArray(3)
    var totalWeight = 0f

    for (argb in pixels) {
        val alpha = (argb ushr 24) and 0xFF
        if (alpha < 128) continue
        android.graphics.Color.colorToHSV(argb, hsv)
        val sat = hsv[1]
        val value = hsv[2]
        if (sat < 0.18f || value < 0.14f || value > 0.97f) continue
        val weight = sat * (0.35f + 0.65f * value)
        val bin = ((hsv[0] / 10f).toInt().coerceIn(0, 35))
        val rad = Math.toRadians(hsv[0].toDouble())
        bins[bin] += weight
        sinSum[bin] += (sin(rad) * weight).toFloat()
        cosSum[bin] += (cos(rad) * weight).toFloat()
        totalWeight += weight
    }
    if (totalWeight < 2.5f) return null

    var bestBin = 0
    for (i in 1 until bins.size) {
        if (bins[i] > bins[bestBin]) bestBin = i
    }
    if (bins[bestBin] < 1.2f) return null

    val prev = (bestBin + 35) % 36
    val next = (bestBin + 1) % 36
    val s = sinSum[prev] + sinSum[bestBin] + sinSum[next]
    val c = cosSum[prev] + cosSum[bestBin] + cosSum[next]
    val hue = ((Math.toDegrees(atan2(s.toDouble(), c.toDouble())) + 360.0) % 360.0).toFloat()

    val fromArgb = android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.48f, 0.45f))
    val toArgb = android.graphics.Color.HSVToColor(floatArrayOf((hue + 8f) % 360f, 0.42f, 0.16f))
    return CoverPalette(from = Color(fromArgb), to = Color(toArgb))
}
