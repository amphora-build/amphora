package build.amphora.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/*
 * Console-style focus return. Compose drops focus for the whole window when the focused node leaves
 * the composition (a closing side sheet's row, the screen a Back press pops), so the next D-pad press
 * starts over at the top-left focusable. Every focus stop of `:ui` ([focusableClick], [keyActivatable],
 * [pressScale], buttons, switches, the search bar) registers here instead, and:
 *  - a [ModalLayer] (sheet, dialog, menu) remembers the stop that opened it and hands focus back to
 *    it when it closes;
 *  - inside a [FocusReturnScope] (one per navigation destination) the last focused stop is saved by
 *    its composite key, and when the destination is composed again (Back from a pushed screen) that
 *    stop takes focus as soon as it is composed, which also scrolls it into view.
 * Focus only ever comes back in key / controller input mode: touch never parks a stray ring.
 */

/** One registered focus stop: its requester, the modal depth it lives at and its destination. */
internal class FocusEntry(val requester: FocusRequester, val depth: Int, val scope: FocusReturnState?)

/** The window's focus stops: which one is focused now, and the last focused one per modal depth. */
@Stable
internal class FocusMemory {
    /** The focused stop, or null when focus is nowhere (or on something that is not a `:ui` stop). */
    var focused: FocusEntry? by mutableStateOf(null)
        private set

    private val lastAt = HashMap<Int, FocusEntry>()

    fun onFocused(entry: FocusEntry) {
        focused = entry
        lastAt[entry.depth] = entry
    }

    fun onBlurred(entry: FocusEntry) {
        if (focused === entry) focused = null
    }

    /** [entry] left the composition: it can neither hold focus nor take it back. */
    fun forget(entry: FocusEntry) {
        onBlurred(entry)
        if (lastAt[entry.depth] === entry) lastAt.remove(entry.depth)
    }

    /** The stop that opens a modal surface shown at [depth]: the last one focused at that depth. */
    fun opener(depth: Int): FocusEntry? = lastAt[depth]
}

/**
 * Whether a closing modal surface at [layerDepth] hands focus back to its opener: only with keys or
 * a controller, only when no other layer opened in its place, and only while focus is nowhere or
 * still inside the closing surface (an action that moved focus on the page wins).
 */
internal fun shouldReturnFocus(
    touchMode: Boolean,
    layerOpenedSince: Boolean,
    focusedDepth: Int?,
    layerDepth: Int,
): Boolean = !touchMode && !layerOpenedSince && (focusedDepth == null || focusedDepth >= layerDepth)

internal val LocalFocusMemory = staticCompositionLocalOf { FocusMemory() }

/** How many modal surfaces enclose this composition (0 for the page itself). */
internal val LocalModalDepth = staticCompositionLocalOf { 0 }

internal val LocalFocusReturnScope = staticCompositionLocalOf<FocusReturnState?> { null }

/** Content of a modal surface: one level deeper, and outside any destination's focus memory. */
@Composable
internal fun ModalContent(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalModalDepth provides LocalModalDepth.current + 1,
        LocalFocusReturnScope provides null,
        content = content,
    )
}

/** A destination's saved focus: the composite key of its last focused stop. */
@Stable
internal class FocusReturnState(private val saved: MutableState<Long?>) {
    /** True from (re)entry until the saved stop takes focus, the user moves, or the window closes. */
    var pending: Boolean by mutableStateOf(saved.value != null)

    fun onFocused(key: Long) {
        saved.value = key
        pending = false
    }

    /** Gives focus back to [entry] (composed with [key]) if it is the stop this destination left from. */
    suspend fun offer(key: Long, entry: FocusEntry, memory: FocusMemory, touchMode: () -> Boolean) {
        if (!pending || saved.value != key) return
        // The screen Back is leaving may still hold focus while its exit animation runs: wait for it
        // to let go. Focus already on this screen or on the shell (the rail after LB / RB) wins.
        snapshotFlow { pending to memory.focused }.first { (open, focused) ->
            !open || focused == null || focused.scope == null || focused.scope === this
        }
        if (!pending) return
        pending = false
        if (memory.focused == null && !touchMode()) entry.requester.requestFocus()
    }
}

/**
 * Wraps one navigation destination (a NavHost `composable`): when the destination is composed again
 * (Back from a screen it pushed, a restored tab), the focus stop that was focused when it was left
 * takes focus again and scrolls into view, instead of focus restarting at the top-left. Nothing
 * happens on first entry, in touch mode, or when focus already sits elsewhere (the rail after LB/RB).
 */
@Composable
public fun FocusReturnScope(content: @Composable () -> Unit) {
    val saved = rememberSaveable { mutableStateOf<Long?>(null) }
    val state = remember { FocusReturnState(saved) }
    LaunchedEffect(state) {
        // Long enough for the pop transition and a first data frame; a stop composed later is a
        // scroll away and must not grab focus.
        delay(RESTORE_WINDOW_MS)
        state.pending = false
    }
    CompositionLocalProvider(LocalFocusReturnScope provides state, content = content)
}

private const val RESTORE_WINDOW_MS = 1_500L

/**
 * Registers the focus target that follows in the chain as a focus stop (see the file comment). Sits
 * right before the `focusable` / `clickable` it describes.
 */
internal fun Modifier.focusReturnTarget(): Modifier = composed {
    val memory = LocalFocusMemory.current
    val depth = LocalModalDepth.current
    val scope = LocalFocusReturnScope.current
    val inputMode = LocalInputModeManager.current
    val key: Long = currentCompositeKeyHashCode
    val requester = remember { FocusRequester() }
    val entry = remember(depth, scope) { FocusEntry(requester, depth, scope) }
    DisposableEffect(entry) { onDispose { memory.forget(entry) } }
    if (scope != null) {
        LaunchedEffect(scope, key, entry) {
            scope.offer(key, entry, memory) { inputMode.inputMode == InputMode.Touch }
        }
    }
    focusRequester(requester).onFocusChanged { state ->
        if (state.isFocused) {
            memory.onFocused(entry)
            scope?.onFocused(key)
        } else {
            memory.onBlurred(entry)
        }
    }
}
