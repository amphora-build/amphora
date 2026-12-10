package build.amphora.sdk.internal.settings

import build.amphora.sdk.engine.FixMatch
import build.amphora.sdk.engine.GameFix
import build.amphora.sdk.internal.AmphoraJson
import build.amphora.sdk.internal.AmphoraLog
import build.amphora.sdk.internal.io.writeTextAtomically
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchRegistryEntry
import build.amphora.sdk.session.RegistryHive
import java.io.File
import java.io.IOException
import kotlinx.serialization.Serializable

/** Declarative registry entry inside a maintained per-game fix (applied via [WineRegistry.applyLaunchEntries]). */
@Serializable
internal data class FixRegistryAction(
    val hive: RegistryHive,
    val keyPath: String,
    val valueName: String? = null,
    val stringValue: String? = null,
    val dwordValue: Int? = null,
) {
    fun toLaunchEntry(): LaunchRegistryEntry = LaunchRegistryEntry(
        hive = hive,
        keyPath = keyPath,
        valueName = valueName,
        stringValue = stringValue,
        dwordValue = dwordValue,
    )
}

/**
 * Declarative INI patch inside a maintained per-game fix.
 *
 * [path] uses a sandboxed scope prefix:
 * - `game:<rel>` relative to the game's executable directory
 * - `prefix:<rel>` relative to `<prefix>/drive_c`
 * - `users:<rel>` relative to `<prefix>/drive_c/users/steamuser`
 */
@Serializable
internal data class FixIniPatch(
    val path: String,
    val section: String,
    val key: String,
    val value: String,
    val onlyIfMissing: Boolean = true,
)

/** Declarative launcher bypass: when launching [from], run relative [to] instead if present on disk. */
@Serializable
internal data class FixExeRewrite(val from: String, val to: String)

/**
 * Full internal representation of a per-game fix JSON entry, extending the frozen public [GameFix]
 * with optional declarative compatibility actions (`registry`, `iniPatches`, `exeRewrite`, `addons`).
 *
 * Older SDK builds ignore these optional fields via `ignoreUnknownKeys = true`.
 */
@Serializable
internal data class GameFixRule(
    val match: FixMatch,
    val values: Map<String, String> = emptyMap(),
    val reason: String = "",
    val source: String = "",
    val registry: List<FixRegistryAction> = emptyList(),
    val iniPatches: List<FixIniPatch> = emptyList(),
    val exeRewrite: FixExeRewrite? = null,
    val addons: List<String> = emptyList(),
) {
    val hasActions: Boolean
        get() = registry.isNotEmpty() || iniPatches.isNotEmpty() || exeRewrite != null || addons.isNotEmpty()

    fun toGameFix(): GameFix = GameFix(match = match, values = values, reason = reason, source = source)
}

@Serializable
private data class RecipeRulesEnvelope(val fixes: List<GameFixRule> = emptyList())

/** Holds bundled + OTA [GameFixRule]s and resolves all matching rules for a [Game]. */
internal class FixActionStore(bundled: List<GameFixRule> = emptyList()) {
    private val bundledRules: List<GameFixRule> = GameFixActions.sanitizeRules(bundled)

    @Volatile
    private var extraRules: List<GameFixRule> = emptyList()

    fun updateExtra(rules: List<GameFixRule>) {
        extraRules = GameFixActions.sanitizeRules(rules)
    }

    fun matching(game: Game, resolvedAppId: Long?): List<GameFixRule> {
        val all = bundledRules + extraRules
        if (all.isEmpty()) return emptyList()
        return all.filter { rule -> GameFixActions.matches(rule.match, game, resolvedAppId) }
    }
}

internal object GameFixActions {
    private val ADDON_SLUG = Regex("""^[a-z0-9][a-z0-9_.-]{0,63}$""")
    private val DRIVE_PREFIX = Regex("""^[A-Za-z]:.*""")

    /** Parses full [GameFixRule] entries directly from raw `recipe.json` text. */
    fun parseRecipeRules(rawRecipeJson: String): List<GameFixRule> = runCatching {
        sanitizeRules(AmphoraJson.decodeFromString(RecipeRulesEnvelope.serializer(), rawRecipeJson).fixes)
    }.getOrElse { err ->
        AmphoraLog.w("fix-actions: failed to parse bundled rules from recipe.json", err)
        emptyList()
    }

