package build.amphora

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import build.amphora.plugin.InstallState
import build.amphora.plugin.PluginInfo
import build.amphora.plugin.host.PluginHost
import build.amphora.plugin.host.PreparedPluginLaunch
import build.amphora.plugin.host.TrustStatus
import build.amphora.sdk.AmphoraSdk
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.session.LaunchResult
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionPhase
import build.amphora.sdk.session.SessionState
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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
 * Protocol v1.1 (`LAUNCH_PREPARE`) end-to-end verification on a real device for both Steam
 * companion plugin routes:
 *
 * 1. `org.vapor.steam` (`amphora-plugin-vapor`): account-free anonymous install via
 *    `PluginHost.install` + `ColdClientLoader` provisioning (`:depotcore-launch-offline`) + Wine launch.
 * 2. `io.github.depotcore.amphora` (`depotcore`): account-backed Steam plugin (`ONLINE_DOCKHOST` or
 *    `OFFLINE_COLDCLIENT`) `prepareLaunch` + Wine launch + session cleanup.
 *
 * Both tests are skipped automatically when the corresponding companion APK is not installed.
 * Optional instrumentation args:
 * - `-e vaporAppId=<appId>` (default `588430`)
 * - `-e depotcoreAppId=<appId>` (default `588430`)
 * - `-e reuseExisting=true|false`
 * - `-e keepInstalled=true|false` (default `false` for freshly installed games)
 * - `-e holdSeconds=<N>` (default `30`, how long to observe `SessionPhase.Running` before ending;
 *   gives heavy/DLC titles time to finish loading and present 3D frames before ending)
 * - `-e installTimeoutSec=<N>` (default `2700`, anonymous Steam CDN installs of 1–2 GB titles)
 * - `-e sessionTimeoutSec=<N>` (default `300`, Wine boot to `Running` / idle settle)
 * - `-e requireRenderedFrames=true|false` (default `true`, requires `pacing frames>0` so static Win32 error dialogs fail)
 */
@RunWith(AndroidJUnit4::class)
class SteamPluginLaunchEndToEndTest {
    private lateinit var context: Context
    private lateinit var sdk: AmphoraSdk
    private lateinit var host: PluginHost
    private lateinit var device: UiDevice

    private var newlyInstalledGameId: String? = null
    private var newlyEnabledPackage: String? = null

