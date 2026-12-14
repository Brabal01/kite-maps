package app.kite.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Independent full-codebase audit hardening regressions (19-fix pass). */
class AuroraAuditHardeningTests {
    private val base = 1_800_000_000_000L

    private fun stop(
        id: String?,
        name: String,
        sequence: Int,
        minutes: Int,
        lat: Double = 49.59 + sequence * 0.001,
        lng: Double = 17.25,
        platform: String? = null,
    ) = TransitStop(
        id = id, name = name, lat = lat, lng = lng,
        scheduled = base + minutes * 60_000L, realtime = null,
        platform = platform, cancelled = false, sequence = sequence,
    )

    private fun leg(
        stops: List<TransitStop>,
        tripId: String? = "t1",
        directionId: String? = null,
        headsign: String? = null,
        line: String = "12",
        path: List<LatLng> = stops.mapNotNull { s -> s.lat?.let { la -> s.lng?.let { lo -> LatLng(la, lo) } } },
    ) = TransitLeg(
        isWalk = false, mode = "BUS", line = line, tripId = tripId, directionId = directionId,
        headsign = headsign, path = path, shapeKind = if (path.size >= 2) "provider" else "none",
        stopTimes = stops, provider = TransitProvider.OBEHY, serviceDate = "2026-12-14",
        fromName = stops.firstOrNull()?.name.orEmpty(), toName = stops.lastOrNull()?.name.orEmpty(),
    )

    private fun trip(rides: List<TransitLeg>, id: String = "trip-full") =
        TransitTrip(
            depart = rides.firstOrNull()?.depart, arrive = rides.lastOrNull()?.arrive,
            durationSeconds = 600.0, transfers = (rides.size - 1).coerceAtLeast(0),
            legs = rides, id = id, fullService = true,
            provider = rides.firstOrNull()?.provider ?: TransitProvider.OBEHY,
            serviceDate = "2026-12-14",
        )

    // ---- Private mode full enforcement + one-time share block ----

    @Test
    fun privateModeBlocksRecentsResumableTripAndOneTimeShare() {
        assertTrue(PrivateModePolicy.allowsRecentPersistence(privateMode = false))
        assertFalse(PrivateModePolicy.allowsRecentPersistence(privateMode = true))
        assertTrue(PrivateModePolicy.allowsTripPersistence(privateMode = false, simulated = false))
        assertFalse(PrivateModePolicy.allowsTripPersistence(privateMode = true, simulated = false))
        assertFalse(PrivateModePolicy.allowsTripPersistence(privateMode = false, simulated = true))
        assertFalse(PrivateModePolicy.allowsTripPersistence(privateMode = true, simulated = true))
        assertTrue(PrivateModePolicy.allowsOneTimeShare(privateMode = false))
        assertFalse(PrivateModePolicy.allowsOneTimeShare(privateMode = true))
        assertTrue(PrivateModePolicy.clearsResumableTrip(privateMode = true))
        assertFalse(PrivateModePolicy.clearsResumableTrip(privateMode = false))
        val en = OneTimeEtaShare.blockedInPrivateMode(czech = false)
        assertTrue(en.contains("New shares are blocked"), en)
        val cs = OneTimeEtaShare.blockedInPrivateMode(czech = true)
        assertTrue(cs.isNotBlank() && cs.any { it in "áčďéěíňóřšťúůýž" || it.isLetter() }, cs)
        assertTrue(cs != en)
        // Live share private mode block remains distinct and localized.
        assertTrue(LiveTripShareCoordinator.blockedInPrivateMode(false).contains("blocked"))
        assertTrue(LiveTripShareCoordinator.blockedInPrivateMode(true).isNotBlank())
    }

    // ---- Recenter / return-flight accuracy threshold ----

