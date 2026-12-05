package build.amphora.plugin.host

import build.amphora.plugin.PluginInfo
import build.amphora.plugin.host.internal.InstallRecord
import build.amphora.plugin.host.internal.PluginStore
import build.amphora.plugin.host.internal.PluginTrust
import build.amphora.plugin.host.internal.RegistryEntry
import build.amphora.plugin.host.internal.safeDirName
import java.io.File
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginRegistryStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val fixtures = mutableListOf<HostFixture>()

    @After
    fun tearDown() {
        fixtures.forEach { it.scope.cancel() }
    }

    private fun fixture(packages: FakePackages = FakePackages(pluginPackage())): HostFixture =
        HostFixture(tmp.root, packages = packages).also { fixtures += it }

    private fun entry(pkg: String = PLUGIN_PKG, pluginId: String = PLUGIN_ID, cert: String = CERT) =
        RegistryEntry(pkg, pluginId, cert, enabledAt = 1L)

    @Test
    fun `registry, installs and games round-trip`() {
        val store = PluginStore(File(tmp.root, "plugin-host"))
        assertTrue(store.readRegistry().isEmpty())
        assertTrue(store.readGames().isEmpty())

        val entries = listOf(entry(pkg = "z.pkg"), entry(pkg = "a.pkg", pluginId = "a").copy(signatureChanged = true))
        store.writeRegistry(entries)
        assertEquals(entries.sortedBy { it.packageName }, store.readRegistry())

        val installs = listOf(InstallRecord("i1", PLUGIN_ID, "g", "v", "tok", "/games/g", 5L))
        store.writeInstalls(installs)
        assertEquals(installs, store.readInstalls())

        val games = mapOf("game1" to ManagedGameRecord(PLUGIN_ID, "g", "v", "build", "i1", "/games/g"))
        store.writeGames(games)
        assertEquals(games, store.readGames())
        assertTrue(store.gamesFile.readText().contains("\"game1\""))
    }

    @Test
    fun `saves are atomic and corrupt files are set aside`() {
        val store = PluginStore(File(tmp.root, "plugin-host"))
        repeat(3) { store.writeRegistry(listOf(entry(cert = if (it % 2 == 0) CERT else OTHER_CERT))) }
        assertEquals(listOf("registry.json"), store.dir.list()!!.toList())
        assertEquals(CERT, store.readRegistry().single().certSha256)

        store.gamesFile.writeText("{ not json")
        assertTrue(store.readGames().isEmpty())
        assertFalse(store.gamesFile.exists())
        assertTrue(store.dir.list()!!.any { it.startsWith("games.json.corrupt-") })
    }

    @Test
    fun `evaluate classifies available, enabled and signature-changed plugins`() {
        val packages =
            listOf(
                pluginPackage(),
                pluginPackage(pkg = "b.pkg", pluginId = "b"),
                pluginPackage(pkg = "c.pkg", pluginId = "c"),
            )
        val registry = listOf(entry(), entry(pkg = "c.pkg", pluginId = "c", cert = OTHER_CERT))
        val evaluation = PluginTrust.evaluate(packages, registry) { pkg, sha ->
            val hex = sha.joinToString("") { "%02x".format(it) }
            hex == CERT && pkg != "nobody"
        }
        val trust = evaluation.plugins.associate { it.packageName to it.trust }
        assertEquals(TrustStatus.Enabled, trust[PLUGIN_PKG])
        assertEquals(TrustStatus.Available, trust["b.pkg"])
        assertEquals(TrustStatus.SignatureChanged, trust["c.pkg"])
        // The mismatch auto-disables the entry in the returned registry; the good one is untouched.
        assertEquals(listOf(false, true), evaluation.registry.map { it.signatureChanged })
        assertEquals(CERT, evaluation.plugins.first { it.packageName == PLUGIN_PKG }.pinnedCertSha256)
    }

    @Test
    fun `duplicate plugin ids conflict and only an enabled claimant keeps the id`() {
        val a = pluginPackage(pkg = "a.pkg")
        val b = pluginPackage(pkg = "b.pkg")
        val none = PluginTrust.evaluate(listOf(b, a), emptyList()) { _, _ -> true }.plugins
        assertEquals(listOf(TrustStatus.Conflict("b.pkg"), TrustStatus.Conflict("a.pkg")), none.map { it.trust })

        val enabledB = PluginTrust.evaluate(listOf(a, b), listOf(entry(pkg = "b.pkg"))) { _, _ -> true }.plugins
        assertEquals(listOf(TrustStatus.Conflict("b.pkg"), TrustStatus.Enabled), enabledB.map { it.trust })
    }

    @Test
    fun `invalid declarations are flagged`() {
        val plugins = PluginTrust.evaluate(
            listOf(
                pluginPackage(pkg = "a.pkg", pluginId = null),
                pluginPackage(pkg = "b.pkg", pluginId = "b", apiVersion = 9),
                pluginPackage(pkg = "c.pkg", pluginId = "c", exported = false),
                pluginPackage(pkg = "d.pkg", pluginId = "renamed"),
            ),
            listOf(entry(pkg = "d.pkg", pluginId = "d")),
        ) { _, _ -> true }.plugins.associate { it.packageName to it.trust }
        assertTrue(plugins["a.pkg"] is TrustStatus.Invalid)
        assertEquals(TrustStatus.Unsupported(9), plugins["b.pkg"])
        assertTrue(plugins["c.pkg"] is TrustStatus.Invalid)
        assertTrue((plugins["d.pkg"] as TrustStatus.Invalid).reason.contains("plugin_id changed"))
    }

    @Test
    fun `setupIntent from another creator is stripped`() {
        val intent = fakePendingIntent()
        val foreign = PluginInfo().apply { setupIntent = intent }
        assertFalse(PluginTrust.verifySetupIntent(foreign, PLUGIN_UID) { OTHER_UID })
        assertNull(foreign.setupIntent)

        val own = PluginInfo().apply { setupIntent = intent }
        assertTrue(PluginTrust.verifySetupIntent(own, PLUGIN_UID) { PLUGIN_UID })
        assertSame(intent, own.setupIntent)

        assertTrue(PluginTrust.verifySetupIntent(PluginInfo(), PLUGIN_UID) { error("not called") })
    }

    @Test
    fun `certificate digests and directory names are normalized`() {
        val colons = CERT.uppercase().chunked(2).joinToString(":")
        assertEquals(CERT, PluginTrust.normalizeCert(colons))
        assertThrows(IllegalArgumentException::class.java) { PluginTrust.normalizeCert("abc") }

        assertEquals("io.itch", safeDirName("io.itch"))
        assertEquals("game-123_x", safeDirName("game-123_x"))
        for (id in listOf("..", ".", "a/b", "../../etc", "", "\u0000", "x".repeat(100))) {
            val name = safeDirName(id)
            assertFalse(id, name.startsWith(".") || '/' in name || name.isEmpty() || name.length > 64)
        }
        assertFalse(safeDirName("a/b") == safeDirName("a_b"))
    }

    @Test
    fun `enable pins the certificate and persists registry json`() = runBlocking<Unit> {
        val f = fixture()
        f.host.refresh()
        assertEquals(TrustStatus.Available, f.host.plugins.value.single().trust)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { f.host.enable(PLUGIN_PKG, OTHER_CERT) } }

        f.host.enable(PLUGIN_PKG, CERT.uppercase())
        val plugin = f.host.plugins.value.single()
        assertEquals(TrustStatus.Enabled, plugin.trust)
        assertEquals(CERT, plugin.pinnedCertSha256)
        val saved = f.store.readRegistry().single()
        assertEquals(PLUGIN_ID, saved.pluginId)
        assertEquals(CERT, saved.certSha256)
        assertEquals(1_000L, saved.enabledAt)

        f.host.disable(PLUGIN_PKG)
        assertTrue(f.store.readRegistry().isEmpty())
        assertEquals(TrustStatus.Available, f.host.plugins.value.single().trust)
    }

    @Test
    fun `a changed signing certificate auto-disables the plugin before binding`() = runBlocking<Unit> {
        val f = fixture()
        f.host.enable(PLUGIN_PKG, CERT)
        f.packages.signers[PLUGIN_PKG] = setOf(OTHER_CERT)

        assertNull(f.host.connect(PLUGIN_ID))
        assertTrue(f.connector.binds.isEmpty())
        assertEquals(TrustStatus.SignatureChanged, f.host.plugins.value.single().trust)
        assertTrue(f.store.readRegistry().single().signatureChanged)

        // Re-enabling with the new certificate (after the user confirmed it) restores it.
        f.packages.found[0] = pluginPackage(certs = listOf(OTHER_CERT))
        f.host.enable(PLUGIN_PKG, OTHER_CERT)
        assertNotNull(f.host.connect(PLUGIN_ID))
        assertEquals(listOf(PLUGIN_PKG), f.connector.binds)
    }

    @Test
    fun `a package claiming an enabled plugin id is rejected`() = runBlocking<Unit> {
        val f = fixture()
        f.host.enable(PLUGIN_PKG, CERT)
        f.packages.found += pluginPackage(pkg = "a.evil", certs = listOf(OTHER_CERT))
        f.packages.signers["a.evil"] = setOf(OTHER_CERT)
        f.host.refresh()

        val trust = f.host.plugins.value.associate { it.packageName to it.trust }
        assertEquals(TrustStatus.Conflict(PLUGIN_PKG), trust["a.evil"])
        assertEquals(TrustStatus.Enabled, trust[PLUGIN_PKG])
        assertThrows(IllegalArgumentException::class.java) { runBlocking { f.host.enable("a.evil", OTHER_CERT) } }
        assertEquals(listOf(PLUGIN_PKG), f.store.readRegistry().map { it.packageName })
        assertNotNull(f.host.connect(PLUGIN_ID))
        assertEquals(listOf(PLUGIN_PKG), f.connector.binds)
    }

    @Test
    fun `duplicates with none enabled cannot be enabled`() = runBlocking<Unit> {
        val f = fixture(FakePackages(pluginPackage(), pluginPackage(pkg = "a.evil", certs = listOf(OTHER_CERT))))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { f.host.enable(PLUGIN_PKG, CERT) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { f.host.enable("a.evil", OTHER_CERT) } }
        assertTrue(f.store.readRegistry().isEmpty())
    }

    @Test
    fun `losing trust revokes the brokers of running installs`() = runBlocking<Unit> {
        val f = fixture()
        f.host.enable(PLUGIN_PKG, CERT)
        val id = f.host.install(PLUGIN_ID, "game-1", "windows").installId
        val broker = f.plugin.brokers.getValue(id)
        f.packages.signers[PLUGIN_PKG] = setOf(OTHER_CERT)
        f.host.refresh()

        assertEquals(TrustStatus.SignatureChanged, f.host.plugins.value.single().trust)
        assertThrows(SecurityException::class.java) { broker.open("a.bin", WRITE_CREATE) }
        val pending = f.host.installs.value.single()
        assertFalse(pending.isTerminal)
        assertEquals(listOf(id), f.store.readInstalls().map { it.installId })
        assertNull(f.host.connect(PLUGIN_ID))
        assertEquals(1, f.connector.binds.size)
    }

    @Test
    fun `single apk exposing multiple plugin services can be enabled and disabled independently`() = runBlocking<Unit> {
        val multiPkg = "org.example.multi"
        val steam = pluginPackage(pkg = multiPkg, pluginId = "multi.steam", serviceName = "$multiPkg.SteamService")
        val gog = pluginPackage(pkg = multiPkg, pluginId = "multi.gog", serviceName = "$multiPkg.GogService")
        val epic = pluginPackage(pkg = multiPkg, pluginId = "multi.epic", serviceName = "$multiPkg.EpicService")
        val f = HostFixture(
            tmp.root,
            packages = FakePackages(steam, gog, epic),
            extraPlugins = mapOf(
                "$multiPkg/$multiPkg.SteamService" to FakePlugin("multi.steam"),
                "$multiPkg/$multiPkg.GogService" to FakePlugin("multi.gog"),
            ),
        ).also { fixtures += it }

        f.host.refresh()
        assertEquals(3, f.host.plugins.value.size)
        assertTrue(f.host.plugins.value.all { it.trust == TrustStatus.Available })

        // Ambiguous enable without pluginId fails cleanly.
        assertThrows(IllegalArgumentException::class.java) { runBlocking { f.host.enable(multiPkg, CERT) } }

        // Enable Steam and GOG independently; Epic remains Available.
        f.host.enable(multiPkg, CERT, pluginId = "multi.steam")
        f.host.enable(multiPkg, CERT, pluginId = "multi.gog")
        val byId = f.host.plugins.value.associate { it.pluginId to it.trust }
        assertEquals(TrustStatus.Enabled, byId["multi.steam"])
        assertEquals(TrustStatus.Enabled, byId["multi.gog"])
        assertEquals(TrustStatus.Available, byId["multi.epic"])
        assertEquals(2, f.store.readRegistry().size)

        // Each enabled source binds its own distinct service component.
        assertNotNull(f.host.connect("multi.steam"))
        assertNotNull(f.host.connect("multi.gog"))
        assertNull(f.host.connect("multi.epic"))
        assertEquals(
            listOf("$multiPkg/$multiPkg.SteamService", "$multiPkg/$multiPkg.GogService"),
            f.connector.boundComponents,
        )

        // Disabling GOG leaves Steam enabled and intact.
        f.host.disable(multiPkg, removeInstalledFiles = false, pluginId = "multi.gog")
        val afterDisable = f.host.plugins.value.associate { it.pluginId to it.trust }
        assertEquals(TrustStatus.Enabled, afterDisable["multi.steam"])
        assertEquals(TrustStatus.Available, afterDisable["multi.gog"])
        assertEquals(listOf("multi.steam"), f.store.readRegistry().map { it.pluginId })

        // Changing the APK certificate auto-disables remaining enabled sources in that APK.
        f.packages.signers[multiPkg] = setOf(OTHER_CERT)
        f.host.refresh()
        assertEquals(TrustStatus.SignatureChanged, f.host.plugins.value.first { it.pluginId == "multi.steam" }.trust)
        assertEquals(TrustStatus.Available, f.host.plugins.value.first { it.pluginId == "multi.gog" }.trust)
    }

    @Test
    fun `two services in the same apk declaring the same plugin id conflict`() {
        val multiPkg = "org.example.dup"
        val s1 = pluginPackage(pkg = multiPkg, pluginId = "dup.id", serviceName = "$multiPkg.One")
        val s2 = pluginPackage(pkg = multiPkg, pluginId = "dup.id", serviceName = "$multiPkg.Two")
        val plugins = PluginTrust.evaluate(listOf(s1, s2), emptyList()) { _, _ -> true }.plugins
        assertTrue(plugins.all { it.trust is TrustStatus.Conflict })
    }
}
