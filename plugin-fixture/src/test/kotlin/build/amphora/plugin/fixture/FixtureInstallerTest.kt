package build.amphora.plugin.fixture

import android.os.DeadObjectException
import build.amphora.plugin.FileBroker
import build.amphora.plugin.InstallAction
import build.amphora.plugin.InstallRequest
import build.amphora.plugin.InstallState
import build.amphora.plugin.PluginError
import build.amphora.plugin.PluginException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FixtureInstallerTest {
    private val root: File = Files.createTempDirectory("fixture").toFile()
    private val pool = Executors.newCachedThreadPool()
    private val caseDemo = FixtureCatalog.builtIn.first { it.id == "case-demo" }

    /** 1 MB in 1 KB chunks every 2 ms: long enough to pause, resume and cancel. */
    private val slow = FixtureGame(
        "slow",
        "Slow",
        "slow:1",
        exe = "slow.exe",
        files = listOf("slow.bin" to ByteArray(1024 * 1024)),
        chunkBytes = 1024,
        chunkDelayMs = 2,
    )

    @After
    fun tearDown() {
        pool.shutdownNow()
        root.deleteRecursively()
    }

    private fun installer(executor: Executor = Executor(Runnable::run)) =
        FixtureInstaller(executor, { code -> "error $code" }, ::fakeOutput)

    private fun request(game: FixtureGame, installed: String? = null, verify: Boolean = false) =
        InstallRequest().apply {
            sourceGameId = game.id
            variantId = FixtureGame.VARIANT_ID
            installedToken = installed
            this.verify = verify
            locale = "en-US"
        }

    private fun broker() = FakeBroker(root)

    @Test
    fun `fresh install writes every file and reports the launch target`() {
        val cb = FakeCallback()
        val id = installer().start(UID_A, caseDemo, request(caseDemo), FileBroker(broker()), cb.wrap())
        val done = cb.await(InstallState.STATUS_DONE)
        assertEquals(id, done.installId)
        assertEquals("case-demo:1", done.result!!.buildToken)
        val target = done.result!!.launchTargets.single()
        assertEquals("bin/demo.exe", target.exeRelPath)
        assertEquals("bin", target.workingDirRel)
        assertTrue(target.primary)
        caseDemo.files.forEach { (path, bytes) -> assertArrayEquals(bytes, File(root, path).readBytes()) }
        assertTrue(cb.progress.last().filesDone == 3 && cb.progress.last().bytesDone == caseDemo.sizeBytes)
    }

    @Test
    fun `matching installed token converges without touching files`() {
        val sink = broker()
        val cb = FakeCallback()
        installer().start(UID_A, caseDemo, request(caseDemo, installed = "case-demo:1"), FileBroker(sink), cb.wrap())
        assertEquals("case-demo:1", cb.await(InstallState.STATUS_DONE).result!!.buildToken)
        assertTrue(sink.opened.isEmpty())
    }

    @Test
    fun `verify repairs only missing or wrongly sized files`() {
        val installer = installer()
        installer.start(UID_A, caseDemo, request(caseDemo), FileBroker(broker()), FakeCallback().wrap())
        File(root, "bin/demo.exe").delete()
        File(root, "Data/alpha.txt").writeText("x")
        val sink = broker()
        val cb = FakeCallback()
        installer.start(UID_A, caseDemo, request(caseDemo, "case-demo:1", verify = true), FileBroker(sink), cb.wrap())
        cb.await(InstallState.STATUS_VERIFYING)
        cb.await(InstallState.STATUS_DONE)
        assertEquals(listOf("Data/alpha.txt", "bin/demo.exe"), sink.opened)
        caseDemo.files.forEach { (path, bytes) -> assertArrayEquals(bytes, File(root, path).readBytes()) }
    }

    @Test
    fun `other uids cannot see a task and attach replays the terminal state`() {
        val installer = installer()
        val id = installer.start(UID_A, caseDemo, request(caseDemo), FileBroker(broker()), FakeCallback().wrap())
        listOf<() -> Unit>(
            { installer.attach(UID_B, id, FileBroker(broker()), FakeCallback().wrap()) },
            { installer.control(UID_B, id, InstallAction.CANCEL) },
            { installer.control(UID_B, id, InstallAction.FORGET) },
        ).forEach { call ->
            val e = assertThrows(PluginException::class.java) { call() }
            assertEquals(PluginError.CODE_NOT_FOUND, e.error.code)
        }
        val replay = FakeCallback()
        installer.attach(UID_A, id, FileBroker(broker()), replay.wrap())
        assertEquals("bin/demo.exe", replay.await(InstallState.STATUS_DONE).result!!.launchTargets.single().exeRelPath)
        assertEquals(3, replay.progress.single().filesDone)
    }

    @Test
    fun `pause resume cancel and forget`() {
        val installer = installer(pool)
        val cb = FakeCallback()
        val id = installer.start(UID_A, slow, request(slow), FileBroker(broker()), cb.wrap())
        cb.await(InstallState.STATUS_RUNNING)
        installer.control(UID_A, id, InstallAction.PAUSE)
        cb.await(InstallState.STATUS_PAUSED)
        installer.control(UID_A, id, InstallAction.RESUME)
        cb.await(InstallState.STATUS_RUNNING)
        installer.control(UID_A, id, InstallAction.CANCEL)
        cb.await(InstallState.STATUS_CANCELLED)
        val replay = FakeCallback()
        installer.attach(UID_A, id, FileBroker(broker()), replay.wrap())
        replay.await(InstallState.STATUS_CANCELLED)
        installer.control(UID_A, id, InstallAction.FORGET)
        val e = assertThrows(PluginException::class.java) { installer.control(UID_A, id, InstallAction.CANCEL) }
        assertEquals(PluginError.CODE_NOT_FOUND, e.error.code)
    }

    @Test
    fun `broker failures end the task as an io failure`() {
        listOf(
            SecurityException("revoked"),
            IllegalStateException("cannot open"),
            IOException("disk"),
        ).forEach { cause ->
            val sink = broker().apply { openFailures += cause }
            val cb = FakeCallback()
            installer().start(UID_A, caseDemo, request(caseDemo), FileBroker(sink), cb.wrap())
            val failed = cb.await(InstallState.STATUS_FAILED)
            assertEquals(PluginError.CODE_IO, failed.error!!.code)
            assertTrue(failed.error!!.debugMessage!!.contains(cause.message!!))
        }
    }

    @Test
    fun `a dead host parks the task until attach brings a new broker`() {
        val installer = installer(pool)
        val cb = FakeCallback()
        val sink = broker().apply { openFailures += DeadObjectException() }
        val id = installer.start(UID_A, caseDemo, request(caseDemo), FileBroker(sink), cb.wrap())
        cb.await(InstallState.STATUS_WAITING_HOST)
        val resumed = FakeCallback()
        installer.attach(UID_A, id, FileBroker(broker()), resumed.wrap())
        resumed.await(InstallState.STATUS_DONE)
        caseDemo.files.forEach { (path, bytes) -> assertArrayEquals(bytes, File(root, path).readBytes()) }
    }

    private companion object {
        const val UID_A = 10_100
        const val UID_B = 10_200
    }
}
