package build.amphora.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import build.amphora.LocalAppGraph
import build.amphora.sdk.library.Game
import build.amphora.ui.components.CoverPalette
import build.amphora.ui.components.blurredFill
import build.amphora.ui.components.extractCoverPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Decoded artwork & matte palette cached per game. [hero] (wide key art without a title) and
 * [logo] (transparent title mark) are optional: stages prefer "hero + logo" when both shapes are
 * there and fall back to [cover] + title text otherwise. [fill] is a tiny pre-blurred copy of the
 * card's cover (or, for a stage, of [stageArt]) for the soft fills behind art.
 */
@Immutable
data class GameArtwork(
    val icon: ImageBitmap? = null,
    val cover: ImageBitmap? = null,
    val palette: CoverPalette? = null,
    val hero: ImageBitmap? = null,
    val logo: ImageBitmap? = null,
    val fill: ImageBitmap? = null,
) {
    /** The best wide art for a full-bleed stage. */
    val stageArt: ImageBitmap? get() = hero ?: cover
}

/** A game source's store cover for a plugin-installed game: which plugin, and which of its games. */
@Immutable
data class StoreCoverRef(val pluginId: String, val sourceGameId: String)

/**
 * Loads [game]'s artwork from [build.amphora.artwork.GameArtworkStore]: the card tier (icon, a
 * card-sized cover, palette, blurred fill), or with [stage] also `hero` and `logo` at full size.
 * Cache hits hand back the same instances, so scrolling a card back in neither recomposes nor
 * re-uploads it; only this game's revision is observed. Also triggers silent background
 * enrichment (plugin `hero`/`logo` streaming or `artwork.amphora.build`) without blocking the UI.
 */
@Composable
fun rememberGameArtwork(game: Game, store: StoreCoverRef? = null, stage: Boolean = false): GameArtwork {
    val graph = LocalAppGraph.current
    val artworkStore = graph.artworkStore
    val revisionFlow = remember(artworkStore, game.id) { artworkStore.revisionFlow(game.id) }
    val revision by revisionFlow.collectAsStateWithLifecycle(artworkStore.revisionOf(game.id))
    val autoEnabled by graph.prefs.autoFetchArtwork.collectAsStateWithLifecycle()

    // A stage starts from the card tier when it has it (same cover, palette and fill, smaller), so
    // switching the spotlight never flashes the generated sleeve while the hero decodes.
    var artwork by remember(game.id, stage) {
        mutableStateOf(
            artworkStore.peek(game, store, stage) ?: if (stage) artworkStore.peek(game, store, stage = false) else null,
        )
    }

    LaunchedEffect(game.id, game.exePath, game.exeSha256, store, revision, stage) {
        val loaded = artworkStore.load(game, store, stage)
        if (loaded !== artwork) artwork = loaded
    }

    LaunchedEffect(game.id, store, autoEnabled) {
        artworkStore.scheduleEnrichment(game, store)
    }

    return artwork ?: GameArtwork()
}

/**
 * Stage art for a bare image (a store's featured cover): its palette and blurred fill are worked
 * out off the main thread, so switching the featured game never stalls a frame.
 */
@Composable
fun rememberStageArtwork(art: ImageBitmap?): GameArtwork = produceState(GameArtwork(cover = art), art) {
    value = if (art == null) {
        GameArtwork()
    } else {
        withContext(Dispatchers.Default) {
            val bitmap = art.asAndroidBitmap()
            GameArtwork(
                cover = art,
                palette = extractCoverPalette(bitmap),
                fill = blurredFill(bitmap, STAGE_FILL_PX).asImageBitmap(),
            )
        }
    }
}.value

private const val STAGE_FILL_PX = 96

/** Convenience accessor when only the PE icon is needed. */
@Composable
fun rememberGameIcon(game: Game): ImageBitmap? = rememberGameArtwork(game).icon