    /** Matches a [FixMatch] against [game] and [resolvedAppId], mirroring [SettingsRepository]. */
    fun matches(match: FixMatch, game: Game, resolvedAppId: Long?): Boolean {
        val hasTarget =
            !match.exeSha256.isNullOrBlank() ||
                !match.exeName.isNullOrBlank() ||
                (match.steamAppId != null && match.steamAppId > 0L)
        if (!hasTarget) return false
        return (match.exeSha256 != null && match.exeSha256.equals(game.exeSha256, ignoreCase = true)) ||
            (match.exeName != null && match.exeName.equals(game.exeName, ignoreCase = true)) ||
            (match.steamAppId != null && resolvedAppId != null && match.steamAppId == resolvedAppId)
    }

    /** Validates and sanitizes declarative action fields; drops malformed actions per entry. */
    fun sanitizeRules(rules: List<GameFixRule>): List<GameFixRule> = rules.mapNotNull { rule ->
        val m = rule.match
        val hasTarget =
            !m.exeSha256.isNullOrBlank() || !m.exeName.isNullOrBlank() || (m.steamAppId != null && m.steamAppId > 0L)
        if (!hasTarget || rule.reason.isBlank()) return@mapNotNull null

        val cleanRegistry = rule.registry.filter { entry ->
            entry.keyPath.isNotBlank() &&
                !(entry.stringValue != null && entry.dwordValue != null)
        }
        val cleanIni = rule.iniPatches.filter { patch ->
            isValidScopedIniPath(patch.path) &&
                patch.section.isNotBlank() &&
                patch.key.isNotBlank() &&
                '\n' !in patch.section &&
                '\r' !in patch.section &&
                '\n' !in patch.key &&
                '\r' !in patch.key &&
                '\n' !in patch.value &&
                '\r' !in patch.value
        }
        val cleanRewrite = rule.exeRewrite?.takeIf { rw ->
            isSafeRelativePath(rw.from) && isSafeRelativePath(rw.to) && !rw.from.equals(rw.to, ignoreCase = true)
        }
        val cleanAddons = rule.addons.filter { ADDON_SLUG.matches(it) }.distinct()

        val cleaned = rule.copy(
            registry = cleanRegistry,
            iniPatches = cleanIni,
            exeRewrite = cleanRewrite,
            addons = cleanAddons,
        )
        if (cleaned.values.isEmpty() && !cleaned.hasActions) return@mapNotNull null
        cleaned
    }

    /**
     * Resolves an [FixExeRewrite] against [gameExe]. Returns the rewritten [File] and matching rule
     * only when the current executable matches [FixExeRewrite.from] and the target file exists inside
     * the game's directory tree.
     */
    fun resolveExeRewrite(gameExe: File, rules: List<GameFixRule>): Pair<File, FixExeRewrite>? {
        val baseDir = gameExe.parentFile ?: return null
        val canonicalBase = runCatching { baseDir.canonicalFile }.getOrNull() ?: baseDir.absoluteFile
        for (rule in rules.asReversed()) {
            val rw = rule.exeRewrite ?: continue
            if (!isSafeRelativePath(rw.from) || !isSafeRelativePath(rw.to)) continue
            val fromName = rw.from.replace('\\', '/').substringAfterLast('/')
            if (!gameExe.name.equals(fromName, ignoreCase = true)) continue
            val target = File(baseDir, rw.to.replace('\\', '/'))
            val canonicalTarget = runCatching { target.canonicalFile }.getOrNull() ?: continue
            if (!isInside(canonicalBase, canonicalTarget)) continue
            if (canonicalTarget.isFile) return canonicalTarget to rw
        }
        return null
    }

    fun toLaunchRegistryEntries(rules: List<GameFixRule>): List<LaunchRegistryEntry> =
        rules.flatMap { rule -> rule.registry.map { it.toLaunchEntry() } }

    /**
     * Applies [patches] idempotently under their sandboxed roots (`game:`, `prefix:`, `users:`).
     * Returns `(appliedCount, warnings)` and never throws on I/O failures.
     */
    fun applyIniPatches(gameDir: File, prefixDir: File, patches: List<FixIniPatch>): Pair<Int, List<String>> {
        if (patches.isEmpty()) return 0 to emptyList()
        val warnings = ArrayList<String>()
        var applied = 0
        val byFile = LinkedHashMap<File, MutableList<FixIniPatch>>()

        for (patch in patches) {
            val target = resolveScopedIniFile(gameDir, prefixDir, patch.path)
            if (target == null) {
                warnings += "Skipped unsafe INI patch path: ${patch.path}"
                continue
            }
            byFile.getOrPut(target) { ArrayList() } += patch
        }

        for ((file, filePatches) in byFile) {
            try {
                val original = if (file.isFile) file.readText(Charsets.UTF_8) else ""
                val (updated, changes) = mergeIni(original, filePatches)
                if (changes > 0) {
                    file.parentFile?.mkdirs()
                    writeTextAtomically(file, updated)
                    applied += changes
                }
            } catch (e: IOException) {
                warnings += "Failed to apply INI patch to ${file.name}: ${e.message}"
            }
        }
        return applied to warnings
    }

