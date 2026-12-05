package build.amphora.plugin.host.internal

import android.os.Binder
import build.amphora.plugin.IInstallCallback
import build.amphora.plugin.InstallProgress
import build.amphora.plugin.InstallState
import kotlinx.coroutines.channels.Channel

/** One callback event, in the order the plugin sent it. */
internal sealed interface InstallEvent {
    class Progress(val progress: InstallProgress) : InstallEvent

    class State(val state: InstallState) : InstallEvent
}

/**
 * The host's `IInstallCallback` for one start or attach. It never blocks the (oneway) Binder
 * thread: events from [pluginUid] are queued on [events] for the host to apply in order, and
 * calls from any other UID are dropped (a oneway caller cannot be sent an exception).
 */
internal class HostInstallCallback(
    private val pluginUid: Int,
    private val callingUid: () -> Int = Binder::getCallingUid,
) : IInstallCallback.Stub() {
    val events: Channel<InstallEvent> = Channel(Channel.UNLIMITED)

    override fun onProgress(p: InstallProgress) {
        if (callingUid() == pluginUid) events.trySend(InstallEvent.Progress(p))
    }

    override fun onState(s: InstallState) {
        if (callingUid() == pluginUid) events.trySend(InstallEvent.State(s))
    }

    /** Stops accepting events; queued ones are still delivered. */
    fun close() {
        events.close()
    }
}
