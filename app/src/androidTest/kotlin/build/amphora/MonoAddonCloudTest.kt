package build.amphora

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import build.amphora.sdk.AmphoraSdk
import build.amphora.sdk.engine.AddonResult
import build.amphora.sdk.engine.AddonState
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.library.BuiltinTool
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchResult
import build.amphora.sdk.session.LaunchTarget
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device verification of the on-demand Wine Mono add-on lifecycle:
 * 1. Downloads and extracts `wine-mono-10.4.1-x86.tar.xz` live from WineHQ (verifying SHA-256 and
 *    GNU `@LongLink` tar extraction).
 * 2. Launches a built-in tool in the `default` prefix so `PrefixStore.prepare()` links
 *    `C:\windows\mono\mono-2.0` and executes `msiexec /qn` on `support\winemono-support.msi`
 *    under real ARM64/FEX hardware.
 * 3. Verifies `.amphora/mono` records clean registration (`10.4.1`, not `failed`), checks the
 *    installed `.NET` / `XNA` prefix artifacts, and confirms `sdk.mono.remove()` unlinks cleanly.
 */
@RunWith(AndroidJUnit4::class)
class MonoAddonCloudTest {
    private lateinit var context: Context
    private lateinit var sdk: AmphoraSdk
    private lateinit var outDir: File

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        sdk = AmphoraSdk.get(context)
        val ext = context.getExternalFilesDir(null) ?: error("External files dir unavailable")
        outDir = File(ext, "ftl-out").apply { mkdirs() }
    }

    @Test
    fun installRegisterAndRemoveWineMono() {
        val info = runBlocking { sdk.device() }

        // 1. Ensure runtime is installed.
        val runtimeStartMs = SystemClock.elapsedRealtime()
        val runtimeError =
            runBlocking {
                sdk.runtime.refresh()
                val initial = sdk.runtime.state.first { it !is RuntimeState.Checking }
                if (initial !is RuntimeState.Ready) {
                    sdk.runtime.install()
                    val finalState =
                        withTimeout(300_000L) {
                            sdk.runtime.state.first { it is RuntimeState.Ready || it is RuntimeState.Failed }
                        }
                    if (finalState is RuntimeState.Failed) return@runBlocking finalState.error
                }
                null
            }
        val runtimeInstallMs = SystemClock.elapsedRealtime() - runtimeStartMs
        assertTrue("Runtime install failed: $runtimeError", runtimeError == null)

        // 2. Install Wine Mono on demand from the pinned recipe artifact.
        val monoStartMs = SystemClock.elapsedRealtime()
        val installResult = runBlocking { withTimeout(300_000L) { sdk.mono.install() } }
        val monoInstallMs = SystemClock.elapsedRealtime() - monoStartMs
        assertTrue("Wine Mono install failed: $installResult", installResult is AddonResult.Installed)
        val installed = installResult as AddonResult.Installed
        assertEquals("10.4.1", installed.version)
        assertTrue("Extracted Mono too small: ${installed.bytes}", installed.bytes > 100L * 1024 * 1024)

        // 3. Launch a built-in tool so PrefixStore prepares `default` and runs winemono-support.msi.
        val launchStartMs = SystemClock.elapsedRealtime()
        val launched =
            runBlocking {
                sdk.sessions.end()
                sdk.sessions.launch(LaunchTarget.Tool(BuiltinTool.entries.first()))
            }
        val prepareAndLaunchMs = SystemClock.elapsedRealtime() - launchStartMs
        assertTrue("Session launch failed: $launched", launched is LaunchResult.Started)
        runBlocking {
            delay(1_500L)
            sdk.sessions.end()
        }

        val prefixDir = File(context.filesDir, "amphora/prefixes/${Game.DEFAULT_PREFIX}")
        val monoLink = File(prefixDir, "drive_c/windows/mono/mono-2.0")
        val monoStampFile = File(prefixDir, ".amphora/mono")
        val monoLogFile = File(prefixDir, ".amphora/mono.log")
        if (monoLogFile.isFile) monoLogFile.copyTo(File(outDir, "mono-msiexec.log"), overwrite = true)

        val linkIsSymlink = Files.isSymbolicLink(monoLink.toPath())
        val linkTargetCanonical = runCatching { monoLink.canonicalPath }.getOrDefault("")
        val expectedAddonDir = File(context.filesDir, "amphora/addons/mono/${installed.version}").canonicalPath
        val stamp = if (monoStampFile.isFile) monoStampFile.readText().trim() else ""
        val mscorlibStub = File(prefixDir, "drive_c/windows/Microsoft.NET/Framework/v4.0.30319/mscorlib.dll")
        val systemReg = File(prefixDir, "system.reg")
        val systemRegText = if (systemReg.isFile) systemReg.readText() else ""
        val hasNetFrameworkReg = systemRegText.contains(".NETFramework", ignoreCase = true)
        val hasXnaReg = systemRegText.contains("XNA\\\\Framework", ignoreCase = true)

        // 4. Remove Wine Mono and verify the prefix symlink is cleaned up.
        runBlocking { sdk.mono.remove() }
        val stateAfterRemove = sdk.mono.state.value
        val linkGoneAfterRemove = !Files.exists(monoLink.toPath(), LinkOption.NOFOLLOW_LINKS)

        val report =
            MonoReport(
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                device = Build.DEVICE,
                gpu = info.gpu,
                sdk = Build.VERSION.SDK_INT,
                runtimeName = sdk.recipe.runtime.name,
                runtimeInstallMs = runtimeInstallMs,
                monoVersion = installed.version,
                monoBytes = installed.bytes,
                monoInstallMs = monoInstallMs,
                prepareAndLaunchMs = prepareAndLaunchMs,
                linkIsSymlink = linkIsSymlink,
                linkTargetMatches = linkTargetCanonical == expectedAddonDir,
                monoStamp = stamp,
                mscorlibStubExists = mscorlibStub.isFile,
                hasNetFrameworkReg = hasNetFrameworkReg,
                hasXnaReg = hasXnaReg,
                linkGoneAfterRemove = linkGoneAfterRemove,
                stateAfterRemove = stateAfterRemove.javaClass.simpleName,
            )
        File(outDir, "mono-addon-report.json").writeText(JSON.encodeToString(MonoReport.serializer(), report))
        Log.i(TAG, "Mono report: $report")

        assertTrue("Expected mono-2.0 symlink", linkIsSymlink)
        assertEquals("Expected symlink to point to $expectedAddonDir", expectedAddonDir, linkTargetCanonical)
        assertEquals("Expected clean winemono-support.msi stamp (see mono-msiexec.log)", "10.4.1", stamp)
        assertTrue("Expected .NETFramework registry entries from support MSI", hasNetFrameworkReg)
        assertTrue("Expected mono-2.0 symlink removed after sdk.mono.remove()", linkGoneAfterRemove)
        assertTrue(
            "Expected NotInstalled after remove(), got $stateAfterRemove",
            stateAfterRemove is AddonState.NotInstalled,
        )
    }

    @Serializable
    private data class MonoReport(
        val manufacturer: String,
        val model: String,
        val device: String,
        val gpu: String?,
        val sdk: Int,
        val runtimeName: String,
        val runtimeInstallMs: Long,
        val monoVersion: String,
        val monoBytes: Long,
        val monoInstallMs: Long,
        val prepareAndLaunchMs: Long,
        val linkIsSymlink: Boolean,
        val linkTargetMatches: Boolean,
        val monoStamp: String,
        val mscorlibStubExists: Boolean,
        val hasNetFrameworkReg: Boolean,
        val hasXnaReg: Boolean,
        val linkGoneAfterRemove: Boolean,
        val stateAfterRemove: String,
    )

    companion object {
        private const val TAG = "MonoAddonCloudTest"
        private val JSON = Json { prettyPrint = true }
    }
}