    @Test
    fun recenterAcceptsRoutingAccuracyUpToTwoHundredMeters() {
        val at = LatLng(49.590, 17.250)
        assertTrue(RecenterFix(at.lat, at.lng, 1_000L, 6.0).fresh)
        assertTrue(RecenterFix(at.lat, at.lng, 1_000L, 101.0).fresh)
        assertTrue(RecenterFix(at.lat, at.lng, 1_000L, 200.0).fresh)
        assertFalse(RecenterFix(at.lat, at.lng, 1_000L, 200.1).fresh)
        assertTrue(RecenterFix(at.lat, at.lng, 1_000L, 200.1).approximate)
        assertFalse(RecenterFix(at.lat, at.lng, 1_000L, 101.0).approximate)
        // A waiting recenter intent consumes a 150 m fix instead of freezing.
        val intent = RecenterIntent()
        assertFalse(intent.request(RecenterFix(at.lat, at.lng, 1_000L, 150.0), mapReady = false))
        assertTrue(intent.onMapReady(RecenterFix(at.lat, at.lng, 1_000L, 150.0)))
        assertFalse(intent.waiting)
        // Stale or wild fixes still never move the camera.
        assertFalse(RecenterFix(at.lat, at.lng, 40_000L, 10.0).fresh)
        assertFalse(RecenterFix(at.lat, at.lng, 1_000L, 5_000.0).fresh)
    }

    // ---- Simulation Navigator live-probe isolation flag ----

    @Test
    fun simulationIsolationBlocksNavigatorLiveProbesOnlyWhileSimulated() {
        assertFalse(SimulationIsolationPolicy.blocksNavigatorLiveProbes(simulated = false))
        assertTrue(SimulationIsolationPolicy.blocksNavigatorLiveProbes(simulated = true))
        assertTrue(SimulationIsolationPolicy.blocksRealGps(true))
        assertTrue(SimulationIsolationPolicy.blocksLiveProbes(true))
        assertFalse(SimulationIsolationPolicy.blocksLiveProbes(false))
        assertFalse(SimulationIsolationPolicy.blocksNavigatorLiveProbes(false))
    }

    // ---- Exact-trip direction/terminus verification (Oběhy without directionId) ----

    @Test
    fun exactTripResolutionRejectsOppositeDirectionInsteadOfFirstRideFallback() {
        val alpha = stop("a", "Alpha", 0, 0)
        val beta = stop("b", "Beta", 1, 4)
        val gamma = stop("c", "Gamma", 2, 8)
        val forward = leg(listOf(alpha, beta, gamma), tripId = "t1", directionId = null, headsign = "Gamma")
        val reverse = leg(listOf(gamma, beta, alpha), tripId = "t1", directionId = null, headsign = "Alpha")
        val boarding = TransitBoarding(
            tripId = "t1", line = "12", directionId = null, headsign = "Gamma",
            routeId = "r1", stopId = "b", stopName = "Beta",
            depart = base + 4 * 60_000L, serviceAt = base + 4 * 60_000L,
            provider = TransitProvider.OBEHY, serviceDate = "2026-12-14", stopSequence = 1,
        )
        assertEquals(ExactRideResolution.MATCHED, TransitExactTripPolicy.verifyRide(forward, boarding))
        assertEquals(ExactRideResolution.DIRECTION_MISMATCH, TransitExactTripPolicy.verifyRide(reverse, boarding))
        // Even with a matching trip id, the opposite run must never be accepted.
        val wrongTrip = TransitExactTripPolicy.resolveRide(trip(listOf(reverse)), boarding, "t1")
        assertEquals(ExactRideResolution.DIRECTION_MISMATCH, wrongTrip.resolution)
        assertNull(wrongTrip.ride)
        assertFalse(wrongTrip.matched)
        assertNull(TransitExactTripPolicy.split(reverse, boarding))
        // Missing directionId and missing trip id fallback still finds the unique verified run.
        val correctTrip = TransitExactTripPolicy.resolveRide(trip(listOf(reverse, forward)), boarding, "")
        assertTrue(correctTrip.matched)
        assertEquals(forward, correctTrip.ride)
        // Headsign absent on the ride side: terminus/stop-order evidence still rejects opposite.
        val reverseNoRideHead = reverse.copy(headsign = null, toName = "Alpha", fromName = "Gamma")
        assertEquals(ExactRideResolution.DIRECTION_MISMATCH, TransitExactTripPolicy.verifyRide(reverseNoRideHead, boarding))
        // Headsign absent on both sides: a contradictory boarding sequence rejects the wrong visit.
        assertEquals(
            ExactRideResolution.DIRECTION_MISMATCH,
            TransitExactTripPolicy.verifyRide(reverseNoRideHead.copy(headsign = null), boarding.copy(headsign = null, stopSequence = 2)),
        )
        // Boarding at the terminus of the opposite run has no onward travel and is rejected.
        val wrongBetaOnReverse = boarding.copy(headsign = null, stopId = "c", stopName = "Gamma", stopSequence = 0, depart = gamma.at)
        assertEquals(ExactRideResolution.DIRECTION_MISMATCH, TransitExactTripPolicy.verifyRide(reverseNoRideHead, wrongBetaOnReverse))
        // Stop sequence contradiction is rejected too.
        assertEquals(
            ExactRideResolution.DIRECTION_MISMATCH,
            TransitExactTripPolicy.verifyRide(forward, boarding.copy(stopSequence = 2)),
        )
        // Ambiguous candidates without an id are unidentified, never silently first.
        val ambiguous = TransitExactTripPolicy.resolveRide(trip(listOf(forward, forward.copy())), boarding, "")
        assertEquals(ExactRideResolution.UNIDENTIFIED, ambiguous.resolution)
        assertNull(ambiguous.ride)
        // TransitPhases refuses the opposite direction as well.
        assertNull(TransitPhases.build(trip(listOf(reverse)), boarding, alightStopId = "a"))
        assertNotNull(TransitPhases.build(trip(listOf(forward)), boarding, alightStopId = "c"))
    }

