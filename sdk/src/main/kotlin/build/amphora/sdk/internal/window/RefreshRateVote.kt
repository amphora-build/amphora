package build.amphora.sdk.internal.window

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Picks the refresh rate to vote on the client [android.view.SurfaceControl]
 * layer for a given [cap] and display [supportedRates].
 *
 * When [cap] cleanly divides at least one supported display mode (the divisor
 * within 2% of the cap, covering 59.94/119.88 Hz NTSC modes), votes the exact
 * supported divisor `modeRate / multiple` closest to the cap — e.g. `59.94` on
 * an NTSC panel for a 60 FPS cap — rather than the raw cap, which may not itself be a supported
 * rate (a 61 cap lands within tolerance of a 60 Hz mode but `61` is not a real
 * rate). Otherwise falls back to the display's fastest mode so Android 15+
 * SurfaceFlinger does not quantize non-divisor caps (e.g. 45 FPS on a 120 Hz
 * panel) down to 40 Hz. Non-finite and non-positive [supportedRates] are ignored.
 */
internal fun layerFrameRateForCap(cap: Int?, supportedRates: FloatArray): Float? {
    val modes = supportedRates.filter { it.isFinite() && it > 0f }
    val fastest = modes.maxOrNull()
    if (cap == null || cap <= 0) return fastest
    if (fastest == null) return cap.toFloat()
    val target = cap.toFloat()
    var vote: Float? = null
    var distance = Float.MAX_VALUE
    for (modeRate in modes) {
        val multiple = (modeRate / target).roundToInt()
        if (multiple < 1) continue
        val divisor = modeRate / multiple
        val off = abs(divisor - target)
        if (off / target > DIVISOR_TOLERANCE) continue
        if (off < distance) {
            distance = off
            vote = divisor
        }
    }
    return vote ?: fastest
}

private const val DIVISOR_TOLERANCE = 0.02f
