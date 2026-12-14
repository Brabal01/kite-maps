package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage C-1b, C4. One comparison for planning and live alternatives: actual deltas against the
 * selected route, arrival, factual benefits, and toll evidence that never turns missing data
 * into "no tolls".
 */
class AuroraStageC4RouteComparisonTests {
    /** A route plus the provider toll answer kept outside [Route] so equality stays geometry-only. */
    private data class Entry(val route: Route, val toll: RouteTollInfo = RouteTollInfo())

    private fun route(
        id: String,
        seconds: Double,
        meters: Double,
        trafficSeconds: Double? = null,
        toll: TollEvidence = TollEvidence.UNKNOWN,
        tollNames: List<String> = emptyList(),
    ): Entry = Entry(
        route = Route(
            mode = TravelMode.DRIVE,
            polyline = listOf(LatLng(50.0, 14.0), LatLng(50.0, 14.02)),
            distanceMeters = meters,
            typicalSeconds = seconds,
            trafficSeconds = trafficSeconds,
            summary = null,
            maneuvers = mutableListOf(),
            source = "osm",
            id = id,
        ),
        toll = RouteTollInfo(toll, tollNames),
    )

    private fun candidate(
        entry: Entry,
        index: Int,
        durationSeconds: Double? = null,
        distanceMeters: Double? = null,
    ): RouteComparison.Candidate = RouteComparison.Candidate(
        route = entry.route,
        index = index,
        durationSeconds = durationSeconds ?: entry.route.durationSeconds,
        distanceMeters = distanceMeters ?: entry.route.distanceMeters,
        tollEvidence = entry.toll.evidence,
        tollNames = entry.toll.names,
    )

    private fun rows(vararg entries: Entry, selected: String, now: Long = 1_700_000_000_000L) =
        RouteComparison.rows(
            candidates = entries.mapIndexed { i, entry -> candidate(entry, i) },
            selectedId = selected,
            nowMillis = now,
        ).associateBy { it.routeId }

    // ---------------------------------------------------------------- deltas

    @Test
    fun deltasAreMeasuredAgainstTheSelectedRoute() {
        val selected = route("sel", seconds = 1_200.0, meters = 10_000.0)
        val slower = route("slow", seconds = 1_440.0, meters = 12_100.0)
        val faster = route("fast", seconds = 1_020.0, meters = 9_200.0)
        val same = route("same", seconds = 1_215.0, meters = 10_050.0)
        val by = rows(selected, slower, faster, same, selected = "sel")

        assertEquals(240.0, by.getValue("slow").deltaSeconds)
        assertEquals(2_100.0, by.getValue("slow").deltaMeters)
        assertTrue(by.getValue("slow").slower)
        assertFalse(by.getValue("slow").faster)

        assertEquals(-180.0, by.getValue("fast").deltaSeconds)
        assertEquals(-800.0, by.getValue("fast").deltaMeters)
        assertTrue(by.getValue("fast").faster)

        assertTrue(by.getValue("same").sameTime)
        assertTrue(by.getValue("same").sameDistance)
        assertEquals(0.0, by.getValue("sel").deltaSeconds)
        assertTrue(by.getValue("sel").isSelected)
    }

    @Test
    fun arrivalIsTheRouteDurationFromTheInjectedNow() {
        val now = 1_700_000_000_000L
        val selected = route("sel", seconds = 1_200.0, meters = 10_000.0)
        val alternative = route("alt", seconds = 1_020.0, meters = 9_500.0)
        val by = rows(selected, alternative, selected = "sel", now = now)
        assertEquals(now + 1_020_000L, by.getValue("alt").arrivalMillis)
        assertEquals(now + 1_200_000L, by.getValue("sel").arrivalMillis)
    }

    @Test
    fun aDeltaInsideTheBandIsCalledTheSameTime() {
        assertEquals("Same time", RouteComparison.deltaLabel(0.0))
        assertEquals("Same time", RouteComparison.deltaLabel(29.0))
        assertEquals("Same time", RouteComparison.deltaLabel(-30.0))
        assertEquals("+4 min", RouteComparison.deltaLabel(240.0))
        assertEquals("-3 min", RouteComparison.deltaLabel(-180.0))
        assertEquals("ETA unavailable", RouteComparison.deltaLabel(Double.NaN))
        assertEquals(30.0, RouteComparison.SAME_TIME_SECONDS)
    }

