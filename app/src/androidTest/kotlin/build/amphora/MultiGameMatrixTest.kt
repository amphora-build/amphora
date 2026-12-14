package build.amphora

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import build.amphora.sdk.AmphoraSdk
import build.amphora.sdk.engine.AddonResult
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.library.AddResult
import build.amphora.sdk.library.BuiltinTool
import build.amphora.sdk.session.EndedSession
import build.amphora.sdk.session.LaunchResult
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionPhase
import build.amphora.sdk.session.SessionState
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Multi-engine, multi-GPU physical device regression suite for Firebase Test Lab:
 * 1. Cave Story (`Doukutsu.exe`): 32-bit WoW64, DirectDraw -> WineD3D -> Zink + DirectSound.
 * 2. OpenRA (`RedAlert.exe`): 64-bit `.NET 6` (CoreCLR + `icu=` auto-override) + ANGLE/DXVK + OpenAL.
 * 3. Wine Mono `10.4.1` + stale-prefix rebuild registry replay: installs Mono, writes a game vendor
 *    registry key into `user.reg`, forces a stale prefix rebuild, and verifies both that the game
 *    registry key survived AND that Wine Mono cleanly re-registered (no MSI half-installed state).
 * 4. Consecutive non-host launches from `MainActivity`: verifies host task stays intact across
 *    back-to-back sessions without `hostActivity`.
 */
@RunWith(AndroidJUnit4::class)
class MultiGameMatrixTest {
    private lateinit var context: Context
    private lateinit var sdk: AmphoraSdk
    private lateinit var device: UiDevice
    private lateinit var outDir: File
    private lateinit var logsDir: File

    @Before
    fun setUp() {
        val inst = InstrumentationRegistry.getInstrumentation()
        context = inst.targetContext
        sdk = AmphoraSdk.get(context)
        device = UiDevice.getInstance(inst)
        val ext = context.getExternalFilesDir(null) ?: error("External files dir unavailable")
        outDir = File(ext, "ftl-out").apply { mkdirs() }
        logsDir = File(outDir, "logs").apply { mkdirs() }
    }

    @Test
    fun runMultiEngineAndRegistryRebuildMatrix() {
        val info = runBlocking { sdk.device() }
        val ext = context.getExternalFilesDir(null) ?: error("External files dir unavailable")

        // 1. Ensure official runtime is installed.
        val runtimeStartMs = SystemClock.elapsedRealtime()
        val runtimeErr =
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
        val runtimeInstallMs = SystemClock.elapsedRealtime() - runtimeStartMs
        assertNull("Runtime install failed: $runtimeErr", runtimeErr)

        val entries = mutableListOf<GameEntryReport>()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Thread.sleep(1_200L)

            // 2. Cave Story (32-bit WoW64 DDraw -> Zink)
            val caveZip = File(ext, "cavestory-x86.zip")
            assertTrue("Missing ${caveZip.path}", caveZip.isFile && caveZip.length() > 0L)
            val caveDir = File(context.filesDir, "games/cavestory")
            val caveExe = File(caveDir, "CaveStory/Doukutsu.exe")
            if (!caveExe.isFile) {
                caveDir.mkdirs()
                unzipTo(caveZip, caveDir)
            }
            assertTrue("Missing ${caveExe.path}", caveExe.isFile)
            entries +=
                runGameCase(
                    name = "cavestory-x86-ddraw",
                    exe = caveExe,
                    renderMs = 10_000L,
                    shotName = "01_cavestory.png",
                )

            // 3. OpenRA (64-bit .NET 6 + icu= + ANGLE/DXVK)
            val openRaZip = File(ext, "openra-x64.zip")
            assertTrue("Missing ${openRaZip.path}", openRaZip.isFile && openRaZip.length() > 0L)
            val openRaDir = File(context.filesDir, "games/openra")
            val openRaExe = File(openRaDir, "RedAlert.exe")
            if (!openRaExe.isFile) {
                openRaDir.mkdirs()
                unzipTo(openRaZip, openRaDir)
            }
            assertTrue("Missing ${openRaExe.path}", openRaExe.isFile)
            entries +=
                runGameCase(
                    name = "openra-x64-dotnet6",
                    exe = openRaExe,
                    renderMs = 15_000L,
                    shotName = "02_openra.png",
                )

            // 4. Wine Mono 10.4.1 + stale-prefix rebuild preserving game registry keys
            val monoRebuild = verifyMonoAndRegistryReplay()
            entries += monoRebuild

            // 5. Verify MainActivity survived consecutive non-host launches (no CLEAR_TASK destruction)
            var alive = false
            scenario.onActivity { alive = !it.isDestroyed && !it.isFinishing }
            assertTrue("MainActivity must remain alive after consecutive non-host launches", alive)
        }

