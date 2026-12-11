package build.amphora.sdk.internal.session

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import build.amphora.sdk.R
import build.amphora.sdk.logs.LogStore
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraMark
import build.amphora.ui.components.Backdrop
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.CoverPalette
import build.amphora.ui.components.GameCover
import build.amphora.ui.components.SectionLabel
import build.amphora.ui.components.StatusDot
import build.amphora.ui.components.Tone
import build.amphora.ui.components.Wordmark
import build.amphora.ui.components.defaultCoverPalette
import build.amphora.ui.components.extractCoverPalette
import build.amphora.ui.components.loadLocalCoverBitmap
import build.amphora.ui.components.rememberAnimatorScale
import build.amphora.ui.components.rememberFilmGrain
import build.amphora.ui.components.scaledMs
import build.amphora.ui.components.verticalScrollEdgeFade
import build.amphora.ui.theme.Amphora
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal data class BootArtwork(
    val icon: ImageBitmap? = null,
    val cover: ImageBitmap? = null,
    val palette: CoverPalette? = null,
)

@Composable
internal fun rememberBootArtwork(ui: SessionUi): BootArtwork {
    val artwork by produceState(BootArtwork(), ui.iconPath, ui.exePath) {
        value =
            withContext(Dispatchers.IO) {
                val iconBitmap = ui.iconPath?.let { BitmapFactory.decodeFile(it) }
                val coverBitmap = ui.exePath?.let(::loadLocalCoverBitmap)
                val palette = (coverBitmap ?: iconBitmap)?.let(::extractCoverPalette)
                BootArtwork(
                    icon = iconBitmap?.asImageBitmap(),
                    cover = coverBitmap?.asImageBitmap(),
                    palette = palette,
                )
            }
    }
    return artwork
}

/** Drives the boot screen's entrance (after the flood lands) and its chrome fade (before the portal opens). */
@Stable
private class BootMotion(
    val stagger: Animatable<Float, AnimationVector1D>,
    val chrome: Animatable<Float, AnimationVector1D>,
)

/** One block of the boot screen: rises 8dp and fades in at its turn, and fades with the chrome. */
private fun Modifier.bootItem(motion: BootMotion, index: Int): Modifier = graphicsLayer {
    val local = ((motion.stagger.value - index * STAGGER_STEP_MS) / STAGGER_ITEM_MS).coerceIn(0f, 1f)
    val t = FastOutSlowInEasing.transform(local)
    alpha = t * motion.chrome.value
    translationY = (1f - t) * StaggerRise.toPx()
}