    @Test
    fun obehyTripWithoutDirectionIdDerivesTerminusAndRefusesOppositeRun() {
        fun json(calls: List<Triple<String, String, Int>>): ByteArray = """
            {"trip_id":"jdf:trip:9","service_date":"2026-12-14",
             "line":{"route_id":"jdf:route:9","short_name":"9","long_name":"","mode":"bus"},
             "calls":[
               {"sequence":${calls[0].third},"location_id":"${calls[0].first}","name":"${calls[0].second}","latitude":49.59,"longitude":17.25,"scheduled_departure":"2026-12-14T10:00:00+01:00"},
               {"sequence":${calls[1].third},"location_id":"${calls[1].first}","name":"${calls[1].second}","latitude":49.60,"longitude":17.26,"scheduled_departure":"2026-12-14T10:04:00+01:00"},
               {"sequence":${calls[2].third},"location_id":"${calls[2].first}","name":"${calls[2].second}","latitude":49.61,"longitude":17.27,"scheduled_departure":"2026-12-14T10:08:00+01:00"}
             ],
             "shape":null,"realtime":null}
        """.trimIndent().encodeToByteArray()

        val forward = assertNotNull(Obehy.parseTrip(json(listOf(
            Triple("a", "Alpha", 0), Triple("b", "Beta", 1), Triple("c", "Gamma", 2),
        ))))
        val reverse = assertNotNull(Obehy.parseTrip(json(listOf(
            Triple("c", "Gamma", 0), Triple("b", "Beta", 1), Triple("a", "Alpha", 2),
        ))))
        assertEquals(null, forward.rides.single().directionId, "Oběhy has no directionId")
        assertEquals("Gamma", forward.rides.single().headsign, "terminal stop supplies headsign when absent")
        assertEquals("Alpha", reverse.rides.single().headsign)
        val boarding = TransitBoarding(
            tripId = "jdf:trip:9", line = "9", directionId = null, headsign = "Gamma",
            stopId = "b", stopName = "Beta", depart = base + 4 * 60_000L,
            provider = TransitProvider.OBEHY, serviceDate = "2026-12-14", stopSequence = 1,
        )
        assertTrue(TransitExactTripPolicy.resolveRide(forward, boarding, "jdf:trip:9").matched)
        val rejected = TransitExactTripPolicy.resolveRide(reverse, boarding, "jdf:trip:9")
        assertEquals(ExactRideResolution.DIRECTION_MISMATCH, rejected.resolution)
        assertNull(rejected.ride)
    }

    // ---- Loop route second-visit occurrence identity + alighting selection ----

