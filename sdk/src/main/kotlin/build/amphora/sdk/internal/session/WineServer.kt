package build.amphora.sdk.internal.session

import build.amphora.sdk.internal.AmphoraLog
import java.io.File
import java.util.concurrent.TimeUnit

/** Talks to a session's wineserver from outside Wine. */
internal object WineServer {
    /**
     * Pre-starts `wineserver -p<lingerSeconds>` inside the `:wine` process's `top-app` cgroup
     * so registry/fsync initialization overlaps with driver startup while keeping `wineserver`
     * on foreground cores and immune to Android `CachedAppOptimizer` cgroup freezing.
     *
     * Must ONLY be called from `:wine` (never the main app process, which drops to `oom_adj=900`
     * / `cpuset:/background` and gets frozen by Android 14/15 during gameplay).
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
     * `wineserver -w`: waits up to [timeoutSeconds] for the prefix's `wineserver` to flush dirty
     * registry hives and release its lock. Returns true if it exited cleanly within the timeout.
     */
    fun wait(spec: SessionSpec, timeoutSeconds: Long = 5): Boolean {
        if (!File(SessionSpec.LINKER).canExecute() || !File(spec.server).isFile) return true
        return try {
            val process =
                ProcessBuilder(SessionSpec.LINKER, spec.server, "-w")
                    .directory(File(spec.prefixDir))
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(File(spec.logFile)))
                    .apply { environment().putAll(spec.env) }
                    .start()
            process.waitFor(timeoutSeconds, TimeUnit.SECONDS).also { done -> if (!done) process.destroyForcibly() }
        } catch (e: Exception) {
            AmphoraLog.w("wineserver -w failed", e)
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
