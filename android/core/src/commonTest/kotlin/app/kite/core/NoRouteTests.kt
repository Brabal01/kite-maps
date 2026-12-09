package app.kite.core

import kotlin.test.*

class NoRouteTests {
    private val soton = LatLng(50.9097, -1.4044)

    @Test fun tooFar() {
        assertEquals("Too far to walk.", Directions.noRouteReason(soton, LatLng(56.4, -3.4), TravelMode.WALK, null))
        assertNull(Directions.noRouteReason(soton, LatLng(51.5, -0.12), TravelMode.WALK, null))
        assertEquals("Too far to drive.", Directions.noRouteReason(soton, LatLng(38.5, -121.7), TravelMode.DRIVE, null))
        assertEquals("No road goes all the way there. The sea may be in the way.",
            Directions.noRouteReason(LatLng(51.5, -0.12), LatLng(40.71, -74.0), TravelMode.DRIVE, null))
    }

    @Test fun unknownWhenNothingToGoOn() {
        assertNull(Directions.noRouteReason(soton, LatLng(51.5, -0.12), TravelMode.DRIVE, null))
        assertNull(Directions.noRouteReason(soton, LatLng(51.5, -0.12), TravelMode.DRIVE, emptyList()))
    }

    @Test fun emptyAndFailedExplicitAlternativesStayDistinctFromAChoice() {
        val line = listOf(soton, LatLng(50.9200, -1.3900))
        val reference = Route(TravelMode.DRIVE, line, Geo.length(line), 300.0, null, null,
            mutableListOf(), source = "test")
        assertTrue(NavAlternatives.candidates(emptyList(), line, 300.0, reference.distanceMeters).isEmpty())
        assertEquals(
            AlternativeOutcome.NoAlternatives,
            NavAlternatives.outcome(emptyList(), line, 300.0, reference.distanceMeters),
        )
        assertEquals(
            AlternativeOutcome.Failed("No internet connection. Check your signal and try again."),
            NavAlternatives.outcome(emptyList(), line, 300.0, reference.distanceMeters,
                error = "No internet connection. Check your signal and try again."),
        )
    }
}
