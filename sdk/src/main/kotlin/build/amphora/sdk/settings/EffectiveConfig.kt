package build.amphora.sdk.settings

import build.amphora.sdk.engine.Component

/**
 * What a launch will actually use (13 §2, "Effective Config"): every environment
 * variable and DLL override with the setting it came from, the desktop, the
 * arguments; plus what was refused and what has no effect yet. Built from
 * [ResolvedSettings] by the same code the launcher uses.
 */
public data class EffectiveConfig(
    val env: List<ConfigEntry>,
    /** User environment entries refused because the engine owns the name. */
    val rejectedEnv: List<ConfigEntry>,
    val dllOverrides: List<ConfigEntry>,
    val resolution: String,
    val customResolution: String,
    val scale: String,
    val dpi: Int,
    /** The frame rate setting's value: `screen`, `game`, `unlimited` or a number. */
    val frameRate: String,
    val args: List<String>,
    val steamAppId: Long?,
    /** Settings changed from the default that the current recipe cannot apply. */
    val inactive: List<ResolvedSetting>,
    /** Generated `DXVK_CONFIG` key-value overrides, empty when all DXVK config settings are at default. */
    val dxvkConfig: List<ConfigEntry> = emptyList(),
    /** Performance HUD mode: `off`, `fps`, or `detail`. */
    val hud: String = "off",
    /** Touch input mode: `direct`, `trackpad`, or `rts`. */
    val touchMode: String = "direct",
    /** KBM overlay & controller emulation preset (`auto`, `rts`, `dsp`, `factorio`, `rimworld`, `rts-classic`). */
    val kbmPreset: String = "auto",
    /** Physical controller routing (`auto`, `native`, or `kbm`). */
    val gamepadMode: String = "auto",
    /** Windows version reported by the prefix registry: `win10`, `win7`, or `winxp`. */
    val windowsVersion: String = "win10",
    /** Shared cloud Fossilize cache mode: `sync`, `download`, or `off`. */
    val shaderCloud: String = "download",
    /** Whether to suspend Wine game processes while the session is in the background. */
    val backgroundPause: Boolean = true,
) {
    /** [env] as a name → value map. */
    public fun envMap(): Map<String, String> = env.associate { it.name to it.value }

    /** Copyable text for bug reports. */
    public fun describe(): String = buildString {
        appendLine("# env")
        env.forEach { appendLine("${it.name}=${it.value}    # ${it.origin}") }
        if (rejectedEnv.isNotEmpty()) {
            appendLine("# rejected (engine-owned)")
            rejectedEnv.forEach { appendLine("# ${it.name}=${it.value}") }
        }
        if (dxvkConfig.isNotEmpty()) {
            appendLine("# DXVK_CONFIG")
            dxvkConfig.forEach { appendLine("${it.name} = ${it.value}    # ${it.origin}") }
        }
        appendLine(
            "# desktop $resolution${if (resolution == "custom") " ($customResolution)" else ""} scale=$scale dpi=$dpi",
        )
        if (windowsVersion != "win10") appendLine("# windows $windowsVersion")
        if (args.isNotEmpty()) appendLine("# args ${args.joinToString(" ")}")
        if (inactive.isNotEmpty()) appendLine("# inactive: ${inactive.joinToString { it.spec.id }}")
    }

    internal companion object {
        private const val DXVK_CONFIG_ORIGIN = "DXVK_CONFIG"
        private const val DLL_DEFAULTS_ORIGIN = "WINEDLLOVERRIDES"
        private const val LAUNCH_ORIGIN = "launch"

        private val VALID_ENV_NAME = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

        /**
         * Comma-separated flag variables that a catalog setting may populate (e.g. `d3d12.raytracing`
         * -> `VKD3D_CONFIG=nodxr`, `display.hud` -> `DXVK_HUD=fps`) while per-game fixes or user
         * `wine.env` safely append orthogonal tokens (e.g. `VKD3D_CONFIG=transfer_queue`,
         * `DXVK_HUD=compiler`).
         */
        internal val COMMA_MERGE_ENV_KEYS: Set<String> = setOf("VKD3D_CONFIG", "DXVK_HUD")

        /** Mutually exclusive token groups within a comma-merged variable; existing setting wins. */
        private val COMMA_MERGE_EXCLUSIVES: Map<String, List<Set<String>>> =
            mapOf("VKD3D_CONFIG" to listOf(setOf("dxr", "nodxr")))

        private fun mergeOrigin(existing: String, added: String): String =
            if (added in existing.split('+')) existing else "$existing+$added"

        private fun mergeCommaEnv(
            name: String,
            existing: ConfigEntry,
            incomingValue: String,
            incomingOrigin: String,
        ): Pair<ConfigEntry, ConfigEntry?> {
            val existingTokens = existing.value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val incomingTokens = incomingValue.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (incomingTokens.isEmpty()) {
                return existing to ConfigEntry(name, incomingValue, incomingOrigin)
            }
            val exclusives = COMMA_MERGE_EXCLUSIVES[name].orEmpty()
            val merged = LinkedHashSet(existingTokens)
            val conflicts = ArrayList<String>()
            var added = false
            for (token in incomingTokens) {
                if (token in merged) continue
                val conflict = exclusives.any { group -> token in group && group.any { it in merged } }
                if (conflict) {
                    conflicts += token
                } else {
                    merged += token
                    added = true
                }
            }
            val next =
                if (added) {
                    ConfigEntry(name, merged.joinToString(","), mergeOrigin(existing.origin, incomingOrigin))
                } else {
                    existing
                }
            val rejected =
                if (conflicts.isNotEmpty()) {
                    ConfigEntry(name, conflicts.joinToString(","), incomingOrigin)
                } else {
                    null
                }
            return next to rejected
        }

        private val RESERVED_ENGINE_PREFIXES =
            listOf(
                "LD_",
                "VK_",
                "WINE_ANDROID_",
                "GST_",
                "ANDROID_",
            )

        private val RESERVED_ENGINE_KEYS =
            setOf(
                "PATH",
                "HOME",
                "TMPDIR",
                "USER",
                "WINEPREFIX",
                "WINESERVER",
                "WINELOADER",
                "WINEDLLPATH",
                "WINEDATADIR",
                "WINEARCH",
                "WINE_COW_STORE",
                "GALLIUM_DRIVER",
                "MESA_LOADER_DRIVER_OVERRIDE",
                "MESA_SHADER_CACHE_DIR",
                "WRAPPER_CACHE_DIR",
                "FOSSILIZE_DUMP_PATH",
                "FOSSILIZE_DUMP_PATH_READ_ONLY",
                "FEX_APP_CONFIG_LOCATION",
                "FEX_DISKCACHEPATH",
                "FEX_ROOTFS",
                "VKD3D_SHADER_CACHE_PATH",
                "DXVK_SHADER_CACHE_PATH",
            )

        /**
         * Unconditionally protected loader, runtime-binary, and engine-directory variables.
         * Behavioral toggles (`WINEDEBUG`, `DXVK_HUD`, `PROTON_USE_WINED3D`, `VKD3D_CONFIG`,
         * `SteamAppId`, `MADEIRA_*`, etc.) are intentionally NOT in this set.
         */
        internal fun isReservedEngineEnv(name: String): Boolean =
            name in RESERVED_ENGINE_KEYS || RESERVED_ENGINE_PREFIXES.any { name.startsWith(it) }

        internal fun isValidEnvEntry(name: String, value: String): Boolean =
            VALID_ENV_NAME.matches(name) && '\u0000' !in value

        /**
         * Applies [resolved] on top of [engineEnv] and [engineDlls]. Engine
         * variables and every variable a setting generates are protected: user
         * environment lines and [extraEnv] cannot override them (13 §6.2). A setting may
         * replace an engine DLL override.
         */
        fun build(
            resolved: ResolvedSettings,
            engineEnv: Map<String, String>,
            detectedAppId: Long?,
            engineDlls: Map<String, String> = emptyMap(),
            extraEnv: Map<String, String> = emptyMap(),
        ): EffectiveConfig {
            val hasDxvk =
                resolved.items.any {
                    it.spec.requires == Component.Dxvk && it.availability !is Availability.NeedsComponent
                }
            val builder = ConfigBuilder(hasDxvk = hasDxvk)
            builder.origin = ConfigEntry.ENGINE
            engineDlls.forEach { (name, mode) -> builder.dll(name, mode) }
            val inactive = ArrayList<ResolvedSetting>()
            // Fields that parameterize another setting ("custom" values) apply first.
            val ordered = resolved.items.sortedBy { if (it.spec.visibleWhen != null) 0 else 1 }
            for (item in ordered) {
                if (item.availability != Availability.Available) {
                    if (item.modified) inactive += item
                    continue
                }
                builder.origin = item.spec.id
                item.spec.effect(builder, item.value)
            }

            builder.origin = SettingsCatalog.STEAM_APP_ID
            val appId = SettingsRepository.effectiveAppId(builder.steamAppId, detectedAppId)
            if (appId != null) {
                builder.env("SteamGameId", appId.toString())
                builder.env("SteamAppId", appId.toString())
            }
            if (builder.dlls.isNotEmpty()) {
                builder.origin =
                    if (builder.dlls.values.all { it.fromEngine }) {
                        DLL_DEFAULTS_ORIGIN
                    } else {
                        SettingsCatalog.DLL_OVERRIDES
                    }
                builder.env("WINEDLLOVERRIDES", builder.dlls.values.joinToString(";") { "${it.name}=${it.value}" })
            }
            if (builder.dxvk.isNotEmpty()) {
                builder.origin = DXVK_CONFIG_ORIGIN
                builder.env("DXVK_CONFIG", builder.dxvk.values.joinToString("; ") { "${it.name} = ${it.value}" })
            }

            val env = LinkedHashMap<String, ConfigEntry>()
            engineEnv.forEach { (name, value) -> env[name] = ConfigEntry(name, value, ConfigEntry.ENGINE) }
            // The engine's variables stay: a setting cannot move the prefix or the libraries.
            builder.env.forEach { (name, entry) -> env.putIfAbsent(name, entry) }
            val engineKeys = engineEnv.keys.toSet()
            val protected = env.keys.toSet()
            val rejected = ArrayList<ConfigEntry>()

            fun applyOverlay(name: String, value: String, origin: String, ignoreExactMatch: Boolean) {
                val entry = ConfigEntry(name, value, origin)
                if (!isValidEnvEntry(name, value) || isReservedEngineEnv(name) || name in engineKeys) {
                    if (!ignoreExactMatch || env[name]?.value != value) rejected += entry
                    return
                }
                val existing = env[name]
                if (name in COMMA_MERGE_ENV_KEYS && existing != null &&
                    (name in protected || existing.origin != origin)
                ) {
                    val (merged, conflict) = mergeCommaEnv(name, existing, value, origin)
                    env[name] = merged
                    if (conflict != null) rejected += conflict
                    return
                }
                if (name in protected) {
                    if (!ignoreExactMatch || existing?.value != value) rejected += entry
                    return
                }
                env[name] = entry
            }

            for ((name, value) in extraEnv) {
                if (name.isEmpty()) continue
                applyOverlay(name, value, LAUNCH_ORIGIN, ignoreExactMatch = true)
            }
            for ((name, value) in builder.userEnv) {
                applyOverlay(name, value, SettingsCatalog.ENV, ignoreExactMatch = false)
            }
            return EffectiveConfig(
                env = env.values.toList(),
                rejectedEnv = rejected,
                dllOverrides = builder.dlls.values.toList(),
                resolution = builder.resolution,
                customResolution = builder.customResolution,
                scale = builder.scale,
                dpi = builder.dpi,
                frameRate = builder.frameRate,
                args = builder.args.toList(),
                steamAppId = appId,
                inactive = inactive,
                dxvkConfig = builder.dxvk.values.toList(),
                hud = builder.hud,
                touchMode = builder.touchMode,
                kbmPreset = builder.kbmPreset,
                gamepadMode = builder.gamepadMode,
                windowsVersion = builder.windowsVersion,
                shaderCloud = builder.shaderCloud,
                backgroundPause = builder.backgroundPause,
            )
        }
    }
}
