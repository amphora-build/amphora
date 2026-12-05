package app.amphora.sample

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies the standalone `:sample` host (zero `:ui`, zero Compose, built against the
 * published `app.amphora:amphora-sdk` Maven AAR) on a physical device — through
 * [SampleActivity]'s own Views only. A release build is R8-minified, so the test
 * never calls into `:sdk` classes directly (they are renamed in the app DEX and
 * `proguard-androidTest.pro` deliberately keeps none of them).
 *
 * Flow: wait for the device probe → install the pinned runtime if missing
 * (sideloaded archive or network download, whichever `runtime.install()` picks)
 * → open Wine Notepad → the SDK's `SessionActivity` takes the screen in the same
 * task → bring the host back over it → end the session with the host's own
 * button → the host returns to idle.
 */
@RunWith(AndroidJUnit4::class)
class SampleHostTest {
    @Test
    fun embeddableSampleInstallsAndRunsSession() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val probing = context.getString(R.string.sample_device_probing)
        // "Session: idle; %1$s ran %2$ds" — the prefix marks Idle with a recorded session.
        val idlePrefix =
            context.getString(
                R.string.sample_session,
                context.getString(R.string.sample_session_idle_last).substringBefore("%1"),
            )
        // "Running" lives in :sdk resources: look it up by name so the test keeps
        // zero references to library classes renamed by R8.
        val running =
            context.resources
                .getIdentifier("amphora_session_phase_running", "string", context.packageName)
                .takeIf { it != 0 }
                ?.let(context::getString)
                ?: "Running"

        ActivityScenario.launch(SampleActivity::class.java).use { scenario ->
            // 1. The probe row resolves into manufacturer/model/GPU/support.
            await(scenario, PROBE_MS, "device probe to finish") {
                it.textOf(R.id.sample_device_text).let { text -> text.isNotEmpty() && text != probing }
            }
            Log.i(TAG, "device: ${onActivity(scenario) { it.textOf(R.id.sample_device_text) }}")

            // 2. Wait for the runtime state to resolve, then install if needed:
            //    Install enables on Missing/Failed, Notepad once Ready && Idle.
            await(scenario, SETTLE_MS, "runtime state to resolve") {
                it.enabled(R.id.sample_install) || it.enabled(R.id.sample_notepad)
            }
            if (onActivity(scenario) { it.enabled(R.id.sample_install) }) {
                Log.i(TAG, "runtime missing; installing through the host UI")
                click(scenario, R.id.sample_install)
                // Missing → Working disables Install first; then Ready (Notepad
                // enables) or Failed (Install re-enables) settles the install.
                await(scenario, SETTLE_MS, "install to start") {
                    it.enabled(R.id.sample_notepad) || !it.enabled(R.id.sample_install)
                }
                await(scenario, INSTALL_MS, "runtime install to settle") {
                    it.enabled(R.id.sample_notepad) || it.enabled(R.id.sample_install)
                }
            }
            await(scenario, SETTLE_MS, "runtime ready (Notepad enabled)") { it.enabled(R.id.sample_notepad) }

            // 3. Open Notepad: the :wine SessionActivity joins this task and covers the host.
            //    Keep SessionActivity visible until Wine actually creates its desktop and
            //    publishes phase=Running in sessions/current.json (hoisting the host before
            //    desktop_changed would pause SessionActivity's SurfaceView first).
            click(scenario, R.id.sample_notepad)
            awaitState(scenario, Lifecycle.State.CREATED, SESSION_MS, "session window to cover the host")
            val currentSession = File(context.filesDir, "amphora/sessions/current.json")
            awaitFile(RUNNING_MS, "session heartbeat to report Running") {
                currentSession.isFile &&
                    runCatching { currentSession.readText() }.getOrDefault("").contains("\"Running\"")
            }

            // Back inside the session toggles the SDK's session menu — it never
            // leaves — so hoist the host over the session window instead
            // (REORDER_TO_FRONT finishes SessionActivity; the session keeps
            // running headless, exactly like the library's leave-session flow,
            // and resume() could reopen a window for it).
            onActivity(scenario) { activity ->
                activity.startActivity(
                    Intent(activity, SampleActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                )
            }
            awaitState(scenario, Lifecycle.State.RESUMED, RESUME_MS, "host to come back over the session window")

            // 4. Back in the foreground, the session row follows the live session:
            //    "%1$s: %2$s (pid %3$d)" — wait for the Running phase label.
            await(scenario, RUNNING_MS, "session to reach Running") {
                it.textOf(R.id.sample_session_text).let { text ->
                    text.contains(": $running (pid") || text.startsWith(idlePrefix)
                }
            }
            val live = onActivity(scenario) { it.textOf(R.id.sample_session_text) }
            assertTrue("session did not reach Running: $live", live.contains(": $running (pid"))
            Log.i(TAG, "session live: $live")
            Thread.sleep(RUN_DWELL_MS)

            // 5. End it from the host's own button: "idle; %1$s ran %2$ds" once recorded.
            await(scenario, SETTLE_MS, "End enabled") { it.enabled(R.id.sample_end) }
            click(scenario, R.id.sample_end)
            await(scenario, IDLE_MS, "session to end") {
                it.textOf(R.id.sample_session_text).startsWith(idlePrefix)
            }
            Log.i(TAG, "session ended: ${onActivity(scenario) { it.textOf(R.id.sample_session_text) }}")

            assertFalse(
                "SampleActivity should still be alive after session exit",
                onActivity(scenario) { it.isDestroyed },
            )
        }
    }

