package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stage F: one-tap explicit alternatives from the collapsed driving HUD. */
class AuroraStageFAlternativesTests {
    private val a = LatLng(49.5900, 17.2500)
    private val b = LatLng(49.5930, 17.2550)
    private val c = LatLng(49.5900, 17.2620)

    private fun route(seconds: Double, line: List<LatLng>, summary: String = "test") =
        Route(TravelMode.DRIVE, line, Geo.length(line), seconds, null, summary, mutableListOf(), source = "test")

    @Test
    fun comparisonOnActiveDrivingWalkingAndCyclingRail() {
        assertTrue(PreviewLayout.alternativeRoutesActionVisible(TravelMode.DRIVE, false, true, false))
        assertTrue(PreviewLayout.alternativeRoutesActionVisible(TravelMode.WALK, false, true, false))
        // D7 (Stage D-2a): cycling joins driving/walking for live alternatives.
        assertTrue(PreviewLayout.alternativeRoutesActionVisible(TravelMode.BIKE, false, true, false))
        assertFalse(PreviewLayout.alternativeRoutesActionVisible(TravelMode.WALK, false, true, true))
        assertFalse(PreviewLayout.alternativeRoutesActionVisible(TravelMode.WALK, true, true, false))
        assertFalse(PreviewLayout.alternativeRoutesActionVisible(TravelMode.DRIVE, true, true, false))
        assertFalse(PreviewLayout.alternativeRoutesActionVisible(TravelMode.DRIVE, false, false, false))
        assertFalse(PreviewLayout.alternativeRoutesActionVisible(TravelMode.DRIVE, false, true, true))

        // The measured cover runs from the panel's top edge to the screen bottom, including the
        // navigation-bar safe area and the 6 dp gap, not just the collapsed detent body.
        assertEquals(124f, NavHudLayout.fullBottomCoverDp(844f, 720f), 0.001f)
        val anchor = NavHudLayout.anchor(844f, 124f)
        assertTrue(anchor.centerY + NavHudLayout.PUCK_HALF_DP + NavHudLayout.PANEL_CLEARANCE_DP <= 720f)
    }

    @Test
    fun theRequestKeepsTapTimeOriginWaypointsAndEtaReference() {
        val tap = assertNotNull(
            AlternativeOrigin.snapshot(a, heading = 91.0, accuracyMeters = 6.0, ageMs = 900),
        )
        val stops = listOf(Place("stop-1", "Stop 1", b, source = "test"))
        val request = AlternativeRequest(
            id = 7,
            routeGeneration = 3,
            stops = stops,
            origin = tap,
            referenceSeconds = 300.0,
            referenceMeters = 1_500.0,
            currentPolyline = listOf(a, b, c),
        )
        val later = assertNotNull(
            AlternativeOrigin.snapshot(c, heading = 270.0, accuracyMeters = 5.0, ageMs = 500),
        )
        assertNotEquals(tap.location, later.location)
        assertEquals(tap, request.origin, "the request must not follow a later GPS fix")
        assertEquals(stops, request.stops, "remaining waypoints are snapshotted at tap time")
        assertTrue(request.isCurrent(7, 3, stops, stopped = false, arrived = false))
        assertFalse(request.isCurrent(7, 4, stops, stopped = false, arrived = false))
        assertFalse(request.isCurrent(7, 3, emptyList(), stopped = false, arrived = false))
        assertFalse(request.isCurrent(8, 3, stops, stopped = false, arrived = false))
    }

    @Test
    fun oneProviderRouteIsNotAllowedToFakeAnAlternativeChoice() {
        val current = route(420.0, listOf(a, b, c))
        assertEquals(
            AlternativeOutcome.NoAlternatives,
            NavAlternatives.outcome(listOf(current), current.polyline, 420.0, current.distanceMeters),
        )
        val distinct = route(450.0, listOf(a, LatLng(49.6000, 17.2500), c), summary = "other")
        val result = NavAlternatives.outcome(
            listOf(current, distinct), current.polyline, 420.0, current.distanceMeters,
        )
        val ready = result as? AlternativeOutcome.Ready
        assertNotNull(ready)
        assertEquals(listOf(distinct), ready.candidates.map { it.route })
    }

    @Test
    fun closingOrFailingLeavesGuidanceAndTheAcceptedRouteUntouched() {
        val current = route(420.0, listOf(a, b, c))
        val candidate = AlternativeRoute(route(390.0, listOf(a, c, b)), deltaSeconds = -30.0, extraMeters = 20.0)
        assertTrue(NavAlternatives.visibleRoutes(open = false, listOf(candidate)).isEmpty())
        assertEquals(listOf(candidate.route), NavAlternatives.visibleRoutes(open = true, listOf(candidate)))
        assertEquals(
            AlternativeOutcome.Failed("No route"),
            NavAlternatives.outcome(emptyList(), current.polyline, 420.0, current.distanceMeters, "No route"),
        )
        // Adoption is explicit and only through a still-valid request/candidate pair.
        val tap = assertNotNull(AlternativeOrigin.snapshot(a, 90.0, 6.0, 1_000))
        val request = AlternativeRequest(1, 2, emptyList(), tap, 420.0, current.distanceMeters, current.polyline)
        assertEquals(candidate.route, NavAlternatives.select(request, 1, 2, emptyList(), false, false, listOf(candidate), 0))
        assertNull(NavAlternatives.select(request, 1, 3, emptyList(), false, false, listOf(candidate), 0))
        assertNull(NavAlternatives.select(request, 1, 2, emptyList(), false, false, listOf(candidate), 1))
    }
}
