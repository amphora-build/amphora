package build.amphora.plugin.host

import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.TransactionTooLargeException
import build.amphora.plugin.Capability
import build.amphora.plugin.CatalogFeed
import build.amphora.plugin.CatalogPage
import build.amphora.plugin.IFileBroker
import build.amphora.plugin.IGameSourcePlugin
import build.amphora.plugin.ISyncProgress
import build.amphora.plugin.LaunchPlan
import build.amphora.plugin.LaunchPrepareRequest
import build.amphora.plugin.PluginContract
import build.amphora.plugin.PluginError
import build.amphora.plugin.PluginException
import build.amphora.plugin.SourceGame
import build.amphora.plugin.SyncRequest
import build.amphora.plugin.SyncResult
import build.amphora.plugin.UnsupportedCapabilityException
import build.amphora.plugin.host.internal.ParcelSize
import build.amphora.plugin.host.internal.PluginConnection
import build.amphora.plugin.pluginError
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A bound, handshaken plugin, from [PluginHost.connect]. Catalog calls are data-plane: at most
 * [PluginHost.DATA_PLANE_PERMITS] run at once per plugin, leaving Binder threads for control calls.
 * Failures arrive as [PluginException]; once the plugin process dies [isAlive] turns false and the
 * next [PluginHost.connect] binds afresh.
 */
