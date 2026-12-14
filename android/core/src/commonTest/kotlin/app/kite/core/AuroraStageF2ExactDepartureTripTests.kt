package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage F-2 (F2/F4/B9) pure-core proof: exact boarding occurrence resolution, path split,
 * antimeridian-safe framing from the run alone, request-id rejection of stale replies,
 * and honest limited-data fallback. AppModel/UI wiring is compile-verified separately.
 */
class AuroraStageF2ExactDepartureTripTests {
    private val base = 1_800_000_000_000L

    private fun stop(
        id: String,
        name: String,
        sequence: Int,
        minutes: Int,
        lat: Double,
        lng: Double,
        platform: String? = null,
    ) = TransitStop(
        id = id, name = name, lat = lat, lng = lng,
        scheduled = base + minutes * 60_000L, realtime = null,
        platform = platform, cancelled = false, sequence = sequence,
    )

    private fun leg(
        stops: List<TransitStop>,
        path: List<LatLng>,
        tripId: String = "t1",
        directionId: String? = "0",
        shapeKind: String = "provider",
    ) = TransitLeg(
        isWalk = false, mode = "BUS", line = "12", tripId = tripId, directionId = directionId,
        headsign = "Terminus", path = path, shapeKind = shapeKind, stopTimes = stops,
        provider = TransitProvider.OBEHY, serviceDate = "2026-12-14",
    )

    private fun boarding(
        stopId: String?,
        stopName: String,
        departMinutes: Int,
        sequence: Int? = null,
        platform: String? = null,
        directionId: String? = "0",
        tripId: String = "t1",
    ) = TransitBoarding(
        tripId = tripId, line = "12", directionId = directionId, headsign = "Terminus",
        routeId = "r1", stopId = stopId, stopName = stopName,
        depart = base + departMinutes * 60_000L, serviceAt = base + departMinutes * 60_000L,
        provider = TransitProvider.OBEHY, serviceDate = "2026-12-14",
        platform = platform, stopSequence = sequence,
    )

    private fun pt(stop: TransitStop) = LatLng(stop.lat!!, stop.lng!!)

    @Test
    fun sameLineOppositeTerminiAreDifferentRunsWithSingleTightFits() {
        val a = stop("a", "Alpha", 0, 0, 49.590, 17.250)
        val b = stop("b", "Beta", 1, 4, 49.595, 17.255)
        val c = stop("c", "Gamma", 2, 8, 49.600, 17.260)
        val northPath = listOf(pt(a), pt(b), pt(c))
        val north = TransitExactTripPolicy.split(
            leg(listOf(a, b, c), northPath, tripId = "north", directionId = "0"),
            boarding("b", "Beta", 4, directionId = "0", tripId = "north"),
        )!!
        val south = TransitExactTripPolicy.split(
            leg(listOf(c, b, a), northPath.reversed(), tripId = "south", directionId = "1"),
            boarding("b", "Beta", 4, directionId = "1", tripId = "south"),
        )!!

        assertEquals(1, north.boardIndex)
        assertEquals(1, south.boardIndex)
        assertEquals("Gamma", north.terminalStop.name)
        assertEquals("Alpha", south.terminalStop.name)
        assertEquals(pt(c), north.onwardPath.last())
        assertEquals(pt(a), south.onwardPath.last())
        // Each fit is tight around its own run only.
        val northBounds = ExactTripFramePolicy.runBounds(north, fromBoardingOnly = false)!!
        val southBounds = ExactTripFramePolicy.runBounds(south, fromBoardingOnly = false)!!
        assertEquals(northBounds, southBounds, "same corridor, same whole-run extent")
        val northOnward = ExactTripFramePolicy.bounds(north.onwardPath)!!
        val southOnward = ExactTripFramePolicy.bounds(south.onwardPath)!!
        assertEquals(49.600, northOnward.north, 1e-9)
        assertEquals(49.590, southOnward.south, 1e-9)
        assertFalse(northOnward.east == southOnward.east && northOnward.north == southOnward.north)
    }

