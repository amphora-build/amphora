package build.amphora

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import build.amphora.plugin.ArtworkKind
import build.amphora.plugin.InstallState
import build.amphora.plugin.PluginInfo
import build.amphora.plugin.host.PluginHost
import build.amphora.plugin.host.TrustStatus
import build.amphora.sdk.AmphoraSdk
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.session.LaunchResult
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionPhase
import build.amphora.sdk.session.SessionState
import java.io.File
import java.net.URL
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M6-Plugin P1 end-to-end verification against the standalone `amphora-plugin-itch` Companion APK
 * (`build.amphora.plugin.itch`), skipped unless that APK is installed and configured on the device.
 *
 * Proves: certificate pinning -> handshake (`STATE_READY` + `accountName`) -> catalog & artwork
 * pipe -> mid-download plugin process kill (`am crash`) -> automatic `attachInstall` + HTTP Range
 * resumption -> Wine launch of the installed Windows `.exe` -> `uninstallManagedGame` + `FORGET`.
 */
@RunWith(AndroidJUnit4::class)
class ItchPluginEndToEndTest {
    private lateinit var context: Context
    private lateinit var sdk: AmphoraSdk
    private lateinit var host: PluginHost
    private lateinit var device: UiDevice
    private var installedGameId: String? = null

