package build.amphora

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.net.Uri
import androidx.core.net.toUri
import build.amphora.sdk.library.AddResult
import build.amphora.sdk.library.Game
import build.amphora.sdk.library.GameLibrary
import build.amphora.sdk.session.LaunchTarget
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Unregistered external `exe_path` awaiting explicit in-app confirmation before adding and launching. */
data class PendingExternalAdd(val file: File, val displayName: String, val displayPath: String)

/** Parsed external launch request from a frontend (ES-DE / Daijishō) or pinned shortcut. */
sealed interface ExternalLaunchRequest {
    data class ByGameId(val gameId: String) : ExternalLaunchRequest

    data class ByExePath(val exePath: String) : ExternalLaunchRequest
}

/**
 * External launcher contract for handheld frontends and home-screen shortcuts:
 * - Action `build.amphora.action.LAUNCH_GAME` with extra `game_id` (or `extra_game_id`)
 *   or `exe_path` (or `extra_exe_path`).
 * - URI `amphora://launch?id=<gameId>` (restricted to already-registered game IDs; not BROWSABLE).
 */
object ExternalLaunch {
    const val ACTION_LAUNCH_GAME = "build.amphora.action.LAUNCH_GAME"
    const val EXTRA_GAME_ID = "game_id"
    const val EXTRA_GAME_ID_ALT = "extra_game_id"
    const val EXTRA_EXE_PATH = "exe_path"
    const val EXTRA_EXE_PATH_ALT = "extra_exe_path"

