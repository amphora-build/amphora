package build.amphora.plugins

import build.amphora.plugin.InstallState
import build.amphora.plugin.host.ActiveInstall
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstallPhaseTest {
    private fun install(
        status: Int = InstallState.STATUS_RUNNING,
        bytesDone: Long = 0,
        bytesTotal: Long = 0,
        filesDone: Int = 0,
        filesTotal: Int = 0,
        speedBps: Long = 0,
    ) = ActiveInstall(
        installId = "i",
        pluginId = "p",
        sourceGameId = "1",
        variantId = "public",
        gameDir = File("/tmp/game"),
        status = status,
        bytesDone = bytesDone,
        bytesTotal = bytesTotal,
        filesDone = filesDone,
        filesTotal = filesTotal,
        speedBps = speedBps,
    )

    @Test
    fun `big files still downloading are plain downloading`() {
        val running = install(bytesDone = 1_000_000_000, bytesTotal = 4_000_000_000, filesDone = 10, filesTotal = 2_000)
        assertEquals(InstallPhase.Downloading, running.phase())
    }

    @Test
    fun `a tail of many small files is named as such`() {
        val tail = install(bytesDone = 3_990_000_000, bytesTotal = 4_000_000_000, filesDone = 500, filesTotal = 2_000)
        assertEquals(InstallPhase.SmallFiles, tail.phase())
    }

    @Test
    fun `a few files left is not a small-file tail`() {
        val end = install(bytesDone = 3_999_000_000, bytesTotal = 4_000_000_000, filesDone = 1_990, filesTotal = 2_000)
        assertEquals(InstallPhase.Downloading, end.phase())
    }

    @Test
    fun `all bytes in but still running is finalizing`() {
        val done = install(bytesDone = 4_000_000_000, bytesTotal = 4_000_000_000, filesDone = 1_999, filesTotal = 2_000)
        assertEquals(InstallPhase.Finalizing, done.phase())
    }

    @Test
    fun `verifying status and other statuses`() {
        assertEquals(InstallPhase.Verifying, install(status = InstallState.STATUS_VERIFYING).phase())
        assertEquals(
            InstallPhase.Finalizing,
            install(status = InstallState.STATUS_VERIFYING, bytesDone = 10, bytesTotal = 10).phase(),
        )
        assertNull(install(status = InstallState.STATUS_PAUSED).phase())
        assertNull(install(status = InstallState.STATUS_DONE).phase())
    }

    @Test
    fun `disk rate is the drop in free space per second and never negative`() {
        var free = 10_000_000L
        var now = 0L
        val list = listOf(install(bytesTotal = 100, speedBps = 50))
        val tracker = DownloadSpeedTracker(
            MutableStateFlow(list),
            CoroutineScope(Dispatchers.Unconfined),
            freeBytes = { free },
            nowMs = { now },
        )
        tracker.recordSample(list, appendSpeed = true)
        now = 500
        free -= 1_000_000
        tracker.recordSample(list, appendSpeed = true)
        assertEquals(2_000_000L, tracker.telemetry.value.diskBps)
        assertEquals(9_000_000L, tracker.telemetry.value.freeBytes)
        now = 1_000
        free += 5_000_000
        tracker.recordSample(list, appendSpeed = true)
        assertEquals(1_000_000L, tracker.telemetry.value.diskBps)
        assertEquals(3, tracker.telemetry.value.diskSamplesBps.size)
    }
}