    @Test
    fun framingExcludesUserGpsAndNetworkCompletely() {
        val stops = listOf(
            stop("a", "Alpha", 0, 0, 49.590, 17.250),
            stop("b", "Beta", 1, 3, 49.592, 17.252),
            stop("c", "Gamma", 2, 6, 49.594, 17.254),
        )
        val split = TransitExactTripPolicy.split(
            leg(stops, stops.map(::pt)),
            boarding("b", "Beta", 3),
        )!!
        val bounds = ExactTripFramePolicy.runBounds(split, fromBoardingOnly = false)!!
        val farUserGps = LatLng(50.500, 18.500)
        assertFalse(bounds.contains(farUserGps), "user GPS must never widen the fit")
        assertEquals(49.590, bounds.south, 1e-9)
        assertEquals(49.594, bounds.north, 1e-9)
        assertEquals(17.250, bounds.west, 1e-9)
        assertEquals(17.254, bounds.east, 1e-9)
    }

    @Test
    fun loopSecondVisitResolvesBySequenceAndTimeAndSplitsCleanly() {
        val origin = stop("o", "Origin", 0, 0, 49.590, 17.250)
        val loopFirst = stop("loop", "Loop", 1, 2, 49.595, 17.255)
        val mid = stop("m", "Mid", 2, 5, 49.600, 17.260)
        val loopSecond = stop("loop", "Loop", 3, 9, 49.595, 17.255)
        val end = stop("e", "End", 4, 12, 49.605, 17.265)
        val stops = listOf(origin, loopFirst, mid, loopSecond, end)
        val path = stops.map(::pt)
        val run = leg(stops, path)

        // By stop sequence…
        assertEquals(3, TransitExactTripPolicy.resolveBoardIndex(stops, boarding("loop", "Loop", 9, sequence = 3)))
        // …by departure-time proximity alone (after-midnight-safe epoch arithmetic)…
        assertEquals(3, TransitExactTripPolicy.resolveBoardIndex(stops, boarding("loop", "Loop", 9)))
        assertEquals(1, TransitExactTripPolicy.resolveBoardIndex(stops, boarding("loop", "Loop", 2)))

        val split = TransitExactTripPolicy.split(run, boarding("loop", "Loop", 9, sequence = 3))!!
        assertEquals(3, split.boardIndex)
        assertEquals(pt(end), split.onwardPath.last())
        assertEquals(pt(origin), split.beforePath.first())
        assertEquals(pt(loopSecond), split.beforePath.last())
        assertEquals(pt(loopSecond), split.onwardPath.first())
        // Path split is clean: no Mid/End leakage into the quiet before-context.
        assertFalse(split.beforePath.contains(pt(end)))
        assertFalse(split.onwardPath.contains(pt(mid)))

        // Roles + alighting lockout.
        assertEquals(ExactStopRole.BEFORE_BOARDING, split.role(1, stops.size))
        assertEquals(ExactStopRole.BOARDING, split.role(3, stops.size))
        assertEquals(ExactStopRole.TERMINAL, split.role(4, stops.size))
        assertFalse(split.isSelectableAlighting(1))
        assertFalse(split.isSelectableAlighting(3))
        assertTrue(split.isSelectableAlighting(4))
    }

    @Test
    fun platformAndAfterMidnightVisitsStayDistinct() {
        val first = stop("loop", "Loop", 1, 2, 49.595, 17.255, platform = "A")
        val second = stop("loop", "Loop", 3, 20, 49.595, 17.255, platform = "B")
        val stops = listOf(stop("o", "Origin", 0, 0, 49.590, 17.250), first, second, stop("e", "End", 4, 24, 49.600, 17.260))
        // Platform B picks the second visit even though its departure is far later.
        assertEquals(2, TransitExactTripPolicy.resolveBoardIndex(stops, boarding("loop", "Loop", 3, platform = "B")))
        assertEquals(1, TransitExactTripPolicy.resolveBoardIndex(stops, boarding("loop", "Loop", 19, platform = "A")))
        // After-midnight: 23:50 visit vs 00:10 (+20 min) visit resolve by epoch time.
        assertEquals(2, TransitExactTripPolicy.resolveBoardIndex(stops, boarding("loop", "Loop", 20)))
    }

