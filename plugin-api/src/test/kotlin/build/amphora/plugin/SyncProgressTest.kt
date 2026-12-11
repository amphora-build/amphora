package build.amphora.plugin

import android.os.DeadObjectException
import android.os.IBinder
import android.os.ParcelFileDescriptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncProgressTest {
    private class RecordingSyncProgress : ISyncProgress {
        val events = mutableListOf<String>()
        var dead = false

        override fun onProgress(
            phase: Int,
            doneFiles: Int,
            totalFiles: Int,
            doneBytes: Long,
            totalBytes: Long,
            currentFile: String?,
        ) {
            if (dead) throw DeadObjectException()
            events += "$phase:$doneFiles/$totalFiles:$doneBytes/$totalBytes:$currentFile"
        }

        override fun asBinder(): IBinder = FakeBinder()
    }

    @Test
    fun `throttles within interval but passes phase changes and completion`() {
        val remote = RecordingSyncProgress()
        var now = 1000L
        val progress = SyncProgress(remote, cancelSignal = null, clock = { now }, cancelProbe = { false })

        assertTrue(progress.report(SyncPhase.CHECKING))
        // Same phase within 250ms is throttled.
        now += 50L
        assertFalse(progress.report(SyncPhase.CHECKING))
        // Phase change bypasses throttle.
        assertTrue(
            progress.report(SyncPhase.DOWNLOADING, doneFiles = 0, totalFiles = 2, doneBytes = 0, totalBytes = 100),
        )
        // Intermediate update within 250ms is throttled.
        now += 100L
        assertFalse(
            progress.report(SyncPhase.DOWNLOADING, doneFiles = 1, totalFiles = 2, doneBytes = 50, totalBytes = 100),
        )
        // After 250ms passes.
        now += 200L
        assertTrue(
            progress.report(SyncPhase.DOWNLOADING, doneFiles = 1, totalFiles = 2, doneBytes = 60, totalBytes = 100),
        )
        // Completion bypasses throttle immediately.
        now += 10L
        assertTrue(
            progress.report(
                SyncPhase.DOWNLOADING,
                doneFiles = 2,
                totalFiles = 2,
                doneBytes = 100,
                totalBytes = 100,
                currentFile = "save.dat",
            ),
        )
        assertEquals(4, remote.events.size)
    }

    @Test
    fun `cancel probe and dead host both set isCancelled without throwing`() {
        val remote = RecordingSyncProgress()
        var pipeClosed = false
        val pfd = ParcelFileDescriptor(null)
        val progress = SyncProgress(remote, cancelSignal = pfd, clock = { 0L }, cancelProbe = { pipeClosed })

        assertFalse(progress.isCancelled)
        pipeClosed = true
        assertTrue(progress.isCancelled)

        val remote2 = RecordingSyncProgress().apply { dead = true }
        val progress2 = SyncProgress(remote2, cancelSignal = null, clock = { 0L }, cancelProbe = { false })
        assertFalse(progress2.report(SyncPhase.UPLOADING))
        assertTrue(progress2.isCancelled)
    }
}
