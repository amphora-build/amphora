package app.amphora.plugins

import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.amphora.AppGraph
import app.amphora.R
import app.amphora.plugin.ArtworkKind
import app.amphora.plugin.Capability
import app.amphora.plugin.PluginContract
import app.amphora.plugin.PluginException
import app.amphora.plugin.SourceGame
import app.amphora.plugin.host.ActiveInstall
import app.amphora.plugin.host.DiscoveredPlugin
import app.amphora.plugin.host.HandshakeResult
import app.amphora.plugin.host.ManagedGameRecord
import app.amphora.plugin.host.PluginSession
import app.amphora.sdk.library.Game
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The link to the plugin: binding, gone, failed, or handshaken. */
sealed interface CatalogConnection {
    data object Connecting : CatalogConnection

    /** Not enabled any more, or Android could not bind it. */
    data object Unavailable : CatalogConnection

    data class Failed(val message: String) : CatalogConnection

    data class Connected(val handshake: HandshakeResult) : CatalogConnection {
        val canInstall: Boolean get() = handshake.info.capabilities and Capability.INSTALL != 0
    }
}

data class CatalogUi(
    val connection: CatalogConnection = CatalogConnection.Connecting,
    val games: List<SourceGame> = emptyList(),
    /** Null once the last page is in. */
    val nextPageToken: String? = null,
    /** At least one page arrived since the catalog was (re)loaded. */
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val pageError: String? = null,
)

/** The game whose variants the user is looking at. */
sealed interface GameDetail {
    val sourceGameId: String

    data class Loading(override val sourceGameId: String) : GameDetail

    data class Failed(override val sourceGameId: String, val message: String) : GameDetail

    data class Ready(val game: SourceGame) : GameDetail {
        override val sourceGameId: String get() = game.sourceGameId
    }
}

/** What the screen shows besides the catalog: this plugin's installs and installed games. */
data class CatalogInstalls(
    val installs: List<ActiveInstall> = emptyList(),
    /** Managed games of this plugin keyed by `sourceGameId`. */
    val managed: Map<String, ManagedGameRecord> = emptyMap(),
    val games: List<Game> = emptyList(),
) {
    fun activeFor(sourceGameId: String): ActiveInstall? =
        installs.firstOrNull { it.sourceGameId == sourceGameId && !it.isTerminal }
}

class CatalogViewModel(private val graph: AppGraph, val pluginId: String) : ViewModel() {
    private val host = graph.plugins
    private var session: PluginSession? = null
    private var connectJob: Job? = null
    private var pageJob: Job? = null
    private val artwork = ConcurrentHashMap<String, Artwork>()

    private val _ui = MutableStateFlow(CatalogUi())
    val ui: StateFlow<CatalogUi> = _ui.asStateFlow()

    private val _detail = MutableStateFlow<GameDetail?>(null)
    val detail: StateFlow<GameDetail?> = _detail.asStateFlow()