    internal fun shouldIgnoreIntent(flags: Int, hasSavedState: Boolean): Boolean =
        hasSavedState || (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0

    internal fun canonicalPathOf(file: File): String = runCatching {
        file.canonicalPath
    }.getOrElse { file.absolutePath }

    internal fun findGameByCanonicalExePath(games: List<Game>, exeFile: File): Game? {
        val targetCanon = canonicalPathOf(exeFile)
        return games.firstOrNull { canonicalPathOf(File(it.exePath)) == targetCanon }
    }

    fun parse(intent: Intent?): ExternalLaunchRequest? {
        if (intent == null) return null
        val action = intent.action
        val data = intent.data
        if (action == ACTION_LAUNCH_GAME) {
            val id =
                intent.getStringExtra(EXTRA_GAME_ID)?.trim()?.ifEmpty { null }
                    ?: intent.getStringExtra(EXTRA_GAME_ID_ALT)?.trim()?.ifEmpty { null }
            if (id != null) return ExternalLaunchRequest.ByGameId(id)
            val exe =
                intent.getStringExtra(EXTRA_EXE_PATH)?.trim()?.ifEmpty { null }
                    ?: intent.getStringExtra(EXTRA_EXE_PATH_ALT)?.trim()?.ifEmpty { null }
            if (exe != null) return ExternalLaunchRequest.ByExePath(exe)
        }
        return parseUri(data)
    }

    internal fun parseUri(uri: Uri?): ExternalLaunchRequest? {
        if (uri == null || uri.scheme != "amphora" || uri.host != "launch") return null
        val id = uri.getQueryParameter("id")?.trim()?.ifEmpty { null }
        if (id != null) return ExternalLaunchRequest.ByGameId(id)
        return null
    }

    internal fun parseRaw(
        action: String?,
        gameId: String?,
        exePath: String?,
        uriQueryId: String?,
        uriQueryExe: String?,
    ): ExternalLaunchRequest? {
        if (action == ACTION_LAUNCH_GAME) {
            gameId?.trim()?.takeIf { it.isNotEmpty() }?.let { return ExternalLaunchRequest.ByGameId(it) }
            exePath?.trim()?.takeIf { it.isNotEmpty() }?.let { return ExternalLaunchRequest.ByExePath(it) }
        }
        uriQueryId?.trim()?.takeIf { it.isNotEmpty() }?.let { return ExternalLaunchRequest.ByGameId(it) }
        // Ignore URI `exe=` queries so external URI views can only launch already-registered IDs.
        @Suppress("UNUSED_EXPRESSION")
        uriQueryExe
        return null
    }

    internal fun isInsidePrivateAppDir(candidate: File, privateRoots: List<File>): Boolean {
        val target = runCatching {
            candidate.canonicalFile.toPath()
        }.getOrElse { candidate.toPath().toAbsolutePath().normalize() }
        return privateRoots.any { root ->
            val canonRoot = runCatching {
                root.canonicalFile.toPath()
            }.getOrElse { root.toPath().toAbsolutePath().normalize() }
            target.startsWith(canonRoot)
        }
    }

    fun dispatch(request: ExternalLaunchRequest, graph: AppGraph, hostContext: Context) {
        graph.scope.launch {
            try {
                val games = graph.sdk.library.games.filterNotNull().first()
                val targetGame: Game? =
                    when (request) {
                        is ExternalLaunchRequest.ByGameId -> {
                            games.firstOrNull { it.id == request.gameId }
                                ?: run {
                                    graph.messages.show(
                                        graph.string(R.string.msg_external_launch_missing_id, request.gameId),
                                        Message.Tone.Error,
                                    )
                                    null
                                }
                        }
                        is ExternalLaunchRequest.ByExePath -> {
                            val file = File(request.exePath)
                            val canon = canonicalPathOf(file)
                            val privateRoots =
                                listOfNotNull(
                                    hostContext.applicationContext.dataDir,
                                    hostContext.applicationContext.filesDir,
                                    hostContext.applicationContext.cacheDir,
                                    hostContext.applicationContext.noBackupFilesDir,
                                )
                            findGameByCanonicalExePath(games, file)
                                ?: if (isInsidePrivateAppDir(file, privateRoots)) {
                                    graph.messages.show(
                                        graph.string(R.string.msg_launch_failed, request.exePath),
                                        Message.Tone.Error,
                                    )
                                    null
                                } else {
                                    val displayName = GameLibrary.suggestTitle(file).ifBlank {
                                        file.name.ifBlank { canon }
                                    }
                                    graph.requestExternalAddConfirmation(
                                        PendingExternalAdd(
                                            file = File(canon),
                                            displayName = displayName,
                                            displayPath = canon,
                                        ),
                                    )
                                    null
                                }
                        }
                    }
                if (targetGame != null) {
                    launchWithGateCheck(targetGame, graph, hostContext)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                graph.messages.show(
                    graph.string(R.string.msg_launch_failed, e.message ?: e.javaClass.simpleName),
                    Message.Tone.Error,
                )
            }
        }
    }

    fun confirmAndLaunch(pending: PendingExternalAdd, graph: AppGraph, hostContext: Context) {
        graph.scope.launch {
            try {
                val game =
                    when (val added = graph.sdk.library.add(pending.file, title = pending.displayName)) {
                        is AddResult.Added -> {
                            graph.discovery.onExeExplicitlyAdded(pending.file)
                            added.game
                        }
                        is AddResult.AlreadyAdded -> added.game
                        is AddResult.Rejected -> {
                            graph.messages.show(
                                graph.string(R.string.msg_launch_failed, added.reason),
                                Message.Tone.Error,
                            )
                            null
                        }
                    }
                if (game != null) {
                    launchWithGateCheck(game, graph, hostContext)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                graph.messages.show(
                    graph.string(R.string.msg_launch_failed, e.message ?: e.javaClass.simpleName),
                    Message.Tone.Error,
                )
            }
        }
    }

    private fun launchWithGateCheck(game: Game, graph: AppGraph, hostContext: Context) {
        val target = LaunchTarget.Play(game)
        val missing = graph.launcher.missingComponent(target)
        if (missing != null) {
            val missingLabel = graph.string(missing.labelRes)
            graph.messages.show(
                graph.string(
                    R.string.gate_missing_message,
                    target.title,
                    game.arch.label,
                    missingLabel,
                    missing.milestone,
                ),
                Message.Tone.Warn,
            )
            return
        }
        graph.launcher.launch(target = target, hostContext = hostContext)
    }

    fun canPinShortcut(context: Context): Boolean =
        context.getSystemService(ShortcutManager::class.java)?.isRequestPinShortcutSupported == true

    fun pinGameShortcut(context: Context, graph: AppGraph, game: Game): Boolean {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return false
        if (!manager.isRequestPinShortcutSupported) return false
        val launchIntent =
            Intent(ACTION_LAUNCH_GAME, "amphora://launch?id=${Uri.encode(game.id)}".toUri())
                .setClass(context, MainActivity::class.java)
                .putExtra(EXTRA_GAME_ID, game.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val iconFile = graph.sdk.library.iconFile(game)
        val icon =
            if (iconFile.isFile) {
                BitmapFactory.decodeFile(iconFile.path)?.let(Icon::createWithBitmap)
            } else {
                null
            } ?: Icon.createWithResource(context, R.mipmap.ic_launcher)
        val info =
            ShortcutInfo.Builder(context, "amphora-game-${game.id}")
                .setShortLabel(game.title.take(25).ifBlank { game.exeName })
                .setLongLabel(game.title.ifBlank { game.exeName })
                .setIcon(icon)
                .setIntent(launchIntent)
                .build()
        return manager.requestPinShortcut(info, null)
    }
}