    @Before
    fun setUp() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        context = instrumentation.targetContext
        device = UiDevice.getInstance(instrumentation)
        assumeTrue("$ITCH_PACKAGE is not installed", packageInstalled(ITCH_PACKAGE))
        sdk = AmphoraSdk.get(context)
        host = PluginHost.get(context, sdk)
        bringHostToFront()
    }

    private fun bringHostToFront() {
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        val out =
            device.executeShellCommand(
                "am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " +
                    "-f 0x10008000 -n ${context.packageName}/${MainActivity::class.java.name}",
            )
        check(device.wait(Until.hasObject(By.pkg(context.packageName).depth(0)), FOREGROUND_TIMEOUT_MS)) {
            "MainActivity did not reach the foreground: $out"
        }
    }

    @After
    fun tearDown() {
        if (!::host.isInitialized) return
        runBlocking {
            installedGameId?.takeIf { it in host.managedGames.value }?.let { host.uninstallManagedGame(it) }
            host.disable(ITCH_PACKAGE)
        }
        device.pressHome()
    }

    @Test
    fun itchPluginResumesAcrossProcessKillAndLaunchesInWine() = runBlocking {
        host.refresh()
        val discovered = host.plugins.value.firstOrNull { it.packageName == ITCH_PACKAGE }
        assertNotNull("refresh() did not discover $ITCH_PACKAGE", discovered)
        discovered!!
        assertEquals(ITCH_PLUGIN_ID, discovered.pluginId)
        val cert = discovered.certSha256.first()
        host.managedGames.value.filterValues { it.pluginId == ITCH_PLUGIN_ID }.keys
            .forEach { assertNull(host.uninstallManagedGame(it)) }

        // 1. Pin cert and connect.
        host.enable(ITCH_PACKAGE, cert)
        assertEquals(TrustStatus.Enabled, host.plugins.value.first { it.packageName == ITCH_PACKAGE }.trust)
        val session = host.connect(ITCH_PLUGIN_ID)
        assertNotNull("connect($ITCH_PLUGIN_ID) refused", session)
        session!!
        val hs = session.state.value
        assumeTrue("Configure $ITCH_PACKAGE before running P1 E2E", hs.info.state == PluginInfo.STATE_READY)
        assertFalse("accountName should be populated", hs.info.accountName.isNullOrBlank())
        assertNotNull("C5: setupIntent should remain available in READY", hs.info.setupIntent)
        assertEquals(discovered.uid, hs.info.setupIntent!!.creatorUid)

        // 2. Catalog & piped artwork.
        val page = session.listGames(null, 50)
        val games = page.games.orEmpty()
        assertTrue("Expected games in catalog: $games", games.any { it.sourceGameId == SLOW_GAME_ID })
        val cover = session.openArtwork(SLOW_GAME_ID, ArtworkKind.COVER)
        assertNotNull("cover pipe missing", cover)
        val bmp = ParcelFileDescriptor.AutoCloseInputStream(cover).use { BitmapFactory.decodeStream(it) }
        assertNotNull("cover did not decode", bmp)

        // 3. Start slow download, kill the plugin process mid-transfer, verify automatic Range resume.
        val detail = session.getGame(SLOW_GAME_ID)
        assertNotNull(detail)
        val variant = detail!!.variants.first { it.isDefault }
        val started = host.install(ITCH_PLUGIN_ID, SLOW_GAME_ID, variant.id)

        withTimeout(INSTALL_TIMEOUT_MS) {
            host.installs
                .map { list -> list.firstOrNull { it.installId == started.installId } }
                .filterNotNull()
                .first { it.bytesDone >= KILL_AFTER_BYTES }
        }
        val pidBefore = device.executeShellCommand("pidof $ITCH_PACKAGE").trim()
        Log.i(TAG, "killing $ITCH_PACKAGE (pid=$pidBefore) mid-download")
        val crashOut = device.executeShellCommand("am crash $ITCH_PACKAGE")
        Log.i(TAG, "am crash output: $crashOut")

        val done = withTimeout(INSTALL_TIMEOUT_MS) {
            host.installs
                .map { list -> list.firstOrNull { it.installId == started.installId } }
                .filterNotNull()
                .first { it.isTerminal }
        }
        assertEquals("install ended with ${done.error?.userMessage}", InstallState.STATUS_DONE, done.status)
        val pidAfter = device.executeShellCommand("pidof $ITCH_PACKAGE").trim()
        Log.i(TAG, "resumed install finished on pid=$pidAfter (was $pidBefore)")
        assertTrue(
            "expected a fresh plugin process after crash (before=$pidBefore, after=$pidAfter)",
            pidBefore != pidAfter,
        )

        // Check loopback mock server recorded an HTTP Range resume when reachable.
        val stats = runCatching { URL("http://127.0.0.1:18080/_stats").readText() }.getOrNull()
        Log.i(TAG, "mock server stats: $stats")
        if (stats != null) {
            assertFalse("expected HTTP Range resume in $stats", stats.contains("\"slow\": 0"))
        }

        // 4. Verify installed game in SDK library and run it in Wine.
        val gameId = done.gameId!!
        installedGameId = gameId
        val game = sdk.library.find(gameId)!!
        assertTrue("exe missing: ${game.exePath}", File(game.exePath).isFile)
        assertFalse("helper exe should not be primary: ${game.exePath}", game.exePath.contains("CrashHandler"))

        sdk.runtime.refresh()
        val runtime = withTimeout(RUNTIME_CHECK_MS) { sdk.runtime.state.first { it !is RuntimeState.Checking } }
        assumeTrue("Runtime must be Ready to verify Wine launch (was $runtime)", runtime is RuntimeState.Ready)
        sdk.sessions.end()
        sdk.sessions.state.first { it is SessionState.Idle }
        val launched = sdk.sessions.launch(LaunchTarget.Play(game))
        assertTrue("launch: $launched", launched is LaunchResult.Started)
        val sessionId = (launched as LaunchResult.Started).sessionId
        val settled =
            withTimeout(SESSION_TIMEOUT_MS) {
                sdk.sessions.state.first { state ->
                    (
                        state is SessionState.Live && state.session.id == sessionId &&
                            state.session.phase == SessionPhase.Running
                        ) ||
                        (state is SessionState.Idle && state.last?.id == sessionId)
                }
            }
        if (settled is SessionState.Live) sdk.sessions.end()
        val ended =
            withTimeout(SESSION_TIMEOUT_MS) {
                sdk.sessions.state
                    .map { state -> (state as? SessionState.Idle)?.last?.takeIf { it.id == sessionId } }
                    .filterNotNull()
                    .first()
            }
        Log.i(TAG, "Wine session $sessionId ended: desktop=${ended.reachedDesktop} problem=${ended.problem}")
        assertTrue("session never reached desktop; log ${ended.logFile}", ended.reachedDesktop)
        assertNull("session ended with ${ended.problem}; log ${ended.logFile}", ended.problem)

        // 5. Uninstall & FORGET.
        val gameDir = done.gameDir
        assertNull(host.uninstallManagedGame(gameId))
        assertFalse("$gameDir still exists", gameDir.exists())
        assertNull(sdk.library.find(gameId))
        installedGameId = null
    }

    private fun packageInstalled(pkg: String): Boolean = try {
        context.packageManager.getApplicationInfo(pkg, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private companion object {
        const val TAG = "ItchPluginE2E"
        const val ITCH_PACKAGE = "build.amphora.plugin.itch"
        const val ITCH_PLUGIN_ID = "io.itch"
        const val SLOW_GAME_ID = "1002"
        const val KILL_AFTER_BYTES = 64L * 1024L
        const val INSTALL_TIMEOUT_MS = 120_000L
        const val RUNTIME_CHECK_MS = 30_000L
        const val FOREGROUND_TIMEOUT_MS = 15_000L
        const val SESSION_TIMEOUT_MS = 180_000L
    }
}
