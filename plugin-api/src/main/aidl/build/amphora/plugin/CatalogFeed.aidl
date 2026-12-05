package build.amphora.plugin;

/** A plugin-declared browsable feed (e.g. Free Games, Top Rated, New Demos) beyond the user's own library. */
parcelable CatalogFeed {
    /** Stable opaque feed id passed to IGameSourcePlugin.listFeedGames(). */
    String id;
    /** Localized short label shown in the host's feed chip strip. */
    String label;
}