    @Test
    fun loopSecondVisitKeepsOccurrenceIdentityAndCanBeSelectedAsAlighting() {
        val origin = stop("o", "Origin", 0, 0, lat = 49.590, lng = 17.250)
        val loopFirst = stop("loop", "Loop", 1, 2, lat = 49.595, lng = 17.255)
        val mid = stop("m", "Mid", 2, 5, lat = 49.600, lng = 17.260)
        val loopSecond = stop("loop", "Loop", 3, 9, lat = 49.595, lng = 17.255)
        val end = stop("e", "End", 4, 12, lat = 49.605, lng = 17.265)
        val stops = listOf(origin, loopFirst, mid, loopSecond, end)
        val ride = leg(stops, tripId = "loop-trip", headsign = "End")
        val t = trip(listOf(ride))

        val visits = TransitLayers.tripStopVisits(t)
        assertEquals(5, visits.size, "loop revisit must not be deduplicated by stopId")
        assertEquals(0, visits[1].occurrenceIndex)
        assertEquals(1, visits[3].occurrenceIndex)
        assertTrue(visits[1].key != visits[3].key)
        assertEquals("loop#0", visits[1].key)
        assertEquals("loop#1", visits[3].key)

        val boardOrigin = TransitBoarding(
            tripId = "loop-trip", line = "12", directionId = null, headsign = "End",
            routeId = "r1", stopId = "o", stopName = "Origin",
            depart = origin.at, serviceAt = origin.at, provider = TransitProvider.OBEHY,
            serviceDate = "2026-12-14", stopSequence = 0,
        )
        val split = TransitExactTripPolicy.split(ride, boardOrigin)!!
        assertEquals(0, split.boardIndex)

        // Selecting the second visit as alighting keeps the second call's time/stop.
        val secondPlan = assertNotNull(
            TransitPhases.build(t, boardOrigin, alightStopId = "loop", alightStopOccurrence = 1),
        )
        val secondRide = secondPlan.rides.single()
        assertEquals("Loop", secondRide.toName)
        assertEquals(loopSecond.at, secondRide.arrive)
        assertEquals(3, secondRide.stopTimes.last().sequence)
        assertEquals(2, secondPlan.phases.indexOfLast { it.kind == TransitPhaseKind.ALIGHT })

        // Occurrence 0 selects the first visit, keeping a different alighting time.
        val firstPlan = assertNotNull(
            TransitPhases.build(t, boardOrigin, alightStopId = "loop", alightStopOccurrence = 0),
        )
        assertEquals(loopFirst.at, firstPlan.rides.single().arrive)
        assertEquals(1, firstPlan.rides.single().stopTimes.last().sequence)

        // Without an occurrence, the first call after boarding is selected (never the board itself).
        val defaultPlan = assertNotNull(TransitPhases.build(t, boardOrigin, alightStopId = "loop"))
        assertEquals(loopFirst.at, defaultPlan.rides.single().arrive)

        // A loop revisit split at the second visit still forbids earlier visits as alighting.
        val boardSecond = boardOrigin.copy(
            stopId = "loop", stopName = "Loop", depart = loopSecond.at,
            serviceAt = loopSecond.at, stopSequence = 3,
        )
        val secondSplit = TransitExactTripPolicy.split(ride, boardSecond)!!
        assertEquals(3, secondSplit.boardIndex)
        assertFalse(secondSplit.isSelectableAlighting(1))
        assertTrue(secondSplit.isSelectableAlighting(4))
    }

    // ---- RouteSignalPrefetch timed retry after a later batch fails while READY ----

