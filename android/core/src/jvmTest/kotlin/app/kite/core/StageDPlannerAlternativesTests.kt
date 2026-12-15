package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Stage D (KITE_NEON_MUSE_V2): D1 header-collapse hysteresis + rounding consistency
 * (Photo 5 regression), D2 atomic one-tap adoption by candidate identity + generation.
 */
class StageD1CollapseTests {

    @Test fun firstOpenShowsFullCardsAndScrollCollapsesWithHysteresis() {
        assertFalse(
            PlannerHeaderCollapsePolicy.isCollapsed(0f, previouslyCollapsed = false, reduceMotion = false),
        )
        assertFalse(
            PlannerHeaderCollapsePolicy.isCollapsed(40f, previouslyCollapsed = false, reduceMotion = false),
        )
        assertTrue(
            PlannerHeaderCollapsePolicy.isCollapsed(72f, previouslyCollapsed = false, reduceMotion = false),
        )
        // Dead band: stays collapsed until clearly back near the top.
        assertTrue(
            PlannerHeaderCollapsePolicy.isCollapsed(40f, previouslyCollapsed = true, reduceMotion = false),
        )
        assertTrue(
            PlannerHeaderCollapsePolicy.isCollapsed(17f, previouslyCollapsed = true, reduceMotion = false),
        )
        assertFalse(
            PlannerHeaderCollapsePolicy.isCollapsed(16f, previouslyCollapsed = true, reduceMotion = false),
        )
        assertFalse(
            PlannerHeaderCollapsePolicy.isCollapsed(0f, previouslyCollapsed = true, reduceMotion = false),
        )
    }

    @Test fun reduceMotionSnapsAtOneThresholdBothWays() {
        assertFalse(
            PlannerHeaderCollapsePolicy.isCollapsed(71f, previouslyCollapsed = true, reduceMotion = true),
        )
        assertTrue(
            PlannerHeaderCollapsePolicy.isCollapsed(72f, previouslyCollapsed = false, reduceMotion = true),
        )
        assertFalse(
            PlannerHeaderCollapsePolicy.isCollapsed(10f, previouslyCollapsed = true, reduceMotion = true),
        )
    }

    @Test fun newPlanKeyResetsScrollIdentity() {
        val a = PlannerHeaderCollapsePolicy.planKey("dest-1", null, "DRIVE")
        val b = PlannerHeaderCollapsePolicy.planKey("dest-2", null, "DRIVE")
        val c = PlannerHeaderCollapsePolicy.planKey("dest-1", null, "WALK")
        assertFalse(a == b)
        assertFalse(a == c)
        assertEquals(a, PlannerHeaderCollapsePolicy.planKey("dest-1", null, "DRIVE"))
    }
}

class StageD1RoundingTests {

    private fun route(id: String, seconds: Double, meters: Double = 5_100.0) = Route(
        mode = TravelMode.DRIVE,
        polyline = listOf(LatLng(50.0, 14.0), LatLng(50.0, 14.05)),
        distanceMeters = meters,
        typicalSeconds = seconds,
        trafficSeconds = null,
        summary = null,
        maneuvers = mutableListOf(),
        source = "osm",
        id = id,
    )

    private fun rows(vararg routes: Route, selected: String, now: Long = 1_700_000_000_000L) =
        RouteComparison.rows(
            candidates = routes.mapIndexed { i, r -> RouteComparison.Candidate(r, i) },
            selectedId = selected,
            nowMillis = now,
        ).associateBy { it.routeId }

    @Test fun photo5RegressionBothThirteenMinutesNeverClaimsPlusOne() {
        // Photo 5: two cards both read "13 min" yet the delta claimed "+1 min".
        // 765s and 800s both round to 13 min; the displayed delta must be 0, not +1.
        val selected = route("sel", 765.0)
        val alt = route("alt", 800.0, meters = 6_000.0)
        val by = rows(selected, alt, selected = "sel")
        assertEquals(13L, RouteComparison.roundedMinutes(765.0))
        assertEquals(13L, RouteComparison.roundedMinutes(800.0))
        assertEquals(0, by.getValue("alt").displayDeltaMinutes)
        // Arrival clocks derive from the same rounded minutes: identical here.
        assertEquals(by.getValue("sel").arrivalMillis, by.getValue("alt").arrivalMillis)
    }

    @Test fun genuineOneMinuteGapShowsOneMinuteDeltaAndArrivalShift() {
        val selected = route("sel", 780.0) // 13.0 -> 13 min
        val alt = route("alt", 816.0) // 13.6 -> 14 min
        val by = rows(selected, alt, selected = "sel")
        assertEquals(1, by.getValue("alt").displayDeltaMinutes)
        assertEquals(60_000L, by.getValue("alt").arrivalMillis - by.getValue("sel").arrivalMillis)
    }

    @Test fun fasterRouteShowsNegativeRoundedDelta() {
        val selected = route("sel", 900.0) // 15 min
        val alt = route("alt", 780.0) // 13 min
        val by = rows(selected, alt, selected = "sel")
        assertEquals(-2, by.getValue("alt").displayDeltaMinutes)
        assertEquals(-120_000L, by.getValue("alt").arrivalMillis - by.getValue("sel").arrivalMillis)
    }
}

