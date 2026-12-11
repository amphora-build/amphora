package build.amphora.plugin;

import android.os.ParcelFileDescriptor;

/** Request payload for IGameSourcePlugin.syncSaves (19-CLOUD-SYNC-DESIGN §4). */
parcelable SyncRequest {
    /** Plugin-assigned game identifier (e.g. Steam AppID). */
    String sourceGameId;
    /** SyncDirection.DOWNLOAD | UPLOAD | MANUAL. */
    int direction;
    /** SyncResolution.AUTO | KEEP_LOCAL | KEEP_REMOTE. */
    int resolution;
    /** Whether large transfers may proceed on metered networks. */
    boolean allowMetered;
    /** Optional host locale tag (BCP-47, e.g. en-US, zh-CN). */
    @nullable String locale;
    /** Optional cancel pipe read-end; host closes write-end to request cooperative cancellation. */
    @nullable ParcelFileDescriptor cancelSignal;
}
