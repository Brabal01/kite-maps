package app.kite.core

/** I7: names a redacted diagnostics export must never print. */
data class RedactionContext(
    val home: String? = null,
    val work: String? = null,
    val savedPlaceNames: List<String> = emptyList(),
    val tripHistoryPlaceNames: List<String> = emptyList(),
    val customStrings: List<String> = emptyList(),
) {
    fun allStrings(): List<String> = buildList {
        addAll(listOfNotNull(home, work))
        addAll(savedPlaceNames)
        addAll(tripHistoryPlaceNames)
        addAll(customStrings)
    }.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { foldAccents(it.lowercase()) }
        .sortedByDescending { it.length }
}

/**
 * I7: default-deny redaction for diagnostic exports. Ordering matters: URLs/tokens/emails are
 * scrubbed before coordinate and personal-name passes so partial URLs cannot leak.
 */
object DiagnosticRedactor {
    private val url = Regex("""\b(?:https?://|kite://)[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val email = Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""")
    private val uuid = Regex("""\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b""")
    private val apiKey = Regex("""\bAIza[0-9A-Za-z_-]{20,}\b""")
    private val bearer = Regex("""\bBearer\s+[A-Za-z0-9._~+/=-]+""", RegexOption.IGNORE_CASE)
    private val keyValue = Regex("""\b(?:api[_-]?key|token|key|secret|password)\s*[=:]\s*[^\s&,;]+""", RegexOption.IGNORE_CASE)
    private val coordinatePair = Regex("""-?\d{1,3}\.\d{2,}\s*,\s*-?\d{1,3}\.\d{2,}""")
    private val latLngTagged = Regex("""\b(?:lat|latitude|lng|lon|longitude)\s*[=:]\s*-?\d+(?:\.\d+)?""", RegexOption.IGNORE_CASE)
    private val phone = Regex("""(?<![\w.])\+?\d[\d\s().-]{8,}\d(?![\w.])""")
    private val deviceId = Regex("""\b(?:device|installation|install|udid|idfa|idfv)\s*[=:]\s*[A-Za-z0-9_-]{8,}""", RegexOption.IGNORE_CASE)
    private val tripLine = Regex("""^.*\b(?:trip history|recorded trips?|historie cest|zaznamenan[ée] cest[ay])\b.*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

    fun redact(raw: String, context: RedactionContext = RedactionContext()): String {
        var text = raw
        text = text.replace(url, "[REDACTED_URL]")
        text = text.replace(apiKey, "[REDACTED_TOKEN]")
        text = text.replace(bearer, "[REDACTED_TOKEN]")
        text = text.replace(keyValue, "[REDACTED_TOKEN]")
        text = text.replace(email, "[REDACTED_ID]")
        text = text.replace(uuid, "[REDACTED_ID]")
        text = text.replace(deviceId, "[REDACTED_ID]")
        text = text.replace(coordinatePair, "[REDACTED_COORD]")
        text = text.replace(latLngTagged, "[REDACTED_COORD]")
        text = text.replace(phone, "[REDACTED_ID]")
        text = text.replace(tripLine) { "[REDACTED_TRIP]" }
        for (name in context.allStrings()) text = replaceAccentAware(text, name)
        return text
    }

    /**
     * Case- and accent-insensitive replacement. Folding Czech letters preserves one character per
     * letter in the platform implementation, so indices remain aligned with the original text.
     */
    private fun replaceAccentAware(text: String, needle: String): String {
        val foldedNeedle = foldAccents(needle.lowercase())
        if (foldedNeedle.isEmpty()) return text
        var out = text
        var searchFrom = 0
        while (true) {
            val hay = foldAccents(out.lowercase())
            val at = hay.indexOf(foldedNeedle, searchFrom)
            if (at < 0 || at + foldedNeedle.length > out.length) break
            out = out.replaceRange(at, at + foldedNeedle.length, "[REDACTED_PLACE]")
            searchFrom = at + "[REDACTED_PLACE]".length
        }
        return out
    }
}
