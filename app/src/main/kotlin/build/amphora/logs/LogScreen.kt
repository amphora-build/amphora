package build.amphora.logs

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Assignment
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.VerticalAlignBottom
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import build.amphora.LocalAppGraph
import build.amphora.Message
import build.amphora.R
import build.amphora.shell.FixedScreen
import build.amphora.shell.rememberCopier
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraMenu
import build.amphora.ui.components.AmphoraMenuItem
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.Chip
import build.amphora.ui.components.IconAction
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.StatusPill
import build.amphora.ui.components.Tone
import build.amphora.ui.components.verticalScrollEdgeFade
import build.amphora.ui.format.Formats
import build.amphora.ui.theme.Amphora
import java.time.format.DateTimeFormatter

/** Which lines the viewer shows. */
private enum class Filter(@get:StringRes val labelRes: Int, val accepts: (LineKind) -> Boolean) {
    All(R.string.log_filter_all, { true }),
    Warnings(R.string.log_filter_warnings, { it == LineKind.Error || it == LineKind.Warning }),
    Errors(R.string.log_filter_errors, { it == LineKind.Error }),
    Amphora(R.string.log_filter_amphora, { it == LineKind.Amphora }),
}

@Composable
fun LogScreen(id: String, onBack: () -> Unit) {
    val graph = LocalAppGraph.current
    val model = viewModel { LogViewModel(graph, id) }
    val text by model.text.collectAsStateWithLifecycle()
    val games by model.games.collectAsStateWithLifecycle()
    val live by model.live.collectAsStateWithLifecycle()
    val follow by model.follow.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(Filter.All) }
    var exporting by remember { mutableStateOf(false) }
    val copy = rememberCopier()
    val context = LocalContext.current
    val resources = LocalResources.current
    val name = remember(id) { SessionName.parse(id) }
    val displayTitle = remember(name, games) { name.displayTitle(games) }

    val lines = text?.lines.orEmpty()
    // Classify each line once; counts, filtering and coloring all reuse it.
    val classified = remember(lines) { lines.mapIndexed { index, line -> LogLine(index, line, LineKind.of(line)) } }
    val counts = remember(classified) {
        Filter.entries.associateWith { f -> classified.count { f.accepts(it.kind) } }
    }
    val shown = remember(classified, filter) { classified.filter { filter.accepts(it.kind) } }
    val truncated = text?.truncated == true
    val list = rememberLazyListState()
    var scrolledInitial by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(shown.size, live, follow) {
        if (shown.isEmpty()) return@LaunchedEffect
        val lastItem = shown.lastIndex + if (truncated) 1 else 0
        // Open at the newest line once; after that only a live, followed log moves by itself.
        if (!scrolledInitial || (live && follow)) {
            scrolledInitial = true
            list.scrollToItem(lastItem)
        }
    }
    // Grabbing the log pauses following; letting go back at the bottom resumes it.
    LaunchedEffect(list) {
        var wasFollowing = false
        list.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    wasFollowing = model.follow.value
                    if (wasFollowing) model.follow.value = false
                }
                is DragInteraction.Stop, is DragInteraction.Cancel ->
                    if (wasFollowing && !list.canScrollForward) model.follow.value = true
            }
        }
    }

    val copyLabel = stringResource(R.string.log_copy_label)
    val reportLabel = stringResource(R.string.log_report_label)
    val linesCount =
        text?.let {
            val base = pluralStringResource(R.plurals.log_lines_count, it.lines.size, it.lines.size)
            if (it.truncated) stringResource(R.string.log_lines_tail, base) else base
        }

    FixedScreen(
        title = displayTitle,
        overline = stringResource(R.string.log_overline),
        onBack = onBack,
        actions = {
            if (live) {
                IconAction(
                    Icons.Outlined.VerticalAlignBottom,
                    stringResource(if (follow) R.string.log_follow_stop else R.string.log_follow_start),
                    { model.follow.value = !follow },
                    tint = if (follow) Amphora.colors.ok else Amphora.colors.textMuted,
                )
            }
            var menu by remember { mutableStateOf(false) }
            Box {
                IconAction(Icons.Outlined.MoreHoriz, stringResource(R.string.game_more_actions), { menu = true })
                AmphoraMenu(expanded = menu, onDismiss = { menu = false }) {
                    AmphoraMenuItem(
                        stringResource(R.string.log_menu_copy_visible),
                        {
                            menu = false
                            copy(copyLabel, shown.joinToString("\n") { it.text })
                        },
                        icon = Icons.Outlined.ContentCopy,
                    )
                    AmphoraMenuItem(
                        stringResource(R.string.log_btn_report),
                        {
                            menu = false
                            model.buildDiagnosticReport { copy(reportLabel, it) }
                        },
                        icon = Icons.AutoMirrored.Outlined.Assignment,
                    )
                    AmphoraMenuItem(
                        stringResource(R.string.btn_reload),
                        {
                            menu = false
                            model.reload()
                        },
                        icon = Icons.Outlined.Refresh,
                    )
                }
            }
            AmphoraButton(
                stringResource(R.string.btn_share),
                {
                    if (exporting) return@AmphoraButton
                    exporting = true
                    model.exportDiagnosticBundle(
                        onReady = { bundle ->
                            exporting = false
                            val uri = bundle.shareUri ?: graph.sdk.logs.shareUri(id)
                            val mime = if (bundle.shareUri != null) "application/zip" else "text/plain"
                            if (bundle.attachedEngineLogs.isNotEmpty()) {
                                graph.messages.show(
                                    resources.getQuantityString(
                                        R.plurals.log_bundle_attached_engine_logs,
                                        bundle.attachedEngineLogs.size,
                                        bundle.attachedEngineLogs.size,
                                    ),
                                    Message.Tone.Ok,
                                )
                            }
                            share(context, uri, mime, displayTitle) {
                                graph.messages.show(it, Message.Tone.Error)
                            }
                        },
                        onError = { err ->
                            exporting = false
                            graph.messages.show(
                                resources.getString(R.string.log_export_failed, err),
                                Message.Tone.Error,
                            )
                        },
                    )
                },
                kind = ButtonKind.Primary,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.Share,
                enabled = !exporting,
            )
        },
    ) {
        val meta =
            listOfNotNull(
                name.startedAt?.format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")),
                text?.let { Formats.bytes(it.bytes.coerceAtLeast(0)) },
                linesCount,
            ).joinToString("  ·  ")
        val chips: @Composable () -> Unit = {
            Filter.entries.forEach { option ->
                val count = counts[option] ?: 0
                val label =
                    if (text != null) {
                        "${stringResource(option.labelRes)} $count"
                    } else {
                        stringResource(option.labelRes)
                    }
                Chip(label, selected = option == filter, onClick = { filter = option })
            }
        }
        val pill: @Composable () -> Unit = {
            if (live) {
                StatusPill(
                    stringResource(if (follow) R.string.pill_following else R.string.pill_live),
                    Tone.Ok,
                    pulse = follow,
                )
            }
        }
        if (Amphora.compact) {
            // Phones: chips scroll sideways and the facts take their own line, so nothing clips.
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    chips()
                    pill()
                }
                Text(
                    meta,
                    style = Amphora.type.monoSmall,
                    color = Amphora.colors.textFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                chips()
                Spacer(Modifier.weight(1f))
                Text(
                    meta,
                    style = Amphora.type.monoSmall,
                    color = Amphora.colors.textFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                pill()
            }
        }
        Terminal(
            shown,
            loading = text == null,
            truncated = truncated,
            list = list,
            modifier = Modifier.weight(1f),
        )
    }
}

