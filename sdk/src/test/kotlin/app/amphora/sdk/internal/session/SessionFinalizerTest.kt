package app.amphora.sdk.internal.session

import app.amphora.sdk.engine.Component
import app.amphora.sdk.engine.InstalledRuntime
import app.amphora.sdk.engine.Recipe
import app.amphora.sdk.engine.RuntimeArtifact
import app.amphora.sdk.engine.RuntimeManifest
import app.amphora.sdk.engine.WineInfo
import app.amphora.sdk.internal.AmphoraPaths
import app.amphora.sdk.library.AddResult
import app.amphora.sdk.library.Game
import app.amphora.sdk.library.GameLibrary
import app.amphora.sdk.session.SessionPhase
import app.amphora.sdk.session.SessionProblem
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SessionFinalizerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var paths: AmphoraPaths
    private lateinit var recipe: Recipe
    private lateinit var installed: InstalledRuntime

    @Before
    fun setUp() {
        paths = AmphoraPaths(temp.newFolder("files"), temp.newFolder("cache"), temp.newFolder("sideload"))
        recipe =
            Recipe(
                format = Recipe.FORMAT,
                id = "test-recipe",
                runtime = RuntimeArtifact("test-runtime", "http://127.0.0.1:1/rt.tar.xz", "ab", 0, 0, 0),
                components = setOf(Component.Wine),
                shaderCacheUrl = "https://cache.test",
            )
        installed =
            InstalledRuntime(
                manifest =
                RuntimeManifest(
                    format = RuntimeManifest.FORMAT,
                    name = "test-runtime",
                    abi = "arm64-v8a",
                    minSdk = 30,
                    wine = WineInfo("11.0", "deadbeef", "wine-11.0", listOf("aarch64")),
                    loader = "lib/wine/aarch64-unix/wine",
                    server = "bin/wineserver",
                    libraryPath = listOf("lib"),
                    files = 0,
                    bytes = 0,
                ),
                dir = temp.newFolder("runtime"),
            )
    }

    @Test
    fun `finalize logs the end marker and pacing then reports the detected problem`() = runTest {
        val sweeps = mutableListOf<Long>()
        val spec = spec(gameId = null)
        File(spec.logFile).appendText(
            "wine: Unhandled page fault on write access to 00000010 at address 00401000 " +
                "(thread 00ec), starting debugger...\n",
        )
        val ended =
            finalizer(this, sweepProcesses = { drain, _ -> sweeps += drain })
                .finalize(record(spec))
        assertEquals("s1", ended.id)
        assertEquals(listOf(50L), sweeps)
        assertEquals(SessionProblem.AppCrash, ended.problem)
        assertEquals(15L, ended.seconds)
        assertTrue(ended.reachedDesktop)
        val log = File(spec.logFile).readLines()
        val endedIdx = log.indexOfFirst { it == "amphora: session ended after 15s (pid 4242 gone)" }
        assertTrue("end marker logged", endedIdx >= 0)
        assertEquals("amphora: $PACING", log[endedIdx + 1])
    }

    @Test
    fun `finalize credits play time and schedules the shader upload for game sessions`() = runTest {
        val library = GameLibrary(paths, Dispatchers.IO, this) { _, _ -> }
        val game = addGame(library)
        val scheduled = mutableListOf<Pair<ShaderCacheSync.UploadRequest, Long>>()
        val spec = spec(gameId = game.id)
        val request = uploadRequest(spec)
        val ended =
            finalizer(
                this,
                io = EmptyCoroutineContext,
                library = library,
                shaderCloudMode = { "sync" },
                inspectPendingUpload = { _, _, _, _, _, _ ->
                    ShaderCacheSync.PendingUpload("ready", request = request, fileCount = 3, totalBytes = 987)
                },
                scheduleUpload = { req, bytes ->
                    scheduled += req to bytes
                    true
                },
            ).finalize(record(spec))
        advanceUntilIdle()
        assertEquals(15L, library.find(game.id)!!.playSeconds)
        assertEquals(1_000L, library.find(game.id)!!.lastPlayedAt)
        assertEquals(listOf(request to 987L), scheduled)
        val log = File(spec.logFile).readLines()
        assertTrue("amphora: shader-cache upload: scheduled 3 file(s) (987B)" in log)
        assertNull(ended.problem)
    }

    @Test
    fun `finalize runs the upload inline when scheduling is unavailable`() = runTest {
        val library = GameLibrary(paths, Dispatchers.IO, this) { _, _ -> }
        val game = addGame(library)
        val spec = spec(gameId = game.id)
        finalizer(
            this,
            io = EmptyCoroutineContext,
            library = library,
            shaderCloudMode = { "sync" },
            inspectPendingUpload = { _, _, _, _, _, _ ->
                ShaderCacheSync.PendingUpload("ready", request = uploadRequest(spec), fileCount = 1, totalBytes = 50)
            },
            scheduleUpload = { _, _ -> false },
            uploadNow = {
                ShaderCacheSync.UploadOutcome(
                    status = "ok",
                    uploaded = 4,
                    duplicates = 1,
                    skipped = 2,
                    durationMs = 17,
                )
            },
        ).finalize(record(spec))
        advanceUntilIdle()
        val log = File(spec.logFile).readLines()
        assertTrue(
            "amphora: shader-cache upload: mode=sync status=ok uploaded=4 dup=1 skipped=2 17ms" in log,
        )
    }

    @Test
    fun `finalize logs the pending status when nothing is uploaded`() = runTest {
        val library = GameLibrary(paths, Dispatchers.IO, this) { _, _ -> }
        val game = addGame(library)
        val spec = spec(gameId = game.id)
        var scheduled = 0
        var uploaded = 0
        finalizer(
            this,
            io = EmptyCoroutineContext,
            library = library,
            shaderCloudMode = { "sync" },
            inspectPendingUpload = { _, _, _, _, _, _ ->
                ShaderCacheSync.PendingUpload("up_to_date", oversized = 2)
            },
            scheduleUpload = { _, _ ->
                scheduled++
                true
            },
            uploadNow = {
                uploaded++
                ShaderCacheSync.UploadOutcome()
            },
        ).finalize(record(spec))
        advanceUntilIdle()
        assertEquals(0, scheduled)
        assertEquals(0, uploaded)
        val log = File(spec.logFile).readLines()
        assertTrue("amphora: shader-cache upload: mode=sync status=up_to_date skipped=2" in log)
    }

    @Test
    fun `finalize skips play credit and upload when the desktop was never reached`() = runTest {
        val library = GameLibrary(paths, Dispatchers.IO, this) { _, _ -> }
        val game = addGame(library)
        val spec = spec(gameId = game.id)
        var inspected = 0
        val ended =
            finalizer(
                this,
                io = EmptyCoroutineContext,
                library = library,
                inspectPendingUpload = { _, _, _, _, _, _ ->
                    inspected++
                    ShaderCacheSync.PendingUpload("ready")
                },
            ).finalize(record(spec, desktop = null))
        advanceUntilIdle()
        assertFalse(ended.reachedDesktop)
        assertEquals(0, inspected)
        assertEquals(0L, library.find(game.id)!!.playSeconds)
        assertFalse(File(spec.logFile).readText().contains("shader-cache upload"))
    }

    @Test
    fun `finalize credits play time without an upload when no remote is configured`() = runTest {
        val library = GameLibrary(paths, Dispatchers.IO, this) { _, _ -> }
        val game = addGame(library)
        val spec = spec(gameId = game.id)
        var inspected = 0
        finalizer(
            this,
            io = EmptyCoroutineContext,
            library = library,
            recipe = recipe.copy(shaderCacheUrl = null),
            inspectPendingUpload = { _, _, _, _, _, _ ->
                inspected++
                ShaderCacheSync.PendingUpload("ready")
            },
        ).finalize(record(spec))
        advanceUntilIdle()
        assertEquals(0, inspected)
        assertEquals(15L, library.find(game.id)!!.playSeconds)
        assertFalse(File(spec.logFile).readText().contains("shader-cache upload"))
    }

    @Test
    fun `a log pruned while the upload runs is not resurrected by its summary line`() = runTest {
        val library = GameLibrary(paths, Dispatchers.IO, this) { _, _ -> }
        val game = addGame(library)
        val spec = spec(gameId = game.id)
        val logFile = File(spec.logFile)
        finalizer(
            this,
            io = EmptyCoroutineContext,
            library = library,
            shaderCloudMode = { "sync" },
            inspectPendingUpload = { _, _, _, _, _, _ ->
                ShaderCacheSync.PendingUpload("ready", request = uploadRequest(spec), fileCount = 1, totalBytes = 50)
            },
            scheduleUpload = { _, _ -> false },
            uploadNow = {
                // LogStore.prune ran while the upload was in flight.
                assertTrue(logFile.delete())
                ShaderCacheSync.UploadOutcome(status = "ok", uploaded = 1)
            },
        ).finalize(record(spec))
        advanceUntilIdle()
        assertFalse("a late summary line must not recreate the pruned log", logFile.exists())
    }

    @Test
    fun `finalize does not upload for tool sessions`() = runTest {
        var inspected = 0
        val spec = spec(gameId = null)
        finalizer(
            this,
            io = EmptyCoroutineContext,
            inspectPendingUpload = { _, _, _, _, _, _ ->
                inspected++
                ShaderCacheSync.PendingUpload("ready")
            },
        ).finalize(record(spec))
        advanceUntilIdle()
        assertEquals(0, inspected)
        assertFalse(File(spec.logFile).readText().contains("shader-cache upload"))
    }

    private fun finalizer(
        scope: CoroutineScope,
        io: CoroutineContext = Dispatchers.IO,
        recipe: Recipe = this.recipe,
        library: GameLibrary = GameLibrary(paths, Dispatchers.IO, scope) { _, _ -> },
        installedRuntime: () -> InstalledRuntime? = { installed },
        shaderCloudMode: suspend (Game) -> String = { "off" },
        sweepProcesses: suspend (Long, ((String) -> Unit)?) -> Unit = { _, _ -> },
        inspectPendingUpload: (String, String, InstalledRuntime, Game, File, String?) -> ShaderCacheSync.PendingUpload =
            { _, _, _, _, _, _ -> ShaderCacheSync.PendingUpload("empty") },
        scheduleUpload: (ShaderCacheSync.UploadRequest, Long) -> Boolean = { _, _ -> false },
        uploadNow: (ShaderCacheSync.UploadRequest) -> ShaderCacheSync.UploadOutcome = {
            ShaderCacheSync.UploadOutcome(status = "ok")
        },
    ) = SessionFinalizer(
        context = null,
        paths = paths,
        library = library,
        scope = scope,
        io = io,
        finalizeDrainMs = 50L,
        sweepProcesses = sweepProcesses,
        recipe = recipe,
        installedRuntime = installedRuntime,
        shaderCloudMode = shaderCloudMode,
        inspectPendingUpload = inspectPendingUpload,
        scheduleUpload = scheduleUpload,
        uploadNow = uploadNow,
    )

    private suspend fun addGame(library: GameLibrary): Game {
        val exe = File(temp.newFolder("Games", "Sample"), "Sample.exe").apply { writeBytes(pe()) }
        return (library.add(exe) as AddResult.Added).game
    }

    private fun spec(gameId: String?): SessionSpec {
        paths.logs.mkdirs()
        return SessionSpec(
            id = "s1",
            title = "Sample",
            gameId = gameId,
            runtimeName = "test-runtime",
            loader = "/rt/wine",
            server = "/rt/wineserver",
            unixLibDir = "/rt/lib",
            prefixDir = paths.prefix("default").path,
            workingDir = paths.home.path,
            command = listOf("sample.exe"),
            env = emptyMap(),
            desktopWidth = 1280,
            desktopHeight = 720,
            scale = "auto",
            dpi = 0,
            frameRate = "screen",
            logFile = paths.log("s1").path,
            recordFile = paths.currentSession.path,
            lockFile = paths.sessionLock.path,
            createdAt = 1_000L,
        )
    }

    private fun record(spec: SessionSpec, desktop: String? = "1280x720"): SessionRecord = SessionRecord(
        spec = spec,
        pid = 4242,
        startedAt = 1_000L,
        lastSeen = 16_000L,
        phase = SessionPhase.Running,
        desktop = desktop,
        pacing = PACING,
    )

    private fun uploadRequest(spec: SessionSpec): ShaderCacheSync.UploadRequest = ShaderCacheSync.UploadRequest(
        baseUrl = "https://cache.test",
        bucket = "vk",
        gameId = spec.gameId.orEmpty(),
        exeSha256 = "a".repeat(64),
        exeName = "Sample.exe",
        runtimeName = "test-runtime",
        cacheDirPath = paths.gameCache(spec.gameId.orEmpty()).path,
        logFilePath = spec.logFile,
    )

    private fun pe(): ByteArray {
        val buffer = ByteBuffer.allocate(0x200).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(0, 'M'.code.toByte()).put(1, 'Z'.code.toByte()).putInt(0x3c, 0x80)
        buffer.put(0x80, 'P'.code.toByte()).put(0x81, 'E'.code.toByte()).putShort(0x84, 0x8664.toShort())
        return buffer.array()
    }

    private companion object {
        const val PACING =
            "pacing frames=1500 windowS=25.0 avgFps=60.0 low1Fps=52.1 p50Ms=16.67 p95Ms=17.10 p99Ms=19.20 " +
                "jitterP95Ms=0.80 avgWatts=na powerSamples=0 onAc=true tempStartC=33.0 tempEndC=35.5"
    }
}
