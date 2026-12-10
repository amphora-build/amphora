package build.amphora.sdk.internal

import android.content.Context
import java.io.File

/**
 * Where everything lives. One place, so a directory never has two names.
 *
 * ```
 * files/amphora/
 * ├── runtimes/<name>/            installed runtime (read-only once installed)
 * ├── addons/mono/<version>/      Wine Mono, installed on demand (read-only); prefixes link to it
 * ├── redist/                     cached official Windows redistributable installers
 * ├── templates/<recipe>/         the prefix every prefix is made from, built once per runtime
 * ├── prefixes/<id>/              Wine prefixes: links into the runtime, own registry
 * ├── userdata/<prefix-id>/       C:\users of a prefix, kept when the prefix is rebuilt
 * ├── settings/global.json        user's global settings
 * ├── settings/games/<id>.json    user's per-game settings
 * ├── fixes/                      signed OTA per-game fixes synced from amphora-cache
 * ├── runtime-channel/            signed protocol-scoped runtime channel manifests
 * ├── library.json                games the user added
 * ├── home/                       $HOME for Wine
 * ├── logs/<session>.log          one log per session
 * ├── sessions/current.json       the running session, written by the :wine process
 * ├── sessions/current.lock       fcntl lock held by the :wine process while alive
 * └── trash/                      directories being deleted
 * cache/amphora/
 * ├── downloads/                  partial and complete runtime archives
 * ├── addon-downloads/            partial add-on archives (Wine Mono)
 * ├── games/<id>/                 per-game Mesa / DXVK / vkd3d-proton shader caches
 * └── tmp/                        $TMPDIR for Wine
 * ```
 */
internal class AmphoraPaths(
    files: File,
    cache: File,
    /** App-specific external storage: where a runtime archive can be side-loaded with adb. */
    val sideload: File?,
) {
    constructor(context: Context) : this(
        context.filesDir,
        context.cacheDir,
        context.getExternalFilesDir(null),
    )

    val root: File = File(files, "amphora")
    val covers: File = File(files, "covers")
    val runtimes: File = File(root, "runtimes")
    val addons: File = File(root, "addons")
    val monoAddons: File = File(addons, "mono")
    val redist: File = File(root, "redist")
    val templates: File = File(root, "templates")
    val prefixes: File = File(root, "prefixes")
    val userdata: File = File(root, "userdata")
    val settings: File = File(root, "settings")
    val globalSettings: File = File(settings, "global.json")
    val gameSettings: File = File(settings, "games")
    val fixes: File = File(root, "fixes")
    val runtimeChannel: File = File(root, "runtime-channel")
    val library: File = File(root, "library.json")
    val home: File = File(root, "home")
    val logs: File = File(root, "logs")
    val sessions: File = File(root, "sessions")
    val currentSession: File = File(sessions, "current.json")
    val sessionLock: File = File(sessions, "current.lock")
    val trash: File = File(root, "trash")

    val cacheRoot: File = File(cache, "amphora")
    val downloads: File = File(cacheRoot, "downloads")
    val addonDownloads: File = File(cacheRoot, "addon-downloads")
    val gamesCache: File = File(cacheRoot, "games")
    val exports: File = File(cacheRoot, "exports")
    val tmp: File = File(cacheRoot, "tmp")

    fun runtime(name: String): File = File(runtimes, name)

    fun mono(version: String): File = File(monoAddons, version)

    fun template(recipeId: String): File = File(templates, recipeId)

    fun prefix(id: String): File = File(prefixes, id)

    fun userdata(prefixId: String): File = File(userdata, prefixId)

    fun gameSettings(gameId: String): File = File(gameSettings, "$gameId.json")

    fun log(sessionId: String): File = File(logs, "$sessionId.log")

    fun gameCache(id: String): File = File(gamesCache, id)

    fun cover(gameId: String): File = File(covers, "$gameId.png")
}