/** One log line with its 0-based position in the whole log and its kind, classified once. */
private data class LogLine(val index: Int, val text: String, val kind: LineKind)

/** The log as a terminal would show it: numbered, colored by kind, selectable. */
@Composable
private fun Terminal(
    lines: List<LogLine>,
    loading: Boolean,
    truncated: Boolean,
    list: androidx.compose.foundation.lazy.LazyListState,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.medium
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceSunken)
            .border(1.dp, colors.hairline, shape),
    ) {
        when {
            loading -> ProgressTrack(null, ticks = false, height = 3.dp, modifier = Modifier.align(Alignment.TopCenter))
            lines.isEmpty() ->
                Text(
                    stringResource(R.string.log_no_matching_lines),
                    style = Amphora.type.monoSmall,
                    color = colors.textFaint,
                    modifier = Modifier.padding(16.dp),
                )
            else ->
                SelectionContainer {
                    LazyColumn(
                        state = list,
                        modifier = Modifier.fillMaxSize().verticalScrollEdgeFade(list, 28.dp),
                        contentPadding = PaddingValues(vertical = 10.dp),
                    ) {
                        if (truncated) {
                            item(key = "truncated") {
                                Text(
                                    stringResource(R.string.log_truncated_banner),
                                    style = Amphora.type.monoSmall,
                                    color = colors.textFaint,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                )
                            }
                        }
                        items(lines, key = { it.index }) { (index, line, kind) ->
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                                Text(
                                    (index + 1).toString().padStart(5),
                                    style = Amphora.type.monoSmall,
                                    color = colors.textFaint.copy(alpha = 0.6f),
                                )
                                Spacer(Modifier.width(12.dp))
                                val tag = "amphora:"
                                if (kind == LineKind.Amphora && line.startsWith(tag)) {
                                    // Only the SDK's tag is lit; the message itself reads as plain text.
                                    Text(
                                        buildAnnotatedString {
                                            withStyle(SpanStyle(color = colors.accent)) { append(tag) }
                                            append(line.substring(tag.length))
                                        },
                                        style = Amphora.type.monoSmall,
                                        color = colors.text.copy(alpha = 0.86f),
                                        modifier = Modifier.weight(1f),
                                    )
                                } else {
                                    Text(
                                        line,
                                        style = Amphora.type.monoSmall,
                                        color = lineColor(kind),
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
        }
    }
}

@Composable
private fun lineColor(kind: LineKind): Color {
    val colors = Amphora.colors
    return when (kind) {
        LineKind.Error -> colors.danger
        LineKind.Warning -> colors.warn
        LineKind.Amphora -> colors.accent
        LineKind.Fixme -> colors.textFaint
        LineKind.Other -> colors.textMuted
    }
}

private fun share(context: Context, uri: android.net.Uri, mimeType: String, title: String, onError: (String) -> Unit) {
    val send =
        Intent(Intent.ACTION_SEND)
            .setType(mimeType)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "amphora diagnostics: $title")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(send, context.getString(R.string.log_share_chooser)))
    } catch (_: ActivityNotFoundException) {
        onError(context.getString(R.string.log_share_no_app))
    }
}
