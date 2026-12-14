package build.amphora.sdk.engine

import build.amphora.sdk.internal.AmphoraJson
import build.amphora.sdk.internal.AmphoraPaths
import build.amphora.sdk.internal.engine.Downloader
import build.amphora.sdk.internal.engine.RuntimeChannelSync
import build.amphora.sdk.internal.engine.RuntimeInstaller
import build.amphora.sdk.internal.engine.TarWriter
import build.amphora.sdk.internal.engine.TarWriter.Companion.MODE_EXEC
import build.amphora.sdk.internal.engine.TarWriter.Companion.MODE_FILE
import build.amphora.sdk.internal.io.sha256
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.EdECPrivateKeySpec
import java.security.spec.NamedParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

class RuntimeManagerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var paths: AmphoraPaths
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        paths = AmphoraPaths(temp.newFolder("files"), temp.newFolder("cache"), temp.newFolder("sideload"))
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun `downloads, verifies, extracts, cleans stale runtimes, and verifies on disk`() = runTest {
        val archive = buildArchive(File(temp.root, "$NAME.tar.xz"))
        val archiveBytes = archive.readBytes()
        server.createContext("/$NAME.tar.xz") { ex ->
            ex.sendResponseHeaders(200, archiveBytes.size.toLong())
            ex.responseBody.use { it.write(archiveBytes) }
        }
        val stale = File(paths.runtimes, "old-runtime").apply { mkdirs() }
        File(stale, "leftover").writeText("old")

        val manager = manager(recipe(archive), backgroundScope)
        assertTrue(manager.state.first { it !is RuntimeState.Checking } is RuntimeState.Missing)

        manager.install()
        val ready = manager.state.first { it is RuntimeState.Ready || it is RuntimeState.Failed }
        assertTrue("expected Ready, got $ready", ready is RuntimeState.Ready)
        assertFalse("stale runtime should be cleaned", stale.exists())
        assertTrue(manager.verify().ok)
    }

    @Test
    fun `uses a matching side-loaded archive without touching the network`() = runTest {
        val sideloaded = buildArchive(File(paths.sideload!!, "$NAME.tar.xz"))
        val manager = manager(recipe(sideloaded, url = "http://127.0.0.1:1/unreachable.tar.xz"), backgroundScope)
        val initial = manager.state.first { it !is RuntimeState.Checking } as RuntimeState.Missing
        assertTrue(initial.sideloaded)

        manager.install()
        val ready = manager.state.first { it is RuntimeState.Ready || it is RuntimeState.Failed }
        assertTrue("expected Ready from sideload, got $ready", ready is RuntimeState.Ready)
    }

    @Test
    fun `integrity mismatch deletes the partial download and reports Integrity error`() = runTest {
        val archive = buildArchive(File(temp.root, "$NAME.tar.xz"))
        val archiveBytes = archive.readBytes()
        server.createContext("/bad.tar.xz") { ex ->
            ex.sendResponseHeaders(200, archiveBytes.size.toLong())
            ex.responseBody.use { it.write(archiveBytes) }
        }
        val badRecipe = recipe(archive, url = "$baseUrl/bad.tar.xz", sha256Override = "f".repeat(64))
        val manager = manager(badRecipe, backgroundScope)
        manager.state.first { it !is RuntimeState.Checking }

        manager.install()
        val failed = manager.state.first { it is RuntimeState.Failed } as RuntimeState.Failed
        assertTrue(failed.error is RuntimeError.Integrity)
        assertFalse(File(paths.downloads, "$NAME.tar.xz.part").exists())
    }

    @Test
    fun `insufficient free space fails before downloading`() = runTest {
        val archive = buildArchive(File(temp.root, "$NAME.tar.xz"))
        val manager = manager(recipe(archive), backgroundScope, freeBytes = 1024L)
        manager.state.first { it !is RuntimeState.Checking }

        manager.install()
        val failed = manager.state.first { it is RuntimeState.Failed } as RuntimeState.Failed
        assertTrue(failed.error is RuntimeError.Storage)
    }

    @Test
    fun `verify detects missing files and uninstall is refused while session is busy`() = runTest {
        val sideloaded = buildArchive(File(paths.sideload!!, "$NAME.tar.xz"))
        var busy = true
        val manager = manager(recipe(sideloaded), backgroundScope, sessionBusy = { busy })
        manager.state.first { it !is RuntimeState.Checking }
        manager.install()
        val ready = manager.state.first { it is RuntimeState.Ready } as RuntimeState.Ready

        assertTrue(manager.verify().ok)
        val dir = ready.runtime.dir
        dir.setWritable(true)
        File(dir, "lib").setWritable(true)
        assertTrue(File(dir, "lib/libfreetype.so").delete())
        assertFalse(manager.verify().ok)

        try {
            manager.uninstall()
            fail("uninstall should be refused while a session is active")
        } catch (_: IllegalStateException) {
            // expected
        }

        busy = false
        manager.uninstall()
        assertTrue(manager.state.first { it is RuntimeState.Missing } is RuntimeState.Missing)
    }

    @Test
    fun `applies verified OTA update, retains N-1 bundled runtime, refuses switch when busy, and rolls back offline`() =
        runTest {
            val bundledArchive = buildArchive(File(paths.sideload!!, "$NAME.tar.xz"), NAME)
            val nextName = "amphora-wine-11.0-next"
            val nextArchive = buildArchive(File(paths.sideload!!, "$nextName.tar.xz"), nextName)
            val nextArtifact =
                RuntimeArtifact(
                    name = nextName,
                    url =
                    "https://github.com/amphora-build/amphora-engine/releases/download/" +
                        "$nextName/$nextName.tar.xz",
                    sha256 = sha256(nextArchive),
                    size = nextArchive.length(),
                    files = PAYLOAD.size,
                    bytes = PAYLOAD.values.sumOf { it.encodeToByteArray().size.toLong() },
                )
            val remoteManifest =
                RuntimeChannelSync.RemoteRuntimeManifest(
                    format = 1,
                    protocol = 1,
                    id = "2026.12-m3.30",
                    channelSeq = 30,
                    updatedAt = "2026-12-13T14:00:00Z",
                    runtime = nextArtifact,
                    components = setOf(Component.Wine),
                    notes = "Next runtime",
                )
            serveSignedManifest(remoteManifest)

            var busy = false
            val bundled =
                recipe(bundledArchive, id = "2026.12-m3.29", channelSeq = 29, shaderCacheUrl = baseUrl)
            val manager =
                manager(
                    bundled,
                    backgroundScope,
                    sessionBusy = { busy },
                    trustedPublicKeys = mapOf(TEST_KEY_ID to TEST_PUBLIC_KEY),
                )
            manager.state.first { it !is RuntimeState.Checking }
            manager.install()
            val readyBundled = manager.state.first { it is RuntimeState.Ready } as RuntimeState.Ready
            assertEquals(NAME, readyBundled.runtime.manifest.name)

            // Check discovers the newer signed update
            val check = manager.checkForUpdates(force = true)
            assertTrue("expected Available, got $check", check is UpdateCheckResult.Available)
            assertEquals("2026.12-m3.30", manager.availableUpdate.value?.recipeId)

            // Refused while a game session is active
            busy = true
            assertTrue(manager.applyUpdate() is RuntimeSwitchResult.Busy)
            busy = false

            // Apply switches recipe, installs nextName, and retains bundled NAME on disk as N-1 slot
            val switched = manager.applyUpdate()
            assertTrue("expected Switched, got $switched", switched is RuntimeSwitchResult.Switched)
            val readyNext =
                manager.state.first {
                    it is RuntimeState.Ready && it.runtime.manifest.name == nextName
                } as RuntimeState.Ready
            assertEquals(nextName, readyNext.runtime.manifest.name)
            assertEquals("2026.12-m3.30", manager.recipe.value.id)
            assertEquals(RuntimeSource.Channel, manager.source.value)
            assertTrue(manager.canRollback.value)
            assertNull(manager.availableUpdate.value)
            assertTrue(
                "N-1 bundled runtime must be retained for instant rollback",
                File(paths.runtimes, NAME).isDirectory,
            )

            // Remove sideloaded archives to prove rollback works strictly offline from the retained N-1 slot
            assertTrue(bundledArchive.delete())
            assertTrue(nextArchive.delete())

            busy = true
            assertTrue(manager.rollback() is RuntimeSwitchResult.Busy)
            busy = false

            val rolledBack = manager.rollback()
            assertTrue("expected Switched on rollback, got $rolledBack", rolledBack is RuntimeSwitchResult.Switched)
            val restored = manager.state.value as RuntimeState.Ready
            assertEquals(NAME, restored.runtime.manifest.name)
            assertEquals("2026.12-m3.29", manager.recipe.value.id)
            assertEquals(RuntimeSource.Bundled, manager.source.value)
            assertFalse(manager.canRollback.value)
            assertEquals("2026.12-m3.30", manager.availableUpdate.value?.recipeId)
            assertFalse(
                "rollback must reclaim superseded channel runtime directory",
                File(paths.runtimes, nextName).exists(),
            )
        }

    @Test
    fun `transactional OTA failure on 29 to 30 to 31 keeps 30 active, Ready, and intact on disk`() = runTest {
        val rt29Archive = buildArchive(File(paths.sideload!!, "$NAME.tar.xz"), NAME)
        val rt30Name = "amphora-wine-11.0-r30"
        val rt30Archive = buildArchive(File(paths.sideload!!, "$rt30Name.tar.xz"), rt30Name)
        val rt30Artifact =
            RuntimeArtifact(
                name = rt30Name,
                url =
                "https://github.com/amphora-build/amphora-engine/releases/download/" +
                    "$rt30Name/$rt30Name.tar.xz",
                sha256 = sha256(rt30Archive),
                size = rt30Archive.length(),
                files = PAYLOAD.size,
                bytes = PAYLOAD.values.sumOf { it.encodeToByteArray().size.toLong() },
            )
        val manifest30 =
            RuntimeChannelSync.RemoteRuntimeManifest(
                format = 1,
                protocol = 1,
                id = "2026.12-m3.30",
                channelSeq = 30,
                updatedAt = "2026-12-13T14:00:00Z",
                runtime = rt30Artifact,
                components = setOf(Component.Wine),
            )
        serveSignedManifest(manifest30)

        val bundled = recipe(rt29Archive, id = "2026.12-m3.29", channelSeq = 29, shaderCacheUrl = baseUrl)
        val manager =
            manager(
                bundled,
                backgroundScope,
                trustedPublicKeys = mapOf(TEST_KEY_ID to TEST_PUBLIC_KEY),
            )
        manager.state.first { it !is RuntimeState.Checking }
        manager.install()
        manager.state.first { it is RuntimeState.Ready }

        assertTrue(manager.checkForUpdates(force = true) is UpdateCheckResult.Available)
        assertTrue(manager.applyUpdate() is RuntimeSwitchResult.Switched)
        assertEquals("2026.12-m3.30", manager.recipe.value.id)
        assertTrue(File(paths.runtimes, NAME).isDirectory)
        assertTrue(File(paths.runtimes, rt30Name).isDirectory)

        // Now publish 31 whose archive fails integrity verification (bad sha256 on sideloaded archive).
        val rt31Name = "amphora-wine-11.0-r31"
        val rt31Archive = buildArchive(File(paths.sideload!!, "$rt31Name.tar.xz"), rt31Name)
        val manifest31 =
            RuntimeChannelSync.RemoteRuntimeManifest(
                format = 1,
                protocol = 1,
                id = "2026.12-m3.31",
                channelSeq = 31,
                updatedAt = "2026-12-14T10:00:00Z",
                runtime =
                RuntimeArtifact(
                    name = rt31Name,
                    url =
                    "https://github.com/amphora-build/amphora-engine/releases/download/" +
                        "$rt31Name/$rt31Name.tar.xz",
                    sha256 = "f".repeat(64),
                    size = rt31Archive.length(),
                    files = PAYLOAD.size,
                    bytes = PAYLOAD.values.sumOf { it.encodeToByteArray().size.toLong() },
                ),
                components = setOf(Component.Wine),
            )
        serveSignedManifest(manifest31)

        assertTrue(manager.checkForUpdates(force = true) is UpdateCheckResult.Available)
        val failed = manager.applyUpdate()
        assertTrue("expected Failed on corrupt 31, got $failed", failed is RuntimeSwitchResult.Failed)
        // Must remain on healthy 30, Ready, with 29 + 30 intact and 31 still retryable.
        assertEquals("2026.12-m3.30", manager.recipe.value.id)
        assertEquals(RuntimeSource.Channel, manager.source.value)
        assertTrue(manager.canRollback.value)
        val state = manager.state.value as RuntimeState.Ready
        assertEquals(rt30Name, state.runtime.manifest.name)
        assertEquals("2026.12-m3.31", manager.availableUpdate.value?.recipeId)
        assertTrue(File(paths.runtimes, NAME).isDirectory)
        assertTrue(File(paths.runtimes, rt30Name).isDirectory)
        assertFalse(File(paths.runtimes, rt31Name).exists())
    }

    @Test
    fun `apk catch-up refresh cleans orphaned OTA dir and uninstall clears templates and refreshes availableUpdate`() =
        runTest {
            val bundledArchive = buildArchive(File(paths.sideload!!, "$NAME.tar.xz"), NAME)
            val nextName = "amphora-wine-11.0-next2"
            val nextArchive = buildArchive(File(paths.sideload!!, "$nextName.tar.xz"), nextName)
            val manifest =
                RuntimeChannelSync.RemoteRuntimeManifest(
                    format = 1,
                    protocol = 1,
                    id = "2026.12-m3.30",
                    channelSeq = 30,
                    updatedAt = "2026-12-14T10:00:00Z",
                    runtime =
                    RuntimeArtifact(
                        name = nextName,
                        url =
                        "https://github.com/amphora-build/amphora-engine/releases/download/" +
                            "$nextName/$nextName.tar.xz",
                        sha256 = sha256(nextArchive),
                        size = nextArchive.length(),
                        files = PAYLOAD.size,
                        bytes = PAYLOAD.values.sumOf { it.encodeToByteArray().size.toLong() },
                    ),
                    components = setOf(Component.Wine),
                )
            serveSignedManifest(manifest)

            val bundled = recipe(bundledArchive, id = "2026.12-m3.29", channelSeq = 29, shaderCacheUrl = baseUrl)
            val manager =
                manager(
                    bundled,
                    backgroundScope,
                    trustedPublicKeys = mapOf(TEST_KEY_ID to TEST_PUBLIC_KEY),
                )
            manager.state.first { it !is RuntimeState.Checking }
            manager.install()
            manager.state.first { it is RuntimeState.Ready }

            // Simulate an orphaned OTA runtime dir left after an APK catch-up; a fresh manager's startup refresh
            // must reclaim it once the bundled runtime is found Ready.
            val orphanOta = File(paths.runtimes, "amphora-wine-11.0-orphan-ota").apply { mkdirs() }
            File(orphanOta, "marker").writeText("old")
            val restarted =
                manager(
                    bundled,
                    backgroundScope,
                    trustedPublicKeys = mapOf(TEST_KEY_ID to TEST_PUBLIC_KEY),
                )
            assertTrue(restarted.state.first { it !is RuntimeState.Checking } is RuntimeState.Ready)
            assertFalse("APK catch-up refresh must remove orphaned OTA dir", orphanOta.exists())

            // Apply update, create a dummy template dir, then uninstall: templates cleared + availableUpdate recomputed.
            assertTrue(restarted.checkForUpdates(force = true) is UpdateCheckResult.Available)
            assertTrue(restarted.applyUpdate() is RuntimeSwitchResult.Switched)
            val tpl = File(paths.templates, "2026.12-m3.30").apply { mkdirs() }
            File(tpl, "dummy").writeText("t")
            restarted.uninstall()
            assertFalse("uninstall must delete templates", paths.templates.exists())
            assertEquals("2026.12-m3.30", restarted.availableUpdate.value?.recipeId)
        }

    @Test
    fun `ignores lagging signed channel manifest so newer bundled APK is never downgraded`() = runTest {
        val bundledArchive = buildArchive(File(paths.sideload!!, "$NAME.tar.xz"), NAME)
        val staleName = "amphora-wine-11.0-stale"
        val staleManifest =
            RuntimeChannelSync.RemoteRuntimeManifest(
                format = 1,
                protocol = 1,
                id = "2026.12-m3.28",
                channelSeq = 28,
                updatedAt = "2026-12-12T10:00:00Z",
                runtime =
                RuntimeArtifact(
                    name = staleName,
                    url =
                    "https://github.com/amphora-build/amphora-engine/releases/download/" +
                        "$staleName/$staleName.tar.xz",
                    sha256 = "ab".repeat(32),
                    size = 1024L,
                    files = 3,
                    bytes = 4096L,
                ),
                components = setOf(Component.Wine),
            )
        serveSignedManifest(staleManifest)

        val bundled = recipe(bundledArchive, id = "2026.12-m3.29", channelSeq = 29, shaderCacheUrl = baseUrl)
        val manager =
            manager(
                bundled,
                backgroundScope,
                trustedPublicKeys = mapOf(TEST_KEY_ID to TEST_PUBLIC_KEY),
            )
        manager.state.first { it !is RuntimeState.Checking }

        assertEquals(UpdateCheckResult.UpToDate, manager.checkForUpdates(force = true))
        assertNull(manager.availableUpdate.value)
        assertTrue(manager.applyUpdate() is RuntimeSwitchResult.Unavailable)
    }

    private fun manager(
        recipe: Recipe,
        scope: kotlinx.coroutines.CoroutineScope,
        sessionBusy: suspend () -> Boolean = { false },
        freeBytes: Long = 10L shl 30,
        trustedPublicKeys: Map<String, ByteArray> = emptyMap(),
    ) = RuntimeManager(
        recipe = recipe,
        paths = paths,
        scope = scope,
        io = Dispatchers.IO,
        downloader = Downloader("AmphoraTest", Dispatchers.IO, attempts = 1),
        installer = RuntimeInstaller(paths.runtimes),
        sessionBusy = sessionBusy,
        freeSpace = { freeBytes },
        trustedPublicKeys = trustedPublicKeys,
    )

    private suspend fun recipe(
        archive: File,
        url: String = "$baseUrl/$NAME.tar.xz",
        sha256Override: String? = null,
        id: String = "test-recipe",
        channelSeq: Int = 0,
        shaderCacheUrl: String? = null,
    ): Recipe = Recipe(
        format = Recipe.FORMAT,
        id = id,
        channelSeq = channelSeq,
        shaderCacheUrl = shaderCacheUrl,
        runtime =
        RuntimeArtifact(
            name = NAME,
            url = url,
            sha256 = sha256Override ?: sha256(archive),
            size = archive.length(),
            files = PAYLOAD.size,
            bytes = PAYLOAD.values.sumOf { it.encodeToByteArray().size.toLong() },
        ),
        components = setOf(Component.Wine),
    )

    private fun serveSignedManifest(manifest: RuntimeChannelSync.RemoteRuntimeManifest) {
        val bodyBytes =
            AmphoraJson.encodeToString(RuntimeChannelSync.RemoteRuntimeManifest.serializer(), manifest).toByteArray()
        val sha = MessageDigest.getInstance("SHA-256").digest(bodyBytes).joinToString("") { "%02x".format(it) }
        val payload =
            RuntimeChannelSync.signedPayload(
                manifest.protocol,
                manifest.format,
                sha,
                bodyBytes.size.toLong(),
                manifest.updatedAt,
            )
        val priv =
            KeyFactory.getInstance("Ed25519")
                .generatePrivate(EdECPrivateKeySpec(NamedParameterSpec.ED25519, TEST_SEED))
        val sig =
            Signature.getInstance("Ed25519").run {
                initSign(priv)
                update(payload)
                sign()
            }.joinToString("") { "%02x".format(it) }
        val meta =
            RuntimeChannelSync.RemoteRuntimeMeta(
                format = manifest.format,
                protocol = manifest.protocol,
                id = manifest.id,
                sha256 = sha,
                size = bodyBytes.size.toLong(),
                updatedAt = manifest.updatedAt,
                signature = sig,
                keyId = TEST_KEY_ID,
            )
        val metaBytes =
            AmphoraJson.encodeToString(RuntimeChannelSync.RemoteRuntimeMeta.serializer(), meta).toByteArray()
        runCatching { server.removeContext("/v1/runtime/p1.meta.json") }
        runCatching { server.removeContext("/v1/runtime/p1.json") }
        server.createContext("/v1/runtime/p1.meta.json") { ex ->
            ex.sendResponseHeaders(200, metaBytes.size.toLong())
            ex.responseBody.use { it.write(metaBytes) }
        }
        server.createContext("/v1/runtime/p1.json") { ex ->
            ex.sendResponseHeaders(200, bodyBytes.size.toLong())
            ex.responseBody.use { it.write(bodyBytes) }
        }
    }

    private fun buildArchive(dest: File, name: String = NAME): File {
        val manifest =
            RuntimeManifest(
                format = RuntimeManifest.FORMAT,
                name = name,
                abi = "arm64-v8a",
                minSdk = 30,
                wine = WineInfo("11.0", "deadbeef", "wine-11.0", listOf("aarch64")),
                loader = "lib/wine/aarch64-unix/wine",
                server = "bin/wineserver",
                libraryPath = listOf("lib", "lib/wine/aarch64-unix"),
                files = PAYLOAD.size,
                bytes = PAYLOAD.values.sumOf { it.encodeToByteArray().size.toLong() },
            )
        val tar = TarWriter()
        tar.file(
            RuntimeManifest.FILE_NAME,
            AmphoraJson.encodeToString(RuntimeManifest.serializer(), manifest),
            MODE_FILE,
        )
        for ((rel, text) in PAYLOAD) {
            tar.file(rel, text, if (rel in EXECUTABLES) MODE_EXEC else MODE_FILE)
        }
        tar.end()
        XZOutputStream(dest.outputStream(), LZMA2Options(1)).use { it.write(tar.bytes()) }
        return dest
    }

    private companion object {
        const val NAME = "amphora-wine-11.0-test"
        val PAYLOAD =
            linkedMapOf(
                "lib/wine/aarch64-unix/wine" to "loader",
                "bin/wineserver" to "server",
                "lib/libfreetype.so" to "ft",
            )
        val EXECUTABLES = setOf("lib/wine/aarch64-unix/wine", "bin/wineserver")
        const val TEST_KEY_ID = "test-runtime-2026"
        val TEST_SEED =
            "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60".chunked(2)
                .map { it.toInt(16).toByte() }.toByteArray()
        val TEST_PUBLIC_KEY =
            "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a".chunked(2)
                .map { it.toInt(16).toByte() }.toByteArray()
    }
}