@Composable
internal fun BootScreen(
    ui: SessionUi,
    actions: OverlayActions,
    gameRect: Rect?,
    floodColor: Color?,
    onFloodSettled: () -> Unit,
    onRevealed: () -> Unit,
) {
    val colors = Amphora.colors
    val motionScale = rememberAnimatorScale()
    val grain = rememberFilmGrain()
    val failed = ui.stage == Stage.Failed
    val ready = ui.stage == Stage.Running
    val seed = ui.gameId ?: ui.title
    var showLog by rememberSaveable { mutableStateOf(false) }
    val logVisible = failed || showLog
    // The log keeps its layout (and its lines) until its exit animation has finished, so hiding
    // it slides it away instead of snapping the column the moment the button is pressed.
    val logState = remember { MutableTransitionState(logVisible) }
    logState.targetState = logVisible
    val logLaidOut = logState.currentState || logState.targetState
    val artwork = rememberBootArtwork(ui)
    val log =
        if (logLaidOut) {
            rememberLogTail(ui.logFile, lines = 48, pollMs = if (failed) 1_000L else 400L)
        } else {
            emptyList()
        }
    val ambientGlow =
        if (failed) {
            colors.danger
        } else {
            (artwork.palette ?: defaultCoverPalette(seed)).from
        }

    // The cover (or the mark, for tools) is the anchor: the flood lands on it, the ember
    // traces it while Wine starts, and the game opens out of it.
    var anchor by remember { mutableStateOf<Rect?>(null) }
    val flooded = remember { floodColor != null }
    val gather = remember { Animatable(if (flooded) 0f else 1f) }
    var landed by remember { mutableStateOf(!flooded) }
    val motion = remember { BootMotion(Animatable(0f), Animatable(1f)) }
    val portal = remember { Animatable(0f) }
    var revealing by remember { mutableStateOf(false) }
    val latestSettled by rememberUpdatedState(onFloodSettled)
    val latestRevealed by rememberUpdatedState(onRevealed)

    LaunchedEffect(Unit) {
        if (!flooded) return@LaunchedEffect
        // One frame so the anchor reports its bounds, then gather immediately without stalling on orange.
        withFrameNanos { }
        if (motionScale > 0f) {
            if (GATHER_HOLD_MS > 0) delay(scaledMs(GATHER_HOLD_MS, motionScale))
            gather.animateTo(1f, tween(GATHER_MS, easing = GatherEasing))
        } else {
            gather.snapTo(1f)
        }
        landed = true
        latestSettled()
    }
    LaunchedEffect(landed) {
        if (!landed) return@LaunchedEffect
        if (motionScale > 0f) {
            motion.stagger.animateTo(STAGGER_TOTAL_MS, tween(STAGGER_TOTAL_MS.toInt(), easing = LinearEasing))
        } else {
            motion.stagger.snapTo(STAGGER_TOTAL_MS)
        }
    }
    LaunchedEffect(ready, landed) {
        if (!ready || !landed) return@LaunchedEffect
        delay(scaledMs(BOOT_READY_BEAT_MS.toInt(), motionScale))
        revealing = true
        if (motionScale > 0f) {
            motion.chrome.animateTo(0f, tween(REVEAL_CHROME_MS.toInt(), easing = FastOutLinearInEasing))
            portal.animateTo(1f, tween(REVEAL_PORTAL_MS.toInt(), easing = PortalEasing))
        }
        latestRevealed()
    }

    val steps = bootSteps(ui.isGame)
    val reached = steps.indexOf(ui.stage).coerceAtLeast(0)
    val emberTarget =
        when {
            failed || revealing -> 1f
            ready -> 0.95f
            else -> reached.toFloat() / steps.size
        }
    val ember by animateFloatAsState(emberTarget, tween(600, easing = FastOutSlowInEasing), label = "ember")
    val comet =
        if (!failed && !ready && motionScale > 0f) {
            rememberInfiniteTransition(label = "comet")
                .animateFloat(0f, 1f, infiniteRepeatable(tween(COMET_MS, easing = LinearEasing)), label = "cometPhase")
        } else {
            null
        }
    val emberColor = if (failed) colors.danger else colors.accent
    val emberPaths = remember { EmberPaths() }

    Box(Modifier.fillMaxSize()) {
        // The boot screen as one offscreen layer, so the portal can cut the game's window out of it.
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val p = portal.value
                    if (p <= 0f) return@drawWithContent
                    val black = ((p - REVEAL_BLACK_FROM) / (1f - REVEAL_BLACK_FROM)).coerceIn(0f, 1f)
                    if (black > 0f) drawRect(Color.Black, alpha = black)
                    val hole = portalRect(anchor, gameRect, size, p)
                    drawRoundRect(
                        Color.Black,
                        topLeft = hole.topLeft,
                        size = hole.size,
                        cornerRadius = CornerRadius(lerp(AnchorCorner.toPx(), 0f, p)),
                        // The cover dissolves into the game over the first quarter instead of popping.
                        alpha = (p / 0.25f).coerceIn(0f, 1f),
                        blendMode = BlendMode.DstOut,
                    )
                },
        ) {
            Backdrop(Modifier.fillMaxSize(), glow = ambientGlow) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(horizontal = 32.dp, vertical = 24.dp),
                ) {
                    Row(Modifier.bootItem(motion, 0), verticalAlignment = Alignment.CenterVertically) {
                        Wordmark()
                        Spacer(Modifier.weight(1f))
                        Elapsed(ui.launchedAt, running = !failed && !ready)
                    }
                    Spacer(Modifier.height(24.dp))
                    BoxWithConstraints(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        val onAnchor: (Rect) -> Unit = { anchor = it }
                        // Short landscape (a phone on its side, however wide) has no height to stack a
                        // log under the status: it goes side by side too, with a smaller cover.
                        val shortLandscape = maxWidth > maxHeight && maxHeight < 480.dp && maxWidth > 560.dp
                        if (maxWidth > 720.dp || shortLandscape) {
                            val logWidth =
                                ((maxWidth - 28.dp) * if (shortLandscape) 0.5f else 0.56f).coerceAtLeast(260.dp)
                            val coverWidth by animateDpAsState(
                                when {
                                    shortLandscape -> if (logVisible) 148.dp else 216.dp
                                    logVisible -> 220.dp
                                    else -> 320.dp
                                },
                                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f),
                                label = "coverWidth",
                            )
                            // The log slides in from the end; the cover and status glide aside with
                            // it instead of being torn down and rebuilt elsewhere.
                            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(if (logVisible) 24.dp else 36.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        BootAnchor(ui, seed, artwork, coverWidth, onAnchor)
                                        BootStatus(
                                            ui = ui,
                                            steps = steps,
                                            showLog = showLog,
                                            onToggleLog = { showLog = !showLog },
                                            motion = motion,
                                            modifier = Modifier.weight(
                                                1f,
                                                fill = false,
                                            ).widthIn(min = if (shortLandscape) 160.dp else 220.dp, max = 380.dp),
                                            actions = actions,
                                        )
                                    }
                                }
                                AnimatedVisibility(
                                    visibleState = logState,
                                    enter =
                                    fadeIn(tween(220)) +
                                        expandHorizontally(
                                            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f),
                                            expandFrom = Alignment.End,
                                        ) +
                                        slideInHorizontally(tween(220)) { it / 24 },
                                    exit =
                                    fadeOut(tween(150)) +
                                        shrinkHorizontally(tween(220), shrinkTowards = Alignment.End) +
                                        slideOutHorizontally(tween(150)) { it / 24 },
                                ) {
                                    Row(Modifier.fillMaxHeight().bootItem(motion, 4)) {
                                        Spacer(Modifier.width(28.dp))
                                        LogPanel(
                                            lines = log,
                                            title = ui.title,
                                            runtime = ui.runtime,
                                            failure = ui.failure,
                                            failed = failed,
                                            live = !failed && !ready,
                                            modifier = Modifier.width(logWidth).fillMaxHeight(),
                                        )
                                    }
                                }
                            }
                        } else {
                            val coverWidth by animateDpAsState(
                                if (logVisible) 148.dp else 236.dp,
                                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f),
                                label = "coverWidth",
                            )
                            Column(
                                modifier =
                                if (logLaidOut) {
                                    Modifier.fillMaxSize()
                                } else {
                                    Modifier.widthIn(max = 420.dp).fillMaxWidth()
                                },
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                BootAnchor(ui, seed, artwork, coverWidth, onAnchor)
                                BootStatus(
                                    ui = ui,
                                    steps = steps,
                                    showLog = showLog,
                                    onToggleLog = { showLog = !showLog },
                                    motion = motion,
                                    modifier = Modifier.fillMaxWidth(),
                                    actions = actions,
                                )
                                AnimatedVisibility(
                                    visibleState = logState,
                                    modifier = if (logLaidOut) {
                                        Modifier.fillMaxWidth().weight(1f)
                                    } else {
                                        Modifier.fillMaxWidth()
                                    },
                                    enter = fadeIn(tween(220)) + expandVertically(),
                                    exit = fadeOut(tween(150)) + shrinkVertically(),
                                ) {
                                    LogPanel(
                                        lines = log,
                                        title = ui.title,
                                        runtime = ui.runtime,
                                        failure = ui.failure,
                                        failed = failed,
                                        live = !failed && !ready,
                                        // Never crushed to nothing by a tall status column: a launch
                                        // error must stay readable.
                                        modifier = Modifier.fillMaxSize().heightIn(min = 120.dp).bootItem(motion, 4),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Above the layer, so the portal never cuts it: the ember, and the incoming flood.
        Canvas(Modifier.fillMaxSize()) {
            val gap = EmberGap.toPx()
            val corner = AnchorCorner.toPx()
            val stroke = EmberWidth.toPx()
            val cometPhase = comet?.value
            if (!landed) return@Canvas
            val p = portal.value
            val rect = if (p > 0f) portalRect(anchor, gameRect, size, p) else anchorOrCenter(anchor, size)
            val alpha = if (p < 0.7f) 1f else (1f - (p - 0.7f) / 0.3f).coerceIn(0f, 1f)
            drawEmber(
                rect.inflate(gap * (1f - p)),
                lerp(corner + gap, 0f, p),
                stroke,
                emberColor,
                ember,
                cometPhase,
                alpha,
                emberPaths,
            )
        }
        if (floodColor != null && !landed) {
            Canvas(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            while (true) {
                                awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        }
                    },
            ) {
                val g = gather.value
                val target = anchorOrCenter(anchor, size).inflate(EmberGap.toPx())
                val rect = lerp(Rect(Offset.Zero, size), target, g)
                val corner = CornerRadius(lerp(0f, AnchorCorner.toPx() + EmberGap.toPx(), g))
                val fade = ((g - GATHER_FADE_FROM) / (1f - GATHER_FADE_FROM)).coerceIn(0f, 1f)
                drawRoundRect(floodColor, rect.topLeft, rect.size, corner, alpha = 1f - fade)
                drawRoundRect(grain, rect.topLeft, rect.size, corner, alpha = 1f - fade)
                val rimAlpha = (g / 0.14f).coerceIn(0f, 1f) * (1f - fade) * 0.90f
                if (rimAlpha > 0.01f) {
                    drawRoundRect(
                        color = emberColor.copy(alpha = rimAlpha),
                        topLeft = rect.topLeft,
                        size = rect.size,
                        cornerRadius = corner,
                        style = Stroke(width = EmberWidth.toPx()),
                    )
                }
                if (fade > 0f) {
                    drawEmber(rect, corner.x, EmberWidth.toPx(), emberColor, ember, comet?.value, fade, emberPaths)
                }
            }
        }
    }
}

