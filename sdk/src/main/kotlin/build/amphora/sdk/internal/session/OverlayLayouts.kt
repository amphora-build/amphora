package build.amphora.sdk.internal.session

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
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

/** Where the player moved one overlay control, in dp from its default spot, how big it is, and whether it is hidden. */
@Immutable
internal data class SlotTransform(
    val dx: Float = 0f,
    val dy: Float = 0f,
    val scale: Float = 1f,
    val hidden: Boolean = false,
) {
    val isDefault: Boolean get() = dx == 0f && dy == 0f && scale == 1f && !hidden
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
    private var gameId: String? = null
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

    fun attach(prefs: SessionUxPrefs, gameId: String? = null) {
        this.prefs = prefs
        this.gameId = gameId?.takeIf { it.isNotBlank() }
        reloadAll()
    }

    /** Switches persistence scope to [gameId] (falling back to the global layout when the game has none yet). */
    fun setGame(gameId: String?) {
        val normalized = gameId?.takeIf { it.isNotBlank() }
        if (this.gameId == normalized && prefs != null) {
            reloadAll()
            return
        }
        this.gameId = normalized
        reloadAll()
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

    fun toggleHidden(id: String) = edit(id) { it.copy(hidden = !it.hidden) }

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
        persist(target, layouts.getValue(target).value)
        end()
    }

    /** Replaces and persists [target]'s layout for the active game scope (used by profile import). */
    fun replaceLayout(target: LayoutTarget, next: Map<String, SlotTransform>) {
        val cleaned = next.filterValues { !it.isDefault }
        layouts.getValue(target).value = cleaned
        persist(target, cleaned)
    }

    fun reportBounds(id: String, bounds: SlotBounds) {
        _bounds.update { if (it[id] == bounds) it else it + (id to bounds) }
    }

    fun clearBounds(id: String) {
        _bounds.update { it - id }
    }

    private fun reloadAll() {
        LayoutTarget.entries.forEach { target -> layouts.getValue(target).value = load(target) }
    }

    private fun load(target: LayoutTarget): Map<String, SlotTransform> {
        val store = prefs ?: return emptyMap()
        val scoped = scopedPrefKey(target)
        val raw = if (scoped != null && store.hasLayout(scoped)) store.layout(scoped) else store.layout(target.prefKey)
        return decode(raw)
    }

    private fun persist(target: LayoutTarget, layout: Map<String, SlotTransform>) {
        val scoped = scopedPrefKey(target)
        val key = scoped ?: target.prefKey
        prefs?.setLayout(key, encode(layout), keepEmpty = scoped != null)
    }

    private fun scopedPrefKey(target: LayoutTarget): String? = gameId?.let { "${target.prefKey}_$it" }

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

    /**
     * `id:dx:dy:scale[:1];…`: small, human-readable, backwards-compatible with 4-part entries
     * (omitting `:1` when visible), and tolerant of ids that no longer exist.
     */
    internal fun encode(layout: Map<String, SlotTransform>): String = layout.entries.joinToString(";") { (id, t) ->
        if (t.hidden) "$id:${t.dx}:${t.dy}:${t.scale}:1" else "$id:${t.dx}:${t.dy}:${t.scale}"
    }

    internal fun decode(raw: String?): Map<String, SlotTransform> = raw.orEmpty()
        .split(';')
        .mapNotNull { entry ->
            val parts = entry.split(':')
            if (parts.size != 4 && parts.size != 5) return@mapNotNull null
            val id = parts[0].takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val dx = parts[1].toFloatOrNull() ?: return@mapNotNull null
            val dy = parts[2].toFloatOrNull() ?: return@mapNotNull null
            val scale = parts[3].toFloatOrNull()?.coerceIn(MIN_SCALE, MAX_SCALE) ?: return@mapNotNull null
            val hidden = when (parts.getOrNull(4)) {
                null, "0" -> false
                "1" -> true
                else -> return@mapNotNull null
            }
            id to
                SlotTransform(
                    dx.coerceIn(-MAX_SHIFT_DP, MAX_SHIFT_DP),
                    dy.coerceIn(-MAX_SHIFT_DP, MAX_SHIFT_DP),
                    scale,
                    hidden,
                )
        }.toMap()

    const val MIN_SCALE = 0.6f
    const val MAX_SCALE = 1.6f
    const val HIDDEN_PREVIEW_ALPHA = 0.28f
    private const val MAX_SHIFT_DP = 2000f
}

/**
 * Hosts a control inside its custom layout slot: while hidden during play, [content] is omitted
 * completely so it intercepts zero touches; while editing [target], [content] stays mounted at
 * reduced alpha so its handle can be dragged, scaled, or shown again.
 */
@Composable
internal fun LayoutSlot(
    target: LayoutTarget,
    id: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val layout by OverlayLayouts.layout(target).collectAsStateWithLifecycle()
    val editing by OverlayLayouts.editing.collectAsStateWithLifecycle()
    val slot = target.idPrefix + id
    val transform = layout[slot] ?: SlotTransform()
    val isEditing = editing == target
    if (transform.hidden && !isEditing) return

    val density = LocalDensity.current.density
    DisposableEffect(slot) { onDispose { OverlayLayouts.clearBounds(slot) } }
    Box(
        modifier
            .onGloballyPositioned { OverlayLayouts.reportBounds(slot, SlotBounds(it.boundsInWindow())) }
            .offset { IntOffset((transform.dx * density).roundToInt(), (transform.dy * density).roundToInt()) }
            .graphicsLayer {
                scaleX = transform.scale
                scaleY = transform.scale
                if (transform.hidden) alpha = OverlayLayouts.HIDDEN_PREVIEW_ALPHA
            },
    ) {
        content()
    }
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
