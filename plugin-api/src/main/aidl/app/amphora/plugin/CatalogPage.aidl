package app.amphora.plugin;

import app.amphora.plugin.SourceGame;

parcelable CatalogPage {
    List<SourceGame> games;
    @nullable String nextPageToken;
}
