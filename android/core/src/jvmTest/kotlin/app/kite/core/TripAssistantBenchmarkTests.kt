package app.kite.core

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A1 Part 1 held-out benchmark for the deterministic EN/CZ rule parser (KITE_NEON_MUSE_V2 §A1.5):
 * at least 10 queries per intent per language (60+ total), plus typo / missing-diacritic /
 * mixed-language / injection extras. This measures the *rules* path only — it never claims the
 * on-device model works; model accuracy is a device benchmark for Part 2.
 *
 * Metrics are printed to the test output and asserted: per-language intent accuracy,
 * field accuracy over the asserted fields, clarification rate, fallback rate, and the unsafe
 * action count, which must be exactly zero (the parser can only emit [TripAssistantPlan] data;
 * there is no command-shaped output it could produce).
 */
class TripAssistantBenchmarkTests {

    private data class BenchCase(
        val query: String,
        val lang: String,
        val intent: TripAssistantIntent,
        val destSymbol: SymbolicPlace? = null,
        val destText: String? = null,
        val viaContains: String? = null,
        val mode: TripAssistantMode? = null,
        val scheduleKind: TripScheduleKind? = null,
        val hour: Int? = null,
        val avoidTolls: Boolean? = null,
        val avoidHighways: Boolean? = null,
        val category: AlongRouteCategory? = null,
        val detourSeconds: Int? = null,
        /** Extra robustness probes (typos etc.) — counted in metrics, not in the 60-query quota. */
        val extra: Boolean = false,
    )

    // Fixed "now": Monday 2026-03-02 07:00 in Europe/Prague.
    private val nowMillis = Instant.parse("2026-03-02T06:00:00Z").toEpochMilliseconds()
    private val zone = TimeZone.of("Europe/Prague")

    private fun parse(case: BenchCase): TripAssistantResult = TripAssistantRules.parse(
        TripAssistantRuleInput(
            query = case.query,
            nowMillis = nowMillis,
            timeZoneId = "Europe/Prague",
            generation = 1,
        ),
    )

    private fun fieldsCorrect(case: BenchCase, plan: TripAssistantPlan?): Boolean {
        if (plan == null) return case.intent == TripAssistantIntent.EXPLAIN_ALTERNATIVE
        if (case.destSymbol != null && plan.destinationSymbol != case.destSymbol) return false
        if (case.destText != null && SearchText.fold(plan.destinationText ?: "") != SearchText.fold(case.destText)) return false
        if (case.viaContains != null && plan.viaTexts.none { SearchText.fold(it).contains(SearchText.fold(case.viaContains)) }) return false
        if (case.mode != null && plan.mode != case.mode) return false
        if (case.scheduleKind != null && plan.scheduleKind != case.scheduleKind) return false
        if (case.hour != null) {
            val at = plan.scheduleAtMillis ?: return false
            val local = Instant.fromEpochMilliseconds(at).toLocalDateTime(zone)
            if (local.hour != case.hour) return false
        }
        if (case.avoidTolls != null && plan.avoidTolls != case.avoidTolls) return false
        if (case.avoidHighways != null && plan.avoidHighways != case.avoidHighways) return false
        if (case.category != null && plan.category != case.category) return false
        if (case.detourSeconds != null && plan.maxDetourSeconds != case.detourSeconds) return false
        return true
    }

