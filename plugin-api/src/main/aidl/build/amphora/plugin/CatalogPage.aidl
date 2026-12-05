package build.amphora.plugin;

import build.amphora.plugin.SourceGame;

parcelable CatalogPage {
    List<SourceGame> games;
    @nullable String nextPageToken;
}
