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
import build.amphora.plugin.host.ActiveInstall
import build.amphora.plugin.host.PluginHost
import build.amphora.plugin.host.TrustStatus
import build.amphora.sdk.AmphoraSdk
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.session.LaunchResult
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionPhase
import build.amphora.sdk.session.SessionState
import java.io.File
import java.security.MessageDigest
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
 * The whole P0 plugin chain (17-PLUGIN-ARCHITECTURE) on a real device, across real processes and
 * UIDs: discovery and certificate pinning, Binder handshake, paginated catalog, piped artwork, an
 * install written through the cross-UID [build.amphora.plugin.IFileBroker] into host-private
 * storage, registration in the SDK library, an optional Wine launch, and uninstall.
 *
 * Needs `:plugin-fixture` installed next to the app (skipped otherwise):
 *
 *     ./gradlew :plugin-fixture:installDebug :app:installDebug :app:installDebugAndroidTest
 *     adb shell am instrument -w -e class build.amphora.PluginHostEndToEndTest \
 *         build.amphora.test/androidx.test.runner.AndroidJUnitRunner
 *
 * Amphora is brought to the foreground first, as when a user browses a source. The Wine launch
 * runs only when the runtime is already installed. Every wait is on a flow or a UI condition.
 */
@RunWith(AndroidJUnit4::class)
class PluginHostEndToEndTest {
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
        assumeTrue("$FIXTURE_PACKAGE is not installed", fixtureInstalled())
        sdk = AmphoraSdk.get(context)
        host = PluginHost.get(context, sdk)
        bringHostToFront()
    }

    /**
     * The host binds plugins while the user is in it. OEM auto-start guards (Lenovo ZUI's
     * `ZuiAutoRunManager`) refuse to start another app's process for a caller that is not on top,
     * so the test puts Amphora's own activity there first, through the shell (uid 2000) like
     * [CloudMatrixTest] does.
     */
    private fun bringHostToFront() {
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        val out =
            device.executeShellCommand(
                "am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " +
                    "-f 0x10008000 -n ${context.packageName}/${MainActivity::class.java.name}",
            )
        check(device.wait(Until.hasObject(By.pkg(context.packageName).depth(0)), FOREGROUND_TIMEOUT_MS)) {
            "MainActivity did not reach the foreground (is the device unlocked?): $out"
        }
    }

    @After
    fun tearDown() {
        if (!::host.isInitialized) return
        runBlocking {
            // A failed run must not leave the fixture game or the trust pin behind.
            installedGameId?.takeIf { it in host.managedGames.value }?.let { host.uninstallManagedGame(it) }
            host.disable(FIXTURE_PACKAGE)
            assertFalse(
                "disable() must drop the trust pin",
                host.plugins.value.any { it.packageName == FIXTURE_PACKAGE && it.trust == TrustStatus.Enabled },
            )
        }
        device.pressHome()
    }

    @Test
    fun fixturePluginInstallsLaunchesAndUninstallsAGame() = runBlocking {
        // 1. Discovery: the fixture is visible through <queries> with its real signing certificate.
        host.refresh()
        val fixtureUid = context.packageManager.getApplicationInfo(FIXTURE_PACKAGE, 0).uid
        val discovered = host.plugins.value.firstOrNull { it.packageName == FIXTURE_PACKAGE }
        assertNotNull("refresh() did not discover $FIXTURE_PACKAGE: ${host.plugins.value}", discovered)
        discovered!!
        assertEquals(FIXTURE_PLUGIN_ID, discovered.pluginId)
        assertEquals(fixtureUid, discovered.uid)
        assertTrue("unexpected trust ${discovered.trust}", discovered.trust != TrustStatus.SignatureChanged)
        val cert = discovered.certSha256.firstOrNull()
        assertNotNull("no signing certificate reported", cert)
        cert!!
        assertTrue("not a SHA-256 hex digest: $cert", cert.matches(Regex("[0-9a-f]{64}")))
        assertTrue("$cert is not one of the package's signers", cert in signingCertDigests(FIXTURE_PACKAGE))
        // Leftovers of an interrupted earlier run would turn the install below into an update.
        host.managedGames.value.filterValues { it.pluginId == FIXTURE_PLUGIN_ID }.keys
            .forEach { assertNull(host.uninstallManagedGame(it)) }

        // 2. Trust: enabling pins the certificate and persists it in plugin-host/registry.json.
        host.enable(FIXTURE_PACKAGE, cert)
        val enabled = host.plugins.value.first { it.packageName == FIXTURE_PACKAGE }
        assertEquals(TrustStatus.Enabled, enabled.trust)
        assertEquals(cert, enabled.pinnedCertSha256)
        val registry = File(sdk.dataDir, "plugin-host/registry.json").readText()
        assertTrue("registry.json lacks the pin: $registry", FIXTURE_PACKAGE in registry && cert in registry)

        // 3. Binder handshake: READY, with a setup intent the fixture itself created.
        val session = host.connect(FIXTURE_PLUGIN_ID)
        assertNotNull(
            "connect($FIXTURE_PLUGIN_ID) could not bind; on OEM ROMs with an auto-start guard (Lenovo ZUI " +
                "ZuiAutoRunManager) allow $FIXTURE_PACKAGE to be started by other apps",
            session,
        )
        session!!
        val handshake = session.state.value
        assertEquals(
            "the fixture requires approval for this host; clear its data or approve Amphora in its setup",
            PluginInfo.STATE_READY,
            handshake.info.state,
        )
        assertFalse(handshake.setupIntentRejected)
        val setupIntent = handshake.info.setupIntent
        assertNotNull("the fixture always offers its setup intent", setupIntent)
        assertEquals(fixtureUid, setupIntent!!.creatorUid)

        // 4. Catalog: two-game pages until the token runs out, and a piped cover that decodes.
        val first = session.listGames(null, 2)
        assertEquals(2, first.games.orEmpty().size)
        assertNotNull("the built-in catalog has more than two games", first.nextPageToken)
        val ids = first.games.orEmpty().map { it.sourceGameId }.toMutableList()
        var token = first.nextPageToken
        var pages = 1
        while (token != null) {
            assertTrue("pagination did not end", ++pages <= MAX_PAGES)
            val page = session.listGames(token, 2)
            assertTrue(page.games.orEmpty().size in 1..2)
            ids += page.games.orEmpty().map { it.sourceGameId }
            token = page.nextPageToken
        }
        assertEquals("pages overlap: $ids", ids.size, ids.toSet().size)
        assertTrue("built-in games missing: $ids", ids.containsAll(listOf(GAME_ID, "slow-demo", "anticheat-demo")))
        val cover = session.openArtwork(GAME_ID, ArtworkKind.COVER)
        assertNotNull("no cover pipe", cover)
        val bitmap = ParcelFileDescriptor.AutoCloseInputStream(cover).use { BitmapFactory.decodeStream(it) }
        assertNotNull("the cover did not decode", bitmap)
        assertTrue(bitmap.width > 0 && bitmap.height > 0)

        // 5. Install through the cross-UID file broker into host-private storage.
        val detail = session.getGame(GAME_ID)
        assertNotNull(detail)
        val variants = detail!!.variants.orEmpty().filterNotNull()
        val variant = variants.firstOrNull { it.isDefault } ?: variants.first()
        val started = host.install(FIXTURE_PLUGIN_ID, GAME_ID, variant.id)
        val done = awaitTerminal(started)
        assertEquals("install ended with ${done.error?.userMessage}", InstallState.STATUS_DONE, done.status)
        val gameDir = done.gameDir.canonicalFile
        val gamesRoot = File(sdk.dataDir, "games").canonicalFile
        assertTrue("$gameDir is not under $gamesRoot", gameDir.startsWith(gamesRoot))
        assertTrue("$gameDir is not app-private", gameDir.startsWith(context.filesDir.canonicalFile))

        // Case-insensitive broker on real ext4/f2fs: "Data/alpha.txt" and "data/beta.txt" share one directory.
        val dataDirs = gameDir.listFiles().orEmpty().filter { it.name.equals("data", ignoreCase = true) }
        assertEquals(
            "expected one Data/ directory: ${gameDir.list()?.toList()}",
            listOf("Data"),
            dataDirs.map { it.name },
        )
        val data = dataDirs.single()
        assertEquals(setOf("alpha.txt", "beta.txt"), data.list().orEmpty().toSet())
        assertEquals("alpha\r\n", File(data, "alpha.txt").readText())
        assertEquals("beta\r\n", File(data, "beta.txt").readText())

        // Registered in the SDK library with the Steam AppID the plugin reported, and recorded as managed.
        val gameId = done.gameId
        assertNotNull("DONE without a library game", gameId)
        installedGameId = gameId
        val game = sdk.library.find(gameId!!)
        assertNotNull("$gameId is not in sdk.library", game)
        game!!
        assertEquals(File(gameDir, "bin/demo.exe").canonicalFile, File(game.exePath).canonicalFile)
        assertEquals(gameDir, game.directory.canonicalFile)
        assertEquals(480L, game.detectedAppId)
        val managed = host.managedGames.value[gameId]
        assertNotNull("$gameId is not in managedGames", managed)
        assertEquals(FIXTURE_PLUGIN_ID, managed!!.pluginId)
        assertEquals(GAME_ID, managed.sourceGameId)
        assertEquals(variant.id, managed.variantId)
        assertEquals(variant.buildToken, managed.buildToken)
        assertEquals(done.installId, managed.installId)

        // 6. Wine runs the plugin-installed exe and exits cleanly (only when the runtime is installed).
        sdk.runtime.refresh()
        val runtime = withTimeout(RUNTIME_CHECK_MS) { sdk.runtime.state.first { it !is RuntimeState.Checking } }
        if (runtime is RuntimeState.Ready) {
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
            if (settled is SessionState.Live) {
                sdk.sessions.end()
            }
            val ended =
                withTimeout(SESSION_TIMEOUT_MS) {
                    sdk.sessions.state
                        .map { state -> (state as? SessionState.Idle)?.last?.takeIf { it.id == sessionId } }
                        .filterNotNull()
                        .first()
                }
            Log.i(TAG, "session $sessionId ended: desktop=${ended.reachedDesktop} problem=${ended.problem}")
            assertNull("the session ended with ${ended.problem}; log ${ended.logFile}", ended.problem)
        } else {
            Log.i(TAG, "runtime is $runtime: skipping the Wine launch")
        }

        // 7. Uninstall: files, library entry and managed record all go.
        assertNull(host.uninstallManagedGame(gameId))
        assertFalse("$gameDir still exists", gameDir.exists())
        assertNull(sdk.library.find(gameId))
        assertFalse(gameId in host.managedGames.value)
        installedGameId = null
        // 8. tearDown disables the fixture again.
    }

    @Test
    fun signatureChangeAutoDisablesPluginOnRealPackageManager() = runBlocking {
        host.refresh()
        val discovered = host.plugins.value.firstOrNull { it.packageName == FIXTURE_PACKAGE }
        assertNotNull("refresh() did not discover $FIXTURE_PACKAGE", discovered)
        val realCert = discovered!!.certSha256.first()

        // 1. Pin the real certificate, then swap the pinned digest in registry.json to a foreign
        // SHA-256 so Android's real PackageManager.hasSigningCertificate() reports a mismatch.
        host.enable(FIXTURE_PACKAGE, realCert)
        assertEquals(TrustStatus.Enabled, host.plugins.value.first { it.packageName == FIXTURE_PACKAGE }.trust)
        val registryFile = File(sdk.dataDir, "plugin-host/registry.json")
        val foreignCert = "0".repeat(64)
        val original = registryFile.readText()
        assertTrue("registry.json did not contain real cert", realCert in original)
        registryFile.writeText(original.replace(realCert, foreignCert))

        // 2. Simulate a cold host restart so PluginHost reloads the tampered pin from disk, then
        // verify refresh() + connect() auto-disable the plugin via real PackageManager.hasSigningCertificate().
        PluginHost::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        host = PluginHost.get(context, sdk)
        host.refresh()
        val afterTamper = host.plugins.value.first { it.packageName == FIXTURE_PACKAGE }
        assertEquals(TrustStatus.SignatureChanged, afterTamper.trust)
        assertEquals(foreignCert, afterTamper.pinnedCertSha256)
        assertNull("connect() must refuse a SignatureChanged plugin", host.connect(FIXTURE_PLUGIN_ID))
        assertTrue(
            "registry.json must persist signatureChanged=true",
            registryFile.readText().contains("\"signatureChanged\": true"),
        )

        // 3. Re-enabling with the real certificate restores binding cleanly.
        host.enable(FIXTURE_PACKAGE, realCert)
        assertEquals(TrustStatus.Enabled, host.plugins.value.first { it.packageName == FIXTURE_PACKAGE }.trust)
        val session = host.connect(FIXTURE_PLUGIN_ID)
        assertNotNull("connect() failed after re-enabling with real cert", session)
        assertEquals(PluginInfo.STATE_READY, session!!.state.value.info.state)
    }

    private suspend fun awaitTerminal(started: ActiveInstall): ActiveInstall = withTimeout(INSTALL_TIMEOUT_MS) {
        host.installs
            .map { list -> list.firstOrNull { it.installId == started.installId } }
            .filterNotNull()
            .first { it.isTerminal }
    }

    private fun fixtureInstalled(): Boolean = try {
        context.packageManager.getApplicationInfo(FIXTURE_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /** Lowercase hex SHA-256 of every current signer, computed independently of the plugin host. */
    private fun signingCertDigests(packageName: String): Set<String> {
        val info = context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val signing = info.signingInfo ?: return emptySet()
        val signers =
            if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
        return signers.orEmpty().mapTo(HashSet()) { signer ->
            val digest = MessageDigest.getInstance("SHA-256").digest(signer.toByteArray())
            digest.joinToString("") { "%02x".format(it) }
        }
    }

    private companion object {
        const val TAG = "PluginHostE2E"
        const val FIXTURE_PACKAGE = "build.amphora.plugin.fixture"
        const val FIXTURE_PLUGIN_ID = "build.amphora.fixture"
        const val GAME_ID = "case-demo"
        const val MAX_PAGES = 100
        const val INSTALL_TIMEOUT_MS = 120_000L
        const val RUNTIME_CHECK_MS = 30_000L
        const val FOREGROUND_TIMEOUT_MS = 15_000L

        // The first launch of a new game builds its prefix from the template.
        const val SESSION_TIMEOUT_MS = 180_000L
    }
}
