package build.amphora.plugins

import build.amphora.plugin.GameVariant
import build.amphora.plugin.InstallState
import build.amphora.plugin.SourceGame
import build.amphora.plugin.host.ActiveInstall
import build.amphora.plugin.host.ManagedGameRecord
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginFormatTest {
    private val hex = "a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc"

    @Test
    fun `fingerprints print as uppercase colon pairs wrapped every eight bytes`() {
        val lines = certFingerprintLines(hex)
        assertEquals(4, lines.size)
        assertEquals("A4:0D:A8:0A:59:D1:70:CA", lines.first())
        assertEquals("0E:CD:74:5B:A7:1B:F5:DC", lines.last())
        assertEquals(lines.joinToString(":"), certFingerprint(hex))
        assertEquals(certFingerprint(hex), certFingerprint(certFingerprint(hex)))
    }

    @Test
    fun `non-hex digests are shown unchanged`() {
        assertEquals(listOf("not-a-digest"), certFingerprintLines("not-a-digest"))
        assertEquals(listOf("abc"), certFingerprintLines("abc"))
        assertEquals(listOf(""), certFingerprintLines(""))
    }

    @Test
    fun `variant action compares the installed variant and build token`() {
        val variant = variant("windows-x64", "build:2")
        assertEquals(VariantAction.Install, variantAction(null, variant))
        assertEquals(VariantAction.Verify, variantAction(managed("windows-x64", "build:2"), variant))
        assertEquals(VariantAction.Update, variantAction(managed("windows-x64", "build:1"), variant))
        assertEquals(VariantAction.Update, variantAction(managed("beta", "build:2"), variant))
    }

    @Test
    fun `preferred variant is the installed one, then the default, then the first`() {
        val game = SourceGame().apply {
            sourceGameId = "g"
            variants = listOf(variant("a", "1"), variant("b", "1", isDefault = true), variant("c", "1"))
        }
        assertEquals("c", preferredVariant(game, managed("c", "1"))?.id)
        assertEquals("b", preferredVariant(game, null)?.id)
        assertEquals("b", preferredVariant(game, managed("gone", "1"))?.id)
        game.variants = listOf(variant("a", "1"), variant("c", "1"))
        assertEquals("a", preferredVariant(game, null)?.id)
        game.variants = emptyList()
        assertNull(preferredVariant(game, null))
    }

    @Test
    fun `install controls follow the status`() {
        val running = install(InstallState.STATUS_RUNNING, done = 25, total = 100)
        assertEquals(0.25f, running.fraction!!, 0.0001f)
        assertTrue(running.canPause)
        assertFalse(running.canResume)
        val paused = install(InstallState.STATUS_PAUSED)
        assertFalse(paused.canPause)
        assertTrue(paused.canResume)
        assertNull(paused.fraction)
        val done = install(InstallState.STATUS_DONE)
        assertFalse(done.canPause)
        assertFalse(done.canResume)
    }

    private fun variant(id: String, token: String, isDefault: Boolean = false) = GameVariant().apply {
        this.id = id
        label = id
        buildToken = token
        this.isDefault = isDefault
    }

    private fun managed(variantId: String, token: String) =
        ManagedGameRecord("p", "g", variantId, token, "install", "/games/p/g")

    private fun install(status: Int, done: Long = 0, total: Long = 0) =
        ActiveInstall("i", "p", "g", "v", File("/games/p/g"), status = status, bytesDone = done, bytesTotal = total)
}
