package build.amphora.sdk.internal.session

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionUxPrefsTest {
    private val store = MapPreferences()
    private val prefs = SessionUxPrefs(store)

    @Test
    fun `an empty file reads as the defaults`() {
        assertEquals(1f, prefs.hudXFraction, 0f)
        assertEquals(0f, prefs.hudYFraction, 0f)
        assertEquals(HudOpacity.Balanced, prefs.hudOpacity)
        assertFalse(prefs.hudLocked)
        assertEquals(0.5f, prefs.menuHandleFraction, 0f)
        assertTrue(prefs.menuHandleVisible)
        assertEquals(0, prefs.menuHintCount)
        assertFalse(prefs.trackpadGuideShown)
    }

    @Test
    fun `writes land under the persisted key names`() {
        prefs.hudXFraction = 0.25f
        prefs.hudYFraction = 0.75f
        prefs.hudOpacity = HudOpacity.Ghost
        prefs.hudLocked = true
        prefs.menuHandleFraction = 0.1f
        prefs.menuHandleVisible = false
        prefs.menuHintCount = 2
        prefs.trackpadGuideShown = true

        assertEquals(
            mapOf(
                "hud_x_fraction" to 0.25f,
                "hud_y_fraction" to 0.75f,
                "hud_opacity" to "ghost",
                "hud_locked" to true,
                "menu_handle_x_fraction" to 0.1f,
                "menu_handle_visible" to false,
                "menu_hint_count" to 2,
                "trackpad_guide_shown" to true,
            ),
            store.all,
        )
    }

    @Test
    fun `stored values read back`() {
        store.values += mapOf(
            "hud_opacity" to "solid",
            "hud_locked" to true,
            "menu_handle_x_fraction" to 0.9f,
            "menu_handle_visible" to false,
            "menu_hint_count" to 3,
            "trackpad_guide_shown" to true,
        )

        assertEquals(HudOpacity.Solid, prefs.hudOpacity)
        assertTrue(prefs.hudLocked)
        assertEquals(0.9f, prefs.menuHandleFraction, 0f)
        assertFalse(prefs.menuHandleVisible)
        assertEquals(3, prefs.menuHintCount)
        assertTrue(prefs.trackpadGuideShown)
    }

    @Test
    fun `out-of-range fractions clamp into the screen`() {
        store.values += mapOf(
            "hud_x_fraction" to 1.5f,
            "hud_y_fraction" to -0.5f,
            "menu_handle_x_fraction" to 7f,
        )

        assertEquals(1f, prefs.hudXFraction, 0f)
        assertEquals(0f, prefs.hudYFraction, 0f)
        assertEquals(1f, prefs.menuHandleFraction, 0f)
    }

    @Test
    fun `an unknown opacity key reads as balanced`() {
        store.values["hud_opacity"] = "nonsense"
        assertEquals(HudOpacity.Balanced, prefs.hudOpacity)
    }

    /** Map-backed SharedPreferences: JVM unit tests have no Android runtime. Supports what SessionUxPrefs uses. */
    private class MapPreferences : SharedPreferences {
        val values = HashMap<String, Any>()

        override fun getAll(): Map<String, *> = HashMap(values)

        override fun getString(key: String, defValue: String?): String? = values[key] as String? ?: defValue

        override fun getInt(key: String, defValue: Int): Int = values[key] as Int? ?: defValue

        override fun getFloat(key: String, defValue: Float): Float = values[key] as Float? ?: defValue

        override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as Boolean? ?: defValue

        override fun contains(key: String): Boolean = key in values

        override fun edit(): SharedPreferences.Editor = Editor()

        override fun getLong(key: String, defValue: Long): Long = throw UnsupportedOperationException()

        override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
            throw UnsupportedOperationException()

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) = throw UnsupportedOperationException()

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) = throw UnsupportedOperationException()

        private inner class Editor : SharedPreferences.Editor {
            private val staged = HashMap<String, Any>()

            override fun putString(key: String, value: String?) = put(key, value)

            override fun putInt(key: String, value: Int) = put(key, value)

            override fun putFloat(key: String, value: Float) = put(key, value)

            override fun putBoolean(key: String, value: Boolean) = put(key, value)

            override fun apply() {
                values += staged
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun putLong(key: String, value: Long) = throw UnsupportedOperationException()

            override fun putStringSet(key: String, values: Set<String>?) = throw UnsupportedOperationException()

            override fun remove(key: String) = throw UnsupportedOperationException()

            override fun clear() = throw UnsupportedOperationException()

            private fun put(key: String, value: Any?) = apply { staged[key] = checkNotNull(value) }
        }
    }
}
