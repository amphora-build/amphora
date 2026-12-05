package app.amphora.plugin;

import app.amphora.plugin.FileStat;

parcelable FileListPage {
    List<FileStat> entries;
    @nullable String nextPageToken;
}
