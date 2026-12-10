package build.amphora

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import build.amphora.plugin.ControllerSupport
import build.amphora.plugin.PluginContract
import build.amphora.plugin.host.PluginHost
import build.amphora.plugin.host.PreparedPluginLaunch
import build.amphora.plugins.DownloadSpeedTracker
import build.amphora.plugins.DownloadTelemetry
import build.amphora.plugins.PluginArtworkCache
import build.amphora.sdk.AmphoraLocale
import build.amphora.sdk.AmphoraSdk
import build.amphora.sdk.engine.AddonResult
import build.amphora.sdk.engine.AddonState
import build.amphora.sdk.engine.Component
import build.amphora.sdk.engine.RedistPackage
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchExtras
import build.amphora.sdk.session.LaunchPresentation
import build.amphora.sdk.session.LaunchResult
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionState
import build.amphora.sdk.settings.SettingLevel
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The app's object graph: the SDK plus the few things screens share. Manual
 * DI, one per process, created on first use (never in the `:wine` process).
 */
class AppGraph(val app: Application) {
    /** Work that must outlive the screen that started it: launches, removals. */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val sdk: AmphoraSdk = AmphoraSdk.get(app)
    val messages = Messages()
    val prefs = UiPrefs(app)
    val launcher = Launcher(sdk, messages, scope, ::string, ::plugins)

    /** Game-source plugins (17-PLUGIN-ARCHITECTURE), created on first use like the SDK. */
    val plugins: PluginHost by lazy { PluginHost.get(app, sdk) }

    /** Process-wide memory + disk cache for plugin catalog covers. */
    val pluginArtwork: PluginArtworkCache by lazy { PluginArtworkCache(File(app.cacheDir, "plugin-artwork")) }

    private val downloadTracker: DownloadSpeedTracker by lazy { DownloadSpeedTracker(plugins.installs, scope) }

    /** Live aggregate download speed curve and totals shared across screens. */
    val downloadTelemetry: StateFlow<DownloadTelemetry> get() = downloadTracker.telemetry

    private val _pendingExternalAdd = MutableStateFlow<PendingExternalAdd?>(null)
    val pendingExternalAdd: StateFlow<PendingExternalAdd?> = _pendingExternalAdd.asStateFlow()

    fun requestExternalAddConfirmation(pending: PendingExternalAdd) {
        _pendingExternalAdd.value = pending
    }

    fun clearExternalAddConfirmation() {
        _pendingExternalAdd.value = null
    }

    /** Resolves a string resource using the currently active in-app language. */
    fun string(@StringRes id: Int, vararg args: Any): String = AmphoraLocale.wrap(app).getString(id, *args)

    private var monoJob: Job? = null

    /** Installs an official Microsoft redistributable via [AmphoraSdk.redist] and shows a snackbar notice. */
    fun installRedist(game: Game, pack: RedistPackage) {
        sdk.redist.install(game, pack) { _, errorMessage ->
            if (errorMessage != null) {
                messages.show(string(R.string.redist_failed, errorMessage), Message.Tone.Error)
            } else {
                messages.show(string(R.string.redist_started, pack.shortTitle), Message.Tone.Ok)
            }
        }
    }
    private var pluginsStarted = false
    private val packageChanges = Channel<PackageChange>(Channel.UNLIMITED)

