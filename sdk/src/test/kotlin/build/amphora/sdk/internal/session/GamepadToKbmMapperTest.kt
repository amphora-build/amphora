package build.amphora.sdk.internal.session

import build.amphora.sdk.internal.window.PointerProtocol
import build.amphora.sdk.internal.window.TrackpadCursorState
import build.amphora.sdk.internal.window.WinVKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GamepadToKbmMapperTest {
    private class FakeSink : GamepadKbmSink {
        val log = ArrayList<String>()
        var lastRadial: RadialMenuUiState? = null
        var lastCursor: TrackpadCursorState? = null

        override fun keyDown(vkey: Int, source: String) {
            log += "kDown($vkey,$source)"
        }

        override fun keyUp(vkey: Int, source: String) {
            log += "kUp($vkey,$source)"
        }

        override fun comboDown(vkeys: List<Int>, source: String) {
            log += "cDown($vkeys,$source)"
        }

        override fun comboUp(vkeys: List<Int>, source: String) {
            log += "cUp($vkeys,$source)"
        }

        override fun tapCombo(vkeys: List<Int>) {
            log += "tap($vkeys)"
        }

        override fun cycleModifier(vkey: Int) {
            log += "mod($vkey)"
        }

        override fun pointerMoveAbs(x: Int, y: Int) {
            log += "abs($x,$y)"
        }

        override fun pointerMoveRel(dx: Int, dy: Int) {
            log += "rel($dx,$dy)"
        }

        override fun pointerButtonDown(button: Int) {
            log += "bDown($button)"
        }

        override fun pointerButtonUp(button: Int) {
            log += "bUp($button)"
        }

        override fun pointerTap(button: Int) {
            log += "bTap($button)"
        }

        override fun pointerWheel(vdelta: Int) {
            log += "wheel($vdelta)"
        }

        override fun onCursorChanged(state: TrackpadCursorState) {
            lastCursor = state
        }

        override fun onRadialChanged(state: RadialMenuUiState?) {
            lastRadial = state
        }

        override fun releaseAllGamepadInputs() {
            log += "releaseAll"
        }
    }

    @Test
    fun `EnhancedPrecisionCurve stays monotonic with fine micro-aim below 0_4 and fast sweep above 0_75`() {
        assertEquals(0f, GamepadToKbmEngine.enhancedPrecisionCurve(0f), 1e-4f)
        assertEquals(0.074f, GamepadToKbmEngine.enhancedPrecisionCurve(0.20f), 1e-3f)
        assertEquals(0.148f, GamepadToKbmEngine.enhancedPrecisionCurve(0.40f), 1e-3f)
        assertEquals(0.498f, GamepadToKbmEngine.enhancedPrecisionCurve(0.75f), 1e-3f)
        assertEquals(1.0f, GamepadToKbmEngine.enhancedPrecisionCurve(1.0f), 1e-3f)
    }

    @Test
    fun `radial menu math enforces L2 cancel deadzone and angular hysteresis`() {
        // Center deadzone cancels
        assertEquals(-1, RadialMenuMath.selectSector(0.1f, -0.1f, 8))
        // 12 o'clock -> sector 0
        assertEquals(0, RadialMenuMath.selectSector(0f, -0.8f, 8))
        // 3 o'clock -> sector 2 (for 8 sectors: 0=N, 1=NE, 2=E)
        assertEquals(2, RadialMenuMath.selectSector(0.8f, 0f, 8))
        // Boundary between 0 (0 deg) and 1 (45 deg) is 22.5 deg: at 24 deg with previous=0,
        // ±3.5 deg hysteresis keeps it glued to sector 0.
        val rad24 = Math.toRadians(24.0 - 90.0)
        assertEquals(
            0,
            RadialMenuMath.selectSector(
                Math.cos(rad24).toFloat(),
                Math.sin(rad24).toFloat(),
                8,
                previousIndex = 0,
            ),
        )
        // Past 26 deg (22.5 + 3.5), flips cleanly to sector 1.
        val rad27 = Math.toRadians(27.0 - 90.0)
        assertEquals(
            1,
            RadialMenuMath.selectSector(
                Math.cos(rad27).toFloat(),
                Math.sin(rad27).toFloat(),
                8,
                previousIndex = 0,
            ),
        )
    }

    @Test
    fun `LB hold opens radial menu, releases WASD, and commits hovered DSP slot on release`() {
        val sink = FakeSink()
        val engine = GamepadToKbmEngine(1280, 720, sink, preset = KbmPresets.DysonSphereProgram)

        // Push left stick up (XInput +32767 = UP) -> presses W
        engine.onStateChanged(GamepadState(ly = 32767))
        assertTrue(sink.log.contains("kDown(${WinVKey.VK_W},pad:wasd)"))

        // Hold LB while stick is up -> releases W, opens radial pointing at slot 0 (Bag = E)
        engine.onStateChanged(GamepadState(buttons = SessionGamepad.BTN_LB, ly = 32767))
        assertTrue(engine.isRadialOpen)
        assertTrue(sink.log.contains("kUp(${WinVKey.VK_W},pad:wasd)"))
        assertNotNull(sink.lastRadial)
        assertEquals(0, sink.lastRadial!!.selectedIndex)

        // Release LB -> commits slot 0 (VK_E) and closes radial
        engine.onStateChanged(GamepadState(buttons = 0, ly = 0))
        assertFalse(engine.isRadialOpen)
        assertNull(sink.lastRadial)
        assertTrue(sink.log.contains("tap([${WinVKey.VK_E}])"))
    }

    @Test
    fun `right stick accumulates sub-pixel deltas and switches to REL_MOVE when RB camera orbit is held`() {
        val sink = FakeSink()
        val engine = GamepadToKbmEngine(1280, 720, sink, preset = KbmPresets.DysonSphereProgram)

        // Tiny right-stick push (20%): single 4ms tick produces <1px, multiple ticks accumulate smoothly
        engine.onStateChanged(GamepadState(rx = 6554))
        repeat(6) { engine.tick(0.008f) }
        assertTrue("Sub-pixel accumulation must produce abs moves", sink.log.any { it.startsWith("abs(") })

        // Hold RB -> presses MMB and switches right-stick motion to REL_MOVE
        sink.log.clear()
        engine.onStateChanged(GamepadState(buttons = SessionGamepad.BTN_RB, rx = 26000))
        engine.tick(0.016f)
        assertTrue(sink.log.contains("bDown(${PointerProtocol.BUTTON_TERTIARY})"))
        assertTrue(sink.log.any { it.startsWith("rel(") })
        assertFalse(sink.log.any { it.startsWith("abs(") })

        // Release RB -> releases MMB
        engine.onStateChanged(GamepadState(buttons = 0, rx = 0))
        assertTrue(sink.log.contains("bUp(${PointerProtocol.BUTTON_TERTIARY})"))
    }

    @Test
    fun `preset swap while holding face button still releases original pressed vkeys`() {
        val sink = FakeSink()
        val engine = GamepadToKbmEngine(1280, 720, sink, preset = KbmPresets.DysonSphereProgram)

        // Hold A -> DSP padA is Space (holdable = true)
        engine.onStateChanged(GamepadState(buttons = SessionGamepad.BTN_A))
        assertTrue(sink.log.contains("cDown([${WinVKey.VK_SPACE}],pad:btn:${SessionGamepad.BTN_A})"))

        // Switch preset to Factorio (padA is Q, holdable = false) mid-hold
        engine.setPreset(KbmPresets.Factorio)

        // Release A -> must release VK_SPACE (not drop or leak!)
        engine.onStateChanged(GamepadState(buttons = 0))
        assertTrue(sink.log.contains("cUp([${WinVKey.VK_SPACE}],pad:btn:${SessionGamepad.BTN_A})"))
    }

    @Test
    fun `KbmBindings encodes decodes chords and applies overrides to preset`() {
        val overrides = mapOf(
            KbmBindingSlot.Quick0.id to "F5",
            KbmBindingSlot.Radial0.id to "Ctrl+S",
            KbmBindingSlot.PadX.id to "Alt+F4",
            "bogus.slot" to "A",
            KbmBindingSlot.Quick1.id to "NotAKey",
        )
        val encoded = KbmBindings.encode(overrides)
        val decoded = KbmBindings.decode(encoded)
        assertEquals(
            mapOf(
                KbmBindingSlot.Quick0.id to "F5",
                KbmBindingSlot.Radial0.id to "Ctrl+S",
                KbmBindingSlot.PadX.id to "Alt+F4",
            ),
            decoded,
        )

        val effective = KbmBindings.apply(KbmPresets.RtsBuilder, decoded)
        assertEquals(listOf(WinVKey.VK_F5), effective.rightQuickKeys[0].vkeys)
        assertEquals("F5", effective.rightQuickKeys[0].keyHint)
        assertEquals(listOf(WinVKey.VK_LCONTROL, WinVKey.VK_S), effective.radialSlots[0].vkeys)
        assertEquals("Ctrl+S", effective.radialSlots[0].keyHint)
        assertEquals(listOf(WinVKey.VK_LMENU, WinVKey.VK_F4), effective.padX.vkeys)
        // Untouched slots stay on the base preset.
        assertEquals(KbmPresets.RtsBuilder.rightQuickKeys[1], effective.rightQuickKeys[1])
        assertEquals(KbmPresets.RtsBuilder.leftPrimary, effective.leftPrimary)
    }

    @Test
    fun `ControlProfileCodec round-trips preset, bindings, and layouts and rejects garbage`() {
        val profile = ControlProfile(
            presetId = KbmPresets.RTS_ID,
            kbmOverrides = mapOf(
                KbmBindingSlot.Quick0.id to "Ctrl+A",
                KbmBindingSlot.Radial2.id to "F5",
            ),
            kbmLayout = mapOf(
                "kbm.wasd" to SlotTransform(0f, 0f, 1f, hidden = true),
                "kbm.quick" to SlotTransform(-24f, 40f, 1.15f, hidden = false),
            ),
            gamepadLayout = mapOf(
                "pad.r3" to SlotTransform(0f, 0f, 1f, hidden = true),
            ),
        )
        val encoded = ControlProfileCodec.encode(profile)
        assertTrue(encoded.startsWith(ControlProfileCodec.HEADER))
        assertEquals(profile, ControlProfileCodec.decode(encoded))

        // Extracts profile embedded inside a multi-line community share message.
        val pasted = "Red Alert 2 touch setup:\n  $encoded  \nEnjoy!"
        assertEquals(profile, ControlProfileCodec.decode(pasted))

        // Rejects unrelated clipboard text or unknown preset IDs.
        assertEquals(null, ControlProfileCodec.decode(null))
        assertEquals(null, ControlProfileCodec.decode("hello world"))
        assertEquals(null, ControlProfileCodec.decode("${ControlProfileCodec.HEADER}|preset=nonexistent"))
    }

    @Test
    fun `SessionUi peek-hide suppresses virtual overlays without changing overlayMode`() {
        val base = SessionUi(
            title = "Test",
            stage = Stage.Running,
            startedAt = 1L,
            desktop = build.amphora.sdk.settings.Resolution(1280, 720),
            scale = build.amphora.sdk.internal.window.ScaleMode.Fit,
            dpi = 96,
            runtime = "test",
            logFile = java.io.File("session.log"),
            overlayMode = VirtualOverlayMode.Kbm,
        )
        assertTrue(base.kbmOverlayVisible)
        val peekedKbm = base.copy(overlayPeekHidden = true)
        assertEquals(VirtualOverlayMode.Kbm, peekedKbm.overlayMode)
        assertEquals(false, peekedKbm.kbmOverlayVisible)

        val pad = base.copy(overlayMode = VirtualOverlayMode.Gamepad)
        assertTrue(pad.virtualGamepadVisible)
        assertEquals(false, pad.copy(overlayPeekHidden = true).virtualGamepadVisible)
    }
}
