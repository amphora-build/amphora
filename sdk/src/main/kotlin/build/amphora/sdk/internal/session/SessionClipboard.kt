package build.amphora.sdk.internal.session

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.MainThread
import build.amphora.sdk.internal.AmphoraLog
import build.amphora.sdk.internal.driver.WineDriver

/**
 * Bidirectional plain-text clipboard bridge between Android's [ClipboardManager] and Wine's
 * `wineandroid.drv` clipboard window. Runs on the `:wine` process main thread.
 *
 * Android 10+ restricts reading the primary clip to focused foreground activities, so
 * [SessionActivity.onWindowFocusChanged] calls [syncFromAndroid] whenever the session regains
 * window focus in addition to the live [ClipboardManager.OnPrimaryClipChangedListener].
 */
internal class SessionClipboard(context: Context, private val log: (String) -> Unit) {
    private val manager: ClipboardManager? = context.getSystemService(ClipboardManager::class.java)
    private var started = false
    private var lastSyncedText: String? = null

    private val listener = ClipboardManager.OnPrimaryClipChangedListener { syncFromAndroid() }

    @MainThread
    fun start() {
        if (started) return
        if (!WineDriver.supportsClipboard()) {
            log("clipboard bridge: unsupported by runtime")
            return
        }
        val mgr = manager ?: return
        started = true
        runCatching { mgr.addPrimaryClipChangedListener(listener) }
            .onFailure { AmphoraLog.w("clipboard listener registration failed", it) }
        syncFromAndroid()
        log("clipboard bridge: active")
    }

    @MainThread
    fun stop() {
        if (!started) return
        started = false
        runCatching { manager?.removePrimaryClipChangedListener(listener) }
    }

    /** Pulls current plain text from Android's clipboard and forwards it to Wine if changed. */
    @MainThread
    fun syncFromAndroid() {
        if (!started) return
        val mgr = manager ?: return
        val text =
            try {
                if (!mgr.hasPrimaryClip()) return
                val desc = mgr.primaryClipDescription ?: return
                val isText =
                    desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
                        desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)
                if (!isText) return
                val item = mgr.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0) ?: return
                item.text?.toString()
                    ?.take(MAX_CHARS)
                    ?: return
            } catch (_: SecurityException) {
                // Backgrounded or unfocused on Android 10+: next window focus retries.
                return
            } catch (e: RuntimeException) {
                AmphoraLog.w("clipboard read failed", e)
                return
            }
        if (text == lastSyncedText) return
        lastSyncedText = text
        WineDriver.clipboardChanged(text)
    }

    /** Applies plain text copied inside Wine to Android's system clipboard without echoing back. */
    @MainThread
    fun onWineClipboardChanged(text: String) {
        if (!started) return
        val clamped = if (text.length > MAX_CHARS) text.substring(0, MAX_CHARS) else text
        if (clamped == lastSyncedText) return
        lastSyncedText = clamped
        val mgr = manager ?: return
        try {
            mgr.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, clamped))
        } catch (e: RuntimeException) {
            AmphoraLog.w("clipboard write failed", e)
        }
    }

    private companion object {
        const val CLIP_LABEL = "Amphora"
        const val MAX_CHARS = 512 * 1024
    }
}