    /**
     * Once per process, from the main activity: discovers plugins, re-attaches installs
     * left pending by an earlier process, and watches package install/uninstall broadcasts
     * scoped to known or plugin-declaring APKs so companion plugins appear and disappear
     * without manual refresh.
     */
    fun startPlugins() {
        if (pluginsStarted) return
        pluginsStarted = true
        downloadTracker.start()
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            }
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val pkg = intent.data?.schemeSpecificPart?.takeIf { it.isNotEmpty() } ?: return
                    if (
                        intent.action == Intent.ACTION_PACKAGE_REMOVED &&
                        intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                    ) {
                        return
                    }
                    val isKnownPlugin = plugins.plugins.value.any { it.packageName == pkg }
                    if (!isKnownPlugin && !declaresPluginService(pkg)) return
                    packageChanges.trySend(
                        PackageChange(
                            packageName = pkg,
                            replacedKnownPlugin = isKnownPlugin && intent.action == Intent.ACTION_PACKAGE_REPLACED,
                        ),
                    )
                }
            }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch {
            refreshPlugins(reconnectAll = true)
            for (first in packageChanges) {
                delay(PACKAGE_REFRESH_DEBOUNCE_MS)
                val replaced = LinkedHashSet<String>()
                if (first.replacedKnownPlugin) replaced += first.packageName
                while (true) {
                    val next = packageChanges.tryReceive().getOrNull() ?: break
                    if (next.replacedKnownPlugin) replaced += next.packageName
                }
                refreshPlugins(reconnectAll = false, replacedPackages = replaced)
            }
        }
    }

    private fun declaresPluginService(packageName: String): Boolean = runCatching {
        app.packageManager
            .queryIntentServices(Intent(PluginContract.ACTION_GAME_SOURCE_PLUGIN).setPackage(packageName), 0)
            .isNotEmpty()
    }.getOrDefault(false)

    private suspend fun refreshPlugins(reconnectAll: Boolean, replacedPackages: Set<String> = emptySet()) {
        try {
            plugins.refresh()
            if (reconnectAll) {
                plugins.reconnectPendingInstalls()
            } else {
                for (pkg in replacedPackages) {
                    plugins.reconnectPendingInstallsForPackage(pkg)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "plugin refresh failed", e)
        }
    }

    private data class PackageChange(val packageName: String, val replacedKnownPlugin: Boolean)

    /** Installs Wine Mono in the app scope (leaving the screen must not stop it) and says how it ended. */
    fun installMono() {
        val state = sdk.mono.state.value
        if (monoJob?.isActive == true || state is AddonState.Downloading || state is AddonState.Installing) return
        monoJob =
            scope.launch {
                when (val result = sdk.mono.install()) {
                    is AddonResult.Installed -> messages.show(string(R.string.msg_mono_installed), Message.Tone.Ok)
                    is AddonResult.Failed ->
                        messages.show(
                            string(R.string.mono_failed, result.error.message(AmphoraLocale.wrap(app))),
                            Message.Tone.Error,
                        )
                    AddonResult.Unavailable -> Unit
                }
            }
    }
}

private const val TAG = "AmphoraApp"
private const val PACKAGE_REFRESH_DEBOUNCE_MS = 350L

val LocalAppGraph = staticCompositionLocalOf<AppGraph> { error("no AppGraph") }

/** One-line notices for the snackbar, with an optional action (Undo, Log). */
class Messages {
    private val flow = MutableSharedFlow<Message>(extraBufferCapacity = 8)
    val events: SharedFlow<Message> = flow.asSharedFlow()
    private val dismissFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val dismissals: SharedFlow<Unit> = dismissFlow.asSharedFlow()

    fun show(
        text: String,
        tone: Message.Tone = Message.Tone.Info,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
    ) {
        flow.tryEmit(Message(text, tone, actionLabel, onAction))
    }

    fun dismiss() {
        dismissFlow.tryEmit(Unit)
    }
}

data class Message(
    val text: String,
    val tone: Tone,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
) {
    enum class Tone { Info, Ok, Warn, Error }
}

/** UI preferences: not settings (those belong to the SDK), just how screens are shown. */
class UiPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    private val _settingsLevel = MutableStateFlow(readLevel())
    val settingsLevel: StateFlow<SettingLevel> = _settingsLevel.asStateFlow()

    fun setSettingsLevel(level: SettingLevel) {
        prefs.edit { putString(KEY_LEVEL, level.name) }
        _settingsLevel.value = level
    }

    /** Where the add-game browser was last, so it reopens there. */
    var browseDir: String?
        get() = prefs.getString(KEY_BROWSE, null)
        set(value) = prefs.edit { putString(KEY_BROWSE, value) }

    private fun readLevel(): SettingLevel =
        prefs.getString(KEY_LEVEL, null)?.let { name -> SettingLevel.entries.firstOrNull { it.name == name } }
            ?: SettingLevel.Basic

    private companion object {
        const val KEY_LEVEL = "settings.level"
        const val KEY_BROWSE = "browse.dir"
    }
}

/** The key a launch button registers under in [LaunchAnchors]. */
val LaunchTarget.anchorKey: String
    get() =
        when (this) {
            is LaunchTarget.Play -> "game:${game.id}"
            is LaunchTarget.Tool -> "tool:${tool.name}"
        }

/**
 * Where each launch button is now, so a flood that left from it can come back
 * to it. Holds layout coordinates weakly: screens come and go, and a detached
 * button is simply not there to land on.
 */
class LaunchAnchors {
    private val coordinates = HashMap<String, WeakReference<LayoutCoordinates>>()

    fun put(key: String, layout: LayoutCoordinates) {
        coordinates[key] = WeakReference(layout)
    }

    fun boundsOf(key: String): Rect? = coordinates[key]?.get()
        ?.takeIf { it.isAttached }
        ?.boundsInRoot()
        ?.takeIf { it.width > 1f && it.height > 1f }
}

/**
 * The flood that was on screen when the library went behind the session. The
 * system's task snapshot of the library shows it, so the library comes back
 * showing it too, then returns it to the button it left from.
 */
