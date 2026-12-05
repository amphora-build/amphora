package build.amphora.plugin.tck

import android.os.Parcel
import android.os.Parcelable
import build.amphora.plugin.CatalogPage
import build.amphora.plugin.PluginContract

/** Parcelled sizes, as a Binder transaction would carry them. */
public object ParcelSize {
    /** Bytes [value] occupies when written to a [Parcel]. */
    public fun of(value: Parcelable): Int {
        val parcel = Parcel.obtain()
        try {
            value.writeToParcel(parcel, 0)
            return parcel.dataSize()
        } finally {
            parcel.recycle()
        }
    }
}

/** Walks a paginated catalog to its end, measuring every page against the 64 KB cap. */
public object CatalogWalk {
    /** One fetched page and its parcelled size. */
    public class Page(public val page: CatalogPage, public val parcelBytes: Int) {
        /** Whether the page stays within [PluginContract.MAX_PAGE_BYTES]. */
        public val withinCap: Boolean get() = parcelBytes <= PluginContract.MAX_PAGE_BYTES
    }

    /**
     * Fetches pages from a null token until `nextPageToken == null`. Throws
     * `IllegalStateException` when a token repeats (the walk would never end) or after [maxPages].
     */
    public fun walk(
        maxPages: Int = 10_000,
        measure: (CatalogPage) -> Int = ParcelSize::of,
        fetch: (pageToken: String?) -> CatalogPage,
    ): List<Page> {
        val pages = mutableListOf<Page>()
        val seen = HashSet<String>()
        var token: String? = null
        do {
            check(pages.size < maxPages) { "Catalog did not end within $maxPages pages" }
            val page = fetch(token)
            pages += Page(page, measure(page))
            token = page.nextPageToken
            check(token == null || seen.add(token)) { "Page token $token repeats" }
        } while (token != null)
        return pages
    }
}
