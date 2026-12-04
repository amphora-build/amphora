package app.amphora.sdk.internal.session

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Session UI state that survives the session: HUD position/lock/opacity, the
 * menu handle's position and visibility, and one-shot UI counters. Lives in the
 * `amphora_session_ux` SharedPreferences; the file and key names are unchanged
 * so existing installs keep their state.
 */
internal class SessionUxPrefs(private val prefs: SharedPreferences) {

    /** Performance HUD horizontal position, 0f (left edge) to 1f (right edge). */
    var hudXFraction: Float
        get() = prefs.getFloat(KEY_HUD_X, 1f).coerceIn(0f, 1f)
        set(value) = prefs.edit { putFloat(KEY_HUD_X, value) }

    /** Performance HUD vertical position, 0f (top edge) to 1f (bottom edge). */
    var hudYFraction: Float
        get() = prefs.getFloat(KEY_HUD_Y, 0f).coerceIn(0f, 1f)
        set(value) = prefs.edit { putFloat(KEY_HUD_Y, value) }

    /** Menu handle position along the top edge; 0.5f is centered. */
    var menuHandleFraction: Float
        get() = prefs.getFloat(KEY_MENU_HANDLE_X, 0.5f).coerceIn(0f, 1f)
        set(value) = prefs.edit { putFloat(KEY_MENU_HANDLE_X, value) }

    /** Whether the top-edge menu pull handle shows during gameplay. */
    var menuHandleVisible: Boolean
        get() = prefs.getBoolean(KEY_MENU_HANDLE_VISIBLE, true)
        set(value) = prefs.edit { putBoolean(KEY_MENU_HANDLE_VISIBLE, value) }

    /** Performance HUD background opacity preset. */
    var hudOpacity: HudOpacity
        get() = HudOpacity.of(prefs.getString(KEY_HUD_OPACITY, null))
        set(value) = prefs.edit { putString(KEY_HUD_OPACITY, value.key) }

    /** Whether the performance HUD is locked against dragging. */
    var hudLocked: Boolean
        get() = prefs.getBoolean(KEY_HUD_LOCKED, false)
        set(value) = prefs.edit { putBoolean(KEY_HUD_LOCKED, value) }

    /** Whether the trackpad-mode guide was already shown once. */
    var trackpadGuideShown: Boolean
        get() = prefs.getBoolean(KEY_TRACKPAD_GUIDE_SHOWN, false)
        set(value) = prefs.edit { putBoolean(KEY_TRACKPAD_GUIDE_SHOWN, value) }

    /** Sessions that showed the menu hint; it stops after a few. */
    var menuHintCount: Int
        get() = prefs.getInt(KEY_MENU_HINT_COUNT, 0)
        set(value) = prefs.edit { putInt(KEY_MENU_HINT_COUNT, value) }

    companion object {
        private const val NAME = "amphora_session_ux"
        private const val KEY_HUD_X = "hud_x_fraction"
        private const val KEY_HUD_Y = "hud_y_fraction"
        private const val KEY_MENU_HANDLE_X = "menu_handle_x_fraction"
        private const val KEY_MENU_HANDLE_VISIBLE = "menu_handle_visible"
        private const val KEY_HUD_OPACITY = "hud_opacity"
        private const val KEY_HUD_LOCKED = "hud_locked"
        private const val KEY_TRACKPAD_GUIDE_SHOWN = "trackpad_guide_shown"
        private const val KEY_MENU_HINT_COUNT = "menu_hint_count"

        fun of(context: Context): SessionUxPrefs =
            SessionUxPrefs(context.getSharedPreferences(NAME, Context.MODE_PRIVATE))
    }
}
