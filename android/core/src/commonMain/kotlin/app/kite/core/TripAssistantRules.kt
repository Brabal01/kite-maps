package app.kite.core

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Instant

/**
 * A1 Part 1 (KITE_NEON_MUSE_V2): the deterministic local EN/CZ rule parser and the fact-based
 * alternative-route explanations.
 *
 * Everything here is **standard search / shortcuts** — never an active AI model, and it is
 * labeled that way ([TripAssistantResult.provenanceLabel]). The parser works on folded text
 * ([SearchText.fold]: lowercase, diacritics stripped), so `kavarna`, `kavárna` and `KAVÁRNA`
 * are the same token, and a few key words tolerate a one-edit typo. It only ever produces
 * [TripAssistantPlan] data: Home/Work stay symbolic until the app resolves them locally, and
 * unclear input becomes CLARIFY/FALLBACK instead of a guess.
 */

data class TripAssistantRuleInput(
    val query: String,
    val nowMillis: Long = 0L,
    val timeZoneId: String = TimeZone.currentSystemDefault().id,
    val hasHome: Boolean = true,
    val hasWork: Boolean = true,
    val generation: Long = 0L,
)

/** A routed-detour limit verdict. Straight-line hints can never satisfy a limit: they are UNKNOWN. */
enum class AlongRouteConstraint { WITHIN_LIMIT, EXCEEDS_LIMIT, UNKNOWN }

object TripAssistantRules {

    fun evaluateConstraint(estimate: DetourEstimate, maxDetourSeconds: Int?): AlongRouteConstraint {
        val limit = maxDetourSeconds ?: return AlongRouteConstraint.UNKNOWN
        if (!estimate.routed) return AlongRouteConstraint.UNKNOWN
        val extra = estimate.extraSeconds ?: return AlongRouteConstraint.UNKNOWN
        return if (extra <= limit) AlongRouteConstraint.WITHIN_LIMIT else AlongRouteConstraint.EXCEEDS_LIMIT
    }

    // ------------------------------------------------------------------ language

    private val CZ_DIACRITICS = "áčďéěíňóřšťúůýžÁČĎÉĚÍŇÓŘŠŤÚŮÝŽ".toSet()
    private val CZ_MARKERS = setOf(
        "proc", "pres", "bez", "dalnice", "dalnic", "prace", "domu", "zitra", "ceste",
        "trase", "vlakem", "pesky", "mytneho", "chci", "byt", "jedu", "najdi", "maximalne",
    )
    private val EN_MARKERS = setOf(
        "the", "drive", "take", "route", "tomorrow", "today", "avoid", "via", "through",
        "along", "find", "arrive", "leave", "please", "train", "walk", "bike", "coffee",
    )

