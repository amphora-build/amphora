package build.amphora.sdk.internal.session

import android.content.SharedPreferences
import androidx.compose.ui.geometry.Rect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayLayoutsTest {
    private val store = MapPreferences()
    private val prefs = SessionUxPrefs(store)

    @After
    fun tearDown() {
        OverlayLayouts.cancel()
    }

    @Test
    fun `layouts round-trip and drop malformed entries`() {
        val layout = mapOf("pad.abxy" to SlotTransform(12f, -8.5f, 1.2f), "kbm.left" to SlotTransform(0f, 0f, 0.8f))
        val decoded = OverlayLayouts.decode(OverlayLayouts.encode(layout) + ";broken;pad.x:a:b:c")
        assertEquals(layout, decoded)
        assertTrue(OverlayLayouts.decode(null).isEmpty())
    }

    @Test
    fun `drags keep half of a control inside the editable area`() {
        val area = Rect(0f, 100f, 1000f, 600f)
        val rect = Rect(900f, 500f, 1000f, 600f)
        // Right and down are capped at half the control's size past the edges.
        assertEquals(50f to 50f, clampDrag(rect, 400f, 400f, area))
        // Up is capped at half the control above the editor bar's bottom edge.
        assertEquals(0f to -450f, clampDrag(rect, 0f, -900f, area))
        // A control already outside is never pushed further out but may come back in.
        val outside = Rect(-200f, 300f, -100f, 400f)
        assertEquals(0f to 0f, clampDrag(outside, -10f, 0f, area))
        assertEquals(30f to 0f, clampDrag(outside, 30f, 0f, area))
    }

    @Test
    fun `stored scales are clamped`() {
        assertEquals(OverlayLayouts.MAX_SCALE, OverlayLayouts.decode("pad.a:0:0:9")["pad.a"]!!.scale, 0f)
        assertEquals(OverlayLayouts.MIN_SCALE, OverlayLayouts.decode("pad.a:0:0:0.1")["pad.a"]!!.scale, 0f)
    }

    @Test
    fun `cancel restores the layout the editor opened on, save persists`() {
        OverlayLayouts.attach(prefs)
        OverlayLayouts.begin(LayoutTarget.Gamepad)
        OverlayLayouts.move("pad.lt", 10f, 4f)
        OverlayLayouts.cancel()
        assertTrue(OverlayLayouts.layout(LayoutTarget.Gamepad).value.isEmpty())

        OverlayLayouts.begin(LayoutTarget.Gamepad)
        OverlayLayouts.move("pad.lt", 10f, 4f)
        OverlayLayouts.save()
        assertEquals(SlotTransform(10f, 4f, 1f), OverlayLayouts.layout(LayoutTarget.Gamepad).value["pad.lt"])
        assertEquals("pad.lt:10.0:4.0:1.0", prefs.layout("layout_gamepad"))
        assertNull(OverlayLayouts.editing.value)

        OverlayLayouts.begin(LayoutTarget.Gamepad)
        OverlayLayouts.reset()
        OverlayLayouts.save()
        assertNull(prefs.layout("layout_gamepad"))
    }

    @Test
    fun `a control moved back to its spot leaves no entry`() {
        OverlayLayouts.attach(prefs)
        OverlayLayouts.begin(LayoutTarget.Kbm)
        OverlayLayouts.move("kbm.left", 5f, 0f)
        OverlayLayouts.move("kbm.left", -5f, 0f)
        assertTrue(OverlayLayouts.layout(LayoutTarget.Kbm).value.isEmpty())
    }

    @Test
    fun `drawn bounds scale about the pivot and then shift`() {
        val corner = SlotBounds(Rect(0f, 100f, 200f, 200f), pivotX = 0f, pivotY = 1f)
        assertEquals(Rect(20f, 160f, 120f, 210f), corner.drawn(SlotTransform(10f, 5f, 0.5f), density = 2f))
        val centered = SlotBounds(Rect(0f, 0f, 100f, 100f))
        assertEquals(Rect(-25f, -25f, 125f, 125f), centered.drawn(SlotTransform(scale = 1.5f), density = 1f))
    }

    @Test
    fun `hidden flag encodes backwards-compatibly and toggles cleanly`() {
        val mixed = mapOf(
            "pad.l3" to SlotTransform(0f, 0f, 1f, hidden = true),
            "pad.abxy" to SlotTransform(12f, -4f, 1.1f, hidden = false),
            "kbm.wasd" to SlotTransform(-8f, 16f, 0.9f, hidden = true),
        )
        val encoded = OverlayLayouts.encode(mixed)
        assertTrue(encoded.contains("pad.abxy:12.0:-4.0:1.1"))
        assertTrue(encoded.contains("pad.l3:0.0:0.0:1.0:1"))
        assertEquals(mixed, OverlayLayouts.decode(encoded))
        assertTrue(OverlayLayouts.decode("pad.x:0:0:1:bad").isEmpty())

        OverlayLayouts.attach(prefs)
        OverlayLayouts.begin(LayoutTarget.Gamepad)
        OverlayLayouts.toggleHidden("pad.l3")
        assertTrue(OverlayLayouts.layout(LayoutTarget.Gamepad).value["pad.l3"]?.hidden == true)
        OverlayLayouts.toggleHidden("pad.l3")
        assertTrue(OverlayLayouts.layout(LayoutTarget.Gamepad).value.isEmpty())
        OverlayLayouts.cancel()
    }

    @Test
    fun `per-game layouts isolate edits, inherit global fallback, and preserve explicit reset`() {
        // Global layout customized first.
        OverlayLayouts.attach(prefs)
        OverlayLayouts.begin(LayoutTarget.Kbm)
        OverlayLayouts.move("kbm.wasd", 20f, -10f)
        OverlayLayouts.save()

        // Game A inherits global layout until saved independently.
        OverlayLayouts.setGame("game-a")
        assertEquals(SlotTransform(20f, -10f, 1f), OverlayLayouts.layout(LayoutTarget.Kbm).value["kbm.wasd"])

        // Game A hides camera & moves quick dock without touching global or Game B.
        OverlayLayouts.begin(LayoutTarget.Kbm)
        OverlayLayouts.toggleHidden("kbm.camera")
        OverlayLayouts.save()
        assertTrue(OverlayLayouts.layout(LayoutTarget.Kbm).value["kbm.camera"]?.hidden == true)

        OverlayLayouts.setGame("game-b")
        assertEquals(SlotTransform(20f, -10f, 1f), OverlayLayouts.layout(LayoutTarget.Kbm).value["kbm.wasd"])
        assertNull(OverlayLayouts.layout(LayoutTarget.Kbm).value["kbm.camera"])

        // Resetting Game B explicitly stores an empty override so it does NOT resurrect the global layout.
        OverlayLayouts.begin(LayoutTarget.Kbm)
        OverlayLayouts.reset()
        OverlayLayouts.save()
        assertTrue(OverlayLayouts.layout(LayoutTarget.Kbm).value.isEmpty())

        OverlayLayouts.setGame("game-a")
        assertTrue(OverlayLayouts.layout(LayoutTarget.Kbm).value["kbm.camera"]?.hidden == true)
        OverlayLayouts.setGame("game-b")
        assertTrue(OverlayLayouts.layout(LayoutTarget.Kbm).value.isEmpty())
    }

    private class MapPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val updates = linkedMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String, value: String?) = apply { updates[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { updates[key] = values }
            override fun putInt(key: String, value: Int) = apply { updates[key] = value }
            override fun putLong(key: String, value: Long) = apply { updates[key] = value }
            override fun putFloat(key: String, value: Float) = apply { updates[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { updates[key] = value }
            override fun remove(key: String) = apply { updates[key] = null }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                for ((k, v) in updates) {
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }
    }
}