        val report =
            MatrixReport(
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                device = Build.DEVICE,
                gpu = info.gpu,
                adreno = info.adreno,
                sdk = Build.VERSION.SDK_INT,
                runtimeName = sdk.recipe.runtime.name,
                runtimeInstallMs = runtimeInstallMs,
                entries = entries,
            )
        File(outDir, "multi-game-matrix.json").writeText(JSON.encodeToString(MatrixReport.serializer(), report))
        Log.i(TAG, "Multi-game report: $report")
        assertTrue("One or more matrix entries failed: $entries", entries.all { it.ok })
    }

    private fun runGameCase(
        name: String,
        exe: File,
        renderMs: Long,
        shotName: String,
        requirePresents: Boolean = true,
    ): GameEntryReport {
        val t0 = SystemClock.elapsedRealtime()
        return runBlocking {
            val collector = launch { sdk.sessions.state.collect {} }
            try {
                sdk.sessions.end()
                sdk.library.games.filterNotNull().first()
                val game =
                    when (val added = sdk.library.add(exe)) {
                        is AddResult.Added -> added.game
                        is AddResult.AlreadyAdded -> added.game
                        is AddResult.Rejected -> error("Add $name failed: ${added.reason}")
                    }
                val launchResult = sdk.sessions.launch(LaunchTarget.Play(game))
                if (launchResult !is LaunchResult.Started) {
                    return@runBlocking GameEntryReport(name = name, ok = false, detail = "launch: $launchResult")
                }
                val sid = launchResult.sessionId
                var reachedRunning = false
                val deadline = SystemClock.elapsedRealtime() + 60_000L
                while (SystemClock.elapsedRealtime() < deadline) {
                    val st = sdk.sessions.state.value
                    if (st is SessionState.Live && st.session.id == sid && st.session.phase == SessionPhase.Running) {
                        reachedRunning = true
                        break
                    }
                    if (st is SessionState.Idle && st.last?.id == sid) break
                    delay(250L)
                }

                if (reachedRunning) {
                    val liveLogFile = sdk.logs.file(sid)
                    // Wait for the real first 3D frame (`windowToFirst3d=`) instead of cutting off
                    // cold shader/JIT compilation at a fixed timer; break immediately on early exit.
                    if (requirePresents) {
                        val firstFrameDeadline = SystemClock.elapsedRealtime() + 60_000L
                        while (SystemClock.elapsedRealtime() < firstFrameDeadline) {
                            val st = sdk.sessions.state.value
                            if (st is SessionState.Idle && st.last?.id == sid) break
                            if (liveLogFile.isFile && liveLogFile.readText().contains("windowToFirst3d=")) break
                            delay(250L)
                        }
                    }
                    val sampleEnd = SystemClock.elapsedRealtime() + renderMs
                    while (SystemClock.elapsedRealtime() < sampleEnd) {
                        val st = sdk.sessions.state.value
                        if (st is SessionState.Idle && st.last?.id == sid) break
                        delay(250L)
                    }
                    if (sdk.sessions.state.value is SessionState.Live) {
                        device.takeScreenshot(File(outDir, shotName))
                    }
                }

                sdk.sessions.end()
                val ended: EndedSession? =
                    withTimeout(20_000L) {
                        (
                            sdk.sessions.state.first {
                                it is SessionState.Idle && it.last?.id == sid
                            } as SessionState.Idle
                            )
                            .last
                    }
                val logFile = sdk.logs.file(sid)
                val logText =
                    if (logFile.isFile) {
                        logFile.copyTo(File(logsDir, "$name-session.log"), overwrite = true)
                        logFile.readText()
                    } else {
                        ""
                    }
                val pacingLine = logText.lineSequence().lastOrNull { it.contains("amphora: pacing ") }.orEmpty()
                val frames = Regex("""frames=(\d+)""").find(pacingLine)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val presentsLine = logText.lineSequence().lastOrNull { it.contains("amphora: presents ") }.orEmpty()
                val presents =
                    Regex("""total=(\d+)""").find(presentsLine)?.groupValues?.get(1)?.toLongOrNull()
                        ?: frames.toLong()
                val avgFps =
                    Regex("""avgFps=([0-9.]+)""").find(pacingLine)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
                val p50Ms = Regex("""p50Ms=([0-9.]+)""").find(pacingLine)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
                val p99Ms = Regex("""p99Ms=([0-9.]+)""").find(pacingLine)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
                val jitterP95Ms =
                    Regex("""jitterP95Ms=([0-9.]+)""").find(pacingLine)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0

                val ok = reachedRunning && ended != null && ended.problem == null && (!requirePresents || presents > 0L)
                GameEntryReport(
                    name = name,
                    ok = ok,
                    wallMs = SystemClock.elapsedRealtime() - t0,
                    presents = presents,
                    frames = frames,
                    avgFps = avgFps,
                    p50Ms = p50Ms,
                    p99Ms = p99Ms,
                    jitterP95Ms = jitterP95Ms,
                    problem = ended?.problem?.javaClass?.simpleName,
                    detail =
                    if (ok) {
                        "running=$reachedRunning presents=$presents frames=$frames avgFps=$avgFps"
                    } else {
                        "reachedRunning=$reachedRunning presents=$presents problem=${ended?.problem}"
                    },
                )
            } finally {
                collector.cancel()
            }
        }
    }

    private fun verifyMonoAndRegistryReplay(): GameEntryReport {
        val t0 = SystemClock.elapsedRealtime()
        return runBlocking {
            val monoRes = withTimeout(300_000L) { sdk.mono.install() }
            assertTrue("Mono install failed: $monoRes", monoRes is AddonResult.Installed)

            // First launch in default prefix: initializes prefix + registers winemono-support.msi.
            sdk.sessions.end()
            val first = sdk.sessions.launch(LaunchTarget.Tool(BuiltinTool.Notepad))
            assertTrue("First tool launch failed: $first", first is LaunchResult.Started)
            delay(1_500L)
            sdk.sessions.end()

            val prefixDir = File(context.filesDir, "amphora/prefixes/default")
            val stampBefore = File(prefixDir, ".amphora/mono").takeIf { it.isFile }?.readText()?.trim().orEmpty()
            assertEquals("Expected clean Mono registration before rebuild", "10.4.1", stampBefore)

            // Inject a game vendor key into user.reg and mark prefix stale to simulate a recipe upgrade.
            val userReg = File(prefixDir, "user.reg")
            assertTrue("Missing ${userReg.path}", userReg.isFile)
            userReg.appendText(
                "\n[Software\\\\AmphoraTest\\\\RebuildProbe] 1733356800\n" +
                    "#time=1db46a0b0c0d0e0\n" +
                    "\"SaveSlot\"=\"slot-42\"\n" +
                    "\"Difficulty\"=dword:00000003\n",
            )
            val prefixRecord = File(prefixDir, ".amphora/prefix.json")
            assertTrue("Missing ${prefixRecord.path}", prefixRecord.isFile)
            val staleJson = prefixRecord.readText().replace(sdk.recipe.runtime.name, "amphora-wine-old-stale")
            prefixRecord.writeText(staleJson)

            // Second launch triggers automatic stale-prefix rebuild: must preserve AmphoraTest key
            // AND cleanly re-register Wine Mono without MSI half-installed conflict.
            val second = sdk.sessions.launch(LaunchTarget.Tool(BuiltinTool.Notepad))
            assertTrue("Post-rebuild tool launch failed: $second", second is LaunchResult.Started)
            delay(1_500L)
            sdk.sessions.end()

            val userRegAfter = userReg.readText()
            val preservedSlot = userRegAfter.contains("\"SaveSlot\"=\"slot-42\"")
            val preservedDiff = userRegAfter.contains("\"Difficulty\"=dword:00000003")
            val stampAfter = File(prefixDir, ".amphora/mono").takeIf { it.isFile }?.readText()?.trim().orEmpty()
            val mscorlibAfter = File(
                prefixDir,
                "drive_c/windows/Microsoft.NET/Framework/v4.0.30319/mscorlib.dll",
            ).isFile
            val monoLog = File(prefixDir, ".amphora/mono.log")
            if (monoLog.isFile) monoLog.copyTo(File(logsDir, "mono-post-rebuild.log"), overwrite = true)

            val ok = preservedSlot && preservedDiff && stampAfter == "10.4.1" && mscorlibAfter
            assertNotNull("stampAfter", stampAfter)
            GameEntryReport(
                name = "mono-and-registry-rebuild",
                ok = ok,
                wallMs = SystemClock.elapsedRealtime() - t0,
                detail =
                "preservedSlot=$preservedSlot preservedDiff=$preservedDiff " +
                    "stampAfter=$stampAfter mscorlib=$mscorlibAfter",
            )
        }
    }

    private fun unzipTo(zip: File, destDir: File) {
        val canonicalDest = destDir.canonicalFile
        ZipInputStream(zip.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val out = File(canonicalDest, entry.name).canonicalFile
                require(out.path.startsWith(canonicalDest.path + File.separator) || out == canonicalDest) {
                    "Zip entry escapes target: ${entry.name}"
                }
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    out.outputStream().buffered().use { zis.copyTo(it) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    @Serializable
    private data class GameEntryReport(
        val name: String,
        val ok: Boolean,
        val wallMs: Long = 0L,
        val presents: Long = 0L,
        val frames: Int = 0,
        val avgFps: Double = 0.0,
        val p50Ms: Double = 0.0,
        val p99Ms: Double = 0.0,
        val jitterP95Ms: Double = 0.0,
        val problem: String? = null,
        val detail: String = "",
    )

    @Serializable
    private data class MatrixReport(
        val manufacturer: String,
        val model: String,
        val device: String,
        val gpu: String?,
        val adreno: Int?,
        val sdk: Int,
        val runtimeName: String,
        val runtimeInstallMs: Long,
        val entries: List<GameEntryReport>,
    )

    companion object {
        private const val TAG = "MultiGameMatrixTest"
        private val JSON = Json { prettyPrint = true }
    }
}
