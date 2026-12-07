package app.kite.core

import kotlin.test.Test
import kotlin.test.assertTrue

/** Stage B: a preview must use the branch its kilometrage names, not a globally nearest parallel road. */
class PreviewGeometryTests {
    @Test
    fun localProjectionIgnoresTheOtherLegOfAParallelPair() {
        val line = listOf(
            LatLng(0.0, 0.0),          // north on the first carriageway
            LatLng(0.0009, 0.0),
            LatLng(0.0009, 0.0001),    // cross
            LatLng(0.0, 0.0001),       // south on the second, 11 m away
            LatLng(0.0, 0.0002),
        )
        val cum = Geo.cumulative(line)
        val point = LatLng(0.00045, 0.00005) // halfway between the two legs
        val near = (cum[2] + cum[3]) / 2
        val local = Geo.projectNear(point, line, cum, nearAlong = near, windowMeters = 60.0)
        assertTrue(local.offset < 8.0, "the local branch is still the nearest around its own kilometrage")
        assertTrue(local.along > cum[2] && local.along < cum[3], "the chosen branch is the one the maneuver belongs to")
    }

    @Test
    fun aJunctionOnASelfCrossingRouteUsesItsOwnKilometrage() {
        // A loop that comes back within ~12 m of its outgoing leg.
        val line = listOf(
            LatLng(0.0, 0.0),
            LatLng(0.0, 0.0009),
            LatLng(0.0, 0.0011),
            LatLng(-0.0001, 0.0011),
            LatLng(-0.0001, 0.0),
            LatLng(0.0, 0.0),
        )
        val cum = Geo.cumulative(line)
        val onReturn = LatLng(-0.0001, 0.00045)
        val p = Geo.projectNear(onReturn, line, cum, nearAlong = cum[4] + 45.0, 90.0)
        assertTrue(p.offset < 8.0)
        assertTrue(p.along > cum[3], "the returning leg, not the outgoing one")
    }
}
