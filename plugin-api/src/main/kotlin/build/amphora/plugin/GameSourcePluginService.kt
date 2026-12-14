package build.amphora.plugin

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Base class of a plugin's exported bound service (declare it with
 * [PluginContract.ACTION_GAME_SOURCE_PLUGIN] and the `META_*` meta-data).
 *
 * The base class handles the protocol mechanics so subclasses only translate their store:
 * - every handler receives `callerUid` ([Binder.getCallingUid]); key install ids and host
 *   approval by it so one host can never see or control another host's tasks;
 * - `handshake` rejects hosts whose `[hostMinApiVersion, hostApiVersion]` excludes
 *   [PluginContract.API_VERSION] and fills the identity fields of [PluginInfo];
 * - `listGames` rejects `pageSize < 1` and clamps it to [PluginContract.MAX_PAGE_SIZE];
 * - `controlInstall` rejects unknown actions;
 * - install calls wrap the host objects in [FileBroker] and [InstallCallback] (throttled to
 *   <= 4 Hz) and watch the callback binder, calling [onHostDisconnected] when that host dies;
 * - a [PluginException] thrown by a handler reaches the host intact (see [PluginException.fromRemote]).
 *
 * Handlers run on Binder threads and must return within 10 s; long work belongs in a
 * user-initiated data transfer job (API 34+) or a `dataSync` foreground service.
 */
public abstract class GameSourcePluginService : Service() {
    /** Reverse-domain id, matching the `META_PLUGIN_ID` meta-data. */
    protected abstract val pluginId: String

    /** User-visible name. */
    protected abstract val displayName: String

    /** The plugin's own version string. */
    protected abstract val implVersion: String

    /** [Capability] bits this plugin implements. */
    protected abstract val capabilities: Int

    /**
     * Reports setup state for [callerUid]: `state`, `accountName`, `setupHint` and `setupIntent`.
     * `pluginId`, `displayName`, `apiVersion`, `implVersion` and `capabilities` are filled in by
     * the base class. Must be re-entrant: hosts call it on every bind.
     */
    protected abstract fun onHandshake(callerUid: Int, host: HostInfo): PluginInfo

    /** One catalog page; `pageSize` is already within `1..MAX_PAGE_SIZE`, the parcel must stay under 64 KB. */
    protected open fun onListGames(callerUid: Int, pageToken: String?, pageSize: Int): CatalogPage = unsupported()

    /** One search result page (requires [Capability.SEARCH]); `pageSize` is clamped to `1..MAX_PAGE_SIZE`. */
    protected open fun onSearchGames(callerUid: Int, query: String, pageToken: String?, pageSize: Int): CatalogPage =
        unsupported()

    /** One page of a feed listed in `PluginInfo.feeds` (requires [Capability.FEEDS]). */
    protected open fun onListFeedGames(
        callerUid: Int,
        feedId: String,
        pageToken: String?,
        pageSize: Int,
    ): CatalogPage = unsupported()

    /** Details with all variants, or null for an unknown id. */
    protected open fun onGetGame(callerUid: Int, sourceGameId: String): SourceGame? = unsupported()

    /** Artwork read end, usually from [createArtworkPipe]; null when there is none. */
    protected open fun onOpenArtwork(callerUid: Int, sourceGameId: String, kind: String): ParcelFileDescriptor? = null

    /** Starts or converges an install and returns an id unique for [callerUid]; report on [cb]. */
    protected open fun onStartInstall(
        callerUid: Int,
        req: InstallRequest,
        sink: FileBroker,
        cb: InstallCallback,
    ): String = unsupported()

    /** Re-attaches [installId] of [callerUid] to new host objects and replays its state on [cb]. */
    protected open fun onAttachInstall(
        callerUid: Int,
        installId: String,
        sink: FileBroker,
        cb: InstallCallback,
    ): Unit = unsupported()

    /** Applies an [InstallAction] to [installId] of [callerUid]. */
    protected open fun onControlInstall(callerUid: Int, installId: String, action: Int): Unit = unsupported()

    /**
     * The host [callerUid] watching [installId] died. Keep the task running and stop using its
     * broker for new files (`STATUS_WAITING_HOST`); the host resumes with `attachInstall`.
     */
    protected open fun onHostDisconnected(callerUid: Int, installId: String): Unit = Unit

