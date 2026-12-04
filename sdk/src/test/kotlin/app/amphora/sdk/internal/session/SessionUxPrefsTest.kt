package app.amphora.sdk.internal.session

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionUxPrefsTest {
    private val backing = InMemorySharedPreferences()
    private val prefs = SessionUxPrefs(backing)

    @Test
    fun `defaults match the original per-key fallbacks`() {
        assertEquals(1f, prefs.hudXFraction, 0f)
        assertEquals(0f, prefs.hudYFraction, 0f)
        assertEquals(0.5f, prefs.menuHandleFraction, 0f)
        assertTrue(prefs.menuHandleVisible)
        assertEquals(HudOpacity.Balanced, prefs.hudOpacity)
        assertFalse(prefs.hudLocked)
        assertFalse(prefs.trackpadGuideShown)
        assertEquals(0, prefs.menuHintCount)
    }

    @Test
    fun `writes use the legacy key names so existing state survives`() {
        prefs.hudXFraction = 0.25f
        prefs.hudYFraction = 0.75f
        prefs.menuHandleFraction = 0.1f
        prefs.menuHandleVisible = false
        prefs.hudOpacity = HudOpacity.Ghost
        prefs.hudLocked = true
        prefs.trackpadGuideShown = true
        prefs.menuHintCount = 2

        assertEquals(0.25f, backing.getFloat("hud_x_fraction", -1f), 0f)
        assertEquals(0.75f, backing.getFloat("hud_y_fraction", -1f), 0f)
        assertEquals(0.1f, backing.getFloat("menu_handle_x_fraction", -1f), 0f)
        assertFalse(backing.getBoolean("menu_handle_visible", true))
        assertEquals("ghost", backing.getString("hud_opacity", null))
        assertTrue(backing.getBoolean("hud_locked", false))
        assertTrue(backing.getBoolean("trackpad_guide_shown", false))
        assertEquals(2, backing.getInt("menu_hint_count", -1))
    }

    @Test
    fun `reads stored values back and clamps fractions into range`() {
        backing.edit()
            .putFloat("hud_x_fraction", 1.5f)
            .putFloat("hud_y_fraction", -0.5f)
            .putFloat("menu_handle_x_fraction", 0.9f)
            .putString("hud_opacity", "solid")
            .putBoolean("menu_handle_visible", false)
            .putBoolean("hud_locked", true)
            .putBoolean("trackpad_guide_shown", true)
            .putInt("menu_hint_count", 3)
            .apply()

        assertEquals(1f, prefs.hudXFraction, 0f)
        assertEquals(0f, prefs.hudYFraction, 0f)
        assertEquals(0.9f, prefs.menuHandleFraction, 0f)
        assertEquals(HudOpacity.Solid, prefs.hudOpacity)
        assertFalse(prefs.menuHandleVisible)
        assertTrue(prefs.hudLocked)
        assertTrue(prefs.trackpadGuideShown)
        assertEquals(3, prefs.menuHintCount)
    }

    @Test
    fun `an unknown opacity key falls back to balanced`() {
        backing.edit().putString("hud_opacity", "nonsense").apply()
        assertEquals(HudOpacity.Balanced, prefs.hudOpacity)
    }

    /** In-memory SharedPreferences: JVM unit tests have no Android runtime. */
    private class InMemorySharedPreferences : SharedPreferences {
        private val map = HashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(map)

        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? MutableSet<String>) ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue

        override fun contains(key: String?): Boolean = map.containsKey(key)

        override fun edit(): SharedPreferences.Editor = Editor()

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        private inner class Editor : SharedPreferences.Editor {
            private val staged = LinkedHashMap<String, Any?>()
            private val removals = HashSet<String?>()
            private var cleared = false

            override fun putString(key: String?, value: String?) = apply { staged[key!!] = value }

            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { staged[key!!] = values }

            override fun putInt(key: String?, value: Int) = apply { staged[key!!] = value }

            override fun putLong(key: String?, value: Long) = apply { staged[key!!] = value }

            override fun putFloat(key: String?, value: Float) = apply { staged[key!!] = value }

            override fun putBoolean(key: String?, value: Boolean) = apply { staged[key!!] = value }

            override fun remove(key: String?) = apply { removals += key }

            override fun clear() = apply { cleared = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (cleared) map.clear()
                removals.forEach(map::remove)
                map.putAll(staged)
            }
        }
    }
}