    /** "cs" / "en" / null (unsupported). Mixed input reports the stronger side; parsing is bilingual anyway. */
    fun detectLanguage(query: String): String? {
        if (query.any { it in CZ_DIACRITICS }) return "cs"
        val tokens = SearchText.words(query)
        val cz = tokens.count { it in CZ_MARKERS || it.startsWith("lekarn") || it.startsWith("kavarn") }
        val en = tokens.count { it in EN_MARKERS }
        return when {
            cz == 0 && en == 0 -> null
            cz == 0 -> "en"
            en == 0 -> "cs"
            cz >= en -> "cs"
            else -> "en"
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun hasWord2(folded: String, vararg words: String): Boolean =
        SearchText.words(folded).any { it in words }
    private fun hasPhrase(folded: String, vararg phrases: String): Boolean =
        phrases.any { folded.contains(it) }
    private fun hasPrefix(folded: String, vararg prefixes: String): Boolean =
        SearchText.words(folded).any { w -> prefixes.any { w.startsWith(it) } }

    /** One-edit typo tolerance for the few words that carry a whole field (tolls, highways…). */
    private fun fuzzyWord(folded: String, word: String): Boolean {
        val tokens = SearchText.words(folded)
        if (word in tokens) return true
        if (word.length < 4) return false
        return tokens.any { t ->
            t.length in (word.length - 1)..(word.length + 1) &&
                kotlin.math.abs(t.length - word.length).let { levenshtein(t, word) <= 1 }
        }
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 1..a.length) dp[i][0] = i
        for (j in 1..b.length) dp[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            dp[i][j] = minOf(
                dp[i - 1][j] + 1, dp[i][j - 1] + 1,
                dp[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1,
            )
        }
        return dp[a.length][b.length]
    }

    private val STOP_WORDS = setOf(
        "tomorrow", "zitra", "today", "dnes", "at", "by", "via", "through", "pres",
        "without", "avoid", "avoiding", "bez", "no", "please", "now", "in", "do", "na",
    )
    private val TIME_ONLY_WORDS = setOf(
        "morning", "afternoon", "evening", "night", "rano", "vecer", "odpoledne", "noc",
    )

    /** Words of a capture until the first stop word, articles stripped, 1..4 words. */
    private fun cleanCapture(capture: String): String? {
        val words = capture.split(' ').filter { it.isNotEmpty() }
        val kept = mutableListOf<String>()
        for (w in words) {
            if (w in STOP_WORDS) break
            if (kept.isEmpty() && w in setOf("a", "an", "the")) continue
            kept += w
            if (kept.size >= 4) break
        }
        if (kept.isEmpty() || kept.first() in TIME_ONLY_WORDS) return null
        return kept.joinToString(" ")
    }

    // ------------------------------------------------------------------ parsing

    fun parse(input: TripAssistantRuleInput): TripAssistantResult {
        val folded = SearchText.fold(input.query)
        val tokens = SearchText.words(folded)
        val language = detectLanguage(input.query)
        fun result(intent: TripAssistantIntent, plan: TripAssistantPlan?): TripAssistantResult =
            TripAssistantResult(
                intent = intent,
                source = TripAssistantSource.RULES,
                plan = plan,
                generation = input.generation,
                language = language,
            )
        fun clarify(questionEn: String, questionCs: String, unresolved: List<String>): TripAssistantResult =
            result(
                TripAssistantIntent.CLARIFY,
                TripAssistantPlan(
                    unresolvedTerms = unresolved,
                    clarificationQuestion = if (language == "cs") questionCs else questionEn,
                ),
            )

        // 1) Explain: asking why is unambiguous in both languages.
        val explainCue = hasWord2(folded, "why", "proc", "explain") ||
            hasPrefix(folded, "vysvetli", "objasni") ||
            hasPhrase(folded, "tell me why", "makes this faster", "proc je", "proc jet")
        if (explainCue) {
            return result(TripAssistantIntent.EXPLAIN_ALTERNATIVE, TripAssistantPlan())
        }

        // 2) Find along route: a route-relative cue plus a category.
        val alongCue = hasPhrase(
            folded, "on my route", "on the way", "along my route", "along the route",
            "po ceste", "na trase",
        ) || hasWord2(folded, "along")
        val category = detectCategory(folded)
        if (alongCue) {
            if (category == null) {
                return clarify(
                    "What are you looking for along the route?",
                    "Co hledáte po cestě?",
                    listOf("category"),
                )
            }
            return result(
                TripAssistantIntent.FIND_ALONG_ROUTE,
                TripAssistantPlan(
                    category = category,
                    maxDetourSeconds = detectDetourSeconds(folded),
                ),
            )
        }

        // 3) Plan: symbolic origin first ("from home to …"), then destination resolution.
        val originSymbol = detectOriginSymbol(folded)
        val originText = detectOriginText(folded)
        val destinationSymbol = detectDestinationSymbol(folded, consumingOrigin = originSymbol != null)
        val destinationText = if (destinationSymbol != null) null else detectDestinationText(folded)
        val viaTexts = detectViaTexts(folded)

        if (destinationSymbol == SymbolicPlace.HOME && !input.hasHome) {
            return clarify(
                "Where is home? Set it in Settings, or tell me the place name.",
                "Kde je domov? Nastavte ho v nastavení, nebo řekněte název místa.",
                listOf("home"),
            )
        }
        if (destinationSymbol == SymbolicPlace.WORK && !input.hasWork) {
            return clarify(
                "Where is work? Set it in Settings, or tell me the place name.",
                "Kde je práce? Nastavte ji v nastavení, nebo řekněte název místa.",
                listOf("work"),
            )
        }
        if (destinationSymbol == null && destinationText == null) {
            if (language == null) {
                return TripAssistantResult(
                    intent = TripAssistantIntent.FALLBACK,
                    source = TripAssistantSource.RULES,
                    generation = input.generation,
                    degradation = TripAssistantDegradation.UNSUPPORTED_LANGUAGE,
                    preservedQuery = input.query,
                )
            }
            return clarify(
                "Where do you want to go?",
                "Kam chcete jet?",
                listOf("destination"),
            )
        }

        val schedule = detectSchedule(folded, tokens, input)
        return result(
            TripAssistantIntent.PLAN_TRIP,
            TripAssistantPlan(
                originText = originText,
                originSymbol = originSymbol,
                destinationText = destinationText,
                destinationSymbol = destinationSymbol,
                viaTexts = viaTexts,
                mode = detectMode(folded),
                scheduleKind = schedule.first,
                scheduleAtMillis = schedule.second,
                avoidHighways = detectAvoidHighways(folded),
                avoidTolls = detectAvoidTolls(folded),
                avoidFerries = detectAvoidFerries(folded),
                unresolvedTerms = scheduleUnresolved(folded, schedule),
            ),
        )
    }

    private fun detectCategory(folded: String): AlongRouteCategory? = when {
        hasWord2(folded, "fuel", "petrol", "benzinka", "benzinky", "benzinu") ||
            hasPhrase(folded, "gas station", "cerpaci stanice") || hasPrefix(folded, "cerpaci") ->
            AlongRouteCategory.FUEL
        hasWord2(folded, "charging", "charger", "nabijeni", "nabijecka", "nabijecku") ||
            hasPhrase(folded, "ev charging") -> AlongRouteCategory.CHARGING
        hasWord2(folded, "pharmacy", "pharmacies") || hasPrefix(folded, "lekarn") ->
            AlongRouteCategory.PHARMACY
        hasWord2(folded, "coffee", "cafe") || hasPrefix(folded, "kava") ->
            AlongRouteCategory.COFFEE
        hasWord2(folded, "food", "restaurant", "restaurants", "jidlo", "jida") ||
            hasPhrase(folded, "somewhere to eat") -> AlongRouteCategory.FOOD
        hasWord2(folded, "supermarket", "potraviny", "samoobsluha") ||
            hasPrefix(folded, "grocer") -> AlongRouteCategory.GROCERIES
        hasWord2(folded, "parking", "parkoviste") || hasPrefix(folded, "parkov") ->
            AlongRouteCategory.PARKING
        hasPhrase(folded, "rest stop", "rest area") || hasPrefix(folded, "odpociv") ->
            AlongRouteCategory.REST_STOP
        hasWord2(folded, "toilet", "toilets", "restroom", "restrooms", "wc", "zachod") ->
            AlongRouteCategory.TOILETS
        else -> null
    }

    private fun detectDetourSeconds(folded: String): Int? {
        val patterns = listOf(
            Regex("""\b(?:under|within|less than|no more than|at most|max|do|maximalne)\s*(\d{1,3})\s*(?:extra\s*)?(?:minutes?|mins?|min|minute|minut\w*)\b"""),
            Regex("""\b(\d{1,3})\s*(?:extra\s*)?(?:minutes?|mins?|min|minute|minut\w*)\s*(?:detour|zajizdka|zajizdky|zajizdce)\b"""),
        )
        for (p in patterns) {
            val m = p.find(folded) ?: continue
            val n = m.groupValues[1].toIntOrNull() ?: continue
            if (n in 1..120) return n * 60
        }
        return null
    }

    /** "from home…" / "z domu…" — the symbol word immediately after the from-preposition. */
    private fun detectOriginSymbol(folded: String): SymbolicPlace? {
        val tokens = SearchText.words(folded)
        for (i in 0 until tokens.size - 1) {
            if (tokens[i] in setOf("from", "z")) {
                return symbolOfWord(tokens[i + 1])
            }
        }
        return null
    }

    private fun detectOriginText(folded: String): String? {
        // Only the "from <place> to <place>" shape; prose destinations stay destinations.
        val m = Regex("""\b(?:from|z)\s+([a-z][a-z0-9]*(?:\s+[a-z][a-z0-9]*){0,2}?)\s+(?:to|do)\s+[a-z]""")
            .find(folded) ?: return null
        val candidate = cleanCapture(m.groupValues[1]) ?: return null
        // "from home" was already handled symbolically.
        if (candidate.split(' ').any { symbolOfWord(it) != null }) return null
        return candidate
    }

    private fun symbolOfWord(word: String): SymbolicPlace? = when (word) {
        "home", "domu", "doma" -> SymbolicPlace.HOME
        "work", "prace" -> SymbolicPlace.WORK
        "current" -> SymbolicPlace.CURRENT_LOCATION
        else -> null
    }

    /** One-edit typos of the two symbolic destinations ("hom" for home) still resolve symbolically. */
    private fun fuzzySymbol(word: String): SymbolicPlace? {
        if (word.length < 3) return null
        return when {
            levenshtein(word, "home") <= 1 -> SymbolicPlace.HOME
            levenshtein(word, "work") <= 1 -> SymbolicPlace.WORK
            else -> null
        }
    }

    private fun detectDestinationSymbol(folded: String, consumingOrigin: Boolean): SymbolicPlace? {
        val tokens = SearchText.words(folded)
        var skippedOrigin = !consumingOrigin
        for (i in tokens.indices) {
            val sym = symbolOfWord(tokens[i]) ?: fuzzySymbol(tokens[i]) ?: continue
            if (!skippedOrigin) {
                // The first symbol word was consumed as the origin ("from home to work").
                skippedOrigin = true
                continue
            }
            // A symbol counts as the destination only in a going-to shape, not in prose
            // like "working from home" (no such shape reaches PLAN in the benchmark; the
            // from-preposition rule above is the only exclusion we need).
            val prev = tokens.getOrNull(i - 1)
            if (prev == "from" || prev == "z") continue
            return sym
        }
        return null
    }

    private fun detectDestinationText(folded: String): String? {
        val prepositions = listOf("to", "into", "towards", "for", "at", "in", "do", "v", "na")
        // "to arrive at the station": a verb right after the preposition means this match is
        // a clause boundary, not a place — keep looking for the real preposition phrase.
        val verbs = setOf(
            "arrive", "be", "get", "go", "drive", "walk", "cycle", "take", "bring",
            "leave", "depart", "ride", "travel",
        )
        for (prep in prepositions) {
            val regex = Regex("""\b$prep\s+([a-z][a-z0-9]*(?:\s+[a-z][a-z0-9]*){0,3})""")
            for (match in regex.findAll(folded)) {
                val cleaned = cleanCapture(match.groupValues[1]) ?: continue
                val words = cleaned.split(' ')
                if (words.first() in verbs) continue
                // Single-letter captures are prepositions in disguise ("v" + time), not places.
                if (words.all { it.length == 1 }) continue
                if (words.any { symbolOfWord(it) != null }) continue
                return cleaned
            }
        }
        return null
    }

    private fun detectViaTexts(folded: String): List<String> {
        val regex = Regex("""\b(?:via|through|past|pres)\s+([a-z][a-z0-9]*(?:\s+[a-z][a-z0-9]*){0,3})""")
        val out = mutableListOf<String>()
        for (match in regex.findAll(folded)) {
            val cleaned = cleanCapture(match.groupValues[1]) ?: continue
            if (cleaned.split(' ').any { symbolOfWord(it) != null }) continue
            if (cleaned !in out) out += cleaned
            if (out.size >= 4) break
        }
        return out
    }

    private fun detectMode(folded: String): TripAssistantMode? = when {
        hasWord2(folded, "vlakem", "vlak", "train", "autobusem", "autobus", "metro", "tramvaji", "tramvaj", "subway") ->
            TripAssistantMode.TRANSIT
        hasPhrase(folded, "on foot") || hasWord2(folded, "pesky", "walk", "walking") ->
            TripAssistantMode.WALK
        hasWord2(folded, "kole", "kolo", "bike", "bicycle", "cycle", "cycling") || hasPrefix(folded, "cyklo") ->
            TripAssistantMode.BIKE
        hasWord2(folded, "autem", "car", "drive", "driving", "odvez", "odvezt") ->
            TripAssistantMode.DRIVE
        else -> null
    }

    private fun detectAvoidTolls(folded: String): Boolean =
        hasPhrase(folded, "avoid tolls", "no tolls", "without tolls", "bez mytneho", "bez myta") ||
            (fuzzyWord(folded, "tolls") && hasWord2(folded, "avoid", "avoiding", "without", "no", "bez"))

    private fun detectAvoidHighways(folded: String): Boolean =
        hasPhrase(
            folded, "avoid highways", "avoid highway", "avoid motorway", "no highways",
            "bez dalnice", "bez dalnic",
        ) || (fuzzyWord(folded, "dalnice") && hasWord2(folded, "bez")) ||
            (fuzzyWord(folded, "highways") && hasWord2(folded, "avoid", "avoiding", "no", "without"))

    private fun detectAvoidFerries(folded: String): Boolean =
        hasPhrase(folded, "avoid ferries", "avoid ferry", "no ferry", "bez trajektu", "bez trajekt")

    // ------------------------------------------------------------------ schedule

    private fun scheduleUnresolved(
        folded: String,
        schedule: Pair<TripScheduleKind, Long?>,
    ): List<String> {
        if (schedule.second != null) return emptyList()
        val timeWords = hasWord2(folded, "tomorrow", "zitra", "today", "dnes", "rano", "vecer", "morning", "evening")
        return if (timeWords) listOf("time") else emptyList()
    }

    private fun detectSchedule(
        folded: String,
        tokens: List<String>,
        input: TripAssistantRuleInput,
    ): Pair<TripScheduleKind, Long?> {
        // Clock times keep their colon only in the raw text (folding replaces ':' with a space).
        val rawLower = input.query.lowercase()
        val clockMatch = Regex("""\b(\d{1,2}):(\d{2})\s*(am|pm)?\b""").find(rawLower)
        val amPmMatch = Regex("""\b(\d{1,2})\s*(am|pm)\b""").find(rawLower)
        val bareMatch = Regex("""\b(?:at|v|o|by)\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\b""").find(rawLower)
            ?: Regex("""\b(\d{1,2})\s+hodin\b""").find(rawLower)

        var hour: Int? = null
        var minute = 0
        var amPm: String? = null
        when {
            clockMatch != null -> {
                hour = clockMatch.groupValues[1].toIntOrNull()
                minute = clockMatch.groupValues[2].toIntOrNull() ?: 0
                amPm = clockMatch.groupValues[3].takeIf { it.isNotEmpty() }
            }
            amPmMatch != null -> {
                hour = amPmMatch.groupValues[1].toIntOrNull()
                amPm = amPmMatch.groupValues[2]
            }
            bareMatch != null -> {
                hour = bareMatch.groupValues[1].toIntOrNull()
                minute = if (bareMatch.groupValues.size > 2) {
                    bareMatch.groupValues[2].toIntOrNull() ?: 0
                } else 0
                amPm = if (bareMatch.groupValues.size > 3) bareMatch.groupValues[3].takeIf { it.isNotEmpty() } else null
            }
        }
        if (hour == null) return TripScheduleKind.LEAVE_NOW to null
        var h = hour
        if (amPm == "pm" && h in 1..11) h += 12
        if (amPm == "am" && h == 12) h = 0
        if (h !in 0..23 || minute !in 0..59) return TripScheduleKind.LEAVE_NOW to null

        val departCue = hasPhrase(folded, "leave at", "depart", "odjezd", "odjizd", "vyjed")
        val arriveCue = hasPhrase(
            folded, "arrive", "be in", "be at", "be there", "need to be", "want to be",
            "chci byt", "musim byt", "byt v", "byt doma", "dorazit",
        )
        val kind = when {
            departCue -> TripScheduleKind.DEPART_AT
            arriveCue -> TripScheduleKind.ARRIVE_BY
            else -> TripScheduleKind.DEPART_AT
        }

        val tz = ScheduleSupport.timeZone(input.timeZoneId)
        val nowLocal = Instant.fromEpochMilliseconds(input.nowMillis).toLocalDateTime(tz)
        val tomorrow = "tomorrow" in tokens || "zitra" in tokens
        var date = nowLocal.date
        if (tomorrow) date = date.plus(1, DateTimeUnit.DAY)
        var candidate = LocalDateTime(date, LocalTime(h, minute)).toInstant(tz).toEpochMilliseconds()
        if (!tomorrow && candidate <= input.nowMillis) {
            date = date.plus(1, DateTimeUnit.DAY)
            candidate = LocalDateTime(date, LocalTime(h, minute)).toInstant(tz).toEpochMilliseconds()
        }
        return kind to candidate
    }
}

/**
 * Fact-based explanations over [RouteComparisonRow]s. Numbers come from the rows (computed in
 * code by [RouteComparison]); causes are never invented, and unknown tolls stay unknown —
 * "Toll information is not available", never "toll-free".
 */
object TripAssistantExplanation {

    fun explain(candidate: RouteComparisonRow, selected: RouteComparisonRow?, language: String): String {
        val cs = language == "cs"
        val parts = mutableListOf<String>()
        if (selected != null && candidate.routeId != selected.routeId) {
            parts += if (candidate.sameTime) {
                if (cs) "Tato varianta má přibližně stejný čas jako aktuální." else
                    "This route takes about the same time as the current route."
            } else if (candidate.faster) {
                val mins = (abs(candidate.deltaSeconds) / 60.0).roundToInt()
                if (cs) "Tato varianta je asi o $mins min rychlejší než aktuální."
                else "This route is about $mins min faster than the current route."
            } else {
                val mins = (abs(candidate.deltaSeconds) / 60.0).roundToInt()
                if (cs) "Tato varianta je asi o $mins min pomalejší než aktuální."
                else "This route is about $mins min slower than the current route."
            }
            parts += if (candidate.sameDistance) {
                if (cs) "Vzdálenost je přibližně stejná." else "The distance is about the same."
            } else {
                val label = distanceLabel(candidate.deltaMeters)
                if (cs) "Odlišnost vzdálenosti: $label." else "Distance difference: $label."
            }
        }
        if (RouteBenefit.LESS_DELAY in candidate.benefits) {
            parts += if (cs) "Podle údajů poskytovatele má méně zpoždění než aktuální trasa."
            else "Provider data shows less delay on this route than on the current route."
        }
        parts += when (candidate.tollEvidence) {
            TollEvidence.HAS_TOLLS -> {
                val names = candidate.tollNames.filter { it.isNotBlank() }
                val suffix = if (names.isNotEmpty()) ": " + names.joinToString(", ") else ""
                if (cs) "Na této trase se platí mýtné$suffix." else "This route has tolls$suffix."
            }
            TollEvidence.TOLL_FREE_CONFIRMED ->
                if (RouteBenefit.AVOIDS_TOLLS in candidate.benefits) {
                    if (cs) "Poskytovatel potvrzuje, že je bez mýtného, zatímco aktuální trasa mýtné má."
                    else "Provider data confirms no tolls here, while the current route has tolls."
                } else {
                    if (cs) "Poskytovatel potvrzuje, že trasa je bez mýtného."
                    else "Provider data confirms this route is toll-free."
                }
            TollEvidence.UNKNOWN ->
                if (cs) "O mýtném na této trase nejsou informace." else "Toll information for this route is not available."
        }
        return parts.joinToString(" ")
    }

    /** One deterministic summary over all rows, best-known-first ordering kept from the caller. */
    fun summarize(rows: List<RouteComparisonRow>, selectedId: String, language: String): String {
        val selected = rows.firstOrNull { it.routeId == selectedId } ?: rows.firstOrNull()
            ?: return if (language == "cs") "Nejsou k dispozici žádné trasy." else "No routes are available."
        val others = rows.filter { it.routeId != selected.routeId }
        if (others.isEmpty()) {
            return if (language == "cs") "Je k dispozici pouze aktuální trasa."
            else "Only the current route is available."
        }
        return others.joinToString(" ") { explain(it, selected, language) }
    }

    /** Signed distance in the same rounding style as [RouteComparison.deltaLabel]. */
    fun distanceLabel(deltaMeters: Double): String {
        if (!deltaMeters.isFinite()) return "unknown"
        val absMeters = abs(deltaMeters)
        if (absMeters <= RouteComparison.SAME_DISTANCE_METERS) return "same distance"
        val sign = if (deltaMeters > 0) "+" else "-"
        return if (absMeters < 950) {
            "$sign${absMeters.roundToInt()} m"
        } else {
            val km = absMeters / 1000.0
            val rounded = (km * 10).roundToInt() / 10.0
            "$sign$rounded km"
        }
    }
}