class StageD2AdoptionTests {

    private fun route(id: String, lng2: Double = 14.05) = Route(
        mode = TravelMode.DRIVE,
        polyline = listOf(LatLng(50.0, 14.0), LatLng(50.0, lng2)),
        distanceMeters = 5_000.0,
        typicalSeconds = 780.0,
        trafficSeconds = null,
        summary = null,
        maneuvers = mutableListOf(),
        source = "osm",
        id = id,
    )

    private fun candidate(route: Route, delta: Double = -60.0) = AlternativeRoute(
        route = route, deltaSeconds = delta, extraMeters = 900.0,
    )

    private fun request(id: Int = 7, generation: Long = 3L, stops: List<Place> = emptyList()) =
        AlternativeRequest(
            id = id,
            routeGeneration = generation,
            stops = stops,
            origin = AlternativeOrigin(LatLng(50.0, 14.0), heading = 90.0, accuracyMeters = 5.0, ageMs = 0L),
            referenceSeconds = 780.0,
            referenceMeters = 5_000.0,
            currentPolyline = listOf(LatLng(50.0, 14.0), LatLng(50.0, 14.05)),
        )

    private fun freshFix() = AdoptionFix(LatLng(50.0, 14.001), heading = 90.0, accuracyMeters = 5.0, ageMs = 0L)

    private fun decide(
        candidates: List<AlternativeRoute>,
        tapped: List<String>,
        request: AlternativeRequest = request(),
        currentId: Int = 7,
        generation: Long = 3L,
        fix: AdoptionFix? = freshFix(),
        expected: Double = 70.0,
        stopped: Boolean = false,
        arrived: Boolean = false,
    ) = NavAlternativeAdoption.resolveTap(
        request = request,
        currentId = currentId,
        currentGeneration = generation,
        currentStops = request.stops,
        stopped = stopped,
        arrived = arrived,
        candidates = candidates,
        tappedCandidateIds = tapped,
        fix = fix,
        expectedAlongMeters = expected,
        routeBearing = 90.0,
    )

    @Test fun singleTapAdoptsByStableCandidateIdentity() {
        val accepted = route("current")
        val alt = candidate(route("alt-b", 14.09))
        val decision = decide(listOf(alt), listOf(alt.candidateId))
        assertTrue(decision is AlternativeTapDecision.Adopt, decision.toString())
        val adopt = decision as AlternativeTapDecision.Adopt
        assertEquals(alt.candidateId, adopt.candidateId)
        assertEquals("alt-b", adopt.route.id, "the ACCEPTED route must actually change to the tapped candidate")
        assertFalse(adopt.route.id == accepted.id)
    }

    @Test fun overlappingTapsDisambiguateInsteadOfGuessing() {
        val a = candidate(route("alt-a", 14.07), delta = -30.0)
        val b = candidate(route("alt-b", 14.09), delta = -90.0)
        val decision = decide(listOf(a, b), listOf(a.candidateId, b.candidateId))
        assertTrue(decision is AlternativeTapDecision.Disambiguate, decision.toString())
        assertEquals(2, (decision as AlternativeTapDecision.Disambiguate).candidates.size)
    }

    @Test fun staleGenerationOrMovedDriverKeepsCurrentRoute() {
        val alt = candidate(route("alt-b", 14.09))
        val staleGen = decide(listOf(alt), listOf(alt.candidateId), generation = 4L)
        assertTrue(staleGen is AlternativeTapDecision.Stale, staleGen.toString())

        val staleFix = decide(
            listOf(alt), listOf(alt.candidateId),
            fix = AdoptionFix(LatLng(50.0, 14.001), heading = 90.0, accuracyMeters = 5.0, ageMs = 60_000L),
        )
        assertTrue(staleFix is AlternativeTapDecision.Stale, staleFix.toString())
    }

    @Test fun emptyOrUnknownTapKeepsCurrent() {
        val alt = candidate(route("alt-b", 14.09))
        assertTrue(decide(listOf(alt), emptyList()) is AlternativeTapDecision.KeepCurrent)
        assertTrue(decide(listOf(alt), listOf("no-such-candidate")) is AlternativeTapDecision.KeepCurrent)
        assertTrue(decide(listOf(alt), listOf(alt.candidateId), stopped = true) is AlternativeTapDecision.Stale)
        assertTrue(decide(listOf(alt), listOf(alt.candidateId), arrived = true) is AlternativeTapDecision.Stale)
    }

    @Test fun candidateIdentityIsStableAcrossListReordering() {
        val a = candidate(route("alt-a", 14.07))
        val b = candidate(route("alt-b", 14.09))
        val forward = decide(listOf(a, b), listOf(b.candidateId))
        assertTrue(forward is AlternativeTapDecision.Adopt)
        assertEquals("alt-b", (forward as AlternativeTapDecision.Adopt).route.id)
        val reversed = decide(listOf(b, a), listOf(b.candidateId))
        assertTrue(reversed is AlternativeTapDecision.Adopt)
        assertEquals("alt-b", (reversed as AlternativeTapDecision.Adopt).route.id)
    }
}