    /**
     * Prepares optional per-launch runtime state (requires [Capability.LAUNCH_PREPARE]).
     * [runtimeDir] persists across launches of this plugin; [sessionDir] is ephemeral and deleted
     * when the session ends. Both brokers are revoked as soon as this method returns.
     * Return null to launch the game executable directly with no overrides.
     */
    protected open fun onPrepareLaunch(
        callerUid: Int,
        req: LaunchPrepareRequest,
        runtimeDir: FileBroker,
        sessionDir: FileBroker,
    ): LaunchPlan? = null

    /**
     * Best-effort notification that the session started for [sessionId] / [sourceGameId] has ended
     * or failed to start (requires [Capability.LAUNCH_PREPARE]).
     */
    protected open fun onSessionEnded(callerUid: Int, sessionId: String, sourceGameId: String): Unit = Unit

    /**
     * Stateless cloud save synchronization (requires [Capability.CLOUD_SYNC]).
     * [saves] is a multi-root [FileBroker] exposing [CloudSaveRoots.ALL] and is revoked as soon as
     * this method returns. Report optional progress and poll cancellation through [progress].
     */
    protected open fun onSyncSaves(
        callerUid: Int,
        req: SyncRequest,
        saves: FileBroker,
        progress: SyncProgress,
    ): SyncResult = unsupported()

    /**
     * Returns the read end of a reliable pipe and runs [writer] on a background thread with the
     * write end. The pipe closes when [writer] returns, or reports its exception to the reader;
     * when the host closes the read end to cancel, writes fail with `EPIPE`, which ends [writer].
     */
    protected fun createArtworkPipe(writer: (OutputStream) -> Unit): ParcelFileDescriptor {
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        artworkExecutor.value.execute {
            try {
                // On Android, a stream over a FileDescriptor does not own it: close the PFD itself.
                writer(FileOutputStream(write.fileDescriptor))
                write.close()
            } catch (e: Exception) {
                runCatching { write.closeWithError(e.message ?: e.javaClass.name) }
            }
        }
        return read
    }

