package build.amphora.plugin.tck

import android.app.Activity

/**
 * Minimal foreground host Activity so the TCK process is `isTop=true` while binding
 * companion plugin services — matching a real foreground host (e.g. `MainActivity`) on
 * OEM ROMs (ZUI, HyperOS, ColorOS, OriginOS) that block headless background `bindService`.
 */
class TckHostActivity : Activity()
