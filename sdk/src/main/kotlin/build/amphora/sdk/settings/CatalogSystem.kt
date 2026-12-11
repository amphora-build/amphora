package build.amphora.sdk.settings

import build.amphora.sdk.R
import build.amphora.sdk.engine.Component
import build.amphora.sdk.settings.SettingType.Toggle.OFF
import build.amphora.sdk.settings.SettingType.Toggle.ON

internal fun MutableList<SettingSpec>.addAudioInputSettings() {
    val g = SettingGroup.AudioInput
    add(
        SettingSpec(
            id = SettingsCatalog.AUDIO_BUFFER,
            group = g,
            level = SettingLevel.Basic,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("auto", "Auto", R.string.amphora_opt_auto),
                    ChoiceOption("low", "Low latency", R.string.amphora_opt_audio_low),
                    ChoiceOption("stable", "Stable", R.string.amphora_opt_audio_stable),
                ),
            ),
            default = "auto",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Audio Buffer",
                titleRes = R.string.amphora_set_audio_title,
                summary = "AAudio output buffer sizing profile.",
                summaryRes = R.string.amphora_set_audio_summary,
                rationale =
                "Low latency (2 bursts) may crackle under heavy load. Auto (4 bursts, growing on XRuns) " +
                    "balances latency and stability. Stable uses the system default buffer.",
                rationaleRes = R.string.amphora_set_audio_rationale,
                verify = "WINE_AAUDIO_BUFFER in Effective Config.",
                verifyRes = R.string.amphora_set_audio_verify,
            ),
            targets = listOf("WINE_AAUDIO_BUFFER"),
            requires = Component.Audio,
            effect = { env("WINE_AAUDIO_BUFFER", it) },
        ),
    )
    add(
        SettingSpec(
            id = SettingsCatalog.TOUCH_MODE,
            group = g,
            level = SettingLevel.Basic,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption(
                        key = "direct",
                        label = "Direct touch",
                        labelRes = R.string.amphora_opt_touch_direct,
                        detail = "Tap/drag directly; 2-finger right-click & scroll, 3-finger keyboard",
                        detailRes = R.string.amphora_opt_touch_direct_detail,
                    ),
                    ChoiceOption(
                        key = "trackpad",
                        label = "Trackpad",
                        labelRes = R.string.amphora_opt_touch_pad,
                        detail =
                        "Relative cursor, tap click, double-tap drag, 2-finger right/scroll, 3-finger keyboard",
                        detailRes = R.string.amphora_opt_touch_pad_detail,
                    ),
                    ChoiceOption(
                        key = "rts",
                        label = "RTS / Builder",
                        labelRes = R.string.amphora_opt_touch_rts,
                        detail =
                        "Direct click/box-select; 2-finger pinch zoom & MMB camera orbit, 3-finger keyboard",
                        detailRes = R.string.amphora_opt_touch_rts_detail,
                    ),
                ),
            ),
            default = "direct",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Touch Input Mode",
                titleRes = R.string.amphora_set_touch_title,
                summary = "How touch gestures map to mouse input.",
                summaryRes = R.string.amphora_set_touch_summary,
                rationale =
                "All modes share 2-finger right-click and 3-finger keyboard while physical mice pass " +
                    "through directly. Direct touch clicks where you tap; Trackpad moves a relative " +
                    "cursor; RTS adds 2-finger pinch zoom and middle-mouse relative camera orbit/pan.",
                rationaleRes = R.string.amphora_set_touch_rationale,
            ),
            targets = listOf("Host input"),
            targetRes = listOf(R.string.amphora_target_host_input),
            effect = { touchMode = it },
        ),
    )
    add(
        SettingSpec(
            id = SettingsCatalog.KBM_PRESET,
            group = g,
            level = SettingLevel.Basic,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("auto", "Auto", R.string.amphora_opt_auto),
                    ChoiceOption("rts", "RTS / Builder", R.string.amphora_opt_kbm_rts),
                    ChoiceOption("dsp", "Dyson Sphere Program", R.string.amphora_opt_kbm_dsp),
                    ChoiceOption("factorio", "Factorio", R.string.amphora_opt_kbm_factorio),
                    ChoiceOption("rimworld", "RimWorld", R.string.amphora_opt_kbm_rimworld),
                    ChoiceOption("rts-classic", "Classic RTS", R.string.amphora_opt_kbm_rts_classic),
                ),
            ),
            default = "auto",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Keyboard & Mouse Preset",
                titleRes = R.string.amphora_set_kbm_preset_title,
                summary = "Genre-tailored touch KBM overlay, radial menu, and controller-to-KBM layout.",
                summaryRes = R.string.amphora_set_kbm_preset_summary,
                rationale =
                "Gives mouse-and-keyboard PC games (factory builders, RTS, colony sims) an instant " +
                    "left WASD + 3-state Shift/Ctrl dock, right camera orbit pad, and 8-sector radial " +
                    "menu without hand-building custom control layouts.",
                rationaleRes = R.string.amphora_set_kbm_preset_rationale,
            ),
            targets = listOf("Host input"),
            targetRes = listOf(R.string.amphora_target_host_input),
            effect = { kbmPreset = it },
        ),
    )
    add(
        SettingSpec(
            id = SettingsCatalog.GAMEPAD_MODE,
            group = g,
            level = SettingLevel.Basic,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("auto", "Auto", R.string.amphora_opt_auto),
                    ChoiceOption("native", "Native Controller", R.string.amphora_opt_gamepad_native),
                    ChoiceOption("kbm", "Keyboard & Mouse", R.string.amphora_opt_gamepad_kbm),
                ),
            ),
            default = "auto",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Physical Controller Mode",
                titleRes = R.string.amphora_set_gamepad_mode_title,
                summary = "Pass physical gamepads natively to Wine or translate them to keyboard & mouse.",
                summaryRes = R.string.amphora_set_gamepad_mode_summary,
                rationale =
                "Auto uses native XInput/DirectInput by default and switches to Keyboard & Mouse " +
                    "emulation automatically when a game uses a KBM preset (such as Dyson Sphere " +
                    "Program or Factorio). You can also switch live in the in-session Controls menu.",
                rationaleRes = R.string.amphora_set_gamepad_mode_rationale,
            ),
            targets = listOf("Host input"),
            targetRes = listOf(R.string.amphora_target_host_input),
            effect = { gamepadMode = it },
        ),
    )
}

