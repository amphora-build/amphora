package build.amphora.shell

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import build.amphora.R
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraDialog
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.TextInput
import build.amphora.ui.components.Tone
import build.amphora.ui.theme.Amphora

/**
 * Asks before doing something that cannot be undone, saying exactly what happens. A path or
 * command the message refers to goes in [detail], set apart in a mono well so it never wraps mid-prose.
 */
@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    danger: Boolean = false,
    overline: String? = null,
    icon: ImageVector? = null,
    filterTouchesWhenObscured: Boolean = false,
    detail: String? = null,
    neutralLabel: String? = null,
    onNeutral: (() -> Unit)? = null,
) {
    AmphoraDialog(
        title = title,
        onDismiss = onDismiss,
        overline = overline,
        icon = icon,
        tone = if (danger) Tone.Danger else Tone.Neutral,
        filterTouchesWhenObscured = filterTouchesWhenObscured,
        actions = {
            AmphoraButton(stringResource(R.string.btn_cancel), onDismiss, kind = ButtonKind.Ghost)
            if (neutralLabel != null && onNeutral != null) {
                AmphoraButton(
                    neutralLabel,
                    onClick = {
                        onDismiss()
                        onNeutral()
                    },
                    kind = ButtonKind.Secondary,
                )
            }
            AmphoraButton(
                confirmLabel,
                onClick = {
                    onDismiss()
                    onConfirm()
                },
                kind = if (danger) ButtonKind.Danger else ButtonKind.Primary,
            )
        },
    ) {
        Text(message, style = MaterialTheme.typography.bodyMedium, color = Amphora.colors.textMuted)
        if (detail != null) {
            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.Top) {
                Icon(
                    Icons.Outlined.FolderOpen,
                    contentDescription = null,
                    tint = Amphora.colors.textFaint,
                    modifier = Modifier.padding(top = 1.dp).size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(detail, style = Amphora.type.monoSmall, color = Amphora.colors.text)
            }
        }
    }
}

/** One line of text, validated as it is typed. */
@Composable
fun TextPromptDialog(
    title: String,
    initial: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    placeholder: String = "",
    validate: (String) -> String? = { null },
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val error = validate(text)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val submit = {
        if (error == null) {
            onDismiss()
            onConfirm(text)
        }
    }
    AmphoraDialog(
        title = title,
        onDismiss = onDismiss,
        actions = {
            AmphoraButton(stringResource(R.string.btn_cancel), onDismiss, kind = ButtonKind.Ghost)
            AmphoraButton(confirmLabel, onClick = submit, kind = ButtonKind.Primary, enabled = error == null)
        },
    ) {
        TextInput(
            value = text,
            onValueChange = { text = it },
            placeholder = placeholder,
            error = error.takeIf { text.isNotEmpty() },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.focusRequester(focus).padding(top = 2.dp),
        )
    }
}
