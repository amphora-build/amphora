package build.amphora.game

import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import build.amphora.AppGraph
import build.amphora.Message
import build.amphora.R
import build.amphora.plugin.InstallState
import build.amphora.plugin.SourceGame
import build.amphora.plugin.SyncDirection
import build.amphora.plugin.SyncResolution
import build.amphora.plugin.SyncStatus
import build.amphora.plugin.host.ActiveInstall
import build.amphora.plugin.host.CloudSyncOutcome
import build.amphora.plugin.host.CloudSyncProgress
import build.amphora.plugin.host.ManagedGameRecord
import build.amphora.plugins.controlInstall
import build.amphora.plugins.pluginAction
import build.amphora.plugins.retryInstall
import build.amphora.plugins.showPluginError
import build.amphora.sdk.container.PrefixInfo
import build.amphora.sdk.engine.AddonState
import build.amphora.sdk.engine.RedistRecommendation
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.EndedSession
import build.amphora.sdk.session.LaunchPreview
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionState
import build.amphora.sdk.settings.ResolvedSetting
import build.amphora.sdk.settings.ResolvedSettings
import build.amphora.sdk.settings.ValueSource
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the game entry is: still loading, gone, or here. */
sealed interface GameLookup {
    data object Loading : GameLookup

    data object Missing : GameLookup

    data class Found(val game: Game) : GameLookup
}

/** Status of an on-demand update check against the owning game-source plugin. */
sealed interface SourceUpdateState {
    data object Idle : SourceUpdateState

    data object Checking : SourceUpdateState

    data class Loaded(val remote: SourceGame) : SourceUpdateState

    data class Failed(val message: String) : SourceUpdateState
}

/** The launch preview, which needs the runtime. */
sealed interface PreviewState {
    data object NoRuntime : PreviewState

    data object Computing : PreviewState

    data class Ready(val preview: LaunchPreview) : PreviewState

    data class Failed(val message: String) : PreviewState
}

@OptIn(ExperimentalCoroutinesApi::class)
class GameViewModel(private val graph: AppGraph, private val id: String) : ViewModel() {
    private val sdk = graph.sdk

