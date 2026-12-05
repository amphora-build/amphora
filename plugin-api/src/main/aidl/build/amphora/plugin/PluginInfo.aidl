package build.amphora.plugin;

import android.app.PendingIntent;
import build.amphora.plugin.CatalogFeed;

parcelable PluginInfo {
    const int STATE_READY = 0;
    /** Host not approved, not signed in or not configured. */
    const int STATE_NEEDS_SETUP = 1;

    /** Reverse domain, e.g. "io.itch". */
    String pluginId;
    String displayName;
    int apiVersion = 1;
    String implVersion;
    /** Bitmask: CATALOG=1, INSTALL=2, SEARCH=4, FEEDS=8. */
    int capabilities = 0;
    /** STATE_READY | STATE_NEEDS_SETUP. */
    int state = 0;
    /** Display name of the signed-in account; never a credential. */
    @nullable String accountName;
    /** Localized guidance shown with STATE_NEEDS_SETUP. */
    @nullable String setupHint;
    /** Started by the host in the foreground after verifying creatorUid == plugin UID. */
    @nullable PendingIntent setupIntent;
    /** Optional browsable feeds when Capability.FEEDS is declared; may be empty or null. */
    @nullable List<CatalogFeed> feeds;
}
