package build.amphora.sdk.internal.session

import android.content.Context
import android.os.PerformanceHintManager
import android.os.Process
import build.amphora.sdk.internal.AmphoraLog

/**
 * Android 12+ ADPF ([PerformanceHintManager]) hint session for the `:wine` session process.
 *
 * Reports real 3D frame-to-frame durations from `WineDriver.drainPresents` so PowerHAL / GPU
 * governors can scale clocks proactively instead of dropping clocks under light host CPU load.
 * No-op when the device does not expose a hint session.
 */
internal class SessionAdpf private constructor(
    private val session: PerformanceHintManager.Session,
    private val targetDurationNs: Long,
) {
    private var lastTimestampNs: Long = 0L

    /** Records monotonically increasing CLOCK_MONOTONIC present timestamps and reports frame intervals. */
    fun recordPresents(timestampsNs: LongArray, count: Int) {
        if (count <= 0) return
        var prev = lastTimestampNs
        var reportedNs = 0L
        for (i in 0 until count) {
            val ts = timestampsNs[i]
            if (ts <= 0L) continue
            if (prev > 0L && ts > prev) {
                val delta = ts - prev
                if (delta in MIN_REPORT_NS..MAX_REPORT_NS) {
                    reportedNs = delta
                }
            }
            prev = ts
        }
        lastTimestampNs = prev
        if (reportedNs > 0L) {
            runCatching { session.reportActualWorkDuration(reportedNs) }
        }
    }

    fun breakContinuity() {
        lastTimestampNs = 0L
    }

    fun close() {
        runCatching { session.close() }
    }

    companion object {
        private const val MIN_REPORT_NS = 1_000_000L // 1 ms
        private const val MAX_REPORT_NS = 250_000_000L // 250 ms (skip loading pauses)

        fun create(context: Context, targetHz: Int, log: (String) -> Unit): SessionAdpf? {
            val hz = targetHz.coerceIn(24, 240)
            val mgr = context.getSystemService(PerformanceHintManager::class.java) ?: return null
            val targetNs = 1_000_000_000L / hz
            val hintSession =
                try {
                    mgr.createHintSession(intArrayOf(Process.myTid()), targetNs)
                } catch (e: RuntimeException) {
                    AmphoraLog.w("ADPF createHintSession failed", e)
                    null
                }
            if (hintSession == null) {
                log("adpf: unavailable")
                return null
            }
            log("adpf: active (target=${hz}Hz / ${"%.2f".format(targetNs / 1_000_000.0)}ms)")
            return SessionAdpf(hintSession, targetNs)
        }
    }
}
