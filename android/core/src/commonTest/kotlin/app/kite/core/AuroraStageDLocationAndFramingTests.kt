package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage D: one-tap centre on a real fix, first long-press handoff, and whole-route framing.
 * Deterministic offline geometry; public Olomouc coordinates.
 */
class AuroraStageDLocationAndFramingTests {
    private val a = LatLng(49.5900, 17.2500)
    private val b = LatLng(49.5910, 17.2510)
    private val c = LatLng(49.5920, 17.2520)
    private val d = LatLng(49.5930, 17.2530)

    private data class TestFix(val lat: Double, val lng: Double, val accuracy: Double, val elapsed: Long)

    private fun intake(now: () -> Long) = LocationIntake<TestFix>(
        sampleOf = { GpsSample(it.lat, it.lng, it.accuracy, it.elapsed) },
        nowElapsedMs = now,
        maxAgeMs = 120_000L,
    )

    private fun recenter(ageMs: Long, accuracy: Double = 8.0) =
        RecenterFix(a.lat, a.lng, ageMs, accuracy)

    // 1. Centre on me: last known waits, fresh exact fix applies once, coarse permission is honest.

    @Test
    fun aLastKnownFixWaitsAndTheNextFreshFixCentresExactlyOnce() {
        val intent = RecenterIntent()
        assertFalse(intent.request(recenter(60_000L), mapReady = true))
        assertTrue(intent.waiting)
        assertFalse(intent.onFix(recenter(45_000L)), "a cached fix is still not here-now")
        assertTrue(intent.waiting)
        assertTrue(intent.onFix(recenter(1_500L)))
        assertFalse(intent.waiting)
        assertFalse(intent.onFix(recenter(800L)), "the request is consumed once")
    }

    @Test
    fun approximatePermissionCanCentreCoarselyButNeverClaimsPreciseHereNow() {
        val coarse = recenter(2_000L, accuracy = 1_500.0)
        assertFalse(coarse.fresh)
        assertTrue(coarse.approximate)
        val preciseOnly = RecenterIntent()
        assertFalse(preciseOnly.request(coarse, mapReady = true))
        assertTrue(preciseOnly.waiting)
        val approximate = RecenterIntent()
        assertTrue(approximate.request(coarse, mapReady = true, allowApproximate = true))
        assertFalse(approximate.waiting)
        assertEquals(1_500.0, coarse.accuracyMeters)
    }

    @Test
    fun aRendererSwitchKeepsWaitingForAFreshFixAndThenAppliesOnce() {
        val intent = RecenterIntent()
        // The old renderer goes away while a stale fix is on screen.
        assertFalse(intent.request(recenter(60_000L), mapReady = false))
        assertTrue(intent.waiting)
        // The new renderer becomes ready, but the same cached fix must not satisfy "here now".
        assertFalse(intent.onMapReady(recenter(60_000L)))
        assertTrue(intent.waiting)
        assertTrue(intent.onMapReady(recenter(1_000L)))
        assertFalse(intent.waiting)
    }

    @Test
    fun aManualPanDropsTheWaitingCentreRequest() {
        val intent = RecenterIntent()
        assertFalse(intent.request(recenter(60_000L), mapReady = true))
        intent.onManualGesture()
        assertFalse(intent.waiting)
        assertFalse(intent.onFix(recenter(1_000L)))
    }

    @Test
    fun backgroundClearRequiresANewAcceptedSampleAndKeepsTheOldOneOut() {
        var now = 1_000_000L
        val phone = intake { now }
        val cached = TestFix(a.lat, a.lng, 8.0, now - 20_000L)
        assertNotNull(phone.seedKnown(cached))
        phone.clear()
        assertNull(phone.last)
        now += 1_000L
        val fresh = TestFix(b.lat, b.lng, 6.0, now)
        assertEquals(fresh, phone.offer(fresh, fromGps = true))
        assertEquals(fresh, phone.last)
    }

    @Test
    fun backgroundStopThenCachedSeedIsLastKnownAndALiveMeasurementRecovers() {
        var now = 1_000_000L
        val phone = intake { now }
        // Foreground re-entry seeds the session from Core Location's cached fix.
        val cached = TestFix(a.lat, a.lng, 8.0, now - 20_000L)
        val seeded = assertNotNull(phone.seedKnown(cached))
        val lastKnown = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = now - seeded.elapsed, accuracyMeters = seeded.accuracy,
            liveFix = false, browsing = true,
        )
        assertEquals(GpsStatusKind.LAST_KNOWN, lastKnown.kind)

