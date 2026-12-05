package build.amphora.plugin;

parcelable InstallProgress {
    String installId;
    long bytesDone = 0;
    long bytesTotal = 0;
    int filesDone = 0;
    int filesTotal = 0;
    long speedBps = 0;
    int etaSeconds = -1;
}
