package build.amphora.debug

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import build.amphora.sdk.AmphoraSdk
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.library.AddResult
import build.amphora.sdk.library.BuiltinTool
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchExtras
import build.amphora.sdk.session.LaunchResult
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.settings.SettingsCatalog
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Starts or ends a session from the command line, for device tests: what a
 * user does with taps, done through the SDK's public API. Only in debug
 * builds (`app/src/debug`); a release build has no such entry.
 *
 * ```
 * am start -n build.amphora/.debug.RunActivity --es exe /sdcard/…/Game.exe \
 *     [--es args "--bench 8"] [--es set "display.frameRate=game|debug.dxvkLog=info"]
 * am start -n build.amphora/.debug.RunActivity --es tool console [--es args "cmd /c Z:\\…\\batch.cmd"]
 * am start -n build.amphora/.debug.RunActivity --es end 1
 * am start -n build.amphora/.debug.RunActivity --es remove /sdcard/…/Game.exe
 * am start -n build.amphora/.debug.RunActivity --es install 1
 * ```
 *
 * `exe` is added to the library when it is not there. `args` and `set`
 * replace all of the game's own settings, so a run does not depend on what an
 * earlier one left behind. A session that is still running is ended first.
 * `remove` takes the game out of the library again, with its prefix and
 * settings (the exe stays). `install` downloads (or resumes) and installs the
 * recipe's runtime if it is not already ready. The outcome is one line in the
 * system log under [TAG]: `started <id>`, `ended`, `removed`, `installed`, or
 * `failed: <why>`.
 */
class RunActivity : ComponentActivity() {
    private var finishOnStop = false
    private var activeJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(commandIntent: Intent) {
        val sdk = AmphoraSdk.get(this)
        finishOnStop = false
        activeJob?.cancel()
        // The activity stays until the session's own activity is up: an app without one may not start it.
        activeJob =
            lifecycleScope.launch {
                val outcome =
                    try {
                        sdk.sessions.end()
                        when {
                            commandIntent.hasExtra("end") -> "ended"
                            commandIntent.hasExtra("install") -> installRuntime(sdk)
                            commandIntent.hasExtra("remove") -> remove(sdk, commandIntent)
                            commandIntent.hasExtra("tool") -> runTool(sdk, commandIntent)
                            else -> run(sdk, commandIntent)
                        }
                    } catch (e: IllegalStateException) {
                        "failed: ${e.message}"
                    } catch (e: IOException) {
                        "failed: ${e.message ?: e.javaClass.simpleName}"
                    }
                Log.i(TAG, outcome)
                // Finishing while SessionActivity's new-task transition is still in flight can
                // hand focus back to the launcher on Android 15; wait until we are stopped.
                if (outcome.startsWith("started ") && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    finishOnStop = true
                } else {
                    finish()
                }
            }
    }

    override fun onStop() {
        super.onStop()
        if (finishOnStop) {
            finishOnStop = false
            finish()
        }
    }

    private suspend fun run(sdk: AmphoraSdk, commandIntent: Intent): String {
        val exe = File(commandIntent.getStringExtra("exe") ?: error("no exe"))
        check(
            sdk.runtime.state.first {
                it !is RuntimeState.Checking
            } is RuntimeState.Ready,
        ) { "the runtime is not installed" }
        sdk.library.games.filterNotNull().first()
        val game =
            when (val added = sdk.library.add(exe)) {
                is AddResult.Added -> added.game
                is AddResult.AlreadyAdded -> added.game
                is AddResult.Rejected -> error("${exe.path}: ${added.reason}")
            }
        applySettings(sdk, game, commandIntent)
        return when (val result = sdk.sessions.launch(LaunchTarget.Play(game))) {
            is LaunchResult.Started -> "started ${result.sessionId}" + result.warnings.joinToString("") { " ($it)" }
            is LaunchResult.Busy -> "failed: ${result.session.title} is still running"
            LaunchResult.RuntimeNotReady -> "failed: the runtime is not installed"
            is LaunchResult.Failed -> "failed: ${result.message}"
        }
    }

    private suspend fun runTool(sdk: AmphoraSdk, commandIntent: Intent): String {
        val toolName = commandIntent.getStringExtra("tool").orEmpty()
        val tool =
            BuiltinTool.entries.firstOrNull { it.name.equals(toolName, ignoreCase = true) }
                ?: error("unknown tool: $toolName")
        check(
            sdk.runtime.state.first {
                it !is RuntimeState.Checking
            } is RuntimeState.Ready,
        ) { "the runtime is not installed" }
        val extras = LaunchExtras(args = splitArgs(commandIntent.getStringExtra("args")))
        return when (val result = sdk.sessions.launch(LaunchTarget.Tool(tool), extras = extras)) {
            is LaunchResult.Started -> "started ${result.sessionId}" + result.warnings.joinToString("") { " ($it)" }
            is LaunchResult.Busy -> "failed: ${result.session.title} is still running"
            LaunchResult.RuntimeNotReady -> "failed: the runtime is not installed"
            is LaunchResult.Failed -> "failed: ${result.message}"
        }
    }

    private fun splitArgs(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = ArrayList<String>()
        val current = StringBuilder()
        var inQuotes = false
        for (ch in raw) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch.isWhitespace() && !inQuotes -> {
                    if (current.isNotEmpty()) {
                        out += current.toString()
                        current.setLength(0)
                    }
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    private suspend fun installRuntime(sdk: AmphoraSdk): String {
        val before = sdk.runtime.state.first { it !is RuntimeState.Checking }
        if (before is RuntimeState.Ready) return "installed"
        sdk.runtime.install()
        val done =
            sdk.runtime.state.first { state ->
                state !== before && (state is RuntimeState.Ready || state is RuntimeState.Failed)
            }
        return when (done) {
            is RuntimeState.Ready -> "installed"
            is RuntimeState.Failed -> "failed: ${done.error}"
            else -> error("unexpected runtime state: $done")
        }
    }

    private suspend fun remove(sdk: AmphoraSdk, commandIntent: Intent): String {
        val path = File(commandIntent.getStringExtra("remove").orEmpty()).canonicalPath
        val game = sdk.library.games.filterNotNull().first().firstOrNull { it.exePath == path }
            ?: error("$path is not in the library")
        sdk.library.remove(game.id)?.let { error(it) }
        return "removed"
    }

    private suspend fun applySettings(sdk: AmphoraSdk, game: Game, commandIntent: Intent) {
        sdk.settings.resetGame(game)
        val values = LinkedHashMap<String, String>()
        commandIntent.getStringExtra("args")?.takeIf { it.isNotEmpty() }?.let { values[SettingsCatalog.ARGS] = it }
        for (pair in commandIntent.getStringExtra("set").orEmpty().split('|').filter { it.isNotEmpty() }) {
            val (id, value) = pair.split('=', limit = 2).takeIf { it.size == 2 } ?: error("not id=value: $pair")
            values[id] = value
        }
        for ((id, value) in values) sdk.settings.setGame(game, id, value)?.let { error("$id=$value: $it") }
    }

    private companion object {
        const val TAG = "AmphoraRun"
    }
}