    val game: StateFlow<GameLookup> =
        sdk.library.games
            .map { games ->
                when {
                    games == null -> GameLookup.Loading
                    else -> games.firstOrNull { it.id == id }?.let { GameLookup.Found(it) } ?: GameLookup.Missing
                }
            }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GameLookup.Loading)

    val session: StateFlow<SessionState> = sdk.sessions.state

    private val dismissedEnded = MutableStateFlow<String?>(null)

    /** Failed or quick-exit session that just ended for this game, unless dismissed. */
    val ended: StateFlow<EndedSession?> =
        combine(sdk.sessions.state, dismissedEnded) { state, dismissedId ->
            (state as? SessionState.Idle)?.last?.takeIf {
                it.gameId == id &&
                    it.id != dismissedId &&
                    (!it.reachedDesktop || it.problem != null || it.seconds < 15L)
            }
        }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val mono: StateFlow<AddonState> = sdk.mono.state
    val monoSize: Long? = sdk.mono.artifact?.size

    fun installMono() = graph.installMono()

    fun dismissEnded(sessionId: String) {
        dismissedEnded.value = sessionId
    }

    /** Where the game came from when a game-source plugin installed it; null for games the user added. */
    val managed: StateFlow<ManagedGameRecord?> =
        graph.plugins.managedGames
            .map { it[id] }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), graph.plugins.managedGames.value[id])

    /** Active non-terminal update/verify transfer for this game, if any. */
    val activeInstall: StateFlow<ActiveInstall?> =
        combine(managed, graph.plugins.installs) { record, installs ->
            if (record == null) {
                null
            } else {
                installs.firstOrNull {
                    !it.isTerminal &&
                        it.pluginId == record.pluginId &&
                        it.sourceGameId == record.sourceGameId
                }
            }
        }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Display name of the owning game-source plugin, when available. */
    val sourceName: StateFlow<String?> =
        combine(managed, graph.plugins.plugins) { record, plugins ->
            record?.let { r -> plugins.firstOrNull { it.pluginId == r.pluginId }?.displayName ?: r.pluginId }
        }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Package of the owning game-source plugin (for its icon), while that plugin is installed. */
    val sourcePackage: StateFlow<String?> =
        combine(managed, graph.plugins.plugins) { record, plugins ->
            record?.let { r -> plugins.firstOrNull { it.pluginId == r.pluginId }?.packageName }
        }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _startingSourceAction = MutableStateFlow<SourceAction?>(null)

    /**
     * An update or verify asked for but not yet started by the plugin (cold bind, handshake, the
     * install call): set the moment the button is pressed, so the first tap answers at once.
     */
    val startingSourceAction: StateFlow<SourceAction?> = _startingSourceAction.asStateFlow()

    /** This source's last install if it failed, kept on the page with Retry until dismissed. */
    val failedInstall: StateFlow<ActiveInstall?> =
        combine(managed, graph.plugins.installs) { record, installs ->
            record?.let {
                installs.lastOrNull { install ->
                    install.status == InstallState.STATUS_FAILED &&
                        install.pluginId == record.pluginId &&
                        install.sourceGameId == record.sourceGameId
                }
            }
        }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _sourceUpdate = MutableStateFlow<SourceUpdateState>(SourceUpdateState.Idle)
    val sourceUpdate: StateFlow<SourceUpdateState> = _sourceUpdate.asStateFlow()

    /** True when the owning plugin is enabled and advertises `Capability.CLOUD_SYNC`. */
    val cloudSyncSupported: StateFlow<Boolean> =
        combine(managed, graph.plugins.plugins) { record, _ -> record }
            .mapLatest { record ->
                if (record == null) false else runCatching { graph.plugins.supportsCloudSync(id) }.getOrDefault(false)
            }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _cloudSyncing = MutableStateFlow(false)
    val cloudSyncing: StateFlow<Boolean> = _cloudSyncing.asStateFlow()

    private val _cloudSyncProgress = MutableStateFlow<CloudSyncProgress?>(null)
    val cloudSyncProgress: StateFlow<CloudSyncProgress?> = _cloudSyncProgress.asStateFlow()

    val runtimeState: StateFlow<RuntimeState> = sdk.runtime.state

    val runtimeReady: StateFlow<Boolean> =
        sdk.runtime.state
            .map { it is RuntimeState.Ready }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), sdk.runtime.current != null)

    fun installRuntime() = sdk.runtime.install()

    private val previewEpoch = MutableStateFlow(0)

    /** Live resolved settings for this game, used for the profile summary and override badge. */
    val resolvedSettings: StateFlow<ResolvedSettings?> =
        game
            .flatMapLatest { lookup ->
                val found = (lookup as? GameLookup.Found)?.game ?: return@flatMapLatest flowOf(null)
                sdk.settings.game(found)
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Number of active per-game overrides explicitly set on this title. */
    val overrideCount: StateFlow<Int> =
        resolvedSettings
            .map { resolved ->
                resolved?.items?.count { it.spec.scope.game && resolved.visible(it.spec) && it.gameValue != null } ?: 0
            }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Number of active maintained recommended fixes currently applied to this title. */
    val recommendedFixCount: StateFlow<Int> =
        resolvedSettings
            .map { resolved ->
                resolved?.items?.count {
                    it.spec.scope.game && resolved.visible(it.spec) && it.source is ValueSource.Fix
                } ?: 0
            }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /**
     * The maintained fixes for this game, applied ones first, then those the player's own value
     * overrides: what the stage's "N recommended" badge opens.
     */
    val recommendedFixes: StateFlow<List<ResolvedSetting>> =
        resolvedSettings
            .map { resolved ->
                resolved?.items.orEmpty()
                    .filter { resolved != null && it.spec.scope.game && resolved.visible(it.spec) }
                    .filter { it.fix?.values?.containsKey(it.spec.id) == true }
                    .sortedBy { it.source !is ValueSource.Fix }
            }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Official Windows redistributables proactively recommended by `installscript.vdf` or maintained fixes. */
    val recommendedRedists: StateFlow<List<RedistRecommendation>> =
        game
            .flatMapLatest { lookup ->
                val found = (lookup as? GameLookup.Found)?.game ?: return@flatMapLatest flowOf(emptyList())
                sdk.settings.fixesFor(found).mapLatest {
                    runCatching { sdk.redist.recommendedFor(found) }.getOrDefault(emptyList())
                }
            }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Recomputed whenever the game, the runtime or any setting that reaches it changes. */
    val preview: StateFlow<PreviewState> =
        game
            .flatMapLatest { lookup ->
                val found = (lookup as? GameLookup.Found)?.game ?: return@flatMapLatest flowOf(null)
                combine(runtimeReady, resolvedSettings, previewEpoch) { ready, _, _ ->
                    if (ready) found else null
                }
            }.mapLatest { found ->
                if (found == null) return@mapLatest PreviewState.NoRuntime
                try {
                    sdk.sessions.preview(LaunchTarget.Play(found))?.let { PreviewState.Ready(it) }
                        ?: PreviewState.NoRuntime
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    PreviewState.Failed(e.message ?: e.javaClass.simpleName)
                }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PreviewState.Computing)

    fun refreshPreview() {
        previewEpoch.value++
    }

    private val prefixChanged = MutableStateFlow(0)
    private val _backupBusy = MutableStateFlow(false)
    val backupBusy: StateFlow<Boolean> = _backupBusy.asStateFlow()

    /**
     * The game's prefix; null while it is being measured. Read again when a
     * session starts or ends (the first launch creates it) and after a reset.
     */
    val prefix: StateFlow<PrefixInfo?> =
        combine(
            game.map { (it as? GameLookup.Found)?.game?.prefixId }.distinctUntilChanged(),
            session.map { it is SessionState.Idle }.distinctUntilChanged(),
            prefixChanged,
        ) { prefixId, _, _ -> prefixId }
            .mapLatest { prefixId ->
                try {
                    prefixId?.let { sdk.prefixes.info(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Official Windows redistributable IDs cleanly installed into this game's prefix. */
    val installedRedists: StateFlow<Set<String>> =
        combine(
            game.map { (it as? GameLookup.Found)?.game }.distinctUntilChanged(),
            session.map { it is SessionState.Idle }.distinctUntilChanged(),
            sdk.redist.state,
            prefixChanged,
        ) { found, _, _, _ -> found }
            .mapLatest { found ->
                found?.let { runCatching { sdk.redist.installedFor(it) }.getOrDefault(emptySet()) }.orEmpty()
            }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Installed redistributable IDs whose recorded checksum is older than the current catalog entry. */
    val outdatedRedists: StateFlow<Set<String>> =
        combine(
            game.map { (it as? GameLookup.Found)?.game }.distinctUntilChanged(),
            session.map { it is SessionState.Idle }.distinctUntilChanged(),
            sdk.redist.state,
            prefixChanged,
        ) { found, _, _, _ -> found }
            .mapLatest { found ->
                found?.let { runCatching { sdk.redist.outdatedFor(it) }.getOrDefault(emptySet()) }.orEmpty()
            }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Deletes the prefix; the next launch makes a fresh one. `C:\\users` stays. */
    fun resetPrefix() = prefixAction(R.string.msg_prefix_reset) { sdk.prefixes.reset(it) }

    /** Deletes the prefix and `C:\\users` with it. */
    fun deletePrefixData() = prefixAction(R.string.msg_prefix_deleted) { sdk.prefixes.delete(it) }

    /** Exports `C:\users` saves and per-game setting overrides to a user-chosen SAF `.zip`. */
    fun exportSaves(uri: Uri) {
        val current = (game.value as? GameLookup.Found)?.game ?: return
        if (_backupBusy.value) return
        if (!graph.launcher.reserveSaves()) {
            graph.messages.show(graph.string(R.string.msg_backup_busy_session), Message.Tone.Warn)
            return
        }
        _backupBusy.value = true
        graph.scope.launch {
            try {
                graph.awaitUserdataReady()
                val prefixInfo = sdk.prefixes.info(current.prefixId)
                val registry = sdk.prefixes.exportRegistry(current.prefixId)
                val overrides =
                    sdk.settings.resolve(current).items
                        .mapNotNull { item -> item.gameValue?.let { item.spec.id to it } }
                        .toMap()
                val result =
                    withContext(Dispatchers.IO) {
                        val out =
                            graph.app.contentResolver.openOutputStream(uri)
                                ?: throw IOException("Cannot open destination document")
                        out.use {
                            GameBackup.exportToZip(current, prefixInfo.userdata, overrides, it, registry = registry)
                        }
                    }
                graph.messages.show(
                    graph.string(R.string.msg_backup_exported, result.files, result.settingsCount),
                    Message.Tone.Ok,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                graph.messages.show(
                    graph.string(R.string.msg_backup_export_failed, e.message ?: e.javaClass.simpleName),
                    Message.Tone.Error,
                )
            } finally {
                graph.launcher.releaseSaves()
                _backupBusy.value = false
            }
        }
    }

    /** Restores `C:\users` saves and per-game setting overrides from a SAF `.zip` archive. */
    fun importSaves(uri: Uri) {
        val current = (game.value as? GameLookup.Found)?.game ?: return
        if (_backupBusy.value) return
        if (!graph.launcher.reserveSaves()) {
            graph.messages.show(graph.string(R.string.msg_backup_busy_session), Message.Tone.Warn)
            return
        }
        _backupBusy.value = true
        graph.scope.launch {
            var pending: PendingBackupCommit? = null
            try {
                graph.awaitUserdataReady()
                val prefixInfo = sdk.prefixes.info(current.prefixId)
                val commit =
                    withContext(Dispatchers.IO) {
                        val input =
                            graph.app.contentResolver.openInputStream(uri)
                                ?: throw IOException("Cannot open backup archive")
                        input.use {
                            GameBackup.beginImport(
                                input = it,
                                targetUserdataDir = prefixInfo.userdata,
                                beforeSwap = {
                                    if (sdk.sessions.state.value !is SessionState.Idle) {
                                        throw IOException(graph.string(R.string.msg_backup_busy_session))
                                    }
                                },
                            )
                        }
                    }
                pending = commit
                val result = commit.result
                sdk.prefixes.repairUserdata(current.prefixId)
                if (!result.registry.isEmpty) {
                    sdk.prefixes.importRegistry(current.prefixId, result.registry)
                }
                withContext(NonCancellable + Dispatchers.IO) { commit.commit() }
                pending = null
                val appliedSettings = sdk.settings.replaceGame(current, result.settings)
                graph.messages.show(
                    graph.string(R.string.msg_backup_imported, result.files, appliedSettings),
                    Message.Tone.Ok,
                )
            } catch (e: CancellationException) {
                pending?.let { withContext(NonCancellable + Dispatchers.IO) { it.rollback() } }
                throw e
            } catch (e: Exception) {
                pending?.let { withContext(NonCancellable + Dispatchers.IO) { it.rollback() } }
                graph.messages.show(
                    graph.string(R.string.msg_backup_import_failed, e.message ?: e.javaClass.simpleName),
                    Message.Tone.Error,
                )
            } finally {
                graph.launcher.releaseSaves()
                _backupBusy.value = false
                prefixChanged.value++
                refreshPreview()
            }
        }
    }

    private fun prefixAction(@StringRes doneRes: Int, block: suspend (String) -> Unit) {
        val prefixId = (game.value as? GameLookup.Found)?.game?.prefixId ?: return
        if (!graph.launcher.reserveSaves()) {
            graph.messages.show(graph.string(R.string.msg_backup_busy_session), Message.Tone.Warn)
            return
        }
        graph.scope.launch {
            try {
                graph.awaitUserdataReady()
                block(prefixId)
                graph.messages.show(graph.string(doneRes), Message.Tone.Ok)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                graph.messages.show(
                    graph.string(R.string.msg_action_failed, e.message ?: e.javaClass.simpleName),
                    Message.Tone.Error,
                )
            } finally {
                graph.launcher.releaseSaves()
                prefixChanged.value++
            }
        }
    }

    fun setHidden(hidden: Boolean) {
        val current = (game.value as? GameLookup.Found)?.game ?: return
        graph.scope.launch {
            val error = sdk.library.setHidden(id, hidden)
            if (error != null) {
                graph.messages.show(graph.string(R.string.msg_action_failed, error), Message.Tone.Error)
                return@launch
            }
            if (hidden) {
                graph.messages.show(
                    text = graph.string(R.string.msg_game_hidden, current.title),
                    tone = Message.Tone.Info,
                    actionLabel = graph.string(R.string.btn_undo),
                    onAction = { graph.scope.launch { sdk.library.setHidden(id, false) } },
                )
            } else {
                graph.messages.show(graph.string(R.string.msg_game_unhidden, current.title), Message.Tone.Ok)
            }
        }
    }

    fun rename(title: String) {
        viewModelScope.launch {
            sdk.library.rename(id, title)?.let {
                graph.messages.show(graph.string(R.string.msg_rename_failed, it), Message.Tone.Error)
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            when (val error = sdk.library.refresh(id)) {
                null -> graph.messages.show(graph.string(R.string.msg_exe_reloaded), Message.Tone.Ok)
                else -> graph.messages.show(graph.string(R.string.msg_exe_reload_failed, error), Message.Tone.Error)
            }
        }
    }

    /**
     * Removal outlives the screen, which closes as soon as the entry is gone. A plugin-installed
     * game is uninstalled through the plugin host: its host-owned directory goes too, and the
     * plugin is told to forget the install.
     */
    fun remove() {
        val current = (game.value as? GameLookup.Found)?.game
        val title = current?.title.orEmpty()
        val plugins = graph.plugins
        graph.scope.launch {
            val managed = plugins.managedGames.value[id] != null
            val error = if (managed) plugins.uninstallManagedGame(id) else sdk.library.remove(id)
            when {
                error != null ->
                    graph.messages.show(graph.string(R.string.msg_game_remove_failed, error), Message.Tone.Error)
                managed -> graph.messages.show(graph.string(R.string.msg_game_uninstalled, title), Message.Tone.Ok)
                else -> {
                    if (current != null) graph.discovery.hideRemovedGame(current)
                    graph.messages.show(graph.string(R.string.msg_game_removed, title), Message.Tone.Ok)
                }
            }
        }
    }

    fun checkForUpdates() {
        val record = managed.value ?: return
        if (_sourceUpdate.value is SourceUpdateState.Checking) return
        _sourceUpdate.value = SourceUpdateState.Checking
        viewModelScope.launch {
            try {
                val pluginSession = graph.plugins.connect(record.pluginId)
                val remote = pluginSession?.getGame(record.sourceGameId)
                if (remote != null) {
                    graph.plugins.updateGameMetadata(id, remote)
                }
                _sourceUpdate.value =
                    when {
                        pluginSession == null ->
                            SourceUpdateState.Failed(graph.string(R.string.game_source_unavailable))
                        remote != null -> SourceUpdateState.Loaded(remote)
                        else -> SourceUpdateState.Failed(graph.string(R.string.catalog_game_gone))
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _sourceUpdate.value = SourceUpdateState.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun startSourceAction(variantId: String, verify: Boolean) {
        val record = managed.value ?: return
        val title = (game.value as? GameLookup.Found)?.game?.title ?: record.sourceGameId
        val live = (session.value as? SessionState.Live)?.session
        if (live?.gameId == id || session.value is SessionState.Launching) {
            graph.messages.show(graph.string(R.string.msg_update_blocked_running, title), Message.Tone.Warn)
            return
        }
        if (_startingSourceAction.value != null || activeInstall.value != null) return
        _startingSourceAction.value = if (verify) SourceAction.Verify else SourceAction.Update
        val remote = (_sourceUpdate.value as? SourceUpdateState.Loaded)?.remote
        graph.scope.launch {
            try {
                graph.plugins.install(
                    pluginId = record.pluginId,
                    sourceGameId = record.sourceGameId,
                    variantId = variantId,
                    verify = verify,
                    title = title,
                    sourceGame = remote,
                )
                graph.messages.show(
                    graph.string(if (verify) R.string.msg_verify_started else R.string.msg_install_started, title),
                    Message.Tone.Ok,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                graph.showPluginError(e)
            } finally {
                _startingSourceAction.value = null
            }
        }
    }

    fun selectLaunchTarget(index: Int) {
        viewModelScope.launch {
            graph.plugins.selectLaunchTarget(id, index)
            refreshPreview()
        }
    }

    fun setCloudAutoSync(enabled: Boolean) {
        viewModelScope.launch {
            graph.plugins.setCloudAutoSync(id, enabled)
        }
    }

    fun syncCloudSavesNow() {
        val current = (game.value as? GameLookup.Found)?.game ?: return
        if (_cloudSyncing.value) return
        if (session.value !is SessionState.Idle) {
            graph.messages.show(graph.string(R.string.msg_cloud_busy_session), Message.Tone.Warn)
            return
        }
        _cloudSyncing.value = true
        _cloudSyncProgress.value = null
        graph.scope.launch {
            try {
                graph.awaitUserdataReady()
                var outcome =
                    graph.plugins.syncGameSaves(
                        game = current,
                        direction = SyncDirection.MANUAL,
                        resolution = SyncResolution.AUTO,
                        allowMetered = true,
                        onProgress = { _cloudSyncProgress.value = it },
                    )
                if (outcome.isConflict) {
                    _cloudSyncProgress.value = null
                    val chosen = graph.launcher.awaitCloudConflictResolution(current, outcome)
                    if (chosen != null) {
                        outcome =
                            graph.plugins.syncGameSaves(
                                game = current,
                                direction = SyncDirection.MANUAL,
                                resolution = chosen,
                                allowMetered = true,
                                onProgress = { _cloudSyncProgress.value = it },
                            )
                    } else {
                        return@launch
                    }
                }
                showManualCloudSyncMessage(current, outcome)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                graph.messages.show(
                    graph.string(R.string.msg_cloud_sync_failed, e.message ?: e.javaClass.simpleName),
                    Message.Tone.Error,
                )
            } finally {
                _cloudSyncProgress.value = null
                _cloudSyncing.value = false
                prefixChanged.value++
            }
        }
    }

    private fun showManualCloudSyncMessage(game: Game, outcome: CloudSyncOutcome) {
        when (outcome.status) {
            SyncStatus.UP_TO_DATE ->
                graph.messages.show(graph.string(R.string.msg_cloud_up_to_date, game.title), Message.Tone.Ok)
            SyncStatus.SYNCED -> {
                val total = outcome.downloadedFiles + outcome.uploadedFiles + outcome.deletedFiles
                graph.messages.show(
                    graph.plural(R.plurals.msg_cloud_synced, total, game.title, total),
                    Message.Tone.Ok,
                )
            }
            SyncStatus.SKIPPED_OFFLINE, SyncStatus.PENDING_UPLOAD ->
                graph.messages.show(
                    outcome.message ?: graph.string(R.string.msg_cloud_offline),
                    Message.Tone.Warn,
                )
            SyncStatus.SKIPPED_UNSUPPORTED ->
                graph.messages.show(
                    outcome.message ?: graph.string(R.string.msg_cloud_unsupported),
                    Message.Tone.Info,
                )
            SyncStatus.ERROR ->
                graph.messages.show(
                    graph.string(R.string.msg_cloud_sync_failed, outcome.message ?: "unknown"),
                    Message.Tone.Error,
                )
        }
    }

    fun controlInstall(install: ActiveInstall, action: Int) = graph.controlInstall(install, action)

    fun retryInstall(install: ActiveInstall) = graph.retryInstall(install)

    fun resume() = graph.launcher.resume()

    fun end() = graph.launcher.end()
}

/** Which source action is being started. */
enum class SourceAction { Update, Verify }
