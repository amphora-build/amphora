package build.amphora.plugins

import build.amphora.plugin.GameVariant
import build.amphora.plugin.InstallState
import build.amphora.plugin.SourceGame
import build.amphora.plugin.host.ActiveInstall
import build.amphora.plugin.host.ManagedGameRecord
import java.util.Locale

/**
 * A SHA-256 certificate digest the way `apksigner` and `keytool` print it, so users can compare
 * it with what the plugin's developer publishes: uppercase byte pairs joined by `:`, wrapped
 * every [bytesPerLine] bytes. Anything that is not hex is shown as is.
 */
fun certFingerprintLines(hex: String, bytesPerLine: Int = 8): List<String> {
    val digits = hex.filterNot { it == ':' || it.isWhitespace() }
    if (digits.isEmpty() || digits.length % 2 != 0 || !digits.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
        return listOf(hex)
    }
    return digits.uppercase(Locale.ROOT).chunked(2).chunked(bytesPerLine).map { it.joinToString(":") }
}

/** [certFingerprintLines] on one line. */
fun certFingerprint(hex: String): String = certFingerprintLines(hex, Int.MAX_VALUE).single()

/** What installing a variant would do to the game already on the device. */
enum class VariantAction {
    /** Not installed from this source: a fresh install. */
    Install,

    /** Installed, but at another variant or build: a differential update. */
    Update,

    /** Installed at exactly this build: verify and repair the files. */
    Verify,
}

fun variantAction(managed: ManagedGameRecord?, variant: GameVariant): VariantAction = when {
    managed == null -> VariantAction.Install
    managed.variantId != variant.id || managed.buildToken != variant.buildToken.orEmpty() -> VariantAction.Update
    else -> VariantAction.Verify
}

/** The variant to preselect: the one installed, else the plugin's default, else the first. */
fun preferredVariant(game: SourceGame, managed: ManagedGameRecord?): GameVariant? {
    val variants = game.variants.orEmpty().filterNotNull()
    return variants.firstOrNull { it.id == managed?.variantId }
        ?: variants.firstOrNull { it.isDefault }
        ?: variants.firstOrNull()
}

/** Download progress in `0..1`, or null while the size is unknown. */
val ActiveInstall.fraction: Float?
    get() = if (bytesTotal > 0) (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f) else null

/** Whether `PAUSE` makes sense: the plugin is working or waiting on something other than the user. */
val ActiveInstall.canPause: Boolean
    get() = !isTerminal && status != InstallState.STATUS_PAUSED

/** Whether `RESUME` makes sense. */
val ActiveInstall.canResume: Boolean
    get() = status == InstallState.STATUS_PAUSED
