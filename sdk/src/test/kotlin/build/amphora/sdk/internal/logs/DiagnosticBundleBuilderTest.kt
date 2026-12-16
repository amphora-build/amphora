package build.amphora.sdk.internal.logs

import build.amphora.sdk.internal.AmphoraPaths
import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticBundleBuilderTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `bundles report, session log, and allowlisted engine logs while excluding saves and redacting tokens`() {
        val paths = AmphoraPaths(temp.newFolder("files"), temp.newFolder("cache"), temp.newFolder("sideload"))
        paths.logs.mkdirs()
        val gameDir = temp.newFolder("game-dsp")
        val prefixId = "047e7d19687f"
        val logFile = paths.log("20261211-013000-dsp")
        logFile.writeText(
            """
            amphora: session 20261211-013000-dsp · Dyson Sphere Program
            amphora: runtime test-runtime
            amphora: prefix ${paths.prefix(prefixId).path}
            amphora: cwd ${gameDir.path}
            amphora: desktop 1280x720 scale=fit dpi=96 frameRate=screen
            amphora: boot-timeline: prep=120ms(prefix=5ms,shaderSync=10ms,fossilize=0ms) totalToRunning=5000ms
            amphora: cpu-cap-summary: policy6=1958/4320MHz(45%) prime=45% primeKhz=1958400/4320000 oemCapped=true thermal=NONE
            amphora: session ended after 60s (pid 4242 gone)
            """.trimIndent() + "\n",
        )
        val now = logFile.lastModified()

        // Unity Player.log in userdata (should be attached + redacted).
        val unityLog = File(paths.userdata(prefixId), "steamuser/AppData/LocalLow/Youthcat/DSP/Player.log").apply {
            parentFile?.mkdirs()
            writeText("Mono path[0]='D:/DSP'\nAuthorization: Bearer super_secret_jwt\nsteam_ticket=deadbeef1234\n")
            setLastModified(now)
        }
        // Save file beside Player.log (MUST NOT be attached).
        File(unityLog.parentFile, "autosave.dsv").apply {
            writeText("BINARY_SAVE_DATA")
            setLastModified(now)
        }
        File(unityLog.parentFile, "options.json").apply {
            writeText("{\"token\":\"private\"}")
            setLastModified(now)
        }
        // Unreal Saved/Logs/*.log (should be attached).
        File(paths.userdata(prefixId), "steamuser/AppData/Local/UnrealTitle/Saved/Logs/UnrealTitle.log").apply {
            parentFile?.mkdirs()
            writeText("LogInit: Display: Running engine\n")
            setLastModified(now)
        }
        // Allowlisted game dir log + disallowed game dir file.
        File(gameDir, "output_log.txt").apply {
            writeText("Legacy unity output log\n")
            setLastModified(now)
        }
        File(gameDir, "savegame.sav").apply {
            writeText("PRIVATE_SAVE")
            setLastModified(now)
        }

        val built =
            DiagnosticBundleBuilder.build(
                sessionId = "20261211-013000-dsp",
                logFile = logFile,
                paths = paths,
                recipeId = "2026.12-m3.26",
                deviceSummary = "Lenovo Y700",
            )

        assertTrue(built.zipFile.isFile)
        assertEquals(3, built.attachedEngineLogs.size)
        ZipFile(built.zipFile).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toSet()
            assertTrue("report.md" in names)
            assertTrue("session.log" in names)
            assertTrue("manifest.txt" in names)
            assertTrue(names.any { it.startsWith("engine-logs/unity-") && it.endsWith("Player.log") })
            assertTrue(names.any { it.startsWith("engine-logs/ue-") && it.endsWith("UnrealTitle.log") })
            assertTrue("engine-logs/game-output_log.txt" in names)
            assertFalse(names.any { it.contains("autosave") || it.contains("options.json") || it.contains("savegame") })

            val report = zip.getInputStream(zip.getEntry("report.md")).readBytes().decodeToString()
            assertTrue(report.contains("## Runtime Diagnostics"))
            assertTrue(report.contains("cpu-cap-summary:"))

            val playerEntry = zip.entries().asSequence().first { it.name.endsWith("Player.log") }
            val playerContent = zip.getInputStream(playerEntry).readBytes().decodeToString()
            assertFalse("bearer token must be redacted", playerContent.contains("super_secret_jwt"))
            assertFalse("steam ticket must be redacted", playerContent.contains("deadbeef1234"))
            assertTrue(playerContent.contains("<redacted>"))
        }
    }

    @Test
    fun `caps oversized engine logs at 256 KiB keeping head and tail`() {
        val paths = AmphoraPaths(temp.newFolder("files-cap"), temp.newFolder("cache-cap"), temp.newFolder("sideload"))
        paths.logs.mkdirs()
        val prefixId = "biglog"
        val logFile = paths.log("20261211-020000-big")
        logFile.writeText("amphora: prefix ${paths.prefix(prefixId).path}\n")
        val now = logFile.lastModified()

        val bigUnityLog = File(paths.userdata(prefixId), "steamuser/AppData/LocalLow/Studio/Game/Player.log").apply {
            parentFile?.mkdirs()
            val body = buildString {
                appendLine("HEADER_GPU_LINE")
                repeat(8_000) { appendLine("middle-noise-line-$it-0123456789abcdef0123456789abcdef") }
                appendLine("TAIL_CRASH_LINE")
            }
            writeText(body)
            setLastModified(now)
        }
        assertTrue(bigUnityLog.length() > DiagnosticBundleBuilder.MAX_ENGINE_LOG_BYTES)

        val built = DiagnosticBundleBuilder.build("20261211-020000-big", logFile, paths) { null }
        ZipFile(built.zipFile).use { zip ->
            val playerEntry = zip.entries().asSequence().first { it.name.endsWith("Player.log") }
            val bytes = zip.getInputStream(playerEntry).readBytes()
            assertTrue(bytes.size <= DiagnosticBundleBuilder.MAX_ENGINE_LOG_BYTES + 128)
            val text = bytes.decodeToString()
            assertTrue(text.contains("HEADER_GPU_LINE"))
            assertTrue(text.contains("amphora: truncated"))
            assertTrue(text.contains("TAIL_CRASH_LINE"))
        }
    }

    @Test
    fun `includes redacted logcat tail capped at 1 MiB and writes timestamped zip`() {
        val paths = AmphoraPaths(temp.newFolder("files-lc"), temp.newFolder("cache-lc"), temp.newFolder("sideload-lc"))
        paths.logs.mkdirs()
        val logFile = paths.log("20261216-010000-lc")
        logFile.writeText("amphora: session 20261216-010000-lc\n")

        val bigLogcat =
            buildString {
                repeat(20_000) {
                    appendLine(
                        "12-16 01:00:00.000 1000 1000 I Amphora: filler-line-$it-0123456789abcdef0123456789abcdef",
                    )
                }
                appendLine("12-16 01:00:05.000 1000 1000 E wineandroid: api_key=my_secret_key_999")
                appendLine("12-16 01:00:06.000 1000 1000 E Turnip: FINAL_CRASH_LINE")
            }.encodeToByteArray()
        assertTrue(bigLogcat.size > DiagnosticBundleBuilder.MAX_LOGCAT_BYTES)

        val built = DiagnosticBundleBuilder.build("20261216-010000-lc", logFile, paths) { bigLogcat }
        assertTrue(built.zipFile.name.matches(Regex("""20261216-010000-lc-\d{8}-\d{6}-\d{3}-diagnostics\.zip""")))
        ZipFile(built.zipFile).use { zip ->
            val entry = zip.getEntry("logcat.txt")
            assertTrue("logcat.txt must be archived", entry != null)
            val text = zip.getInputStream(entry!!).readBytes().decodeToString()
            assertTrue(text.length <= DiagnosticBundleBuilder.MAX_LOGCAT_BYTES + 128)
            assertTrue(text.contains("amphora: truncated"))
            assertTrue(text.contains("FINAL_CRASH_LINE"))
            assertFalse("api_key must be redacted in logcat", text.contains("my_secret_key_999"))
            assertTrue(text.contains("<redacted>"))
        }
    }

    @Test
    fun `captureProcessTail enforces timeout without blocking indefinitely on stalled process`() {
        val startNs = System.nanoTime()
        val captured =
            DiagnosticBundleBuilder.captureProcessTail(
                command = listOf("sh", "-c", "printf 'partial-ok\\n'; sleep 10"),
                maxBytes = 4096,
                timeoutMs = 200L,
            )
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("expected timeout enforcement (<2500ms), took ${elapsedMs}ms", elapsedMs < 2_500L)
        if (captured != null) {
            assertTrue(captured.decodeToString().contains("partial-ok"))
        }
    }
}