public class PluginSession internal constructor(
    /** The plugin, as discovered when the session was bound. */
    public val plugin: DiscoveredPlugin,
    handshake: HandshakeResult,
    private val connection: PluginConnection,
    private val dataPlane: Semaphore,
    private val io: CoroutineContext,
    private val handshaker: (IGameSourcePlugin) -> HandshakeResult,
    private val onDead: (PluginSession) -> Unit,
    private val handshakeTimeoutMs: Long = 15_000L,
    private val controlTimeoutMs: Long = 30_000L,
) {
    private val alive = AtomicBoolean(true)
    private val _state = MutableStateFlow(handshake)

    /** The latest handshake: setup state, account name and the verified `setupIntent`. */
    public val state: StateFlow<HandshakeResult> = _state.asStateFlow()

    /** False once the plugin process died or the session was closed. */
    public val isAlive: Boolean get() = alive.get()

    /** Handshakes again, e.g. after the plugin's setup activity returned; updates [state]. */
    public suspend fun handshake(): HandshakeResult =
        callWithWatchdog(handshakeTimeoutMs, handshaker).also { _state.value = it }

    /**
     * One catalog page. [pageSize] is clamped to `1..MAX_PAGE_SIZE`; a page whose estimated parcel
     * exceeds `MAX_PAGE_BYTES` (64 KB) is rejected with `CODE_CORRUPT`.
     */
    public suspend fun listGames(
        pageToken: String? = null,
        pageSize: Int = PluginContract.DEFAULT_PAGE_SIZE,
    ): CatalogPage {
        requireCapability(Capability.CATALOG)
        val size = pageSize.coerceIn(1, PluginContract.MAX_PAGE_SIZE)
        val page: CatalogPage? = dataCall { it.listGames(pageToken, size) }
        if (page == null ||
            page.games.orEmpty().size > PluginContract.MAX_PAGE_SIZE ||
            ParcelSize.catalogPage(page) > PluginContract.MAX_PAGE_BYTES
        ) {
            throw PluginException(
                pluginError(PluginError.CODE_CORRUPT, "The plugin returned an invalid or oversized catalog page"),
            )
        }
        return page
    }

    /** Whether the plugin declared [Capability.SEARCH]. */
    public val supportsSearch: Boolean get() = (_state.value.info.capabilities and Capability.SEARCH) != 0

    /** Whether the plugin declared [Capability.LAUNCH_PREPARE]. */
    public val supportsLaunchPrepare: Boolean
        get() = (_state.value.info.capabilities and Capability.LAUNCH_PREPARE) != 0

    /** Whether the plugin declared [Capability.CLOUD_SYNC]. */
    public val supportsCloudSync: Boolean
        get() = (_state.value.info.capabilities and Capability.CLOUD_SYNC) != 0

    /** Browsable feeds declared by the plugin when [Capability.FEEDS] is set. */
    public val feeds: List<CatalogFeed>
        get() = if ((_state.value.info.capabilities and Capability.FEEDS) != 0) {
            _state.value.info.feeds.orEmpty().filterNotNull().filter { !it.id.isNullOrBlank() }
        } else {
            emptyList()
        }

    /**
     * One page of a declared feed. Requires [Capability.FEEDS]; [pageSize] is clamped to
     * `1..MAX_PAGE_SIZE` and pages exceeding `MAX_PAGE_BYTES` (64 KB) are rejected with `CODE_CORRUPT`.
     */
    public suspend fun listFeedGames(
        feedId: String,
        pageToken: String? = null,
        pageSize: Int = PluginContract.DEFAULT_PAGE_SIZE,
    ): CatalogPage {
        requireCapability(Capability.FEEDS)
        val size = pageSize.coerceIn(1, PluginContract.MAX_PAGE_SIZE)
        val page: CatalogPage? = dataCall { it.listFeedGames(feedId, pageToken, size) }
        if (page == null ||
            page.games.orEmpty().size > PluginContract.MAX_PAGE_SIZE ||
            ParcelSize.catalogPage(page) > PluginContract.MAX_PAGE_BYTES
        ) {
            throw PluginException(
                pluginError(PluginError.CODE_CORRUPT, "The plugin returned an invalid or oversized feed page"),
            )
        }
        return page
    }

    /**
     * One search result page. Requires [Capability.SEARCH]; [pageSize] is clamped to
     * `1..MAX_PAGE_SIZE` and pages exceeding `MAX_PAGE_BYTES` (64 KB) are rejected with `CODE_CORRUPT`.
     */
    public suspend fun searchGames(
        query: String,
        pageToken: String? = null,
        pageSize: Int = PluginContract.DEFAULT_PAGE_SIZE,
    ): CatalogPage {
        requireCapability(Capability.SEARCH)
        val size = pageSize.coerceIn(1, PluginContract.MAX_PAGE_SIZE)
        val page: CatalogPage? = dataCall { it.searchGames(query, pageToken, size) }
        if (page == null ||
            page.games.orEmpty().size > PluginContract.MAX_PAGE_SIZE ||
            ParcelSize.catalogPage(page) > PluginContract.MAX_PAGE_BYTES
        ) {
            throw PluginException(
                pluginError(PluginError.CODE_CORRUPT, "The plugin returned an invalid or oversized search page"),
            )
        }
        return page
    }

    /** Details of [sourceGameId] with all variants, or null when the plugin does not know it. */
    public suspend fun getGame(sourceGameId: String): SourceGame? {
        requireCapability(Capability.CATALOG)
        return dataCall { it.getGame(sourceGameId) }
    }

    /** Read end of a pipe streaming the artwork ([build.amphora.plugin.ArtworkKind]); close it to cancel. */
    public suspend fun openArtwork(sourceGameId: String, kind: String): ParcelFileDescriptor? {
        requireCapability(Capability.CATALOG)
        return dataCall { it.openArtwork(sourceGameId, kind) }
    }

    internal suspend fun prepareLaunch(
        req: LaunchPrepareRequest,
        runtimeDir: IFileBroker,
        sessionDir: IFileBroker,
    ): LaunchPlan? {
        requireCapability(Capability.LAUNCH_PREPARE)
        return callWithWatchdog(controlTimeoutMs) { it.prepareLaunch(req, runtimeDir, sessionDir) }
    }

    internal suspend fun notifySessionEnded(sessionId: String, sourceGameId: String) {
        requireCapability(Capability.LAUNCH_PREPARE)
        callWithWatchdog(controlTimeoutMs) { it.notifySessionEnded(sessionId, sourceGameId) }
    }

    internal suspend fun syncSaves(
        req: SyncRequest,
        saves: IFileBroker,
        progress: ISyncProgress?,
        timeoutMs: Long = SYNC_TIMEOUT_MS,
    ): SyncResult {
        requireCapability(Capability.CLOUD_SYNC)
        return callWithWatchdog(timeoutMs) { it.syncSaves(req, saves, progress) }
    }

    internal fun requireCapability(bit: Int) {
        if (_state.value.info.capabilities and bit == 0) {
            throw UnsupportedCapabilityException("${plugin.pluginId} does not declare capability $bit")
        }
    }

    internal suspend fun <T> dataCall(block: (IGameSourcePlugin) -> T): T = dataPlane.withPermit {
        if (!isAlive) {
            throw PluginException(
                pluginError(PluginError.CODE_UNKNOWN, "Plugin disconnected", retryable = true),
            )
        }
        callWithWatchdog(controlTimeoutMs, block)
    }

    /**
     * Runs a blocking Binder call with a watchdog timeout; if the remote plugin hangs beyond
     * [timeoutMs], immediately closes/unbinds the session and throws a retryable [PluginException]
     * without waiting for the hung Binder thread to return.
     */
    internal suspend fun <T> callWithWatchdog(timeoutMs: Long = controlTimeoutMs, block: (IGameSourcePlugin) -> T): T {
        val dispatcher = (io[ContinuationInterceptor] as? CoroutineDispatcher) ?: Dispatchers.IO
        val outcome = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Result<T>> { continuation ->
                dispatcher.dispatch(EmptyCoroutineContext) {
                    if (!continuation.isActive) return@dispatch
                    val result = runCatching { block(connection.plugin) }
                    continuation.resume(result) { _, late, _ ->
                        // Artwork may return an open pipe after the client cancelled or timed out.
                        runCatching { (late.getOrNull() as? ParcelFileDescriptor)?.close() }
                    }
                }
            }
        } ?: run {
            onDead(this)
            throw PluginException(
                pluginError(
                    PluginError.CODE_UNKNOWN,
                    "Plugin ${plugin.pluginId} did not respond in time",
                    retryable = true,
                ),
            )
        }
        return outcome.getOrElse { e ->
            when (e) {
                is CancellationException -> throw e
                is PluginException -> throw e
                is TransactionTooLargeException -> {
                    throw PluginException(
                        pluginError(PluginError.CODE_CORRUPT, "Plugin IPC response too large", retryable = false),
                        e,
                    )
                }
                is RemoteException -> {
                    onDead(this)
                    throw PluginException(
                        pluginError(PluginError.CODE_UNKNOWN, "The plugin stopped", retryable = true),
                        e,
                    )
                }
                is RuntimeException -> throw PluginException.fromRemote(e)
                else -> throw e
            }
        }
    }

    /** Runs a Binder call on [io], mapping remote failures to [PluginException]. */
    internal suspend fun <T> call(block: (IGameSourcePlugin) -> T): T = try {
        withContext(io) { block(connection.plugin) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: PluginException) {
        throw e
    } catch (e: TransactionTooLargeException) {
        throw PluginException(
            pluginError(PluginError.CODE_CORRUPT, "Plugin IPC response too large", retryable = false),
            e,
        )
    } catch (e: RemoteException) {
        // DeadObjectException and friends: the plugin process is gone.
        onDead(this)
        throw PluginException(pluginError(PluginError.CODE_UNKNOWN, "The plugin stopped", retryable = true), e)
    } catch (e: RuntimeException) {
        throw PluginException.fromRemote(e)
    }

    /** Marks the session dead and unbinds; returns false when it already was. */
    internal fun close(): Boolean {
        if (!alive.compareAndSet(true, false)) return false
        connection.unbind()
        return true
    }

    private companion object {
        /** Generous watchdog for large cloud save transfers (up to 3 minutes). */
        const val SYNC_TIMEOUT_MS: Long = 180_000L
    }
}
