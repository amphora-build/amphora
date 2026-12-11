package build.amphora.artwork

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.amphora.LocalAppGraph
import build.amphora.Message
import build.amphora.R
import build.amphora.library.GameArtwork
import build.amphora.library.HEADER_RATIO
import build.amphora.library.StoreCoverRef
import build.amphora.sdk.library.Game
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraSideSheet
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.GameCover
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.IconAction
import build.amphora.ui.components.SearchField
import build.amphora.ui.components.SectionLabel
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.components.focusableClick
import build.amphora.ui.components.verticalScrollEdgeFade
import build.amphora.ui.theme.Amphora
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Side sheet for customizing a game's cover, hero background, and title logo:
 * - Online search across Steam, SteamGridDB, VNDB, and Bangumi (supports direct Steam AppID / VNDB / Bangumi IDs)
 * - Local gallery override via Android Photo Picker (zero storage permission required)
 * - Reset to default / re-run automatic matching
 */
@Composable
internal fun ArtworkPickerSheet(
    visible: Boolean,
    game: Game,
    store: StoreCoverRef?,
    artwork: GameArtwork,
    onDismiss: () -> Unit,
) {
    val compact = Amphora.compact
    AmphoraSideSheet(visible = visible, onDismiss = onDismiss, width = if (compact) null else 448.dp) {
        ArtworkPickerContent(game = game, store = store, artwork = artwork, onDismiss = onDismiss)
    }
}

