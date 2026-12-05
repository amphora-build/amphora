package build.amphora.plugin

import android.os.ParcelFileDescriptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FileBrokerTest {
    private val remote = FakeFileBroker()
    private val broker = FileBroker(remote)

    @Test
    fun `calls delegate to the remote broker`() {
        val mode = ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
        assertSame(remote.pfd, broker.open("Data/a.pak", mode))
        assertTrue(broker.rename("a.part", "Data/a.pak"))
        assertTrue(broker.delete("tmp"))
        assertTrue(broker.delete("tmp", recursive = true))
        assertNull(broker.stat("missing"))
        remote.stat = fileStat("game.exe")
        assertEquals("game.exe", broker.stat("game.exe")?.relPath)
        assertEquals(42L, broker.allocatableBytes())
        assertEquals(
            listOf(
                "open(Data/a.pak,$mode)",
                "rename(a.part,Data/a.pak)",
                "delete(tmp,false)",
                "delete(tmp,true)",
                "stat(missing)",
                "stat(game.exe)",
                "allocatableBytes()",
            ),
            remote.calls,
        )
    }

    @Test
    fun `list passes paging through and listAll follows tokens`() {
        remote.pages += fileListPage("a", next = "t1")
        assertEquals("t1", broker.list("Data", pageToken = null, pageSize = 7).nextPageToken)
        assertEquals("list(Data,null,7)", remote.calls.single())

        remote.calls.clear()
        remote.pages += fileListPage("a", "b", next = "t1")
        remote.pages += fileListPage("c", next = null)
        assertEquals(listOf("a", "b", "c"), broker.listAll("Data").map { it.relPath })
        val size = PluginContract.DEFAULT_PAGE_SIZE
        assertEquals(listOf("list(Data,null,$size)", "list(Data,t1,$size)"), remote.calls)
    }
}
