package app.amphora.sdk.internal.window

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Picks the refresh rate to vote on the client [android.view.SurfaceControl]
 * layer for a given [cap] and display [supportedRates].
 *
 * Returns [cap] only when it cleanly divides at least one supported display
 * mode (within 2%, covering 59.94/119.88 Hz NTSC modes); otherwise falls back
 * to the display's fastest mode so Android 15+ SurfaceFlinger does not
 * quantize non-divisor caps (e.g. 45 FPS on a 120 Hz panel) down to 40 Hz.
 */
internal fun layerFrameRateForCap(cap: Int?, supportedRates: FloatArray): Float? {
    val fastest = supportedRates.maxOrNull()
    if (cap == null || cap <= 0) return fastest
    if (fastest == null) return cap.toFloat()
    val dividesMode =
        supportedRates.any { modeRate ->
            if (modeRate <= 0f) return@any false
            val ratio = modeRate / cap.toFloat()
            val multiple = ratio.roundToInt()
            multiple >= 1 && abs(ratio - multiple) <= DIVISOR_TOLERANCE
        }
    return if (dividesMode) cap.toFloat() else fastest
}

private const val DIVISOR_TOLERANCE = 0.02f