    private fun SampleActivity.textOf(viewId: Int): String = findViewById<TextView>(viewId).text.toString()

    private fun SampleActivity.enabled(viewId: Int): Boolean = findViewById<View>(viewId).isEnabled

    private fun <T> onActivity(scenario: ActivityScenario<SampleActivity>, action: (SampleActivity) -> T): T {
        var result: T? = null
        scenario.onActivity { result = action(it) }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun click(scenario: ActivityScenario<SampleActivity>, viewId: Int) {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        scenario.onActivity { it.findViewById<View>(viewId).performClick() }
    }

    private fun await(
        scenario: ActivityScenario<SampleActivity>,
        timeoutMs: Long,
        what: String,
        probe: (SampleActivity) -> Boolean,
    ) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (onActivity(scenario, probe)) return
            Thread.sleep(POLL_MS)
        }
        fail("Timed out after ${timeoutMs}ms waiting for $what — ${dump(scenario)}")
    }

    private fun awaitState(
        scenario: ActivityScenario<SampleActivity>,
        state: Lifecycle.State,
        timeoutMs: Long,
        what: String,
    ) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (scenario.state == state) return
            Thread.sleep(POLL_MS)
        }
        fail("Timed out after ${timeoutMs}ms waiting for $what (host still ${scenario.state}) — ${dump(scenario)}")
    }

    private fun awaitFile(timeoutMs: Long, what: String, probe: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (probe()) return
            Thread.sleep(POLL_MS)
        }
        fail("Timed out after ${timeoutMs}ms waiting for $what")
    }

    private fun dump(scenario: ActivityScenario<SampleActivity>): String = try {
        val state = scenario.state
        onActivity(scenario) { activity ->
            "state=$state" +
                " device='${activity.textOf(R.id.sample_device_text)}'" +
                " runtime='${activity.textOf(R.id.sample_runtime_text)}'" +
                " session='${activity.textOf(R.id.sample_session_text)}'" +
                " result='${activity.textOf(R.id.sample_result_text)}'" +
                " install=${activity.enabled(R.id.sample_install)}" +
                " notepad=${activity.enabled(R.id.sample_notepad)}" +
                " end=${activity.enabled(R.id.sample_end)}"
        }
    } catch (e: RuntimeException) {
        "activity unavailable: $e"
    }

    private companion object {
        const val TAG = "SampleHostTest"
        const val POLL_MS = 200L
        const val PROBE_MS = 30_000L
        const val SETTLE_MS = 30_000L
        const val INSTALL_MS = 300_000L
        const val SESSION_MS = 60_000L
        const val RESUME_MS = 30_000L
        const val RUNNING_MS = 60_000L
        const val RUN_DWELL_MS = 1_500L
        const val IDLE_MS = 20_000L
    }
}
