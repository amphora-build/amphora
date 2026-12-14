package build.amphora.library

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.amphora.LocalAppGraph
import build.amphora.R
import build.amphora.sdk.engine.Component
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.EndedSession
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.settings.ResolvedSettings
import build.amphora.sdk.settings.SettingsCatalog
import build.amphora.shell.launchAnchor
import build.amphora.shell.quickActionTarget
import build.amphora.shell.rememberNow
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.GameCover
import build.amphora.ui.components.GameCoverBackdrop
import build.amphora.ui.components.GameStageMark
import build.amphora.ui.components.IconAction
import build.amphora.ui.components.StatusDot
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.components.pressScale
import build.amphora.ui.format.Formats
import build.amphora.ui.format.formatAgo
import build.amphora.ui.theme.Amphora
import build.amphora.ui.theme.CompactMaxWidth
import build.amphora.ui.theme.overlineCase
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Steam's library hero ratio (3840×1240, ≈3.1:1), capped so the Recent shelf stays above the fold. */
private const val SPOTLIGHT_RATIO = 3.1f

/** How long the spotlight keeps saying "just ended" (with the log at hand) after a session. */
private const val JUST_ENDED_MS = 10 * 60_000L

/**
 * Steam's library header (920×430): the art store plugins actually cache (store headers are the
 * same ≈2.14:1), and what Steam itself shows in Recent Games. Portrait sleeves would shrink that
 * art to a strip between blurred bands.
 */
internal const val HEADER_RATIO = 920f / 430f

/**
 * Height of the transparent stage the spotlight text sits on (the backdrop runs taller, under the
 * shelf). [shortViewport] is the viewport height of a short window (a phone on its side), null
 * otherwise: there the stage takes under half of it, whatever the width, so the play button and
 * the top of the shelf both stay above the fold.
 */
internal fun spotlightStageHeight(contentWidth: Dp, shortViewport: Dp? = null): Dp = when {
    shortViewport != null ->
        (shortViewport * SHORT_STAGE_FRACTION).coerceIn(SHORT_STAGE_MIN, SHORT_STAGE_MAX)
    contentWidth >= CompactMaxWidth -> (contentWidth / SPOTLIGHT_RATIO).coerceIn(248.dp, 300.dp)
    // Phones stack: an art band, then the text block rising a little into its fade.
    else -> contentWidth * COMPACT_ART_FRACTION + COMPACT_TEXT_BLOCK - COMPACT_TEXT_RISE
}

/**
 * Whether a stage [contentWidth] wide lays out side by side (text left, art right) rather than
 * stacked. A short window always does: stacking spends the height it does not have.
 */
internal fun stageSideBySide(contentWidth: Dp, short: Boolean): Boolean = short || contentWidth >= CompactMaxWidth

private const val SHORT_STAGE_FRACTION = 0.46f

/** Room for the status line, a one-line title and the action row. */
private val SHORT_STAGE_MIN = 132.dp
private val SHORT_STAGE_MAX = 180.dp

private const val COMPACT_ART_FRACTION = 0.40f
private val COMPACT_TEXT_BLOCK = 158.dp
private val COMPACT_TEXT_RISE = 30.dp

/**
 * The home screen's stage, drawn full-bleed behind the header and the top of the list (console
 * style: the game's art is the canvas, the chrome floats on it). Blurred wash of the art across
 * the whole width, the art itself sharp on the right (below the header band), feathered left and
 * down into the page canvas; crossfades when the spotlight changes and drifts up and fades as the
 * list carries its stage away ([stage], read only in the draw phase).
 */
@Composable
internal fun SpotlightBackdrop(
    game: Game,
    artwork: GameArtwork,
    height: Dp,
    headerBand: Dp,
    stage: StageScroll,
    modifier: Modifier = Modifier,
) = SpotlightBackdrop(game.id, game.title, artwork, height, headerBand, stage, modifier)

