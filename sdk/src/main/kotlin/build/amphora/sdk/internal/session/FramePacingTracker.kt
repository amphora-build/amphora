package build.amphora.sdk.internal.session

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil

/** Steady-state 3D present pacing and battery telemetry over the most recent [FramePacingTracker] window. */
internal data class PacingSummary(
    val frames: Int,
    val windowS: Float,
    val avgFps: Float,
    val onePercentLowFps: Float,
    val p50Ms: Float,
    val p95Ms: Float,
    val p99Ms: Float,
    val jitterP95Ms: Float?,
    val avgWatts: Float?,
    val powerSamples: Int,
    val onAc: Boolean,
    val tempStartC: Float?,
    val tempEndC: Float?,
    val stutters50ms: Int = 0,
    val stutters100ms: Int = 0,
    val stalls500ms: Int = 0,
    val maxStallMs: Float = 0f,
) {
    /** The session log line, without [SessionLog.PREFIX]; `na` marks telemetry the device did not report. */
    fun toLogLine(): String = buildString {
        append("pacing frames=").append(frames)
        append(" windowS=").append(fmt(windowS, 1))
        append(" avgFps=").append(fmt(avgFps, 1))
        append(" low1Fps=").append(fmt(onePercentLowFps, 1))
        append(" p50Ms=").append(fmt(p50Ms, 2))
        append(" p95Ms=").append(fmt(p95Ms, 2))
        append(" p99Ms=").append(fmt(p99Ms, 2))
        append(" jitterP95Ms=").append(fmt(jitterP95Ms, 2))
        append(" avgWatts=").append(fmt(avgWatts, 2))
        append(" powerSamples=").append(powerSamples)
        append(" onAc=").append(onAc)
        append(" tempStartC=").append(fmt(tempStartC, 1))
        append(" tempEndC=").append(fmt(tempEndC, 1))
        append(" stutters50ms=").append(stutters50ms)
        append(" stutters100ms=").append(stutters100ms)
        append(" stalls500ms=").append(stalls500ms)
        append(" maxStallMs=").append(fmt(maxStallMs, 2))
    }

    private fun fmt(value: Float?, decimals: Int): String =
        if (value == null || value.isNaN()) NA else String.format(Locale.US, "%.${decimals}f", value)

    private companion object {
        const val NA = "na"
    }
}

/**
 * Frame-interval and power telemetry for one session, fed with the native 3D present
 * timestamps (`CLOCK_MONOTONIC` ns) drained from `wineandroid.so`.
 *
 * Recording is allocation-free: each present writes one interval into fixed rings. Intervals
 * longer than [maxGapNs] are pauses (loading, backgrounded) and are dropped, as are the first
 * [warmupFrames] intervals of the session. [summary] covers only the most recent [windowNs] of
 * presents, so a benchmark measures its steady state rather than its loading screen.
 *
 * Not thread-safe: the session process uses it from the main thread only.
 */
