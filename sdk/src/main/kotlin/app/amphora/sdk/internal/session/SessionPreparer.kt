package app.amphora.sdk.internal.session

import android.content.Context
import app.amphora.sdk.R
import app.amphora.sdk.container.PrefixStore
import app.amphora.sdk.engine.InstalledRuntime
import app.amphora.sdk.engine.Recipe
import app.amphora.sdk.internal.AmphoraPaths
import app.amphora.sdk.internal.container.PrepareStep
import app.amphora.sdk.internal.sdkString
import app.amphora.sdk.library.Game
import app.amphora.sdk.logs.LogStore
import app.amphora.sdk.session.LaunchStep
import app.amphora.sdk.session.LaunchTarget
import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * The pre-launch pipeline, from [LaunchTarget] to the final [SessionSpec] the
 * session process is started with: resolves the installed runtime and plans the
 * session, gets the prefix ready (the first launch on a runtime builds the
 * template here), syncs the cloud shader pool and replays Fossilize recordings
 * into the Mesa cache, and writes the session files and log header.
 *
 * [onStep] reports the same user-visible [LaunchStep]s the host shows while a
 * launch is being prepared. Shader sync and replay never fail the launch: their
 * outcomes are only logged to the session log, in a fixed format that on-device
 * tooling parses.
 */
internal class SessionPreparer(
    private val context: Context?,
    private val paths: AmphoraPaths,
    private val planner: SessionPlanner,
    private val prefixes: PrefixStore,
    private val logs: LogStore,
    private val io: CoroutineContext,
    private val recipe: Recipe? = null,
    private val installedRuntime: () -> InstalledRuntime? = { null },
    private val cancelUploadJob: (Game) -> Unit = { game ->
        context?.let { ShaderUploadJobService.cancel(it, game.id) }
    },
    private val syncShaderCache: (
        plan: Plan,
        runtime: InstalledRuntime,
        game: Game,
        onStart: () -> Unit,
        isCancelled: () -> Boolean,
    ) -> ShaderCacheSync.SyncOutcome = { plan, installed, game, onStart, isCancelled ->
        ShaderCacheSync.syncBeforeLaunch(
            baseUrl = recipe?.shaderCacheUrl,
            mode = plan.config.shaderCloud,
            runtime = installed,
            game = game,
            cacheDir = plan.cacheDir,
            sessionEnv = plan.spec.env,
            onStart = onStart,
            isMetered = { ShaderCacheSync.isMeteredNetwork(context) },
            isCancelled = isCancelled,
        )
    },
    private val readOnlyPools: (File) -> List<String> = FossilizeReplayer::readOnlyPoolPaths,
    private val replayFossilize: (
        runtime: InstalledRuntime,
        cacheDir: File,
        sessionEnv: Map<String, String>,
        onStart: () -> Unit,
    ) -> FossilizeReplayer.ReplayOutcome = { installed, cacheDir, env, onStart ->
        FossilizeReplayer.prepareIfNeeded(
            runtime = installed,
            cacheDir = cacheDir,
            sessionEnv = env,
            onStart = onStart,
        )
    },
) {
    /**
     * Gets the runtime, the prefix and the session's files ready and returns
     * the plan with its final spec. Throws [IOException] when the runtime was
     * removed after [SessionController.launch]'s early check.
     */
    suspend fun prepare(target: LaunchTarget, onStep: (LaunchStep) -> Unit = {}): Plan {
        val installed =
            installedRuntime()
                ?: throw IOException(context.sdkString(R.string.amphora_err_runtime_removed, "Runtime was removed"))
        val plan = planner.plan(target, installed)
        val spec = plan.spec
        val game = (target as? LaunchTarget.Play)?.game
        logs.prune(LogStore.KEEP - 1)
        prefixes.prepare(
            id = game?.prefixId ?: Game.DEFAULT_PREFIX,
            runtime = installed,
            drives = plan.drives,
            windowsVersion = plan.config.windowsVersion,
        ) {
            onStep(
                when (it) {
                    PrepareStep.Template -> LaunchStep.Template
                    PrepareStep.Prefix -> LaunchStep.Prefix
                    PrepareStep.Mono -> LaunchStep.Mono
                },
            )
        }
        val finalSpec =
            withContext(io) {
                paths.home.mkdirs()
                paths.tmp.mkdirs()
                paths.sessions.mkdirs()
                planner.prepareCacheDir(plan, game?.prefixId ?: Game.DEFAULT_PREFIX)
                var finalSpec = spec
                var syncOutcome: ShaderCacheSync.SyncOutcome? = null
                var replayOutcome: FossilizeReplayer.ReplayOutcome? = null
                if (game != null) {
                    cancelUploadJob(game)
                    syncOutcome =
                        syncShaderCache(
                            plan,
                            installed,
                            game,
                            { onStep(LaunchStep.Shaders) },
                            { !isActive },
                        )
                    val readOnly = readOnlyPools(plan.cacheDir)
                    if (readOnly.isNotEmpty() && spec.env.containsKey("FOSSILIZE_DUMP_PATH")) {
                        val updatedEnv = LinkedHashMap(spec.env)
                        updatedEnv["FOSSILIZE_DUMP_PATH_READ_ONLY"] = readOnly.joinToString(":")
                        finalSpec = spec.copy(env = updatedEnv)
                    }
                    replayOutcome =
                        replayFossilize(
                            installed,
                            plan.cacheDir,
                            finalSpec.env,
                            { onStep(LaunchStep.Shaders) },
                        )
                }
                SessionNetwork.writeSnapshot(context, SessionNetwork.resolvFile(File(finalSpec.prefixDir)))
                planner.cleanStaleDxvkConfig(plan)
                val log = SessionLog(File(finalSpec.logFile))
                log.start()
                log.header(finalSpec, plan.config, plan.warnings)
                syncOutcome?.let { s ->
                    log.line(
                        "shader-cache sync: mode=${plan.config.shaderCloud} bucket=${s.bucket.ifEmpty { "-" }} " +
                            "status=${s.status} bytes=${s.bytes} sha=${s.sha256.take(12).ifEmpty { "-" }} " +
                            "${s.durationMs}ms",
                    )
                }
                replayOutcome?.let { r ->
                    if (r.ran) {
                        log.line(
                            "fossilize-replay: files=${r.replayedFiles} exit=${r.exitCode} " +
                                "progress=${r.completed}/${r.total} ${r.durationMs}ms",
                        )
                    } else {
                        log.line("fossilize-replay: skipped (${r.reason})")
                    }
                }
                finalSpec
            }
        return plan.copy(spec = finalSpec)
    }
}
