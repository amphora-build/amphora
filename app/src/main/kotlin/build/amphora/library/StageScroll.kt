package build.amphora.library

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * How far a list has carried its stage item (keyed [key]) up from where it rests, for a backdrop
 * drawn behind the list. Anchored on the item itself rather than a list index, so banners above
 * the stage never make the backdrop snap; [extentPx] is the scroll at which the stage's bottom
 * leaves the top of the list. Read [px] and [extentPx] only in draw-phase lambdas
 * (`graphicsLayer {}`): every scrolled pixel then invalidates a layer, not a composition.
 */
internal class StageScroll(private val list: LazyListState, private val key: Any) {
    /** Where the stage rests before it has been seen at the top (a list restored mid-scroll). */
    var fallbackRestPx: Float = 0f
    var extentPx: Float = 1f
        private set
    private var rest = -1
    private var lastIndex = -1

    fun px(): Float {
        val info = list.layoutInfo
        val first = list.firstVisibleItemIndex
        val item = info.visibleItemsInfo.firstOrNull { it.key == key }
        if (item != null) {
            lastIndex = item.index
            if (first == 0 && list.firstVisibleItemScrollOffset == 0) rest = item.offset
            val restPx = if (rest < 0) fallbackRestPx else rest.toFloat()
            extentPx = (restPx.coerceAtLeast(0f) + item.size).coerceAtLeast(1f)
            return (restPx - item.offset).coerceAtLeast(0f)
        }
        return when {
            // Scrolled past: pinned at the extent, where the backdrop has just faded out.
            lastIndex >= 0 -> if (first > lastIndex) extentPx else 0f
            // Never seen and the list is not at its top (restored deep in the list): stay hidden.
            first > 0 -> Float.POSITIVE_INFINITY
            else -> 0f
        }
    }

    /** The backdrop's fade: opaque at rest, gone as the stage's bottom leaves the top. */
    fun alpha(scroll: Float = px()): Float = (1f - scroll / extentPx).coerceIn(0f, 1f)
}

@Composable
internal fun rememberStageScroll(list: LazyListState, key: Any, fallbackRestPx: Float): StageScroll =
    remember(list, key) { StageScroll(list, key) }.also { it.fallbackRestPx = fallbackRestPx }
