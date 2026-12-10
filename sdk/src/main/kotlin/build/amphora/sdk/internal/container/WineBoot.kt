package build.amphora.sdk.internal.container

import android.content.Context
import build.amphora.sdk.R
import build.amphora.sdk.engine.InstalledRuntime
import build.amphora.sdk.internal.AmphoraPaths
import build.amphora.sdk.internal.engine.engineEnv
import build.amphora.sdk.internal.sdkString
import build.amphora.sdk.internal.session.SessionSpec
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Has Wine fill an empty directory with a complete prefix. */
internal fun interface PrefixInitializer {
    /** Returns once the prefix is fully written (registry included); throws [IOException] if Wine failed. */
    suspend fun initialize(prefix: File, runtime: InstalledRuntime, log: File)
}

/** Applies the requested Windows version (`win10`, `win7`, `winxp`) to an existing prefix's registry. */
internal fun interface PrefixVersionSetter {
    /** Updates prefix registry keys and waits for wineserver to flush them; throws [IOException] on failure. */
    suspend fun setWindowsVersion(prefix: File, runtime: InstalledRuntime, version: String, log: File)
}

/**
 * Registers Wine Mono's support package (`.NET Framework` registry keys and
 * stub files) in a prefix whose `C:\windows\mono\mono-2.0` now links to it.
 */
internal fun interface PrefixMonoSetup {
    /** Runs the package's installer and waits for the registry to be flushed; throws [IOException] on failure. */
    suspend fun installMonoSupport(prefix: File, runtime: InstalledRuntime, log: File)
}

/**
 * Headless Wine maintenance (`wineboot --init`, `winecfg /v <ver>`, `msiexec`) without a
 * display: no display driver is loaded, so this runs in the app process,
 * outside any session. The registry is flushed when the wineserver exits,
 * hence the `wineserver -w` afterwards.
 */
