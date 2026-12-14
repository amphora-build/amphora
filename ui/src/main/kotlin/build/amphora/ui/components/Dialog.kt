package build.amphora.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import build.amphora.ui.theme.Amphora
import build.amphora.ui.theme.overlineCase

/**
 * The frame every Amphora dialog shares: a raised graphite panel with an optional tone icon,
 * an overline and title, a body that scrolls when it outgrows the window (edges fade instead
 * of clipping), and actions that align right and wrap onto a second line on narrow phones
 * instead of overflowing. Keep the primary action last.
 *
 * A shown dialog is a [ModalLayer]: the host's window-level controller shortcuts and their legend
 * stand down until it closes.
 *
 * [filterTouchesWhenObscured] drops touches while another app draws over the dialog, for
 * confirmations an external caller can trigger (tapjacking guard).
 */
@Composable
public fun AmphoraDialog(
    title: String,
    onDismiss: () -> Unit,
    overline: String? = null,
    icon: ImageVector? = null,
    tone: Tone = Tone.Neutral,
    maxWidth: Dp = 480.dp,
    filterTouchesWhenObscured: Boolean = false,
    actions: @Composable FlowRowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = Amphora.colors
    val compact = Amphora.compact
    ModalLayer()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        if (filterTouchesWhenObscured) {
            val root = LocalView.current.rootView
            DisposableEffect(root) {
                val previous = root.filterTouchesWhenObscured
                root.filterTouchesWhenObscured = true
                onDispose { root.filterTouchesWhenObscured = previous }
            }
        }
        ModalContent {
            Panel(
                modifier = Modifier
                    .padding(horizontal = if (compact) 16.dp else 32.dp, vertical = 24.dp)
                    .widthIn(max = maxWidth)
                    .fillMaxWidth(),
                color = colors.surface,
                border = colors.hairlineStrong,
                contentPadding =
                if (compact) {
                    PaddingValues(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 14.dp)
                } else {
                    PaddingValues(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 18.dp)
                },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (icon != null) {
                        val tint = colors.of(tone)
                        IconTile(icon, tint = tint, background = tint.copy(alpha = 0.10f))
                        Spacer(Modifier.width(14.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        if (overline != null && !overline.equals(title, ignoreCase = true)) {
                            Text(
                                overline.overlineCase(),
                                style = Amphora.type.overline,
                                color = if (tone == Tone.Neutral) colors.textFaint else colors.of(tone),
                                maxLines = 1,
                            )
                            Spacer(Modifier.height(3.dp))
                        }
                        Text(title, style = MaterialTheme.typography.titleLarge, color = colors.text)
                    }
                }
                Spacer(Modifier.height(12.dp))
                val scroll = rememberScrollState()
                Column(
                    Modifier
                        .weight(1f, fill = false)
                        .verticalScrollEdgeFade(scroll)
                        .verticalScroll(scroll),
                    content = content,
                )
                Spacer(Modifier.height(20.dp))
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = actions,
                )
            }
        }
    }
}
