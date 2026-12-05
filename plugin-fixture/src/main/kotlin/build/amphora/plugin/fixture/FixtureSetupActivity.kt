package build.amphora.plugin.fixture

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** Per-device fixture settings: the optional HTTP index and per-host-UID approval. */
internal class FixtureSettings(context: Context) {
    private val prefs = context.getSharedPreferences("fixture", Context.MODE_PRIVATE)

    /** `http(s)://…/` base of `index.tsv`, always ending in `/`; null means built-in games only. */
    var baseUrl: String?
        get() = prefs.getString(KEY_BASE_URL, null)
        set(value) {
            val url = value?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            prefs.edit().putString(KEY_BASE_URL, url?.let { if (it.endsWith('/')) it else "$it/" }).apply()
        }

    /** When true, only hosts approved in [FixtureSetupActivity] are `READY`. Off by default. */
    var requireApproval: Boolean
        get() = prefs.getBoolean(KEY_REQUIRE_APPROVAL, false)
        set(value) = prefs.edit().putBoolean(KEY_REQUIRE_APPROVAL, value).apply()

    fun isReady(uid: Int): Boolean = !requireApproval || uid.toString() in approved()

    fun approve(uid: Int) = prefs.edit().putStringSet(KEY_APPROVED, approved() + uid.toString()).apply()

    private fun approved(): Set<String> = prefs.getStringSet(KEY_APPROVED, null).orEmpty()

    private companion object {
        const val KEY_BASE_URL = "base_url"
        const val KEY_REQUIRE_APPROVAL = "require_approval"
        const val KEY_APPROVED = "approved_uids"
    }
}

/**
 * Started only through the handshake's `setupIntent` (not exported), so [EXTRA_CALLER_UID] is
 * the UID this APK put there. Saving approves that host and stores the HTTP index URL.
 */
class FixtureSetupActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = FixtureSettings(this)
        val callerUid = intent.getIntExtra(EXTRA_CALLER_UID, -1)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val url = EditText(this).apply {
            hint = getString(R.string.setup_url_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(settings.baseUrl.orEmpty())
        }
        val require = CheckBox(this).apply {
            text = getString(R.string.setup_require)
            isChecked = settings.requireApproval
        }
        val save = Button(this).apply {
            text = getString(R.string.setup_save)
            setOnClickListener {
                settings.baseUrl = url.text.toString().ifBlank { null }
                settings.requireApproval = require.isChecked
                if (callerUid >= 0) settings.approve(callerUid)
                setResult(RESULT_OK)
                finish()
            }
        }
        val caller = TextView(this).apply {
            text = getString(R.string.setup_caller, packageManager.getNameForUid(callerUid) ?: callerUid.toString())
        }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad, pad, pad)
                listOf(caller, url, require, save).forEach(::addView)
            },
        )
    }

    companion object {
        const val EXTRA_CALLER_UID = "build.amphora.plugin.fixture.CALLER_UID"
    }
}
