package app.amphora.plugin.host.internal

import app.amphora.plugin.CatalogPage
import app.amphora.plugin.FileStat
import app.amphora.plugin.GameVariant
import app.amphora.plugin.LaunchTargetSpec
import app.amphora.plugin.SourceGame

/**
 * Conservative estimates of parcelled sizes, for the 64 KB page budget (17 §3.3). Mirrors the
 * structured AIDL layout: a length-prefixed body per parcelable, a presence marker per list
 * element, and UTF-16 strings with a length prefix, NUL terminator and 4-byte padding.
 */
internal object ParcelSize {
    /** Page header and next-page token allowance. */
    const val PAGE_OVERHEAD: Int = 1024

    fun string(s: String?): Int = if (s == null) 4 else 4 + ((s.length + 1) * 2 + 3) / 4 * 4

    fun fileStat(stat: FileStat): Int = 8 + string(stat.relPath) + 8 + 8 + 4

    fun catalogPage(page: CatalogPage): Int =
        PAGE_OVERHEAD + string(page.nextPageToken) + page.games.orEmpty().sumOf(::sourceGame)

    private fun sourceGame(game: SourceGame?): Int = if (game == null) {
        4
    } else {
        8 + string(game.sourceGameId) + string(game.title) + string(game.developer) + 8 + 8 +
            string(game.version) + string(game.unsupportedReason) + 4 + game.variants.orEmpty().sumOf(::variant) +
            string(game.summary) + string(game.storeUrl)
    }

    private fun variant(v: GameVariant?): Int =
        if (v == null) 4 else 8 + string(v.id) + string(v.label) + 8 + string(v.buildToken) + 4

    fun launchTarget(t: LaunchTargetSpec): Int = 8 + string(t.exeRelPath) + string(t.workingDirRel) +
        4 + t.args.orEmpty().sumOf(::string) + string(t.label) + 4
}
