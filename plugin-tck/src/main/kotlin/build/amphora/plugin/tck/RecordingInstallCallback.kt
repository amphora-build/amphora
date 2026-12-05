package build.amphora.plugin.tck

import android.os.Binder
import android.os.SystemClock
import build.amphora.plugin.IInstallCallback
import build.amphora.plugin.InstallProgress
import build.amphora.plugin.InstallState
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Host-side [IInstallCallback] that records every event with its arrival time and lets a test
 * wait for states in order, without sleeping. Calls from any UID other than [pluginUid] are
 * counted in [foreignCalls] and otherwise ignored, as a host must.
 */
public class RecordingInstallCallback(private val pluginUid: Int) : IInstallCallback.Stub() {
    /** One `onProgress` call and its arrival time on the monotonic clock. */
    public class TimedProgress(public val atMs: Long, public val progress: InstallProgress)

    internal var callingUid: () -> Int = Binder::getCallingUid
    internal var clock: () -> Long = SystemClock::elapsedRealtime

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val stateLog = mutableListOf<InstallState>()
    private val progressLog = mutableListOf<TimedProgress>()
    private var cursor = 0

    /** Calls that did not come from the plugin UID. */
    public var foreignCalls: Int = 0
        private set

    /** Every state received so far. */
    public val states: List<InstallState> get() = lock.withLock { stateLog.toList() }

    /** Every progress update received so far. */
    public val progress: List<TimedProgress> get() = lock.withLock { progressLog.toList() }

    override fun onProgress(p: InstallProgress) {
        record { progressLog += TimedProgress(clock(), p) }
    }

    override fun onState(s: InstallState) {
        record { stateLog += s }
    }

    /**
     * Waits up to [timeoutMs] for the next state, after the one the previous call returned,
     * that matches [predicate]; null on timeout. Skipped states stay in [states].
     */
    public fun awaitState(timeoutMs: Long, predicate: (InstallState) -> Boolean): InstallState? = lock.withLock {
        var left = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        var found: InstallState? = null
        while (found == null && (cursor < stateLog.size || left > 0)) {
            if (cursor < stateLog.size) {
                val s = stateLog[cursor++]
                if (predicate(s)) found = s
            } else {
                left = changed.awaitNanos(left)
            }
        }
        found
    }

    /** [awaitState] for one of [statuses]. */
    public fun awaitStatus(timeoutMs: Long, vararg statuses: Int): InstallState? =
        awaitState(timeoutMs) { it.status in statuses }

    /** [awaitState] for `DONE`, `FAILED` or `CANCELLED`. */
    public fun awaitTerminal(timeoutMs: Long): InstallState? = awaitStatus(timeoutMs, *TERMINAL)

    /** Waits up to [timeoutMs] until at least [count] progress updates arrived. */
    public fun awaitProgress(count: Int, timeoutMs: Long): Boolean = lock.withLock {
        var left = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (progressLog.size < count && left > 0) left = changed.awaitNanos(left)
        progressLog.size >= count
    }

    private inline fun record(block: () -> Unit) {
        lock.withLock {
            if (callingUid() != pluginUid) {
                foreignCalls++
            } else {
                block()
                changed.signalAll()
            }
        }
    }

    private companion object {
        val TERMINAL = intArrayOf(InstallState.STATUS_DONE, InstallState.STATUS_FAILED, InstallState.STATUS_CANCELLED)
    }
}

/** Progress-rate checks for the `<= 4 Hz` callback contract. */
public object ProgressRate {
    /** The most timestamps (ms, any order) inside any half-open window of [windowMs]. */
    public fun peakCount(timestampsMs: List<Long>, windowMs: Long = 1000): Int {
        val sorted = timestampsMs.sorted()
        var start = 0
        var peak = 0
        for (end in sorted.indices) {
            while (sorted[end] - sorted[start] >= windowMs) start++
            peak = maxOf(peak, end - start + 1)
        }
        return peak
    }
}
