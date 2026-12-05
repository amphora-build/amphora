package app.amphora.plugins

import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.amphora.AppGraph
import app.amphora.Message
import app.amphora.R
import app.amphora.plugin.ArtworkKind
import app.amphora.plugin.Capability
import app.amphora.plugin.CatalogFeed
import app.amphora.plugin.InstallState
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
        val canSearch: Boolean get() = handshake.info.capabilities and Capability.SEARCH != 0
        val canFeeds: Boolean get() = handshake.info.capabilities and Capability.FEEDS != 0
        val feeds: List<CatalogFeed>
            get() = if (canFeeds) {
                handshake.info.feeds.orEmpty().filterNotNull().filter { !it.id.isNullOrBlank() }
            } else {
                emptyList()
            }
    }
}

/** Host-side 3-state filter applied over any source catalog or feed. */
enum class CatalogFilter {
    All,
    Installable,
    Installed,
}

data class CatalogUi(
    val connection: CatalogConnection = CatalogConnection.Connecting,
    /** Null = user's own library (`listGames`); non-null = plugin feed (`listFeedGames`). */
    val selectedFeedId: String? = null,
    val filter: CatalogFilter = CatalogFilter.All,
    val games: List<SourceGame> = emptyList(),
    /** Null once the last page is in. */
    val nextPageToken: String? = null,
    /** At least one page arrived since the catalog/feed was (re)loaded. */
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val pageError: String? = null,
    val query: String = "",
    val searchResults: List<SourceGame> = emptyList(),
    val searchNextPageToken: String? = null,
    val searching: Boolean = false,
    val searchLoaded: Boolean = false,
    val searchError: String? = null,
) {
    val trimmedQuery: String get() = query.trim()

    val isRemoteSearch: Boolean
        get() = (connection as? CatalogConnection.Connected)?.canSearch == true && trimmedQuery.length >= 2

    fun filteredGames(installs: CatalogInstalls): List<SourceGame> {
        if (filter == CatalogFilter.Installed && !isRemoteSearch) {
            val loadedById = (games + searchResults).associateBy { it.sourceGameId }
            val installedItems = installs.managed.values.map { rec ->
                loadedById[rec.sourceGameId] ?: SourceGame().apply {
                    sourceGameId = rec.sourceGameId
                    title = installs.sdkGameFor(rec.sourceGameId)?.title ?: rec.sourceGameId
                    variants = emptyList()
                }
            }
            return if (trimmedQuery.isEmpty()) {
                installedItems
            } else {
                installedItems.filter { it.matchesQuery(trimmedQuery) }
            }
        }
        val base = when {
            isRemoteSearch -> searchResults
            trimmedQuery.isEmpty() -> games
            else -> games.filter { it.matchesQuery(trimmedQuery) }
        }
        return when (filter) {
            CatalogFilter.All -> base
            CatalogFilter.Installable -> base.filter { it.unsupportedReason == null }
            CatalogFilter.Installed -> base.filter { installs.managed.containsKey(it.sourceGameId) }
        }
    }

    private fun SourceGame.matchesQuery(q: String): Boolean = title.orEmpty().contains(q, ignoreCase = true) ||
        developer.orEmpty().contains(q, ignoreCase = true) ||
        summary.orEmpty().contains(q, ignoreCase = true)
}

/** The game whose details and variants the user is inspecting. */
sealed interface GameDetail {
    val sourceGameId: String
    val preview: SourceGame?

    data class Loading(override val sourceGameId: String, override val preview: SourceGame? = null) : GameDetail

    data class Failed(
        override val sourceGameId: String,
        val message: String,
        override val preview: SourceGame? = null,
    ) : GameDetail

    data class Ready(val game: SourceGame) : GameDetail {
        override val sourceGameId: String get() = game.sourceGameId
        override val preview: SourceGame get() = game
    }
}

/** What the screen shows besides the catalog: this plugin's installs and installed games. */
data class CatalogInstalls(
    val installs: List<ActiveInstall> = emptyList(),
    /** Managed games of this plugin keyed by `sourceGameId`, paired with their SDK `Game.id`. */
    val managed: Map<String, ManagedGameRecord> = emptyMap(),
    val gameIdBySource: Map<String, String> = emptyMap(),
    val games: List<Game> = emptyList(),
) {
    fun activeFor(sourceGameId: String): ActiveInstall? =
        installs.firstOrNull { it.sourceGameId == sourceGameId && !it.isTerminal }

    fun sdkGameFor(sourceGameId: String): Game? {
        val id = gameIdBySource[sourceGameId] ?: return null
        return games.firstOrNull { it.id == id }
    }
}