    @Test
    fun liveAlternativesUseTheRemainingReferenceNotTheFullRoute() {
        // The accepted route has 600 s left, but its full route was 1,200 s. A 480 s alternative
        // is a real -2 min saving, not +12 min.
        val accepted = route("accepted", seconds = 1_200.0, meters = 10_000.0)
        val alternative = route("alt", seconds = 480.0, meters = 4_800.0)
        val live = RouteComparison.rows(
            candidates = listOf(
                candidate(accepted, index = -1, durationSeconds = 600.0, distanceMeters = 5_000.0),
                candidate(alternative, index = 0),
            ),
            selectedId = accepted.route.id,
            nowMillis = 1_700_000_000_000L,
        ).associateBy { it.routeId }
        assertEquals(-120.0, live.getValue("alt").deltaSeconds)
        assertEquals(-200.0, live.getValue("alt").deltaMeters)
        assertEquals(0.0, live.getValue("accepted").deltaSeconds)
        assertTrue(live.getValue("alt").faster)
    }

    @Test
    fun liveRowsCarryTheSameFactualBenefitsAndTollEvidence() {
        val accepted = route("accepted", 1_200.0, 10_000.0,
            toll = TollEvidence.HAS_TOLLS, tollNames = listOf("M6 Toll"))
        val free = route("free", 600.0, 5_100.0, toll = TollEvidence.TOLL_FREE_CONFIRMED)
        val live = RouteComparison.rows(
            candidates = listOf(
                candidate(accepted, index = -1, durationSeconds = 600.0, distanceMeters = 5_000.0),
                candidate(free, index = 0),
            ),
            selectedId = accepted.route.id,
            nowMillis = 1_000L,
        ).associateBy { it.routeId }
        assertTrue(live.getValue("free").sameTime)
        assertTrue(live.getValue("free").benefits.contains(RouteBenefit.AVOIDS_TOLLS))
        assertTrue(live.getValue("free").benefits.contains(RouteBenefit.TOLL_FREE))
        assertTrue(live.getValue("accepted").benefits.contains(RouteBenefit.USES_TOLLS))
        assertEquals(1_000L + 600_000L, live.getValue("free").arrivalMillis)
    }

    // ------------------------------------------------------------ toll evidence

    @Test
    fun tollEvidenceComesOnlyFromAnAuthoritativeAnswer() {
        assertEquals(TollEvidence.UNKNOWN, TollEvidencePolicy.fromMapMatch(null).evidence)
        assertEquals(TollEvidence.TOLL_FREE_CONFIRMED, TollEvidencePolicy.fromMapMatch(emptyList()).evidence)
        val paid = TollEvidencePolicy.fromMapMatch(listOf("M6 Toll", "M6 Toll", "Dartford Crossing"))
        assertEquals(TollEvidence.HAS_TOLLS, paid.evidence)
        assertEquals(listOf("M6 Toll", "Dartford Crossing"), paid.names)
    }

    @Test
    fun missingTollDataNeverSaysNoTolls() {
        val selected = route("sel", 1_200.0, 10_000.0, toll = TollEvidence.UNKNOWN)
        val unknown = route("unknown", 1_150.0, 9_800.0, toll = TollEvidence.UNKNOWN)
        val by = rows(selected, unknown, selected = "sel")
        val row = by.getValue("unknown")
        assertEquals(TollEvidence.UNKNOWN, row.tollEvidence)
        assertTrue(row.tollNames.isEmpty())
        assertFalse(row.benefits.contains(RouteBenefit.TOLL_FREE))
        assertFalse(row.benefits.contains(RouteBenefit.AVOIDS_TOLLS))
        assertFalse(row.benefits.contains(RouteBenefit.USES_TOLLS))
    }

    @Test
    fun knownTollsAndConfirmedTollFreeAreBothFactual() {
        val selected = route("sel", 1_200.0, 10_000.0,
            toll = TollEvidence.HAS_TOLLS, tollNames = listOf("M6 Toll"))
        val free = route("free", 1_260.0, 10_400.0, toll = TollEvidence.TOLL_FREE_CONFIRMED)
        val paid = route("paid", 1_180.0, 10_100.0,
            toll = TollEvidence.HAS_TOLLS, tollNames = listOf("Dartford Crossing"))
        val unknown = route("unknown", 1_210.0, 10_050.0)
        val by = rows(selected, free, paid, unknown, selected = "sel")

        assertTrue(by.getValue("free").benefits.contains(RouteBenefit.AVOIDS_TOLLS))
        assertTrue(by.getValue("free").benefits.contains(RouteBenefit.TOLL_FREE))
        assertTrue(by.getValue("paid").benefits.contains(RouteBenefit.USES_TOLLS))
        assertEquals(listOf("Dartford Crossing"), by.getValue("paid").tollNames)
        assertFalse(by.getValue("unknown").benefits.contains(RouteBenefit.TOLL_FREE))
        assertFalse(by.getValue("unknown").benefits.contains(RouteBenefit.AVOIDS_TOLLS))
    }