        // A background stop discards the old position; the next live measurement is here-now.
        phone.clear()
        assertNull(phone.last)
        now += 1_000L
        val live = TestFix(b.lat, b.lng, 6.0, now)
        assertEquals(live, phone.offer(live, fromGps = true))
        val here = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = now - phone.last!!.elapsed, accuracyMeters = live.accuracy,
            liveFix = GpsStatusRules.liveProvenance(fromLiveCallback = true, measurementAgeMs = 0),
            browsing = true,
        )
        assertEquals(GpsStatusKind.OK, here.kind)
        assertFalse(here.visible)
    }

    // 2. Long press: first valid gesture accepted, three duplicate callbacks rejected, release tap ignored.

    @Test
    fun firstLongPressIsAcceptedAndItsReleaseTapCannotCloseThePin() {
        val gate = MapPressGate()
        assertTrue(gate.tap(1_000L), "an ordinary tap before any long press is still a tap")
        assertTrue(gate.longPress(a, 2_000L))
        assertFalse(gate.tap(2_050L), "the finger-up after a long press is not a map tap")
        assertFalse(gate.longPress(a, 2_100L), "a duplicate began callback must not add a second pin")
        assertFalse(gate.longPress(a, 2_200L), "still the same gesture")
        assertTrue(gate.tap(3_000L), "a later intentional tap is allowed")
        assertTrue(gate.longPress(b, 4_000L), "a separate long press is a new pin")
        assertTrue(gate.tap(5_000L))
    }

    // 3. Whole-route framing: selected variant only, all real transit legs, stale request identity.

    private fun road(id: String, points: List<LatLng>) = Route(
        mode = TravelMode.DRIVE,
        polyline = points,
        distanceMeters = 1_000.0,
        typicalSeconds = 120.0,
        trafficSeconds = null,
        summary = null,
        maneuvers = mutableListOf(),
        source = "test",
        id = id,
    )

    @Test
    fun theWholeSelectedRoadRouteIncludesStartWaypointAndDestinationButNoOtherVariant() {
        val selected = road("r1", listOf(a, b, c))
        val otherEnd = LatLng(49.5970, 17.2570)
        val other = road("r2", listOf(a, otherEnd))
        val points = RouteFrame.drivingPoints(selected, a, listOf(b), d)
        assertTrue(points.containsAll(listOf(a, b, c, d)))
        assertFalse(points.contains(otherEnd), "the other variant must not leak in")
        assertEquals(c, RouteFrame.drivingPoints(selected, null, emptyList(), null).last())
    }

    @Test
    fun twoTransitLinesAndTheirTransferStopsAreAllFramed() {
        val walk = TransitLeg(true, "WALK", fromName = "Start", toName = "A", path = listOf(a, b))
        val first = TransitLeg(false, "TRAM", line = "2", path = listOf(b, c), tripId = "t1")
        first.stopTimes = listOf(
            TransitStop("1", "A", b.lat, b.lng, 1_000L, null, "1", false, 0),
            TransitStop("2", "B", c.lat, c.lng, 2_000L, null, "1", false, 1),
        )
        val transfer = TransitLeg(true, "WALK", fromName = "B", toName = "C", path = listOf(c, d))
        val second = TransitLeg(false, "BUS", line = "7", path = listOf(d, a), tripId = "t2")
        second.stopTimes = listOf(
            TransitStop("3", "C", d.lat, d.lng, 3_000L, null, "1", false, 0),
            TransitStop("4", "D", a.lat, a.lng, 4_000L, null, "1", false, 1),
        )
        val trip = TransitTrip(500L, 5_000L, 4_500.0, 1, listOf(walk, first, transfer, second), id = "service")
        val points = RouteFrame.transitPoints(trip, a, listOf(c), d)
        assertTrue(points.containsAll(listOf(a, b, c, d)))
        assertTrue(points.size >= 8, "both walk and ride shapes plus every stop must be present")
    }

    @Test
    fun aNewRouteSelectionGetsADifferentKeyAndCancelsTheOldFit() {
        val oldKey = RouteFrame.key("r1", null, transit = false, selected = 0)
        val newKey = RouteFrame.key("r2", null, transit = false, selected = 1)
        assertNotEquals(oldKey, newKey)
        assertNotEquals(RouteFrame.key(null, "t1", transit = true, selected = 0),
            RouteFrame.key(null, "t2", transit = true, selected = 1))

        val request = RouteFrameRequest()
        val oldToken = request.begin(oldKey)
        assertTrue(request.accepts(oldToken, oldKey))
        request.invalidate()
        assertFalse(request.accepts(oldToken, oldKey), "the old native fit must not run after a new selection")
        val newToken = request.begin(newKey)
        assertFalse(request.accepts(oldToken, newKey))
        assertTrue(request.accepts(newToken, newKey))
    }
}