/** The steps a launch goes through, in order. */
private fun bootSteps(isGame: Boolean): List<Stage> = if (isGame) {
    listOf(Stage.Driver, Stage.Launch, Stage.Desktop, Stage.GameWindow)
} else {
    listOf(Stage.Driver, Stage.Launch, Stage.Desktop)
}

/** The launcher's wide capsule art ratio (its `HEADER_RATIO`), mirrored here since `:sdk` cannot see `:app`. */
private const val BOOT_COVER_RATIO = 920f / 430f

/** The flood's landing spot: the game's cover, or the Amphora mark for tools. */
@Composable
internal fun BootAnchor(ui: SessionUi, seed: String, artwork: BootArtwork, width: Dp, onBounds: (Rect) -> Unit) {
    val colors = Amphora.colors
    val tracked =
        Modifier.onGloballyPositioned { coords ->
            val b = coords.boundsInRoot()
            if (b.width > 0f && b.height > 0f) onBounds(b)
        }
    if (ui.isGame) {
        GameCover(
            seed = seed,
            title = ui.title,
            icon = artwork.icon,
            cover = artwork.cover,
            palette = artwork.palette,
            shape = RoundedCornerShape(AnchorCorner),
            // The launcher's capsule shape (Home, shelf, detail), so the portal never changes aspect.
            aspectRatio = BOOT_COVER_RATIO,
            modifier = Modifier.width(width).then(tracked),
        )
    } else {
        val shape = RoundedCornerShape(AnchorCorner)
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

internal fun anchorOrCenter(anchor: Rect?, size: Size): Rect =
    anchor ?: Rect(Offset(size.width / 2f, size.height / 2f), 1f)

/** The portal at [p]: from the anchor to where the game sits on the screen. */
internal fun portalRect(anchor: Rect?, gameRect: Rect?, size: Size, p: Float): Rect =
    lerp(anchorOrCenter(anchor, size), gameRect ?: Rect(Offset.Zero, size), p)

/**
 * The ember: a 1.5dp track around [rect] with [progress] of its perimeter lit,
 * starting at the top centre and running clockwise, and a soft comet sliding
 * over the unlit rest while a step has no measurable progress.
 */
internal fun DrawScope.drawEmber(
    rect: Rect,
    corner: Float,
    strokeWidth: Float,
    color: Color,
    progress: Float,
    cometPhase: Float?,
    alpha: Float,
    paths: EmberPaths,
) {
    if (alpha <= 0f || rect.width <= 0f || rect.height <= 0f) return
    val path = emberPath(rect, corner, paths.outline)
    val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round)
    drawPath(path, color, alpha = 0.22f * alpha, style = stroke)
    val measure = paths.measure.apply { setPath(path, false) }
    val length = measure.length
    val lit = progress.coerceIn(0f, 1f)
    val segment = paths.segment
    if (lit > 0f) {
        // getSegment appends: start from an empty path each time.
        segment.rewind()
        measure.getSegment(0f, length * lit, segment, true)
        drawPath(segment, color, alpha = alpha, style = stroke)
    }
    if (cometPhase != null && lit < 1f) {
        val span = minOf(0.1f, 1f - lit)
        val start = lit + (1f - lit - span) * cometPhase
        segment.rewind()
        measure.getSegment(length * start, length * (start + span), segment, true)
        drawPath(segment, color, alpha = alpha * sin(PI.toFloat() * cometPhase), style = stroke)
    }
}

/**
 * The ember's reusable geometry. Drawing records paths by value, so one instance can be rewound
 * and refilled every frame: a 120 Hz boot animation allocates no paths.
 */
internal class EmberPaths {
    val outline = Path()
    val segment = Path()
    val measure = PathMeasure()
}

internal fun emberPath(r: Rect, corner: Float, into: Path = Path()): Path = into.apply {
    rewind()
    val c = corner.coerceIn(0f, minOf(r.width, r.height) / 2f)
    moveTo(r.center.x, r.top)
    lineTo(r.right - c, r.top)
    arcTo(Rect(r.right - 2 * c, r.top, r.right, r.top + 2 * c), -90f, 90f, false)
    lineTo(r.right, r.bottom - c)
    arcTo(Rect(r.right - 2 * c, r.bottom - 2 * c, r.right, r.bottom), 0f, 90f, false)
    lineTo(r.left + c, r.bottom)
    arcTo(Rect(r.left, r.bottom - 2 * c, r.left + 2 * c, r.bottom), 90f, 90f, false)
    lineTo(r.left, r.top + c)
    arcTo(Rect(r.left, r.top, r.left + 2 * c, r.top + 2 * c), 180f, 90f, false)
    close()
}

@Composable
private fun BootStatus(
    ui: SessionUi,
    showLog: Boolean,
    onToggleLog: () -> Unit,
    steps: List<Stage>,
    motion: BootMotion,
    modifier: Modifier,
    actions: OverlayActions,
) {
    val colors = Amphora.colors
    val failed = ui.stage == Stage.Failed
    val ready = ui.stage == Stage.Running
    Column(modifier.verticalScroll(rememberScrollState())) {
        Row(
            modifier = Modifier.bootItem(motion, 1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                SectionLabel(
                    stringResource(
                        when {
                            failed -> R.string.amphora_session_failed
                            ready -> R.string.amphora_stage_ready
                            else -> R.string.amphora_session_starting
                        },
                    ),
                    color =
                    when {
                        failed -> colors.danger
                        ready -> colors.ok
                        else -> colors.textFaint
                    },
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    ui.title,
                    style = MaterialTheme.typography.headlineLarge.copy(fontSize = 30.sp, lineHeight = 36.sp),
                    color = colors.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "${ui.desktop.width}×${ui.desktop.height} · ${ui.graphicsStack}",
                    style = Amphora.type.monoSmall,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(24.dp))
        val reached =
            when {
                failed -> -1
                ready -> steps.size
                else -> steps.indexOf(ui.stage)
            }
        Column(Modifier.bootItem(motion, 2)) {
            steps.forEachIndexed { index, step ->
                val stepState =
                    when {
                        failed -> if (index == steps.lastIndex) StepState.Failed else StepState.Unknown
                        index < reached -> StepState.Done
                        index == reached -> StepState.Active
                        else -> StepState.Pending
                    }
                StepRow(
                    label = stringResource(step.labelRes),
                    state = stepState,
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        Column(Modifier.bootItem(motion, 3)) {
            if (failed) {
                Text(
                    ui.failure ?: stringResource(R.string.amphora_stage_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.danger,
                )
                Spacer(Modifier.height(20.dp))
                // Copying the log lives on the log panel, which a failure always shows.
                AmphoraButton(
                    stringResource(R.string.amphora_btn_close),
                    onClick = actions::close,
                    kind = ButtonKind.Primary,
                    icon = OverlayIcons.Close,
                )
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AmphoraButton(
                        stringResource(if (showLog) R.string.amphora_btn_hide_log else R.string.amphora_btn_show_log),
                        onClick = onToggleLog,
                        kind = if (showLog) ButtonKind.Secondary else ButtonKind.Ghost,
                        icon = OverlayIcons.Terminal,
                        enabled = !ready,
                    )
                    AmphoraButton(
                        stringResource(R.string.amphora_btn_cancel),
                        onClick = actions::end,
                        kind = ButtonKind.Ghost,
                        icon = OverlayIcons.Close,
                        enabled = !ready,
                    )
                }
            }
        }
    }
}

private enum class StepState { Pending, Active, Done, Failed, Unknown }

@Composable
private fun StepRow(label: String, state: StepState) {
    val colors = Amphora.colors
    val labelColor by animateColorAsState(
        targetValue =
        when (state) {
            StepState.Active -> colors.text
            StepState.Done -> colors.textMuted
            StepState.Failed -> colors.danger
            StepState.Pending, StepState.Unknown -> colors.textFaint
        },
        animationSpec = tween(200),
        label = "stepLabelColor",
    )
    Row(Modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            AnimatedContent(
                targetState = state,
                transitionSpec = {
                    (fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.72f)) togetherWith fadeOut(tween(120))
                },
                label = "stepIcon",
            ) { current ->
                when (current) {
                    StepState.Done -> Icon(OverlayIcons.Check, null, tint = colors.ok, modifier = Modifier.size(16.dp))
                    StepState.Active -> StatusDot(Tone.Accent, pulse = true, size = 7.dp)
                    StepState.Failed -> StatusDot(Tone.Danger, size = 7.dp)
                    StepState.Pending, StepState.Unknown -> StatusDot(Tone.Neutral, size = 5.dp)
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = labelColor,
        )
    }
}

@Composable
private fun LogPanel(
    lines: List<String>,
    title: String,
    runtime: String,
    failure: String?,
    failed: Boolean,
    live: Boolean,
    modifier: Modifier,
) {
    val colors = Amphora.colors
    val context = LocalContext.current
    val shape = MaterialTheme.shapes.small
    val scroll = rememberScrollState()
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }

    // Auto-follow the tail unless the user scrolled up to read earlier lines.
    LaunchedEffect(lines.size, lines.lastOrNull()) {
        if (lines.isNotEmpty() && (!scroll.canScrollForward || scroll.maxValue - scroll.value < 80)) {
            scroll.scrollTo(scroll.maxValue)
        }
    }

    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (live) {
                StatusDot(Tone.Accent, pulse = true, size = 5.dp)
            }
            SectionLabel(stringResource(if (live) R.string.amphora_log_live else R.string.amphora_log_tail))
            Spacer(Modifier.weight(1f))
            if (lines.isNotEmpty()) {
                AmphoraButton(
                    stringResource(if (copied) R.string.amphora_log_copied else R.string.amphora_btn_copy_log),
                    onClick = {
                        copyLogPayload(context, title, runtime, failure, lines)
                        copied = true
                    },
                    kind = ButtonKind.Ghost,
                    size = ButtonSize.Compact,
                    icon = OverlayIcons.Copy,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(
            modifier =
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(shape)
                .background(colors.surfaceSunken)
                .border(1.dp, if (failed) colors.danger.copy(alpha = 0.28f) else colors.hairline, shape)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (lines.isEmpty()) {
                Text(
                    stringResource(R.string.amphora_log_waiting),
                    style = Amphora.type.monoSmall,
                    color = colors.textFaint,
                )
            } else {
                SelectionContainer {
                    Column(
                        modifier =
                        Modifier
                            .fillMaxSize()
                            .verticalScrollEdgeFade(scroll)
                            .verticalScroll(scroll),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        lines.forEach { line ->
                            Text(
                                text = line,
                                style = Amphora.type.monoSmall,
                                color = logLineColor(line, highlightErrors = failed || live),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun logLineColor(line: String, highlightErrors: Boolean): Color {
    val colors = Amphora.colors
    if (!highlightErrors) {
        return when {
            line.startsWith("$ ") || line.startsWith("> ") -> colors.accent
            line.contains(":fixme:") -> colors.textFaint
            else -> colors.textMuted
        }
    }
    return when {
        line.contains(":err:") || line.startsWith("E ") || line.contains("error", ignoreCase = true) -> colors.danger
        line.contains(":warn:") || line.startsWith("W ") -> colors.warn
        line.startsWith("$ ") || line.startsWith("> ") -> colors.accent
        line.contains(":fixme:") -> colors.textFaint
        else -> colors.textMuted
    }
}

private fun copyLogPayload(context: Context, title: String, runtime: String, failure: String?, logLines: List<String>) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    val payload = buildString {
        appendLine("$title · $runtime")
        failure?.let { appendLine(it) }
        appendLine()
        logLines.forEach { appendLine(it) }
    }
    cm?.setPrimaryClip(ClipData.newPlainText("Amphora log", payload))
}

/** The end of a growing log, polled while shown. */
@Composable
internal fun rememberLogTail(file: File, lines: Int, pollMs: Long = 600L): List<String> {
    val tail by produceState(emptyList<String>(), file, lines, pollMs) {
        while (isActive) {
            value = withContext(Dispatchers.IO) { LogStore.tailOf(file, lines, 48 * 1024) }
            delay(pollMs)
        }
    }
    return tail
}