internal fun MutableList<SettingSpec>.addStorageSettings() {
    val g = SettingGroup.Storage
    add(
        SettingSpec(
            id = "cache.shaderSize",
            group = g,
            level = SettingLevel.Basic,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("256", "256 MB"),
                    ChoiceOption("512", "512 MB"),
                    ChoiceOption("1024", "1 GB"),
                    ChoiceOption("2048", "2 GB"),
                ),
            ),
            default = "1024",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Shader Cache Limit",
                titleRes = R.string.amphora_set_shader_size_title,
                summary = "Maximum Mesa shader cache size per game.",
                summaryRes = R.string.amphora_set_shader_size_summary,
                rationale =
                "Each game gets an isolated shader cache directory (shared by Mesa, DXVK, and " +
                    "vkd3d-proton) so titles never evict each other. Steam allows ~5 GB per game; " +
                    "mobile storage is tighter.",
                rationaleRes = R.string.amphora_set_shader_size_rationale,
            ),
            targets = listOf("MESA_SHADER_CACHE_MAX_SIZE"),
            requires = Component.Mesa,
            effect = { env("MESA_SHADER_CACHE_MAX_SIZE", "${it}M") },
        ),
    )
    add(
        SettingSpec(
            id = SettingsCatalog.SHADER_CLOUD,
            group = g,
            level = SettingLevel.Basic,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption(
                        key = "sync",
                        label = "Download & Share",
                        labelRes = R.string.amphora_opt_shader_cloud_sync,
                        detail = "Download shared caches and upload new pipelines on Wi-Fi",
                        detailRes = R.string.amphora_opt_shader_cloud_sync_detail,
                    ),
                    ChoiceOption(
                        key = "download",
                        label = "Download Only",
                        labelRes = R.string.amphora_opt_shader_cloud_download,
                        detail = "Pre-warm from shared caches without uploading",
                        detailRes = R.string.amphora_opt_shader_cloud_download_detail,
                    ),
                    ChoiceOption(
                        key = "off",
                        label = "Off",
                        labelRes = R.string.amphora_opt_off,
                        detail = "Local recording and driver-upgrade replay only",
                        detailRes = R.string.amphora_opt_shader_cloud_off_detail,
                    ),
                ),
            ),
            default = "download",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Shared Shader Cache",
                titleRes = R.string.amphora_set_shader_cloud_title,
                summary = "Pre-warm shaders from GPU-agnostic Fossilize pools before launch.",
                summaryRes = R.string.amphora_set_shader_cloud_summary,
                rationale =
                "Downloads compact GPU-agnostic Fossilize databases (signature-verified, large pools " +
                    "only on unmetered networks) and compiles them locally for your Adreno GPU before launch " +
                    "to eliminate in-game shader stutter. Defaults to download-only: sharing is opt-in and " +
                    "uploads only SPIR-V shaders, Vulkan pipeline state, the game's exe name and device model " +
                    "(no saves or account data).",
                rationaleRes = R.string.amphora_set_shader_cloud_rationale,
            ),
            targets = listOf("Fossilize"),
            requires = Component.Mesa,
            effect = { shaderCloud = it },
        ),
    )
    add(
        SettingSpec(
            id = "cache.fex",
            group = g,
            level = SettingLevel.Basic,
            type = SettingType.Toggle,
            default = ON,
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "FEX Code Cache",
                titleRes = R.string.amphora_set_fex_cache_title,
                summary = "Persist translated x86 JIT blocks to disk.",
                summaryRes = R.string.amphora_set_fex_cache_summary,
                rationale =
                "Enabled by default on Proton for aarch64 (FEX_DISKCACHE=1). Reduces translation " +
                    "overhead and stutter on subsequent launches (~100 MB per game).",
                rationaleRes = R.string.amphora_set_fex_cache_rationale,
            ),
            targets = listOf("FEX_DISKCACHE"),
            requires = Component.Fex,
            effect = { env("FEX_DISKCACHE", if (it == ON) "1" else "0") },
        ),
    )
    add(
        SettingSpec(
            id = "storage.drives",
            group = g,
            level = SettingLevel.Advanced,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption(
                        key = "auto",
                        label = "Auto",
                        labelRes = R.string.amphora_opt_auto,
                        detail = "D: maps to the game's root folder",
                        detailRes = R.string.amphora_opt_drives_auto_detail,
                    ),
                    ChoiceOption("manual", "Manual", R.string.amphora_opt_drives_manual, available = false),
                ),
            ),
            default = "auto",
            scope = SettingScope.Game,
            doc =
            SettingDoc(
                title = "Drive Mapping",
                titleRes = R.string.amphora_set_drives_title,
                summary = "Which host directories map to Windows drive letters.",
                summaryRes = R.string.amphora_set_drives_summary,
                rationale =
                "Games stay in place without copying into the prefix. C: is the prefix and Z: maps " +
                    "the host root filesystem.",
                rationaleRes = R.string.amphora_set_drives_rationale,
            ),
            targets = listOf("Prefix dosdevices/"),
            targetRes = listOf(R.string.amphora_target_dosdevices),
        ),
    )
}