    @Test
    fun routeSignalPrefetchTimedRetryRecoversFarWindowFailureWhileReady() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val originalDetailed = RouteSignalPrefetch.detailedFetcher
        val originalCache = RouteSignalPrefetch.cacheFallback
        val originalDelay = RouteSignalPrefetch.retryDelayProvider
        try {
            RouteSignalPrefetch.invalidate()
            RouteSignalPrefetch.retryDelayProvider = { 25L }
            RouteSignalPrefetch.cacheFallback = { emptyList() }
            val routeLine = listOf(LatLng(49.590, 17.250), LatLng(49.640, 17.250))
            val total = Geo.length(routeLine)
            assertTrue(total > 4_000.0, "fixture must need at least two windows")
            val route = Route(
                mode = TravelMode.DRIVE, polyline = routeLine, distanceMeters = total,
                typicalSeconds = 600.0, trafficSeconds = null, summary = "audit",
                maneuvers = mutableListOf(), source = "test", id = "route-ready-retry",
            )
            var calls = 0
            RouteSignalPrefetch.detailedFetcher = { r, from, onWindow ->
                calls++
                when (calls) {
                    1 -> {
                        val first = RoadSignal(
                            "sig-1", RoadSignalKind.TRAFFIC_SIGNALS, routeLine.first(),
                            alongMeters = 250.0,
                        )
                        onWindow(listOf(first))
                        RouteSignalPrefetch.DetailedResult(
                            signals = listOf(first), complete = true, exhausted = false,
                            coveredUntilMeters = 2_000.0, totalMeters = Geo.length(r.polyline),
                        )
                    }
                    2 -> null // first batch left Status.READY, later far batch fails
                    else -> {
                        val second = RoadSignal(
                            "sig-2", RoadSignalKind.TRAFFIC_SIGNALS, routeLine.first(),
                            alongMeters = 3_000.0,
                        )
                        onWindow(listOf(second))
                        RouteSignalPrefetch.DetailedResult(
                            signals = listOf(second), complete = true, exhausted = true,
                            coveredUntilMeters = Geo.length(r.polyline), totalMeters = Geo.length(r.polyline),
                        )
                    }
                }
            }
            RouteSignalPrefetch.warm(scope, route)
            withTimeout(3_000L) {
                while (calls < 3 || (RouteSignalPrefetch.peek(route.id)?.size ?: 0) < 2) delay(10)
            }
            assertEquals(3, calls)
            assertEquals(RouteSignalPrefetch.Status.READY, RouteSignalPrefetch.status)
            assertEquals(listOf("sig-1", "sig-2"), RouteSignalPrefetch.peek(route.id)?.map { it.id })
        } finally {
            RouteSignalPrefetch.detailedFetcher = originalDetailed
            RouteSignalPrefetch.cacheFallback = originalCache
            RouteSignalPrefetch.retryDelayProvider = originalDelay
            RouteSignalPrefetch.invalidate()
            scope.cancel()
        }
    }

    // ---- Dark-mode legend chip foreground contrast ----

    @Test
    fun legendChipForegroundMeetsAaOnEveryModePaletteColor() {
        for (dark in listOf(false, true)) {
            for (mode in TransitFilterMode.entries + listOf(null)) {
                val background = TransitStyle.overviewPaletteColor(mode, dark)
                val foreground = TransitStyle.legendChipForeground(background)
                val ratio = TransitStyle.contrast(foreground, background)
                assertTrue(ratio >= 4.5, "mode=$mode dark=$dark fg=$foreground bg=$background contrast=$ratio")
                // Dark navy ink is chosen for pale surfaces, white for deep surfaces.
                if (dark && mode in setOf(TransitFilterMode.TRAIN, TransitFilterMode.COACH, TransitFilterMode.FERRY)) {
                    assertEquals(TransitStyle.DARK_INK, foreground, "pale dark-mode $mode chip needs dark ink")
                }
            }
        }
        assertEquals(TransitStyle.WHITE_INK, TransitStyle.legendChipForeground(0x0F766EL))
        assertEquals(TransitStyle.DARK_INK, TransitStyle.legendChipForeground(0xCBD5E1L))
    }

    // ---- MapLibre corridor offset carriageway clamp ----

    @Test
    fun mapLibreCorridorOffsetStaysWithinCarriagewayMeters() {
        for (zoom in listOf(14.5, 15.0, 16.0, 18.0)) {
            for (offset in listOf(1.5, 3.0, 6.0, -6.0)) {
                val clamped = TransitCorridorPlanner.mapLibreOffsetPoints(offset, zoom, lat = 49.59)
                val meters = abs(TransitCorridorPlanner.geoOffsetMeters(clamped, zoom, lat = 49.59))
                assertTrue(meters <= TransitCorridorPlanner.MAX_GEO_OFFSET_METERS + 1e-6,
                    "zoom=$zoom offset=$offset clamped=$clamped meters=$meters")
                assertTrue(abs(clamped) <= abs(offset) + 1e-9)
            }
        }
        assertEquals(0.0, TransitCorridorPlanner.mapLibreOffsetPoints(0.0, 15.0, 49.59), 1e-9)
        // At very high zoom the honest 6 pt band is already inside 4.5 m, so it stays unchanged.
        assertEquals(6.0, TransitCorridorPlanner.mapLibreOffsetPoints(6.0, 18.0, 49.59), 1e-9)
    }

    // ---- Antimeridian exact-trip viewport-aware fit zoom ----

    @Test
    fun antimeridianFitZoomUsesUnobscuredViewportWidthAndHeight() {
        val bounds = assertNotNull(ExactTripFramePolicy.bounds(listOf(
            LatLng(0.0, 179.0), LatLng(35.0, -179.0), LatLng(70.0, -178.5),
        )))
        assertTrue(bounds.crossesDateLine)
        val top = 64f
        val side = 36f
        val smallBounds = assertNotNull(ExactTripFramePolicy.bounds(listOf(
            LatLng(0.0, 179.0), LatLng(1.0, -179.0), LatLng(0.5, -178.5),
        )))
        assertTrue(smallBounds.crossesDateLine)
        val wide = ExactTripFramePolicy.fitZoom(
            smallBounds, viewportWidthDp = 430f, viewportHeightDp = 932f,
            leftDp = side, topDp = top, rightDp = side, bottomDp = 200f,
        )
        val narrow = ExactTripFramePolicy.fitZoom(
            smallBounds, viewportWidthDp = 320f, viewportHeightDp = 932f,
            leftDp = side, topDp = top, rightDp = side, bottomDp = 200f,
        )
        val wideTall = ExactTripFramePolicy.fitZoom(
            bounds, viewportWidthDp = 430f, viewportHeightDp = 932f,
            leftDp = side, topDp = top, rightDp = side, bottomDp = 200f,
        )
        val expandedSheet = ExactTripFramePolicy.fitZoom(
            bounds, viewportWidthDp = 430f, viewportHeightDp = 932f,
            leftDp = side, topDp = top, rightDp = side, bottomDp = 760f,
        )
        assertTrue(narrow < wide, "narrower visible width must reduce fit zoom: $narrow vs $wide")
        assertTrue(expandedSheet < wideTall, "expanded sheet cover must reduce fit zoom: $expandedSheet vs $wideTall")
        // Verify both projected spans fit the unobscured rectangle at the computed zoom.
        val availW = (430f - 2 * side) * 0.92
        val availH = (932f - top - 200f) * 0.92
        val world = 256.0 * Math.pow(2.0, wide)
        val xSpan = smallBounds.lngSpan / 360.0 * world
        fun mercY(lat: Double): Double {
            val rad = lat.coerceIn(-85.05112878, 85.05112878) * kotlin.math.PI / 180.0
            return (1.0 - kotlin.math.ln(kotlin.math.tan(rad) + 1.0 / kotlin.math.cos(rad)) / kotlin.math.PI) / 2.0
        }
        val ySpan = abs(mercY(smallBounds.north) - mercY(smallBounds.south)) * world
        assertTrue(xSpan <= availW + 1e-6, "xSpan $xSpan must fit unobscured width $availW")
        assertTrue(ySpan <= availH + 1e-6, "ySpan $ySpan must fit unobscured height $availH")
        assertTrue(maxOf(xSpan / availW, ySpan / availH) >= 0.95, "fit must stay tight, not city-wide")
        // A sheet covering almost the whole map still leaves a positive map strip in the fit zoom.
        val tinyStrip = ExactTripFramePolicy.fitZoom(
            smallBounds, viewportWidthDp = 390f, viewportHeightDp = 844f,
            leftDp = side, topDp = top, rightDp = side, bottomDp = 820f,
        )
        assertTrue(tinyStrip.isFinite() && tinyStrip >= 2.0)
        assertTrue(tinyStrip <= wide)
    }

    // ---- Expanded visible-rect sheet reserve (HomeMapPolicy) ----

    @Test
    fun visibleRectFitRespectsMeasuredExpandedSheetUpToSafeBound() {
        // 80% measured sheet cover: previously shrunk to 75%; now kept (with top still intact)
        // as long as total obstruction stays within the 0.85 safe bound.
        val expanded = assertNotNull(VisibleRectFit.padding(
            viewportWidthDp = 390f, viewportHeightDp = 844f,
            topObstructionDp = 42f, bottomObstructionDp = 675f,
            sideInsetDp = 24f, manualCameraOwned = false,
        ))
        assertEquals(42f, expanded.top, 0.01f)
        assertEquals(675f, expanded.bottom, 0.01f)
        assertTrue(844f - expanded.top - expanded.bottom >= 844f * 0.15f - 0.01f)
        // Extreme keyboard + sheet: scaled to 85%, leaving a positive 15% map strip.
        val squeezed = assertNotNull(VisibleRectFit.padding(
            viewportWidthDp = 390f, viewportHeightDp = 400f,
            topObstructionDp = 300f, bottomObstructionDp = 500f,
            sideInsetDp = 40f, manualCameraOwned = false,
        ))
        assertEquals(400f * 0.85f, squeezed.top + squeezed.bottom, 0.01f)
        assertTrue(400f - squeezed.top - squeezed.bottom > 0f)
    }
}
