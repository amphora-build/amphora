package build.amphora.sample

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.InputType
import android.text.format.Formatter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import build.amphora.sdk.AmphoraSdk
import build.amphora.sdk.engine.DeviceInfo
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.engine.Support
import build.amphora.sdk.library.AddResult
import build.amphora.sdk.library.BuiltinTool
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchPresentation
import build.amphora.sdk.session.LaunchResult
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionState
import java.io.File
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * A second host for the SDK: install the runtime, add an exe, launch, end,
 * and follow both state flows, through `:sdk`'s public API only. Plain Views
 * and a platform theme, none of Amphora's design system: the game window is
 * the SDK's own `SessionActivity` in the `:wine` process.
 */
class SampleActivity : ComponentActivity() {
    private val sdk by lazy { AmphoraSdk.get(applicationContext) }
    private var game: Game? = null

    private lateinit var deviceText: TextView
    private lateinit var runtimeText: TextView
    private lateinit var sessionText: TextView
    private lateinit var gameText: TextView
    private lateinit var resultText: TextView
    private lateinit var exePath: EditText
    private lateinit var grantFiles: Button
    private lateinit var install: Button
    private lateinit var play: Button
    private lateinit var notepad: Button
    private lateinit var resume: Button
    private lateinit var end: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        fun text(): TextView = TextView(this).also(column::addView)

        fun button(@StringRes label: Int, onClick: () -> Unit): Button = Button(this).apply {
            setText(label)
            setOnClickListener { onClick() }
        }.also(column::addView)

        text().text = getString(R.string.sample_recipe, sdk.recipe.id, sdk.recipe.runtime.name)
        deviceText = text().apply {
            id = R.id.sample_device_text
            setText(R.string.sample_device_probing)
        }
        runtimeText = text().apply { id = R.id.sample_runtime_text }
        sessionText = text().apply { id = R.id.sample_session_text }
        gameText = text()
        exePath = EditText(this).apply {
            setHint(R.string.sample_exe_hint)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }.also(column::addView)
        grantFiles = button(R.string.sample_grant_files) {
            val uri = Uri.fromParts("package", packageName, null)
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, uri))
        }
        install = button(R.string.sample_install) { sdk.runtime.install() }.apply { id = R.id.sample_install }
        button(R.string.sample_add) { act { add(File(exePath.text.toString().trim())) } }
        play = button(R.string.sample_play) { game?.let { act { start(LaunchTarget.Play(it)) } } }
        notepad =
            button(R.string.sample_notepad) { act { start(LaunchTarget.Tool(BuiltinTool.Notepad)) } }
                .apply { id = R.id.sample_notepad }
        resume = button(R.string.sample_resume) { sdk.sessions.resume() }
        end = button(R.string.sample_end) {
            act {
                sdk.sessions.end()
                "ended"
            }
        }.apply { id = R.id.sample_end }
        resultText = text().apply { id = R.id.sample_result_text }
        setContentView(ScrollView(this).apply { addView(column) })

        lifecycleScope.launch { deviceText.text = describe(sdk.device()) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(sdk.runtime.state, sdk.sessions.state, ::Pair).collect { (runtime, session) ->
                    render(runtime, session)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        grantFiles.isEnabled = !Environment.isExternalStorageManager()
    }

    private fun act(block: suspend () -> String) {
        lifecycleScope.launch { resultText.text = getString(R.string.sample_result, block()) }
    }

    private suspend fun add(exe: File): String = when (val added = sdk.library.add(exe)) {
        is AddResult.Added -> added.game.also(::select).title
        is AddResult.AlreadyAdded -> added.game.also(::select).title
        is AddResult.Rejected -> added.reason
    }

    private fun select(added: Game) {
        game = added
        render(sdk.runtime.state.value, sdk.sessions.state.value)
    }

    // With a host activity the session shares this task, so leaving the game comes back here.
    // The SDK holds it weakly while it prepares the launch.
    private suspend fun start(target: LaunchTarget): String =
        when (val result = sdk.sessions.launch(target, LaunchPresentation(hostActivity = this))) {
            is LaunchResult.Started -> "started ${result.sessionId}" + result.warnings.joinToString("") { " ($it)" }
            is LaunchResult.Busy -> "busy: ${result.session.title} is running"
            LaunchResult.RuntimeNotReady -> "the runtime is not installed"
            is LaunchResult.Failed -> "failed: ${result.message}"
        }

    private fun render(runtime: RuntimeState, session: SessionState) {
        runtimeText.text = getString(R.string.sample_runtime, describe(runtime))
        sessionText.text = getString(R.string.sample_session, describe(session))
        gameText.text = getString(R.string.sample_game, game?.title ?: getString(R.string.sample_game_none))
        val canLaunch = runtime is RuntimeState.Ready && session is SessionState.Idle
        install.isEnabled = runtime is RuntimeState.Missing || runtime is RuntimeState.Failed
        play.isEnabled = canLaunch && game != null
        notepad.isEnabled = canLaunch
        resume.isEnabled = session is SessionState.Live
        end.isEnabled = session is SessionState.Live
    }

    private fun describe(info: DeviceInfo): String {
        val support =
            when (val s = info.support) {
                Support.Supported -> getString(R.string.sample_supported)
                is Support.Untested -> s.reason(this)
                is Support.Unsupported -> s.reason(this)
            }
        return getString(R.string.sample_device, info.manufacturer, info.model, info.gpu ?: "?", support)
    }

    private fun describe(state: RuntimeState): String = when (state) {
        RuntimeState.Checking -> getString(R.string.sample_runtime_checking)
        is RuntimeState.Missing ->
            getString(R.string.sample_runtime_missing, size(state.downloaded), size(state.artifact.size))
        is RuntimeState.Working ->
            getString(R.string.sample_runtime_working, getString(state.phase.labelRes), (state.fraction * 100).toInt())
        is RuntimeState.Ready -> getString(R.string.sample_runtime_ready, state.runtime.manifest.name)
        is RuntimeState.Failed -> getString(R.string.sample_runtime_failed, state.error.message(this))
    }

    private fun size(bytes: Long): String = Formatter.formatShortFileSize(this, bytes)

    private fun describe(state: SessionState): String = when (state) {
        is SessionState.Idle ->
            state.last?.let { getString(R.string.sample_session_idle_last, it.title, it.seconds) }
                ?: getString(R.string.sample_session_idle)
        is SessionState.Launching ->
            getString(R.string.sample_session_launching, state.title, getString(state.step.labelRes))
        is SessionState.Live ->
            getString(
                R.string.sample_session_live,
                state.session.title,
                getString(state.session.phase.labelRes),
                state.session.pid,
            )
    }
}
