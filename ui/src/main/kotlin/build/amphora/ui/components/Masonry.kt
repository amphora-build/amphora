package build.amphora.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Panels of uneven height in [columns] columns, each child dropped into the currently shortest
 * column (in order). Two hand-split columns leave one side ending far above the other as soon as
 * a panel expands; masonry keeps both edges close at any content length.
 */
@Composable
public fun MasonryColumns(
    modifier: Modifier = Modifier,
    columns: Int = 2,
    spacing: Dp = 16.dp,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val gap = spacing.roundToPx()
        val columnWidth = ((constraints.maxWidth - gap * (columns - 1)) / columns).coerceAtLeast(0)
        val heights = IntArray(columns)
        val placements =
            measurables.map { measurable ->
                val placeable = measurable.measure(Constraints.fixedWidth(columnWidth))
                val column = heights.indices.minBy { heights[it] }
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
