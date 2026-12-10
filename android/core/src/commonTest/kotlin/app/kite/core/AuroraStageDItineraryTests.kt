package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stage D: alternatives preview/confirm, ordered itinerary edits and Apple multi-leg candidates. */
class AuroraStageDItineraryTests {
    private val a = LatLng(49.5900, 17.2500)
    private val mid = LatLng(49.5930, 17.2550)
    private val end = LatLng(49.5960, 17.2600)
    private val firstStop = Place("stop-1", "First stop", LatLng(49.5910, 17.2510), source = "test")
    private val secondStop = Place("stop-2", "Second stop", LatLng(49.5920, 17.2520), source = "test")
    private val destination = Place("destination", "Final destination", end, source = "test")

    private fun route(
        line: List<LatLng>,
        seconds: Double = 300.0,
        summary: String = "test",
        source: String = "test",
        maneuvers: MutableList<Maneuver> = mutableListOf(),
    ) = Route(
        mode = TravelMode.DRIVE,
        polyline = line,
        distanceMeters = Geo.length(line),
        typicalSeconds = seconds,
        trafficSeconds = null,
        summary = summary,
        maneuvers = maneuvers,
        source = source,
    )

    private fun turn(type: ManeuverType, line: List<LatLng>, along: Double) =
        Maneuver(type, type.name, RouteGeometry.pointAt(line, along), along, 0.0)

    @Test
    fun orderedItineraryMovesAndRemovesOnlyPendingStopsAndKeepsTheDestinationLast() {
        val draft = ItineraryDraft(
            stops = listOf(firstStop, secondStop),
            destination = destination,
            baseStops = listOf(firstStop, secondStop),
            routeGeneration = 4,
            requestId = 7,
        )
        assertEquals(listOf(1, 2, null), draft.rows.map { it.stopNumber })
        assertEquals(listOf(true, false, false), draft.rows.map { it.next })
        assertEquals(destination, draft.rows.last().place, "the final destination is always the last row")
        assertFalse(draft.changed)

        val moved = assertNotNull(draft.move(0, 1))
        assertEquals(listOf(secondStop, firstStop), moved.stops)
        assertEquals(listOf(1, 2, null), moved.rows.map { it.stopNumber })
        assertTrue(moved.changed)
        assertEquals(destination, moved.rows.last().place)

        val removed = assertNotNull(moved.remove(0))
        assertEquals(listOf(firstStop), removed.stops)
        assertEquals(destination, removed.rows.last().place)
        assertNull(removed.remove(9))
        assertNull(draft.move(0, 0))
        assertNull(draft.move(-1, 1))
    }

    @Test
    fun aLateItineraryAnswerCannotApplyToAChangedTrip() {
        val draft = ItineraryDraft(
            stops = listOf(firstStop, secondStop),
            destination = destination,
            baseStops = listOf(firstStop, secondStop),
            routeGeneration = 4,
            requestId = 7,
        )
        assertTrue(draft.isCurrent(7, 4, listOf(firstStop, secondStop), stopped = false, arrived = false))
        assertFalse(draft.isCurrent(7, 5, listOf(firstStop, secondStop), stopped = false, arrived = false))
        assertFalse(draft.isCurrent(7, 4, listOf(firstStop), stopped = false, arrived = false))
        assertFalse(draft.isCurrent(8, 4, listOf(firstStop, secondStop), stopped = false, arrived = false))
        assertFalse(draft.isCurrent(7, 4, listOf(firstStop, secondStop), stopped = true, arrived = false))
        assertFalse(draft.isCurrent(7, 4, listOf(firstStop, secondStop), stopped = false, arrived = true))
    }