class CatalogViewModel(private val graph: AppGraph, val pluginId: String) : ViewModel() {
    private val host = graph.plugins
    private var session: PluginSession? = null
    private var connectJob: Job? = null
    private var pageJob: Job? = null
    private var searchJob: Job? = null
    private var userPickedFeed = false
    private val artworkLock = Any()
    private val artwork = LruCache<String, Artwork>(ARTWORK_CACHE_SIZE)
    private val notifiedDone = HashSet<String>()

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
                host.plugins.value.firstOrNull { it.pluginId == pluginId },
            )

    val installs: StateFlow<CatalogInstalls> =
        combine(host.installs, host.managedGames, graph.sdk.library.games) { installs, managed, games ->
            val mine = managed.entries.filter { it.value.pluginId == pluginId }
            CatalogInstalls(
                installs = installs.filter { it.pluginId == pluginId },
                managed = mine.associate { it.value.sourceGameId to it.value },
                gameIdBySource = mine.associate { it.value.sourceGameId to it.key },
                games = games.orEmpty(),
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CatalogInstalls())

    init {
        connect()
        viewModelScope.launch {
            var seeded = false
            host.installs.collect { list ->
                val done = list.filter { it.pluginId == pluginId && it.status == InstallState.STATUS_DONE }
                if (!seeded) {
                    done.forEach { notifiedDone += it.installId }
                    seeded = true
                    return@collect
                }
                for (item in done) {
                    if (notifiedDone.add(item.installId)) {
                        val title = item.title
                            ?: graph.sdk.library.games.value?.firstOrNull { it.id == item.gameId }?.title
                            ?: item.sourceGameId
                        graph.messages.show(graph.string(R.string.msg_install_done, title), Message.Tone.Ok)
                    }
                }
            }
        }
    }

    /** Binds (or re-binds) the plugin and loads the first page once it is ready. */
    fun connect() {
        connectJob?.cancel()
        pageJob?.cancel()
        searchJob?.cancel()
        val preservedQuery = _ui.value.query
        val preservedFeed = _ui.value.selectedFeedId
        val preservedFilter = _ui.value.filter
        _ui.value = CatalogUi(query = preservedQuery, selectedFeedId = preservedFeed, filter = preservedFilter)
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
        val conn = CatalogConnection.Connected(handshake)
        val validFeed = _ui.value.selectedFeedId?.takeIf { id -> conn.feeds.any { it.id == id } }
        _ui.update { it.copy(connection = conn, selectedFeedId = validFeed) }
        if (!handshake.needsSetup && !_ui.value.loaded) loadPage(validFeed, null)
    }

    /** Switches between the user's own library (`null`) and a plugin-declared feed. */
    fun selectFeed(feedId: String?) {
        userPickedFeed = true
        if (_ui.value.selectedFeedId == feedId && _ui.value.loaded) return
        pageJob?.cancel()
        _ui.update {
            it.copy(
                selectedFeedId = feedId,
                games = emptyList(),
                nextPageToken = null,
                loaded = false,
                loading = false,
                pageError = null,
            )
        }
        loadPage(feedId, null)
    }

    fun setFilter(filter: CatalogFilter) {
        _ui.update { it.copy(filter = filter) }
    }

    /** Drops the loaded pages and starts again from the first (preserving the cover LruCache). */
    fun reload() {
        val current = session
        if (current == null || !current.isAlive) return connect()
        pageJob?.cancel()
        if (_ui.value.isRemoteSearch) {
            runSearch(_ui.value.trimmedQuery, token = null, immediate = true)
            return
        }
        val feed = _ui.value.selectedFeedId
        _ui.update {
            it.copy(games = emptyList(), nextPageToken = null, loaded = false, loading = false, pageError = null)
        }
        loadPage(feed, null)
    }

    fun setQuery(value: String) {
        _ui.update { it.copy(query = value, searchError = null) }
        val state = _ui.value
        val canSearch = (state.connection as? CatalogConnection.Connected)?.canSearch == true
        val trimmed = value.trim()
        if (!canSearch) {
            searchJob?.cancel()
            if (trimmed.isNotEmpty() && state.nextPageToken != null && !state.loading) {
                drainRemainingPages()
            }
            return
        }
        if (trimmed.length < 2) {
            searchJob?.cancel()
            _ui.update {
                it.copy(
                    searchResults = emptyList(),
                    searchNextPageToken = null,
                    searching = false,
                    searchLoaded = false,
                    searchError = null,
                )
            }
            return
        }
        runSearch(trimmed, token = null, immediate = false)
    }

    fun submitSearch() {
        val state = _ui.value
        if (state.isRemoteSearch) {
            runSearch(state.trimmedQuery, token = null, immediate = true)
        }
    }

    fun loadMore() {
        val state = _ui.value
        if (state.filter == CatalogFilter.Installed && !state.isRemoteSearch) return
        if (state.isRemoteSearch) {
            if (state.searching || !state.searchLoaded || state.searchNextPageToken == null) return
            runSearch(state.trimmedQuery, token = state.searchNextPageToken, immediate = true)
            return
        }
        if (state.loading || !state.loaded || state.nextPageToken == null) return
        loadPage(state.selectedFeedId, state.nextPageToken)
    }

    /** Retries the page that failed: search or catalog/feed. */
    fun retryPage() {
        val current = session
        if (current == null || !current.isAlive) return connect()
        val state = _ui.value
        if (state.isRemoteSearch) {
            runSearch(
                state.trimmedQuery,
                token = if (state.searchLoaded) state.searchNextPageToken else null,
                immediate = true,
            )
        } else {
            loadPage(state.selectedFeedId, if (state.loaded) state.nextPageToken else null)
        }
    }

    /** For plugins without `Capability.SEARCH`, finishes pulling remaining pages so local filtering is complete. */
    private fun drainRemainingPages() {
        val current = session ?: return
        pageJob?.cancel()
        val feedId = _ui.value.selectedFeedId
        pageJob =
            viewModelScope.launch {
                var hops = 0
                while (hops < MAX_DRAIN_PAGES) {
                    val state = _ui.value
                    val token = state.nextPageToken ?: break
                    if (state.selectedFeedId != feedId || state.trimmedQuery.isEmpty()) break
                    _ui.update { it.copy(loading = true, pageError = null) }
                    try {
                        val page = fetchPage(current, feedId, token)
                        _ui.update { s ->
                            val known = s.games.mapTo(HashSet()) { it.sourceGameId }
                            val fresh = page.games.orEmpty().filterNotNull().filter { it.sourceGameId !in known }
                            s.copy(
                                games = s.games + fresh,
                                nextPageToken = page.nextPageToken?.takeIf { it != token },
                                loaded = true,
                                loading = false,
                            )
                        }
                        hops++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _ui.update { it.copy(loading = false, pageError = pluginErrorText(e)) }
                        break
                    }
                }
            }
    }

    private fun runSearch(query: String, token: String?, immediate: Boolean) {
        val current = session ?: return
        searchJob?.cancel()
        searchJob =
            viewModelScope.launch {
                if (!immediate) delay(SEARCH_DEBOUNCE_MS)
                _ui.update {
                    if (token == null) {
                        it.copy(
                            searchResults = emptyList(),
                            searchNextPageToken = null,
                            searchLoaded = false,
                            searching = true,
                            searchError = null,
                        )
                    } else {
                        it.copy(searching = true, searchError = null)
                    }
                }
                try {
                    val page = current.searchGames(query, token, PluginContract.DEFAULT_PAGE_SIZE)
                    _ui.update { state ->
                        if (state.trimmedQuery != query) return@update state
                        val base = if (token == null) emptyList() else state.searchResults
                        val known = base.mapTo(HashSet()) { it.sourceGameId }
                        val fresh = page.games.orEmpty().filterNotNull().filter { it.sourceGameId !in known }
                        state.copy(
                            searchResults = base + fresh,
                            searchNextPageToken = page.nextPageToken?.takeIf { it != token },
                            searchLoaded = true,
                            searching = false,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _ui.update { it.copy(searching = false, searchError = pluginErrorText(e)) }
                }
            }
    }

    private fun loadPage(feedId: String?, token: String?) {
        val current = session ?: return
        _ui.update { it.copy(loading = true, pageError = null) }
        pageJob =
            viewModelScope.launch {
                try {
                    val page = fetchPage(current, feedId, token)
                    val freshRaw = page.games.orEmpty().filterNotNull()
                    // Empty personal library on initial open: automatically switch to the plugin's first feed
                    // so brand-new accounts immediately browse real playable games instead of an empty screen.
                    val conn = _ui.value.connection as? CatalogConnection.Connected
                    if (feedId == null && token == null && freshRaw.isEmpty() &&
                        !userPickedFeed && conn != null && conn.feeds.isNotEmpty()
                    ) {
                        val firstFeed = conn.feeds.first().id
                        _ui.update {
                            it.copy(
                                selectedFeedId = firstFeed,
                                games = emptyList(),
                                nextPageToken = null,
                                loaded = false,
                                loading = false,
                            )
                        }
                        loadPage(firstFeed, null)
                        return@launch
                    }
                    _ui.update { state ->
                        if (state.selectedFeedId != feedId) return@update state
                        val known = state.games.mapTo(HashSet()) { it.sourceGameId }
                        val fresh = freshRaw.filter { it.sourceGameId !in known }
                        state.copy(
                            games = state.games + fresh,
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

    private suspend fun fetchPage(session: PluginSession, feedId: String?, token: String?) = if (feedId == null) {
        session.listGames(token, PluginContract.DEFAULT_PAGE_SIZE)
    } else {
        session.listFeedGames(feedId, token, PluginContract.DEFAULT_PAGE_SIZE)
    }

    /** Fetches [game]'s details with all its variants; preserves [game] as preview while loading. */
    fun openGame(game: SourceGame) {
        val sourceGameId = game.sourceGameId
        val current = session ?: return
        _detail.value = GameDetail.Loading(sourceGameId, preview = game)
        viewModelScope.launch {
            val result =
                try {
                    current.getGame(sourceGameId)?.let { GameDetail.Ready(it) }
                        ?: GameDetail.Failed(sourceGameId, graph.string(R.string.catalog_game_gone), preview = game)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    GameDetail.Failed(sourceGameId, pluginErrorText(e), preview = game)
                }
            if (_detail.value?.sourceGameId == sourceGameId) _detail.value = result
        }
    }

    fun retryDetail() {
        val d = _detail.value ?: return
        val preview = d.preview ?: SourceGame().apply { sourceGameId = d.sourceGameId }
        openGame(preview)
    }

    fun closeGame() {
        _detail.value = null
    }

    /** Installs, updates or (with [verify]) repairs [game] at [variantId], preserving the store title. */
    fun install(game: SourceGame, variantId: String, verify: Boolean) {
        val title = game.title?.trim()?.ifEmpty { null }
        graph.pluginAction(graph.string(R.string.msg_install_started, title ?: game.sourceGameId)) {
            host.install(pluginId, game.sourceGameId, variantId, verify = verify, title = title)
        }
    }

    fun control(install: ActiveInstall, action: Int) = graph.controlInstall(install, action)

    fun retry(install: ActiveInstall) = graph.retryInstall(install)

    /** Synchronous cover cache hit (null on miss), preventing placeholder flicker during scroll. */
    fun cachedCover(sourceGameId: String): ImageBitmap? =
        synchronized(artworkLock) { artwork.get(sourceGameId)?.bitmap }

    /**
     * The cover of [sourceGameId], downsampled for a grid card, or null when the plugin has none.
     * Cached in an LRU cache across reloads, feed switches and searches; misses are remembered too.
     */
    suspend fun cover(sourceGameId: String): ImageBitmap? {
        synchronized(artworkLock) { artwork.get(sourceGameId) }?.let { return it.bitmap }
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
        synchronized(artworkLock) { artwork.put(sourceGameId, Artwork(bitmap)) }
        return bitmap
    }

    private class Artwork(val bitmap: ImageBitmap?)

    private companion object {
        const val MAX_ARTWORK_BYTES = 8 * 1024 * 1024
        const val THUMB_PX = 512
        const val ARTWORK_CACHE_SIZE = 128
        const val SEARCH_DEBOUNCE_MS = 350L
        const val MAX_DRAIN_PAGES = 15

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
