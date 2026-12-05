package build.amphora.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallCallbackTest {
    private var now = 1_000L
    private val remote = FakeInstallCallback()
    private val cb = InstallCallback(remote) { now }

    @Test
    fun `progress is throttled to 4 Hz`() {
        assertTrue(cb.onProgress(progress(1)))
        for (i in 2L..20L) {
            now += 10
            assertFalse(cb.onProgress(progress(i)))
        }
        now = 1_000L + PluginContract.PROGRESS_MIN_INTERVAL_MS
        assertTrue(cb.onProgress(progress(21)))
        assertEquals(listOf(1L, 21L), remote.progress.map { it.bytesDone })
    }

    @Test
    fun `completion is always forwarded`() {
        cb.onProgress(progress(10))
        now += 1
        assertTrue(cb.onProgress(progress(1000)))
        now += 1
        val files = InstallProgress().apply {
            filesDone = 5
            filesTotal = 5
        }
        assertTrue(cb.onProgress(files))
        assertEquals(3, remote.progress.size)
    }

    @Test
    fun `post-download extraction updates stay throttled after bytes reach total`() {
        assertTrue(cb.onProgress(progress(1000)))
        for (file in 1..20) {
            now += 5
            val p = progress(1000).apply { filesDone = file }
            assertFalse("file $file should be throttled", cb.onProgress(p))
        }
        assertEquals(1, remote.progress.size)
        now += PluginContract.PROGRESS_MIN_INTERVAL_MS
        assertTrue(cb.onProgress(progress(1000).apply { filesDone = 21 }))
        assertEquals(2, remote.progress.size)
    }

    @Test
    fun `state transitions are immediate and flush dropped progress first`() {
        cb.onProgress(progress(1))
        now += 10
        cb.onProgress(progress(500))
        assertTrue(cb.state("i1", InstallState.STATUS_PAUSED))
        now += 1
        assertTrue(cb.state("i1", InstallState.STATUS_RUNNING))
        assertEquals(listOf("progress:1", "progress:500", "state:3", "state:1"), remote.events)
    }

    @Test
    fun `done and failed carry their payloads`() {
        val result = InstallResult().apply { installId = "i1" }
        cb.done(result)
        cb.failed("i1", pluginError(PluginError.CODE_STORAGE, "Full"))
        val (done, failed) = remote.states
        assertEquals(InstallState.STATUS_DONE, done.status)
        assertSame(result, done.result)
        assertEquals("i1", done.installId)
        assertEquals(InstallState.STATUS_FAILED, failed.status)
        assertEquals(PluginError.CODE_STORAGE, failed.error?.code)
    }

    @Test
    fun `a dead host is swallowed and reported`() {
        assertTrue(cb.isHostAlive)
        remote.dead = true
        assertFalse(cb.onProgress(progress(1)))
        assertFalse(cb.isHostAlive)
        now += 1_000
        assertFalse(cb.state("i1", InstallState.STATUS_WAITING_HOST))
        assertFalse(cb.onProgress(progress(1000)))
        assertTrue(remote.events.isEmpty())
    }
}
