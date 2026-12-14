package build.amphora.system

import android.os.Environment
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import build.amphora.AppGraph
import build.amphora.Message
import build.amphora.R
import build.amphora.sdk.container.PrefixInfo
import build.amphora.sdk.container.TemplateInfo
import build.amphora.sdk.engine.AddonState
import build.amphora.sdk.engine.DeviceInfo
import build.amphora.sdk.engine.Recipe
import build.amphora.sdk.engine.RuntimeSource
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.engine.RuntimeSwitchResult
import build.amphora.sdk.engine.RuntimeUpdate
import build.amphora.sdk.engine.UpdateCheckResult
import build.amphora.sdk.engine.VerifyResult
import build.amphora.sdk.library.Game
import build.amphora.sdk.logs.LogFile
import build.amphora.sdk.session.SessionState
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A value that is loaded once and refreshed on demand. */
sealed interface Load<out T> {
    data object Loading : Load<Nothing>

    data class Done<T>(val value: T) : Load<T>

    data class Failed(val message: String) : Load<Nothing>
}

/** The template, and every prefix made from it. */
data class PrefixOverview(val template: TemplateInfo?, val prefixes: List<PrefixInfo>) {
    val bytes: Long get() = prefixes.sumOf { it.bytes }
    val userdataBytes: Long get() = prefixes.sumOf { it.userdataBytes }
    val default: PrefixInfo? get() = prefixes.firstOrNull { it.id == Game.DEFAULT_PREFIX }
}

data class SystemUi(
    val device: Load<DeviceInfo> = Load.Loading,
    val prefixes: Load<PrefixOverview> = Load.Loading,
    /** [prefixes] is the last known overview while a fresh measurement runs. */
    val prefixesRefreshing: Boolean = false,
    val logs: Load<List<LogFile>> = Load.Loading,
    val verify: Load<VerifyResult>? = null,
    val checkingUpdates: Boolean = false,
    val storageAccess: Boolean = false,
    /** Prefix reset or runtime removal running. */
    val busy: Boolean = false,
)

class SystemViewModel(private val graph: AppGraph) : ViewModel() {
    private val sdk = graph.sdk
    private val _ui = MutableStateFlow(
        graph.lastPrefixOverview?.let { SystemUi(prefixes = Load.Done(it), prefixesRefreshing = true) } ?: SystemUi(),
    )
    val ui: StateFlow<SystemUi> = _ui.asStateFlow()

    val runtime: StateFlow<RuntimeState> = sdk.runtime.state
    val recipe: StateFlow<Recipe> = sdk.runtime.recipe
    val runtimeSource: StateFlow<RuntimeSource> = sdk.runtime.source
    val availableUpdate: StateFlow<RuntimeUpdate?> = sdk.runtime.availableUpdate
    val canRollback: StateFlow<Boolean> = sdk.runtime.canRollback
    val games: StateFlow<List<Game>?> = sdk.library.games
    val session: StateFlow<SessionState> = sdk.sessions.state
    val dataDir = sdk.dataDir
    val sideloadDir = sdk.sideloadDir
    val mono: StateFlow<AddonState> = sdk.mono.state
    val monoArtifact get() = sdk.mono.artifact

    init {
        loadDevice()
        refresh()
    }

    /** What can change while the screen is away: runtime archive, prefix, logs, storage access. */
    fun refresh() {
        sdk.runtime.refresh()
        _ui.update { it.copy(storageAccess = Environment.isExternalStorageManager()) }
        viewModelScope.launch {
            _ui.update { it.copy(prefixesRefreshing = it.prefixes is Load.Done) }
            val prefixes = loadPrefixes()
            _ui.update { it.copy(prefixes = prefixes, prefixesRefreshing = false) }
        }
        viewModelScope.launch { _ui.update { it.copy(logs = load { sdk.logs.list() }) } }
    }

    private fun loadDevice() {
        viewModelScope.launch { _ui.update { it.copy(device = load { sdk.device() }) } }
    }

    fun install() = sdk.runtime.install()

    fun cancelInstall() = sdk.runtime.cancel()

    /**
     * Verifies the runtime's files. Re-entry is ignored while a check or another runtime action
     * runs; a fast re-check still shows its progress for a beat and says how it ended, so a repeat
     * tap visibly answers.
     */
    fun verify() {
        if (_ui.value.verify == Load.Loading || _ui.value.busy) return
        _ui.update { it.copy(verify = Load.Loading) }
        viewModelScope.launch {
            val started = SystemClock.elapsedRealtime()
            val result = load { sdk.runtime.verify() }
            delay((MIN_VERIFY_FEEDBACK_MS - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(0L))
            _ui.update { it.copy(verify = result) }
            val time = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date())
            when (result) {
                is Load.Done -> graph.messages.show(
                    graph.string(
                        if (result.value.ok) R.string.msg_runtime_verified else R.string.msg_runtime_verify_problem,
                        time,
                    ),
                    if (result.value.ok) Message.Tone.Ok else Message.Tone.Error,
                )
                is Load.Failed -> graph.messages.show(
                    graph.string(R.string.msg_runtime_verify_problem, time),
                    Message.Tone.Error,
                )
                else -> Unit
            }
        }
    }

