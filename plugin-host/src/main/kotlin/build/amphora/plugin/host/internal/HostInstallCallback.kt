package build.amphora.plugin.host.internal

import android.os.Binder
import build.amphora.plugin.IInstallCallback
import build.amphora.plugin.InstallProgress
import build.amphora.plugin.InstallState
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.channels.Channel

/** One callback event, in the order the plugin sent it. */
internal sealed interface InstallEvent {
    /** Coalesced wakeup: consumer calls [HostInstallCallback.drainLatestProgress] for the latest snapshot. */
    data object ProgressSignal : InstallEvent

    class State(val state: InstallState) : InstallEvent

    /** The plugin queued more than [HostInstallCallback.MAX_QUEUED_STATES] unread state events. */
    data object Overflow : InstallEvent
}

/**
 * The host's `IInstallCallback` for one start or attach. It never blocks the (oneway) Binder
 * thread: calls from any UID other than [pluginUid] are dropped (a oneway caller cannot be sent an
 * exception).
 *
 * Uses a single `UNLIMITED` channel so terminal [InstallState] events (`STATUS_DONE`) are never
 * dropped, while coalescing high-frequency [InstallProgress] updates into a single lock-free
 * [AtomicReference] slot and tripping [InstallEvent.Overflow] if more than [MAX_QUEUED_STATES]
 * unread [InstallState] items accumulate.
 */
internal class HostInstallCallback(
    private val pluginUid: Int,
    private val callingUid: () -> Int = Binder::getCallingUid,
) : IInstallCallback.Stub() {
    val events: Channel<InstallEvent> = Channel(Channel.UNLIMITED)

    private val latestProgress = AtomicReference<InstallProgress?>(null)
    private val pendingProgress = AtomicBoolean(false)
    private val queuedStates = AtomicInteger(0)
    private val overflowed = AtomicBoolean(false)

    override fun onProgress(p: InstallProgress) {
        if (callingUid() != pluginUid || overflowed.get()) return
        latestProgress.set(p)
        if (pendingProgress.compareAndSet(false, true)) {
            events.trySend(InstallEvent.ProgressSignal)
        }
    }

    override fun onState(s: InstallState) {
        if (callingUid() != pluginUid || overflowed.get()) return
        if (queuedStates.incrementAndGet() > MAX_QUEUED_STATES) {
            if (overflowed.compareAndSet(false, true)) {
                events.trySend(InstallEvent.Overflow)
                events.close()
            }
            return
        }
        events.trySend(InstallEvent.State(s))
    }

    /**
     * Drains the latest coalesced progress snapshot. Clears [pendingProgress] BEFORE reading
     * [latestProgress] so a concurrent producer cannot miss a wakeup.
     */
    fun drainLatestProgress(): InstallProgress? {
        pendingProgress.set(false)
        return latestProgress.getAndSet(null)
    }

    /** Records that one queued [InstallEvent.State] has been dequeued by the consumer. */
    fun onStateConsumed() {
        queuedStates.decrementAndGet()
    }

    /** Stops accepting events; queued ones are still delivered. */
    fun close() {
        events.close()
    }

    internal companion object {
        const val MAX_QUEUED_STATES: Int = 1_000
    }
}
