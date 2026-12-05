package build.amphora

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import build.amphora.sdk.AmphoraSdk
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.library.AddResult
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchResult
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionState
import build.amphora.sdk.settings.SettingsCatalog
import java.io.File
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Power draw and 3D frame-interval pacing of Unigine Heaven 4.0 (DX11) across frame-rate caps,
 * on Firebase Test Lab physical devices (`tools/device/ftl-matrix.sh --pacing`).
 *
 * Runs only with the instrumentation argument `ftlPacing=1`, so default `CloudMatrixTest` runs stay
 * fast. Installs the pinned runtime (GCS sideload when staged, else the recipe URL), unzips the
 * staged `heaven.zip`, warms the shader caches with one uncapped run, then runs Heaven at
 * `display.frameRate` = 60, 45, 30 and (if the time budget allows) `game`. Each run holds the
 * benchmark's steady state for the SDK's 25 s pacing window after `heaven.world` has loaded, ends
 * the session, and parses the `amphora: pacing ...` line the SDK writes into the session log
 * (native swapchain present timestamps + `BatteryManager` samples).
 *
 * Writes `pacing-summary.json` and `pacing-report.md` to `files/ftl-out/`, which `ftl-matrix.sh`
 * pulls. Uses only the public `:sdk` API.
 */
@RunWith(AndroidJUnit4::class)
class PowerPacingTest {
    private lateinit var context: Context
    private lateinit var device: UiDevice
    private lateinit var sdk: AmphoraSdk
    private lateinit var outDir: File
    private lateinit var logsDir: File
    private lateinit var heavenDir: File
    private var extraEnv: String? = null
    private var quality = DEFAULT_QUALITY

