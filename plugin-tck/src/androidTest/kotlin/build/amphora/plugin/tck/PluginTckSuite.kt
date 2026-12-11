package build.amphora.plugin.tck

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.os.storage.StorageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import build.amphora.plugin.ArtworkKind
import build.amphora.plugin.Capability
import build.amphora.plugin.GameVariant
import build.amphora.plugin.HostInfo
import build.amphora.plugin.InstallAction
import build.amphora.plugin.InstallRequest
import build.amphora.plugin.InstallState
import build.amphora.plugin.PluginContract
import build.amphora.plugin.PluginError
import build.amphora.plugin.PluginException
import build.amphora.plugin.PluginInfo
import build.amphora.plugin.SourceGame
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
 * Protocol v1.0 conformance suite (17-PLUGIN-ARCHITECTURE). Runs against any installed plugin:
 *
 *     am instrument -w -e pluginPackage <package> \
 *         [-e installGameId <id>] [-e slowGameId <id>] [-e installTimeoutSec <s>] \
 *         build.amphora.plugin.tck.test/androidx.test.runner.AndroidJUnitRunner
 *
 * `installGameId` defaults to the first installable game; `slowGameId` (an install long enough to
 * pause) to `slow-demo` when listed, else the last installable game. Catalog and install checks
 * are skipped (assumption failure) while the plugin reports `STATE_NEEDS_SETUP`.
 */
@RunWith(AndroidJUnit4::class)
class PluginTckSuite {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private val args = InstrumentationRegistry.getArguments()
    private val pluginPackage = args.getString("pluginPackage") ?: "build.amphora.plugin.fixture"
    private val installTimeoutMs = TimeUnit.SECONDS.toMillis(args.getString("installTimeoutSec")?.toLongOrNull() ?: 120)
    private val roots = mutableListOf<File>()
    private lateinit var meta: PluginMetadata
    private var hostActivity: Activity? = null
    private lateinit var connection: PluginConnection
    private val plugin get() = connection.plugin

