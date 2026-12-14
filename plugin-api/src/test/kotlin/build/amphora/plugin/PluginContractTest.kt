package build.amphora.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginContractTest {
    @Test
    fun `discovery strings match the manifest convention`() {
        assertEquals("build.amphora.action.GAME_SOURCE_PLUGIN", PluginContract.ACTION_GAME_SOURCE_PLUGIN)
        assertEquals("build.amphora.plugin.api_version", PluginContract.META_API_VERSION)
        assertEquals("build.amphora.plugin.plugin_id", PluginContract.META_PLUGIN_ID)
        assertEquals("build.amphora.plugin.display_name", PluginContract.META_DISPLAY_NAME)
        assertEquals("build.amphora.plugin.homepage", PluginContract.META_HOMEPAGE)
    }

    @Test
    fun `limits protect the binder buffer`() {
        assertEquals(1, PluginContract.API_VERSION)
        assertEquals(65_536, PluginContract.MAX_PAGE_BYTES)
        assertEquals(100, PluginContract.MAX_PAGE_SIZE)
        assertTrue(PluginContract.DEFAULT_PAGE_SIZE in 1..PluginContract.MAX_PAGE_SIZE)
        assertEquals(250L, PluginContract.PROGRESS_MIN_INTERVAL_MS)
    }

    @Test
    fun `capabilities are distinct bits`() {
        assertEquals(1, Capability.CATALOG)
        assertEquals(2, Capability.INSTALL)
        assertEquals(0, Capability.CATALOG and Capability.INSTALL)
        assertEquals(3, Capability.CATALOG or Capability.INSTALL)
    }

    @Test
    fun `artwork kinds and install actions are stable`() {
        assertEquals(listOf("cover", "icon", "hero"), listOf(ArtworkKind.COVER, ArtworkKind.ICON, ArtworkKind.HERO))
        assertEquals(
            listOf(1, 2, 3, 4),
            listOf(InstallAction.PAUSE, InstallAction.RESUME, InstallAction.CANCEL, InstallAction.FORGET),
        )
    }

    @Test
    fun `aidl constants and defaults match the spec`() {
        assertEquals(listOf(0, 1), listOf(PluginInfo.STATE_READY, PluginInfo.STATE_NEEDS_SETUP))
        assertEquals(7, InstallState.STATUS_DONE)
        assertEquals(8, InstallState.STATUS_FAILED)
        assertEquals(9, InstallState.STATUS_CANCELLED)
        assertEquals(7, PluginError.CODE_CORRUPT)
        assertEquals(-1, InstallProgress().etaSeconds)
        assertEquals(1, HostInfo().hostApiVersion)
        assertEquals(1, HostInfo().hostMinApiVersion)
        assertEquals(
            listOf(0, 1, 2, 3),
            listOf(CompatTier.UNKNOWN, CompatTier.UNSUPPORTED, CompatTier.PLAYABLE, CompatTier.VERIFIED),
        )
        assertEquals(
            listOf(0, 1, 2, 3),
            listOf(
                ControllerSupport.UNKNOWN,
                ControllerSupport.NONE,
                ControllerSupport.PARTIAL,
                ControllerSupport.FULL,
            ),
        )
        val game = SourceGame()
        assertEquals(CompatTier.UNKNOWN, game.compatTier)
        assertEquals(null, game.compatNote)
        assertEquals(ControllerSupport.UNKNOWN, game.controllerSupport)
        assertEquals(false, game.preferDirectTouch)
    }

    @Test
    fun `plugin errors survive the binder encoding`() {
        val sent =
            PluginException(pluginError(PluginError.CODE_NETWORK, "Offline\nretry later", "dbg", retryable = true))
        val wire = sent.toBinderException()
        assertTrue(wire is IllegalStateException)
        val got = PluginException.fromRemote(wire).error
        assertEquals(PluginError.CODE_NETWORK, got.code)
        assertEquals("Offline\nretry later", got.userMessage)
        assertTrue(got.retryable)

        val unsupported = UnsupportedCapabilityException("nope").toBinderException()
        assertTrue(unsupported is UnsupportedOperationException)
        assertEquals(PluginError.CODE_UNSUPPORTED, PluginException.fromRemote(unsupported).error.code)

        val foreign = PluginException.fromRemote(IllegalArgumentException("bad")).error
        assertEquals(PluginError.CODE_UNKNOWN, foreign.code)
        assertEquals("bad", foreign.userMessage)

        val overflow = PluginException.fromRemote(IllegalStateException("[plugin-error:999999999999:1] big")).error
        assertEquals(PluginError.CODE_UNKNOWN, overflow.code)
        assertEquals("big", overflow.userMessage)
        assertTrue(overflow.retryable)
    }
}