@Composable
private fun ArtworkPickerContent(game: Game, store: StoreCoverRef?, artwork: GameArtwork, onDismiss: () -> Unit) {
    val graph = LocalAppGraph.current
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val colors = Amphora.colors
    val scope = rememberCoroutineScope()
    val artworkStore = graph.artworkStore

    var query by remember(game.id) { mutableStateOf(game.title) }
    var searching by remember(game.id) { mutableStateOf(false) }
    var applyingId by remember(game.id) { mutableStateOf<String?>(null) }
    var searchError by remember(game.id) { mutableStateOf(false) }
    var hasSearched by remember(game.id) { mutableStateOf(false) }
    var results by remember(game.id) { mutableStateOf<List<ArtworkSearchCandidate>>(emptyList()) }
    var hasCustom by remember(game.id, artwork) { mutableStateOf(artworkStore.hasCustomArtwork(game.id)) }
    var pendingSlot by remember { mutableStateOf(ArtworkSlot.Cover) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val targetSlot = pendingSlot
        applyingId = "picker"
        scope.launch {
            val ok = artworkStore.applyCustomUri(game, targetSlot, context.contentResolver, uri)
            applyingId = null
            if (ok) {
                hasCustom = true
                graph.messages.show(graph.string(R.string.artwork_msg_updated), Message.Tone.Ok)
            } else {
                graph.messages.show(graph.string(R.string.artwork_msg_failed), Message.Tone.Error)
            }
        }
    }

    fun runSearch(raw: String, dismissIme: Boolean = false) {
        if (dismissIme) {
            focusManager.clearFocus()
            keyboard?.hide()
        }
        // A newer query (typed or the automatic first one) always wins over one still in flight.
        searchJob?.cancel()
        val trimmed = raw.trim()
        if (trimmed.length < 2) {
            searching = false
            results = emptyList()
            hasSearched = false
            searchError = false
            return
        }
        searchJob = scope.launch {
            searching = true
            searchError = false
            val found = artworkStore.api.search(trimmed, limit = 8)
            searching = false
            hasSearched = true
            if (found == null) {
                searchError = true
                results = emptyList()
            } else {
                results = found
            }
        }
    }

    LaunchedEffect(game.id) {
        val suggested = withContext(Dispatchers.IO) {
            LocalGameFingerprint.inspect(game).primaryQuery
        } ?: game.title
        query = suggested
        if (suggested.trim().length >= 2) {
            runSearch(suggested)
        }
    }

    val scroll = rememberScrollState()
    // Only a finger drag dismisses the keyboard; focus-driven scrolling (IME, D-pad) must not.
    LaunchedEffect(scroll) {
        scroll.interactionSource.interactions.collect { if (it is DragInteraction.Start) focusManager.clearFocus() }
    }
    Column(
        modifier = Modifier.fillMaxWidth().verticalScrollEdgeFade(scroll).verticalScroll(scroll).padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GameCover(
                seed = game.id,
                title = game.title,
                icon = artwork.icon,
                cover = artwork.cover,
                palette = artwork.palette,
                blurredFill = artwork.fill,
                shape = MaterialTheme.shapes.medium,
                aspectRatio = HEADER_RATIO,
                modifier = Modifier.width(120.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SectionLabel(stringResource(R.string.artwork_picker_title))
                Text(
                    game.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (artwork.cover != null) Tag(stringResource(R.string.artwork_slot_cover), tone = Tone.Ok)
                    if (artwork.hero != null) Tag(stringResource(R.string.artwork_slot_hero), tone = Tone.Ok)
                    if (artwork.logo != null) Tag(stringResource(R.string.artwork_slot_logo), tone = Tone.Ok)
                    if (hasCustom) Tag(stringResource(R.string.artwork_tag_custom), tone = Tone.Accent)
                }
            }
            IconAction(Icons.Outlined.Close, stringResource(R.string.btn_close), onClick = onDismiss)
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AmphoraButton(
                stringResource(R.string.artwork_btn_pick_cover),
                onClick = {
                    pendingSlot = ArtworkSlot.Cover
                    mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                icon = Icons.Outlined.PhotoLibrary,
                size = ButtonSize.Compact,
                enabled = applyingId == null,
            )
            AmphoraButton(
                stringResource(R.string.artwork_btn_pick_hero),
                onClick = {
                    pendingSlot = ArtworkSlot.Hero
                    mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                icon = Icons.Outlined.Image,
                size = ButtonSize.Compact,
                enabled = applyingId == null,
            )
            AmphoraButton(
                stringResource(if (hasCustom) R.string.artwork_btn_reset else R.string.artwork_btn_rematch),
                onClick = {
                    val resetting = hasCustom
                    scope.launch {
                        applyingId = "reset"
                        if (resetting) {
                            artworkStore.resetCustomArtwork(game, store)
                        } else {
                            artworkStore.rematchArtwork(game, store)
                        }
                        hasCustom = false
                        applyingId = null
                        graph.messages.show(
                            graph.string(
                                if (resetting) R.string.artwork_msg_reset else R.string.artwork_msg_rematching,
                            ),
                            Message.Tone.Info,
                        )
                    }
                },
                kind = ButtonKind.Ghost,
                icon = Icons.Outlined.Refresh,
                size = ButtonSize.Compact,
                enabled = applyingId == null,
            )
        }

        Hairline()

        SectionLabel(stringResource(R.string.artwork_section_online))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SearchField(
                query = query,
                onQuery = { query = it },
                placeholder = stringResource(R.string.artwork_search_hint),
                onSubmit = { runSearch(query, dismissIme = true) },
                modifier = Modifier.weight(1f),
            )
            AmphoraButton(
                stringResource(R.string.artwork_btn_search),
                onClick = { runSearch(query, dismissIme = true) },
                kind = ButtonKind.Primary,
                size = ButtonSize.Compact,
                enabled = applyingId == null && query.trim().length >= 2,
            )
        }

        when {
            searching -> {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colors.accent,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        stringResource(R.string.artwork_searching),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                    )
                }
            }
            searchError -> {
                Text(
                    stringResource(R.string.artwork_search_error),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.warn,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
            hasSearched && results.isEmpty() -> {
                Text(
                    stringResource(R.string.artwork_search_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
            results.isNotEmpty() -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    results.forEach { candidate ->
                        key(candidate.id) {
                            CandidateRow(
                                candidate = candidate,
                                applying = applyingId == candidate.id,
                                enabled = applyingId == null,
                                onDownloadThumb = { url -> artworkStore.api.downloadImage(url) },
                                onClick = {
                                    scope.launch {
                                        applyingId = candidate.id
                                        val ok = artworkStore.applyCandidate(game, candidate)
                                        applyingId = null
                                        if (ok) {
                                            hasCustom = true
                                            graph.messages.show(
                                                graph.string(R.string.artwork_msg_updated),
                                                Message.Tone.Ok,
                                            )
                                            onDismiss()
                                        } else {
                                            graph.messages.show(
                                                graph.string(R.string.artwork_msg_failed),
                                                Message.Tone.Error,
                                            )
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun CandidateRow(
    candidate: ArtworkSearchCandidate,
    applying: Boolean,
    enabled: Boolean,
    onDownloadThumb: suspend (String) -> ByteArray?,
    onClick: () -> Unit,
) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.medium
    val thumb by produceState<ImageBitmap?>(null, candidate.id, candidate.coverUrl) {
        // A recycled slot must not keep showing the previous candidate's thumbnail while this one loads.
        value = null
        val url = candidate.coverUrl ?: return@produceState
        val bytes = onDownloadThumb(url) ?: return@produceState
        value = withContext(Dispatchers.IO) { decodePreview(bytes) }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceSunken)
            .border(1.dp, if (applying) colors.accent else colors.hairline, shape)
            .focusableClick(shape, enabled = enabled, onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .width(104.dp)
                .aspectRatio(HEADER_RATIO)
                .clip(MaterialTheme.shapes.small)
                .background(colors.surface),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = thumb
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = candidate.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    Icons.Outlined.Image,
                    contentDescription = null,
                    tint = colors.textFaint,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                candidate.title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Tag(sourceLabel(candidate.source), tone = sourceTone(candidate.source))
                subtitleDetail(candidate)?.let { sub ->
                    Text(
                        sub,
                        style = Amphora.type.monoSmall,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (applying) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = colors.accent,
            )
        }
    }
}

private fun sourceLabel(source: String): String = when (source.lowercase()) {
    "steam" -> "Steam"
    "steamgriddb" -> "SGDB"
    "vndb" -> "VNDB"
    "bangumi" -> "Bangumi"
    else -> source
}

private fun subtitleDetail(candidate: ArtworkSearchCandidate): String? {
    val raw = candidate.subtitle?.trim().orEmpty()
    val cleaned = raw
        .removePrefix("Steam · ")
        .removePrefix("VNDB · ")
        .removePrefix("Bangumi · ")
        .trim()
    return when {
        cleaned.equals("SteamGridDB", ignoreCase = true) -> candidate.sgdbId?.let { "#$it" }
        cleaned.isNotEmpty() -> cleaned
        candidate.steamAppId != null -> candidate.steamAppId.toString()
        candidate.vndbId != null -> candidate.vndbId
        candidate.bangumiId != null -> candidate.bangumiId.toString()
        candidate.sgdbId != null -> "#${candidate.sgdbId}"
        else -> null
    }
}

private fun sourceTone(source: String): Tone = when (source.lowercase()) {
    "steam" -> Tone.Accent
    "vndb", "bangumi" -> Tone.Info
    else -> Tone.Neutral
}

private fun decodePreview(bytes: ByteArray): ImageBitmap? {
    if (bytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 320) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        ?.asImageBitmap()
}
