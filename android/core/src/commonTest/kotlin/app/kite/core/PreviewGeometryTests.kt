package app.kite.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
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

    @Test
    fun aProviderRailBendRemainsExactThroughSliceAndOverlaySelection() {
        val bend = LatLng(49.5945, 17.2545)
        val line = listOf(LatLng(49.5900, 17.2500), bend, LatLng(49.6000, 17.2600))
        val leg = TransitLeg(false, "RAIL", path = line)
        leg.shapeKind = "provider"
        assertEquals(line, TransitGeometry.mapPath(leg), "the shared rail bend is not replaced by a chord")
        val cum = Geo.cumulative(line)
        val sliced = Geo.slice(line, 5.0, cum.last() - 5.0, cum)
        assertTrue(sliced.any { it == bend }, "the slice crossing the rail bend retains the real vertex")
        val mapPath = TransitGeometry.mapPath(leg)
        assertTrue(mapPath != null && mapPath.first() == line.first() && mapPath.last() == line.last())
    }

    @Test
    fun traveledAndUpcomingSlicesShareTheExactJoinCoordinate() {
        val line = listOf(
            LatLng(49.5900, 17.2500),
            LatLng(49.5930, 17.2510),
            LatLng(49.5960, 17.2530),
            LatLng(49.6000, 17.2550),
        )
        val cum = Geo.cumulative(line)
        val cut = cum[1] + 17.5
        val done = Geo.slice(line, 0.0, cut, cum)
        val ahead = Geo.slice(line, cut, cum.last(), cum)
        assertTrue(done.size >= 2 && ahead.size >= 2)
        assertEquals(done.last(), ahead.first(), "the gray and blue strokes can never open a gap at the seam")
        assertEquals(done.last(), Geo.point(line, cut, cum))
    }

    @Test
    fun aSouthboundApproachPointsSouthUp() {
        val line = listOf(LatLng(0.010, 0.0), LatLng(0.0, 0.0))
        assertEquals(180.0, PreviewCamera.arrivalBearing(line, Geo.length(line))!!, 0.5)
    }

    @Test
    fun aWestboundApproachPointsWestUp() {
        val line = listOf(LatLng(0.0, 0.010), LatLng(0.0, 0.0))
        assertEquals(270.0, PreviewCamera.arrivalBearing(line, Geo.length(line))!!, 0.5)
    }

    @Test
    fun aRoundaboutUsesItsEntryNotItsExit() {
        val line = listOf(
            LatLng(0.0, 0.0),
            LatLng(0.0, 0.0010),       // approach east
            LatLng(0.0, 0.0012),       // roundabout entry
            LatLng(0.0001, 0.0013),    // circulating north-east
            LatLng(0.0002, 0.0015),
        )
        val cum = Geo.cumulative(line)
        val entry = LatLng(0.0, 0.0012)
        val p = Geo.projectNear(entry, line, cum, nearAlong = cum[2], 30.0)
        val bearing = PreviewCamera.arrivalBearing(line, p.along)!!
        assertEquals(90.0, bearing, 5.0)
        assertTrue(PreviewCamera.bearingDiff(bearing, 45.0) > 20.0, "not the circulating/exit direction")
    }

    @Test
    fun anOverpassKeepsTheTangentOfItsOwnReturnLeg() {
        // North, east, south, then west on the lower carriageway back under the first leg.
        val line = listOf(
            LatLng(0.0, 0.0),
            LatLng(0.0010, 0.0),
            LatLng(0.0010, 0.0010),
            LatLng(0.0, 0.0010),
            LatLng(0.0, 0.0002),
        )
        val cum = Geo.cumulative(line)
        val anchor = LatLng(0.0, 0.0006)
        val local = Geo.projectNear(anchor, line, cum, nearAlong = cum[3] + 40.0, 80.0)
        assertTrue(local.along > cum[3], "the lower carriageway, not the first northbound leg")
        assertEquals(270.0, PreviewCamera.arrivalBearing(line, local.along)!!, 1.0)
    }

    @Test
    fun rapidSwipesKeepEachManeuversOwnHeading() {
        val line = listOf(
            LatLng(0.0, 0.0),          // north
            LatLng(0.0010, 0.0),
            LatLng(0.0010, 0.0010),    // east
            LatLng(0.0, 0.0010),       // south
        )
        val cum = Geo.cumulative(line)
        val north = PreviewCamera.arrivalBearing(line, cum[1] - 1.0)!!
        val east = PreviewCamera.arrivalBearing(line, cum[2] - 1.0)!!
        val south = PreviewCamera.arrivalBearing(line, cum[3])!!
        assertEquals(0.0, north, 1.0)
        assertEquals(90.0, east, 1.0)
        assertEquals(180.0, south, 1.0)
        // Repeating a swipe is deterministic; it cannot reuse the previous leg's heading.
        assertEquals(east, PreviewCamera.arrivalBearing(line, cum[2] - 1.0)!!, 1e-9)
    }

    @Test
    fun theTurnAcrossNorthUsesTheShortestRotation() {
        assertEquals(2.0, PreviewCamera.shortestDelta(359.0, 1.0), 1e-9)
        assertEquals(1.0, PreviewCamera.shortestHeading(359.0, 1.0), 1e-9)
        assertEquals(-2.0, PreviewCamera.shortestDelta(1.0, 359.0), 1e-9)
        assertEquals(359.0, PreviewCamera.shortestHeading(1.0, 359.0), 1e-9)
        assertEquals(2.0, PreviewCamera.bearingDiff(359.0, 1.0), 1e-9)
    }

    @Test
    fun aProviderBearingThatDisagreesWithTheRoadIsIgnored() {
        val line = listOf(LatLng(0.0, 0.010), LatLng(0.0, 0.0)) // westbound
        assertEquals(270.0, PreviewCamera.arrivalBearing(line, Geo.length(line), 90.0)!!, 1.0)
        assertEquals(274.0, PreviewCamera.arrivalBearing(line, Geo.length(line), 274.0)!!, 1e-9)
    }

    @Test
    fun thePreviewFrameContainsTheWholePieceAtTheChosenHeading() {
        val anchor = LatLng(0.0, 0.0)
        val points = listOf(LatLng(0.0012, -0.0008), anchor, LatLng(-0.0010, 0.0009))
        val heading = 35.0
        val frame = PreviewCamera.frame(points, anchor, heading, 390f, 520f)
        assertEquals(anchor, frame.target)
        assertEquals(heading, frame.bearing, 1e-9)
        assertTrue(frame.zoom in 1.0..PreviewCamera.MAX_ZOOM)
        val theta = heading * PI / 180.0
        val cosLat = cos(anchor.lat * PI / 180.0)
        for (p in points) {
            val east = (p.lng - anchor.lng) * 111_320.0 * cosLat
            val north = (p.lat - anchor.lat) * 111_320.0
            val x = east * cos(theta) - north * sin(theta)
            val y = east * sin(theta) + north * cos(theta)
            assertTrue(abs(x) <= frame.halfWidthMeters + 1e-6, "x inside the free viewport")
            assertTrue(abs(y) <= frame.halfHeightMeters + 1e-6, "y inside the free viewport")
        }
    }

    @Test
    fun endingPreviewReturnsToTheFollowHeadingWithoutAWrap() {
        val preview = PreviewCamera.shortestHeading(315.0, 90.0)
        val follow = PreviewCamera.shortestHeading(preview, 315.0)
        assertEquals(90.0, preview, 1e-9)
        assertEquals(315.0, follow, 1e-9)
        assertTrue(abs(PreviewCamera.shortestDelta(preview, follow)) < 180.0)
    }
}