data class ReturnFlood(val anchorKey: String, val floodColor: Color, val accentMorph: Boolean)

/** Active Canvas color-flood expansion from the tapped Start button into [SessionActivity]. */
data class LaunchTransition(
    val target: LaunchTarget,
    val origin: Rect?,
    val floodColor: Color,
    val accentMorph: Boolean = true,
    val startedAt: Long = System.currentTimeMillis(),
    val onCovered: () -> Unit,
)

/**
 * Starts sessions and turns every outcome into something the user can read.
 * Launches run in the app scope: leaving the screen must not cancel one
 * halfway through handing over to the session process.
 */
class Launcher(
    private val sdk: AmphoraSdk,
    private val messages: Messages,
    private val scope: CoroutineScope,
    private val string: (Int, Array<out Any>) -> String,
    private val plugins: () -> PluginHost,
) {
    private val _transition = MutableStateFlow<LaunchTransition?>(null)
    val transition: StateFlow<LaunchTransition?> = _transition.asStateFlow()
    private var transitionCleanupJob: Job? = null
    private val _returning = MutableStateFlow<ReturnFlood?>(null)
    val returning: StateFlow<ReturnFlood?> = _returning.asStateFlow()
    private val _preparingPlugin = MutableStateFlow(false)
    val preparingPlugin: StateFlow<Boolean> = _preparingPlugin.asStateFlow()
    private val preparing = AtomicBoolean(false)
    val anchors = LaunchAnchors()

    /** The component [target] needs that this recipe lacks (x86 without FEX), if any. */
    fun missingComponent(target: LaunchTarget): Component? {
        val game = (target as? LaunchTarget.Play)?.game ?: return null
        return Component.Fex.takeIf { !game.arch.native && it !in sdk.recipe.components }
    }

    fun launch(
        target: LaunchTarget,
        origin: Rect? = null,
        accentMorph: Boolean = true,
        floodColor: Color = Color(0xFF0B0C0E),
        hostContext: Context? = null,
    ) {
        if (target is LaunchTarget.Play) {
            val host = plugins()
            val managed = host.managedGames.value[target.game.id]
            val updating =
                managed != null &&
                    host.installs.value.any {
                        !it.isTerminal &&
                            it.pluginId == managed.pluginId &&
                            it.sourceGameId == managed.sourceGameId
                    }
            if (updating) {
                messages.show(
                    string(R.string.msg_launch_blocked_updating, arrayOf(target.game.title)),
                    Message.Tone.Warn,
                )
                return
            }
        }
        if (!preparing.compareAndSet(false, true)) return
        val canFlood = sdk.runtime.current != null && sdk.sessions.state.value is SessionState.Idle
        val covered = CompletableDeferred<Unit>()
        val active =
            if (canFlood) {
                LaunchTransition(
                    target = target,
                    origin = origin,
                    floodColor = floodColor,
                    accentMorph = accentMorph,
                    onCovered = { covered.complete(Unit) },
                )
            } else {
                null
            }
        if (active != null) {
            transitionCleanupJob?.cancel()
            _returning.value = null
            _transition.value = active
        }
        // Built outside the coroutine so only the presentation's weak reference outlives this call.
        val presentation =
            LaunchPresentation(
                floodColor = active?.floodColor?.toArgb(),
                hostActivity = hostContext?.findActivity(),
                awaitReadyToPresent = active?.let { { covered.await() } },
                launchStartedAt = active?.startedAt ?: System.currentTimeMillis(),
            )
        scope.launch {
            val prepared =
                if (target is LaunchTarget.Play && canFlood) {
                    _preparingPlugin.value = true
                    try {
                        val wineLocale =
                            runCatching { sdk.settings.resolve(target.game).value("wine.locale") }
                                .getOrNull()
                                ?.takeIf { it.isNotBlank() && it != "auto" }
                                ?.replace('_', '-')
                        plugins().prepareLaunch(target.game, localeOverride = wineLocale)
                    } catch (e: CancellationException) {
                        covered.cancel()
                        if (active != null && _transition.value === active) _transition.value = null
                        preparing.set(false)
                        throw e
                    } catch (e: Exception) {
                        covered.cancel()
                        if (active != null && _transition.value === active) _transition.value = null
                        preparing.set(false)
                        messages.show(
                            string(R.string.msg_launch_failed, arrayOf(e.message ?: e.javaClass.simpleName)),
                            Message.Tone.Error,
                        )
                        return@launch
                    } finally {
                        _preparingPlugin.value = false
                    }
                } else {
                    null
                }
            val preferVirtualGamepad =
                (target as? LaunchTarget.Play)?.let { play ->
                    val record = plugins().managedGames.value[play.game.id]
                    record != null &&
                        record.controllerSupport == ControllerSupport.FULL &&
                        !record.preferDirectTouch
                } ?: false
            val launchExtras =
                when {
                    prepared != null -> prepared.extras.copy(
                        preferVirtualGamepad = prepared.extras.preferVirtualGamepad || preferVirtualGamepad,
                    )
                    preferVirtualGamepad -> LaunchExtras(preferVirtualGamepad = true)
                    else -> null
                }
            val result =
                try {
                    if (launchExtras != null) {
                        sdk.sessions.launch(target, presentation, launchExtras)
                    } else {
                        sdk.sessions.launch(target, presentation)
                    }
                } catch (e: Throwable) {
                    if (prepared != null) cleanupPrepared(prepared)
                    throw e
                } finally {
                    preparing.set(false)
                }
            when (result) {
                is LaunchResult.Started -> {
                    if (prepared != null) watchSessionEnd(result.sessionId, prepared)
                    result.warnings.forEach { messages.show(it, Message.Tone.Warn) }
                    if (active != null) {
                        // Hold solid flood until SessionActivity covers MainActivity (ON_STOP),
                        // with a fallback timeout if the host stayed visible.
                        transitionCleanupJob?.cancel()
                        transitionCleanupJob =
                            scope.launch {
                                delay(TRANSITION_HANDOFF_TIMEOUT_MS)
                                if (_transition.value === active) _transition.value = null
                            }
                    }
                }
                is LaunchResult.Busy -> {
                    if (prepared != null) cleanupPrepared(prepared)
                    covered.cancel()
                    if (active != null && _transition.value === active) _transition.value = null
                    messages.show(string(R.string.msg_session_busy, arrayOf(result.session.title)), Message.Tone.Warn)
                }
                LaunchResult.RuntimeNotReady -> {
                    if (prepared != null) cleanupPrepared(prepared)
                    covered.cancel()
                    if (active != null && _transition.value === active) _transition.value = null
                    messages.show(string(R.string.msg_runtime_not_ready, emptyArray()), Message.Tone.Warn)
                }
                is LaunchResult.Failed -> {
                    if (prepared != null) cleanupPrepared(prepared)
                    covered.cancel()
                    if (active != null && _transition.value === active) _transition.value = null
                    messages.show(string(R.string.msg_launch_failed, arrayOf(result.message)), Message.Tone.Error)
                }
            }
        }
    }

    private fun watchSessionEnd(sdkSessionId: String, prepared: PreparedPluginLaunch) {
        scope.launch {
            try {
                // First wait briefly for the session to appear Live (or already have ended with this id).
                val appeared =
                    kotlinx.coroutines.withTimeoutOrNull(SESSION_APPEAR_TIMEOUT_MS) {
                        sdk.sessions.state.first { state ->
                            (state is SessionState.Live && state.session.id == sdkSessionId) ||
                                (state is SessionState.Idle && state.last?.id == sdkSessionId)
                        }
                    }
                if (appeared is SessionState.Live) {
                    sdk.sessions.state.first { state ->
                        when (state) {
                            is SessionState.Idle -> true
                            is SessionState.Live -> state.session.id != sdkSessionId
                            is SessionState.Launching -> false
                        }
                    }
                }
            } finally {
                withContext(NonCancellable) { cleanupPrepared(prepared) }
            }
        }
    }

    private suspend fun cleanupPrepared(prepared: PreparedPluginLaunch) {
        try {
            plugins().cleanupLaunch(prepared)
        } catch (e: Exception) {
            Log.w(TAG, "cleanupLaunch failed for ${prepared.sessionId}", e)
        }
    }

    /** Clears the launch flood overlay once SessionActivity has taken the foreground. */
    fun clearTransition() {
        transitionCleanupJob?.cancel()
        transitionCleanupJob = null
        _transition.value = null
    }

    /**
     * The library stopped: a flood still on screen is what its task snapshot shows,
     * so keep it as the return flood the library comes back with.
     */
    fun onHostStopped() {
        val active = _transition.value ?: return
        _returning.value = ReturnFlood(active.target.anchorKey, active.floodColor, active.accentMorph)
        clearTransition()
    }

    /** The return flood has landed (or faded): the library is itself again. */
    fun clearReturn() {
        _returning.value = null
    }

    fun resume() {
        if (!sdk.sessions.resume()) {
            messages.show(string(R.string.msg_session_already_ended, emptyArray()), Message.Tone.Info)
        }
    }

    fun end() {
        scope.launch {
            sdk.sessions.end()
            messages.show(string(R.string.msg_session_ended, emptyArray()), Message.Tone.Ok)
        }
    }

    private companion object {
        const val TRANSITION_HANDOFF_TIMEOUT_MS = 2_500L
        const val SESSION_APPEAR_TIMEOUT_MS = 5_000L
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
