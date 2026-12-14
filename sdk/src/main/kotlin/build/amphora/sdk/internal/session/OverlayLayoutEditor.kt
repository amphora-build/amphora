package build.amphora.sdk.internal.session

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import build.amphora.sdk.R
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.theme.Amphora
import kotlin.math.roundToInt

/**
 * The in-session layout editor, a full-screen layer over the on-screen controls while
 * [OverlayLayouts.editing]: the game dims under a faint grid, every control of [target] gets a
 * dashed handle that drags to move and pinches to resize, and a bar at the top offers fine size
 * steps, reset, cancel and save. The layer takes every touch, so nothing reaches the game or the
 * controls while editing; play resumes exactly as saved.
 */
@Composable
internal fun OverlayLayoutEditor(target: LayoutTarget) {
    val density = LocalDensity.current.density
    val bounds by OverlayLayouts.bounds.collectAsStateWithLifecycle()
    val layout by OverlayLayouts.layout(target).collectAsStateWithLifecycle()
    val selected by OverlayLayouts.selected.collectAsStateWithLifecycle()
    val gridColor = Color.White.copy(alpha = 0.06f)
    // Bottom edge of the editor bar in window px: handles are kept below it while dragging.
    val barBottom = remember { mutableFloatStateOf(0f) }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.08f))
            .drawBehind {
                val step = 32.dp.toPx()
                var x = step
                while (x < size.width) {
                    drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), 1f)
                    x += step
                }
                var y = step
                while (y < size.height) {
                    drawLine(gridColor, Offset(0f, y), Offset(size.width, y), 1f)
                    y += step
                }
            }
            .pointerInput(Unit) { detectTapGestures { OverlayLayouts.select(null) } },
    ) {
        val widthPx = constraints.maxWidth.toFloat()
        val heightPx = constraints.maxHeight.toFloat()
        val area = { Rect(0f, barBottom.floatValue, widthPx, heightPx) }
        bounds.filterKeys { it.startsWith(target.idPrefix) }.forEach { (id, slot) ->
            key(id) {
                val transform = layout[id] ?: SlotTransform()
                SlotHandle(
                    id = id,
                    rect = slot.drawn(transform, density),
                    selected = selected == id,
                    scale = transform.scale,
                    hidden = transform.hidden,
                    area = area,
                )
            }
        }
        val selectedTransform = selected?.let { layout[it] ?: SlotTransform() }
        EditorBar(
            selectedScale = selectedTransform?.scale,
            selectedHidden = selectedTransform?.hidden,
            onStep = { step -> selected?.let { OverlayLayouts.stepScale(it, step) } },
            onToggleHidden = { selected?.let(OverlayLayouts::toggleHidden) },
            narrow = maxWidth < 600.dp,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .onGloballyPositioned { barBottom.floatValue = it.boundsInWindow().bottom },
        )
    }
}

