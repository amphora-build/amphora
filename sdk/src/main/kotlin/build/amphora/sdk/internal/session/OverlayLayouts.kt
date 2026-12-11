package build.amphora.sdk.internal.session

import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Where the player moved one overlay control, in dp from its default spot, and how big it is. */
@Immutable
internal data class SlotTransform(val dx: Float = 0f, val dy: Float = 0f, val scale: Float = 1f) {
    val isDefault: Boolean get() = dx == 0f && dy == 0f && scale == 1f
}

/**
 * Where a control sits in its built-in spot (window px, before the player's [SlotTransform]) and
 * the point it scales about, as fractions of its box.
 */
@Immutable
internal data class SlotBounds(val base: Rect, val pivotX: Float = 0.5f, val pivotY: Float = 0.5f) {
    /** The box as drawn under [t], with [density] px per dp. */
    fun drawn(t: SlotTransform, density: Float): Rect {
        val px = base.left + base.width * pivotX
        val py = base.top + base.height * pivotY
        return Rect(
            left = px + (base.left - px) * t.scale + t.dx * density,
            top = py + (base.top - py) * t.scale + t.dy * density,
            right = px + (base.right - px) * t.scale + t.dx * density,
            bottom = py + (base.bottom - py) * t.scale + t.dy * density,
        )
    }
}

/**
 * The part of a drag ([dx], [dy] px) that keeps at least half of [rect] inside [area], so a
 * handle can never be lost off-screen or under the editor bar. A control already outside may
 * still move back in; it is only never pushed further out.
 */
internal fun clampDrag(rect: Rect, dx: Float, dy: Float, area: Rect): Pair<Float, Float> {
    val minDx = area.left - rect.width / 2f - rect.left
    val maxDx = area.right - rect.width / 2f - rect.left
    val minDy = area.top - rect.height / 2f - rect.top
    val maxDy = area.bottom - rect.height / 2f - rect.top
    return dx.coerceIn(minOf(minDx, 0f), maxOf(maxDx, 0f)) to dy.coerceIn(minOf(minDy, 0f), maxOf(maxDy, 0f))
}

/** The two on-screen control sets with their own layouts. */
internal enum class LayoutTarget(val prefKey: String, val idPrefix: String) {
    Gamepad("layout_gamepad", "pad."),
    Kbm("layout_kbm", "kbm."),
}

/**
 * Custom layouts of the on-screen controls, and the in-session editor's state.
 *
 * A layout is a sparse map of per-control [SlotTransform]s over the built-in arrangement, so
 * the defaults keep improving for everyone who never edited, and "reset" is an empty map.
 * Offsets are in dp, so a layout survives density and window changes the way the pad's own
 * unit grid does. Session process only, persisted through [SessionUxPrefs].
 */
internal object OverlayLayouts {
    private var prefs: SessionUxPrefs? = null
    private val layouts = LayoutTarget.entries.associateWith {
        MutableStateFlow<Map<String, SlotTransform>>(emptyMap())
    }
    private var snapshot: Map<String, SlotTransform> = emptyMap()

    private val _editing = MutableStateFlow<LayoutTarget?>(null)

    /** The control set being edited, or null during play. */
    val editing: StateFlow<LayoutTarget?> = _editing.asStateFlow()

    private val _selected = MutableStateFlow<String?>(null)
    val selected: StateFlow<String?> = _selected.asStateFlow()

    private val _bounds = MutableStateFlow<Map<String, SlotBounds>>(emptyMap())

    /** Built-in bounds of every drawn control (ids carry their set's prefix); the editor applies the live transforms. */
    val bounds: StateFlow<Map<String, SlotBounds>> = _bounds.asStateFlow()

    fun attach(prefs: SessionUxPrefs) {
        this.prefs = prefs
        LayoutTarget.entries.forEach { target -> layouts.getValue(target).value = decode(prefs.layout(target.prefKey)) }
    }

    fun layout(target: LayoutTarget): StateFlow<Map<String, SlotTransform>> = layouts.getValue(target)

