package build.amphora.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import build.amphora.LocalAppGraph
import build.amphora.sdk.library.Game
import build.amphora.ui.components.CoverPalette

/**
 * Decoded artwork & matte palette cached per game. [hero] (wide key art without a title) and
 * [logo] (transparent title mark) are optional: stages prefer "hero + logo" when both shapes are
 * there and fall back to [cover] + title text otherwise.
 */
@Immutable
data class GameArtwork(
    val icon: ImageBitmap? = null,
    val cover: ImageBitmap? = null,
    val palette: CoverPalette? = null,
    val hero: ImageBitmap? = null,
    val logo: ImageBitmap? = null,
) {
    /** The best wide art for a full-bleed stage. */
    val stageArt: ImageBitmap? get() = hero ?: cover
}

/** A game source's store cover for a plugin-installed game: which plugin, and which of its games. */
@Immutable
data class StoreCoverRef(val pluginId: String, val sourceGameId: String)

/**
 * Loads [game]'s multi-slot artwork (`cover`, `hero`, `logo`, PE `icon`, matte palette) from
 * [build.amphora.artwork.GameArtworkStore] and triggers silent background enrichment (plugin
 * `hero`/`logo` streaming or `artwork.amphora.build` auto-scraping) without blocking the UI.
 */
@Composable
fun rememberGameArtwork(game: Game, store: StoreCoverRef? = null): GameArtwork {
    val graph = LocalAppGraph.current
    val artworkStore = graph.artworkStore
    val revisions by artworkStore.revisions.collectAsStateWithLifecycle()
    val revision = revisions[game.id] ?: 0L
    val autoEnabled by graph.prefs.autoFetchArtwork.collectAsStateWithLifecycle()

    var artwork by remember(game.id) { mutableStateOf(artworkStore.peekCached(game.id)) }

    LaunchedEffect(game.id, game.exeSha256, store, revision) {
        artwork = artworkStore.load(game, store)
    }

    LaunchedEffect(game.id, store, autoEnabled) {
        artworkStore.scheduleEnrichment(game, store)
    }

    return artwork ?: GameArtwork()
}

/** Convenience accessor when only the PE icon is needed. */
@Composable
fun rememberGameIcon(game: Game): ImageBitmap? = rememberGameArtwork(game).icon
