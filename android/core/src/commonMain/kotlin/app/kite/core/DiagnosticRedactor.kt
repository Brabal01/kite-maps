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
    }.map { it.trim() }.filter { it.length >= 2 }.distinctBy { foldAccents(it.lowercase()) }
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
    private val isoDate = Regex("""^\d{4}-\d{2}-\d{2}$""")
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
        text = phone.replace(text) { m ->
            val value = m.value
            // ISO dates and short counters are not phone numbers/identifiers.
            if (isoDate.matches(value) || value.count { it.isDigit() } < 9) value else "[REDACTED_ID]"
        }
        text = text.replace(tripLine) { "[REDACTED_TRIP]" }
        for (name in context.allStrings()) text = replaceAccentAware(text, name)
        return text
    }

    private class FoldedText(
        val folded: String,
        /** For each folded UTF-16 char, its inclusive start in the original text. */
        val origStart: IntArray,
        /** For each folded UTF-16 char, its exclusive end in the original text. */
        val origEnd: IntArray,
    )

    private fun foldWithMap(text: String): FoldedText {
        val sb = StringBuilder()
        val starts = ArrayList<Int>()
        val ends = ArrayList<Int>()
        var i = 0
        while (i < text.length) {
            val start = i
            var end = i + 1
            while (end < text.length && isCombiningMark(text[end])) end++
            val cluster = text.substring(start, end)
            val folded = foldAccents(cluster.lowercase())
            for (c in folded) {
                sb.append(c)
                starts += start
                ends += end
            }
            i = end
        }
        return FoldedText(sb.toString(), starts.toIntArray(), ends.toIntArray())
    }

    private fun isCombiningMark(c: Char): Boolean =
        c in '\u0300'..'\u036F' || c in '\u1AB0'..'\u1AFF' || c in '\u1DC0'..'\u1DFF' ||
            c in '\u20D0'..'\u20FF' || c in '\uFE20'..'\uFE2F'

    /**
     * Case- and accent-insensitive whole-word replacement. The per-character folded->original
     * index map keeps slices exact even when lowercasing/folding expands or contracts text.
     */
    private fun replaceAccentAware(text: String, needle: String): String {
        val foldedNeedle = foldAccents(needle.lowercase())
        if (foldedNeedle.isEmpty() || needle.length < 2) return text
        val hay = foldWithMap(text)
        if (hay.folded.isEmpty()) return text
        val ranges = mutableListOf<IntRange>()
        var from = 0
        while (from <= hay.folded.length - foldedNeedle.length) {
            val at = hay.folded.indexOf(foldedNeedle, from)
            if (at < 0) break
            val endIdx = at + foldedNeedle.length - 1
            val origStart = hay.origStart[at]
            val origEnd = hay.origEnd[endIdx]
            val before = text.getOrNull(origStart - 1)
            val after = text.getOrNull(origEnd)
            val boundaryStart = before == null || !before.isLetterOrDigit()
            val boundaryEnd = after == null || !after.isLetterOrDigit()
            if (boundaryStart && boundaryEnd) {
                ranges += origStart until origEnd
                from = at + foldedNeedle.length
            } else {
                from = at + 1
            }
        }
        if (ranges.isEmpty()) return text
        var out = text
        for (range in ranges.asReversed()) {
            out = out.replaceRange(range.first, range.last + 1, "[REDACTED_PLACE]")
        }
        return out
    }
}
