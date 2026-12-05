package app.amphora.plugin;

import app.amphora.plugin.GameVariant;

parcelable SourceGame {
    /** Stable opaque id within the source. */
    String sourceGameId;
    String title;
    @nullable String developer;
    /** > 0 feeds GameLibrary.add(detectedAppId =). */
    long steamAppId = 0;
    long sizeBytes = 0;
    @nullable String version;
    /** Non-null greys the game out as not installable (anti-cheat, not Windows, ...). */
    @nullable String unsupportedReason;
    /** May be empty in listGames; getGame returns at least one for installable games. */
    List<GameVariant> variants;
}
