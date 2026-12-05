package build.amphora.plugin;

import build.amphora.plugin.FileStat;

parcelable FileListPage {
    List<FileStat> entries;
    @nullable String nextPageToken;
}
