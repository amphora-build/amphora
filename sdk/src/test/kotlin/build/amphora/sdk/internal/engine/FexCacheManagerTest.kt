package build.amphora.sdk.internal.engine

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FexCacheManagerTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `version change invalidates only translated code`() {
        val game = tmp.newFolder("game")
        val shaders = File(game, "cloud.foz").apply { writeText("shader") }
        FexCacheManager.prepare(game, "1:abc")
        val jit = File(game, "fex-emu/compiled").apply { writeText("jit") }
        FexCacheManager.prepare(game, "1:abc")
        assertTrue(jit.exists())
        FexCacheManager.prepare(game, "1:def")
        assertFalse(jit.exists())
        assertEquals("shader", shaders.readText())
        assertEquals("1:def", File(game, "fex-emu/.amphora-fex-version").readText())
    }

    @Test
    fun `evicts oldest inactive caches down to low water not just quota`() {
        val games = (1..4).map { index ->
            tmp.newFolder("game$index").also {
                FexCacheManager.prepare(it, "v", quota = 10000, now = index * 10000L)
                File(it, "fex-emu/jit").writeBytes(ByteArray(30))
            }
        }
        FexCacheManager.prepare(games[0], "v", quota = 100, now = 100L)
        assertEquals(listOf(true, false, false, true), games.map { File(it, "fex-emu/jit").isFile })
    }
}