    @Before
    fun setUp() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("PowerPacingTest runs only with ftlPacing=1", args.getString("ftlPacing") == "1")
        val inst = InstrumentationRegistry.getInstrumentation()
        context = inst.targetContext
        device = UiDevice.getInstance(inst)
        sdk = AmphoraSdk.get(context)
        val ext = context.getExternalFilesDir(null) ?: error("External files dir unavailable")
        outDir = File(ext, "ftl-out").apply { mkdirs() }
        logsDir = File(outDir, "logs").apply { mkdirs() }
        heavenDir = File(context.filesDir, "bench/heaven")
        quality = args.getString("ftlPacingQuality")?.uppercase(Locale.US)?.takeIf { it in QUALITIES }
            ?: DEFAULT_QUALITY
        extraEnv =
            buildList {
                args.getString("ftlTuDebug")?.replace('+', ',')?.takeIf { it.isNotBlank() }?.let {
                    add("TU_DEBUG=$it")
                }
                args.getString("ftlFdFeatures")
                    ?.replace('+', ',')
                    ?.replace(':', '=')
                    ?.takeIf { it.isNotBlank() }
                    ?.let { add("FD_DEV_FEATURES=$it") }
            }.joinToString("\n").ifEmpty { null }
    }

    @Test
    fun measurePowerAndFramePacingAcrossCaps() {
        val testStart = SystemClock.elapsedRealtime()
        val budgetMs =
            (InstrumentationRegistry.getArguments().getString("ftlPacingBudgetSec")?.toLongOrNull() ?: BUDGET_S) *
                1_000L
        val info = runBlocking { sdk.device() }
        val runtimeError = installRuntime()
        val exe = File(heavenDir, "bin/Heaven.exe")
        val stageError = runtimeError ?: stageHeaven(exe)

        var warmup: CapRun? = null
        val runs = mutableListOf<CapRun>()
        if (stageError == null) {
            launchMainActivity {
                val game =
                    runBlocking {
                        sdk.sessions.end()
                        sdk.library.games.filterNotNull().first()
                        when (val added = sdk.library.add(exe)) {
                            is AddResult.Added -> added.game
                            is AddResult.AlreadyAdded -> added.game
                            is AddResult.Rejected -> error("Add Heaven failed: ${added.reason}")
                        }
                    }
                warmup =
                    runCap(
                        label = "warmup",
                        cap = "game",
                        game = game,
                        worldLoadTimeoutMs = WARMUP_WORLD_LOAD_TIMEOUT_MS,
                        holdMs = WARMUP_RENDER_MS,
                    )
                var estimateMs = DEFAULT_CAP_ESTIMATE_MS
                for (cap in CAPS) {
                    val elapsed = SystemClock.elapsedRealtime() - testStart
                    if (elapsed + estimateMs > budgetMs) {
                        runs +=
                            CapRun(
                                label = "cap-$cap",
                                cap = cap,
                                targetFps = cap.toIntOrNull(),
                                status = "SKIP",
                                detail = "time budget: ${elapsed / 1000}s elapsed + ~${estimateMs / 1000}s > " +
                                    "${budgetMs / 1000}s",
                            )
                        continue
                    }
                    val run =
                        runCap(
                            label = "cap-$cap",
                            cap = cap,
                            game = game,
                            worldLoadTimeoutMs = CAP_WORLD_LOAD_TIMEOUT_MS,
                            holdMs = SETTLE_MS + WINDOW_MS + SNAPSHOT_SLACK_MS,
                        )
                    runs += run
                    estimateMs = maxOf(estimateMs, run.wallMs)
                }
            }
        }

        val report =
            PacingReport(
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                device = Build.DEVICE,
                sdk = Build.VERSION.SDK_INT,
                gpu = info.gpu,
                adreno = info.adreno,
                displayRefreshHz = displayRefreshHz(),
                supportedRefreshHz = supportedRefreshHz(),
                recipeId = sdk.recipe.id,
                runtimeName = sdk.recipe.runtime.name,
                heavenQuality = quality,
                extraEnv = extraEnv?.replace('\n', ' '),
                windowS = WINDOW_MS / 1000,
                budgetS = budgetMs / 1000,
                totalWallMs = SystemClock.elapsedRealtime() - testStart,
                error = stageError,
                warmup = warmup,
                runs = runs,
            )
        File(outDir, "pacing-summary.json").writeText(JSON.encodeToString(PacingReport.serializer(), report))
        val markdown = renderMarkdown(report)
        File(outDir, "pacing-report.md").writeText(markdown)
        markdown.lineSequence().forEach { Log.i(TAG, it) }

        assertTrue("Setup failed: $stageError", stageError == null)
        val failed = runs.filter { it.status == "FAIL" }
        assertTrue(
            "Pacing runs failed: ${failed.joinToString("; ") { "${it.label}: ${it.detail}" }}",
            failed.isEmpty() && runs.any { it.status == "PASS" },
        )
    }

    private fun installRuntime(): String? = runBlocking {
        sdk.runtime.refresh()
        val initial = sdk.runtime.state.first { it !is RuntimeState.Checking }
        if (initial !is RuntimeState.Ready) {
            sdk.runtime.install()
            val finalState =
                withTimeout(RUNTIME_INSTALL_TIMEOUT_MS) {
                    sdk.runtime.state.first { it is RuntimeState.Ready || it is RuntimeState.Failed }
                }
            if (finalState is RuntimeState.Failed) return@runBlocking "runtime install failed: ${finalState.error}"
        }
        val verify = sdk.runtime.verify()
        if (verify.ok) null else "runtime verify failed: ${verify.detail}"
    }

    private fun stageHeaven(exe: File): String? {
        val zip = File(context.getExternalFilesDir(null), "heaven.zip")
        if (!exe.isFile) {
            if (!zip.isFile || zip.length() == 0L) return "missing heaven.zip at ${zip.path}"
            Log.i(TAG, "Unzipping ${zip.path} (${zip.length()} B) -> ${heavenDir.path}")
            heavenDir.mkdirs()
            unzipTo(zip, heavenDir)
        }
        return if (exe.isFile) null else "bin/Heaven.exe missing after unzip"
    }

    private fun runCap(label: String, cap: String, game: Game, worldLoadTimeoutMs: Long, holdMs: Long): CapRun {
        val t0 = SystemClock.elapsedRealtime()
        val logHtml = File(heavenDir, "bin/log.html").apply { delete() }
        val heavenArgs =
            "-data_path ../ -engine_config ../data/heaven_4.0.cfg -system_script heaven/unigine.cpp " +
                "-video_app direct3d11 -video_mode -1 -video_width 1280 -video_height 720 -video_fullscreen 1 " +
                "-sound_app openal -extern_define \",RELEASE,LANGUAGE_EN,QUALITY_$quality,TESSELLATION_DISABLED\""
        val base = CapRun(label = label, cap = cap, targetFps = cap.toIntOrNull(), status = "FAIL")
        val thermalBefore = thermalStatus()
        return runBlocking {
            var sessionId: String? = null
            // Keep SessionController's WhileSubscribed ticker active while SessionActivity covers MainActivity.
            val watcher = launch { sdk.sessions.state.collect {} }
            try {
                sdk.sessions.end()
                sdk.settings.resetGame(game)
                sdk.settings.setGame(game, SettingsCatalog.ARGS, heavenArgs)?.let { error("args: $it") }
                sdk.settings.setGame(game, SettingsCatalog.HUD, "off")?.let { error("hud: $it") }
                sdk.settings.setGame(game, SettingsCatalog.SHADER_CLOUD, "off")?.let { error("shaderCloud: $it") }
                sdk.settings.setGame(game, FRAME_RATE, cap)?.let { error("frameRate: $it") }
                extraEnv?.let { env -> sdk.settings.setGame(game, SettingsCatalog.ENV, env)?.let { error("env: $it") } }

                when (val launched = sdk.sessions.launch(LaunchTarget.Play(game))) {
                    is LaunchResult.Started -> sessionId = launched.sessionId
                    else -> return@runBlocking base.copy(wallMs = elapsed(t0), detail = "launch: $launched")
                }

                var sawLive = false
                fun ended(): Boolean {
                    val st = sdk.sessions.state.value
                    if (st is SessionState.Live && st.session.id == sessionId) sawLive = true
                    return st is SessionState.Idle && (sawLive || st.last?.id == sessionId)
                }

                val loadDeadline = SystemClock.elapsedRealtime() + worldLoadTimeoutMs
                var worldLoadedAt = 0L
                while (SystemClock.elapsedRealtime() < loadDeadline && !ended()) {
                    val html = if (logHtml.isFile) runCatching { logHtml.readText() }.getOrDefault("") else ""
                    if (html.contains(WORLD_LOADED)) {
                        worldLoadedAt = SystemClock.elapsedRealtime()
                        break
                    }
                    delay(POLL_MS)
                }
                if (worldLoadedAt == 0L) {
                    val why = if (ended()) "session ended before world load" else "world load timeout"
                    return@runBlocking base.copy(wallMs = elapsed(t0), detail = why)
                }

                val holdEnd = worldLoadedAt + holdMs
                var shot = false
                var exitedEarly = false
                while (SystemClock.elapsedRealtime() < holdEnd) {
                    if (ended()) {
                        exitedEarly = true
                        break
                    }
                    if (!shot && SystemClock.elapsedRealtime() - worldLoadedAt >= holdMs / 2) {
                        shot = true
                        device.takeScreenshot(File(outDir, "pacing-$label.png"))
                    }
                    delay(POLL_MS)
                }
                val thermalAfter = thermalStatus()
                sdk.sessions.end()

                val line = awaitPacingLine(sessionId)
                val html = if (logHtml.isFile) logHtml.readText() else ""
                if (html.isNotEmpty()) File(logsDir, "pacing-$label-heaven.html").writeText(html)
                val worldLoadMs = WORLD_LOAD_MS.find(html)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
                val fields = line?.let(::parsePacing).orEmpty()
                val run =
                    base.copy(
                        wallMs = elapsed(t0),
                        worldLoadMs = worldLoadMs,
                        thermalBefore = thermalBefore,
                        thermalAfter = thermalAfter,
                        batteryLevel = batteryLevel(),
                        pacingLine = line.orEmpty(),
                        frames = fields["frames"]?.toIntOrNull() ?: 0,
                        windowS = fields.float("windowS"),
                        avgFps = fields.float("avgFps"),
                        low1Fps = fields.float("low1Fps"),
                        p50Ms = fields.float("p50Ms"),
                        p95Ms = fields.float("p95Ms"),
                        p99Ms = fields.float("p99Ms"),
                        jitterP95Ms = fields.float("jitterP95Ms"),
                        avgWatts = fields.float("avgWatts"),
                        powerSamples = fields["powerSamples"]?.toIntOrNull() ?: 0,
                        onAc = fields["onAc"] == "true",
                        tempStartC = fields.float("tempStartC"),
                        tempEndC = fields.float("tempEndC"),
                    )
                when {
                    exitedEarly -> run.copy(detail = "session ended during steady state")
                    line == null -> run.copy(detail = "no 'amphora: pacing' line in session log")
                    else -> run.copy(status = "PASS", detail = assess(run))
                }
            } catch (e: Exception) {
                base.copy(wallMs = elapsed(t0), detail = "${e.javaClass.simpleName}: ${e.message}")
            } finally {
                runCatching { sdk.sessions.end() }
                watcher.cancel()
                sessionId?.let { id ->
                    runCatching {
                        val src = sdk.logs.file(id)
                        if (src.isFile) src.copyTo(File(logsDir, "pacing-$label-session.log"), overwrite = true)
                    }
                }
                delay(500L)
            }
        }.also { Log.i(TAG, "[${it.label}] ${it.status} ${it.wallMs / 1000}s ${it.pacingLine} | ${it.detail}") }
    }

    /** The app process writes the line when it finalizes the ended session; give housekeeping a moment. */
    private suspend fun awaitPacingLine(sessionId: String?): String? {
        val id = sessionId ?: return null
        val deadline = SystemClock.elapsedRealtime() + PACING_LINE_TIMEOUT_MS
        while (true) {
            val file = sdk.logs.file(id)
            val line =
                if (file.isFile) {
                    file.useLines { lines -> lines.lastOrNull { it.startsWith(PACING_PREFIX) } }
                } else {
                    null
                }
            if (line != null || SystemClock.elapsedRealtime() >= deadline) return line?.trim()
            delay(POLL_MS)
        }
    }

    private fun parsePacing(line: String): Map<String, String> = line.removePrefix(PACING_PREFIX)
        .split(' ')
        .mapNotNull { token -> token.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }
        .toMap()

    private fun Map<String, String>.float(key: String): Float? = this[key]?.toFloatOrNull()

    /** One-word pacing verdict for a run, against the cap's target interval. */
    private fun assess(run: CapRun): String {
        val target = run.targetFps ?: return "uncapped"
        val avg = run.avgFps ?: return "no data"
        val expectedMs = 1000f / target
        return when {
            avg < target * ON_TARGET_RATIO -> "below cap (GPU/CPU bound)"
            (run.p99Ms ?: 0f) > expectedMs * IRREGULAR_P99_RATIO ||
                (run.jitterP95Ms ?: 0f) > expectedMs * IRREGULAR_JITTER_RATIO -> "on cap, irregular pacing"
            else -> "on cap, steady"
        }
    }

    private fun renderMarkdown(r: PacingReport): String = buildString {
        appendLine("# Power & frame pacing: ${r.manufacturer} ${r.model} (${r.device}), API ${r.sdk}")
        appendLine()
        appendLine(
            "- GPU: ${r.gpu ?: "unknown"} · display ${fmt(r.displayRefreshHz, 0)} Hz (modes: ${r.supportedRefreshHz})",
        )
        appendLine("- Runtime: ${r.runtimeName} (recipe ${r.recipeId})")
        appendLine(
            "- Heaven 4.0 DX11 1280x720 QUALITY_${r.heavenQuality} TESSELLATION_DISABLED · HUD off · " +
                "steady-state window ${r.windowS}s · budget ${r.budgetS}s · wall ${r.totalWallMs / 1000}s",
        )
        r.extraEnv?.let { appendLine("- Extra env: `$it`") }
        r.error?.let { appendLine("- **Setup error:** $it") }
        r.warmup?.let { appendLine("- Shader warm-up: ${it.status}, world load ${it.worldLoadMs} ms, ${it.detail}") }
        appendLine()
        appendLine(
            "| Cap | Status | Frames | Avg FPS | 1% low | p50 ms | p95 ms | p99 ms | Jitter p95 ms | " +
                "Watts | Temp °C | AC | Thermal | Verdict |",
        )
        appendLine("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|")
        for (run in r.runs) {
            appendLine(
                "| ${run.cap} | ${run.status} | ${run.frames} | ${fmt(run.avgFps, 1)} | ${fmt(run.low1Fps, 1)} | " +
                    "${fmt(run.p50Ms, 2)} | ${fmt(run.p95Ms, 2)} | ${fmt(run.p99Ms, 2)} | " +
                    "${fmt(run.jitterP95Ms, 2)} | ${fmt(run.avgWatts, 2)} (${run.powerSamples}) | " +
                    "${fmt(run.tempStartC, 1)} → ${fmt(run.tempEndC, 1)} | ${if (run.onAc) "yes" else "no"} | " +
                    "${run.thermalBefore} → ${run.thermalAfter} | ${run.detail} |",
            )
        }
        appendLine()
        val capped = r.runs.filter { it.status == "PASS" && it.targetFps != null }
        val irregular = capped.filter { it.detail == "on cap, irregular pacing" }
        appendLine(
            "**setFrameTimeline signal:** ${irregular.size} of ${capped.size} capped run(s) hold the cap but pace " +
                "irregularly (p99 > ${IRREGULAR_P99_RATIO}x or jitter p95 > ${IRREGULAR_JITTER_RATIO}x the target " +
                "interval)" + if (irregular.isEmpty()) "." else ": ${irregular.joinToString { it.cap }}.",
        )
        if (r.runs.any { it.onAc && it.avgWatts == null }) {
            appendLine()
            appendLine(
                "Power is `na` while the device is on external power: BatteryManager current is net of " +
                    "charging, so FTL's USB-powered devices report temperature only. Measure watts unplugged.",
            )
        }
    }

    private fun fmt(value: Float?, decimals: Int): String =
        value?.let { String.format(Locale.US, "%.${decimals}f", it) } ?: "na"

    private fun displayRefreshHz(): Float? =
        context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate

    private fun supportedRefreshHz(): String =
        context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            ?.supportedModes
            ?.map { it.refreshRate.toInt() }
            ?.distinct()
            ?.sorted()
            ?.joinToString("/")
            .orEmpty()

    private fun thermalStatus(): Int = context.getSystemService(PowerManager::class.java)?.currentThermalStatus ?: -1

    private fun batteryLevel(): Int? {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level >= 0 && scale > 0) level * 100 / scale else null
    }

    private fun launchMainActivity(block: () -> Unit) {
        // Shell `am start` (uid 2000) so OEM background-start guards cannot block the first activity start.
        val out =
            device.executeShellCommand(
                "am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " +
                    "-f 0x10008000 -n ${context.packageName}/${MainActivity::class.java.name}",
            )
        check(device.wait(Until.hasObject(By.pkg(context.packageName).depth(0)), 15_000L)) {
            "MainActivity did not reach foreground within 15s (am start output: $out)"
        }
        try {
            block()
        } finally {
            device.pressHome()
        }
    }

    private fun unzipTo(zipFile: File, targetDir: File) {
        val canonicalTarget = targetDir.canonicalPath + File.separator
        val buffer = ByteArray(64 * 1024)
        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val outFile = File(targetDir, entry.name)
                check(outFile.canonicalPath.startsWith(canonicalTarget)) { "Zip path traversal: ${entry.name}" }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { out ->
                        while (true) {
                            val n = zis.read(buffer)
                            if (n <= 0) break
                            out.write(buffer, 0, n)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun elapsed(t0: Long): Long = SystemClock.elapsedRealtime() - t0

    @Serializable
    private data class CapRun(
        val label: String,
        val cap: String,
        val targetFps: Int?,
        val status: String,
        val detail: String = "",
        val wallMs: Long = 0L,
        val worldLoadMs: Long = -1L,
        val thermalBefore: Int = -1,
        val thermalAfter: Int = -1,
        val batteryLevel: Int? = null,
        val pacingLine: String = "",
        val frames: Int = 0,
        val windowS: Float? = null,
        val avgFps: Float? = null,
        val low1Fps: Float? = null,
        val p50Ms: Float? = null,
        val p95Ms: Float? = null,
        val p99Ms: Float? = null,
        val jitterP95Ms: Float? = null,
        val avgWatts: Float? = null,
        val powerSamples: Int = 0,
        val onAc: Boolean = false,
        val tempStartC: Float? = null,
        val tempEndC: Float? = null,
    )

    @Serializable
    private data class PacingReport(
        val manufacturer: String,
        val model: String,
        val device: String,
        val sdk: Int,
        val gpu: String?,
        val adreno: Int?,
        val displayRefreshHz: Float?,
        val supportedRefreshHz: String,
        val recipeId: String,
        val runtimeName: String,
        val heavenQuality: String,
        val extraEnv: String?,
        val windowS: Long,
        val budgetS: Long,
        val totalWallMs: Long,
        val error: String?,
        val warmup: CapRun?,
        val runs: List<CapRun>,
    )

    private companion object {
        const val TAG = "AmphoraPowerPacing"
        const val FRAME_RATE = "display.frameRate"
        const val PACING_PREFIX = "amphora: pacing "
        const val WORLD_LOADED = """Loading "heaven/heaven.world""""
        val WORLD_LOAD_MS = Regex("""Loading "heaven/heaven\.world"\s+(\d+)ms""")
        val CAPS = listOf("60", "45", "30", "game")
        val QUALITIES = setOf("LOW", "MEDIUM", "HIGH", "ULTRA")
        const val DEFAULT_QUALITY = "LOW"

        /** Of FTL's default 15 min timeout; the rest covers APK install, artifact pull and teardown. */
        const val BUDGET_S = 780L
        const val RUNTIME_INSTALL_TIMEOUT_MS = 300_000L
        const val WARMUP_WORLD_LOAD_TIMEOUT_MS = 180_000L
        const val WARMUP_RENDER_MS = 15_000L
        const val CAP_WORLD_LOAD_TIMEOUT_MS = 120_000L

        /** Matches FramePacingTracker.DEFAULT_WINDOW_NS: the SDK summarizes the last 25 s of presents. */
        const val WINDOW_MS = 25_000L
        const val SETTLE_MS = 4_000L

        /** The session record (and its pacing snapshot) is rewritten every 5 s heartbeat. */
        const val SNAPSHOT_SLACK_MS = 6_000L
        const val DEFAULT_CAP_ESTIMATE_MS = 90_000L
        const val PACING_LINE_TIMEOUT_MS = 8_000L
        const val POLL_MS = 250L
        const val ON_TARGET_RATIO = 0.95f
        const val IRREGULAR_P99_RATIO = 1.5f
        const val IRREGULAR_JITTER_RATIO = 0.25f
        val JSON = Json { prettyPrint = true }
    }
}
