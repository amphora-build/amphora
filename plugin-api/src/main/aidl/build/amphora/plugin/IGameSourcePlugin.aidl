// Game Source Plugin Protocol v1.0 (docs/research/17-PLUGIN-ARCHITECTURE.md §4.1).
// Transaction codes follow declaration order: methods are only ever appended,
// never removed, reordered or re-signed.
package build.amphora.plugin;

import android.os.ParcelFileDescriptor;
import build.amphora.plugin.CatalogPage;
import build.amphora.plugin.HostInfo;
import build.amphora.plugin.IFileBroker;
import build.amphora.plugin.IInstallCallback;
import build.amphora.plugin.ISyncProgress;
import build.amphora.plugin.InstallRequest;
import build.amphora.plugin.LaunchPlan;
import build.amphora.plugin.LaunchPrepareRequest;
import build.amphora.plugin.PluginInfo;
import build.amphora.plugin.SourceGame;
import build.amphora.plugin.SyncRequest;
import build.amphora.plugin.SyncResult;

interface IGameSourcePlugin {
    /** 1. Re-entrant handshake: negotiates the version and reports READY | NEEDS_SETUP plus setupIntent. */
    PluginInfo handshake(in HostInfo host);

    /** 2. Synchronous catalog page (<= 64 KB, pageSize <= 100); variants may be empty here. */
    CatalogPage listGames(@nullable String pageToken, int pageSize);

    /** 3. Game details with the full variants list; null when the id is unknown. */
    @nullable SourceGame getGame(String sourceGameId);

    /** 4. Read end of a createReliablePipe() streaming the image; the host closes it to cancel. kind: "cover" | "icon" | "hero". */
    @nullable ParcelFileDescriptor openArtwork(String sourceGameId, String kind);

    /**
     * 5. Convergent install: brings sink to the requested variant build (fresh install, delta update or verify/repair).
     * Returns an installId unique for the calling UID; progress and the terminal state arrive on cb.
     */
    String startInstall(in InstallRequest req, IFileBroker sink, IInstallCallback cb);

    /** 6. Re-attaches to an existing task and immediately replays its current or cached terminal state. */
    void attachInstall(String installId, IFileBroker sink, IInstallCallback cb);

    /** 7. PAUSE=1 | RESUME=2 | CANCEL=3 | FORGET=4 (FORGET after the host deleted the game directory). */
    void controlInstall(String installId, int action);

    /**
     * 8. Synchronous remote catalog search (<= 64 KB, pageSize <= 100); requires Capability.SEARCH.
     * Variants may be empty here; call getGame() for full build options.
     */
    CatalogPage searchGames(String query, @nullable String pageToken, int pageSize);

    /**
     * 9. Synchronous page of a plugin-declared feed from PluginInfo.feeds (<= 64 KB, pageSize <= 100);
     * requires Capability.FEEDS. listGames() remains the user's own library.
     */
    CatalogPage listFeedGames(String feedId, @nullable String pageToken, int pageSize);

    /**
     * 10. Pre-launch hook (requires Capability.LAUNCH_PREPARE): prepares optional runtime files
     * inside runtimeDir (persistent per-plugin) and sessionDir (ephemeral per-session), returning
     * a LaunchPlan or null to launch the game directly. Both brokers are revoked on return.
     */
    @nullable LaunchPlan prepareLaunch(in LaunchPrepareRequest req, IFileBroker runtimeDir, IFileBroker sessionDir);

    /**
     * 11. Best-effort post-session notification (requires Capability.LAUNCH_PREPARE): called after
     * the session ends or fails to start, after the host has deleted sessionDir.
     */
    void notifySessionEnded(String sessionId, String sourceGameId);

    /**
     * 12. Stateless cloud save synchronization (requires Capability.CLOUD_SYNC).
     * Uses a host-provided multi-root FileBroker (CloudSaveRoots.*) revoked on return. On
     * conflict, returns SyncStatus.CONFLICT with summaries and sample diffs so the host can ask
     * the user and re-invoke with SyncResolution.KEEP_LOCAL or SyncResolution.KEEP_REMOTE.
     */
    SyncResult syncSaves(in SyncRequest req, IFileBroker saves, @nullable ISyncProgress progress);
}
