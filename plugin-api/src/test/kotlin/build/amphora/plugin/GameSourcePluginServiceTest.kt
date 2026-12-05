package build.amphora.plugin

import android.content.Intent
import android.os.ParcelFileDescriptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GameSourcePluginServiceTest {
    /** Implements only the handshake: every optional handler keeps its default. */
    private class MinimalService : GameSourcePluginService() {
        override val pluginId = "test.min"
        override val displayName = "Min"
        override val implVersion = "0"
        override val capabilities = 0

        override fun onHandshake(callerUid: Int, host: HostInfo): PluginInfo = PluginInfo()
    }

    private class RecordingService : GameSourcePluginService() {
        override val pluginId = "test.plugin"
        override val displayName = "Test"
        override val implVersion = "1.2.3"
        override val capabilities = Capability.CATALOG or Capability.INSTALL

        val calls = mutableListOf<String>()
        val disconnected = mutableListOf<Pair<Int, String>>()
        var lastSink: FileBroker? = null
        var lastCallback: InstallCallback? = null

        override fun onHandshake(callerUid: Int, host: HostInfo): PluginInfo {
            calls += "handshake($callerUid,${host.hostPackage})"
            return PluginInfo().apply {
                pluginId = "spoofed"
                state = PluginInfo.STATE_NEEDS_SETUP
                accountName = "player"
            }
        }

        override fun onListGames(callerUid: Int, pageToken: String?, pageSize: Int): CatalogPage {
            calls += "list($callerUid,$pageToken,$pageSize)"
            return CatalogPage()
        }

        override fun onGetGame(callerUid: Int, sourceGameId: String): SourceGame? {
            calls += "get($callerUid,$sourceGameId)"
            if (sourceGameId == "gone") throw PluginException(pluginError(PluginError.CODE_NETWORK, "Offline"))
            return null
        }

        override fun onStartInstall(
            callerUid: Int,
            req: InstallRequest,
            sink: FileBroker,
            cb: InstallCallback,
        ): String {
            calls += "start($callerUid,${req.sourceGameId})"
            lastSink = sink
            lastCallback = cb
            return "install-$callerUid"
        }

        override fun onAttachInstall(callerUid: Int, installId: String, sink: FileBroker, cb: InstallCallback) {
            calls += "attach($callerUid,$installId)"
            lastCallback = cb
        }

        override fun onControlInstall(callerUid: Int, installId: String, action: Int) {
            calls += "control($callerUid,$installId,$action)"
        }

        override fun onHostDisconnected(callerUid: Int, installId: String) {
            disconnected += callerUid to installId
        }
    }

    private var uid = 10_123
    private val service = RecordingService().also { s -> s.callingUid = { uid } }
    private val plugin = service.onBind(Intent()) as IGameSourcePlugin

    private fun host(min: Int = 1, max: Int = 1) = HostInfo().apply {
        hostPackage = "build.amphora"
        hostMinApiVersion = min
        hostApiVersion = max
        locale = "en-US"
    }

    @Test
    fun `handshake fills identity and passes the caller uid`() {
        val info = plugin.handshake(host())
        assertEquals("test.plugin", info.pluginId)
        assertEquals("Test", info.displayName)
        assertEquals(PluginContract.API_VERSION, info.apiVersion)
        assertEquals("1.2.3", info.implVersion)
        assertEquals(3, info.capabilities)
        assertEquals(PluginInfo.STATE_NEEDS_SETUP, info.state)
        assertEquals("player", info.accountName)
        assertEquals(listOf("handshake(10123,build.amphora)"), service.calls)
    }

    @Test
    fun `handshake rejects hosts whose range excludes the plugin api`() {
        plugin.handshake(host(min = 1, max = 3))
        val tooNew =
            assertThrows(UnsupportedOperationException::class.java) { plugin.handshake(host(min = 2, max = 3)) }
        assertEquals(PluginError.CODE_UNSUPPORTED, PluginException.fromRemote(tooNew).error.code)
        assertThrows(UnsupportedOperationException::class.java) { plugin.handshake(host(min = 0, max = 0)) }
        assertEquals(1, service.calls.size)
    }

    @Test
    fun `listGames validates and clamps pageSize`() {
        plugin.listGames(null, 1)
        plugin.listGames("t", 50)
        plugin.listGames("t", 10_000)
        assertThrows(IllegalArgumentException::class.java) { plugin.listGames(null, 0) }
        assertThrows(IllegalArgumentException::class.java) { plugin.listGames(null, -5) }
        assertEquals(listOf("list(10123,null,1)", "list(10123,t,50)", "list(10123,t,100)"), service.calls)
    }

    @Test
    fun `each call sees its own caller uid`() {
        plugin.getGame("a")
        uid = 10_456
        plugin.getGame("b")
        assertEquals(listOf("get(10123,a)", "get(10456,b)"), service.calls)
    }

    @Test
    fun `plugin exceptions cross binder with their code`() {
        val e = assertThrows(IllegalStateException::class.java) { plugin.getGame("gone") }
        val error = PluginException.fromRemote(e).error
        assertEquals(PluginError.CODE_NETWORK, error.code)
        assertEquals("Offline", error.userMessage)
    }

    @Test
    fun `optional handlers default to unsupported`() {
        val min = MinimalService().onBind(Intent()) as IGameSourcePlugin
        val sink = FakeFileBroker()
        val cb = FakeInstallCallback()
        assertThrows(UnsupportedOperationException::class.java) { min.listGames(null, 10) }
        assertThrows(UnsupportedOperationException::class.java) { min.getGame("x") }
        assertNull(min.openArtwork("x", ArtworkKind.COVER))
        assertThrows(UnsupportedOperationException::class.java) { min.startInstall(InstallRequest(), sink, cb) }
        assertThrows(UnsupportedOperationException::class.java) { min.attachInstall("i", sink, cb) }
        assertThrows(UnsupportedOperationException::class.java) { min.controlInstall("i", InstallAction.PAUSE) }
        assertTrue(cb.binder.recipients.isEmpty())
    }

    @Test
    fun `install calls delegate with wrapped host objects`() {
        val sink = FakeFileBroker()
        val cb = FakeInstallCallback()
        val req = InstallRequest().apply { sourceGameId = "g1" }
        assertEquals("install-10123", plugin.startInstall(req, sink, cb))
        assertSame(sink, service.lastSink?.remote)
        assertSame(cb, service.lastCallback?.remote)

        plugin.attachInstall("install-10123", sink, cb)
        plugin.controlInstall("install-10123", InstallAction.PAUSE)
        plugin.controlInstall("install-10123", InstallAction.CANCEL)
        assertThrows(IllegalArgumentException::class.java) { plugin.controlInstall("install-10123", 0) }
        assertThrows(IllegalArgumentException::class.java) { plugin.controlInstall("install-10123", 5) }
        assertEquals(
            listOf(
                "start(10123,g1)",
                "attach(10123,install-10123)",
                "control(10123,install-10123,1)",
                "control(10123,install-10123,3)",
            ),
            service.calls,
        )
    }

    @Test
    fun `host death is reported once per watched install`() {
        val cb = FakeInstallCallback()
        plugin.startInstall(InstallRequest(), FakeFileBroker(), cb)
        assertEquals(1, cb.binder.recipients.size)
        val wrapped = service.lastCallback!!
        assertTrue(wrapped.isHostAlive)

        cb.binder.die()
        assertEquals(listOf(10_123 to "install-10123"), service.disconnected)
        assertFalse(wrapped.isHostAlive)
    }

    @Test
    fun `reattach replaces the old watch and forget drops it`() {
        val first = FakeInstallCallback()
        plugin.startInstall(InstallRequest(), FakeFileBroker(), first)
        val second = FakeInstallCallback()
        plugin.attachInstall("install-10123", FakeFileBroker(), second)
        assertTrue(first.binder.recipients.isEmpty())
        first.binder.die()
        assertTrue(service.disconnected.isEmpty())

        plugin.controlInstall("install-10123", InstallAction.FORGET)
        assertTrue(second.binder.recipients.isEmpty())
        second.binder.die()
        assertTrue(service.disconnected.isEmpty())
    }

    @Test
    fun `attaching an already dead host reports it immediately`() {
        val cb = FakeInstallCallback(FakeBinder(alive = false))
        plugin.attachInstall("install-10123", FakeFileBroker(), cb)
        assertEquals(listOf(10_123 to "install-10123"), service.disconnected)
        assertFalse(service.lastCallback!!.isHostAlive)
    }

    @Test
    fun `watches are isolated per caller uid`() {
        val a = FakeInstallCallback()
        plugin.attachInstall("same", FakeFileBroker(), a)
        uid = 10_456
        val b = FakeInstallCallback()
        plugin.attachInstall("same", FakeFileBroker(), b)
        assertEquals(1, a.binder.recipients.size)
        a.binder.die()
        assertEquals(listOf(10_123 to "same"), service.disconnected)
    }

    @Test
    fun `openArtwork delegates`() {
        val pfd = ParcelFileDescriptor(null)
        val art =
            object : GameSourcePluginService() {
                override val pluginId = "a"
                override val displayName = "A"
                override val implVersion = "0"
                override val capabilities = Capability.CATALOG

                override fun onHandshake(callerUid: Int, host: HostInfo) = PluginInfo()

                override fun onOpenArtwork(callerUid: Int, sourceGameId: String, kind: String) =
                    pfd.takeIf { sourceGameId == "g" && kind == ArtworkKind.HERO }
            }
        val binder = art.onBind(Intent()) as IGameSourcePlugin
        assertSame(pfd, binder.openArtwork("g", ArtworkKind.HERO))
        assertNull(binder.openArtwork("g", ArtworkKind.ICON))
    }
}
