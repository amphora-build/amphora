package build.amphora.sdk.internal.session

import build.amphora.sdk.internal.AmphoraLog
import java.io.File
import java.util.concurrent.TimeUnit

/** Talks to a session's wineserver from outside Wine. */
internal object WineServer {
    /**
     * Pre-starts `wineserver -p<lingerSeconds>` in the app process's cgroup before `:wine` starts.
     *
     * Because Android's `ActivityManager` calls `killProcessGroup()` on `:wine` the moment
     * `wineandroid.drv` calls `_exit(0)` on desktop close, a `wineserver` spawned inside `:wine`
     * gets `SIGKILL`ed before its 3-second linger timeout flushes dirty registry hives (`system.reg`
     * / `user.reg`) to disk. Starting `wineserver` from the app process places it outside `:wine`'s
     * cgroup so natural game/installer exits always flush registry state cleanly, while also
     * overlapping registry/fsync initialization with `:wine` startup.
     */
    fun prewarm(spec: SessionSpec, lingerSeconds: Int = 3, timeoutSeconds: Long = 5): Boolean {
        if (!File(SessionSpec.LINKER).canExecute() || !File(spec.server).isFile) return false
        return try {
            val process =
                ProcessBuilder(SessionSpec.LINKER, spec.server, "-p$lingerSeconds")
                    .directory(File(spec.prefixDir))
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(File(spec.logFile)))
                    .apply {
                        environment().putAll(spec.env)
                        environment()[WineProcesses.SESSION_ID_ENV] = spec.id
                    }
                    .start()
            process.waitFor(timeoutSeconds, TimeUnit.SECONDS).also { done -> if (!done) process.destroyForcibly() }
        } catch (e: Exception) {
            AmphoraLog.w("wineserver -p$lingerSeconds prewarm failed", e)
            false
        }
    }

    /**
     * `wineserver -k` (or `-k9` when [force] is true): kills every process of the
     * prefix's session. The explorer goes with them, which makes the driver end
     * the `:wine` process. Returns false if the command could not run or did not finish.
     */
    fun kill(spec: SessionSpec, timeoutSeconds: Long = 5, force: Boolean = false): Boolean = try {
        val flag = if (force) "-k9" else "-k"
        val process =
            ProcessBuilder(SessionSpec.LINKER, spec.server, flag)
                .directory(File(spec.prefixDir))
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(File(spec.logFile)))
                .apply { environment().putAll(spec.env) }
                .start()
        process.waitFor(timeoutSeconds, TimeUnit.SECONDS).also { done -> if (!done) process.destroyForcibly() }
    } catch (e: Exception) {
        AmphoraLog.w("wineserver ${if (force) "-k9" else "-k"} failed", e)
        false
    }
}