/** [SpotlightBackdrop] for anything with art (a store's featured game): [seed] keys the crossfade. */
@Composable
internal fun SpotlightBackdrop(
    seed: String,
    title: String,
    artwork: GameArtwork,
    height: Dp,
    headerBand: Dp,
    stage: StageScroll,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(height)
            .graphicsLayer {
                // Draw phase only: scrolling invalidates this layer, never the backdrop's content.
                // A zero-alpha layer is skipped by the renderer, so a scrolled-away stage costs nothing.
                val scroll = stage.px().coerceAtMost(stage.extentPx)
                translationY = -scroll * 0.5f
                alpha = stage.alpha(scroll)
                compositingStrategy = CompositingStrategy.Offscreen
            }
            .drawWithContent {
                drawContent()
                // Fade the whole stage out into the page (canvas, glow and grain) instead of
                // painting a canvas-colored band that would show as a seam over the grain.
                drawRect(
                    Brush.verticalGradient(0.0f to Color.Black, 0.52f to Color.Black, 1.0f to Color.Transparent),
                    blendMode = BlendMode.DstIn,
                )
            },
    ) {
        val wide = stageSideBySide(maxWidth, Amphora.layout.short)
        // Each frame carries its own game and art, so the outgoing frame keeps showing the old game
        // while the new one fades in over it. A new image for the same game (card cover upgraded to
        // the stage hero) is a frame of its own too: it fades in instead of popping.
        AnimatedContent(
            targetState = StageFrame(seed, title, artwork),
            contentKey = { it.seed to it.artwork.stageArt },
            // The outgoing frame holds fully opaque under the incoming one: no dip to the canvas mid-way.
            transitionSpec = { fadeIn(tween(320)) togetherWith fadeOut(tween(120, delayMillis = 320)) },
            label = "spotlight-backdrop",
        ) { frame ->
            val art = frame.artwork
            // A title-less hero is made to sit under chrome: it spans the whole stage, header included.
            val hero = art.hero != null
            val artWidth = if (wide && !hero) maxWidth * 0.64f else maxWidth
            val artHeight = when {
                wide && hero -> height
                wide -> height - ART_TOP_INSET
                hero -> headerBand + artWidth * COMPACT_ART_FRACTION
                else -> artWidth * COMPACT_ART_FRACTION
            }
            val artTop = when {
                hero -> 0.dp
                wide -> ART_TOP_INSET
                else -> headerBand
            }
            Box(Modifier.fillMaxWidth().height(height)) {
                GameCoverBackdrop(
                    seed = frame.seed,
                    palette = art.palette,
                    blurredFill = art.fill,
                    art = art.stageArt,
                    modifier = Modifier.matchParentSize(),
                )
                SpotlightArt(
                    seed = frame.seed,
                    title = frame.title,
                    artwork = art,
                    wide = wide,
                    width = artWidth,
                    height = artHeight,
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = artTop),
                )
            }
        }
        // Text side and page edge: the art melts into the canvas rather than ending at a frame.
        Box(
            Modifier.matchParentSize().background(
                if (wide) {
                    Brush.horizontalGradient(
                        0.0f to colors.canvas.copy(alpha = 0.92f),
                        0.34f to colors.canvas.copy(alpha = 0.62f),
                        0.58f to Color.Transparent,
                    )
                } else {
                    Brush.verticalGradient(0.40f to Color.Transparent, 0.70f to colors.canvas.copy(alpha = 0.50f))
                },
            ),
        )
        Box(
            Modifier.matchParentSize().background(
                Brush.verticalGradient(
                    0.0f to colors.canvas.copy(alpha = 0.88f),
                    0.16f to colors.canvas.copy(alpha = 0.44f),
                    0.32f to Color.Transparent,
                ),
            ),
        )
    }
}

/** The sharp art starts below the header band, so the header never sits on a logo. */
private val ART_TOP_INSET = 56.dp

/** One spotlight frame: the game and the art it was drawn with. */
private data class StageFrame(val seed: String, val title: String, val artwork: GameArtwork)

/**
 * The spotlight's text on the stage: status, title, when, the actions and the run profile,
 * bottom-left over [SpotlightBackdrop]. No frame: the backdrop is the frame.
 */
