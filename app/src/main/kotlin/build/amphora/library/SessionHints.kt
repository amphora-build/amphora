package build.amphora.library

import java.util.Locale

/** Actionable OEM CPU frequency cap details extracted from a session log. */
data class CpuCapHint(val primePercent: Int, val scalingGhz: String, val maxGhz: String)

/** Extracts actionable details from session logs for end-of-session user hints. */
object SessionHints {
    private val importDllPattern =
        Regex("""err:module:import_dll\s+Library\s+([^\s(]+?\.dll)\b""", RegexOption.IGNORE_CASE)
    private val forwardedPattern =
        Regex(
            """err:module:find_forwarded_export\s+module not found for forward\s+'([^':]+?)(?:\.[^']*)?'""",
            RegexOption.IGNORE_CASE,
        )
    private val cpuCapSummaryPattern =
        Regex(
            """^amphora:\s+cpu-cap-summary:.*?\bprime=(\d+)%\s+primeKhz=(\d+)/(\d+)\s+oemCapped=true\b""",
        )

    /** Returns the first missing DLL name reported by Wine's loader, or null. */
    fun extractMissingDll(logText: String): String? {
        for (line in logText.lineSequence()) {
            importDllPattern.find(line)?.groupValues?.getOrNull(1)?.let { return it }
            forwardedPattern.find(line)?.groupValues?.getOrNull(1)?.let { name ->
                if (!name.equals("dbgcore", ignoreCase = true) && !name.equals("dbgcore.dll", ignoreCase = true)) {
                    return if (name.endsWith(".dll", ignoreCase = true)) name else "$name.dll"
                }
            }
        }
        return null
    }

    /**
     * Returns OEM CPU frequency-cap details when a cool session had its prime cluster
     * capped below 65% by the device's power/game-assistant policy, or null otherwise.
     */
    fun extractOemCpuCap(logText: String): CpuCapHint? {
        var matched: CpuCapHint? = null
        for (raw in logText.lineSequence()) {
            val line = raw.trimEnd('\r').trim()
            val m = cpuCapSummaryPattern.find(line) ?: continue
            val pct = m.groupValues[1].toIntOrNull() ?: continue
            val scalingKhz = m.groupValues[2].toLongOrNull() ?: continue
            val maxKhz = m.groupValues[3].toLongOrNull() ?: continue
            if (pct >= 65 || scalingKhz <= 0L || maxKhz <= 0L) continue
            matched =
                CpuCapHint(
                    primePercent = pct,
                    scalingGhz = String.format(Locale.US, "%.2f", scalingKhz / 1_000_000.0),
                    maxGhz = String.format(Locale.US, "%.2f", maxKhz / 1_000_000.0),
                )
        }
        return matched
    }
}
