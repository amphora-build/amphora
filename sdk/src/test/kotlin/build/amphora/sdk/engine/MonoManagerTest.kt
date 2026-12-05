package build.amphora.sdk.engine

import build.amphora.sdk.internal.AmphoraPaths
import build.amphora.sdk.internal.engine.Downloader
import build.amphora.sdk.internal.engine.TarWriter
import build.amphora.sdk.internal.engine.TarWriter.Companion.MODE_EXEC
import build.amphora.sdk.internal.io.sha256
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

class MonoManagerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var paths: AmphoraPaths
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val requests = AtomicInteger()
    private val release = CountDownLatch(1)

    @Before
    fun setUp() {
        paths = AmphoraPaths(temp.newFolder("files"), temp.newFolder("cache"), null)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        release.countDown()
        server.stop(0)
        // Installed add-ons are sealed read-only; let TemporaryFolder delete them.
        paths.root.walkTopDown().forEach { it.setWritable(true) }
    }

    @Test
    fun `downloads, verifies and installs the archive without its top-level directory`() = runTest {
        val archive = serve(buildArchive())
        var changes = 0
        val manager = manager(artifact(archive), backgroundScope, onChanged = { changes++ })
        assertEquals(AddonState.NotInstalled(artifact(archive)), settled(manager))
        assertNull(manager.installedDir())

        val result = manager.install()

        assertEquals(AddonResult.Installed(VERSION, PAYLOAD_BYTES), result)
        assertEquals(AddonState.Installed(VERSION, PAYLOAD_BYTES), manager.state.value)
        assertEquals(1, changes)
        val dir = paths.mono(VERSION)
        assertEquals(dir, manager.installedDir())
        for ((path, text) in PAYLOAD) {
            val file = File(dir, path.removePrefix("$ROOT/"))
            assertEquals(path, text, file.readText())
            assertFalse("$path is read-only", file.canWrite())
        }
        assertTrue(File(dir, "bin/mono.exe").canExecute())
        assertFalse("directories are sealed like the runtime", File(dir, "bin").canWrite())
        assertTrue(File(dir, MonoManager.MARKER).isFile)
        assertEquals("only the installed version", listOf(VERSION), paths.monoAddons.list()!!.toList())
        assertEquals("the download is gone", emptyList<String>(), paths.addonDownloads.list()?.toList().orEmpty())
        assertEquals(1, requests.get())
    }

    @Test
    fun `install is idempotent and a restarted manager finds the installed add-on`() = runTest {
        val archive = serve(buildArchive())
        val first = manager(artifact(archive), backgroundScope)
        settled(first)
        first.install()

        assertEquals(AddonResult.Installed(VERSION, PAYLOAD_BYTES), first.install())
        val restarted = manager(artifact(archive), backgroundScope)
        assertEquals(AddonState.Installed(VERSION, PAYLOAD_BYTES), settled(restarted))
        assertEquals(AddonResult.Installed(VERSION, PAYLOAD_BYTES), restarted.install())
        assertEquals("nothing downloaded twice", 1, requests.get())
    }

    @Test
    fun `a checksum mismatch is rejected, the download deleted and nothing installed`() = runTest {
        val archive = serve(buildArchive())
        val pinned = artifact(archive).copy(sha256 = "f".repeat(64))
        val manager = manager(pinned, backgroundScope)
        settled(manager)

        val result = manager.install() as AddonResult.Failed

        assertTrue(result.error is RuntimeError.Integrity)
        assertTrue(manager.state.value is AddonState.Failed)
        assertNull(manager.installedDir())
        assertFalse(paths.mono(VERSION).exists())
        assertEquals(emptyList<String>(), paths.addonDownloads.list()?.toList().orEmpty())
        assertEquals("no staging left", emptyList<String>(), paths.monoAddons.list()?.toList().orEmpty())
    }

    @Test
    fun `an archive with entries outside its top-level directory is corrupt and leaves nothing`() = runTest {
        val archive = serve(buildArchive(extra = "elsewhere/evil.dll" to "x"))
        val manager = manager(artifact(archive, files = PAYLOAD.size + 1), backgroundScope)
        settled(manager)

        val result = manager.install() as AddonResult.Failed

        assertTrue(result.error is RuntimeError.Corrupt)
        assertTrue(result.message, result.message.contains("outside $ROOT/"))
        assertNull(manager.installedDir())
        assertEquals(emptyList<String>(), paths.monoAddons.list()?.toList().orEmpty())
    }

    @Test
    fun `an archive whose totals differ from the recipe is corrupt`() = runTest {
        val archive = serve(buildArchive())
        val manager = manager(artifact(archive).copy(bytes = PAYLOAD_BYTES + 1), backgroundScope)
        settled(manager)

        val result = manager.install() as AddonResult.Failed

        assertTrue(result.error is RuntimeError.Corrupt)
        assertNull(manager.installedDir())
        assertEquals(emptyList<String>(), paths.monoAddons.list()?.toList().orEmpty())
    }

    @Test
    fun `insufficient free space fails before downloading`() = runTest {
        val archive = serve(buildArchive())
        val manager = manager(artifact(archive), backgroundScope, freeBytes = 1024)
        settled(manager)

        val result = manager.install() as AddonResult.Failed

        assertTrue(result.error is RuntimeError.Storage)
        assertEquals(0, requests.get())
    }

    @Test
    fun `cancelling a download leaves no staging and keeps the partial download to resume`() = runTest {
        val archive = buildArchive(padding = 1 shl 20)
        val bytes = archive.readBytes()
        server.createContext("/$ARCHIVE") { ex ->
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.write(bytes, 0, bytes.size / 2)
            ex.responseBody.flush()
            release.await(30, TimeUnit.SECONDS)
            runCatching { ex.responseBody.close() }
        }
        val manager = manager(artifact(archive), backgroundScope)
        settled(manager)

        val job = backgroundScope.launch { manager.install() }
        withContext(Dispatchers.Default) {
            withTimeout(30_000) { manager.state.first { it is AddonState.Downloading && it.done > 0 } }
        }
        job.cancel()
        job.join()

        val state = manager.state.value as AddonState.NotInstalled
        assertTrue("partial download kept: $state", state.downloaded > 0)
        assertNull(manager.installedDir())
        assertEquals(emptyList<String>(), paths.monoAddons.list()?.toList().orEmpty())
    }

    @Test
    fun `remove deletes the add-on, is refused while a session runs, and allows reinstalling`() = runTest {
        val archive = serve(buildArchive())
        var busy = true
        var changes = 0
        val manager = manager(artifact(archive), backgroundScope, sessionBusy = { busy }, onChanged = { changes++ })
        settled(manager)
        manager.install()

        assertThrows(IllegalStateException::class.java) { kotlinx.coroutines.runBlocking { manager.remove() } }
        assertTrue(paths.mono(VERSION).isDirectory)

        busy = false
        manager.remove()
        assertEquals(AddonState.NotInstalled(artifact(archive)), manager.state.value)
        assertNull(manager.installedDir())
        assertFalse(paths.monoAddons.exists())
        assertEquals(2, changes)

        assertEquals(AddonResult.Installed(VERSION, PAYLOAD_BYTES), manager.install())
        assertEquals(2, requests.get())
    }

    @Test
    fun `without a pinned add-on everything is a no-op`() = runTest {
        val manager = manager(null, backgroundScope)
        assertEquals(AddonState.Unavailable, manager.state.value)
        assertEquals(AddonResult.Unavailable, manager.install())
        manager.remove()
        assertNull(manager.installedDir())
        assertFalse(paths.addons.exists())
    }

    private suspend fun settled(manager: MonoManager): AddonState = manager.state.first { it != AddonState.Checking }

    private fun manager(
        artifact: AddonArtifact?,
        scope: CoroutineScope,
        sessionBusy: suspend () -> Boolean = { false },
        freeBytes: Long = 10L shl 30,
        onChanged: suspend () -> Unit = {},
    ) = MonoManager(
        artifact = artifact,
        paths = paths,
        scope = scope,
        io = Dispatchers.IO,
        downloader = Downloader("AmphoraTest", Dispatchers.IO, attempts = 1),
        sessionBusy = sessionBusy,
        freeSpace = { freeBytes },
        onChanged = onChanged,
    )

    private fun serve(archive: File): File {
        val bytes = archive.readBytes()
        server.createContext("/$ARCHIVE") { ex ->
            requests.incrementAndGet()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        return archive
    }

    private suspend fun artifact(archive: File, files: Int = PAYLOAD.size) = AddonArtifact(
        name = "wine-mono",
        version = VERSION,
        url = "$baseUrl/$ARCHIVE",
        sha256 = sha256(archive),
        size = archive.length(),
        files = files,
        bytes = PAYLOAD_BYTES + if (files > PAYLOAD.size) 1 else 0,
    )

    /** Laid out like WineHQ's tarball: GNU tar, one top-level directory, long names as `L` entries. */
    private fun buildArchive(extra: Pair<String, String>? = null, padding: Int = 0): File {
        val tar = TarWriter().dir("$ROOT/")
        for ((path, text) in PAYLOAD) {
            val mode = if (path.endsWith(".exe")) MODE_EXEC else TarWriter.MODE_FILE
            if (path.length > 100) {
                tar.entry("././@LongLink", type = 'L', content = "$path\u0000".encodeToByteArray())
                tar.file(path.take(100), text, mode)
            } else {
                tar.file(path, text, mode)
            }
        }
        extra?.let { (path, text) -> tar.file(path, text) }
        // Incompressible filler so a test can stop a download halfway.
        if (padding > 0) tar.raw(java.util.Random(1).let { r -> ByteArray(padding).also(r::nextBytes) })
        tar.end()
        val dest = File(temp.root, ARCHIVE)
        XZOutputStream(dest.outputStream(), LZMA2Options(1)).use { it.write(tar.bytes()) }
        return dest
    }

    private companion object {
        const val VERSION = "10.4.1"
        const val ROOT = "wine-mono-$VERSION"
        const val ARCHIVE = "wine-mono-$VERSION-x86.tar.xz"
        val PAYLOAD =
            linkedMapOf(
                "$ROOT/bin/libmono-2.0-x86_64.dll" to "mono64",
                "$ROOT/bin/libmono-2.0-x86.dll" to "mono32",
                "$ROOT/bin/mono.exe" to "exe",
                "$ROOT/support/winemono-support.msi" to "msi",
                "$ROOT/lib/mono/4.5/Facades/" + "System.Runtime.InteropServices.WindowsRuntime".repeat(2) + ".dll" to
                    "facade",
            )
        val PAYLOAD_BYTES = PAYLOAD.values.sumOf { it.length.toLong() }
    }
}
