package build.amphora.ui.components

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.amphora.ui.theme.Amphora
import kotlinx.coroutines.launch

/**
 * Right-anchored side sheet with spring motion and live finger-tracking swipe-to-dismiss.
 * Shared by the Settings Inspector (`:app`) and the in-session Quick Access Menu (`:sdk`).
 *
 * While [visible], Back (gamepad B) dismisses the sheet instead of the screen beneath it,
 * directional focus stays inside the sheet so a controller never lands on the scrimmed page, and
 * the sheet counts as a [ModalLayer] so the host's window-level shortcuts stand down.
 */
@Composable
public fun AmphoraSideSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    width: Dp? = 420.dp,
    scrimAlpha: Float = 0.34f,
    contentPadding: PaddingValues = PaddingValues(18.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = Amphora.colors
    val view = LocalView.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val dragOffset = remember { Animatable(0f) }
    var crossedThreshold by remember { mutableStateOf(false) }

    val dismissDistancePx = with(density) { 96.dp.toPx() }
    val flingVelocityPx = with(density) { 820.dp.toPx() }
    val widthPx = with(density) { (width ?: 400.dp).toPx() }

    // Shell shortcuts of the page underneath (tab switching, search) stay off while the sheet is up.
    ModalLayer(active = visible)

    // Hosts without a back dispatcher (e.g. a bare ComposeView) keep their own Back handling.
    if (LocalOnBackPressedDispatcherOwner.current != null) {
        BackHandler(enabled = visible, onBack = onDismiss)
    }

    val sheetFocus = remember { FocusRequester() }
    // Read at exit time: a closing sheet lets focus go back to the row that opened it (ModalLayer).
    val trapFocus by rememberUpdatedState(visible)
    var focusInside by remember { mutableStateOf(false) }
    var settled by remember { mutableStateOf(false) }
    // Touch never parks focus (or a ring) in the sheet; keys and the D-pad always find it inside.
    val keyInput = LocalInputModeManager.current.inputMode != InputMode.Touch
    LaunchedEffect(visible) {
        settled = false
        if (visible) {
            crossedThreshold = false
            dragOffset.snapTo(0f)
            // Content may pick its own first focus: give it two frames to compose and claim it.
            withFrameNanos {}
            withFrameNanos {}
            settled = true
        }
    }
    // Also when a touch-opened sheet gets its first key press: focus snaps in, never onto the page.
    LaunchedEffect(settled, keyInput) {
        if (settled && keyInput && !focusInside) runCatching { sheetFocus.requestFocus() }
    }

    AnimatedVisibility(visible, enter = fadeIn(tween(180)), exit = fadeOut(tween(150))) {
        Box(
            Modifier
                .fillMaxSize()
                // The drag offset is read while drawing only, so a finger-tracked swipe never recomposes.
                .drawBehind {
                    val dragProgress = (dragOffset.value / widthPx).coerceIn(0f, 1f)
                    drawRect(colors.canvas.copy(alpha = scrimAlpha * (1f - dragProgress * 0.7f)))
                }
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        )
    }

    ModalContent {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
            AnimatedVisibility(
                visible = visible,
                enter = slideInHorizontally(
                    animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 560f),
                    initialOffsetX = { it / 4 },
                ) + fadeIn(tween(150)),
                exit = slideOutHorizontally(
                    animationSpec = tween(140),
                    targetOffsetX = { it / 4 },
                ) + fadeOut(tween(130)),
            ) {
                val dragState = rememberDraggableState { delta ->
                    val next = (dragOffset.value + delta).coerceAtLeast(0f)
                    val nowCrossed = next >= dismissDistancePx
                    if (nowCrossed && !crossedThreshold) {
                        crossedThreshold = true
                        AmphoraHaptics.tick(view)
                    } else if (!nowCrossed && crossedThreshold) {
                        crossedThreshold = false
                    }
                    scope.launch { dragOffset.snapTo(next) }
                }

                Panel(
                    modifier = Modifier
                        // Bars, cutout and keyboard on every side, for the docked and the full-width phone
                        // sheet alike: the last row never sits under the gesture bar, and an input lifts
                        // above the keyboard (safeDrawing already includes the IME).
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(
                            horizontal = if (width != null) 16.dp else 12.dp,
                            vertical = if (width != null) 16.dp else 10.dp,
                        )
                        .then(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth())
                        .fillMaxHeight()
                        .graphicsLayer { translationX = dragOffset.value }
                        .draggable(
                            state = dragState,
                            orientation = Orientation.Horizontal,
                            onDragStopped = { velocity ->
                                if (dragOffset.value >= dismissDistancePx || velocity >= flingVelocityPx) {
                                    onDismiss()
                                } else {
                                    crossedThreshold = false
                                    scope.launch {
                                        dragOffset.animateTo(
                                            0f,
                                            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 580f),
                                        )
                                    }
                                }
                            },
                        )
                        .focusRequester(sheetFocus)
                        .onFocusChanged { focusInside = it.hasFocus }
                        .focusProperties { onExit = { if (trapFocus) cancelFocusChange() } }
                        .focusGroup()
                        // Swallows taps on the sheet body without becoming a focus stop itself.
                        .focusProperties { canFocus = false }
                        .clickable(remember { MutableInteractionSource() }, indication = null) {},
                    contentPadding = contentPadding,
                    content = content,
                )
            }
        }
    }
}