internal class WineBoot(private val paths: AmphoraPaths, private val context: Context? = null) :
    PrefixInitializer,
    PrefixVersionSetter,
    PrefixMonoSetup {
    override suspend fun initialize(prefix: File, runtime: InstalledRuntime, log: File) {
        val code = runCommand(prefix, runtime, listOf("wineboot.exe", "--init"), BOOT_TIMEOUT_MS, "wineboot", log)
        if (code != 0) {
            throw IOException(
                context.sdkString(R.string.amphora_err_wineboot_exit, "wineboot exited with code $code", code),
            )
        }
        if (!File(prefix, "system.reg").isFile) {
            throw IOException(
                context.sdkString(R.string.amphora_err_wineboot_no_reg, "wineboot did not create the registry"),
            )
        }
    }

    override suspend fun setWindowsVersion(prefix: File, runtime: InstalledRuntime, version: String, log: File) {
        log.parentFile?.mkdirs()
        val code =
            runCommand(prefix, runtime, listOf("winecfg.exe", "/v", version), VERSION_TIMEOUT_MS, "winecfg", log)
        if (code != 0) {
            throw IOException(
                context.sdkString(R.string.amphora_err_winecfg_exit, "winecfg exited with code $code", code),
            )
        }
    }

    /**
     * What mscoree's `DllRegisterServer` (`install_wine_mono`) does during
     * wineboot once it finds Mono: install `support\winemono-support.msi`
     * from the Mono directory. Prefixes are copies of a template built before
     * Mono was installed, so this runs once per prefix instead.
     *
     * `addons/mono/<ver>/` is extracted read-only so prefixes can safely share
     * it, but Wine's `msiexec` copies the `.msi` to `C:\windows\Installer\`
     * preserving `FILE_ATTRIBUTE_READONLY` and then fails `MSI_OpenDatabaseW`
     * with `0x80030005` (`STG_E_ACCESSDENIED`, exit 1627 / 91). Stage a
     * writable copy of `support/` (~1.4 MiB) in `C:\windows\temp` for the
     * install and remove it afterwards.
     */
    override suspend fun installMonoSupport(prefix: File, runtime: InstalledRuntime, log: File) {
        log.parentFile?.mkdirs()
        val supportSrc = File(prefix, MONO_SUPPORT_DIR)
        val stageDir = File(prefix, MONO_SUPPORT_STAGE)
        stageDir.deleteRecursively()
        try {
            if (!stageDir.mkdirs()) throw IOException("cannot create $stageDir")
            supportSrc.listFiles().orEmpty().forEach { src ->
                if (!src.isFile) return@forEach
                val dst = File(stageDir, src.name)
                src.copyTo(dst, overwrite = true)
                dst.setWritable(true, true)
                if (src.canExecute()) dst.setExecutable(true, true)
            }
            val args = listOf("msiexec.exe", "/i", MONO_SUPPORT_STAGE_MSI, "/qn")
            val code =
                runCommand(
                    prefix,
                    runtime,
                    args,
                    MONO_TIMEOUT_MS,
                    "msiexec",
                    log,
                    wineDebug = "fixme-all,warn+msi,err+msi",
                )
            if (code != 0) {
                throw IOException(
                    context.sdkString(R.string.amphora_err_msiexec_exit, "msiexec exited with code $code", code),
                )
            }
        } finally {
            stageDir.deleteRecursively()
        }
    }

    private suspend fun runCommand(
        prefix: File,
        runtime: InstalledRuntime,
        args: List<String>,
        timeoutMs: Long,
        what: String,
        log: File,
        wineDebug: String = "fixme-all",
    ): Int {
        paths.home.mkdirs()
        paths.tmp.mkdirs()
        val env =
            engineEnv(paths, runtime, prefix) +
                mapOf(
                    // Menu entries and file associations mean nothing here.
                    "WINEDLLOVERRIDES" to "winemenubuilder.exe=d",
                    "WINEDEBUG" to wineDebug,
                    // Keep headless registry updates independent of the device locale;
                    // sessions apply the effective locale via LC_ALL / LANG.
                    "LC_ALL" to "en_US.UTF-8",
                    "LANG" to "en_US.UTF-8",
                )
        try {
            val proc = run(listOf(SessionSpec.LINKER, runtime.loader.path) + args, prefix, env, log)
            val code = await(proc, timeoutMs, what)
            if (code == 0) {
                val wait = run(listOf(SessionSpec.LINKER, runtime.server.path, "-w"), prefix, env, log)
                await(wait, SERVER_TIMEOUT_MS, "wineserver")
            } else {
                killServer(prefix, runtime, env, log)
            }
            return code
        } catch (e: Throwable) {
            // Whatever is still running would keep writing into a directory that may be replaced.
            killServer(prefix, runtime, env, log)
            throw e
        }
    }

    private fun killServer(prefix: File, runtime: InstalledRuntime, env: Map<String, String>, log: File) {
        if (!runServerKill(prefix, runtime, env, log, "-k")) {
            runServerKill(prefix, runtime, env, log, "-k9")
        }
    }

    private fun runServerKill(
        prefix: File,
        runtime: InstalledRuntime,
        env: Map<String, String>,
        log: File,
        flag: String,
    ): Boolean = runCatching {
        val proc = run(listOf(SessionSpec.LINKER, runtime.server.path, flag), prefix, env, log)
        val finished = proc.waitFor(KILL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        if (!finished) {
            proc.destroyForcibly()
            proc.waitFor(1_000L, TimeUnit.MILLISECONDS)
        }
        finished
    }.getOrDefault(false)

    private fun run(command: List<String>, prefix: File, env: Map<String, String>, log: File): Process =
        ProcessBuilder(command)
            .directory(prefix)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(log))
            .apply { environment().putAll(env) }
            .start()

    /** Waits for [process], giving up when the coroutine is cancelled or [timeoutMs] pass. */
    private suspend fun await(process: Process, timeoutMs: Long, what: String): Int {
        val coroutineContext = currentCoroutineContext()
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        try {
            while (!process.waitFor(POLL_MS, TimeUnit.MILLISECONDS)) {
                coroutineContext.ensureActive()
                if (System.nanoTime() > deadline) {
                    val secs = timeoutMs / 1000
                    throw IOException(
                        context.sdkString(
                            R.string.amphora_err_process_timeout,
                            "$what timed out after ${secs}s",
                            what,
                            secs,
                        ),
                    )
                }
            }
            return process.exitValue()
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private companion object {
        const val POLL_MS = 200L
        const val BOOT_TIMEOUT_MS = 300_000L
        const val VERSION_TIMEOUT_MS = 60_000L
        const val MONO_TIMEOUT_MS = 120_000L
        const val MONO_SUPPORT_DIR = "drive_c/windows/mono/mono-2.0/support"
        const val MONO_SUPPORT_STAGE = "drive_c/windows/temp/winemono-support"
        const val MONO_SUPPORT_STAGE_MSI = "C:\\windows\\temp\\winemono-support\\winemono-support.msi"
        const val SERVER_TIMEOUT_MS = 60_000L
        const val KILL_TIMEOUT_MS = 5_000L
    }
}
