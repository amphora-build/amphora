package app.amphora.sdk.internal.session

import android.content.Context
import app.amphora.sdk.engine.InstalledRuntime
import app.amphora.sdk.engine.Recipe
import app.amphora.sdk.internal.AmphoraLog
import app.amphora.sdk.internal.AmphoraPaths
import app.amphora.sdk.library.Game
import app.amphora.sdk.library.GameLibrary
import app.amphora.sdk.session.EndedSession
import app.amphora.sdk.session.SessionProblem
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Finalizes a session whose process is gone: appends the end marker and the
 * session's last pacing line to its log, sweeps leftover Wine processes after a
 * drain grace period, detects a deterministic [SessionProblem], credits play
 * time, and schedules the post-session shader-cache upload (JobService when
 * possible, an inline delta otherwise). Returns the [EndedSession] for the
 * caller to publish; deleting the session record and removing the recents task
 * stay with the controller.
 */
internal class SessionFinalizer(
    private val context: Context?,
    private val paths: AmphoraPaths,
    private val library: GameLibrary,
    private val scope: CoroutineScope,
    private val io: CoroutineContext,
    private val finalizeDrainMs: Long,
    private val sweepProcesses: suspend (Long, ((String) -> Unit)?) -> Unit,
    private val recipe: Recipe? = null,
    private val installedRuntime: () -> InstalledRuntime? = { null },
    private val shaderCloudMode: suspend (Game) -> String = { "off" },
    private val detectProblem: (Int, File, ((String) -> Unit)?) -> SessionProblem? = { pid, logFile, log ->
        SessionProblemDetector.detect(context, pid, logFile, log)
    },
    private val inspectPendingUpload: (
        baseUrl: String,
        mode: String,
        runtime: InstalledRuntime,
        game: Game,
        cacheDir: File,
        logFilePath: String?,
    ) -> ShaderCacheSync.PendingUpload = { baseUrl, mode, installed, game, cacheDir, logFilePath ->
        ShaderCacheSync.inspectPendingUpload(
            baseUrl = baseUrl,
            mode = mode,
            runtime = installed,
            game = game,
            cacheDir = cacheDir,
            logFilePath = logFilePath,
        )
    },
    private val scheduleUpload: (ShaderCacheSync.UploadRequest, Long) -> Boolean = { request, bytes ->
        context != null && ShaderUploadJobService.schedule(context, request, bytes)
    },
    private val uploadNow: (ShaderCacheSync.UploadRequest) -> ShaderCacheSync.UploadOutcome = { request ->
        ShaderCacheSync.uploadDelta(request = request, context = context)
    },
) {
    suspend fun finalize(record: SessionRecord): EndedSession {
        val spec = record.spec
        val logFile = File(spec.logFile)
        val seconds = ((record.lastSeen - record.startedAt) / 1000).coerceAtLeast(0)
        val sessionLog = SessionLog(logFile)
        sessionLog.line("session ended after ${seconds}s (pid ${record.pid} gone)")
        record.pacing?.let(sessionLog::line)
        // Allow normal wineserver registry flush to finish, then sweep any hung children or zombie ghosts.
        sweepProcesses(finalizeDrainMs, sessionLog::line)
        val problem = detectProblem(record.pid, logFile, sessionLog::line)
        val ended =
            EndedSession(
                id = spec.id,
                title = spec.title,
                gameId = spec.gameId,
                startedAt = record.startedAt,
                endedAt = record.lastSeen,
                reachedDesktop = record.desktop != null,
                logFile = logFile,
                problem = problem,
            )
        if (spec.gameId != null && ended.reachedDesktop) {
            library.recordPlay(spec.gameId, ended.startedAt, ended.seconds)
            val gameId = spec.gameId
            val installed = installedRuntime()
            val baseUrl = recipe?.shaderCacheUrl
            if (installed != null && !baseUrl.isNullOrBlank()) {
                scope.launch(io) {
                    val game = library.games.value?.firstOrNull { it.id == gameId }
                    if (game == null) {
                        AmphoraLog.d("shader-cache upload skipped: game $gameId is no longer in the library")
                        return@launch
                    }
                    val mode = runCatching { shaderCloudMode(game) }.getOrDefault("off")
                    // The upload may outlive the log file: pruning must not be undone by a late line.
                    val logLine: (String) -> Unit = { if (logFile.isFile) sessionLog.line(it) }
                    val pending =
                        inspectPendingUpload(
                            baseUrl,
                            mode,
                            installed,
                            game,
                            paths.gameCache(game.id),
                            logFile.path,
                        )
                    val request = pending.request
                    if (request == null) {
                        logLine(
                            "shader-cache upload: mode=$mode status=${pending.status} skipped=${pending.oversized}",
                        )
                        return@launch
                    }
                    if (scheduleUpload(request, pending.totalBytes)) {
                        logLine(
                            "shader-cache upload: scheduled ${pending.fileCount} file(s) (${pending.totalBytes}B)",
                        )
                    } else {
                        val upload = uploadNow(request)
                        logLine(
                            "shader-cache upload: mode=$mode status=${upload.status} " +
                                "uploaded=${upload.uploaded} dup=${upload.duplicates} skipped=${upload.skipped} " +
                                "${upload.durationMs}ms",
                        )
                    }
                }
            }
        }
        return ended
    }
}