    /** Pure section-aware INI merger; preserves unrelated lines, comments, and line endings. */
    internal fun mergeIni(original: String, patches: List<FixIniPatch>): Pair<String, Int> {
        val eol = if ("\r\n" in original) "\r\n" else "\n"
        val lines =
            if (original.isEmpty()) {
                ArrayList()
            } else {
                original.replace("\r\n", "\n").removeSuffix("\n").split("\n").toMutableList()
            }
        var changes = 0

        for (patch in patches) {
            val targetSection = patch.section.trim()
            val targetKey = patch.key.trim()
            var sectionStart = -1
            var sectionEnd = lines.size
            for (i in lines.indices) {
                val trimmed = lines[i].trim()
                if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length > 2) {
                    val name = trimmed.substring(1, trimmed.length - 1).trim()
                    if (sectionStart < 0) {
                        if (name.equals(targetSection, ignoreCase = true)) {
                            sectionStart = i
                        }
                    } else {
                        sectionEnd = i
                        break
                    }
                }
            }

            if (sectionStart < 0) {
                if (lines.isNotEmpty() && lines.last().isNotBlank()) lines += ""
                lines += "[$targetSection]"
                lines += "$targetKey=${patch.value}"
                changes++
                continue
            }

            var existingIdx = -1
            var existingValue: String? = null
            for (i in (sectionStart + 1) until sectionEnd) {
                val trimmed = lines[i].trim()
                if (trimmed.isEmpty() || trimmed.startsWith(";") || trimmed.startsWith("#")) continue
                val eq = lines[i].indexOf('=')
                if (eq <= 0) continue
                val key = lines[i].substring(0, eq).trim()
                if (key.equals(targetKey, ignoreCase = true)) {
                    existingIdx = i
                    existingValue = lines[i].substring(eq + 1).trim()
                    break
                }
            }

            if (existingIdx >= 0) {
                if (patch.onlyIfMissing || existingValue == patch.value) continue
                lines[existingIdx] = "$targetKey=${patch.value}"
                changes++
            } else {
                var insertAt = sectionEnd
                while (insertAt > sectionStart + 1 && lines[insertAt - 1].isBlank()) insertAt--
                lines.add(insertAt, "$targetKey=${patch.value}")
                changes++
            }
        }

        val out = if (lines.isEmpty()) "" else lines.joinToString(eol) + eol
        return out to changes
    }

    private fun resolveScopedIniFile(gameDir: File, prefixDir: File, scopedPath: String): File? {
        val colon = scopedPath.indexOf(':')
        if (colon <= 0) return null
        val scope = scopedPath.substring(0, colon)
        val rel = scopedPath.substring(colon + 1)
        if (!isSafeRelativePath(rel)) return null
        val root =
            when (scope) {
                "game" -> gameDir
                "prefix" -> File(prefixDir, "drive_c")
                "users" -> File(prefixDir, "drive_c/users/steamuser")
                else -> return null
            }
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: root.absoluteFile
        val candidate = File(root, rel.replace('\\', '/'))
        val canonicalCandidate = runCatching { candidate.canonicalFile }.getOrNull() ?: candidate.absoluteFile
        return candidate.takeIf { isInside(canonicalRoot, canonicalCandidate) }
    }

    internal fun isValidScopedIniPath(scopedPath: String): Boolean {
        val colon = scopedPath.indexOf(':')
        if (colon <= 0) return false
        val scope = scopedPath.substring(0, colon)
        if (scope !in setOf("game", "prefix", "users")) return false
        return isSafeRelativePath(scopedPath.substring(colon + 1))
    }

    internal fun isSafeRelativePath(path: String): Boolean {
        val trimmed = path.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("/") || trimmed.startsWith("\\")) return false
        if (DRIVE_PREFIX.matches(trimmed) || '\u0000' in trimmed || '\n' in trimmed || '\r' in trimmed) return false
        val segments = trimmed.replace('\\', '/').split('/')
        return segments.all { it.isNotEmpty() && it != "." && it != ".." }
    }

    private fun isInside(root: File, target: File): Boolean {
        val rootPath = root.toPath().normalize()
        val targetPath = target.toPath().normalize()
        return targetPath.startsWith(rootPath) && targetPath != rootPath
    }
}
