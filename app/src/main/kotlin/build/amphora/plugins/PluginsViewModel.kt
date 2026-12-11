package build.amphora.plugins

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import build.amphora.AppGraph
import build.amphora.Message
import build.amphora.R
import build.amphora.plugin.InstallAction
import build.amphora.plugin.PluginException
import build.amphora.plugin.host.ActiveInstall
import build.amphora.plugin.host.DiscoveredPlugin
import build.amphora.plugin.host.ManagedGameRecord
import build.amphora.sdk.library.Game
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PluginsUi(
    val plugins: List<DiscoveredPlugin> = emptyList(),
    val installs: List<ActiveInstall> = emptyList(),
    /** Plugin-installed games keyed by `Game.id`. */
    val managed: Map<String, ManagedGameRecord> = emptyMap(),
    val games: List<Game> = emptyList(),
    /** True until the first discovery of this screen finished. */
    val refreshing: Boolean = true,
) {
    fun managedBy(plugin: DiscoveredPlugin): Int = managed.values.count { it.pluginId == plugin.pluginId }

    fun pluginName(pluginId: String): String = plugins.firstOrNull { it.pluginId == pluginId }?.displayName ?: pluginId
}

class PluginsViewModel(private val graph: AppGraph) : ViewModel() {
    private val host = graph.plugins
    private val refreshing = MutableStateFlow(true)

    val ui: StateFlow<PluginsUi> =
        combine(host.plugins, host.installs, host.managedGames, graph.sdk.library.games, refreshing) {
                plugins,
                installs,
                managed,
                games,
                busy,
            ->
            PluginsUi(plugins, installs, managed, games.orEmpty(), busy)
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            PluginsUi(host.plugins.value, host.installs.value, host.managedGames.value),
        )

    /** On entry and resume: plugins may have been installed, updated or removed meanwhile. */
    fun refresh() {
        viewModelScope.launch {
            refreshing.value = true
            try {
                host.refresh()
                host.reconnectPendingInstalls()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                graph.showPluginError(e)
            } finally {
                refreshing.value = false
            }
        }
    }

    /** Pins [certSha256] after the user compared it on the trust dialog. */
    fun enable(plugin: DiscoveredPlugin, certSha256: String) = graph.pluginAction(
        graph.string(R.string.msg_plugin_enabled, plugin.displayName),
    ) { host.enable(plugin.packageName, certSha256, plugin.pluginId) }

    fun disable(plugin: DiscoveredPlugin, removeInstalledFiles: Boolean) = graph.pluginAction(
        graph.string(
            if (removeInstalledFiles) R.string.msg_plugin_disabled_removed else R.string.msg_plugin_disabled,
            plugin.displayName,
        ),
    ) { host.disable(plugin.packageName, removeInstalledFiles, plugin.pluginId) }

    fun control(install: ActiveInstall, action: Int) = graph.controlInstall(install, action)

    fun retry(install: ActiveInstall) = graph.retryInstall(install)
}

/**
 * Runs a plugin-host call in the app scope (leaving the screen must not stop an enable or an
 * uninstall halfway) and reports how it ended.
 */
internal fun AppGraph.pluginAction(done: String?, block: suspend () -> Unit) {
    scope.launch {
        try {
            block()
            if (done != null) messages.show(done, Message.Tone.Ok)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            showPluginError(e)
        }
    }
}

/** A failed plugin call as a message: the plugin's own localized text when it sent one. */
internal fun AppGraph.showPluginError(e: Exception) {
    messages.show(string(R.string.msg_action_failed, pluginErrorText(e)), Message.Tone.Error)
}

internal fun pluginErrorText(e: Exception): String =
    (e as? PluginException)?.error?.userMessage?.takeIf { it.isNotBlank() }
        ?: e.message
        ?: e.javaClass.simpleName

/** Pause, resume, cancel, or (for an ended install) dismiss, which tells the plugin to forget it. */
internal fun AppGraph.controlInstall(install: ActiveInstall, action: Int) = pluginAction(
    if (action == InstallAction.CANCEL) string(R.string.msg_install_cancelled) else null,
) { plugins.controlInstall(install.installId, action) }

/** Starts [install] again as it was asked for: same variant, repair or install, title and listing. */
internal fun AppGraph.retryInstall(install: ActiveInstall) = pluginAction(null) {
    plugins.install(
        install.pluginId,
        install.sourceGameId,
        install.variantId,
        verify = install.verify,
        title = install.title,
        sourceGame = install.sourceGame,
    )
}

/** Dismisses every ended install (done, failed, cancelled) at once, as each row's Dismiss would. */
internal fun AppGraph.clearFinishedInstalls() = pluginAction(null) {
    plugins.installs.value.filter {
        it.isTerminal
    }.forEach { plugins.controlInstall(it.installId, InstallAction.FORGET) }
}
