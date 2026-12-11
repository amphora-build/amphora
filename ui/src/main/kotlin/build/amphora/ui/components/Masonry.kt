package build.amphora.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Panels of uneven height in [columns] columns, each child dropped into the currently shortest
 * column (in order). Two hand-split columns leave one side ending far above the other as soon as
 * a panel expands; masonry keeps both edges close at any content length.
 *
 * Column slots are sticky: they are assigned once and only reassigned when the child count, column
 * count or width changes, so a panel animating open never makes its neighbours jump columns. A
 * change of [rebalanceKey] (a panel's content settled: loading became loaded) re-packs them at
 * their new heights.
 */
@Composable
public fun MasonryColumns(
    modifier: Modifier = Modifier,
    columns: Int = 2,
    spacing: Dp = 16.dp,
    rebalanceKey: Any? = null,
    content: @Composable () -> Unit,
) {
    // Plain (non-snapshot) memory: written during measure, which must not invalidate anything.
    val slots = remember { MasonrySlots() }
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val gap = spacing.roundToPx()
        val columnWidth = ((constraints.maxWidth - gap * (columns - 1)) / columns).coerceAtLeast(0)
        val placeables = measurables.map { it.measure(Constraints.fixedWidth(columnWidth)) }
        val reassign =
            slots.assignment.size != placeables.size ||
                slots.columns != columns ||
                slots.width != columnWidth ||
                slots.key != rebalanceKey
        if (reassign) {
            val greedy = IntArray(columns)
            slots.assignment = IntArray(placeables.size) { index ->
                greedy.indices.minBy { greedy[it] }.also { greedy[it] += placeables[index].height + gap }
            }
            slots.columns = columns
            slots.width = columnWidth
            slots.key = rebalanceKey
        }
        val heights = IntArray(columns)
        val placements =
            placeables.mapIndexed { index, placeable ->
                val column = slots.assignment[index]
                val y = heights[column]
                heights[column] += placeable.height + gap
                Triple(placeable, column * (columnWidth + gap), y)
            }
        val height = ((heights.maxOrNull() ?: 0) - gap).coerceAtLeast(0)
        layout(constraints.maxWidth, height) {
            placements.forEach { (placeable, x, y) -> placeable.place(x, y) }
        }
    }
}

private class MasonrySlots {
    var assignment: IntArray = IntArray(0)
    var columns: Int = 0
    var width: Int = -1
    var key: Any? = null
}
