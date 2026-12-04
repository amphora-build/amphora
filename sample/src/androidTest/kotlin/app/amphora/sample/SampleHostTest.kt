package app.amphora.sample

import android.os.Build
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.amphora.sdk.AmphoraSdk
import app.amphora.sdk.engine.RuntimeState
import app.amphora.sdk.library.BuiltinTool
import app.amphora.sdk.session.LaunchPresentation
import app.amphora.sdk.session.LaunchResult
import app.amphora.sdk.session.LaunchTarget
import app.amphora.sdk.session.SessionPhase
import app.amphora.sdk.session.SessionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies the standalone `:sample` host (zero `:ui`, zero Compose, built against the
 * published `app.amphora:amphora-sdk` Maven AAR) on a physical device:
 * 1. Launches [SampleActivity] and probes the device via `:sdk`'s public API.
 * 2. Installs the pinned runtime from the official release.
 * 3. Starts Wine Notepad with `LaunchPresentation(hostActivity = activity)`, waits for
 *    `:wine` to reach [SessionPhase.Running], ends cleanly, and confirms the host activity
 *    is still alive underneath.
 */
@RunWith(AndroidJUnit4::class)
class SampleHostTest {
    @Test
    fun embeddableSampleInstallsAndRunsSession() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sdk = AmphoraSdk.get(context)

        val deviceInfo = runBlocking { sdk.device() }
        Log.i(TAG, "Device: ${Build.MODEL} (${Build.DEVICE}), gpu=${deviceInfo.gpu}, recipe=${sdk.recipe.id}")

        ActivityScenario.launch(SampleActivity::class.java).use { scenario ->
            // 1. Install pinned runtime via public SDK API.
            val installErr =
                runBlocking {
                    sdk.runtime.refresh()
                    val initial = sdk.runtime.state.first { it !is RuntimeState.Checking }
                    if (initial !is RuntimeState.Ready) {
                        sdk.runtime.install()
                        val end =
                            withTimeout(300_000L) {
                                sdk.runtime.state.first { it is RuntimeState.Ready || it is RuntimeState.Failed }
                            }
                        if (end is RuntimeState.Failed) return@runBlocking end.error
                    }
                    null
                }
            assertTrue("Runtime install failed: $installErr", installErr == null)

            // 2. Launch Notepad from the sample host activity.
            var host: SampleActivity? = null
            scenario.onActivity { host = it }
            val activity = requireNotNull(host) { "SampleActivity not available" }

            val result =
                runBlocking {
                    sdk.sessions.end()
                    sdk.sessions.launch(
                        LaunchTarget.Tool(BuiltinTool.Notepad),
                        LaunchPresentation(hostActivity = activity),
                    )
                }
            assertTrue("Expected LaunchResult.Started, got $result", result is LaunchResult.Started)
            val sessionId = (result as LaunchResult.Started).sessionId

            // 3. Wait for Wine desktop to report Running, then end cleanly.
            val reachedRunning =
                runBlocking {
                    withTimeout(60_000L) {
                        sdk.sessions.state.first {
                            it is SessionState.Live &&
                                it.session.id == sessionId &&
                                it.session.phase == SessionPhase.Running
                        }
                    }
                    delay(1_000L)
                    sdk.sessions.end()
                    true
                }
            assertTrue("Session did not reach Running", reachedRunning)

            val idle =
                runBlocking {
                    withTimeout(20_000L) {
                        sdk.sessions.state.first { it is SessionState.Idle } as SessionState.Idle
                    }
                }
            assertNotNull("Expected EndedSession record after exit", idle.last)
            assertTrue("SampleActivity should still be alive after session exit", !activity.isDestroyed)
            Log.i(TAG, "Sample host E2E passed: session=$sessionId, last=${idle.last}")
        }
    }

    companion object {
        private const val TAG = "SampleHostTest"
    }
}