    fun begin(target: LayoutTarget) {
        snapshot = layouts.getValue(target).value
        _selected.value = null
        _editing.value = target
    }

    fun select(id: String?) {
        _selected.value = id
    }

    fun move(id: String, dxDp: Float, dyDp: Float) = edit(id) { it.copy(dx = it.dx + dxDp, dy = it.dy + dyDp) }

    fun scaleBy(id: String, factor: Float) = edit(id) {
        it.copy(scale = (it.scale * factor).coerceIn(MIN_SCALE, MAX_SCALE))
    }

    fun stepScale(id: String, step: Float) =
        edit(id) { it.copy(scale = ((it.scale + step) * 20f).roundToInt().div(20f).coerceIn(MIN_SCALE, MAX_SCALE)) }

    /** Back to the built-in arrangement (kept unsaved until [save]). */
    fun reset() {
        val target = _editing.value ?: return
        layouts.getValue(target).value = emptyMap()
    }

    fun cancel() {
        val target = _editing.value ?: return
        layouts.getValue(target).value = snapshot
        end()
    }

    fun save() {
        val target = _editing.value ?: return
        prefs?.setLayout(target.prefKey, encode(layouts.getValue(target).value))
        end()
    }

    fun reportBounds(id: String, bounds: SlotBounds) {
        _bounds.update { if (it[id] == bounds) it else it + (id to bounds) }
    }

    fun clearBounds(id: String) {
        _bounds.update { it - id }
    }

    private fun end() {
        _editing.value = null
        _selected.value = null
    }

    private fun edit(id: String, change: (SlotTransform) -> SlotTransform) {
        val target = _editing.value ?: return
        layouts.getValue(target).update { map ->
            val next = change(map[id] ?: SlotTransform())
            if (next.isDefault) map - id else map + (id to next)
        }
    }

    /** `id:dx:dy:scale;…`: small, human-readable, and tolerant of ids that no longer exist. */
    internal fun encode(layout: Map<String, SlotTransform>): String =
        layout.entries.joinToString(";") { (id, t) -> "$id:${t.dx}:${t.dy}:${t.scale}" }

    internal fun decode(raw: String?): Map<String, SlotTransform> = raw.orEmpty()
        .split(';')
        .mapNotNull { entry ->
            val parts = entry.split(':')
            if (parts.size != 4) return@mapNotNull null
            val dx = parts[1].toFloatOrNull() ?: return@mapNotNull null
            val dy = parts[2].toFloatOrNull() ?: return@mapNotNull null
            val scale = parts[3].toFloatOrNull()?.coerceIn(MIN_SCALE, MAX_SCALE) ?: return@mapNotNull null
            parts[0] to
                SlotTransform(dx.coerceIn(-MAX_SHIFT_DP, MAX_SHIFT_DP), dy.coerceIn(-MAX_SHIFT_DP, MAX_SHIFT_DP), scale)
        }.toMap()

    const val MIN_SCALE = 0.6f
    const val MAX_SCALE = 1.6f
    private const val MAX_SHIFT_DP = 2000f
}

/**
 * Places a control where the player's [target] layout put it ([SlotTransform] over its default
 * spot, scaled about its center) and, while that set is being edited, reports its built-in box
 * so the editor can lay its handles over it.
 */
internal fun Modifier.layoutSlot(target: LayoutTarget, id: String): Modifier = composed {
    val layout by OverlayLayouts.layout(target).collectAsStateWithLifecycle()
    val transform = layout[target.idPrefix + id] ?: SlotTransform()
    val density = LocalDensity.current.density
    val slot = target.idPrefix + id
    DisposableEffect(slot) { onDispose { OverlayLayouts.clearBounds(slot) } }
    // Measured before the transform: the built-in box, which the editor moves and scales itself.
    onGloballyPositioned { OverlayLayouts.reportBounds(slot, SlotBounds(it.boundsInWindow())) }
        .offset { IntOffset((transform.dx * density).roundToInt(), (transform.dy * density).roundToInt()) }
        .graphicsLayer {
            scaleX = transform.scale
            scaleY = transform.scale
        }
}