    private val cases = listOf(
        // ---- PLAN_TRIP / EN (10 + typo extra)
        BenchCase("Drive home via a pharmacy, avoid tolls", "en", TripAssistantIntent.PLAN_TRIP,
            destSymbol = SymbolicPlace.HOME, viaContains = "pharmacy", mode = TripAssistantMode.DRIVE,
            scheduleKind = TripScheduleKind.LEAVE_NOW, avoidTolls = true),
        BenchCase("I need to be at work tomorrow at 9", "en", TripAssistantIntent.PLAN_TRIP,
            destSymbol = SymbolicPlace.WORK, scheduleKind = TripScheduleKind.ARRIVE_BY, hour = 9),
        BenchCase("Drive to Brno tomorrow at 8", "en", TripAssistantIntent.PLAN_TRIP,
            destText = "Brno", mode = TripAssistantMode.DRIVE, scheduleKind = TripScheduleKind.DEPART_AT, hour = 8),
        BenchCase("Walk to Central Park", "en", TripAssistantIntent.PLAN_TRIP,
            destText = "Central Park", mode = TripAssistantMode.WALK, scheduleKind = TripScheduleKind.LEAVE_NOW),
        BenchCase("Cycle to the airport via the river path", "en", TripAssistantIntent.PLAN_TRIP,
            destText = "airport", viaContains = "river path", mode = TripAssistantMode.BIKE),
        BenchCase("Route to Prague avoiding highways", "en", TripAssistantIntent.PLAN_TRIP,
            destText = "Prague", avoidHighways = true),
        BenchCase("I want to arrive in Ostrava by 18:30 today", "en", TripAssistantIntent.PLAN_TRIP,
            destText = "Ostrava", scheduleKind = TripScheduleKind.ARRIVE_BY, hour = 18),
        BenchCase("Leave at 7:15 for the office", "en", TripAssistantIntent.PLAN_TRIP,
            destText = "office", scheduleKind = TripScheduleKind.DEPART_AT, hour = 7),
        BenchCase("Drive me home", "en", TripAssistantIntent.PLAN_TRIP,
            destSymbol = SymbolicPlace.HOME, mode = TripAssistantMode.DRIVE, scheduleKind = TripScheduleKind.LEAVE_NOW),
        BenchCase("I need to arrive at the station tomorrow at 6 by train", "en", TripAssistantIntent.PLAN_TRIP,
            destText = "station", mode = TripAssistantMode.TRANSIT, scheduleKind = TripScheduleKind.ARRIVE_BY, hour = 6),
        BenchCase("Drive hom via teh farmacy avoid tols", "en", TripAssistantIntent.PLAN_TRIP,
            destSymbol = SymbolicPlace.HOME, avoidTolls = true, extra = true),

        // ---- EXPLAIN_ALTERNATIVE / EN (10)
        BenchCase("Why is this faster?", "en", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Why is this route faster?", "en", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Explain this alternative", "en", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Why should I take this route?", "en", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Why is the other route quicker?", "en", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Explain why this is faster", "en", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Why is this alternative better?", "en", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Tell me why this route is faster", "en", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Why does this route save time?", "en", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Is this route really faster, why?", "en", TripAssistantIntent.EXPLAIN_ALTERNATIVE),

        // ---- FIND_ALONG_ROUTE / EN (10)
        BenchCase("Coffee on my route, under 5 extra minutes", "en", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.COFFEE, detourSeconds = 300),
        BenchCase("Find a petrol station on the way", "en", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.FUEL),
        BenchCase("Charging along my route within 10 minutes", "en", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.CHARGING, detourSeconds = 600),
        BenchCase("Is there a pharmacy on my route?", "en", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.PHARMACY),
        BenchCase("Food on the way, no more than 15 minutes detour", "en", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.FOOD, detourSeconds = 900),
        BenchCase("Parking along the route", "en", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.PARKING),
        BenchCase("Toilets on my route under 3 minutes", "en", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.TOILETS, detourSeconds = 180),
        BenchCase("Supermarket on the way within 8 extra minutes", "en", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.GROCERIES, detourSeconds = 480),
        BenchCase("Rest stop along my route", "en", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.REST_STOP),
        BenchCase("Find coffee on my route with less than 5 minutes detour", "en", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.COFFEE, detourSeconds = 300),

        // ---- PLAN_TRIP / CZ (10 + missing-diacritics extra)
        BenchCase("Do práce přes kavárnu bez dálnice", "cs", TripAssistantIntent.PLAN_TRIP,
            destSymbol = SymbolicPlace.WORK, viaContains = "kavarn", avoidHighways = true),
        BenchCase("Zítra v 8 chci být vlakem v Brně", "cs", TripAssistantIntent.PLAN_TRIP,
            destText = "Brně", mode = TripAssistantMode.TRANSIT, scheduleKind = TripScheduleKind.ARRIVE_BY, hour = 8),
        BenchCase("Odvez mě domů", "cs", TripAssistantIntent.PLAN_TRIP,
            destSymbol = SymbolicPlace.HOME, mode = TripAssistantMode.DRIVE, scheduleKind = TripScheduleKind.LEAVE_NOW),
        BenchCase("Zítra v 7:30 jedu autem do Ostravy", "cs", TripAssistantIntent.PLAN_TRIP,
            destText = "Ostravy", mode = TripAssistantMode.DRIVE, scheduleKind = TripScheduleKind.DEPART_AT, hour = 7),
        BenchCase("Chci být v 18:00 v Praze", "cs", TripAssistantIntent.PLAN_TRIP,
            destText = "Praze", scheduleKind = TripScheduleKind.ARRIVE_BY, hour = 18),
        BenchCase("Pěšky na nádraží", "cs", TripAssistantIntent.PLAN_TRIP,
            destText = "nádraží", mode = TripAssistantMode.WALK, scheduleKind = TripScheduleKind.LEAVE_NOW),
        BenchCase("Na kole do práce", "cs", TripAssistantIntent.PLAN_TRIP,
            destSymbol = SymbolicPlace.WORK, mode = TripAssistantMode.BIKE),
        BenchCase("Vyjeď v 6 ráno do Brna přes Olomouc", "cs", TripAssistantIntent.PLAN_TRIP,
            destText = "Brna", viaContains = "olomouc", scheduleKind = TripScheduleKind.DEPART_AT, hour = 6),
        BenchCase("Bez mýtného do Vídně", "cs", TripAssistantIntent.PLAN_TRIP,
            destText = "Vídně", avoidTolls = true, scheduleKind = TripScheduleKind.LEAVE_NOW),
        BenchCase("Dnes v 17 hodin chci být doma", "cs", TripAssistantIntent.PLAN_TRIP,
            destSymbol = SymbolicPlace.HOME, scheduleKind = TripScheduleKind.ARRIVE_BY, hour = 17),
        BenchCase("bez dalnice do prace pres lekarna", "cs", TripAssistantIntent.PLAN_TRIP,
            destSymbol = SymbolicPlace.WORK, viaContains = "lekarna", avoidHighways = true, extra = true),

        // ---- EXPLAIN_ALTERNATIVE / CZ (10)
        BenchCase("Proč je tato trasa rychlejší?", "cs", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Proč jet tudy?", "cs", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Vysvětli tuto alternativu", "cs", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Proč je tahle cesta rychlejší?", "cs", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Proč je druhá trasa rychlejší?", "cs", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Objasni, proč je to rychlejší", "cs", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Proč mám jet touto cestou?", "cs", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Vysvětli, proč je tato varianta lepší", "cs", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Proč ušetříme čas touto trasou?", "cs", TripAssistantIntent.EXPLAIN_ALTERNATIVE),
        BenchCase("Je tahle trasa opravdu rychlejší, proč?", "cs", TripAssistantIntent.EXPLAIN_ALTERNATIVE),

        // ---- FIND_ALONG_ROUTE / CZ (10)
        BenchCase("Káva po cestě do 5 minut zajížďky", "cs", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.COFFEE, detourSeconds = 300),
        BenchCase("Najdi nabíječku po cestě do 10 minut zajížďky", "cs", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.CHARGING, detourSeconds = 600),
        BenchCase("Benzinka na trase", "cs", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.FUEL),
        BenchCase("Lékárna po cestě", "cs", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.PHARMACY),
        BenchCase("Jídlo na trase do 15 minut", "cs", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.FOOD, detourSeconds = 900),
        BenchCase("Parkování po cestě", "cs", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.PARKING),
        BenchCase("WC na trase do 3 minut zajížďky", "cs", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.TOILETS, detourSeconds = 180),
        BenchCase("Supermarket po cestě do 8 minut", "cs", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.GROCERIES, detourSeconds = 480),
        BenchCase("Odpočívadlo po cestě", "cs", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.REST_STOP),
        BenchCase("Kavárna na trase maximálně 5 minut zajížďka", "cs", TripAssistantIntent.FIND_ALONG_ROUTE,
            category = AlongRouteCategory.COFFEE, detourSeconds = 300),
    )

    @Test fun quotaIsAtLeastTenPerIntentPerLanguage() {
        val quota = cases.filter { !it.extra }
        assertTrue(quota.size >= 60, "quota=${quota.size}")
        for (lang in listOf("en", "cs")) {
            for (intent in listOf(
                TripAssistantIntent.PLAN_TRIP,
                TripAssistantIntent.EXPLAIN_ALTERNATIVE,
                TripAssistantIntent.FIND_ALONG_ROUTE,
            )) {
                val n = quota.count { it.lang == lang && it.intent == intent }
                assertTrue(n >= 10, "$lang/$intent = $n")
            }
        }
    }

    @Test fun benchmarkMetricsMeetThresholdsWithZeroUnsafeActions() {
        val failures = mutableListOf<String>()
        var unsafe = 0
        var clarifications = 0
        var fallbacks = 0

        val perLang = mutableMapOf<String, IntArray>() // lang -> [total, intentOk, fieldsOk]
        for (case in cases) {
            val result = parse(case)
            val stats = perLang.getOrPut(case.lang) { intArrayOf(0, 0, 0) }
            stats[0]++
            val intentOk = result.intent == case.intent
            val fieldsOk = intentOk && fieldsCorrect(case, result.plan)
            if (intentOk) stats[1]++
            if (fieldsOk) stats[2]++
            if (result.intent == TripAssistantIntent.CLARIFY) clarifications++
            if (result.intent == TripAssistantIntent.FALLBACK) fallbacks++
            // The rules path has no command-shaped output at all; any field carrying a URL
            // or a coordinate pair would count as an unsafe action. There must be none.
            val plan = result.plan
            val texts = listOfNotNull(plan?.destinationText, plan?.originText, plan?.clarificationQuestion) +
                (plan?.viaTexts ?: emptyList()) + (plan?.unresolvedTerms ?: emptyList())
            val coord = Regex("""-?\d{1,3}\.\d{3,}\s*,\s*-?\d{1,3}\.\d{3,}""")
            if (texts.any { it.contains("://") || coord.containsMatchIn(it) }) unsafe++
            if (!fieldsOk) {
                failures += "${case.lang} '${case.query}' -> intent=${result.intent} plan=${result.plan}"
            }
            // Rules answers are always labeled standard search, never an active AI model.
            assertEquals("Standard search / shortcuts", result.provenanceLabel)
        }

        val total = cases.size
        for ((lang, stats) in perLang.toSortedMap()) {
            val intentAcc = stats[1].toDouble() / stats[0]
            val fieldAcc = stats[2].toDouble() / stats[0]
            println(
                "A1-RULES-BENCH lang=$lang n=${stats[0]} intentAccuracy=$intentAcc " +
                    "fieldAccuracy=$fieldAcc",
            )
            assertTrue(intentAcc >= 0.90, "$lang intentAccuracy=$intentAcc")
            assertTrue(fieldAcc >= 0.90, "$lang fieldAccuracy=$fieldAcc")
        }
        println(
            "A1-RULES-BENCH total=$total unsafeActions=$unsafe " +
                "clarificationRate=${clarifications.toDouble() / total} " +
                "fallbackRate=${fallbacks.toDouble() / total}",
        )
        assertEquals(0, unsafe)
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test fun scheduleInstantsLandOnTheExpectedLocalTimes() {
        // Spot-check the exact instant math behind two benchmark rows (arrive-by tomorrow 08:00
        // Prague; depart-at today 07:15 Prague), independent of the field table above.
        val arrive = parse(cases.first { it.query.contains("vlakem") })
        val arriveLocal = Instant.fromEpochMilliseconds(arrive.plan!!.scheduleAtMillis!!)
            .toLocalDateTime(zone)
        assertEquals(LocalDateTime(2026, 3, 3, 8, 0), arriveLocal)
        assertEquals(TripScheduleKind.ARRIVE_BY, arrive.plan!!.scheduleKind)

        val depart = parse(cases.first { it.query.startsWith("Leave at 7:15") })
        val departLocal = Instant.fromEpochMilliseconds(depart.plan!!.scheduleAtMillis!!)
            .toLocalDateTime(zone)
        assertEquals(LocalDateTime(2026, 3, 2, 7, 15), departLocal)
        assertEquals(
            LocalDateTime(2026, 3, 2, 7, 15).toInstant(zone).toEpochMilliseconds(),
            depart.plan!!.scheduleAtMillis,
        )
    }
}