    final override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        val active = synchronized(watches) {
            watches.values.toList().also { watches.clear() }
        }
        active.forEach(::unlink)
        if (artworkExecutor.isInitialized()) artworkExecutor.value.shutdownNow()
        super.onDestroy()
    }

    internal var callingUid: () -> Int = Binder::getCallingUid

    private val artworkExecutor: Lazy<ExecutorService> =
        lazy {
            ThreadPoolExecutor(
                4,
                4,
                30L,
                TimeUnit.SECONDS,
                LinkedBlockingQueue(64),
                { r -> Thread(r, "amphora-plugin-artwork").apply { isDaemon = true } },
                ThreadPoolExecutor.AbortPolicy(),
            ).apply { allowCoreThreadTimeOut(true) }
        }

    private val watches = HashMap<Pair<Int, String>, Watch>()

    private class Watch(val binder: IBinder, val recipient: IBinder.DeathRecipient)

    /** Links the death of [cb]'s host to [onHostDisconnected], replacing an earlier watch of the same task. */
    private fun watch(callerUid: Int, installId: String, cb: InstallCallback) {
        val key = callerUid to installId
        val binder = cb.remote.asBinder()
        val recipient =
            object : IBinder.DeathRecipient {
                override fun binderDied() {
                    cb.markDead()
                    // A newer attachInstall may have replaced this watch; only the current one reports.
                    val current = synchronized(watches) {
                        watches[key]?.recipient === this &&
                            watches.remove(key) != null
                    }
                    if (current) onHostDisconnected(callerUid, installId)
                }
            }
        synchronized(watches) { watches.put(key, Watch(binder, recipient)) }?.let { unlink(it) }
        try {
            binder.linkToDeath(recipient, 0)
        } catch (_: RemoteException) {
            recipient.binderDied()
        }
    }

    private fun unwatch(callerUid: Int, installId: String) {
        synchronized(watches) { watches.remove(callerUid to installId) }?.let { unlink(it) }
    }

    private fun unlink(watch: Watch) {
        runCatching { watch.binder.unlinkToDeath(watch.recipient, 0) }
    }

    private inline fun <T> call(block: (callerUid: Int) -> T): T {
        val uid = callingUid()
        try {
            return block(uid)
        } catch (e: PluginException) {
            throw e.toBinderException()
        }
    }

    private val binder =
        object : IGameSourcePlugin.Stub() {
            override fun handshake(host: HostInfo): PluginInfo = call { uid ->
                if (host.hostMinApiVersion > PluginContract.API_VERSION ||
                    host.hostApiVersion < PluginContract.API_VERSION
                ) {
                    throw PluginException(
                        pluginError(
                            PluginError.CODE_UNSUPPORTED,
                            "Plugin API ${PluginContract.API_VERSION} is outside host range " +
                                "${host.hostMinApiVersion}..${host.hostApiVersion}",
                        ),
                    )
                }
                onHandshake(uid, host).apply {
                    pluginId = this@GameSourcePluginService.pluginId
                    displayName = this@GameSourcePluginService.displayName
                    apiVersion = PluginContract.API_VERSION
                    implVersion = this@GameSourcePluginService.implVersion
                    capabilities = this@GameSourcePluginService.capabilities
                }
            }

            override fun listGames(pageToken: String?, pageSize: Int): CatalogPage = call { uid ->
                require(pageSize >= 1) { "pageSize must be >= 1, was $pageSize" }
                onListGames(uid, pageToken, pageSize.coerceAtMost(PluginContract.MAX_PAGE_SIZE))
            }

            override fun getGame(sourceGameId: String): SourceGame? = call { uid -> onGetGame(uid, sourceGameId) }

            override fun openArtwork(sourceGameId: String, kind: String): ParcelFileDescriptor? =
                call { uid -> onOpenArtwork(uid, sourceGameId, kind) }

            override fun startInstall(req: InstallRequest, sink: IFileBroker, cb: IInstallCallback): String =
                call { uid ->
                    val callback = InstallCallback(cb)
                    onStartInstall(uid, req, FileBroker(sink), callback).also { watch(uid, it, callback) }
                }

            override fun attachInstall(installId: String, sink: IFileBroker, cb: IInstallCallback) {
                call { uid ->
                    val callback = InstallCallback(cb)
                    onAttachInstall(uid, installId, FileBroker(sink), callback)
                    watch(uid, installId, callback)
                }
            }

            override fun controlInstall(installId: String, action: Int) {
                call { uid ->
                    require(action in InstallAction.PAUSE..InstallAction.FORGET) { "Unknown install action $action" }
                    onControlInstall(uid, installId, action)
                    if (action == InstallAction.FORGET) unwatch(uid, installId)
                }
            }

            override fun searchGames(query: String, pageToken: String?, pageSize: Int): CatalogPage = call { uid ->
                require(pageSize >= 1) { "pageSize must be >= 1, was $pageSize" }
                onSearchGames(uid, query, pageToken, pageSize.coerceAtMost(PluginContract.MAX_PAGE_SIZE))
            }

            override fun listFeedGames(feedId: String, pageToken: String?, pageSize: Int): CatalogPage = call { uid ->
                require(pageSize >= 1) { "pageSize must be >= 1, was $pageSize" }
                onListFeedGames(uid, feedId, pageToken, pageSize.coerceAtMost(PluginContract.MAX_PAGE_SIZE))
            }

            override fun prepareLaunch(
                req: LaunchPrepareRequest,
                runtimeDir: IFileBroker,
                sessionDir: IFileBroker,
            ): LaunchPlan? = call { uid ->
                onPrepareLaunch(uid, req, FileBroker(runtimeDir), FileBroker(sessionDir))
            }

            override fun notifySessionEnded(sessionId: String, sourceGameId: String) {
                call { uid -> onSessionEnded(uid, sessionId, sourceGameId) }
            }

            override fun syncSaves(req: SyncRequest, saves: IFileBroker, progress: ISyncProgress?): SyncResult =
                call { uid ->
                    require(req.direction in SyncDirection.DOWNLOAD..SyncDirection.MANUAL) {
                        "Unknown sync direction ${req.direction}"
                    }
                    require(req.resolution in SyncResolution.AUTO..SyncResolution.KEEP_REMOTE) {
                        "Unknown sync resolution ${req.resolution}"
                    }
                    val cancelPfd = req.cancelSignal
                    try {
                        onSyncSaves(uid, req, FileBroker(saves), SyncProgress(progress, cancelPfd))
                    } finally {
                        if (cancelPfd != null) runCatching { cancelPfd.close() }
                    }
                }
        }
}