    @Before
    fun bind() {
        val inst = InstrumentationRegistry.getInstrumentation()
        hostActivity =
            inst.startActivitySync(
                Intent(context, TckHostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        val found = PluginDiscovery.find(context, pluginPackage)
        assertFalse("No ${PluginContract.ACTION_GAME_SOURCE_PLUGIN} service visible in $pluginPackage", found.isEmpty())
        meta = found.first()
        connection = PluginConnection.bind(context, meta.component)
    }

    @After
    fun unbind() {
        var alive = false
        val hadConnection = ::connection.isInitialized
        if (hadConnection) {
            alive = connection.isAlive
            connection.close()
        }
        hostActivity?.let { act ->
            InstrumentationRegistry.getInstrumentation().runOnMainSync { act.finish() }
        }
        hostActivity = null
        roots.forEach(File::deleteRecursively)
        if (hadConnection) {
            assertTrue("The plugin process died during the test", alive)
        }
    }

    @Test
    fun discoveryMetadataIsValid() {
        assertTrue("The plugin service must be exported", meta.service.exported)
        assertEquals("${PluginContract.META_API_VERSION} meta-data", PluginContract.API_VERSION, meta.apiVersion)
        val id = meta.pluginId
        assertNotNull("${PluginContract.META_PLUGIN_ID} meta-data", id)
        assertTrue("plugin_id '$id' must be reverse-domain", REVERSE_DOMAIN.matches(id!!))
        assertFalse("${PluginContract.META_DISPLAY_NAME} meta-data", meta.displayName.isNullOrBlank())
        meta.homepage?.let { assertTrue("homepage '$it' must be an http(s) URL", it.matches(Regex("^https?://.+"))) }
        assertEquals("plugin_id '$id' must be unique", 1, PluginDiscovery.find(context).count { it.pluginId == id })
    }

    @Test
    fun handshakeNegotiatesVersionAndSetupIntent() {
        val info = sync { plugin.handshake(host()) }
        assertEquals(PluginContract.API_VERSION, info.apiVersion)
        assertEquals(meta.pluginId, info.pluginId)
        assertFalse(info.displayName.isNullOrBlank())
        assertFalse(info.implVersion.isNullOrBlank())
        assertEquals(
            "Unknown capability bits",
            0,
            info.capabilities and
                (
                    Capability.CATALOG or Capability.INSTALL or Capability.SEARCH or Capability.FEEDS or
                        Capability.CLOUD_SYNC or Capability.LAUNCH_PREPARE
                    ).inv(),
        )
        assertTrue(info.state == PluginInfo.STATE_READY || info.state == PluginInfo.STATE_NEEDS_SETUP)
        if (info.state ==
            PluginInfo.STATE_NEEDS_SETUP
        ) {
            assertNotNull("NEEDS_SETUP needs a setupIntent", info.setupIntent)
        }
        info.setupIntent?.let {
            assertEquals("setupIntent.creatorUid must be the plugin UID", meta.uid, it.creatorUid)
            assertEquals(pluginPackage, it.creatorPackage)
        }
        val again = sync { plugin.handshake(host()) }
        assertEquals("handshake must be re-entrant", info.state, again.state)
        assertEquals(info.pluginId, again.pluginId)
        assertEquals(PluginContract.API_VERSION, sync { plugin.handshake(host(min = 1, max = 3)) }.apiVersion)
        listOf(host(min = 2, max = 3), host(min = 0, max = 0)).forEach { h ->
            assertEquals(PluginError.CODE_UNSUPPORTED, remoteError { plugin.handshake(h) }.code)
        }
        assertNotNull(sync { plugin.handshake(host()) })
    }

    @Test
    fun catalogPaginationAndSizeCap() {
        requireReady()
        val small = CatalogWalk.walk { token -> sync { plugin.listGames(token, 2) } }
        val full = CatalogWalk.walk { token -> sync { plugin.listGames(token, PluginContract.DEFAULT_PAGE_SIZE) } }
        (small + full).forEach { assertTrue("Page of ${it.parcelBytes} B exceeds 64 KB", it.withinCap) }
        assertTrue(small.all { it.page.games.size <= 2 })
        assertTrue(full.all { it.page.games.size <= PluginContract.DEFAULT_PAGE_SIZE })
        val clamped = sync { plugin.listGames(null, 10_000) }
        assertTrue(clamped.games.size <= PluginContract.MAX_PAGE_SIZE)
        assertTrue(ParcelSize.of(clamped) <= PluginContract.MAX_PAGE_BYTES)

        val games = small.flatMap { it.page.games }
        val ids = games.map { it.sourceGameId }
        assertEquals("Duplicate ids across pages", ids.size, ids.toSet().size)
        assertEquals(
            "Page size changed the catalog",
            ids.toSet(),
            full.flatMap {
                it.page.games
            }.map { it.sourceGameId }.toSet(),
        )
        games.forEach { game ->
            assertFalse(game.sourceGameId.isNullOrBlank())
            assertFalse(game.title.isNullOrBlank())
            val detail = sync { plugin.getGame(game.sourceGameId) }
            assertNotNull("getGame(${game.sourceGameId})", detail)
            assertEquals(game.sourceGameId, detail!!.sourceGameId)
            assertTrue(ParcelSize.of(detail) <= PluginContract.MAX_PAGE_BYTES)
            if (detail.owned && detail.unsupportedReason == null) {
                val variants = detail.variants.orEmpty()
                assertFalse("Installable ${game.sourceGameId} has no variants", variants.isEmpty())
                variants.forEach {
                    assertFalse(it.id.isNullOrBlank())
                    assertFalse("Variant ${it.id} has no buildToken", it.buildToken.isNullOrBlank())
                }
                assertEquals(variants.size, variants.map { it.id }.toSet().size)
                assertTrue(variants.count { it.isDefault } <= 1)
            }
        }
    }

    @Test
    fun artworkPipeStreamsAndHandlesEarlyClose() {
        requireReady()
        val id = sync { plugin.listGames(null, 1) }.games.firstOrNull()?.sourceGameId
        assumeTrue("Empty catalog", id != null)
        val start = SystemClock.elapsedRealtime()
        val cover = plugin.openArtwork(id, ArtworkKind.COVER)
        assumeTrue("The plugin offers no cover artwork", cover != null)
        assertTrue(
            "openArtwork must return the pipe at once",
            SystemClock.elapsedRealtime() - start < ARTWORK_RETURN_MS,
        )
        assertDecodes(readAll(cover!!))

        val early = { sync { plugin.openArtwork(id, ArtworkKind.HERO) ?: plugin.openArtwork(id, ArtworkKind.COVER) }!! }
        repeat(EARLY_CLOSES) { early().close() }
        ParcelFileDescriptor.AutoCloseInputStream(early()).use { it.read(ByteArray(4096)) }

        assertNotNull(sync { plugin.handshake(host()) })
        assertDecodes(readAll(sync { plugin.openArtwork(id, ArtworkKind.COVER) }!!))
    }

    @Test
    fun convergentInstallAndBrokerInvariants() {
        requireReady()
        val (game, variant) = target("installGameId") { it.first() }
        val broker = broker()
        val cb = RecordingInstallCallback(meta.uid)
        val id = sync { plugin.startInstall(request(game, variant), broker, cb) }
        assertFalse(id.isNullOrBlank())
        val done = assertDone(cb.awaitTerminal(installTimeoutMs), id, game, variant, broker)
        assertProgress(cb, id)
        assertTrue(cb.states.all { it.installId == id })
        assertEquals("Case-colliding siblings in the game root", emptyList<String>(), broker.caseCollisions())

        val replay = RecordingInstallCallback(meta.uid)
        sync { plugin.attachInstall(id, broker(broker.root), replay) }
        val replayed = assertDone(replay.awaitStatus(TIMEOUT_MS, InstallState.STATUS_DONE), id, game, variant, broker)
        assertEquals(done.launchTargets.map { it.exeRelPath }, replayed.launchTargets.map { it.exeRelPath })

        val fast = RecordingInstallCallback(meta.uid)
        val fastId = sync {
            plugin.startInstall(
                request(game, variant, installed = done.buildToken),
                broker(broker.root),
                fast,
            )
        }
        assertDone(fast.awaitTerminal(installTimeoutMs), fastId, game, variant, broker)

        val exe = broker.resolve(done.launchTargets.single { it.primary }.exeRelPath)
        assertTrue(exe.delete())
        val repair = RecordingInstallCallback(meta.uid)
        val repairId = sync {
            plugin.startInstall(
                request(game, variant, done.buildToken, verify = true),
                broker(broker.root),
                repair,
            )
        }
        assertDone(repair.awaitTerminal(installTimeoutMs), repairId, game, variant, broker)
        assertTrue("verify must restore the deleted primary exe", exe.isFile)
        assertProgress(repair, repairId)

        listOf(id, fastId, repairId).forEach { sync { plugin.controlInstall(it, InstallAction.FORGET) } }
        val forgotten = remoteError { plugin.attachInstall(id, broker, RecordingInstallCallback(meta.uid)) }
        assertEquals(PluginError.CODE_NOT_FOUND, forgotten.code)
        assertEquals(0, cb.foreignCalls + replay.foreignCalls + fast.foreignCalls + repair.foreignCalls)
    }

    @Test
    fun pauseResumeCancelAndBrokerRevocation() {
        requireReady()
        val (game, variant) = target("slowGameId") { games ->
            games.firstOrNull { it.sourceGameId == "slow-demo" }
                ?: games.last()
        }
        val broker = broker()
        val cb = RecordingInstallCallback(meta.uid)
        val id = sync { plugin.startInstall(request(game, variant), broker, cb) }
        assertTrue("No progress from ${game.sourceGameId}", cb.awaitProgress(3, installTimeoutMs))
        assertProgress(cb, id)

        sync { plugin.controlInstall(id, InstallAction.PAUSE) }
        val paused = cb.awaitStatus(TIMEOUT_MS, InstallState.STATUS_PAUSED, *TERMINAL)
        assertEquals(
            "${game.sourceGameId} ended before PAUSE; pass a larger -e slowGameId",
            InstallState.STATUS_PAUSED,
            paused?.status,
        )
        sync { plugin.controlInstall(id, InstallAction.RESUME) }
        val resumed = cb.awaitStatus(TIMEOUT_MS, InstallState.STATUS_RUNNING, InstallState.STATUS_VERIFYING, *TERMINAL)
        assertTrue(
            "RESUME must report RUNNING",
            resumed?.status in listOf(InstallState.STATUS_RUNNING, InstallState.STATUS_VERIFYING),
        )

        sync { plugin.controlInstall(id, InstallAction.CANCEL) }
        broker.revoke()
        val end = cb.awaitTerminal(TIMEOUT_MS)
        assertTrue(
            "CANCEL must end in CANCELLED or FAILED",
            end?.status in listOf(InstallState.STATUS_CANCELLED, InstallState.STATUS_FAILED),
        )
        assertNotNull(sync { plugin.handshake(host()) })

        val replay = RecordingInstallCallback(meta.uid)
        sync { plugin.attachInstall(id, broker(broker.root), replay) }
        assertEquals(
            "attachInstall must replay the terminal state",
            end!!.status,
            replay.awaitTerminal(TIMEOUT_MS)?.status,
        )
        sync { plugin.controlInstall(id, InstallAction.FORGET) }
        assertEquals(PluginError.CODE_NOT_FOUND, remoteError { plugin.controlInstall(id, InstallAction.CANCEL) }.code)
        assertEquals(0, cb.foreignCalls + replay.foreignCalls)
    }

    @Test
    fun errorHandlingAndUnknownIds() {
        requireReady()
        assertNull(sync { plugin.getGame(UNKNOWN_GAME) })
        runCatching { plugin.openArtwork(UNKNOWN_GAME, ArtworkKind.COVER) }
            .onSuccess { it?.close() }
            .onFailure { assertTrue("openArtwork failed with $it", it is RuntimeException) }
        remoteError { plugin.listGames(null, 0) }
        remoteError { plugin.listGames(null, -1) }
        remoteError { plugin.controlInstall(UNKNOWN_INSTALL, 99) }
        assertEquals(
            PluginError.CODE_NOT_FOUND,
            remoteError {
                plugin.controlInstall(UNKNOWN_INSTALL, InstallAction.CANCEL)
            }.code,
        )
        val cb = RecordingInstallCallback(meta.uid)
        assertEquals(
            PluginError.CODE_NOT_FOUND,
            remoteError {
                plugin.attachInstall(UNKNOWN_INSTALL, broker(), cb)
            }.code,
        )

        val unknown = InstallRequest().apply {
            sourceGameId = UNKNOWN_GAME
            variantId = "none"
            locale = Locale.getDefault().toLanguageTag()
        }
        // Rejected at once, or accepted and failed on the callback: never a crash.
        runCatching { sync { plugin.startInstall(unknown, broker(), cb) } }
            .onSuccess { assertEquals(InstallState.STATUS_FAILED, cb.awaitTerminal(TIMEOUT_MS)?.status) }
            .onFailure { assertTrue("startInstall failed with $it", it is RuntimeException) }
        assertNotNull(sync { plugin.handshake(host()) })
    }

    private fun host(min: Int = 1, max: Int = 1) = HostInfo().apply {
        hostPackage = context.packageName
        hostMinApiVersion = min
        hostApiVersion = max
        locale = Locale.getDefault().toLanguageTag()
    }

    private fun requireReady() {
        val info = sync { plugin.handshake(host()) }
        assumeTrue("$pluginPackage needs setup (${info.setupHint})", info.state == PluginInfo.STATE_READY)
    }

    /** A synchronous call, which the contract bounds to 10 s. */
    private fun <T> sync(call: () -> T): T {
        val start = SystemClock.elapsedRealtime()
        return call().also {
            val ms = SystemClock.elapsedRealtime() - start
            assertTrue("Synchronous call took $ms ms (> $SYNC_LIMIT_MS)", ms <= SYNC_LIMIT_MS)
        }
    }

    /** The plugin error a call reported across Binder; a dead plugin (RemoteException) fails the test. */
    private fun remoteError(call: () -> Unit): PluginError {
        try {
            call()
        } catch (e: RuntimeException) {
            return PluginException.fromRemote(e).error
        }
        throw AssertionError("Expected a remote error")
    }

    private fun broker(root: File = File(context.cacheDir, "tck/${UUID.randomUUID()}").also(roots::add)) =
        TckFileBroker(root, meta.uid, context.getSystemService(StorageManager::class.java))

    /** An installable game picked by the [arg] instrumentation argument, else by [fallback]. */
    private fun target(arg: String, fallback: (List<SourceGame>) -> SourceGame?): Pair<SourceGame, GameVariant> {
        val games = CatalogWalk.walk { plugin.listGames(it, PluginContract.DEFAULT_PAGE_SIZE) }
            .flatMap { it.page.games }
            .filter { it.owned && it.unsupportedReason == null }
            .mapNotNull { plugin.getGame(it.sourceGameId) }
            .filter { it.owned && !it.variants.isNullOrEmpty() }
        assumeTrue("No installable game in $pluginPackage", games.isNotEmpty())
        val game = args.getString(arg)?.let { id ->
            games.firstOrNull { it.sourceGameId == id }
                ?: throw AssertionError("-e $arg $id is not an installable game")
        } ?: fallback(games)!!
        return game to (game.variants.firstOrNull { it.isDefault } ?: game.variants.first())
    }

    private fun request(game: SourceGame, variant: GameVariant, installed: String? = null, verify: Boolean = false) =
        InstallRequest().apply {
            sourceGameId = game.sourceGameId
            variantId = variant.id
            installedToken = installed
            this.verify = verify
            locale = Locale.getDefault().toLanguageTag()
        }

    private fun assertDone(
        state: InstallState?,
        id: String,
        game: SourceGame,
        variant: GameVariant,
        broker: TckFileBroker,
    ): build.amphora.plugin.InstallResult {
        assertNotNull("No terminal state for $id", state)
        assertEquals(
            "Install $id: ${state!!.error?.userMessage} / ${state.error?.debugMessage}",
            InstallState.STATUS_DONE,
            state.status,
        )
        val result = state.result
        assertNotNull("DONE without result", result)
        assertEquals(id, result!!.installId)
        assertEquals(game.sourceGameId, result.sourceGameId)
        assertEquals(variant.id, result.variantId)
        assertEquals(variant.buildToken, result.buildToken)
        val targets = result.launchTargets.orEmpty()
        assertFalse("DONE without launch targets", targets.isEmpty())
        assertEquals("Exactly one primary launch target", 1, targets.count { it.primary })
        targets.forEach { t ->
            assertTrue("${t.exeRelPath} is not an .exe", t.exeRelPath.endsWith(".exe", ignoreCase = true))
            assertTrue("${t.exeRelPath} is missing from the game root", broker.resolve(t.exeRelPath).isFile)
            t.workingDirRel?.let { assertTrue("Working dir $it is missing", broker.resolve(it).isDirectory) }
            assertNotNull(t.args)
        }
        return result
    }

    private fun assertProgress(cb: RecordingInstallCallback, id: String) {
        val progress = cb.progress
        progress.map { it.progress }.forEach { p ->
            assertEquals(id, p.installId)
            if (p.bytesTotal >
                0
            ) {
                assertTrue("bytesDone ${p.bytesDone} > bytesTotal ${p.bytesTotal}", p.bytesDone <= p.bytesTotal)
            }
            if (p.filesTotal >
                0
            ) {
                assertTrue("filesDone ${p.filesDone} > filesTotal ${p.filesTotal}", p.filesDone <= p.filesTotal)
            }
        }
        val peak = ProgressRate.peakCount(progress.map { it.atMs })
        assertTrue(
            "$peak progress updates within one second (limit $MAX_PROGRESS_PER_SECOND)",
            peak <= MAX_PROGRESS_PER_SECOND,
        )
    }

    /** Reads [pfd] to EOF on another thread; a writer that never closes fails here instead of hanging. */
    private fun readAll(pfd: ParcelFileDescriptor): ByteArray {
        val reader = Executors.newSingleThreadExecutor()
        try {
            return reader.submit<ByteArray> { ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() } }
                .get(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } finally {
            reader.shutdownNow()
        }
    }

    private fun assertDecodes(bytes: ByteArray) {
        assertTrue("Empty artwork", bytes.isNotEmpty())
        assertNotNull("Artwork does not decode as an image", BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    }

    private companion object {
        val REVERSE_DOMAIN = Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$")
        val TERMINAL = intArrayOf(InstallState.STATUS_DONE, InstallState.STATUS_FAILED, InstallState.STATUS_CANCELLED)
        const val UNKNOWN_GAME = "nonexistent-id-xyz"
        const val UNKNOWN_INSTALL = "nonexistent-id"
        const val SYNC_LIMIT_MS = 10_000L
        const val TIMEOUT_MS = 10_000L

        /** 17 §3.3 asks for < 50 ms; the margin absorbs a cold Binder thread on a busy device. */
        const val ARTWORK_RETURN_MS = 500L
        const val EARLY_CLOSES = 5

        /** The <= 4 Hz contract plus one update of scheduler jitter. */
        const val MAX_PROGRESS_PER_SECOND = 5
    }
}
