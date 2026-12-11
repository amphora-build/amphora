package build.amphora

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import build.amphora.sdk.AmphoraLocale
import build.amphora.shell.AmphoraAppUi
import build.amphora.shell.ControllerInput
import build.amphora.ui.theme.AmphoraTheme

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AmphoraLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        window.isNavigationBarContrastEnforced = false
        hideStatusBar()
        val graph = (application as AmphoraApp).graph
        graph.startPlugins()
        handleExternalLaunch(intent, graph, hasSavedState = savedInstanceState != null)
        // Controller shortcuts are read at the window, ahead of Compose focus routing.
        val callback = window.callback
        window.callback = object : Window.Callback by callback {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean =
                ControllerInput.onKey(event) || callback.dispatchKeyEvent(event)
        }
        setContent {
            CompositionLocalProvider(LocalAppGraph provides graph) {
                AmphoraTheme { AmphoraAppUi() }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val graph = (application as AmphoraApp).graph
        handleExternalLaunch(intent, graph, hasSavedState = false)
    }

    private fun handleExternalLaunch(intent: Intent?, graph: AppGraph, hasSavedState: Boolean) {
        if (intent == null || ExternalLaunch.shouldIgnoreIntent(intent.flags, hasSavedState)) return
        val request = ExternalLaunch.parse(intent) ?: return
        // Consume once so rotation, history relaunch, or activity recreation never re-launches.
        intent.action = Intent.ACTION_MAIN
        intent.data = null
        intent.removeExtra(ExternalLaunch.EXTRA_GAME_ID)
        intent.removeExtra(ExternalLaunch.EXTRA_GAME_ID_ALT)
        intent.removeExtra(ExternalLaunch.EXTRA_EXE_PATH)
        intent.removeExtra(ExternalLaunch.EXTRA_EXE_PATH_ALT)
        ExternalLaunch.dispatch(request, graph, hostContext = this)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        ControllerInput.onTouch()
        return super.dispatchTouchEvent(ev)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideStatusBar()
    }

    private fun hideStatusBar() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.statusBars())
    }
}
