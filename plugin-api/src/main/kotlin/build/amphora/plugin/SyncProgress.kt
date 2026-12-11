package build.amphora.plugin

import android.os.DeadObjectException
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd

/**
 * Plugin-side wrapper around the host's optional oneway [ISyncProgress] and cooperative
 * [SyncRequest.cancelSignal] pipe.
 *
 * Progress updates are throttled to [PluginContract.PROGRESS_MIN_INTERVAL_MS] (<= 4 Hz), except
 * phase changes and completion updates, which are sent immediately. A dead host never throws:
 * calls return false and [isCancelled] turns true once either the host died or closed the cancel
 * pipe write-end. Thread-safe.
 */
public class SyncProgress internal constructor(
    /** The host's optional progress callback. */
    public val remote: ISyncProgress?,
    private val cancelSignal: ParcelFileDescriptor?,
    private val clock: () -> Long,
    private val cancelProbe: (ParcelFileDescriptor) -> Boolean,
) {
    /** Wraps [remote] and [cancelSignal] using the monotonic system clock and `Os.poll`. */
    public constructor(
        remote: ISyncProgress?,
        cancelSignal: ParcelFileDescriptor? = null,
    ) : this(remote, cancelSignal, SystemClock::elapsedRealtime, ::pollPipeClosed)

    private val lock = Any()
    private var lastSentAt = Long.MIN_VALUE
    private var lastPhase = -1

    @Volatile private var dead = false

    @Volatile private var cancelled = false

    /** True once the host closed [cancelSignal] or its progress binder died. */
    public val isCancelled: Boolean
        get() {
            if (cancelled || dead) return true
            val pfd = cancelSignal ?: return false
            if (cancelProbe(pfd)) {
                cancelled = true
                return true
            }
            return false
        }

    /** Reports progress to the host unless throttled; returns whether a callback was delivered. */
    public fun report(
        phase: Int,
        doneFiles: Int = 0,
        totalFiles: Int = 0,
        doneBytes: Long = 0L,
        totalBytes: Long = 0L,
        currentFile: String? = null,
    ): Boolean {
        val target = remote ?: return false
        return synchronized(lock) {
            if (dead) return false
            val now = clock()
            val phaseChanged = phase != lastPhase
            val complete = (totalFiles > 0 && doneFiles >= totalFiles) || (totalBytes > 0L && doneBytes >= totalBytes)
            if (!phaseChanged && !complete && lastSentAt != Long.MIN_VALUE &&
                now - lastSentAt < PluginContract.PROGRESS_MIN_INTERVAL_MS
            ) {
                return false
            }
            lastPhase = phase
            lastSentAt = now
            try {
                target.onProgress(phase, doneFiles, totalFiles, doneBytes, totalBytes, currentFile)
                true
            } catch (_: DeadObjectException) {
                dead = true
                false
            }
        }
    }

    internal companion object {
        private fun pollPipeClosed(pfd: ParcelFileDescriptor): Boolean = try {
            val fd = pfd.fileDescriptor ?: return false
            if (!fd.valid()) return true
            val pollFd = StructPollfd().apply {
                this.fd = fd
                events = (OsConstants.POLLIN or OsConstants.POLLHUP).toShort()
            }
            val rc = Os.poll(arrayOf(pollFd), 0)
            rc > 0 &&
                (pollFd.revents.toInt() and (OsConstants.POLLIN or OsConstants.POLLHUP or OsConstants.POLLERR)) != 0
        } catch (_: Throwable) {
            false
        }
    }
}
