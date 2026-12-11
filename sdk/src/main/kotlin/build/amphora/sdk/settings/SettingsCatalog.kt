package build.amphora.sdk.settings

/**
 * Every graphics and compatibility setting (doc 13), in display order. The
 * catalog is the single source of truth: defaults, docs and the launch
 * mapping are all here, split by domain across `Catalog*.kt`.
 */
public object SettingsCatalog {
    public val all: List<SettingSpec> by lazy { build() }

    private val byId: Map<String, SettingSpec> by lazy { all.associateBy { it.id } }

    /** The spec with [id], or null. */
    public operator fun get(id: String): SettingSpec? = byId[id]

    /** The specs in [group], in display order. */
    public fun group(group: SettingGroup): List<SettingSpec> = all.filter { it.group == group }

    // Ids the SDK reads directly.

    /** Setting id: Wine desktop size (`"1280x720"`, `"screen"`, or `"custom"`). */
    public const val RESOLUTION: String = "display.resolution"

    /** Setting id: the `WxH` used when [RESOLUTION] is `"custom"`. */
    public const val RESOLUTION_CUSTOM: String = "display.resolution.custom"

    /** Setting id: how the desktop is fitted to the panel (`fit`, `stretch`, `integer`). */
    public const val SCALE: String = "display.scale"

    /** Setting id: performance HUD (`off`, `mini`, `fps`, `detail`). */
    public const val HUD: String = "display.hud"

    /** Setting id: logical DPI reported to Windows programs. */
    public const val DPI: String = "display.dpi"

    /** Setting id: per-game Steam AppID (`""` = detected, `"none"` = none, digits = that). */
    public const val STEAM_APP_ID: String = "wine.steamAppId"

    /** Setting id: Windows version reported to the program (`win10`, `win7`, `winxp`). */
    public const val WINDOWS_VERSION: String = "wine.windowsVersion"

    /** Setting id: logical CPU topology override (`auto`, `p`, `4`, `6`, `8`). */
    public const val CPU_TOPOLOGY: String = "wine.cpuTopology"

    /** Setting id: suspend Wine game processes while the session is in the background. */
    public const val BACKGROUND_PAUSE: String = "wine.backgroundPause"

    /** Setting id: extra command-line arguments for the program. */
    public const val ARGS: String = "wine.args"

    /** Setting id: extra `NAME=value` environment lines. */
    public const val ENV: String = "wine.env"

    /** Setting id: `WINEDLLOVERRIDES` entries. */
    public const val DLL_OVERRIDES: String = "wine.dllOverrides"

    /** Setting id: `WINE_AAUDIO_BUFFER` size. */
    public const val AUDIO_BUFFER: String = "audio.buffer"

    /** Setting id: touch input mode (`direct`, `trackpad`, or `rts`). */
    public const val TOUCH_MODE: String = "input.touch"

    /** Setting id: keyboard/mouse control preset (`auto`, `rts`, `dsp`, `factorio`, `rimworld`, `rts-classic`). */
    public const val KBM_PRESET: String = "input.kbmPreset"

    /** Setting id: physical controller behavior (`auto`, `native`, or `kbm`). */
    public const val GAMEPAD_MODE: String = "input.gamepadMode"

    /** Setting id: shared Fossilize cache mode (`sync`, `download`, `off`). */
    public const val SHADER_CLOUD: String = "cache.shaderCloud"

    /** Setting id: `WINEDEBUG` channels preset. */
    public const val WINE_LOG: String = "debug.wineLog"

    /** Setting id: custom `WINEDEBUG` string, used when [WINE_LOG] is `"custom"`. */
    public const val WINE_LOG_CUSTOM: String = "debug.wineLog.custom"

    private fun build(): List<SettingSpec> = buildList {
        addDisplaySettings()
        addDirect3dSettings()
        addOpenGlSettings()
        addTranslationSettings()
        addWindowsSettings()
        addAudioInputSettings()
        addStorageSettings()
        addDebugSettings()
    }.also { specs -> check(specs.map { it.id }.toSet().size == specs.size) { "duplicate setting id" } }
}