/** Fatal-only channels kept on in default "off" mode: zero output during normal runs. */
internal const val DEFAULT_WINEDEBUG: String = "-all,err+module,err+mscoree,err+vulkan,err+seh"

internal fun MutableList<SettingSpec>.addDebugSettings() {
    val g = SettingGroup.Debug
    add(
        SettingSpec(
            id = SettingsCatalog.WINE_LOG,
            group = g,
            level = SettingLevel.Developer,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("off", "Off", R.string.amphora_opt_off),
                    ChoiceOption("err", "Errors", R.string.amphora_opt_winelog_err),
                    ChoiceOption("warn", "Errors & warnings", R.string.amphora_opt_winelog_warn),
                    ChoiceOption("custom", "Custom", R.string.amphora_opt_custom),
                ),
            ),
            default = "off",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Wine Logging",
                titleRes = R.string.amphora_set_winelog_title,
                summary = "Verbosity of Wine output written to the session log.",
                summaryRes = R.string.amphora_set_winelog_summary,
                rationale =
                "Logging slows execution; enable per game only when diagnosing issues. " +
                    "\"Errors & warnings\" sets err+all,warn+all.",
                rationaleRes = R.string.amphora_set_winelog_rationale,
                verify = "err: / warn: lines in the session log.",
                verifyRes = R.string.amphora_set_winelog_verify,
            ),
            targets = listOf("WINEDEBUG"),
            effect = {
                when (it) {
                    "off" -> env("WINEDEBUG", DEFAULT_WINEDEBUG)
                    "err" -> env("WINEDEBUG", "-all,err+all")
                    "warn" -> env("WINEDEBUG", "-all,err+all,warn+all")
                    "custom" -> env("WINEDEBUG", wineDebugCustom.ifEmpty { DEFAULT_WINEDEBUG })
                }
            },
        ),
    )
    add(
        SettingSpec(
            id = SettingsCatalog.WINE_LOG_CUSTOM,
            group = g,
            level = SettingLevel.Developer,
            type =
            SettingType.Text(
                placeholder = "e.g. +relay,+seh",
                placeholderRes = R.string.amphora_set_winelog_custom_placeholder,
                check = { v ->
                    if (v.none { it.isWhitespace() }) {
                        null
                    } else {
                        TextValidationError(R.string.amphora_val_no_whitespace, "Must not contain whitespace")
                    }
                },
            ),
            default = "",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "WINEDEBUG (Custom)",
                titleRes = R.string.amphora_set_winelog_custom_title,
                summary = "Debug channels used when Wine Logging is set to Custom.",
                summaryRes = R.string.amphora_set_winelog_custom_summary,
                rationale = "Passed verbatim to WINEDEBUG.",
                rationaleRes = R.string.amphora_set_winelog_custom_rationale,
            ),
            targets = listOf("WINEDEBUG"),
            visibleWhen = SettingsCatalog.WINE_LOG to "custom",
            effect = { wineDebugCustom = it },
        ),
    )
    add(
        SettingSpec(
            id = "debug.shaderCache",
            group = g,
            level = SettingLevel.Developer,
            type = SettingType.Toggle,
            default = ON,
            scope = SettingScope.Game,
            doc =
            SettingDoc(
                title = "Shader Cache",
                titleRes = R.string.amphora_set_shader_cache_title,
                summary = "Enable or disable Mesa's on-disk shader cache.",
                summaryRes = R.string.amphora_set_shader_cache_summary,
                rationale = "Disable only if you suspect a corrupted cache is causing rendering artifacts.",
                rationaleRes = R.string.amphora_set_shader_cache_rationale,
            ),
            targets = listOf("MESA_SHADER_CACHE_DISABLE"),
            requires = Component.Mesa,
            // Mesa's Android build disables the disk cache by default; pass "false" explicitly when on.
            effect = { env("MESA_SHADER_CACHE_DISABLE", if (it == OFF) "true" else "false") },
        ),
    )
    add(
        SettingSpec(
            id = "debug.dxvkLog",
            group = g,
            level = SettingLevel.Developer,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("none", "none"),
                    ChoiceOption("error", "error"),
                    ChoiceOption("info", "info"),
                    ChoiceOption("debug", "debug"),
                ),
            ),
            default = "none",
            scope = SettingScope.Game,
            doc =
            SettingDoc(
                title = "DXVK / vkd3d-proton Logging",
                titleRes = R.string.amphora_set_dxvklog_title,
                summary = "Log level for both Direct3D translation layers.",
                summaryRes = R.string.amphora_set_dxvklog_summary,
                rationale = "Logging impacts performance; enable per game only when troubleshooting.",
                rationaleRes = R.string.amphora_set_dxvklog_rationale,
            ),
            targets = listOf("DXVK_LOG_LEVEL", "VKD3D_DEBUG"),
            requires = Component.Dxvk,
            effect = {
                env("DXVK_LOG_LEVEL", it)
                env("VKD3D_DEBUG", if (it == "error") "err" else it)
            },
        ),
    )
    add(
        SettingSpec(
            id = "debug.fexLog",
            group = g,
            level = SettingLevel.Developer,
            type = SettingType.Toggle,
            default = OFF,
            scope = SettingScope.Game,
            doc =
            SettingDoc(
                title = "FEX Logging",
                titleRes = R.string.amphora_set_fexlog_title,
                summary = "Write FEX emulator output into the session log.",
                summaryRes = R.string.amphora_set_fexlog_summary,
                rationale = "Logging impacts performance; enable per game only when troubleshooting.",
                rationaleRes = R.string.amphora_set_fexlog_rationale,
            ),
            targets = listOf("FEX SilentLog"),
            requires = Component.Fex,
            effect = { env("FEX_SILENTLOG", if (it == ON) "0" else "1") },
        ),
    )
    add(
        SettingSpec(
            id = "debug.turnip",
            group = g,
            level = SettingLevel.Developer,
            type =
            SettingType.Text(
                placeholder = "e.g. sysmem,nolrz",
                placeholderRes = R.string.amphora_set_turnip_placeholder,
                check = { v ->
                    if (v.none { it.isWhitespace() }) {
                        null
                    } else {
                        TextValidationError(R.string.amphora_val_no_whitespace, "Must not contain whitespace")
                    }
                },
            ),
            default = "",
            scope = SettingScope.Game,
            doc =
            SettingDoc(
                title = "Turnip Debug Flags",
                titleRes = R.string.amphora_set_turnip_title,
                summary = "Comma-separated TU_DEBUG flags passed to Turnip.",
                summaryRes = R.string.amphora_set_turnip_summary,
                rationale = "For diagnosing GPU driver issues only.",
                rationaleRes = R.string.amphora_set_turnip_rationale,
            ),
            targets = listOf("TU_DEBUG"),
            requires = Component.Mesa,
            effect = { if (it.isNotEmpty()) env("TU_DEBUG", it) },
        ),
    )
}