    @Test
    fun previewIsNotAdoptionAndConfirmationRechecksTheTapSnapshot() {
        val current = route(listOf(a, mid, end), seconds = 420.0)
        val alternative = AlternativeRoute(
            route = route(listOf(a, LatLng(49.6000, 17.2500), end), seconds = 390.0),
            deltaSeconds = -30.0,
            extraMeters = 120.0,
        )
        val request = AlternativeRequest(
            id = 3,
            routeGeneration = 2,
            stops = listOf(firstStop),
            origin = assertNotNull(AlternativeOrigin.snapshot(a, 90.0, 6.0, 500)),
            referenceSeconds = 420.0,
            referenceMeters = current.distanceMeters,
            currentPolyline = current.polyline,
        )
        assertEquals(alternative, NavAlternatives.preview(listOf(alternative), 0))
        assertNull(NavAlternatives.preview(listOf(alternative), 1))
        assertNull(
            NavAlternatives.confirm(request, 3, 2, listOf(firstStop), false, false, listOf(alternative), null),
            "a row can only be previewed, never adopted by tapping alone",
        )
        assertEquals(
            alternative.route,
            NavAlternatives.confirm(request, 3, 2, listOf(firstStop), false, false, listOf(alternative), 0),
        )
        assertNull(
            NavAlternatives.confirm(request, 3, 3, listOf(firstStop), false, false, listOf(alternative), 0),
            "a reroute invalidates the preview",
        )
        assertNull(
            NavAlternatives.confirm(request, 3, 2, emptyList(), false, false, listOf(alternative), 0),
            "a waypoint change invalidates the preview",
        )
        assertEquals("-3 min", NavAlternatives.deltaLabel(-180.0))
        assertEquals("+2 min", NavAlternatives.deltaLabel(120.0))
        assertEquals("±0 min", NavAlternatives.deltaLabel(20.0))
        assertEquals("ETA unavailable", NavAlternatives.deltaLabel(Double.NaN))
    }

    @Test
    fun anItineraryAnswerThatStillTouchesAnAvoidedRoadIsRejectedWithoutAClearRetry() {
        val avoidPoint = LatLng(49.5910, 17.2510)
        val touching = route(listOf(a, avoidPoint, end))
        val clear = route(listOf(a, LatLng(49.6000, 17.2500), end))
        assertNull(
            NavItinerary.routeFor(listOf(touching), listOf(avoidPoint), avoided = null),
            "a failed avoiding retry must not adopt the first touching route",
        )
        assertEquals(clear, NavItinerary.routeFor(listOf(touching), listOf(avoidPoint), avoided = clear))
        assertEquals(clear, NavItinerary.routeFor(listOf(clear), listOf(avoidPoint), avoided = null))
        assertEquals(touching, NavItinerary.routeFor(listOf(touching), avoid = emptyList(), avoided = null))
        assertNull(
            NavItinerary.routeFor(listOf(touching), listOf(avoidPoint), avoided = touching),
            "a retry that still touches the avoid point is not a usable replacement",
        )
    }

