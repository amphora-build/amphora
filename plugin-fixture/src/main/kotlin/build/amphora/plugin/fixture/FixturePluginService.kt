package build.amphora.plugin.fixture

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import build.amphora.plugin.ArtworkKind
import build.amphora.plugin.Capability
import build.amphora.plugin.CatalogFeed
import build.amphora.plugin.CatalogPage
import build.amphora.plugin.FileBroker
import build.amphora.plugin.GameSourcePluginService
import build.amphora.plugin.HostInfo
import build.amphora.plugin.InstallCallback
import build.amphora.plugin.InstallRequest
import build.amphora.plugin.PluginError
import build.amphora.plugin.PluginException
import build.amphora.plugin.PluginInfo
import build.amphora.plugin.SourceGame
import build.amphora.plugin.pluginError
import java.io.IOException
import java.net.URL
import java.util.concurrent.Executors

/**
 * The fixture plugin. Hosts are `READY` unless "require approval" is switched on in
 * [FixtureSetupActivity]; the setup intent is always offered so a host can open the settings.
 * Installs run on a plain executor while the process lives (a real plugin uses a
 * user-initiated data transfer job).
 */
class FixturePluginService : GameSourcePluginService() {
    override val pluginId = "build.amphora.fixture"
    override val displayName: String get() = getString(R.string.plugin_name)
    override val implVersion: String by lazy { packageManager.getPackageInfo(packageName, 0).versionName ?: "0" }
    override val capabilities = Capability.CATALOG or Capability.INSTALL or Capability.FEEDS

    private val settings by lazy { FixtureSettings(this) }
    private val installer by lazy { installer(applicationContext) }

    override fun onHandshake(callerUid: Int, host: HostInfo): PluginInfo = PluginInfo().apply {
        val ready = settings.isReady(callerUid)
        state = if (ready) PluginInfo.STATE_READY else PluginInfo.STATE_NEEDS_SETUP
        setupHint = if (ready) null else getString(R.string.setup_hint)
        val intent = Intent(this@FixturePluginService, FixtureSetupActivity::class.java)
            .putExtra(FixtureSetupActivity.EXTRA_CALLER_UID, callerUid)
        // One PendingIntent per host UID, so each carries its own caller.
        setupIntent = PendingIntent.getActivity(
            this@FixturePluginService,
            callerUid,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        feeds = listOf(
            CatalogFeed().apply {
                id = FEED_INSTALLABLE
                label = getString(R.string.feed_installable)
            },
        )
    }

    override fun onListGames(callerUid: Int, pageToken: String?, pageSize: Int): CatalogPage =
        FixtureCatalog.page(games(callerUid), pageToken, pageSize)

    override fun onListFeedGames(callerUid: Int, feedId: String, pageToken: String?, pageSize: Int): CatalogPage {
        val list = when (feedId) {
            FEED_INSTALLABLE -> games(callerUid).filter { it.unsupportedReason == null }
            else -> fail(PluginError.CODE_NOT_FOUND, R.string.error_unknown_game)
        }
        return FixtureCatalog.page(list, pageToken, pageSize)
    }

    override fun onGetGame(callerUid: Int, sourceGameId: String): SourceGame? =
        games(callerUid).find { it.id == sourceGameId }?.detail()

    override fun onOpenArtwork(callerUid: Int, sourceGameId: String, kind: String): ParcelFileDescriptor? {
        if (games(callerUid).none { it.id == sourceGameId }) return null
        return when (kind) {
            ArtworkKind.COVER, ArtworkKind.ICON -> createArtworkPipe { it.write(COVER) }
            // Streamed like a download, so a host that closes early sees the writer stop on EPIPE.
            ArtworkKind.HERO -> createArtworkPipe { out ->
                for (offset in HERO.indices step ARTWORK_CHUNK) {
                    out.write(HERO, offset, minOf(ARTWORK_CHUNK, HERO.size - offset))
                    Thread.sleep(2)
                }
            }
            else -> null
        }
    }

    override fun onStartInstall(callerUid: Int, req: InstallRequest, sink: FileBroker, cb: InstallCallback): String {
        val game = games(callerUid).find { it.id == req.sourceGameId }
            ?: fail(PluginError.CODE_NOT_FOUND, R.string.error_unknown_game)
        if (game.unsupportedReason != null) fail(PluginError.CODE_UNSUPPORTED, R.string.error_unsupported_game)
        if (req.variantId != FixtureGame.VARIANT_ID) fail(PluginError.CODE_NOT_FOUND, R.string.error_unknown_game)
        return installer.start(callerUid, game, req, sink, cb)
    }

    override fun onAttachInstall(callerUid: Int, installId: String, sink: FileBroker, cb: InstallCallback) =
        installer.attach(callerUid, installId, sink, cb)

    override fun onControlInstall(callerUid: Int, installId: String, action: Int) =
        installer.control(callerUid, installId, action)

    /** Built-in games, then the configured HTTP index; refuses hosts that still need setup. */
    private fun games(callerUid: Int): List<FixtureGame> {
        if (!settings.isReady(callerUid)) fail(PluginError.CODE_NEEDS_SETUP, R.string.error_needs_setup)
        val base = settings.baseUrl ?: return FixtureCatalog.builtIn
        return FixtureCatalog.builtIn + try {
            val connection = URL(URL(base), "index.tsv").openConnection()
            connection.connectTimeout = HTTP_TIMEOUT_MS
            connection.readTimeout = HTTP_TIMEOUT_MS
            FixtureCatalog.parseIndex(connection.getInputStream().bufferedReader().use { it.readText() }, base)
        } catch (e: IOException) {
            throw PluginException(
                pluginError(PluginError.CODE_NETWORK, getString(R.string.error_network), e.toString(), true),
            )
        } catch (e: IllegalArgumentException) {
            throw PluginException(pluginError(PluginError.CODE_CORRUPT, getString(R.string.error_network), e.message))
        }
    }

    private fun fail(code: Int, message: Int): Nothing = throw PluginException(pluginError(code, getString(message)))

    private companion object {
        const val FEED_INSTALLABLE = "installable"
        const val HTTP_TIMEOUT_MS = 5_000
        const val ARTWORK_CHUNK = 8 * 1024
        val COVER = png(0x3D7EFFFF)
        val HERO = png(0xFF8A3DFF.toInt(), paddingBytes = 512 * 1024)

        // Tasks outlive a destroyed and re-created service instance: attachInstall must still replay them.
        private val executor = Executors.newCachedThreadPool { r ->
            Thread(r, "fixture-install").apply { isDaemon = true }
        }
        private var shared: FixtureInstaller? = null

        @Synchronized
        fun installer(context: Context): FixtureInstaller = shared ?: FixtureInstaller(executor, { code ->
            context.getString(
                if (code ==
                    PluginError.CODE_NOT_FOUND
                ) {
                    R.string.error_unknown_install
                } else {
                    R.string.error_io
                },
            )
        }).also { shared = it }
    }
}