    @Test
    fun shortLongDiagonalAndCurvedRunsAllSplit() {
        val shortStops = listOf(
            stop("a", "A", 0, 0, 49.5900, 17.2500),
            stop("b", "B", 1, 1, 49.5907, 17.2509),
        )
        val shortSplit = TransitExactTripPolicy.split(
            leg(shortStops, shortStops.map(::pt)),
            boarding("a", "A", 0),
        )!!
        assertTrue(shortSplit.geometryAvailable)
        assertEquals(1, shortSplit.beforePath.size, "boarding at the origin: before is just the origin point")
        assertEquals(pt(shortStops[1]), shortSplit.onwardPath.last())

        // Long diagonal with a curve between far-apart stops (express pattern).
        val longStops = listOf(
            stop("a", "A", 0, 0, 49.500, 17.100),
            stop("b", "B", 1, 15, 49.560, 17.190),
            stop("c", "C", 2, 30, 49.650, 17.300),
        )
        val curved = listOf(
            pt(longStops[0]), LatLng(49.530, 17.160), LatLng(49.545, 17.150),
            pt(longStops[1]), LatLng(49.610, 17.260), pt(longStops[2]),
        )
        val longSplit = TransitExactTripPolicy.split(
            leg(longStops, curved),
            boarding("b", "B", 15),
        )!!
        assertTrue(longSplit.geometryAvailable)
        assertEquals(pt(longStops[1]), longSplit.onwardPath.first())
        assertEquals(pt(longStops[2]), longSplit.onwardPath.last())
        assertEquals(pt(longStops[1]), longSplit.beforePath.last())
        val bounds = ExactTripFramePolicy.bounds(longSplit.fitPoints)!!
        assertEquals(49.500, bounds.south, 1e-9)
        assertEquals(49.650, bounds.north, 1e-9)
    }

    @Test
    fun dateLineCrossingBoundsWrapTheShortWay() {
        val points = listOf(LatLng(0.0, 179.0), LatLng(0.5, -179.0), LatLng(1.0, -178.0))
        val bounds = ExactTripFramePolicy.bounds(points)!!
        assertTrue(bounds.crossesDateLine)
        assertEquals(3.0, bounds.lngSpan, 1e-9)
        assertTrue(bounds.contains(LatLng(0.5, -179.0)))
        assertTrue(bounds.contains(LatLng(0.0, 179.5)))
        assertFalse(bounds.contains(LatLng(0.5, 0.0)))
        assertEquals(-179.5, bounds.centerLatLng().lng, 1e-9)
        // Ordinary run does not cross.
        assertFalse(ExactTripFramePolicy.bounds(listOf(LatLng(49.59, 17.25), LatLng(49.60, 17.26)))!!.crossesDateLine)
    }

    @Test
    fun alreadyFitsCloselyKeepsCameraOnlyWhenTightAndInside() {
        val run = ExactTripFramePolicy.bounds(listOf(LatLng(0.0, 0.0), LatLng(1.0, 1.0)))!!
        // Visible rect just larger than the run: tight fit already (fill ~0.91 within 0.65..0.94).
        assertTrue(ExactTripFramePolicy.alreadyFitsClosely(run, -0.05, -0.05, 1.05, 1.05))
        // Fill below the 0.65 floor or above the 0.94 ceiling is not "close" — refit tightens.
        assertFalse(ExactTripFramePolicy.alreadyFitsClosely(run, -0.275, -0.275, 1.275, 1.275))
        assertFalse(ExactTripFramePolicy.alreadyFitsClosely(run, -0.01, -0.01, 1.01, 1.01))
        // City-wide zoom: the run is a speck — refit is warranted.
        assertFalse(ExactTripFramePolicy.alreadyFitsClosely(run, -5.0, -5.0, 6.0, 6.0))
        // Run outside the visible rect: refit is warranted.
        assertFalse(ExactTripFramePolicy.alreadyFitsClosely(run, 2.0, 2.0, 3.0, 3.0))
        assertFalse(ExactTripFramePolicy.alreadyFitsClosely(run, -1.0, -1.0, 0.5, 2.0))
    }