    fun uninstall() = busy(R.string.msg_runtime_uninstalled) {
        sdk.runtime.uninstall()
        _ui.update { it.copy(verify = null) }
    }

    fun checkForRuntimeUpdates() {
        if (_ui.value.checkingUpdates || _ui.value.busy) return
        _ui.update { it.copy(checkingUpdates = true) }
        viewModelScope.launch {
            try {
                when (val result = sdk.runtime.checkForUpdates(force = true)) {
                    is UpdateCheckResult.Available ->
                        graph.messages.show(
                            graph.string(R.string.msg_runtime_update_found, result.update.recipeId),
                            Message.Tone.Ok,
                        )
                    UpdateCheckResult.UpToDate ->
                        graph.messages.show(graph.string(R.string.msg_runtime_up_to_date), Message.Tone.Ok)
                    is UpdateCheckResult.Failed ->
                        graph.messages.show(
                            graph.string(R.string.msg_runtime_update_check_failed, result.status),
                            Message.Tone.Error,
                        )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                graph.messages.show(
                    graph.string(R.string.msg_runtime_update_check_failed, e.message ?: e.javaClass.simpleName),
                    Message.Tone.Error,
                )
            } finally {
                _ui.update { it.copy(checkingUpdates = false) }
            }
        }
    }

    fun applyRuntimeUpdate() {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        graph.scope.launch {
            try {
                when (val res = sdk.runtime.applyUpdate()) {
                    is RuntimeSwitchResult.Switched -> {
                        _ui.update { it.copy(verify = null, prefixes = loadPrefixes()) }
                        graph.messages.show(
                            graph.string(R.string.msg_runtime_update_started, res.recipeId),
                            Message.Tone.Ok,
                        )
                    }
                    is RuntimeSwitchResult.Busy -> graph.messages.show(res.reason, Message.Tone.Error)
                    is RuntimeSwitchResult.Unavailable -> graph.messages.show(res.reason, Message.Tone.Error)
                    is RuntimeSwitchResult.Failed -> graph.messages.show(res.reason, Message.Tone.Error)
                }
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    fun rollbackRuntime() {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        graph.scope.launch {
            try {
                when (val res = sdk.runtime.rollback()) {
                    is RuntimeSwitchResult.Switched -> {
                        _ui.update { it.copy(verify = null, prefixes = loadPrefixes()) }
                        graph.messages.show(
                            graph.string(R.string.msg_runtime_rolled_back, res.recipeId),
                            Message.Tone.Ok,
                        )
                    }
                    is RuntimeSwitchResult.Busy -> graph.messages.show(res.reason, Message.Tone.Error)
                    is RuntimeSwitchResult.Unavailable -> graph.messages.show(res.reason, Message.Tone.Error)
                    is RuntimeSwitchResult.Failed -> graph.messages.show(res.reason, Message.Tone.Error)
                }
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    fun installMono() = graph.installMono()

    fun removeMono() = busy(R.string.msg_mono_removed) { sdk.mono.remove() }

    fun resetPrefix() = busy(R.string.msg_prefix_reset) {
        sdk.prefixes.reset(Game.DEFAULT_PREFIX)
        _ui.update { it.copy(prefixes = loadPrefixes()) }
    }

    private suspend fun loadPrefixes(): Load<PrefixOverview> =
        load { PrefixOverview(sdk.prefixes.template(), sdk.prefixes.list()).also { graph.lastPrefixOverview = it } }

    fun clearLogs() = busy(R.string.msg_logs_cleared) {
        sdk.logs.clear()
        _ui.update { it.copy(logs = load { sdk.logs.list() }) }
    }

    /** Destructive work runs in the app scope: leaving the screen must not stop it halfway. */
    private fun busy(@StringRes doneRes: Int, block: suspend () -> Unit) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        graph.scope.launch {
            try {
                block()
                graph.messages.show(graph.string(doneRes), Message.Tone.Ok)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                graph.messages.show(
                    graph.string(R.string.msg_action_failed, e.message ?: e.javaClass.simpleName),
                    Message.Tone.Error,
                )
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    private suspend fun <T> load(block: suspend () -> T): Load<T> = try {
        Load.Done(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Load.Failed(e.message ?: e.javaClass.simpleName)
    }
}

/** The shortest a runtime check shows its progress, so a cached, instant result still reads as a check. */
private const val MIN_VERIFY_FEEDBACK_MS = 250L
