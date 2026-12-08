package build.amphora

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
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
        handleExternalLaunch(intent, graph)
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
        handleExternalLaunch(intent, graph)
    }

    private fun handleExternalLaunch(intent: Intent?, graph: AppGraph) {
        val request = ExternalLaunch.parse(intent) ?: return
        // Consume once so rotation or activity recreation never re-launches.
        intent?.action = Intent.ACTION_MAIN
        intent?.data = null
        ExternalLaunch.dispatch(request, graph, hostContext = this)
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