    @Test
    fun avoidsTollsOnlyWhenTheSelectedRouteIsKnownToUseThem() {
        val freeSelected = route("free-sel", 1_200.0, 10_000.0, toll = TollEvidence.TOLL_FREE_CONFIRMED)
        val free = route("free", 1_260.0, 10_400.0, toll = TollEvidence.TOLL_FREE_CONFIRMED)
        val noAvoid = rows(freeSelected, free, selected = "free-sel").getValue("free")
        assertTrue(noAvoid.benefits.contains(RouteBenefit.TOLL_FREE))
        assertFalse(noAvoid.benefits.contains(RouteBenefit.AVOIDS_TOLLS),
            "there is nothing to avoid when the selected route is already toll-free")

        val unknownSelected = route("unknown-sel", 1_200.0, 10_000.0)
        val unknownFree = rows(unknownSelected, free, selected = "unknown-sel").getValue("free")
        assertTrue(unknownFree.benefits.contains(RouteBenefit.TOLL_FREE))
        assertFalse(unknownFree.benefits.contains(RouteBenefit.AVOIDS_TOLLS),
            "missing selected evidence must not become an 'avoids tolls' claim")
    }

    // ---------------------------------------------------------------- benefits

    @Test
    fun benefitsAreComputedFromTheActualNumbers() {
        val selected = route("sel", 1_200.0, 10_000.0, trafficSeconds = 1_500.0)
        val faster = route("fast", 1_000.0, 11_000.0, trafficSeconds = 1_020.0)
        val shorter = route("short", 1_300.0, 9_000.0)
        val by = rows(selected, faster, shorter, selected = "sel")

        assertTrue(by.getValue("fast").benefits.contains(RouteBenefit.FASTEST))
        assertTrue(by.getValue("fast").benefits.contains(RouteBenefit.LESS_DELAY))
        assertFalse(by.getValue("fast").benefits.contains(RouteBenefit.SHORTEST))
        assertTrue(by.getValue("short").benefits.contains(RouteBenefit.SHORTEST))
        assertFalse(by.getValue("short").benefits.contains(RouteBenefit.FASTEST))
        // Only one route can be strictly fastest; the selected is not when a faster one exists.
        assertFalse(by.getValue("sel").benefits.contains(RouteBenefit.FASTEST))
        assertFalse(by.getValue("sel").benefits.contains(RouteBenefit.LESS_DELAY))
        // No traffic evidence on the shorter route: no delay claim either way.
        assertFalse(by.getValue("short").benefits.contains(RouteBenefit.LESS_DELAY))
    }

    @Test
    fun aLoneRouteDoesNotClaimFastestOrShortest() {
        val only = route("only", 1_200.0, 10_000.0)
        val row = RouteComparison.rows(
            candidates = listOf(candidate(only, 0)),
            selectedId = only.route.id,
            nowMillis = 1_000L,
        ).single()
        assertFalse(row.benefits.contains(RouteBenefit.FASTEST))
        assertFalse(row.benefits.contains(RouteBenefit.SHORTEST))
        // Factual/status benefits still apply to one route.
        assertTrue(row.isSelected)
    }

    @Test
    fun planningRowsCarryTollEvidenceFromTheMap() {
        val selected = route("sel", 1_200.0, 10_000.0)
        val free = route("free", 1_260.0, 10_400.0, toll = TollEvidence.TOLL_FREE_CONFIRMED)
        val paidInfo = mapOf(
            "sel" to RouteTollInfo(TollEvidence.HAS_TOLLS, listOf("M6 Toll")),
            "free" to free.toll,
        )
        val by = RouteComparison.planningRows(
            routes = listOf(selected.route, free.route),
            selectedIndex = 0,
            nowMillis = 1_000L,
            tollInfo = paidInfo,
        ).associateBy { it.routeId }
        assertTrue(by.getValue("sel").benefits.contains(RouteBenefit.USES_TOLLS))
        assertTrue(by.getValue("free").benefits.contains(RouteBenefit.AVOIDS_TOLLS))
    }

    @Test
    fun planningRowsResolveTheSelectedIndexSafely() {
        val a = route("a", 1_200.0, 10_000.0)
        val b = route("b", 1_400.0, 11_000.0)
        val normal = RouteComparison.planningRows(listOf(a.route, b.route), selectedIndex = 1, nowMillis = 1_000L)
        assertEquals(b.route.id, normal.first { it.isSelected }.routeId)
        assertEquals(200.0, normal.first { it.routeId == "b" }.deltaSeconds - normal.first { it.routeId == "a" }.deltaSeconds)
        // An out-of-range index falls back to the first route rather than crashing.
        val fallback = RouteComparison.planningRows(listOf(a.route, b.route), selectedIndex = 9, nowMillis = 1_000L)
        assertEquals(a.route.id, fallback.first { it.isSelected }.routeId)
        assertNull(RouteComparison.planningRows(emptyList(), 0, 1_000L).firstOrNull())
    }
}
