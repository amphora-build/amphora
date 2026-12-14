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
import build.amphora.sdk.session.EndedSession
import build.amphora.sdk.session.LaunchResult
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionPhase
import build.amphora.sdk.session.SessionProblem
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Second-wave multi-engine FTL regression suite:
 * 1. YARG v0.15.0 (`YARG.exe`): Unity 6 (`6000.3.5f2`) + MonoBleedingEdge + BASS + DX11 across GPUs.
 * 2. Classic osu! (`osu!install.exe`): 32-bit `.NET Framework 4.x` booted on on-demand Wine Mono `10.4.1`
 *    (COMPATIBILITY.md queue #1: verifies CLR boots without `MissingMono` / `Wine Mono is not installed`).
 */
@RunWith(AndroidJUnit4::class)
class UnityAndOsuMatrixTest {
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
    fun runYargUnity6AndOsuDotNet4() {
        val info = runBlocking { sdk.device() }
        val ext = context.getExternalFilesDir(null) ?: error("External files dir unavailable")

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

        val results = mutableListOf<TitleReport>()

        ActivityScenario.launch(MainActivity::class.java).use {
            Thread.sleep(1_200L)

            // 1. YARG v0.15.0 (Unity 6 DX11)
            val yargZip = File(ext, "yarg-x64.zip")
            assertTrue("Missing ${yargZip.path}", yargZip.isFile && yargZip.length() > 0L)
            val yargDir = File(context.filesDir, "games/yarg")
            val yargExe = File(yargDir, "YARG.exe")
            if (!yargExe.isFile) {
                yargDir.mkdirs()
                unzipTo(yargZip, yargDir)
            }
            assertTrue("Missing ${yargExe.path}", yargExe.isFile)
            results +=
                runTitle(
                    name = "yarg-unity6-dx11",
                    exe = yargExe,
                    renderMs = 20_000L,
                    shotName = "01_yarg.png",
                    requirePresents = true,
                )
            // Copy Unity Player.log if present so any early exit is diagnosable from FTL artifacts.
            File(context.filesDir, "amphora/prefixes")
                .walkTopDown()
                .filter { it.isFile && it.name.equals("Player.log", ignoreCase = true) }
                .forEachIndexed { idx, f -> f.copyTo(File(logsDir, "yarg-Player-$idx.log"), overwrite = true) }

            // 2. Classic osu! (32-bit .NET Framework 4.x) on Wine Mono 10.4.1
            val monoRes = runBlocking { withTimeout(300_000L) { sdk.mono.install() } }
            assertTrue("Wine Mono install failed: $monoRes", monoRes is AddonResult.Installed)
            val osuSrc = File(ext, "osu-install.exe")
            assertTrue("Missing ${osuSrc.path}", osuSrc.isFile && osuSrc.length() > 0L)
            val osuDir = File(context.filesDir, "games/osu").apply { mkdirs() }
            val osuExe = File(osuDir, "osu!install.exe")
            osuSrc.copyTo(osuExe, overwrite = true)
            val osuReport =
                runTitle(
                    name = "osu-dotnet4-mono",
                    exe = osuExe,
                    renderMs = 15_000L,
                    shotName = "02_osu_mono.png",
                    requirePresents = false,
                )
            results += osuReport
            assertNotEquals(
                "osu! must not hit MissingMono with Wine Mono 10.4.1 installed",
                "MissingMono",
                osuReport.problem,
            )
            assertFalse("osu! log must not report Wine Mono missing", osuReport.sawMissingMonoLog)
        }

        val report =
            SuiteReport(
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                device = Build.DEVICE,
                gpu = info.gpu,
                adreno = info.adreno,
                sdk = Build.VERSION.SDK_INT,
                runtimeName = sdk.recipe.runtime.name,
                runtimeInstallMs = runtimeInstallMs,
                titles = results,
            )
        File(outDir, "unity-osu-report.json").writeText(JSON.encodeToString(SuiteReport.serializer(), report))
        Log.i(TAG, "Unity + osu! report: $report")
        assertTrue("One or more titles failed: $results", results.all { it.ok })
    }

    private fun runTitle(
        name: String,
        exe: File,
        renderMs: Long,
        shotName: String,
        requirePresents: Boolean,
    ): TitleReport {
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
                val launched = sdk.sessions.launch(LaunchTarget.Play(game))
                if (launched !is LaunchResult.Started) {
                    return@runBlocking TitleReport(name = name, ok = false, detail = "launch: $launched")
                }
                val sid = launched.sessionId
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
                val sawMissingMono = logText.contains("Wine Mono is not installed", ignoreCase = true)
                val aliveSeconds = ended?.seconds ?: 0L
                val ok =
                    reachedRunning &&
                        ended != null &&
                        ended.problem == null &&
                        (!requirePresents || presents > 0L) &&
                        !sawMissingMono &&
                        (ended.problem != SessionProblem.MissingMono)
                TitleReport(
                    name = name,
                    ok = ok,
                    wallMs = SystemClock.elapsedRealtime() - t0,
                    aliveSeconds = aliveSeconds,
                    presents = presents,
                    frames = frames,
                    avgFps = avgFps,
                    p50Ms = p50Ms,
                    p99Ms = p99Ms,
                    sawMissingMonoLog = sawMissingMono,
                    problem = ended?.problem?.toString(),
                    detail =
                    "running=$reachedRunning aliveS=$aliveSeconds presents=$presents " +
                        "frames=$frames avgFps=$avgFps",
                )
            } finally {
                collector.cancel()
            }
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
    private data class TitleReport(
        val name: String,
        val ok: Boolean,
        val wallMs: Long = 0L,
        val aliveSeconds: Long = 0L,
        val presents: Long = 0L,
        val frames: Int = 0,
        val avgFps: Double = 0.0,
        val p50Ms: Double = 0.0,
        val p99Ms: Double = 0.0,
        val sawMissingMonoLog: Boolean = false,
        val problem: String? = null,
        val detail: String = "",
    )

    @Serializable
    private data class SuiteReport(
        val manufacturer: String,
        val model: String,
        val device: String,
        val gpu: String?,
        val adreno: Int?,
        val sdk: Int,
        val runtimeName: String,
        val runtimeInstallMs: Long,
        val titles: List<TitleReport>,
    )

    companion object {
        private const val TAG = "UnityAndOsuMatrixTest"
        private val JSON = Json { prettyPrint = true }
    }
}
