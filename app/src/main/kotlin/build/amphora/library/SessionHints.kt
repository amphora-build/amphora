package build.amphora.library

/** Extracts actionable details from session logs for end-of-session user hints. */
object SessionHints {
    private val importDllPattern =
        Regex("""err:module:import_dll\s+Library\s+([^\s(]+?\.dll)\b""", RegexOption.IGNORE_CASE)
    private val forwardedPattern =
        Regex(
            """err:module:find_forwarded_export\s+module not found for forward\s+'([^':]+?)(?:\.[^']*)?'""",
            RegexOption.IGNORE_CASE,
        )

    /** Returns the first missing DLL name reported by Wine's loader, or null. */
    fun extractMissingDll(logText: String): String? {
        for (line in logText.lineSequence()) {
            importDllPattern.find(line)?.groupValues?.getOrNull(1)?.let { return it }
            forwardedPattern.find(line)?.groupValues?.getOrNull(1)?.let { name ->
                return if (name.endsWith(".dll", ignoreCase = true)) name else "$name.dll"
            }
        }
        return null
    }
}
