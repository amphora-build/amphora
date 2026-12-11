package build.amphora.library

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.graphicsLayer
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
import build.amphora.shell.rememberNow
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.GameCover
import build.amphora.ui.components.GameCoverBackdrop
import build.amphora.ui.components.StatusDot
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.components.focusableClick
import build.amphora.ui.format.Formats
import build.amphora.ui.format.formatAgo
import build.amphora.ui.theme.Amphora
import build.amphora.ui.theme.overlineCase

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
 * The home screen's spotlight: one game as a cinematic band, key art on the right melting left
 * into its own blurred wash, the title, when it was last played and the two actions on the left,
 * and the run profile as a single quiet mono line. Compact screens stack the art above the text.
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
    modifier: Modifier = Modifier,
    justEnded: EndedSession? = null,
    onOpenLog: (String) -> Unit = {},
) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.large
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.hairlineStrong, shape)
            .focusableClick(
                shape,
                onClickLabel = stringResource(R.string.library_open_game, game.title),
                onClick = onOpen,
            ),
    ) {
        val wide = maxWidth >= 600.dp
        val artWidth = if (wide) maxWidth * 0.62f else maxWidth
        val height = if (wide) (maxWidth / SPOTLIGHT_RATIO).coerceIn(224.dp, 284.dp) else maxWidth * 0.40f
        AnimatedContent(
            targetState = game.id,
            transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(180)) },
            label = "spotlight-art",
        ) { id ->
            Box(Modifier.fillMaxWidth().height(height)) {
                GameCoverBackdrop(
                    seed = id,
                    palette = artwork.palette,
                    art = artwork.cover,
                    modifier = Modifier.matchParentSize(),
                )
                SpotlightArt(
                    game = game,
                    artwork = artwork,
                    wide = wide,
                    width = artWidth,
                    height = height,
                    modifier = Modifier.align(Alignment.TopEnd),
                )
                Box(
                    Modifier.matchParentSize().background(
                        if (wide) {
                            Brush.horizontalGradient(
                                0.0f to colors.surface.copy(alpha = 0.94f),
                                0.38f to colors.surface.copy(alpha = 0.74f),
                                0.62f to Color.Transparent,
                            )
                        } else {
                            Brush.verticalGradient(
                                0.35f to Color.Transparent,
                                1.0f to colors.surface.copy(alpha = 0.96f),
                            )
                        },
                    ),
                )
            }
        }
        val text = @Composable {
            SpotlightText(
                game,
                sourceLabel,
                resolved,
                running,
                canLaunch,
                wide,
                onOpen,
                onPlay,
                onResume,
                justEnded,
                onOpenLog,
            )
        }
        if (wide) {
            Box(
                Modifier
                    .height(height)
                    .widthIn(max = maxWidth * 0.56f)
                    .padding(horizontal = 28.dp, vertical = 24.dp),
                contentAlignment = Alignment.BottomStart,
            ) { text() }
        } else {
            Column {
                Spacer(Modifier.height(height - 40.dp))
                Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) { text() }
            }
        }
    }
}

