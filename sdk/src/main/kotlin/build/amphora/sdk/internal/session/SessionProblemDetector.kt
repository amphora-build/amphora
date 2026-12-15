package build.amphora.sdk.internal.session

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import build.amphora.sdk.internal.AmphoraLog
import build.amphora.sdk.session.SessionProblem
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Inspects deterministic, single-source failure signals once a session ends:
 * 1. Android API 30+ [ApplicationExitInfo] for the `:wine` process PID
 *    (only LMK/OOM, native crash, and ANR; normal `EXIT_SELF` and SDK-driven
 *    `SIGNALED` are ignored).
 * 2. A closed set of exact Wine fatal literals in the session log.
 */
internal object SessionProblemDetector {
    private const val MAX_LOG_BYTES = 512 * 1024L

    /** Android 17 `ApplicationExitInfo.REASON_MEMORY_LIMITER` (API 37). */
    internal const val REASON_MEMORY_LIMITER = 17

    /**
     * Game-bundled native `dbghelp.dll` (e.g. Unreal Engine CrashReportClient) forwards
     * `MiniDumpWriteDump` to `dbgcore.dll`, which Wine does not ship separately. Wine logs
     * that during crash reporting; it is crash-dump noise rather than a missing game dependency.
     */
    private val ignoredForwardedModuleRegex =
        Regex(
            """module not found for\s+(?:forward\s+)?(?:L?['"])?dbgcore(?:\.dll|[.'"\s]|$)""",
            RegexOption.IGNORE_CASE,
        )

    fun detect(context: Context?, pid: Int, logFile: File, log: ((String) -> Unit)? = null): SessionProblem? {
        fromExitInfo(context, pid, log)?.let { return it }
        return readTail(logFile)?.let(::detectFromLog)
    }

    internal fun detectFromExitReason(reason: Int, description: String? = null): SessionProblem? = when {
        reason == ApplicationExitInfo.REASON_LOW_MEMORY || reason == REASON_MEMORY_LIMITER ->
            SessionProblem.OutOfMemory
        reason == ApplicationExitInfo.REASON_OTHER &&
            description?.contains("MemoryLimiter", ignoreCase = true) == true ->
            SessionProblem.OutOfMemory
        reason == ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> SessionProblem.ProcessLimit
        reason == ApplicationExitInfo.REASON_CRASH_NATIVE -> SessionProblem.NativeCrash
        reason == ApplicationExitInfo.REASON_ANR -> SessionProblem.Anr
        else -> null
    }

    internal fun detectFromLog(logText: String): SessionProblem? {
        var found: SessionProblem? = null
        for (raw in logText.lineSequence()) {
            val line = raw.trimEnd('\r')
            val candidate =
                when {
                    line.contains(":err:mscoree:") && line.contains("Wine Mono is not installed") ->
                        SessionProblem.MissingMono
                    isMissingDllLine(line) -> SessionProblem.MissingDll
                    line.contains(":err:vulkan:") -> SessionProblem.VulkanFailed
                    (line.contains("wine:") && line.contains("starting debugger...")) ||
                        (line.contains(":err:seh:NtRaiseException") && line.contains("unable to dispatch exception")) ->
                        SessionProblem.AppCrash
                    else -> null
                }
            if (candidate != null && (found == null || priority(candidate) < priority(found))) {
                found = candidate
            }
        }
        return found
    }

    internal fun isMissingDllLine(line: String): Boolean =
        (line.contains(":err:module:import_dll") && line.contains("not found")) ||
            (
                line.contains(":err:module:find_forwarded_export") &&
                    line.contains("module not found") &&
                    !ignoredForwardedModuleRegex.containsMatchIn(line)
                )

    private fun priority(problem: SessionProblem): Int = when (problem) {
        SessionProblem.MissingMono -> 0
        SessionProblem.MissingDll -> 1
        SessionProblem.VulkanFailed -> 2
        SessionProblem.AppCrash -> 3
        else -> 4
    }

    private fun fromExitInfo(context: Context?, pid: Int, log: ((String) -> Unit)?): SessionProblem? {
        if (context == null || pid <= 0) return null
        return try {
            val am = context.getSystemService(ActivityManager::class.java) ?: return null
            val info =
                am.getHistoricalProcessExitReasons(context.packageName, pid, 1)
                    .firstOrNull { it.pid == pid }
                    ?: return null
            val detail = formatExitDetail(pid, info.pss, info.rss, info.status, info.description)
            val problem = detectFromExitReason(info.reason, info.description)
            if (problem != null) {
                log?.invoke("process exit reason: ${reasonName(info.reason)} ($detail)")
                return problem
            }
            if (isNotableNonFatalExit(info.reason, info.description)) {
                log?.invoke("process exit info: ${reasonName(info.reason)} ($detail)")
            }
            null
        } catch (e: RuntimeException) {
            AmphoraLog.w("cannot read ApplicationExitInfo for pid $pid", e)
            null
        }
    }

    internal fun formatExitDetail(pid: Int, pssKb: Long, rssKb: Long, status: Int, description: String?): String =
        buildList {
            add("pid $pid")
            if (pssKb > 0L) add("pss=${pssKb / 1024L}MiB")
            if (rssKb > 0L) add("rss=${rssKb / 1024L}MiB")
            if (status != 0) add("status=$status")
            description?.trim()?.takeIf { it.isNotEmpty() }?.let { add("desc=${it.take(120)}") }
        }.joinToString(", ")

    internal fun isNotableNonFatalExit(reason: Int, description: String?): Boolean {
        if (description.isNullOrBlank()) return false
        return reason == ApplicationExitInfo.REASON_SIGNALED ||
            reason == ApplicationExitInfo.REASON_OTHER ||
            reason == ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE
    }

    internal fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        REASON_MEMORY_LIMITER -> "MEMORY_LIMITER"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        else -> reason.toString()
    }

    private fun readTail(file: File): String? {
        if (!file.isFile) return null
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val len = raf.length()
                val start = (len - MAX_LOG_BYTES).coerceAtLeast(0L)
                raf.seek(start)
                val bytes = ByteArray((len - start).toInt())
                raf.readFully(bytes)
                String(bytes, Charsets.UTF_8)
            }
        } catch (_: IOException) {
            null
        }
    }
}
