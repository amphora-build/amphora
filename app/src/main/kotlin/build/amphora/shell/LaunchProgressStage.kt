package build.amphora.shell

import androidx.annotation.StringRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.amphora.CloudSyncOverlayState
import build.amphora.R
import build.amphora.library.GameArtwork
import build.amphora.library.HEADER_RATIO
import build.amphora.plugin.SyncPhase
import build.amphora.sdk.session.LaunchEstimate
import build.amphora.sdk.session.LaunchStep
import build.amphora.sdk.session.LaunchTarget
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraMark
import build.amphora.ui.components.Backdrop
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.EmberPaths
import build.amphora.ui.components.GameCover
import build.amphora.ui.components.LaunchEta
import build.amphora.ui.components.ProgressStep
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.SectionLabel
import build.amphora.ui.components.StepState
import build.amphora.ui.components.Wordmark
import build.amphora.ui.components.defaultCoverPalette
import build.amphora.ui.components.drawEmber
import build.amphora.ui.components.rememberAnimatorScale
import build.amphora.ui.format.Formats
import build.amphora.ui.theme.Amphora
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Launch progress on the flood while slow pre-launch work runs (cloud saves, plugin runtime,
 * the Windows environment, the game's prefix, shaders). It mirrors the session's boot screen
 * (`SessionBootScreen.kt` in `:sdk`) block for block: same backdrop glow, wordmark and clock, the
 * same cover with its ember, title and step list in the same places. The session then takes
 * over in place ([build.amphora.sdk.session.LaunchPresentation.hostShowsProgress]) and simply
 * carries on down the same list, so the hand-over never looks like a second loading screen.
 *
 * Keep the metrics here in step with the boot screen's when either changes.
 */
@Composable
internal fun LaunchProgressStage(
    target: LaunchTarget,
    title: String,
    artwork: GameArtwork,
    startedAt: Long,
    steps: List<LaunchStep>,
    step: LaunchStep?,
    estimate: LaunchEstimate?,
    preparingPlugin: Boolean,
    cloudSync: CloudSyncOverlayState?,
    onCancel: () -> Unit,
) {
    val colors = Amphora.colors
    val game = (target as? LaunchTarget.Play)?.game
    val seed = game?.id ?: title
    val glow = (artwork.palette ?: defaultCoverPalette(seed)).from
    val rows = stageRows(steps, step, game != null, preparingPlugin, cloudSync)
    var anchor by remember { mutableStateOf<Rect?>(null) }
    val motionScale = rememberAnimatorScale()
    val ember by animateFloatAsState(
        rows.count { it.state == StepState.Done }.toFloat() / rows.size,
        tween(600, easing = FastOutSlowInEasing),
        label = "ember",
    )
    val comet =
        if (motionScale > 0f) {
            rememberInfiniteTransition(label = "comet")
                .animateFloat(0f, 1f, infiniteRepeatable(tween(COMET_MS, easing = LinearEasing)), label = "cometPhase")
        } else {
            null
        }
    val emberPaths = remember { EmberPaths() }

    Box(Modifier.fillMaxSize()) {
        Backdrop(Modifier.fillMaxSize(), glow = glow) {
            Column(
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 32.dp, vertical = 24.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Wordmark()
                    Spacer(Modifier.weight(1f))
                    StageClock(startedAt)
                }
                Spacer(Modifier.height(24.dp))
                BoxWithConstraints(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    val onAnchor: (Rect) -> Unit = { anchor = it }
                    val shortLandscape = maxWidth > maxHeight && maxHeight < 480.dp && maxWidth > 560.dp
                    val status: @Composable (Modifier) -> Unit = { modifier ->
                        StageStatus(
                            title = title,
                            subtitle = game?.exeName
                                ?: (target as? LaunchTarget.Tool)?.let { stringResource(it.tool.detailRes) }.orEmpty(),
                            rows = rows,
                            estimate = estimate.takeIf { cloudSync == null && !preparingPlugin },
                            cloudSync = cloudSync,
                            onCancel = onCancel,
                            modifier = modifier,
                        )
                    }
                    if (maxWidth > 720.dp || shortLandscape) {
                        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(36.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    StageAnchor(
                                        game != null,
                                        seed,
                                        title,
                                        artwork,
                                        if (shortLandscape) 216.dp else 320.dp,
                                        onAnchor,
                                    )
                                    status(
                                        Modifier.weight(1f, fill = false)
                                            .widthIn(min = if (shortLandscape) 160.dp else 220.dp, max = 380.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            StageAnchor(game != null, seed, title, artwork, 236.dp, onAnchor)
                            status(Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val rect = anchor ?: return@Canvas
            val gap = EmberGap.toPx()
            drawEmber(
                rect.inflate(gap),
                AnchorCorner.toPx() + gap,
                EmberWidth.toPx(),
                colors.accent,
                ember,
                comet?.value,
                1f,
                emberPaths,
            )
        }
    }
}

/** One row of the stage's step list, and what the active one is doing right now. */
private data class StageRow(val label: String, val state: StepState, val detail: String? = null)

/**
 * The launch so far as one list: the SDK's preparation [steps] (one-time setup only when it is
 * needed), then starting the game and waiting for its first frame, which the boot screen carries
 * on with. Before the SDK takes over, the host's own work (cloud saves, plugin runtime) is the
 * detail of the first row.
 */
@Composable
private fun stageRows(
    steps: List<LaunchStep>,
    step: LaunchStep?,
    isGame: Boolean,
    preparingPlugin: Boolean,
    cloudSync: CloudSyncOverlayState?,
): List<StageRow> {
    val current = step ?: LaunchStep.Planning
    val prep = steps.filter { it != LaunchStep.Starting }.ifEmpty { listOf(LaunchStep.Planning) }
    val hostDetail =
        when {
            cloudSync != null ->
                stringResource(
                    when (cloudSync.progress?.phase) {
                        SyncPhase.DOWNLOADING -> R.string.cloud_sync_phase_downloading
                        SyncPhase.UPLOADING -> R.string.cloud_sync_phase_uploading
                        SyncPhase.COMMITTING -> R.string.cloud_sync_phase_committing
                        else -> R.string.cloud_sync_phase_checking
                    },
                )
            preparingPlugin -> stringResource(R.string.session_plugin_runtime_hint)
            else -> null
        }
    val rows =
        prep.map {
            val state =
                when {
                    it.ordinal < current.ordinal -> StepState.Done
                    it == current -> StepState.Active
                    else -> StepState.Pending
                }
            StageRow(stringResource(it.labelRes), state, if (it == LaunchStep.Planning) hostDetail else hintOf(it))
        }
    val starting = current == LaunchStep.Starting
    return rows +
        StageRow(
            stringResource(if (isGame) R.string.launch_step_start_game else R.string.launch_step_start_tool),
            if (starting) StepState.Active else StepState.Pending,
        ) +
        StageRow(
            stringResource(if (isGame) R.string.launch_step_first_frame else R.string.launch_step_desktop),
            StepState.Pending,
        )
}

@Composable
private fun hintOf(step: LaunchStep): String? = hintRes(step)?.let { stringResource(it) }

@StringRes
private fun hintRes(step: LaunchStep): Int? = when (step) {
    LaunchStep.Template -> R.string.session_template_hint
    LaunchStep.Prefix -> R.string.session_prefix_hint
    LaunchStep.Mono -> R.string.session_mono_hint
    LaunchStep.Shaders -> R.string.session_shaders_hint
    LaunchStep.Planning, LaunchStep.Starting -> null
}

/** The boot screen's anchor: the game's cover in the launcher's capsule shape, or the mark for tools. */
@Composable
private fun StageAnchor(
    isGame: Boolean,
    seed: String,
    title: String,
    artwork: GameArtwork,
    width: Dp,
    onBounds: (Rect) -> Unit,
) {
    val colors = Amphora.colors
    val tracked =
        Modifier.onGloballyPositioned { coords ->
            val b = coords.boundsInRoot()
            if (b.width > 0f && b.height > 0f) onBounds(b)
        }
    val shape = RoundedCornerShape(AnchorCorner)
    if (isGame) {
        GameCover(
            seed = seed,
            title = title,
            icon = artwork.icon,
            cover = artwork.cover,
            palette = artwork.palette,
            shape = shape,
            aspectRatio = HEADER_RATIO,
            modifier = Modifier.width(width).then(tracked),
        )
    } else {
        Box(
            Modifier
                .width(width * 0.36f)
                .aspectRatio(1f)
                .then(tracked)
                .clip(shape)
                .background(colors.surfaceRaised)
                .border(1.dp, colors.hairline, shape),
            contentAlignment = Alignment.Center,
        ) {
            AmphoraMark(Modifier.fillMaxWidth(0.42f))
        }
    }
}

@Composable
private fun StageStatus(
    title: String,
    subtitle: String,
    rows: List<StageRow>,
    estimate: LaunchEstimate?,
    cloudSync: CloudSyncOverlayState?,
    onCancel: () -> Unit,
    modifier: Modifier,
) {
    val colors = Amphora.colors
    Column(modifier.verticalScroll(rememberScrollState())) {
        SectionLabel(stringResource(R.string.launch_overline_starting), color = colors.textFaint)
        Spacer(Modifier.height(6.dp))
        Text(
            title,
            style = MaterialTheme.typography.headlineLarge.copy(fontSize = 30.sp, lineHeight = 36.sp),
            color = colors.text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            subtitle,
            style = Amphora.type.monoSmall,
            color = colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(24.dp))
        rows.forEach { ProgressStep(label = it.label, state = it.state, detail = it.detail) }
        val sync = cloudSync?.progress?.takeIf { it.totalBytes > 0L }
        if (sync != null) {
            Spacer(Modifier.height(10.dp))
            ProgressTrack(
                progress = (sync.doneBytes.toFloat() / sync.totalBytes.toFloat()).coerceIn(0f, 1f),
                ticks = false,
                height = 4.dp,
                modifier = Modifier.fillMaxWidth().widthIn(max = 260.dp),
            )
            Spacer(Modifier.height(6.dp))
            val totalFiles = sync.totalFiles.coerceAtLeast(1)
            Text(
                pluralStringResource(
                    R.plurals.cloud_sync_progress_detail,
                    totalFiles,
                    sync.doneFiles,
                    totalFiles,
                    Formats.bytes(sync.doneBytes),
                    Formats.bytes(sync.totalBytes),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
            )
        } else if (cloudSync != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                cloudSync.progress?.currentFile ?: stringResource(R.string.cloud_sync_checking_hint),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        } else if (estimate != null) {
            Spacer(Modifier.height(10.dp))
            LaunchEta(
                since = estimate.since,
                remainingMs = estimate.remainingMs,
                measured = estimate.measured,
                firstLaunch = estimate.firstLaunch,
            )
        }
        Spacer(Modifier.height(20.dp))
        // Everything shown here runs before the session takes over, so it can still be called
        // off (Back / gamepad B does the same).
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (cloudSync != null) {
                AmphoraButton(
                    text = stringResource(R.string.btn_skip_sync),
                    onClick = cloudSync.onSkip,
                    kind = ButtonKind.Ghost,
                )
            }
            AmphoraButton(
                text = stringResource(R.string.btn_cancel),
                onClick = onCancel,
                kind = ButtonKind.Ghost,
                icon = Icons.Outlined.Close,
            )
        }
    }
}

/** The boot screen's clock: time since the tap, so it runs on unbroken into the session. */
@Composable
private fun StageClock(since: Long) {
    val seconds by produceState(elapsed(since), since) {
        while (isActive) {
            value = elapsed(since)
            delay(1_000L)
        }
    }
    Text(
        Formats.clock(seconds),
        style = Amphora.type.monoLarge,
        color = Amphora.colors.textMuted,
    )
}

private fun elapsed(since: Long): Long = ((System.currentTimeMillis() - since) / 1000L).coerceAtLeast(0L)

/** The boot screen's anchor and ember metrics (`SessionOverlay.kt` in `:sdk`). */
private val AnchorCorner = 12.dp
private val EmberGap = 3.dp
private val EmberWidth = 1.5.dp
private const val COMET_MS = 1_600