    @Before
    fun setUp() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        context = instrumentation.targetContext
        device = UiDevice.getInstance(instrumentation)
        sdk = AmphoraSdk.get(context)
        host = PluginHost.get(context, sdk)
        bringHostToFront()
    }

    @After
    fun tearDown() {
        if (!::host.isInitialized) return
        val keepInstalled = argBool("keepInstalled", default = false)
        runBlocking {
            if (!keepInstalled) {
                newlyInstalledGameId?.takeIf { it in host.managedGames.value }?.let {
                    host.uninstallManagedGame(it)
                }
            }
            newlyEnabledPackage?.let { host.disable(it) }
        }
        device.pressHome()
    }

    @Test
    fun vaporAnonymousInstallAndColdClientLaunch() = runBlocking {
        assumeTrue("$VAPOR_PACKAGE is not installed", packageInstalled(VAPOR_PACKAGE))
        val appId = argString("vaporAppId", DEFAULT_APP_ID)
        val reuseExisting = argBool("reuseExisting", default = false)
        verifyPluginInstallPrepareAndLaunch(
            packageName = VAPOR_PACKAGE,
            expectedPluginId = VAPOR_PLUGIN_ID,
            sourceGameId = appId,
            reuseExisting = reuseExisting,
            expectColdClient = true,
        )
    }

    @Test
    fun depotcoreAccountPrepareAndLaunch() = runBlocking {
        assumeTrue("$DEPOTCORE_PACKAGE is not installed", packageInstalled(DEPOTCORE_PACKAGE))
        val appId = argString("depotcoreAppId", DEFAULT_APP_ID)
        val reuseExisting = argBool("reuseExisting", default = true)
        verifyPluginInstallPrepareAndLaunch(
            packageName = DEPOTCORE_PACKAGE,
            expectedPluginId = DEPOTCORE_PLUGIN_ID,
            sourceGameId = appId,
            reuseExisting = reuseExisting,
            expectColdClient = false,
        )
    }

    private suspend fun verifyPluginInstallPrepareAndLaunch(
        packageName: String,
        expectedPluginId: String,
        sourceGameId: String,
        reuseExisting: Boolean,
        expectColdClient: Boolean,
    ) {
        host.refresh()
        val discovered = host.plugins.value.firstOrNull { it.packageName == packageName }
        assertNotNull("refresh() did not discover $packageName", discovered)
        discovered!!
        assertEquals(expectedPluginId, discovered.pluginId)

        // 1. Enable (pin cert) if not already enabled; remember so tearDown only disables what we enabled.
        val wasEnabled = discovered.trust == TrustStatus.Enabled
        if (!wasEnabled) {
            host.enable(packageName, discovered.certSha256.first())
            newlyEnabledPackage = packageName
        }
        assertEquals(TrustStatus.Enabled, host.plugins.value.first { it.packageName == packageName }.trust)

        // 2. Connect & verify Protocol v1.1 LAUNCH_PREPARE capability.
        val session = host.connect(expectedPluginId)
        assertNotNull("connect($expectedPluginId) refused", session)
        session!!
        val hs = session.state.value
        assumeTrue(
            "$packageName is not STATE_READY (state=${hs.info.state}); sign in / approve host first",
            hs.info.state == PluginInfo.STATE_READY,
        )
        assertTrue(
            "$packageName must declare Capability.LAUNCH_PREPARE",
            session.supportsLaunchPrepare,
        )

        // 3. Ensure the target game is installed through PluginHost (reusing existing managed game if requested).
        val existingEntry =
            host.managedGames.value.entries.firstOrNull { (_, rec) ->
                rec.pluginId == expectedPluginId && rec.sourceGameId == sourceGameId
            }
        val gameId =
            if (reuseExisting && existingEntry != null && sdk.library.find(existingEntry.key) != null) {
                Log.i(TAG, "[$expectedPluginId] reusing managed game ${existingEntry.key} (appId=$sourceGameId)")
                existingEntry.key
            } else {
                if (existingEntry != null) {
                    assertNull(host.uninstallManagedGame(existingEntry.key))
                }
                val detail = session.getGame(sourceGameId)
                assertNotNull("[$expectedPluginId] getGame($sourceGameId) returned null", detail)
                val variant = detail!!.variants.firstOrNull { it.isDefault } ?: detail.variants.firstOrNull()
                assertNotNull("[$expectedPluginId] no installable variants for $sourceGameId", variant)

                val t0 = System.currentTimeMillis()
                val started = host.install(expectedPluginId, sourceGameId, variant!!.id)
                var lastLoggedPct = -1
                val done =
                    withTimeout(installTimeoutMs()) {
                        host.installs
                            .map { list -> list.firstOrNull { it.installId == started.installId } }
                            .filterNotNull()
                            .first { item ->
                                if (item.bytesTotal > 0L) {
                                    val pct = ((item.bytesDone * 100L) / item.bytesTotal).toInt()
                                    if (pct >= lastLoggedPct + 10) {
                                        lastLoggedPct = pct
                                        Log.i(
                                            TAG,
                                            "[$expectedPluginId] install $sourceGameId: $pct% " +
                                                "(${item.bytesDone}/${item.bytesTotal} B, status=${item.status})",
                                        )
                                    }
                                }
                                item.isTerminal
                            }
                    }
                val elapsedSec = (System.currentTimeMillis() - t0) / 1000.0
                assertEquals(
                    "[$expectedPluginId] install failed: ${done.error?.code} ${done.error?.userMessage} " +
                        "(${done.error?.debugMessage})",
                    InstallState.STATUS_DONE,
                    done.status,
                )
                Log.i(
                    TAG,
                    "[$expectedPluginId] installed $sourceGameId in ${"%.1f".format(elapsedSec)}s " +
                        "-> gameId=${done.gameId} dir=${done.gameDir}",
                )
                val newId = done.gameId!!
                newlyInstalledGameId = newId
                newId
            }

        val game = sdk.library.find(gameId)
        assertNotNull("SDK library missing installed game $gameId", game)
        game!!
        assertTrue("Primary exe missing on disk: ${game.exePath}", File(game.exePath).isFile)

        // 4. Invoke Protocol v1.1 prepareLaunch and verify runtime provisioning + LaunchExtras.
        val prepared = host.prepareLaunch(game)
        assertNotNull("[$expectedPluginId] prepareLaunch returned null (unexpected fallback)", prepared)
        prepared!!
        try {
            verifyPreparedLaunch(expectedPluginId, sourceGameId, prepared, expectColdClient)

            // 5. Ensure pinned CI runtime is installed, then launch in Wine using prepared.extras.
            sdk.runtime.refresh()
            val initialRuntime =
                withTimeout(RUNTIME_CHECK_MS) { sdk.runtime.state.first { it !is RuntimeState.Checking } }
            val runtime =
                if (initialRuntime is RuntimeState.Ready) {
                    initialRuntime
                } else {
                    Log.i(TAG, "[$expectedPluginId] installing Amphora runtime ${sdk.recipe.runtime.name}...")
                    sdk.runtime.install()
                    withTimeout(RUNTIME_INSTALL_TIMEOUT_MS) {
                        sdk.runtime.state.first { it is RuntimeState.Ready || it is RuntimeState.Failed }
                    }
                }
            assertTrue("Amphora runtime is not ready: $runtime", runtime is RuntimeState.Ready)

            sdk.sessions.end()
            withTimeout(sessionTimeoutMs()) { sdk.sessions.state.first { it is SessionState.Idle } }

            // Re-wake & unlock right before launching SessionActivity (downloads can exceed screen timeout).
            device.wakeUp()
            device.executeShellCommand("wm dismiss-keyguard")

            val launched = sdk.sessions.launch(LaunchTarget.Play(game), extras = prepared.extras)
            assertTrue("[$expectedPluginId] sdk.sessions.launch failed: $launched", launched is LaunchResult.Started)
            val sessionId = (launched as LaunchResult.Started).sessionId
            Log.i(
                TAG,
                "[$expectedPluginId] launched Wine session=$sessionId exe=${prepared.extras.executableOverride}",
            )

            val settled =
                withTimeout(sessionTimeoutMs()) {
                    sdk.sessions.state.first { state ->
                        (
                            state is SessionState.Live && state.session.id == sessionId &&
                                state.session.phase == SessionPhase.Running
                            ) ||
                            (state is SessionState.Idle && state.last?.id == sessionId)
                    }
                }
            if (settled is SessionState.Live) {
                val requireFrames = argBool("requireRenderedFrames", default = true)
                val liveLogFile = sdk.logs.file(sessionId)
                var exitedEarly = false
                if (requireFrames) {
                    val firstFrameDeadline = android.os.SystemClock.elapsedRealtime() + 60_000L
                    while (android.os.SystemClock.elapsedRealtime() < firstFrameDeadline) {
                        val st = sdk.sessions.state.value
                        if (st is SessionState.Idle && st.last?.id == sessionId) {
                            exitedEarly = true
                            break
                        }
                        if (liveLogFile.isFile && liveLogFile.readText().contains("windowToFirst3d=")) break
                        kotlinx.coroutines.delay(250L)
                    }
                }
                if (!exitedEarly) {
                    val holdMs = argInt("holdSeconds", DEFAULT_HOLD_SECONDS).coerceIn(2, 180) * 1000L
                    val earlyExit =
                        withTimeoutOrNull(holdMs) {
                            sdk.sessions.state.first { state ->
                                state is SessionState.Idle && state.last?.id == sessionId
                            }
                        }
                    if (earlyExit == null) {
                        val shotDir = context.getExternalFilesDir("e2e-shots")?.apply { mkdirs() }
                        if (shotDir != null) {
                            val shot = File(shotDir, "$expectedPluginId-$sourceGameId.png")
                            device.takeScreenshot(shot)
                            Log.i(
                                TAG,
                                "[$expectedPluginId] saved screenshot: ${shot.absolutePath} (${shot.length()} B)",
                            )
                        }
                        sdk.sessions.end()
                    }
                }
            }
            val ended =
                withTimeout(sessionTimeoutMs()) {
                    sdk.sessions.state
                        .map { state -> (state as? SessionState.Idle)?.last?.takeIf { it.id == sessionId } }
                        .filterNotNull()
                        .first()
                }
            val logLines = ended.logFile.takeIf { it.isFile }?.readLines().orEmpty()
            val logTail = logLines.takeLast(30).joinToString("\n")
            val renderedFrames = parseRenderedFrames(logLines)
            Log.i(
                TAG,
                "[$expectedPluginId] session=$sessionId ended: reachedDesktop=${ended.reachedDesktop} " +
                    "problem=${ended.problem} renderedFrames=$renderedFrames log=${ended.logFile}\n$logTail",
            )
            assertTrue("[$expectedPluginId] session never reached desktop; log:\n$logTail", ended.reachedDesktop)
            assertNull("[$expectedPluginId] session ended with ${ended.problem}; log:\n$logTail", ended.problem)
            if (argBool("requireRenderedFrames", default = true)) {
                assertTrue(
                    "[$expectedPluginId] session rendered 0 3D frames (possible Win32/SteamStub error dialog); " +
                        "log:\n$logTail",
                    renderedFrames > 0,
                )
            }
        } finally {
            try {
                host.cleanupLaunch(prepared)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "[$expectedPluginId] cleanupLaunch error", e)
            }
        }

        // 6. Verify ephemeral session dir (and any one-shot auth.bin) was wiped by cleanupLaunch.
        val sessionDir = File(context.cacheDir, "plugin-host/sessions/${prepared.sessionId}")
        assertFalse("Session directory was not cleaned up: $sessionDir", sessionDir.exists())
    }

    private fun verifyPreparedLaunch(
        pluginId: String,
        sourceGameId: String,
        prepared: PreparedPluginLaunch,
        expectColdClient: Boolean,
    ) {
        val extras = prepared.extras
        val exe = extras.executableOverride
        assertNotNull("[$pluginId] executableOverride should be set by prepareLaunch", exe)
        exe!!
        assertTrue("[$pluginId] executableOverride does not exist on disk: $exe", exe.isFile)
        assertEquals(sourceGameId, extras.env["SteamAppId"])

        val exeName = exe.name.lowercase()
        Log.i(
            TAG,
            "[$pluginId] prepared launch: exe=$exe workDir=${extras.workingDirOverride} " +
                "envKeys=${extras.env.keys} regCount=${extras.registryEntries.size}",
        )
        if (expectColdClient || exeName.startsWith("steamclient_loader_")) {
            // The loader must match the game's bitness: 32-bit titles use the x86 loader.
            assertTrue(
                "unexpected ColdClient loader: $exeName",
                exeName == "steamclient_loader_x64.exe" || exeName == "steamclient_loader_x86.exe",
            )
            val coldDir = exe.parentFile!!
            assertTrue("ColdClientLoader.ini missing", File(coldDir, "ColdClientLoader.ini").isFile)
            val requiredClientDll = if (exeName ==
                "steamclient_loader_x86.exe"
            ) {
                "steamclient.dll"
            } else {
                "steamclient64.dll"
            }
            assertTrue("$requiredClientDll missing", File(coldDir, requiredClientDll).isFile)
            val appIni = File(coldDir, "steam_settings/configs.app.ini")
            assertTrue("configs.app.ini missing", appIni.isFile)
            assertTrue("unlock_all=0 must be enforced", appIni.readText().contains("unlock_all=0"))
            val loaderIni = File(coldDir, "ColdClientLoader.ini").readText()
            assertTrue("AppId missing in ColdClientLoader.ini", loaderIni.contains("AppId=$sourceGameId"))
            val hasExtraStubDll =
                File(coldDir, "extra_dlls/steamclient_extra_x64.dll").isFile ||
                    File(coldDir, "extra_dlls/steamclient_extra_x86.dll").isFile
            if (hasExtraStubDll) {
                assertTrue(
                    "DllsToInjectFolder=extra_dlls should be enabled when extra_dlls is provisioned",
                    loaderIni.lineSequence().any { it.trim() == "DllsToInjectFolder=extra_dlls" },
                )
            }
        } else {
            assertEquals("dockhost-x86_64.exe", exeName)
            assertTrue(
                "dockhost launch should provide Valve Steam registry entries",
                extras.registryEntries.isNotEmpty(),
            )
            assertTrue(
                "MADEIRA_DOCK_AUTH_FILE must be marked redacted",
                "MADEIRA_DOCK_AUTH_FILE" in extras.redactedEnvKeys,
            )
            val valveDir = exe.parentFile!!
            assertTrue("steamclient64.dll missing in valve-steam", File(valveDir, "steamclient64.dll").isFile)
        }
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

    private fun parseRenderedFrames(logLines: List<String>): Int = logLines.sumOf { line ->
        PACING_FRAMES_REGEX.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    }

    private fun packageInstalled(pkg: String): Boolean = try {
        context.packageManager.getApplicationInfo(pkg, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun argString(key: String, default: String): String =
        InstrumentationRegistry.getArguments().getString(key)?.takeIf { it.isNotBlank() } ?: default

    private fun argBool(key: String, default: Boolean): Boolean =
        InstrumentationRegistry.getArguments().getString(key)?.lowercase()?.let {
            when (it) {
                "true", "1", "yes" -> true
                "false", "0", "no" -> false
                else -> null
            }
        } ?: default

    private fun argInt(key: String, default: Int): Int =
        InstrumentationRegistry.getArguments().getString(key)?.toIntOrNull() ?: default

    private fun installTimeoutMs(): Long =
        argInt("installTimeoutSec", (INSTALL_TIMEOUT_MS / 1000).toInt()).coerceIn(60, 3_600) * 1000L

    private fun sessionTimeoutMs(): Long =
        argInt("sessionTimeoutSec", (SESSION_TIMEOUT_MS / 1000).toInt()).coerceIn(30, 600) * 1000L

    private companion object {
        const val TAG = "SteamPluginE2E"
        const val VAPOR_PACKAGE = "org.vapor.steam"
        const val VAPOR_PLUGIN_ID = "org.vapor.steam"
        const val DEPOTCORE_PACKAGE = "io.github.depotcore.amphora"
        const val DEPOTCORE_PLUGIN_ID = "io.github.depotcore.steam"
        const val DEFAULT_APP_ID = "588430"
        const val INSTALL_TIMEOUT_MS = 2_700_000L
        const val RUNTIME_CHECK_MS = 30_000L
        const val RUNTIME_INSTALL_TIMEOUT_MS = 300_000L
        const val FOREGROUND_TIMEOUT_MS = 15_000L
        const val SESSION_TIMEOUT_MS = 300_000L
        const val DEFAULT_HOLD_SECONDS = 30
        val PACING_FRAMES_REGEX = Regex("""amphora:\s+pacing\s+frames=(\d+)""")
    }
}
