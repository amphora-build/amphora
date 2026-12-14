package build.amphora.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.amphora.ui.R
import build.amphora.ui.theme.Amphora
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Where one step of a [ProgressStep] list stands. */
public enum class StepState { Pending, Active, Done, Failed, Unknown }

/**
 * One row of a staged progress list (a game launch): a pulsing accent dot while [state] is
 * [StepState.Active], a check once done, a faint dot while pending. [detail] (what the active
 * step is doing right now) sits under the label in a smaller muted line.
 */
@Composable
public fun ProgressStep(label: String, state: StepState, modifier: Modifier = Modifier, detail: String? = null) {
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
    Row(modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            AnimatedContent(
                targetState = state,
                transitionSpec = {
                    (fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.72f)) togetherWith fadeOut(tween(120))
                },
                label = "stepIcon",
            ) { current ->
                when (current) {
                    StepState.Done -> CheckGlyph(colors.ok, Modifier.size(16.dp))
                    StepState.Active -> StatusDot(Tone.Accent, pulse = true, size = 7.dp)
                    StepState.Failed -> StatusDot(Tone.Danger, size = 7.dp)
                    StepState.Pending, StepState.Unknown -> StatusDot(Tone.Neutral, size = 5.dp)
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Column {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                color = labelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail != null && state == StepState.Active) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * A launch's time estimate in words, ticking once a second while [running]: a countdown when the
 * estimate comes from this device's own history ([measured]), "usually takes about…" (or "first
 * launch usually takes about…") when it only has defaults. It never counts below zero: past the
 * estimate it says the launch is taking a little longer than usual.
 *
 * [since] is when the estimate was made (wall clock) and [remainingMs] how long it expected the
 * rest of the launch to take from then.
 */
@Composable
public fun LaunchEta(
    since: Long,
    remainingMs: Long,
    measured: Boolean,
    firstLaunch: Boolean,
    modifier: Modifier = Modifier,
    running: Boolean = true,
) {
    val now by produceState(System.currentTimeMillis(), since, remainingMs, running) {
        while (running && isActive) {
            value = System.currentTimeMillis()
            delay(1_000L)
        }
    }
    val text =
        when (val phrase = launchEtaPhrase(since, remainingMs, measured, firstLaunch, now)) {
            is LaunchEtaPhrase.Left -> stringResource(R.string.amphora_ui_launch_eta_left, etaDuration(phrase.seconds))
            is LaunchEtaPhrase.Usual ->
                stringResource(
                    if (phrase.firstLaunch) {
                        R.string.amphora_ui_launch_eta_first
                    } else {
                        R.string.amphora_ui_launch_eta_usual
                    },
                    etaDuration(phrase.seconds),
                )
            LaunchEtaPhrase.Almost -> stringResource(R.string.amphora_ui_launch_eta_almost)
            is LaunchEtaPhrase.Over ->
                stringResource(
                    if (phrase.measured) {
                        R.string.amphora_ui_launch_eta_over
                    } else {
                        R.string.amphora_ui_launch_eta_over_first
                    },
                )
        }
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = Amphora.colors.textMuted,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
private fun etaDuration(seconds: Int): String = if (seconds < 60) {
    stringResource(R.string.amphora_ui_launch_eta_seconds, seconds)
} else {
    stringResource(R.string.amphora_ui_eta_minutes, (seconds / 60f).roundToInt().coerceAtLeast(1))
}

/** What [LaunchEta] says at [now]. */
internal sealed interface LaunchEtaPhrase {
    /** A measured countdown, rounded up (to 5 s steps past 10 s). */
    data class Left(val seconds: Int) : LaunchEtaPhrase

    /** Only defaults to go on: how long the rest usually takes, as estimated at the start. */
    data class Usual(val seconds: Int, val firstLaunch: Boolean) : LaunchEtaPhrase

    /** A measured countdown in its last few seconds. */
    data object Almost : LaunchEtaPhrase

    /** Past the estimate. */
    data class Over(val measured: Boolean) : LaunchEtaPhrase
}

internal fun launchEtaPhrase(
    since: Long,
    remainingMs: Long,
    measured: Boolean,
    firstLaunch: Boolean,
    now: Long,
): LaunchEtaPhrase {
    val leftMs = since + remainingMs - now
    if (leftMs <= 0L) return LaunchEtaPhrase.Over(measured)
    if (!measured) return LaunchEtaPhrase.Usual(roundEtaSeconds(remainingMs), firstLaunch)
    if (leftMs <= ALMOST_MS) return LaunchEtaPhrase.Almost
    return LaunchEtaPhrase.Left(roundEtaSeconds(leftMs))
}

/** Whole seconds rounded up; past 10 s in 5 s steps, so "about" never pretends to be exact. */
internal fun roundEtaSeconds(ms: Long): Int {
    val seconds = ceil(ms.coerceAtLeast(0L) / 1000.0).toInt().coerceAtLeast(1)
    return if (seconds <= 10) seconds else ((seconds + 4) / 5) * 5
}

private const val ALMOST_MS = 5_000L

/**
 * The ember: a 1.5dp track around [rect] with [progress] of its perimeter lit,
 * starting at the top centre and running clockwise, and a soft comet sliding
 * over the unlit rest while a step has no measurable progress.
 */
public fun DrawScope.drawEmber(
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
public class EmberPaths {
    public val outline: Path = Path()
    public val segment: Path = Path()
    public val measure: PathMeasure = PathMeasure()
}

/** The ember's outline around [r]: from the top centre, clockwise. */
public fun emberPath(r: Rect, corner: Float, into: Path = Path()): Path = into.apply {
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