@Composable
internal fun SpotlightBanner(
    game: Game,
    sourceLabel: String?,
    artwork: GameArtwork,
    resolved: ResolvedSettings?,
    running: Boolean,
    canLaunch: Boolean,
    onOpen: () -> Unit,
    onPlay: (Rect?) -> Unit,
    onResume: () -> Unit,
    height: Dp,
    modifier: Modifier = Modifier,
    justEnded: EndedSession? = null,
    onOpenLog: (String) -> Unit = {},
    promoteExeName: String? = null,
    onPromoteExe: (() -> Unit)? = null,
    onMore: () -> Unit = {},
) {
    val short = Amphora.layout.short
    BoxWithConstraints(modifier.fillMaxWidth().height(height), contentAlignment = Alignment.BottomStart) {
        val wide = stageSideBySide(maxWidth, short)
        Box(
            Modifier
                .widthIn(max = if (wide) maxWidth * 0.58f else maxWidth)
                .padding(bottom = 8.dp)
                .quickActionTarget(onMore),
        ) {
            SpotlightText(
                game,
                sourceLabel,
                artwork,
                resolved,
                running,
                canLaunch,
                wide,
                short,
                onOpen,
                onPlay,
                onResume,
                justEnded,
                onOpenLog,
                promoteExeName,
                onPromoteExe,
                onMore,
            )
        }
    }
}