    @Test
    fun adoptionFollowsTheCommonApproachAndTheCandidatesOwnBranchButNotAnotherBranch() {
        val corner = Geo.destination(a, 90.0, 80.0)
        val candidateNorth = Geo.destination(corner, 0.0, 240.0)
        val candidate = route(listOf(a, corner, candidateNorth))
        val commonFix = Geo.destination(a, 90.0, 40.0)
        val ownBranchFix = Geo.destination(corner, 0.0, 100.0)
        val otherBranchFix = Geo.destination(corner, 90.0, 100.0)

        assertTrue(
            NavAdoption.stillOnEarlyApproach(
                candidate,
                AdoptionFix(commonFix, heading = 90.0, accuracyMeters = 6.0, ageMs = 800),
                expectedAlongMeters = 40.0,
                fallbackBearing = null,
            ),
            "continuing on the shared measured approach stays adoptable",
        )
        assertTrue(
            NavAdoption.stillOnEarlyApproach(
                candidate,
                AdoptionFix(ownBranchFix, heading = 0.0, accuracyMeters = 6.0, ageMs = 800),
                expectedAlongMeters = 180.0,
                fallbackBearing = null,
            ),
            "the candidate's own branch is still that candidate",
        )
        assertFalse(
            NavAdoption.stillOnEarlyApproach(
                candidate,
                AdoptionFix(otherBranchFix, heading = 90.0, accuracyMeters = 6.0, ageMs = 800),
                expectedAlongMeters = 180.0,
                fallbackBearing = null,
            ),
            "a different branch at the same progress is not the candidate",
        )
        assertFalse(
            NavAdoption.stillOnEarlyApproach(
                candidate,
                AdoptionFix(commonFix, heading = 270.0, accuracyMeters = 6.0, ageMs = 800),
                expectedAlongMeters = 40.0,
                fallbackBearing = null,
            ),
            "the same road in the opposite direction is not a safe adoption",
        )
        assertFalse(
            NavAdoption.stillOnEarlyApproach(
                candidate,
                AdoptionFix(commonFix, heading = 90.0, accuracyMeters = 6.0, ageMs = NavAdoption.MAX_AGE_MS + 1),
                expectedAlongMeters = 40.0,
                fallbackBearing = null,
            ),
            "a stale fix cannot authorise adoption",
        )
        assertFalse(
            NavAdoption.stillOnEarlyApproach(candidate, fix = null, expectedAlongMeters = 40.0, fallbackBearing = 90.0),
            "no current credible fix is a rejection",
        )

        assertEquals(0.0, NavAdoption.expectedAlongMeters(a, 500.0, 500.0, fix = null, candidateMeters = 900.0), 0.001)
        assertEquals(100.0, NavAdoption.expectedAlongMeters(a, 500.0, 400.0, fix = null, candidateMeters = 900.0), 0.001)
        assertEquals(40.0, NavAdoption.expectedAlongMeters(a, null, null, commonFix, candidateMeters = 900.0), 0.5)
    }

    @Test
    fun appleMultiLegAlternativesVaryTheFirstLegReuseTheTailAndJoinRealPaths() {
        val firstA = route(
            listOf(a, LatLng(49.6000, 17.2500), mid), seconds = 180.0, source = "apple",
            maneuvers = mutableListOf(turn(ManeuverType.DEPART, listOf(a, LatLng(49.6000, 17.2500), mid), 0.0)),
        )
        val firstB = route(
            listOf(a, LatLng(49.5800, 17.2500), mid), seconds = 210.0, source = "apple",
            maneuvers = mutableListOf(turn(ManeuverType.DEPART, listOf(a, LatLng(49.5800, 17.2500), mid), 0.0)),
        )
        val second = route(
            listOf(mid, end), seconds = 120.0, source = "apple",
            maneuvers = mutableListOf(
                turn(ManeuverType.ARRIVE, listOf(mid, end), Geo.length(listOf(mid, end))),
            ),
        )
        val variants = AppleViaLegs.variants(listOf(listOf(firstA, firstB), listOf(second)), max = 2)
        assertEquals(2, variants.size)
        assertEquals(firstA, variants[0].first())
        assertEquals(firstB, variants[1].first())
        assertTrue(variants.all { it.last() === second }, "later legs are reused unchanged")
        assertTrue(AppleViaLegs.variants(listOf(listOf(firstA, firstB), emptyList())).isEmpty())

        val joined = variants.mapNotNull { AppleViaLegs.join(it) }
        assertEquals(2, joined.size)
        assertTrue(joined.all { it.source == "apple" && it.polyline.size >= 3 })
        assertEquals(300.0, joined[0].typicalSeconds, 0.001)
        assertEquals(330.0, joined[1].typicalSeconds, 0.001)
        assertTrue(joined.all { r -> r.maneuvers.count { it.type == ManeuverType.ARRIVE } == 1 })
        assertNull(
            AppleViaLegs.join(listOf(firstA, route(listOf(LatLng(50.0, 18.0), end)))),
            "a disconnected provider seam is rejected, never bridged",
        )
    }
}