/** The key art: the store cover (or the generated sleeve) feathered into the band. */
@Composable
private fun SpotlightArt(game: Game, artwork: GameArtwork, wide: Boolean, width: Dp, height: Dp, modifier: Modifier) {
    Box(
        modifier
            .width(width)
            .height(height)
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                drawRect(
                    if (wide) {
                        Brush.horizontalGradient(0.0f to Color.Transparent, 0.42f to Color.Black)
                    } else {
                        Brush.verticalGradient(0.55f to Color.Black, 1.0f to Color.Transparent)
                    },
                    blendMode = BlendMode.DstIn,
                )
            },
    ) {
        GameCover(
            seed = game.id,
            title = game.title,
            icon = artwork.icon,
            cover = artwork.cover,
            palette = artwork.palette,
            shape = RectangleShape,
            bordered = false,
            aspectRatio = width / height,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun SpotlightText(
    game: Game,
    sourceLabel: String?,
    resolved: ResolvedSettings?,
    running: Boolean,
    canLaunch: Boolean,
    wide: Boolean,
    onOpen: () -> Unit,
    onPlay: (Rect?) -> Unit,
    onResume: () -> Unit,
    justEnded: EndedSession?,
    onOpenLog: (String) -> Unit,
) {
    val colors = Amphora.colors
    val now by rememberNow(periodMillis = 60_000)
    val ended = justEnded?.takeIf { now - it.endedAt < JUST_ENDED_MS }
    var playBounds by remember { mutableStateOf<Rect?>(null) }
    val meta = buildList {
        if (ended == null) game.lastPlayedAt?.let { add(formatAgo(it, now)) }
        if (game.playSeconds > 0L) add(formatSpotlightPlaytime(game.playSeconds))
    }.joinToString(" · ").ifEmpty { stringResource(R.string.library_never_played) }
    val buttonSize = if (wide) ButtonSize.Large else ButtonSize.Regular
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (running || ended != null) StatusDot(Tone.Ok, pulse = running, size = 6.dp)
            Text(
                when {
                    running -> stringResource(R.string.pill_running)
                    ended != null -> stringResource(R.string.library_spotlight_just_ended, Formats.clock(ended.seconds))
                    game.lastPlayedAt != null -> stringResource(R.string.library_hero_recent)
                    else -> stringResource(R.string.library_hero_ready)
                }.overlineCase(),
                style = Amphora.type.overline,
                color = if (running || ended != null) colors.ok else colors.textMuted,
            )
            if (sourceLabel != null) Tag(sourceLabel, tone = Tone.Accent)
        }
        Text(
            game.title,
            style = if (wide) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineSmall,
            color = colors.text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(meta, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted, maxLines = 1)
        Spacer(Modifier.height(if (wide) 10.dp else 6.dp))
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
                AmphoraButton(
                    stringResource(R.string.session_btn_log),
                    onClick = { onOpenLog(ended.id) },
                    kind = ButtonKind.Ghost,
                    size = buttonSize,
                    icon = Icons.AutoMirrored.Outlined.Article,
                )
            }
            if (wide) {
                Text(
                    spotlightSpec(game, resolved),
                    style = Amphora.type.monoSmall,
                    color = colors.textFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

/** The run profile as one line: what the player would otherwise open the game page to learn. */
@Composable
private fun spotlightSpec(game: Game, resolved: ResolvedSettings?): String {
    val graph = LocalAppGraph.current
    val canTranslate = remember(graph) { Component.Fex in graph.sdk.recipe.components }
    val arch = if (!game.arch.native && canTranslate) "${game.arch.label} · FEX" else game.arch.label
    if (resolved == null) return arch
    val res = when (val raw = resolved.value(SettingsCatalog.RESOLUTION)) {
        "screen" -> stringResource(R.string.game_profile_res_screen)
        "custom" -> resolved.value(SettingsCatalog.RESOLUTION_CUSTOM).ifEmpty { "1280x720" }.replace('x', '×')
        else -> raw.replace('x', '×')
    }
    val gfx = if (resolved.value("d3d.d3d11") == "wined3d") "WineD3D" else "DXVK"
    return listOf(res, gfx, arch).joinToString(" · ")
}

@Composable
private fun formatSpotlightPlaytime(seconds: Long): String {
    val mins = seconds / 60L
    return when {
        mins < 1L -> stringResource(R.string.playtime_less_than_min)
        mins < 60L -> stringResource(R.string.playtime_minutes, mins)
        else -> stringResource(R.string.playtime_hours_minutes, mins / 60L, mins % 60L)
    }
}

/**
 * Recently played, as a shelf of capsules under the spotlight. Focus (D-pad) or a first tap puts a
 * game in the spotlight; a tap on the game already there opens it, so touch never launches by
 * accident and the controller can browse without opening pages.
 */
@Composable
internal fun RecentShelf(
    games: List<Game>,
    selectedId: String?,
    artworkOf: @Composable (Game) -> GameArtwork,
    onSelect: (String) -> Unit,
    onOpen: (String) -> Unit,
    capsuleWidth: Dp,
    modifier: Modifier = Modifier,
) {
    val state = rememberLazyListState()
    // A just-played game jumps to the front; keyed items would otherwise keep it scrolled off-screen.
    LaunchedEffect(games.firstOrNull()?.id) { state.scrollToItem(0) }
    val fadeEnd = state.canScrollForward
    val fadeStart = state.canScrollBackward
    LazyRow(
        modifier
            .fillMaxWidth()
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                // The row's cut edge fades out instead of slicing a title mid-word.
                val fade = 56.dp.toPx() / size.width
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
        contentPadding = PaddingValues(vertical = 6.dp, horizontal = 2.dp),
    ) {
        items(games, key = { it.id }) { game ->
            ShelfCapsule(
                game = game,
                artwork = artworkOf(game),
                selected = game.id == selectedId,
                width = capsuleWidth,
                onFocus = { onSelect(game.id) },
                onClick = { if (game.id == selectedId) onOpen(game.id) else onSelect(game.id) },
            )
        }
    }
}

@Composable
private fun ShelfCapsule(
    game: Game,
    artwork: GameArtwork,
    selected: Boolean,
    width: Dp,
    onFocus: () -> Unit,
    onClick: () -> Unit,
) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.medium
    val lift by animateFloatAsState(if (selected) 1f else 0f, tween(200), label = "capsule-lift")
    Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier
                .graphicsLayer {
                    val s = 0.94f + 0.06f * lift
                    scaleX = s
                    scaleY = s
                    alpha = 0.72f + 0.28f * lift
                }
                .onFocusChanged { if (it.isFocused) onFocus() }
                .focusableClick(
                    shape,
                    onClickLabel = stringResource(R.string.library_open_game, game.title),
                    onClick = onClick,
                )
                .border(
                    if (selected) 2.dp else 1.dp,
                    if (selected) colors.accent.copy(alpha = 0.9f) else colors.hairline,
                    shape,
                ),
        ) {
            GameCover(
                seed = game.id,
                title = game.title,
                icon = artwork.icon,
                cover = artwork.cover,
                palette = artwork.palette,
                shape = shape,
                bordered = false,
                aspectRatio = HEADER_RATIO,
                modifier = Modifier.fillMaxWidth(),
            )
        }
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
    if (contentWidth < 600.dp) 168.dp else (contentWidth / 4.6f).coerceIn(176.dp, 232.dp)