    val plugin: StateFlow<DiscoveredPlugin?> =
        host.plugins
            .map { list -> list.firstOrNull { it.pluginId == pluginId } }
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000),
                host.plugins.value.firstOrNull {
                    it.pluginId ==
                        pluginId
                },
            )

    val installs: StateFlow<CatalogInstalls> =
        combine(host.installs, host.managedGames, graph.sdk.library.games) { installs, managed, games ->
            CatalogInstalls(
                installs.filter { it.pluginId == pluginId },
                managed.values.filter { it.pluginId == pluginId }.associateBy { it.sourceGameId },
                games.orEmpty(),
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CatalogInstalls())

    init {
        connect()
    }

    /** Binds (or re-binds) the plugin and loads the first page once it is ready. */
    fun connect() {
        connectJob?.cancel()
        pageJob?.cancel()
        _ui.value = CatalogUi()
        connectJob =
            viewModelScope.launch {
                val connected =
                    try {
                        host.connect(pluginId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _ui.update { it.copy(connection = CatalogConnection.Failed(pluginErrorText(e))) }
                        return@launch
                    }
                session = connected
                if (connected == null) {
                    _ui.update { it.copy(connection = CatalogConnection.Unavailable) }
                    return@launch
                }
                onHandshake(connected.state.value)
            }
    }

    /** The plugin's setup activity returned (whatever its result): ask the plugin where things stand now. */
    fun onSetupReturned() {
        val current = session?.takeIf { it.isAlive } ?: return connect()
        connectJob?.cancel()
        connectJob =
            viewModelScope.launch {
                try {
                    onHandshake(current.handshake())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _ui.update { it.copy(connection = CatalogConnection.Failed(pluginErrorText(e))) }
                }
            }
    }

    private fun onHandshake(handshake: HandshakeResult) {
        _ui.update { it.copy(connection = CatalogConnection.Connected(handshake)) }
        if (!handshake.needsSetup && !_ui.value.loaded) loadPage(null)
    }

    /** Drops the loaded pages and starts again from the first. */
    fun reload() {
        val current = session
        if (current == null || !current.isAlive) return connect()
        pageJob?.cancel()
        artwork.clear()
        _ui.update {
            it.copy(games = emptyList(), nextPageToken = null, loaded = false, loading = false, pageError = null)
        }
        loadPage(null)
    }

    fun loadMore() {
        val state = _ui.value
        if (state.loading || !state.loaded || state.nextPageToken == null) return
        loadPage(state.nextPageToken)
    }

    /** Retries the page that failed: the first one, or the next after the loaded ones. */
    fun retryPage() {
        val current = session
        if (current == null || !current.isAlive) return connect()
        val state = _ui.value
        loadPage(if (state.loaded) state.nextPageToken else null)
    }

    private fun loadPage(token: String?) {
        val current = session ?: return
        _ui.update { it.copy(loading = true, pageError = null) }
        pageJob =
            viewModelScope.launch {
                try {
                    val page = current.listGames(token, PluginContract.DEFAULT_PAGE_SIZE)
                    _ui.update { state ->
                        val known = state.games.mapTo(HashSet()) { it.sourceGameId }
                        val fresh = page.games.orEmpty().filterNotNull().filter { it.sourceGameId !in known }
                        state.copy(
                            games = state.games + fresh,
                            // A plugin that hands back the same token would page forever.
                            nextPageToken = page.nextPageToken?.takeIf { it != token },
                            loaded = true,
                            loading = false,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _ui.update { it.copy(loading = false, pageError = pluginErrorText(e)) }
                }
            }
    }

    /** Fetches [sourceGameId]'s details with all its variants. */
    fun openGame(sourceGameId: String) {
        val current = session ?: return
        _detail.value = GameDetail.Loading(sourceGameId)
        viewModelScope.launch {
            val result =
                try {
                    current.getGame(sourceGameId)?.let { GameDetail.Ready(it) }
                        ?: GameDetail.Failed(sourceGameId, graph.string(R.string.catalog_game_gone))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    GameDetail.Failed(sourceGameId, pluginErrorText(e))
                }
            if (_detail.value?.sourceGameId == sourceGameId) _detail.value = result
        }
    }

    fun closeGame() {
        _detail.value = null
    }

    /** Installs, updates or (with [verify]) repairs [game] at [variantId]; the host picks the directory. */
    fun install(game: SourceGame, variantId: String, verify: Boolean) {
        _detail.value = null
        graph.pluginAction(graph.string(R.string.msg_install_started, game.title.orEmpty())) {
            host.install(pluginId, game.sourceGameId, variantId, verify = verify)
        }
    }

    fun control(install: ActiveInstall, action: Int) = graph.controlInstall(install, action)

    fun retry(install: ActiveInstall) = graph.retryInstall(install)

    /**
     * The cover of [sourceGameId], downsampled for a list row, or null when the plugin has none.
     * Read once per catalog load: misses are remembered too.
     */
    suspend fun cover(sourceGameId: String): ImageBitmap? {
        artwork[sourceGameId]?.let { return it.bitmap }
        val current = session ?: return null
        val bitmap =
            try {
                current.openArtwork(sourceGameId, ArtworkKind.COVER)?.let { pfd ->
                    withContext(Dispatchers.IO) {
                        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { decode(it) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: PluginException) {
                null
            } catch (_: IOException) {
                null
            }
        artwork[sourceGameId] = Artwork(bitmap)
        return bitmap
    }

    private class Artwork(val bitmap: ImageBitmap?)

    private companion object {
        /** Artwork larger than this is not a cover; the pipe is closed, which stops the plugin. */
        const val MAX_ARTWORK_BYTES = 8 * 1024 * 1024
        const val THUMB_PX = 256

        fun decode(input: InputStream): ImageBitmap? {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_ARTWORK_BYTES) return null
            }
            val bytes = out.toByteArray()
            if (bytes.isEmpty()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= THUMB_PX) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
        }
    }
}
