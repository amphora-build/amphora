package build.amphora.plugin

import android.os.DeadObjectException
import android.os.SystemClock

/**
 * Plugin-side wrapper around the host's oneway [IInstallCallback].
 *
 * [onProgress] is throttled to [PluginContract.PROGRESS_MIN_INTERVAL_MS] (<= 4 Hz): updates inside
 * the interval are dropped, except completion (bytes or files done == total), which is always sent.
 * [onState] is never throttled and first flushes the latest dropped progress, so the host sees
 * accurate numbers at every transition. A dead host never throws: calls return false and
 * [isHostAlive] turns false. Thread-safe.
 */
public class InstallCallback internal constructor(
    /** The host's callback. */
    public val remote: IInstallCallback,
    private val clock: () -> Long,
) {
    /** Wraps [remote] using the monotonic system clock. */
    public constructor(remote: IInstallCallback) : this(remote, SystemClock::elapsedRealtime)

    private val lock = Any()
    private var lastSentAt = Long.MIN_VALUE
    private var pending: InstallProgress? = null
    private var sentBytesComplete = false
    private var sentFilesComplete = false

    @Volatile private var dead = false

    /** False once a call hit `DeadObjectException` or the host's binder died. */
    public val isHostAlive: Boolean get() = !dead

    /** Forwards [p] unless throttled; returns whether it was delivered. */
    public fun onProgress(p: InstallProgress): Boolean = synchronized(lock) {
        val now = clock()
        val bytesComplete = p.bytesTotal > 0 && p.bytesDone >= p.bytesTotal
        val filesComplete = p.filesTotal > 0 && p.filesDone >= p.filesTotal
        if (!bytesComplete) sentBytesComplete = false
        if (!filesComplete) sentFilesComplete = false
        val newlyComplete = (bytesComplete && !sentBytesComplete) || (filesComplete && !sentFilesComplete)
        if (!newlyComplete && lastSentAt != Long.MIN_VALUE &&
            now - lastSentAt < PluginContract.PROGRESS_MIN_INTERVAL_MS
        ) {
            pending = p
            return false
        }
        if (bytesComplete) sentBytesComplete = true
        if (filesComplete) sentFilesComplete = true
        sendProgress(p, now)
    }

    /** Forwards [s] immediately, after any dropped progress; returns whether it was delivered. */
    public fun onState(s: InstallState): Boolean = synchronized(lock) {
        pending?.let { sendProgress(it, clock()) }
        deliver { remote.onState(s) }
    }

    /** Reports [status] for [installId]. */
    public fun state(installId: String, status: Int): Boolean = onState(
        InstallState().apply {
            this.installId = installId
            this.status = status
        },
    )

    /** Reports `STATUS_DONE` with [result]. */
    public fun done(result: InstallResult): Boolean = onState(
        InstallState().apply {
            installId = result.installId
            status = InstallState.STATUS_DONE
            this.result = result
        },
    )

    /** Reports `STATUS_FAILED` with [error]. */
    public fun failed(installId: String, error: PluginError): Boolean = onState(
        InstallState().apply {
            this.installId = installId
            status = InstallState.STATUS_FAILED
            this.error = error
        },
    )

    internal fun markDead() {
        dead = true
    }

    private fun sendProgress(p: InstallProgress, now: Long): Boolean {
        pending = null
        lastSentAt = now
        return deliver { remote.onProgress(p) }
    }

    private inline fun deliver(call: () -> Unit): Boolean {
        if (dead) return false
        return try {
            call()
            true
        } catch (_: DeadObjectException) {
            dead = true
            false
        }
    }
}
