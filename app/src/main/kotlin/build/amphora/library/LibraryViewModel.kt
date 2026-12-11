package build.amphora.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import build.amphora.AppGraph
import build.amphora.sdk.container.PrefixInfo
import build.amphora.sdk.engine.AddonState
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.engine.Support
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.EndedSession
import build.amphora.sdk.session.SessionState
import build.amphora.sdk.settings.ResolvedSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class LibrarySort { Recent, Name, Playtime }

data class LibraryUi(
    /** Null while the library loads. */
    val games: List<Game>?,
    val sort: LibrarySort,
    val runtime: RuntimeState,
    val session: SessionState,
    /** The session that just ended, unless dismissed. */
    val ended: EndedSession?,
    /** Live resolved settings for the spotlighted Hero game. */
    val heroSettings: ResolvedSettings? = null,
    /** Inspected Wine prefix info for the spotlighted Hero game. */
    val heroPrefix: PrefixInfo? = null,
    /** Non-null when this device's GPU/ABI is unsupported (e.g. Mali, non-Adreno). */
    val unsupported: Support.Unsupported? = null,
    /** The title filter typed into the library search field. */
    val query: String = "",
) {
    /** A title filter is active: the grid shows every match and the Hero steps aside. */
    val searching: Boolean get() = query.isNotBlank()

    /** Every game whose title contains the query, in the user's chosen order. */
    val matches: List<Game>
        get() {
            val needle = query.trim()
            return sorted(games.orEmpty().filter { it.title.contains(needle, ignoreCase = true) })
        }

    val ready: Boolean get() = runtime is RuntimeState.Ready

    /** Launching is possible: runtime ready and no session in the way. */
    val canLaunch: Boolean get() = ready && session is SessionState.Idle

    val liveGameId: String? get() = (session as? SessionState.Live)?.session?.gameId

    /** The spotlighted game: whichever is currently running, else most recently played. */
    val hero: Game?
        get() {
            val list = games ?: return null
            if (list.isEmpty()) return null
            val liveId = liveGameId
            return if (liveId != null) list.firstOrNull { it.id == liveId } ?: list.first() else list.first()
        }

    /** Remaining games sorted by the user's chosen order. */
    val rest: List<Game>
        get() {
            val list = games ?: return emptyList()
            val h = hero ?: return emptyList()
            return sorted(list.filterNot { it.id == h.id })
        }

    private fun sorted(list: List<Game>): List<Game> = when (sort) {
        LibrarySort.Recent -> list
        LibrarySort.Name -> list.sortedWith(compareBy { it.title.lowercase() })
        LibrarySort.Playtime -> list.sortedWith(
            compareByDescending<Game> { it.playSeconds }
                .thenByDescending { it.lastPlayedAt ?: 0L }
                .thenBy { it.title.lowercase() },
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModel(private val graph: AppGraph) : ViewModel() {
    private val sdk = graph.sdk
    private val dismissed = MutableStateFlow<String?>(null)
    private val sort = MutableStateFlow(LibrarySort.Recent)
    private val query = MutableStateFlow("")
    private val unsupported = MutableStateFlow<Support.Unsupported?>(null)

    init {
        viewModelScope.launch {
            try {
                unsupported.value = sdk.device().support as? Support.Unsupported
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Device probe is informational; never block Library loading.
            }
        }
    }

    private val orderedGames: StateFlow<List<Game>?> =
        sdk.library.games
            .map { games ->
                games?.sortedWith(
                    compareByDescending<Game> { it.lastPlayedAt ?: 0L }
                        .thenBy { it.title.lowercase() }
                        .thenByDescending { it.addedAt },
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), sdk.library.games.value)

    private val heroGame: StateFlow<Game?> =
        combine(orderedGames, sdk.sessions.state) { games, session ->
            val list = games ?: return@combine null
            if (list.isEmpty()) return@combine null
            val liveId = (session as? SessionState.Live)?.session?.gameId
            if (liveId != null) list.firstOrNull { it.id == liveId } ?: list.first() else list.first()
        }.distinctUntilChanged { a, b -> a?.id == b?.id && a?.prefixId == b?.prefixId }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val heroSettings: StateFlow<ResolvedSettings?> =
        heroGame
            .flatMapLatest { game -> if (game == null) flowOf(null) else sdk.settings.game(game) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val heroPrefix: StateFlow<PrefixInfo?> =
        combine(
            heroGame.map { it?.prefixId }.distinctUntilChanged(),
            sdk.sessions.state.map { it is SessionState.Idle }.distinctUntilChanged(),
        ) { prefixId, _ -> prefixId }
            .mapLatest { prefixId ->
                try {
                    prefixId?.let { sdk.prefixes.info(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val state: StateFlow<LibraryUi> =
        combine(
            combine(orderedGames, sort, sdk.runtime.state, sdk.sessions.state, dismissed) {
                    games,
                    sortMode,
                    runtime,
                    session,
                    dismissedId,
                ->
                val ended = (session as? SessionState.Idle)?.last?.takeIf { it.id != dismissedId }
                LibraryUi(games, sortMode, runtime, session, ended)
            },
            heroSettings,
            heroPrefix,
            unsupported,
            query,
        ) { base, settings, prefix, unsupportedDevice, filter ->
            base.copy(heroSettings = settings, heroPrefix = prefix, unsupported = unsupportedDevice, query = filter)
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            LibraryUi(
                sdk.library.games.value,
                LibrarySort.Recent,
                sdk.runtime.state.value,
                sdk.sessions.state.value,
                null,
            ),
        )

    val sideloadDir = sdk.sideloadDir

    /** Wine Mono, for the one-click install a `MissingMono` session end offers. */
    val mono: StateFlow<AddonState> = sdk.mono.state
    val monoSize: Long? = sdk.mono.artifact?.size

    fun installMono() = graph.installMono()

    fun setSort(mode: LibrarySort) {
        sort.value = mode
    }

    fun setQuery(text: String) {
        query.value = text
    }

    /** On resume: an archive may have been pushed with adb meanwhile. */
    fun refresh() = sdk.runtime.refresh()

    fun install() = sdk.runtime.install()

    fun cancelInstall() = sdk.runtime.cancel()

    fun resume() = graph.launcher.resume()

    fun end() = graph.launcher.end()

    fun dismissEnded(id: String) {
        dismissed.value = id
    }
}
