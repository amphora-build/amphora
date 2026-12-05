package build.amphora.plugin.tck

import build.amphora.plugin.CatalogPage
import build.amphora.plugin.InstallProgress
import build.amphora.plugin.InstallState
import build.amphora.plugin.PluginContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HarnessTest {
    private fun page(next: String?) = CatalogPage().apply {
        games = emptyList()
        nextPageToken = next
    }

    @Test
    fun `catalog walk follows tokens and measures every page`() {
        val pages = mapOf(null to page("a"), "a" to page("b"), "b" to page(null))
        val sizes = mapOf(null to 100, "a" to PluginContract.MAX_PAGE_BYTES, "b" to PluginContract.MAX_PAGE_BYTES + 1)
        val fetched = mutableListOf<String?>()
        val walk = CatalogWalk.walk(measure = { p -> sizes.getValue(pages.entries.first { it.value === p }.key) }) {
            fetched += it
            pages.getValue(it)
        }
        assertEquals(listOf(null, "a", "b"), fetched)
        assertEquals(
            listOf(100, PluginContract.MAX_PAGE_BYTES, PluginContract.MAX_PAGE_BYTES + 1),
            walk.map {
                it.parcelBytes
            },
        )
        assertEquals(listOf(true, true, false), walk.map { it.withinCap })
    }

    @Test
    fun `catalog walk refuses endless catalogs`() {
        assertThrows(IllegalStateException::class.java) {
            CatalogWalk.walk(measure = { 0 }) { token -> page(if (token == "x") "y" else "x") }
        }
        var n = 0
        assertThrows(IllegalStateException::class.java) {
            CatalogWalk.walk(maxPages = 5, measure = { 0 }) { page("t${n++}") }
        }
    }

    @Test
    fun `peak progress rate counts a half-open one second window`() {
        assertEquals(0, ProgressRate.peakCount(emptyList()))
        assertEquals(4, ProgressRate.peakCount(listOf(0, 250, 500, 750, 1000, 1250, 1500)))
        assertEquals(5, ProgressRate.peakCount(listOf(2000, 0, 10, 20, 30, 999, 1500)))
        assertEquals(1, ProgressRate.peakCount(listOf(0, 1000, 2000)))
    }

    @Test
    fun `recording callback awaits states in order and ignores other uids`() {
        var uid = PLUGIN_UID
        var now = 0L
        val cb = RecordingInstallCallback(PLUGIN_UID).apply {
            callingUid = { uid }
            clock = { now }
        }
        fun state(status: Int) = InstallState().apply {
            installId = "i"
            this.status = status
        }
        cb.onState(state(InstallState.STATUS_RUNNING))
        now = 300
        cb.onProgress(InstallProgress())
        cb.onState(state(InstallState.STATUS_PAUSED))
        cb.onState(state(InstallState.STATUS_RUNNING))
        uid = PLUGIN_UID + 1
        cb.onState(state(InstallState.STATUS_DONE))
        cb.onProgress(InstallProgress())
        assertEquals(2, cb.foreignCalls)
        assertEquals(InstallState.STATUS_PAUSED, cb.awaitStatus(0, InstallState.STATUS_PAUSED)!!.status)
        assertEquals(InstallState.STATUS_RUNNING, cb.awaitStatus(0, InstallState.STATUS_RUNNING)!!.status)
        assertNull(cb.awaitTerminal(0))
        assertTrue(cb.awaitProgress(1, 0))
        assertFalse(cb.awaitProgress(2, 0))
        assertEquals(listOf(300L), cb.progress.map { it.atMs })
        assertEquals(3, cb.states.size)
    }

    private companion object {
        const val PLUGIN_UID = 10_555
    }
}
