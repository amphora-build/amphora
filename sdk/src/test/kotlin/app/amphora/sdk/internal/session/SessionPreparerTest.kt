package app.amphora.sdk.internal.session

import app.amphora.sdk.container.PrefixStore
import app.amphora.sdk.engine.Component
import app.amphora.sdk.engine.FossilizeInfo
import app.amphora.sdk.engine.InstalledRuntime
import app.amphora.sdk.engine.MesaInfo
import app.amphora.sdk.engine.Recipe
import app.amphora.sdk.engine.RuntimeArtifact
import app.amphora.sdk.engine.RuntimeManifest
import app.amphora.sdk.engine.WineInfo
import app.amphora.sdk.internal.AmphoraPaths
import app.amphora.sdk.internal.container.PrefixInitializer
import app.amphora.sdk.library.BuiltinTool
import app.amphora.sdk.library.Game
import app.amphora.sdk.library.PeArch
import app.amphora.sdk.logs.LogStore
import app.amphora.sdk.session.LaunchStep
import app.amphora.sdk.session.LaunchTarget
import app.amphora.sdk.settings.SettingsRepository
import app.amphora.sdk.settings.SettingsStore
import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionPreparerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var paths: AmphoraPaths
    private lateinit var recipe: Recipe
    private lateinit var planner: SessionPlanner
    private lateinit var prefixes: PrefixStore
    private lateinit var logs: LogStore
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
            )
        prefixes =
            PrefixStore(
                paths = paths,
                recipe = recipe,
                io = Dispatchers.IO,
                initializer =
                PrefixInitializer { prefix, _, _ ->
                    File(prefix, "dosdevices").mkdirs()
                    File(prefix, "drive_c/windows/system32").mkdirs()
                    File(prefix, "drive_c/users/steamuser").mkdirs()
                    File(prefix, "system.reg").writeText("WINE REGISTRY Version 2\n")
                },
                freeSpace = { 10L shl 30 },
            )
        val settings = SettingsRepository(SettingsStore(paths, Dispatchers.IO), recipe)
        planner = SessionPlanner(paths, recipe, prefixes, settings) { ScreenSize(1904, 3040) }
        logs = LogStore(null, paths, Dispatchers.IO)
        installed = fakeRuntime()
    }

    @Test
    fun `prepare reports prefix and shader steps in order`() = runTest {
        val steps = mutableListOf<LaunchStep>()
        val preparer =
            preparer(
                syncShaderCache = { _, _, _, onStart, _ ->
                    onStart()
                    ShaderCacheSync.SyncOutcome("downloaded", bucket = "dxvk3-vkd3d3")
                },
                replayFossilize = { _, _, _, onStart ->
                    onStart()
                    FossilizeReplayer.ReplayOutcome(ran = true, replayedFiles = 1)
                },
            )
        preparer.prepare(LaunchTarget.Play(game())) { steps += it }
        assertEquals(
            listOf(LaunchStep.Template, LaunchStep.Prefix, LaunchStep.Shaders, LaunchStep.Shaders),
            steps,
        )
    }

    @Test
    fun `prepare writes the shader sync and replay outcomes to the session log`() = runTest {
        val preparer =
            preparer(
                syncShaderCache = { _, _, _, _, _ ->
                    ShaderCacheSync.SyncOutcome(
                        "downloaded",
                        bucket = "dxvk3-vkd3d3",
                        downloaded = true,
                        bytes = 4096,
                        sha256 = "abcdef0123456789",
                        durationMs = 42,
                    )
                },
                replayFossilize = { _, _, _, _ ->
                    FossilizeReplayer.ReplayOutcome(
                        ran = true,
                        replayedFiles = 2,
                        exitCode = 0,
                        completed = 7,
                        total = 9,
                        durationMs = 12,
                    )
                },
            )
        val prepared = preparer.prepare(LaunchTarget.Play(game()))
        val lines = File(prepared.spec.logFile).readLines()
        val mode = prepared.config.shaderCloud
        assertTrue(
            "amphora: shader-cache sync: mode=$mode bucket=dxvk3-vkd3d3 status=downloaded " +
                "bytes=4096 sha=abcdef012345 42ms" in lines,
        )
        assertTrue("amphora: fossilize-replay: files=2 exit=0 progress=7/9 12ms" in lines)
    }

    @Test
    fun `shader sync and replay outcomes never fail the launch`() = runTest {
        val preparer =
            preparer(
                syncShaderCache = { _, _, _, _, _ -> ShaderCacheSync.SyncOutcome("error", durationMs = 5) },
                replayFossilize = { _, _, _, _ ->
                    FossilizeReplayer.ReplayOutcome(ran = false, reason = "missing binary")
                },
            )
        val prepared = preparer.prepare(LaunchTarget.Play(game()))
        assertTrue(prepared.spec.id.isNotEmpty())
        val lines = File(prepared.spec.logFile).readLines()
        assertTrue(
            lines.any { it.startsWith("amphora: shader-cache sync: mode=") && it.contains("status=error") },
        )
        assertTrue("amphora: fossilize-replay: skipped (missing binary)" in lines)
    }

    @Test
    fun `prepare skips shader stages for built-in tools`() = runTest {
        var syncs = 0
        var replays = 0
        var cancelled = 0
        val preparer =
            preparer(
                cancelUploadJob = { cancelled++ },
                syncShaderCache = { _, _, _, _, _ ->
                    syncs++
                    ShaderCacheSync.SyncOutcome("off")
                },
                replayFossilize = { _, _, _, _ ->
                    replays++
                    FossilizeReplayer.ReplayOutcome(ran = false, reason = "x")
                },
            )
        val prepared = preparer.prepare(LaunchTarget.Tool(BuiltinTool.Notepad))
        assertEquals(0, cancelled)
        assertEquals(0, syncs)
        assertEquals(0, replays)
        val text = File(prepared.spec.logFile).readText()
        assertFalse(text.contains("shader-cache sync"))
        assertFalse(text.contains("fossilize-replay"))
    }

    @Test
    fun `prepare exports the read-only fossilize pool into the session env`() = runTest {
        val pool = FossilizeReplayer.poolDir(paths.gameCache("cool")).apply { mkdirs() }
        val foz = File(pool, "local.foz").apply { writeBytes(ByteArray(128)) }
        val prepared = preparer().prepare(LaunchTarget.Play(game()))
        assertTrue("plan must record shaders", prepared.spec.env.containsKey("FOSSILIZE_DUMP_PATH"))
        assertEquals(foz.path, prepared.spec.env["FOSSILIZE_DUMP_PATH_READ_ONLY"])
    }

    @Test
    fun `prepare cancels a pending upload job for the game being launched`() = runTest {
        val cancelled = mutableListOf<String>()
        val preparer = preparer(cancelUploadJob = { cancelled += it.id })
        preparer.prepare(LaunchTarget.Play(game()))
        assertEquals(listOf("cool"), cancelled)
    }

    @Test
    fun `prepare fails when the runtime is gone`() = runTest {
        try {
            preparer(installedRuntime = { null }).prepare(LaunchTarget.Tool(BuiltinTool.Notepad))
            fail("expected IOException")
        } catch (e: IOException) {
            assertEquals("Runtime was removed", e.message)
        }
    }

    @Test
    fun `prepare propagates cancellation`() = runTest {
        val cancelled = Job().apply { cancel() }
        try {
            preparer(io = cancelled).prepare(LaunchTarget.Tool(BuiltinTool.Notepad))
            fail("expected CancellationException")
        } catch (_: CancellationException) {
        }
    }

    @Test
    fun `real sync and replay paths produce deterministic skipped lines`() = runTest {
        val preparer = SessionPreparer(
            context = null,
            paths = paths,
            planner = planner,
            prefixes = prefixes,
            logs = logs,
            io = Dispatchers.IO,
            recipe = recipe,
            installedRuntime = { installed },
        )
        val prepared = preparer.prepare(LaunchTarget.Play(game()))
        val mode = prepared.config.shaderCloud
        val lines = File(prepared.spec.logFile).readLines()
        // No shaderCacheUrl in the recipe and an empty pool: both stages report cleanly, launch continues.
        assertTrue(
            lines.any {
                it.startsWith("amphora: shader-cache sync: mode=$mode") && it.contains("status=no_url")
            },
        )
        assertTrue("amphora: fossilize-replay: skipped (up to date)" in lines)
    }

    private fun preparer(
        io: CoroutineContext = Dispatchers.IO,
        installedRuntime: () -> InstalledRuntime? = { installed },
        cancelUploadJob: (Game) -> Unit = {},
        syncShaderCache: (Plan, InstalledRuntime, Game, () -> Unit, () -> Boolean) -> ShaderCacheSync.SyncOutcome =
            { _, _, _, _, _ -> ShaderCacheSync.SyncOutcome("off") },
        replayFossilize: (InstalledRuntime, File, Map<String, String>, () -> Unit) -> FossilizeReplayer.ReplayOutcome =
            { _, _, _, _ -> FossilizeReplayer.ReplayOutcome(ran = false, reason = "no fossilize") },
    ) = SessionPreparer(
        context = null,
        paths = paths,
        planner = planner,
        prefixes = prefixes,
        logs = logs,
        io = io,
        recipe = recipe,
        installedRuntime = installedRuntime,
        cancelUploadJob = cancelUploadJob,
        syncShaderCache = syncShaderCache,
        replayFossilize = replayFossilize,
    )

    private fun fakeRuntime(): InstalledRuntime {
        val dir = temp.newFolder("runtime")
        File(dir, "lib/libVkLayer_fossilize.so").apply {
            parentFile?.mkdirs()
            writeText("layer")
        }
        File(dir, "lib/hw/vulkan.turnip.so").apply {
            parentFile?.mkdirs()
            writeText("hal")
        }
        File(dir, "bin/fossilize-replay").apply {
            parentFile?.mkdirs()
            writeText("replay")
        }
        return InstalledRuntime(
            manifest =
            RuntimeManifest(
                format = RuntimeManifest.FORMAT,
                name = "test-runtime",
                abi = "arm64-v8a",
                minSdk = 30,
                wine = WineInfo("11.0", "deadbeef", "wine-11.0", listOf("aarch64")),
                mesa = MesaInfo(version = "25.0", vulkanDriver = "lib/hw/vulkan.turnip.so"),
                fossilize = FossilizeInfo(commit = "abc"),
                loader = "lib/wine/aarch64-unix/wine",
                server = "bin/wineserver",
                libraryPath = listOf("lib"),
                files = 3,
                bytes = 3,
            ),
            dir = dir,
        )
    }

    private fun game(id: String = "cool"): Game {
        val exe = File(temp.newFolder("game-$id"), "Cool.exe").apply { writeBytes(ByteArray(16)) }
        return Game(
            id = id,
            title = "Cool Game",
            exePath = exe.path,
            exeSha256 = "a".repeat(64),
            exeSize = exe.length(),
            arch = PeArch.Arm64ec,
            addedAt = 1L,
        )
    }
}