/** The key art: the store cover (or the generated sleeve) feathered into the stage. */
@Composable
private fun SpotlightArt(
    seed: String,
    title: String,
    artwork: GameArtwork,
    wide: Boolean,
    width: Dp,
    height: Dp,
    modifier: Modifier,
) {
    Box(
        modifier
            .width(width)
            .height(height)
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                val hero = artwork.hero != null
                if (wide && !hero) {
                    drawRect(
                        Brush.horizontalGradient(0.0f to Color.Transparent, 0.40f to Color.Black),
                        blendMode = BlendMode.DstIn,
                    )
                }
                drawRect(
                    Brush.verticalGradient(
                        0.0f to if (hero) Color.Black else Color.Transparent,
                        0.16f to Color.Black,
                        0.62f to Color.Black,
                        1.0f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
    ) {
        if (artwork.stageArt == null) {
            // No wide art: a stage-scale mark rather than a card's sleeve with a tile lost in it.
            GameStageMark(
                seed = seed,
                title = title,
                icon = artwork.icon,
                palette = artwork.palette,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            GameCover(
                seed = seed,
                title = title,
                icon = artwork.icon,
                cover = artwork.stageArt,
                palette = artwork.palette,
                blurredFill = artwork.fill,
                shape = RectangleShape,
                bordered = false,
                aspectRatio = width / height,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun SpotlightText(
    game: Game,
    sourceLabel: String?,
    artwork: GameArtwork,
    resolved: ResolvedSettings?,
    running: Boolean,
    canLaunch: Boolean,
    wide: Boolean,
    // A short window: the status, a one-line title and the actions; "when and how" yields its line.
    dense: Boolean,
    onOpen: () -> Unit,
    onPlay: (Rect?) -> Unit,
    onResume: () -> Unit,
    justEnded: EndedSession?,
    onOpenLog: (String) -> Unit,
    promoteExeName: String?,
    onPromoteExe: (() -> Unit)?,
    onMore: () -> Unit,
) {
    val colors = Amphora.colors
    val now by rememberNow(periodMillis = 60_000)
    val ended = justEnded?.takeIf { now - it.endedAt < JUST_ENDED_MS }
    var playBounds by remember { mutableStateOf<Rect?>(null) }
    val meta = buildList {
        if (ended == null) game.lastPlayedAt?.let { add(formatAgo(it, now)) }
        if (game.playSeconds > 0L) add(formatSpotlightPlaytime(game.playSeconds))
    }.joinToString(" · ").ifEmpty { stringResource(R.string.library_never_played) }
    val buttonSize = if (wide && !dense) ButtonSize.Large else ButtonSize.Regular
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (running || ended != null) StatusDot(Tone.Ok, pulse = running, size = 6.dp)
            Text(
                when {
                    running -> stringResource(R.string.pill_running)
                    ended != null -> stringResource(R.string.library_spotlight_just_ended, Formats.clock(ended.seconds))
                    // The shelf below is already titled "Recently played": the stage invites back in.
                    game.lastPlayedAt != null -> stringResource(R.string.library_hero_continue)
                    else -> stringResource(R.string.library_hero_ready)
                }.overlineCase(),
                style = Amphora.type.overline,
                color = if (running || ended != null) colors.ok else colors.textMuted,
            )
            if (sourceLabel != null) Tag(sourceLabel, tone = Tone.Accent)
        }
        StageTitle(game.title, artwork, wide, dense = dense)
        // When and how long (sans) | how it runs (mono): one baseline, split by a hairline.
        if (!dense) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    meta,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textMuted,
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline(),
                )
                if (wide) {
                    Box(Modifier.width(1.dp).height(12.dp).background(colors.hairlineStrong))
                    Text(
                        spotlightSpec(game, resolved),
                        style = Amphora.type.monoSmall,
                        color = colors.textFaint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.alignByBaseline(),
                    )
                }
            }
        }
        Spacer(Modifier.height(if (wide && !dense) 10.dp else 6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (running) {
                AmphoraButton(
                    stringResource(R.string.game_btn_resume),
                    onClick = onResume,
                    kind = ButtonKind.Primary,
                    size = buttonSize,
                    icon = Icons.Outlined.PlayArrow,
                )
            } else {
                AmphoraButton(
                    stringResource(R.string.game_btn_play),
                    onClick = { onPlay(playBounds) },
                    modifier =
                    Modifier.launchAnchor(LocalAppGraph.current.launcher.anchors, LaunchTarget.Play(game)) {
                        playBounds = it
                    },
                    kind = ButtonKind.Primary,
                    size = buttonSize,
                    icon = Icons.Outlined.PlayArrow,
                    enabled = canLaunch,
                )
            }
            AmphoraButton(
                stringResource(R.string.library_hero_details),
                onClick = onOpen,
                kind = ButtonKind.Secondary,
                size = buttonSize,
                icon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            )
            if (ended != null) {
                if (promoteExeName != null && onPromoteExe != null) {
                    AmphoraButton(
                        stringResource(R.string.library_btn_promote_exe, promoteExeName),
                        onClick = onPromoteExe,
                        kind = ButtonKind.Secondary,
                        size = buttonSize,
                        icon = Icons.Outlined.SwapHoriz,
                    )
                }
                AmphoraButton(
                    stringResource(R.string.session_btn_log),
                    onClick = { onOpenLog(ended.id) },
                    kind = ButtonKind.Ghost,
                    size = buttonSize,
                    icon = Icons.AutoMirrored.Outlined.Article,
                )
            }
            IconAction(
                Icons.Outlined.MoreHoriz,
                stringResource(R.string.library_more_actions, game.title),
                onClick = onMore,
            )
        }
    }
}

/** The run profile as one line: delegated to the single [RunProfile] formatter. */
@Composable
private fun spotlightSpec(game: Game, resolved: ResolvedSettings?): String = RunProfile.spotlightLine(game, resolved)

@Composable
internal fun formatSpotlightPlaytime(seconds: Long): String {
    val mins = seconds / 60L
    return when {
        mins < 1L -> stringResource(R.string.playtime_less_than_min)
        mins < 60L -> stringResource(R.string.playtime_minutes, mins)
        else -> stringResource(R.string.playtime_hours_minutes, mins / 60L, mins % 60L)
    }
}

/**
 * Recently played, as a shelf of capsules under the spotlight: the shelf browses the stage, it
 * does not leave the page. D-pad focus puts a game in the spotlight after it settles for a beat;
 * touch has no focus to preview with, so the first tap on a capsule spotlights it and a tap on the
 * spotlit capsule (or A on it) opens the game. The stage art of the spotlit game's neighbours is
 * warmed ahead; nothing on this shelf launches a game.
 */
@Composable
internal fun RecentShelf(
    games: List<Game>,
    selectedId: String?,
    artworkOf: @Composable (Game) -> GameArtwork,
    onSelect: (String) -> Unit,
    onOpen: (String) -> Unit,
    onQuick: (Game) -> Unit,
    capsuleWidth: Dp,
    modifier: Modifier = Modifier,
    onPrefetch: (Game) -> Unit = {},
) {
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val currentOnSelect by rememberUpdatedState(onSelect)
    var pendingSelect by remember { mutableStateOf<Job?>(null) }
    // A just-played game jumps to the front; keyed items would otherwise keep it scrolled off-screen.
    LaunchedEffect(games.firstOrNull()?.id) { state.scrollToItem(0) }
    LaunchedEffect(selectedId, games) {
        val at = games.indexOfFirst { it.id == selectedId }
        if (at >= 0) listOfNotNull(games.getOrNull(at + 1), games.getOrNull(at - 1)).forEach(onPrefetch)
    }
    val bleed = SHELF_BLEED
    LazyRow(
        modifier
            .fillMaxWidth()
            // Room for the focus ring that traces outside each capsule, without shifting the row.
            .horizontalBleed(bleed)
            // Read in the draw phase: a shelf that fits needs neither the fade nor its offscreen layer.
            .graphicsLayer {
                compositingStrategy = if (state.canScrollBackward || state.canScrollForward) {
                    CompositingStrategy.Offscreen
                } else {
                    CompositingStrategy.Auto
                }
            }
            .drawWithContent {
                drawContent()
                val fadeStart = state.canScrollBackward
                val fadeEnd = state.canScrollForward
                if (!fadeStart && !fadeEnd) return@drawWithContent
                // The row's cut edge fades out instead of slicing a title mid-word.
                val fade = 32.dp.toPx() / size.width
                drawRect(
                    Brush.horizontalGradient(
                        0f to if (fadeStart) Color.Transparent else Color.Black,
                        fade to Color.Black,
                        1f - fade to Color.Black,
                        1f to if (fadeEnd) Color.Transparent else Color.Black,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
        state = state,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 8.dp, horizontal = bleed + 2.dp),
    ) {
        items(games, key = { it.id }, contentType = { "capsule" }) { game ->
            ShelfCapsule(
                game = game,
                artwork = artworkOf(game),
                selected = game.id == selectedId,
                width = capsuleWidth,
                onFocus = {
                    pendingSelect?.cancel()
                    pendingSelect = scope.launch {
                        delay(SHELF_FOCUS_SETTLE_MS)
                        currentOnSelect(game.id)
                    }
                },
                onClick = {
                    pendingSelect?.cancel()
                    if (game.id == selectedId) onOpen(game.id) else currentOnSelect(game.id)
                },
                onQuick = { onQuick(game) },
            )
        }
    }
}

/** How far the shelf reaches into the page gutter on each side, for its capsules' focus rings. */
private val SHELF_BLEED = 6.dp

/** How long D-pad focus rests on a capsule before the stage follows it. */
private const val SHELF_FOCUS_SETTLE_MS = 120L

/** Lays the content out [bleed] wider than offered on both sides, without taking more room. */
private fun Modifier.horizontalBleed(bleed: Dp): Modifier = layout { measurable, constraints ->
    val extra = bleed.roundToPx()
    val wider =
        if (constraints.hasBoundedWidth) {
            constraints.copy(minWidth = constraints.minWidth + extra * 2, maxWidth = constraints.maxWidth + extra * 2)
        } else {
            constraints
        }
    val placeable = measurable.measure(wider)
    val width = (placeable.width - extra * 2).coerceAtLeast(0)
    layout(width, placeable.height) { placeable.place(-extra, 0) }
}

/**
 * One shelf capsule. The accent ring belongs to controller focus alone (traced outside the art,
 * like every card); the spotlit game is marked by full brightness, a firmer edge and an accent tick
 * under the art. Nothing scales, so covers and titles share one left edge.
 */
@Composable
private fun ShelfCapsule(
    game: Game,
    artwork: GameArtwork,
    selected: Boolean,
    width: Dp,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    onQuick: () -> Unit,
) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.medium
    val lift by animateFloatAsState(if (selected) 1f else 0f, tween(200), label = "capsule-lift")
    Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier
                .onFocusChanged { if (it.isFocused) onFocus() }
                .quickActionTarget(onQuick)
                .pressScale(
                    onClick = onClick,
                    onClickLabel = stringResource(
                        if (selected) R.string.library_open_game else R.string.library_spotlight_game,
                        game.title,
                    ),
                    focusShape = shape,
                    onLongClick = onQuick,
                    onLongClickLabel = stringResource(R.string.library_more_actions, game.title),
                )
                .graphicsLayer { alpha = 0.72f + 0.28f * lift }
                .border(1.dp, if (selected) colors.hairlineStrong else colors.hairline, shape),
        ) {
            GameCover(
                seed = game.id,
                title = game.title,
                icon = artwork.icon,
                cover = artwork.cover,
                palette = artwork.palette,
                blurredFill = artwork.fill,
                shape = shape,
                bordered = false,
                aspectRatio = HEADER_RATIO,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Box(
            Modifier
                .padding(start = 2.dp)
                .width(24.dp)
                .height(3.dp)
                .graphicsLayer {
                    scaleX = lift
                    alpha = lift
                    transformOrigin = TransformOrigin(0f, 0.5f)
                }
                .clip(CircleShape)
                .background(colors.accent),
        )
        Text(
            game.title,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) colors.text else colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

/** Shelf tiles: about four and a half across, so the row reads as browsable at a glance. */
internal fun shelfCapsuleWidth(contentWidth: Dp): Dp =
    if (contentWidth < CompactMaxWidth) 168.dp else (contentWidth / 4.6f).coerceIn(176.dp, 232.dp)

/**
 * A stage's title: the game's transparent logo when it has one (console style, the mark is the
 * title), else the name in type. Store covers already print their logo, so next to one the name
 * steps down a size rather than compete with it.
 */
@Composable
internal fun StageTitle(
    title: String,
    artwork: GameArtwork,
    wide: Boolean,
    modifier: Modifier = Modifier,
    dense: Boolean = false,
) {
    val logo = artwork.logo
    if (logo != null) {
        Column(modifier) {
            Image(
                bitmap = logo,
                contentDescription = title,
                contentScale = ContentScale.Fit,
                alignment = Alignment.CenterStart,
                modifier = Modifier
                    .padding(vertical = 4.dp)
                    .heightIn(
                        max = when {
                            dense -> 48.dp
                            wide -> 96.dp
                            else -> 64.dp
                        },
                    )
                    .widthIn(max = if (wide) 380.dp else 260.dp),
            )
            // A logo prints the store's Latin name; a localized (CJK) title would otherwise
            // appear nowhere on the stage, so it rides under the mark.
            if (title.any(Char::isCjk)) {
                Text(
                    title,
                    style = if (dense) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                    color = Amphora.colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        return
    }
    Text(
        title,
        style = when {
            dense || !wide -> MaterialTheme.typography.headlineSmall
            artwork.cover != null && artwork.hero == null -> MaterialTheme.typography.headlineMedium
            else -> MaterialTheme.typography.headlineLarge
        },
        color = Amphora.colors.text,
        maxLines = if (dense) 1 else 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * A non-game page's stage text (a store front's featured game, the store hub's latest install):
 * eyebrow and [tags], title, byline and [actions], bottom-left over a [SpotlightBackdrop]. Wide
 * stages are [height] tall; compact ones clear [artBand] first and flow.
 */
@Composable
internal fun ShowcaseStage(
    eyebrow: String,
    title: String,
    byline: String?,
    wide: Boolean,
    height: Dp,
    artBand: Dp,
    tags: @Composable RowScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit,
) {
    val colors = Amphora.colors
    val content = @Composable {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(eyebrow.overlineCase(), style = Amphora.type.overline, color = colors.textMuted)
                tags()
            }
            Text(
                title,
                style = if (wide) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineSmall,
                color = colors.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!byline.isNullOrEmpty()) {
                Text(byline, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted, maxLines = 1)
            }
            Spacer(Modifier.height(8.dp))
            // Wraps instead of clipping when a phone cannot fit every action on one line.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                actions()
            }
        }
    }
    if (wide) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(height), contentAlignment = Alignment.BottomStart) {
            Box(Modifier.widthIn(max = maxWidth * 0.56f).padding(bottom = 8.dp)) { content() }
        }
    } else {
        Column(Modifier.fillMaxWidth()) {
            Spacer(Modifier.height(artBand))
            content()
        }
    }
}

/** Han, kana and Hangul: scripts a store logo's Latin wordmark never spells. */
private fun Char.isCjk(): Boolean = when (Character.UnicodeScript.of(code)) {
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
    Character.UnicodeScript.HANGUL,
    -> true
    else -> false
}