internal class FramePacingTracker(
    private val capacity: Int = DEFAULT_CAPACITY,
    private val windowNs: Long = DEFAULT_WINDOW_NS,
    private val warmupFrames: Int = DEFAULT_WARMUP_FRAMES,
    private val maxGapNs: Long = MAX_GAP_NS,
    private val batteryCapacity: Int = DEFAULT_BATTERY_CAPACITY,
) {
    private val frameEndNs = LongArray(capacity)
    private val intervalMs = FloatArray(capacity)

    /** |interval - previous interval|, or NaN when the previous one was not contiguous. */
    private val jitterMs = FloatArray(capacity)
    private val scratch = FloatArray(capacity)
    private var head = 0
    private var count = 0
    private var lastNs = 0L
    private var hasLast = false
    private var prevIntervalMs = Float.NaN
    private var warmupLeft = warmupFrames

    // Independent ring: slow presents must not displace samples in the steady-state window.
    private val stallEndNs = LongArray(capacity)
    private val stallNs = LongArray(capacity)
    private var stallHead = 0
    private var stallCount = 0

    private val batteryNs = LongArray(batteryCapacity)
    private val batteryWatts = FloatArray(batteryCapacity)
    private val batteryTempC = FloatArray(batteryCapacity)
    private val batteryOnAc = BooleanArray(batteryCapacity)
    private var batteryHead = 0
    private var batteryCount = 0

    /** Changes whenever a new interval or battery sample is recorded. */
    var version: Long = 0L
        private set

    /** Total number of accepted 3D presents seen (including warmup and post-gap frames). */
    var totalPresents: Long = 0L
        private set

    /** Timestamp of the newest 3D present seen, or 0 before the first. */
    val lastPresentNs: Long get() = if (hasLast) lastNs else 0L

    fun recordPresent(timestampNs: Long) {
        if (!hasLast) {
            lastNs = timestampNs
            hasLast = true
            totalPresents++
            return
        }
        val deltaNs = timestampNs - lastNs
        if (deltaNs <= 0L) return
        totalPresents++
        lastNs = timestampNs
        if (deltaNs >= 50_000_000L) {
            stallEndNs[stallHead] = timestampNs
            stallNs[stallHead] = deltaNs
            stallHead = (stallHead + 1) % capacity
            if (stallCount < capacity) stallCount++
            if (deltaNs > maxGapNs || warmupLeft > 0) version++
        }
        if (deltaNs > maxGapNs) {
            prevIntervalMs = Float.NaN
            return
        }
        val ms = (deltaNs / NANOS_PER_MS).toFloat()
        val prev = prevIntervalMs
        prevIntervalMs = ms
        if (warmupLeft > 0) {
            warmupLeft--
            return
        }
        frameEndNs[head] = timestampNs
        intervalMs[head] = ms
        jitterMs[head] = if (prev.isNaN()) Float.NaN else abs(ms - prev)
        head = (head + 1) % capacity
        if (count < capacity) count++
        version++
    }

    /**
     * Records the first [count] entries of [timestampsNs]. A batch that fills the whole array may
     * have lost older presents upstream, so its first interval is not trusted.
     */
    fun recordPresents(timestampsNs: LongArray, count: Int) {
        if (count <= 0) return
        if (count >= timestampsNs.size) breakContinuity()
        for (i in 0 until count) recordPresent(timestampsNs[i])
    }

    /** The next present starts a new run: no interval is measured across a swapchain change. */
    fun breakContinuity() {
        hasLast = false
        prevIntervalMs = Float.NaN
    }

    fun recordBattery(timestampNs: Long, powerWatts: Float?, tempC: Float?, onAc: Boolean) {
        batteryNs[batteryHead] = timestampNs
        batteryWatts[batteryHead] = powerWatts ?: Float.NaN
        batteryTempC[batteryHead] = tempC ?: Float.NaN
        batteryOnAc[batteryHead] = onAc
        batteryHead = (batteryHead + 1) % batteryCapacity
        if (batteryCount < batteryCapacity) batteryCount++
        version++
    }

    /** Summarizes the most recent window, or null with fewer than [minFrames] intervals in it. */
    fun summary(minFrames: Int = MIN_SUMMARY_FRAMES): PacingSummary? {
        if (count == 0) return null
        val newest = (head - 1 + capacity) % capacity
        val cutoffNs = frameEndNs[newest] - windowNs
        var n = 0
        var sumMs = 0.0
        var oldest = newest
        while (n < count) {
            val idx = (newest - n + capacity) % capacity
            if (frameEndNs[idx] < cutoffNs) break
            oldest = idx
            n++
        }
        if (n < minFrames.coerceAtLeast(1)) return null
        for (k in 0 until n) {
            val ms = intervalMs[(oldest + k) % capacity]
            scratch[k] = ms
            sumMs += ms
        }
        scratch.sort(0, n)
        val p50 = percentile(n, P50)
        val p95 = percentile(n, P95)
        val p99 = percentile(n, P99)
        val worst = (n / 100).coerceAtLeast(1)
        var worstSum = 0.0
        for (k in n - worst until n) worstSum += scratch[k]
        val low1 = (MS_PER_S * worst / worstSum).toFloat()
        val avgFps = (MS_PER_S * n / sumMs).toFloat()

        var jn = 0
        for (k in 0 until n) {
            val j = jitterMs[(oldest + k) % capacity]
            if (!j.isNaN()) scratch[jn++] = j
        }
        val jitterP95 =
            if (jn > 0) {
                scratch.sort(0, jn)
                percentile(jn, P95)
            } else {
                null
            }

        val windowStartNs = frameEndNs[oldest] - (intervalMs[oldest] * NANOS_PER_MS).toLong()
        var wattSum = 0.0
        var watts = 0
        var tempStart = Float.NaN
        var tempEnd = Float.NaN
        var onAc = false
        for (k in 0 until batteryCount) {
            val idx = (batteryHead - batteryCount + k + batteryCapacity) % batteryCapacity
            if (batteryNs[idx] < windowStartNs) continue
            val w = batteryWatts[idx]
            if (!w.isNaN()) {
                wattSum += w
                watts++
            }
            val t = batteryTempC[idx]
            if (!t.isNaN()) {
                if (tempStart.isNaN()) tempStart = t
                tempEnd = t
            }
            onAc = onAc || batteryOnAc[idx]
        }
        var stutters50 = 0
        var stutters100 = 0
        var stalls500 = 0
        var maxStall = 0L
        for (i in 0 until stallCount) {
            val index = (stallHead - 1 - i + capacity) % capacity
            if (stallEndNs[index] < lastNs - windowNs) break
            val delta = stallNs[index]
            stutters50++
            if (delta >= 100_000_000L) stutters100++
            if (delta >= 500_000_000L) stalls500++
            maxStall = maxOf(maxStall, delta)
        }
        return PacingSummary(
            frames = n,
            windowS = (sumMs / MS_PER_S).toFloat(),
            avgFps = avgFps,
            onePercentLowFps = low1,
            p50Ms = p50,
            p95Ms = p95,
            p99Ms = p99,
            jitterP95Ms = jitterP95,
            avgWatts = if (watts > 0) (wattSum / watts).toFloat() else null,
            powerSamples = watts,
            onAc = onAc,
            tempStartC = tempStart.takeUnless { it.isNaN() },
            tempEndC = tempEnd.takeUnless { it.isNaN() },
            stutters50ms = stutters50,
            stutters100ms = stutters100,
            stalls500ms = stalls500,
            maxStallMs = (maxStall / NANOS_PER_MS).toFloat(),
        )
    }

    /** Nearest-rank percentile of the sorted `scratch[0, n)`. */
    private fun percentile(n: Int, p: Double): Float = scratch[(ceil(p * n).toInt() - 1).coerceIn(0, n - 1)]

    companion object {
        /** 4096 intervals: the full window up to ~160 FPS; faster games are summarized over fewer seconds. */
        const val DEFAULT_CAPACITY = 4096
        const val DEFAULT_WINDOW_NS = 25_000_000_000L
        const val DEFAULT_WARMUP_FRAMES = 30
        const val MAX_GAP_NS = 500_000_000L
        const val DEFAULT_BATTERY_CAPACITY = 64
        const val MIN_SUMMARY_FRAMES = 30
        private const val NANOS_PER_MS = 1_000_000.0
        private const val MS_PER_S = 1_000.0
        private const val P50 = 0.50
        private const val P95 = 0.95
        private const val P99 = 0.99
    }
}