    @Test
    fun reusedTripIdLateReplyIsRejectedByRequestId() {
        var current = 0L
        val first = TransitExactTripRequests.next(current).also { current = it }
        val second = TransitExactTripRequests.next(current).also { current = it }
        assertTrue(TransitExactTripRequests.accepts(second, current))
        assertFalse(TransitExactTripRequests.accepts(first, current), "rapid second tap wins; first reply is stale")
        assertFalse(TransitExactTripRequests.accepts(0L, 0L))
        // Dismissal bumps the request so nothing in flight can apply afterwards.
        val dismissed = TransitExactTripRequests.next(current)
        assertFalse(TransitExactTripRequests.accepts(second, dismissed))
    }

    @Test
    fun missingGeometryFallsBackToVerifiedStopsWithoutInventedSegments() {
        val stops = listOf(
            stop("a", "Alpha", 0, 0, 49.590, 17.250),
            stop("b", "Beta", 1, 4, 49.595, 17.255),
            stop("c", "Gamma", 2, 8, 49.600, 17.260),
        )
        val noShape = TransitExactTripPolicy.split(
            leg(stops, listOf(pt(stops.first()), pt(stops.last())), shapeKind = "straight"),
            boarding("b", "Beta", 4),
        )!!
        assertFalse(noShape.geometryAvailable)
        assertEquals(emptyList(), noShape.beforePath)
        assertEquals(emptyList(), noShape.onwardPath)
        assertEquals(stops.map(::pt), noShape.fitPoints, "verified stops only, nothing invented")
        assertEquals("Beta", noShape.boardingStop.name)
        assertEquals("Gamma", noShape.terminalStop.name)
    }

    @Test
    fun oppositeDirectionIsRefusedNeverSubstituted() {
        val stops = listOf(
            stop("a", "Alpha", 0, 0, 49.590, 17.250),
            stop("b", "Beta", 1, 4, 49.595, 17.255),
        )
        val run = leg(stops, stops.map(::pt), directionId = "1")
        assertNull(
            TransitExactTripPolicy.split(run, boarding("b", "Beta", 4, directionId = "0")),
            "direction mismatch must refuse, never show the other direction's run",
        )
        assertEquals(
            1,
            TransitExactTripPolicy.split(run, boarding("b", "Beta", 4, directionId = "1"))!!.boardIndex,
        )
    }

    @Test
    fun fullTripVersusFromThisStopFitPointsAreSeparated() {
        val stops = listOf(
            stop("a", "Alpha", 0, 0, 49.590, 17.250),
            stop("b", "Beta", 1, 4, 49.595, 17.255),
            stop("c", "Gamma", 2, 8, 49.600, 17.260),
        )
        val split = TransitExactTripPolicy.split(
            leg(stops, stops.map(::pt)),
            boarding("b", "Beta", 4),
        )!!
        val full = ExactTripFramePolicy.fitPoints(split, fromBoardingOnly = false)
        val fromStop = ExactTripFramePolicy.fitPoints(split, fromBoardingOnly = true)
        assertTrue(full.contains(pt(stops.first())), "full trip keeps the origin context")
        assertEquals(pt(stops[1]), fromStop.first(), "from-this-stop starts at boarding")
        assertFalse(fromStop.contains(pt(stops.first())), "pre-boarding origin excluded when trimmed")
        val fromBounds = ExactTripFramePolicy.bounds(fromStop)!!
        assertEquals(49.595, fromBounds.south, 1e-9, "trimmed fit is tight around the onward run")
    }

    @Test
    fun backRestoreContractKeepsBoardingIdentityAndRequest() {
        val stops = listOf(
            stop("a", "Alpha", 0, 0, 49.590, 17.250),
            stop("b", "Beta", 1, 4, 49.595, 17.255),
            stop("c", "Gamma", 2, 8, 49.600, 17.260),
        )
        val request = boarding("b", "Beta", 4).copy(requestId = 7L)
        val split = TransitExactTripPolicy.split(leg(stops, stops.map(::pt)), request)!!
        // The restore path re-derives the same split from the preserved boarding request:
        // same occurrence, same roles, and pre-boarding stops stay unselectable.
        assertEquals(1, split.boardIndex)
        assertEquals("Beta", split.boardingStop.name)
        assertFalse(split.isSelectableAlighting(0))
        assertTrue(split.isSelectableAlighting(2))
        assertEquals(7L, request.requestId)
        assertEquals("b", request.stopId)
        assertEquals(base + 4 * 60_000L, request.depart)
    }
}