@Composable
private fun SlotHandle(id: String, rect: Rect, selected: Boolean, scale: Float, hidden: Boolean, area: () -> Rect) {
    val colors = Amphora.colors
    val density = LocalDensity.current
    val stroke = when {
        selected -> colors.accent
        hidden -> Color.White.copy(alpha = 0.36f)
        else -> Color.White.copy(alpha = 0.62f)
    }
    val fill = when {
        selected -> colors.accent.copy(alpha = 0.14f)
        hidden -> Color.Black.copy(alpha = 0.24f)
        else -> Color.White.copy(alpha = 0.04f)
    }
    // The gesture outlives recompositions; it reads the box as currently drawn.
    val currentRect by rememberUpdatedState(rect)
    Box(
        Modifier
            .offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
            .size(with(density) { rect.width.toDp() }, with(density) { rect.height.toDp() })
            .pointerInput(id) { detectTapGestures { OverlayLayouts.select(id) } }
            .pointerInput(id) {
                detectTransformGestures { _, pan, zoom, _ ->
                    OverlayLayouts.select(id)
                    val (dx, dy) = clampDrag(currentRect, pan.x, pan.y, area())
                    OverlayLayouts.move(id, dx / density.density, dy / density.density)
                    if (zoom != 1f) OverlayLayouts.scaleBy(id, zoom)
                }
            }
            .drawBehind {
                val corner = CornerRadius(12.dp.toPx())
                val inset = 2.dp.toPx()
                drawRoundRect(
                    fill,
                    topLeft = Offset(-inset, -inset),
                    size = androidx.compose.ui.geometry.Size(size.width + inset * 2, size.height + inset * 2),
                    cornerRadius = corner,
                )
                drawRoundRect(
                    stroke,
                    topLeft = Offset(-inset, -inset),
                    size = androidx.compose.ui.geometry.Size(size.width + inset * 2, size.height + inset * 2),
                    cornerRadius = corner,
                    style = Stroke(
                        width = (if (selected) 2.dp else 1.25.dp).toPx(),
                        pathEffect = if (selected) null else PathEffect.dashPathEffect(floatArrayOf(10f, 8f)),
                    ),
                )
            },
    ) {
        if (selected) {
            val badgeText = if (hidden) {
                "${(scale * 100).roundToInt()}% · ${stringResource(R.string.amphora_layout_hidden_badge)}"
            } else {
                "${(scale * 100).roundToInt()}%"
            }
            Text(
                badgeText,
                style = Amphora.type.monoSmall,
                color = colors.canvas,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = (-26).dp)
                    .background(colors.accent, RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            )
        } else if (hidden) {
            Text(
                stringResource(R.string.amphora_layout_hidden_badge),
                style = Amphora.type.monoSmall,
                color = colors.textMuted,
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(colors.surfaceRaised.copy(alpha = 0.88f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

/**
 * Title, size steps, hide/show toggle, reset, cancel and save. It swallows taps on its own
 * background so a miss between its buttons never deselects the control being tuned; narrow
 * portrait windows stack the title over wrapping buttons so Cancel and Save always fit.
 */
@Composable
private fun EditorBar(
    selectedScale: Float?,
    selectedHidden: Boolean?,
    onStep: (Float) -> Unit,
    onToggleHidden: () -> Unit,
    narrow: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.large
    val barModifier =
        modifier
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(top = 12.dp, start = 12.dp, end = 12.dp)
            .widthIn(max = 840.dp)
            .background(colors.surfaceRaised.copy(alpha = 0.94f), shape)
            .border(1.dp, colors.hairlineStrong, shape)
            .pointerInput(Unit) { detectTapGestures {} }
            .padding(horizontal = 16.dp, vertical = 10.dp)
    val heading: @Composable () -> Unit = {
        Column(Modifier.widthIn(max = 260.dp)) {
            Text(
                stringResource(R.string.amphora_layout_title),
                style = MaterialTheme.typography.titleSmall,
                color = colors.text,
            )
            Text(
                stringResource(
                    if (selectedScale == null) R.string.amphora_layout_hint else R.string.amphora_layout_hint_selected,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                maxLines = 2,
            )
        }
    }
    val controls: @Composable () -> Unit = {
        if (selectedScale != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AmphoraButton("−", onClick = { onStep(-STEP) }, size = ButtonSize.Compact)
                Text(
                    "${(selectedScale * 100).roundToInt()}%",
                    style = Amphora.type.mono,
                    color = colors.text,
                    modifier = Modifier.widthIn(min = 48.dp),
                )
                AmphoraButton("+", onClick = { onStep(STEP) }, size = ButtonSize.Compact)
            }
            AmphoraButton(
                stringResource(
                    if (selectedHidden ==
                        true
                    ) {
                        R.string.amphora_layout_show
                    } else {
                        R.string.amphora_layout_hide
                    },
                ),
                onClick = onToggleHidden,
                size = ButtonSize.Compact,
            )
        }
        AmphoraButton(
            stringResource(R.string.amphora_layout_reset),
            onClick = OverlayLayouts::reset,
            kind = ButtonKind.Ghost,
            size = ButtonSize.Compact,
        )
        AmphoraButton(
            stringResource(R.string.amphora_layout_cancel),
            onClick = OverlayLayouts::cancel,
            size = ButtonSize.Compact,
        )
        AmphoraButton(
            stringResource(R.string.amphora_layout_save),
            onClick = OverlayLayouts::save,
            kind = ButtonKind.Primary,
            size = ButtonSize.Compact,
        )
    }
    if (narrow) {
        Column(barModifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            heading()
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) { controls() }
        }
    } else {
        Row(
            barModifier,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            heading()
            controls()
        }
    }
}

private const val STEP = 0.1f
