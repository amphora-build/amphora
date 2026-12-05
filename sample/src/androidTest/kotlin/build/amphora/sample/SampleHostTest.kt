package build.amphora.sample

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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device end-to-end check that `:sample` embeds the SDK with zero `:ui` and zero
 * Compose; CI builds it against the published `build.amphora:amphora-sdk` AAR.
 *
 * The test drives [SampleActivity] through its own Views and never names an `:sdk`
 * type: in the R8-minified release variant (`-Pamphora.sample.testRelease=true`) the
 * SDK's classes are renamed inside the app APK and `proguard-androidTest.pro` keeps
 * none of them. The one SDK string it needs, the Running phase label, is looked up
 * by resource name.
 *
 * 1. Wait for the device probe to fill the device row.
 * 2. If the runtime is missing, install it with the Install button.
 * 3. Open Notepad. The SDK's `SessionActivity` (`:wine` process) joins this task and
 *    covers the host.
 * 4. Wait for `files/amphora/sessions/current.json` to report phase `Running`. The host
 *    stays covered until then: Wine announces its desktop (`desktop_changed`) through
 *    `SessionActivity`'s `SurfaceView`, and hoisting the host earlier would pause that
 *    surface before the desktop exists.
 * 5. Reorder the host to the front (Back in a session opens the SDK's menu instead of
 *    leaving) and wait for its session row to show Running, then dwell briefly.
 * 6. End the session with the End button and wait for the row to go idle with the
 *    finished session recorded.
 *
 * Every wait polls for an observable state; the only fixed delay is the dwell in step 5.
 */
@RunWith(AndroidJUnit4::class)
class SampleHostTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var scenario: ActivityScenario<SampleActivity>

    @Test
    fun hostInstallsRuntimeRunsAndEndsSession() {
        val probing = context.getString(R.string.sample_device_probing)
        val runningId =
            context.resources.getIdentifier("amphora_session_phase_running", "string", context.packageName)
        check(runningId != 0) { "SDK string amphora_session_phase_running is missing from the app" }
        // R.string.sample_session_live: "%1$s: %2$s (pid %3$d)".
        val liveMarker = ": ${context.getString(runningId)} (pid "
        // R.string.sample_session_idle_last: "idle; %1$s ran %2$ds", i.e. idle after a session.
        val idlePrefix =
            context.getString(
                R.string.sample_session,
                context.getString(R.string.sample_session_idle_last).substringBefore("%1"),
            )
        val record = File(context.filesDir, "amphora/sessions/current.json")

        ActivityScenario.launch(SampleActivity::class.java).use {
            scenario = it

            waitForHost("device probe", PROBE_MS) {
                text(R.id.sample_device_text).let { device -> device.isNotEmpty() && device != probing }
            }
            Log.i(TAG, "device: ${read { text(R.id.sample_device_text) }}")

            waitForHost("runtime state", SETTLE_MS) { enabled(R.id.sample_install) || enabled(R.id.sample_notepad) }
            if (read { enabled(R.id.sample_install) }) {
                Log.i(TAG, "runtime missing; installing")
                click(R.id.sample_install)
                waitForHost("runtime install to start", SETTLE_MS) { !enabled(R.id.sample_install) }
                waitForHost("runtime install to finish", INSTALL_MS) {
                    enabled(R.id.sample_notepad) || enabled(R.id.sample_install)
                }
            }
            assertTrue("runtime is not ready: ${dump()}", read { enabled(R.id.sample_notepad) })

            click(R.id.sample_notepad)
            waitFor("session window to cover the host", COVER_MS) { scenario.state == Lifecycle.State.CREATED }
            waitFor("current.json to report Running", RUNNING_MS) {
                RUNNING_PHASE.containsMatchIn(runCatching { record.readText() }.getOrDefault(""))
            }

            read {
                startActivity(
                    Intent(this, SampleActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                )
            }
            waitFor("host to return to the front", RESUME_MS) { scenario.state == Lifecycle.State.RESUMED }
            waitForHost("session row to show Running", RUNNING_MS) {
                text(R.id.sample_session_text).let { row -> liveMarker in row || row.startsWith(idlePrefix) }
            }
            val live = read { text(R.id.sample_session_text) }
            assertTrue("session ended before the host saw it Running: ${dump()}", liveMarker in live)
            Log.i(TAG, "live: $live")
            Thread.sleep(LIVE_DWELL_MS)

            click(R.id.sample_end)
            waitForHost("session to end", IDLE_MS) { text(R.id.sample_session_text).startsWith(idlePrefix) }
            Log.i(TAG, "ended: ${read { text(R.id.sample_session_text) }}")
            assertNotEquals("host died with the session", Lifecycle.State.DESTROYED, scenario.state)
        }
    }

    private fun SampleActivity.text(viewId: Int): String = findViewById<TextView>(viewId).text.toString()

    private fun SampleActivity.enabled(viewId: Int): Boolean = findViewById<View>(viewId).isEnabled

    /** Runs [block] on the main thread against the live host and returns its result. */
    private fun <T> read(block: SampleActivity.() -> T): T {
        val result = ArrayList<T>(1)
        scenario.onActivity { result += it.block() }
        return result.single()
    }

    private fun click(viewId: Int) {
        val clicked = read { findViewById<View>(viewId).let { it.isEnabled && it.performClick() } }
        if (!clicked) fail("${context.resources.getResourceEntryName(viewId)} is not clickable: ${dump()}")
    }

    private fun waitForHost(what: String, timeoutMs: Long, condition: SampleActivity.() -> Boolean) =
        waitFor(what, timeoutMs) { read(condition) }

    private fun waitFor(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                fail("timed out after ${timeoutMs}ms waiting for $what: ${dump()}")
            }
            Thread.sleep(POLL_MS)
        }
    }

    /** The host's lifecycle state plus every row and button the test reads, for failure messages. */
    private fun dump(): String {
        val state = scenario.state
        val views =
            runCatching {
                read {
                    "device='${text(R.id.sample_device_text)}' runtime='${text(R.id.sample_runtime_text)}'" +
                        " session='${text(R.id.sample_session_text)}' result='${text(R.id.sample_result_text)}'" +
                        " install=${enabled(R.id.sample_install)} notepad=${enabled(R.id.sample_notepad)}" +
                        " end=${enabled(R.id.sample_end)}"
                }
            }.getOrElse { "views unavailable ($it)" }
        return "host=$state $views"
    }

    private companion object {
        const val TAG = "SampleHostTest"
        val RUNNING_PHASE = Regex("\"phase\"\\s*:\\s*\"Running\"")

        const val POLL_MS = 200L
        const val PROBE_MS = 30_000L
        const val SETTLE_MS = 30_000L
        const val INSTALL_MS = 300_000L
        const val COVER_MS = 60_000L
        const val RUNNING_MS = 60_000L
        const val RESUME_MS = 30_000L
        const val LIVE_DWELL_MS = 1_500L
        const val IDLE_MS = 20_000L
    }
}
