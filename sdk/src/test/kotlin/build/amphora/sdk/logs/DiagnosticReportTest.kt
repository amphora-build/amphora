package build.amphora.sdk.logs

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticReportTest {
    @Test
    fun `formats metadata, non-default settings, and deduplicated error lines`() {
        val log = """
            amphora: session 20261203-170131-redalert · RedAlert
            amphora: runtime amphora-wine-11.0-c4dbaf0e8bdf-fex-727948a-gfx-4ba60615
            amphora: desktop 1280x720 scale=fit dpi=96 frameRate=screen
            amphora: env WINEPREFIX=/data/user/0/build.amphora/files/amphora/prefixes/p1  [engine]
            amphora: env WINEDLLOVERRIDES=d3d11=n;dxgi=n;icu=  [WINEDLLOVERRIDES]
            amphora: env WINEFSYNC=1  [wine.sync]
            amphora: env FEX_TSOENABLED=0  [fex.tso]
            amphora: DXVK_CONFIG dxvk.numCompilerThreads = 4  [d3d.compilerThreads]
            amphora: DXVK_CONFIG d3d11.samplerAnisotropy = 16  [d3d.anisotropy]
            00e8:fixme:ntdll:NtQuerySystemInformation stub noise
            014c:err:module:find_forwarded_export module not found for forward 'icuuc68.u_charsToUChars_68'
            0150:err:module:find_forwarded_export module not found for forward 'icuuc68.u_charsToUChars_68'
            00e8:err:mscoree:CLRRuntimeInfo_GetRuntimeHost Wine Mono is not installed
            amphora: wine exited with code 1
        """.trimIndent()

        val report = DiagnosticReport.format(
            logText = log,
            recipeId = "2026.12-m3.18",
            deviceSummary = "Lenovo TB321FU (Adreno 830, Android 16)",
        )

        assertTrue(report.contains("- **Game:** RedAlert"))
        assertTrue(report.contains("- **Recipe:** `2026.12-m3.18`"))
        assertTrue(report.contains("- **Device:** Lenovo TB321FU (Adreno 830, Android 16)"))
        assertFalse("explorer exit code omitted", report.contains("Exit Code"))
        assertTrue(report.contains("`FEX_TSOENABLED=0` (`fex.tso`)"))
        assertTrue(report.contains("`DXVK_CONFIG: d3d11.samplerAnisotropy = 16` (`d3d.anisotropy`)"))
        assertFalse("engine env excluded", report.contains("WINEPREFIX"))
        assertFalse("engine-only WINEDLLOVERRIDES excluded", report.contains("WINEDLLOVERRIDES"))
        assertFalse("default env excluded", report.contains("WINEFSYNC=1"))
        assertFalse("default dxvk threads excluded", report.contains("numCompilerThreads"))
        assertFalse("fixme noise excluded", report.contains("NtQuerySystemInformation"))
        assertTrue("deduplicates across thread ids", report.contains("## Key Error Lines (2)"))
        assertTrue(report.contains("icuuc68.u_charsToUChars_68"))
        assertTrue(report.contains("Wine Mono is not installed"))
    }

    @Test
    fun `prioritizes fatal crash lines and keeps tail errors when capped`() {
        val noise = (1..40).joinToString("\n") { i -> "0100:err:ntoskrnl:noise_$i failed" }
        val crash =
            "wine: Unhandled page fault on write access to 00000010 at address 00401000 (thread 00ec), " +
                "starting debugger..."
        val log = "$noise\n$crash"
        val capped = DiagnosticReport.format(log, maxErrorLines = 10)
        assertTrue(capped.contains("## Key Error Lines (10)"))
        assertTrue(capped.contains("Showing 10 of 41 unique error lines."))
        assertTrue("fatal crash prioritized", capped.contains("starting debugger..."))
        assertTrue("tail error preserved", capped.contains("noise_40"))
        assertFalse("early noise dropped before tail", capped.contains("noise_1 "))

        val clean = DiagnosticReport.format(
            "amphora: session 20261203-170000-ok · Ok\namphora: wine exited with code 0",
        )
        assertTrue(clean.contains("- None (all defaults)"))
        assertFalse(clean.contains("## Runtime Diagnostics"))
        assertTrue(clean.contains("## Key Error Lines (0)\nNone."))
    }

    @Test
    fun `does not prioritize dbgcore crash-dump forwarding noise over real crashes`() {
        val dbgcoreNoise =
            "02a4:err:module:find_forwarded_export module not found for forward 'dbgcore.MiniDumpWriteDump' " +
                "used by L\"D:\\\\Game\\\\dbghelp.dll\""
        val trailingNoise = (1..20).joinToString("\n") { i -> "0100:err:ntoskrnl:noise_$i failed" }
        val crash =
            "wine: Unhandled exception 0xc0000005 at address 0000000140123456 (thread 02a4), starting debugger..."
        val log = "$dbgcoreNoise\n$trailingNoise\n$crash"

        val capped = DiagnosticReport.format(log, maxErrorLines = 5)
        assertTrue("fatal crash prioritized", capped.contains("starting debugger..."))
        assertFalse("dbgcore noise not promoted into priority bucket", capped.contains("dbgcore.MiniDumpWriteDump"))
    }

    @Test
    fun `renders runtime diagnostics section when structured telemetry lines are present`() {
        val log = """
            amphora: session 20261211-013000-dsp · DSP
            amphora: cache-summary: fex=93.2MiB(2) mesa=48.5MiB(2) foz=1.4MiB(1) storage=shared-fuse
            amphora: boot-timeline: prep=420ms(prefix=12ms,shaderSync=80ms,fossilize=0ms) totalToRunning=59870ms
            amphora: cpu-cap-summary: policy0=1785/3532MHz(51%) policy6=1958/4320MHz(45%) prime=45% primeKhz=1958400/4320000 oemCapped=true thermal=NONE
            amphora: memory-summary: wineRssPeak=4616MiB winePssPeak=4520MiB sysAvailMin=5120/15153MiB ioRead=4920.0MiB ioWrite=12.0MiB mainProc=DSPGAME.exe
            amphora: hot-threads: DSPGAME.exe(pid=24381,thr=64) top5=[DSPGAME.exe:72.3s, Loading.Preload:9.5s]
        """.trimIndent()
        val report = DiagnosticReport.format(log)
        assertTrue(report.contains("## Runtime Diagnostics"))
        assertTrue(report.contains("cache-summary:"))
        assertTrue(report.contains("boot-timeline:"))
        assertTrue(report.contains("cpu-cap-summary:"))
        assertTrue(report.contains("memory-summary:"))
        assertTrue(report.contains("hot-threads:"))
    }
}
