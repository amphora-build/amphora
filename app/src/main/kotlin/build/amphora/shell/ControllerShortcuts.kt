package build.amphora.shell

import android.view.InputDevice
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import build.amphora.R
import build.amphora.ui.components.Hairline
import build.amphora.ui.theme.Amphora
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * "Focus the library search" requests (controller Y). Replayed, because Y from another tab fires
 * before the library is composed; the library header consumes it and clears the replay.
 */
val LocalSearchRequests = compositionLocalOf { MutableSharedFlow<Unit>(replay = 1) }

/** What a controller key does at the shell level, before any screen sees it. */
enum class ShellShortcut { PrevTab, NextTab, Search }

/**
 * Controller input seen at the window, before Compose focus routing: shoulder and face shortcuts
 * must work even when nothing is focused yet (touch mode), which Compose key modifiers never see.
 * [MainActivity] feeds it; the shell collects it.
 */
object ControllerInput {
    val shortcuts = MutableSharedFlow<ShellShortcut>(extraBufferCapacity = 4)
    val active = MutableStateFlow(false)

    /** Whether the focused element offers quick actions (X), for the legend. */
    val quickAvailable = MutableStateFlow(false)
    private var quickOwner: Any? = null
    private var quickAction: (() -> Unit)? = null

    /** An action a controller key runs while it is on screen (the toast's Undo), with its label. */
    class HeldAction(val label: String, val run: () -> Unit)

    /** The visible toast's action, run by View / Select so Undo never needs touch or focus. */
    val messageAction = MutableStateFlow<HeldAction?>(null)

    /** Page-local tab strips, innermost last: LB / RB step these before the app's own tabs. */
    private val pageTabs = ArrayList<Pair<Any, (Int) -> Unit>>()

    /** [owner] (a resumed screen with tabs) takes LB / RB as [step] (-1 / +1); null withdraws it. */
    fun registerPageTabs(owner: Any, step: ((Int) -> Unit)?) {
        pageTabs.removeAll { it.first === owner }
        if (step != null) pageTabs += owner to step
    }

    /** [owner] (a focused game card) offers [action] on X; null withdraws its offer. */
    fun offerQuick(owner: Any, action: (() -> Unit)?) {
        if (action != null) {
            quickOwner = owner
            quickAction = action
        } else if (quickOwner === owner) {
            quickOwner = null
            quickAction = null
        }
        quickAvailable.value = quickAction != null
    }

    /** Returns true when [event] was a shell shortcut and is consumed. */
    fun onKey(event: AndroidKeyEvent): Boolean {
        if (event.fromController()) active.value = true
        val firstDown = event.action == AndroidKeyEvent.ACTION_DOWN && event.repeatCount == 0
        when (event.keyCode) {
            AndroidKeyEvent.KEYCODE_BUTTON_X -> {
                val action = quickAction ?: return false
                if (firstDown) action()
                return true
            }
            AndroidKeyEvent.KEYCODE_BUTTON_SELECT -> {
                val held = messageAction.value ?: return false
                if (firstDown) held.run()
                return true
            }
            AndroidKeyEvent.KEYCODE_BUTTON_L1, AndroidKeyEvent.KEYCODE_BUTTON_R1 -> {
                val step = pageTabs.lastOrNull()?.second
                if (step != null) {
                    if (firstDown) step(if (event.keyCode == AndroidKeyEvent.KEYCODE_BUTTON_L1) -1 else 1)
                    return true
                }
            }
        }
        val shortcut = event.shellShortcut() ?: return false
        if (event.action == AndroidKeyEvent.ACTION_DOWN && event.repeatCount == 0) shortcuts.tryEmit(shortcut)
        return true
    }

    fun onTouch() {
        active.value = false
    }
}

/** True when [this] came from a gamepad / joystick rather than a keyboard. */
private fun AndroidKeyEvent.fromController(): Boolean =
    source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
        source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK ||
        AndroidKeyEvent.isGamepadButton(keyCode)

/** SteamOS-style shoulder and face shortcuts: LB / RB walk the tabs, Y jumps to search. */
private fun AndroidKeyEvent.shellShortcut(): ShellShortcut? = when (keyCode) {
    AndroidKeyEvent.KEYCODE_BUTTON_L1 -> ShellShortcut.PrevTab
    AndroidKeyEvent.KEYCODE_BUTTON_R1 -> ShellShortcut.NextTab
    AndroidKeyEvent.KEYCODE_BUTTON_Y -> ShellShortcut.Search
    else -> null
}

/**
 * Docked console legend bar (SteamOS / PS5 style), shown only while a controller is driving
 * (the first touch hides it again) so it never floats over scrollable footer text or rows.
 */
@Composable
internal fun ControllerHints(
    visible: Boolean,
    modifier: Modifier = Modifier,
    quick: Boolean = false,
    held: String? = null,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
    ) {
        val colors = Amphora.colors
        Column(
            Modifier
                .fillMaxWidth()
                .background(colors.canvas.copy(alpha = 0.96f))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
        ) {
            Hairline()
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Hint("LB RB", stringResource(R.string.hint_switch_tab))
                Hint("A", stringResource(R.string.hint_select))
                if (quick) Hint("X", stringResource(R.string.hint_quick))
                if (held != null) Hint("View", held)
                Hint("B", stringResource(R.string.hint_back))
                Hint("Y", stringResource(R.string.hint_search))
            }
        }
    }
}

@Composable
private fun Hint(keys: String, label: String) {
    val colors = Amphora.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        keys.split(' ').forEach { key ->
            Box(
                Modifier
                    .background(colors.text.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
                    .border(1.dp, colors.text.copy(alpha = 0.22f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            ) {
                Text(key, style = Amphora.type.monoSmall, color = colors.text)
            }
        }
        Text(label, style = Amphora.type.monoSmall, color = colors.textMuted)
    }
}

/**
 * Offers quick actions for the element this modifier sits on while it (or a child) has focus:
 * the controller's X then calls [onQuick].
 */
fun Modifier.quickActionTarget(onQuick: () -> Unit): Modifier = composed {
    val owner = remember { Any() }
    val current by rememberUpdatedState(onQuick)
    DisposableEffect(owner) { onDispose { ControllerInput.offerQuick(owner, null) } }
    onFocusChanged { state -> ControllerInput.offerQuick(owner, if (state.hasFocus) ({ current() }) else null) }
}

/**
 * Lets LB / RB step this screen's own tabs (a [build.amphora.ui.components.Segmented] strip) while
 * the screen is resumed, ahead of the app's tabs; screens without one leave LB / RB to the shell.
 */
@Composable
fun PageTabsShortcut(enabled: Boolean = true, onStep: (Int) -> Unit) {
    val owner = remember { Any() }
    val current by rememberUpdatedState(onStep)
    LifecycleResumeEffect(owner, enabled) {
        if (enabled) ControllerInput.registerPageTabs(owner) { current(it) }
        onPauseOrDispose { ControllerInput.registerPageTabs(owner, null) }
    }
}

/** The entry [delta] steps from [current], wrapping around like the app's tabs. */
fun <T> List<T>.stepFrom(current: T, delta: Int): T {
    val index = indexOf(current).coerceAtLeast(0)
    return this[((index + delta) % size + size) % size]
}
