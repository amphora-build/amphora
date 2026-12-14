package build.amphora.library

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import build.amphora.LocalAppGraph
import build.amphora.R
import build.amphora.game.GameExeScanner
import build.amphora.sdk.engine.AddonState
import build.amphora.sdk.engine.RedistCatalog
import build.amphora.sdk.engine.RedistInstallState
import build.amphora.sdk.engine.RedistPackage
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.EndedSession
import build.amphora.sdk.session.LaunchStep
import build.amphora.sdk.session.LiveSession
import build.amphora.sdk.session.SessionPhase
import build.amphora.sdk.session.SessionProblem
import build.amphora.shell.rememberNow
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.Callout
import build.amphora.ui.components.IconAction
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.Tone
import build.amphora.ui.format.Formats
import build.amphora.ui.format.formatAgo
import build.amphora.ui.theme.Amphora
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The running session, with the two things one does with it: go back, or end it. */
@Composable
fun LiveSessionBanner(session: LiveSession, onResume: () -> Unit, onEnd: () -> Unit, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    val now by rememberNow()
    val ending = session.phase == SessionPhase.Ending
    Callout(
        title = session.title,
        modifier = modifier,
        tone = if (ending) Tone.Warn else Tone.Ok,
        pulse = true,
        overline = stringResource(session.phase.labelRes),
        detail =
        if (ending) {
            stringResource(R.string.session_banner_ending_detail)
        } else {
            session.desktop?.let { stringResource(R.string.session_desktop_size, it) }
                ?: stringResource(R.string.session_waiting_desktop)
        },
        detailMono = !ending,
        trailing = {
            Text(Formats.clock((now - session.startedAt) / 1000), style = Amphora.type.monoLarge, color = colors.text)
        },
        actions = {
            AmphoraButton(
                stringResource(if (ending) R.string.session_btn_ending else R.string.session_btn_end),
                onEnd,
                kind = ButtonKind.Danger,
                icon = Icons.Outlined.PowerSettingsNew,
                enabled = !ending,
            )
            AmphoraButton(
                stringResource(R.string.game_btn_resume),
                onResume,
                kind = ButtonKind.Primary,
                icon = Icons.Outlined.PlayArrow,
                enabled = !ending,
            )
        },
    )
}

/** Between "launch" and the session process reporting in. */
@Composable
fun LaunchingBanner(title: String, step: LaunchStep, modifier: Modifier = Modifier) {
    val hintRes =
        when (step) {
            LaunchStep.Template -> R.string.session_template_hint
            LaunchStep.Prefix -> R.string.session_prefix_hint
            LaunchStep.Mono -> R.string.session_mono_hint
            LaunchStep.Shaders -> R.string.session_shaders_hint
            else -> null
        }
    Callout(
        title = title,
        modifier = modifier,
        tone = Tone.Accent,
        pulse = true,
        overline = stringResource(R.string.session_banner_overline, stringResource(step.labelRes)),
        detail = hintRes?.let { stringResource(it) },
    ) {
        ProgressTrack(null, ticks = false, height = 4.dp)
    }
}

/**
 * The session that just ended. A start that never reached the desktop is a
 * failure and says so; the log is one tap away either way.
 */
@Composable
fun EndedSessionBanner(
    session: EndedSession,
    onOpenLog: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    mono: MonoOffer? = null,
    onSwitchExecutable: ((Game) -> Unit)? = null,
) {
    val graph = LocalAppGraph.current
    val now by rememberNow(periodMillis = 30_000)
    val problem = session.problem
    val logHints by produceState<Pair<String?, CpuCapHint?>>(initialValue = null to null, session.id, problem) {
        val needMissingDll = problem == SessionProblem.MissingDll
        val needCpuCap = problem == null && session.reachedDesktop
        value =
            if (needMissingDll || needCpuCap) {
                val tailText =
                    runCatching { graph.sdk.logs.tail(session.id) }
                        .getOrNull()
                        ?.joinToString("\n")
                val dll = if (needMissingDll && tailText != null) SessionHints.extractMissingDll(tailText) else null
                val cap = if (needCpuCap && tailText != null) SessionHints.extractOemCpuCap(tailText) else null
                dll to cap
            } else {
                null to null
            }
    }
    val missingDll = logHints.first
    val cpuCapHint = logHints.second
    val libraryGames by graph.sdk.library.games.collectAsStateWithLifecycle()
    val redistState by graph.sdk.redist.state.collectAsStateWithLifecycle()
    val targetGame = session.gameId?.let { gid -> libraryGames?.firstOrNull { it.id == gid } }
    val otherExeCount by produceState(initialValue = 0, session.id, targetGame?.exePath, onSwitchExecutable) {
        val g = targetGame
        value =
            if (g != null && onSwitchExecutable != null &&
                problem != SessionProblem.MissingDll && problem != SessionProblem.MissingMono &&
                (!session.reachedDesktop || problem == SessionProblem.AppCrash || session.seconds < 15L)
            ) {
                withContext(Dispatchers.IO) {
                    GameExeScanner.scan(g, graph.sdk.library::inspect).count { !it.isCurrent }
                }
            } else {
                0
            }
    }
    val switchTarget =
        if (targetGame != null && onSwitchExecutable != null &&
            GameExeScanner.shouldSuggestExeSwitch(session, otherExeCount)
        ) {
            targetGame to onSwitchExecutable
        } else {
            null
        }
    val matchedRedist =
        if (problem == SessionProblem.MissingDll && missingDll != null && targetGame != null) {
            RedistCatalog.matchDll(missingDll, targetGame.arch)
        } else {
            null
        }
    val failed = !session.reachedDesktop || problem != null
    val titleRes =
        when {
            !session.reachedDesktop -> R.string.session_ended_failed
            problem != null -> R.string.session_ended_problem
            else -> R.string.session_ended_ok
        }
    val detailText =
        when {
            problem != null && session.reachedDesktop ->
                stringResource(
                    R.string.session_ended_problem_detail,
                    stringResource(problem.labelRes),
                    Formats.clock(session.seconds),
                )
            problem != null -> stringResource(problem.labelRes)
            !session.reachedDesktop -> stringResource(R.string.session_ended_failed_detail)
            else ->
                stringResource(
                    R.string.session_ended_ok_detail,
                    Formats.clock(session.seconds),
                    formatAgo(session.endedAt, now),
                )
        }
    Callout(
        title = stringResource(titleRes, session.title),
        modifier = modifier,
        tone = if (failed) Tone.Danger else Tone.Neutral,
        detail = detailText,
        detailTone = if (failed) Tone.Danger else null,
        trailing = {
            AmphoraButton(
                stringResource(R.string.session_btn_log),
                onOpenLog,
                kind = ButtonKind.Ghost,
                size = ButtonSize.Compact,
                icon = Icons.AutoMirrored.Outlined.Article,
            )
            IconAction(Icons.Outlined.Close, stringResource(R.string.btn_close), onDismiss)
        },
    ) {
        if (problem == SessionProblem.MissingMono && mono?.size != null) {
            MonoAction(mono)
        }
        if (matchedRedist != null && targetGame != null) {
            RedistAction(
                pack = matchedRedist,
                gameId = targetGame.id,
                state = redistState,
                onInstall = { graph.installRedist(targetGame, matchedRedist) },
            )
        }
        if (switchTarget != null) {
            val (gameToSwitch, onSwitch) = switchTarget
            Text(
                pluralStringResource(R.plurals.session_hint_wrong_exe, otherExeCount, otherExeCount),
                style = MaterialTheme.typography.bodySmall,
                color = Amphora.colors.textMuted,
            )
            Spacer(Modifier.height(6.dp))
            AmphoraButton(
                stringResource(R.string.session_btn_switch_exe),
                { onSwitch(gameToSwitch) },
                kind = ButtonKind.Primary,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.SwapHoriz,
            )
        }
        val showPhantomHint =
            switchTarget == null &&
                (problem == SessionProblem.ProcessLimit || (!session.reachedDesktop && problem == null))
        val hintText =
            when {
                switchTarget != null -> null
                problem == SessionProblem.MissingDll && missingDll != null ->
                    stringResource(R.string.session_hint_missing_dll_named, missingDll)
                problem == SessionProblem.MissingDll ->
                    stringResource(R.string.session_hint_missing_dll)
                problem == SessionProblem.OutOfMemory ->
                    stringResource(R.string.session_hint_oom)
                problem == SessionProblem.VulkanFailed ->
                    stringResource(R.string.session_hint_vulkan)
                showPhantomHint ->
                    stringResource(R.string.session_hint_phantom_kill)
                cpuCapHint != null ->
                    stringResource(
                        R.string.session_hint_cpu_cap,
                        cpuCapHint.primePercent,
                        cpuCapHint.scalingGhz,
                        cpuCapHint.maxGhz,
                    )
                else -> null
            }
        if (hintText != null) {
            Text(hintText, style = MaterialTheme.typography.bodySmall, color = Amphora.colors.textMuted)
        }
        if (showPhantomHint) {
            val ctx = LocalContext.current
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AmphoraButton(
                    stringResource(R.string.session_btn_battery_settings),
                    {
                        val intent =
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { ctx.startActivity(intent) }
                    },
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.Compact,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    AmphoraButton(
                        stringResource(R.string.session_btn_dev_options),
                        {
                            val devIntent =
                                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            if (runCatching { ctx.startActivity(devIntent) }.isFailure) {
                                runCatching {
                                    ctx.startActivity(
                                        Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                            }
                        },
                        kind = ButtonKind.Ghost,
                        size = ButtonSize.Compact,
                    )
                }
            }
        }
    }
}

/** Wine Mono as a `MissingMono` session end offers it: where it is, its download size, how to get it. */
data class MonoOffer(val state: AddonState, val size: Long?, val onInstall: () -> Unit)

/** One click from "requires Wine Mono" to having it: install, progress, then "launch again". */
@Composable
private fun MonoAction(offer: MonoOffer, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    Column(modifier.fillMaxWidth()) {
        when (val state = offer.state) {
            AddonState.Unavailable, AddonState.Checking -> Unit
            is AddonState.Downloading -> {
                Text(
                    stringResource(R.string.mono_downloading, Formats.percent(state.progress)),
                    style = Amphora.type.monoSmall,
                    color = colors.textMuted,
                )
                Spacer(Modifier.height(6.dp))
                ProgressTrack(state.progress, ticks = false, height = 4.dp)
            }
            is AddonState.Installing -> {
                Text(
                    stringResource(R.string.mono_installing),
                    style = Amphora.type.monoSmall,
                    color = colors.textMuted,
                )
                Spacer(Modifier.height(6.dp))
                ProgressTrack(null, ticks = false, height = 4.dp)
            }
            is AddonState.Installed ->
                Text(
                    stringResource(R.string.mono_installed_relaunch),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.ok,
                )
            is AddonState.NotInstalled, is AddonState.Failed -> {
                if (state is AddonState.Failed) {
                    Text(
                        stringResource(R.string.mono_failed, state.error.message(LocalContext.current)),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.danger,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                AmphoraButton(
                    stringResource(R.string.mono_btn_install, Formats.bytes(offer.size ?: 0)),
                    offer.onInstall,
                    kind = ButtonKind.Primary,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.Download,
                )
            }
        }
    }
}

/** One click from "missing VC++/DirectX DLL" to downloading from Microsoft CDN and installing into the game prefix. */
@Composable
private fun RedistAction(
    pack: RedistPackage,
    gameId: String,
    state: RedistInstallState,
    onInstall: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    val mine =
        when (state) {
            is RedistInstallState.Downloading -> state.pack.id == pack.id && state.gameId == gameId
            is RedistInstallState.Verifying -> state.pack.id == pack.id && state.gameId == gameId
            is RedistInstallState.Launching -> state.pack.id == pack.id && state.gameId == gameId
            is RedistInstallState.Started -> state.pack.id == pack.id && state.gameId == gameId
            is RedistInstallState.Failed -> state.pack.id == pack.id && state.gameId == gameId
            RedistInstallState.Idle -> false
        }
    val busyOther =
        !mine &&
            (
                state is RedistInstallState.Downloading ||
                    state is RedistInstallState.Verifying ||
                    state is RedistInstallState.Launching
                )
    Column(modifier.fillMaxWidth()) {
        when {
            mine && state is RedistInstallState.Downloading -> {
                Text(
                    stringResource(R.string.redist_downloading, pack.shortTitle, Formats.percent(state.progress)),
                    style = Amphora.type.monoSmall,
                    color = colors.textMuted,
                )
                Spacer(Modifier.height(6.dp))
                ProgressTrack(state.progress, ticks = false, height = 4.dp)
            }
            mine && state is RedistInstallState.Verifying -> {
                Text(
                    stringResource(R.string.redist_verifying, pack.shortTitle),
                    style = Amphora.type.monoSmall,
                    color = colors.textMuted,
                )
                Spacer(Modifier.height(6.dp))
                ProgressTrack(null, ticks = false, height = 4.dp)
            }
            mine && state is RedistInstallState.Launching -> {
                Text(
                    stringResource(R.string.redist_launching, pack.shortTitle),
                    style = Amphora.type.monoSmall,
                    color = colors.textMuted,
                )
                Spacer(Modifier.height(6.dp))
                ProgressTrack(null, ticks = false, height = 4.dp)
            }
            else -> {
                if (mine && state is RedistInstallState.Failed) {
                    Text(
                        stringResource(R.string.redist_failed, state.message),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.danger,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                AmphoraButton(
                    stringResource(R.string.redist_btn_install, pack.title, Formats.bytes(pack.size)),
                    onInstall,
                    kind = ButtonKind.Primary,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.Download,
                    enabled = !busyOther,
                )
            }
        }
    }
}
