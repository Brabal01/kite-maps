package app.kite.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage A regression suite: the exact failures reported from the field.
 *
 * Deterministic and offline. Coordinates are public Olomouc street geometry, not a user trace.
 * These tests first ran red against the extracted baseline behaviour (cached fix not delivered,
 * stale recenter accepted, stale fix still interpolated, MapKit camera far too close).
 */
class AuroraGpsStageATests {
    // Ječmínkova / Americká area, public street geometry only.
    private val base = LatLng(49.5930, 17.2510)
    private val northSouth = (0..20).map { Geo.destination(base, 0.0, it * 10.0) }
    private val eastWest = (0..20).map { Geo.destination(base, 90.0, it * 10.0) }

    private fun north(meters: Double) = Geo.destination(base, 0.0, meters)

    private fun fixAt(
        meters: Double,
        speed: Double = 1.4,
        age: Double = 0.2,
        course: Double = 0.0,
        offRoute: Boolean = false,
        offset: Double = 0.0,
    ): PuckFix {
        val p = north(meters)
        return PuckFix(
            lat = p.lat,
            lng = p.lng,
            accuracyMeters = 6.0,
            speedMps = speed,
            courseDeg = course,
            ageSeconds = age,
            alongMeters = meters,
            offRoute = offRoute,
            offsetMeters = offset,
            routeBearingDeg = 0.0,
        )
    }

    // 1. Cold start: the cached fix must reach observers once, like a live fix.

    private data class TestFix(val lat: Double, val lng: Double, val accuracy: Double, val elapsed: Long)

    private fun intake(now: () -> Long) = LocationIntake<TestFix>(
        sampleOf = { GpsSample(it.lat, it.lng, it.accuracy, it.elapsed) },
        nowElapsedMs = now,
        maxAgeMs = 120_000L,
    )

    @Test
    fun coldStartCachedFixIsDeliveredExactlyOnce() {
        var now = 1_000_000L
        val phone = intake { now }
        val cached = TestFix(49.5930, 17.2510, 8.0, now - 15_000L)

        val seeded = phone.seedKnown(cached)
        assertEquals(cached, seeded, "the cached fix must be published, not only stored")
        assertEquals(cached, phone.last)
        assertNull(phone.seedKnown(cached), "a second cold-start seed must not publish twice")

        now += 1_000L
        val live = TestFix(49.5931, 17.2510, 6.0, now)
        assertEquals(live, phone.offer(live, fromGps = true), "the first live fix must be published")
        assertEquals(live, phone.last)
    }

    @Test
    fun staleCachedFixIsNeverPresentedAsHereNow() {
        val now = 1_000_000L
        val phone = intake { now }
        val tooOld = TestFix(49.5930, 17.2510, 8.0, now - 180_000L)
        assertNull(phone.seedKnown(tooOld))
        assertNull(phone.last)
    }

    // 2. Recenter intent: stale waits, fresh applies once, gesture cancels, timeout does not.

    private fun recenterFix(ageMs: Long, accuracy: Double = 8.0) =
        RecenterFix(base.lat, base.lng, ageMs, accuracy)

    @Test
    fun aStaleFixDoesNotSatisfyCentreOnMe() {
        val intent = RecenterIntent()
        assertFalse(intent.request(recenterFix(90_000L), mapReady = true))
        assertTrue(intent.waiting)
        assertFalse(intent.onFix(recenterFix(90_000L)))
        assertTrue(intent.waiting, "a two-minute-old route origin is not here-now")
        assertTrue(intent.onFix(recenterFix(2_000L)))
        assertFalse(intent.waiting)
    }

    @Test
    fun aRequestForAZeroSizedMapWaitsForTheMap() {
        val intent = RecenterIntent()
        assertFalse(intent.request(recenterFix(1_000L), mapReady = false))
        assertTrue(intent.waiting)
        assertFalse(intent.onMapReady(null))
        assertTrue(intent.waiting)
        assertTrue(intent.onMapReady(recenterFix(1_000L)))
        assertFalse(intent.waiting)
        assertFalse(intent.onMapReady(recenterFix(1_000L)), "the first real layout applies exactly once")
    }

    @Test
    fun aLaterManualGestureCancelsTheWaitingRequest() {
        val intent = RecenterIntent()
        assertFalse(intent.request(recenterFix(60_000L), mapReady = true))
        intent.onManualGesture()
        assertFalse(intent.waiting)
        assertFalse(intent.onFix(recenterFix(500L)), "the old tap must not steal the user's new pan")
    }

    @Test
    fun theStatusTimeoutKeepsTheUsersRequest() {
        val intent = RecenterIntent()
        assertFalse(intent.request(recenterFix(60_000L), mapReady = true))
        intent.onTimeout()
        assertTrue(intent.waiting, "a slow fix must still centre once when it arrives")
        assertTrue(intent.onFix(recenterFix(800L)))
    }

    // 3. Three fresh fixes, a standstill and one old fix on Ječmínkova/Americká.

    @Test
    fun standingPuckDoesNotAdvanceAndAStaleFixDoesNotDragIt() {
        val motion = PuckMotion()
        var t = 0.0
        motion.push(northSouth, fixAt(10.0), TravelMode.WALK, t, jump = true)
        t += 1.0
        motion.push(northSouth, fixAt(20.0), TravelMode.WALK, t, jump = false)
        t += 1.0
        motion.advance(t, 1.0, TravelMode.WALK)
        motion.push(northSouth, fixAt(30.0), TravelMode.WALK, t, jump = false)
        t += 1.0
        motion.advance(t, 1.0, TravelMode.WALK)

        // Standing still for several fixes, with normal GPS jitter around the same spot.
        for (i in 1..5) {
            t += 1.0
            motion.push(northSouth, fixAt(30.0 + if (i % 2 == 0) 1.5 else -1.5, speed = 0.0), TravelMode.WALK, t, jump = false)
            val held = motion.advance(t, 1.0, TravelMode.WALK)
            assertEquals(0.0, held.aheadMeters, 0.001, "no forward roll at a standstill")
        }
        val standing = motion.advance(t, 3.0, TravelMode.WALK)
        assertTrue(standing.coord.distanceTo(north(30.0)) < 3.0, "the standing puck must stay where the user stands")

        // One old fix jumps 60 m ahead (tunnel/cached sample). Prediction is off and the puck must not ease there.
        t += 1.0
        motion.push(northSouth, fixAt(90.0, speed = 1.4, age = 6.0), TravelMode.WALK, t, jump = false)
        val stale = motion.advance(t, 2.0, TravelMode.WALK)
        assertEquals(0.0, stale.aheadMeters, 0.001, "a stale fix gets no prediction")
        assertTrue(stale.coord.distanceTo(standing.coord) < 0.5, "a stale sample must not drag the displayed puck")
        assertTrue(stale.coord.distanceTo(north(90.0)) > 30.0, "the old sample must not become the here-now point")
    }

    @Test
    fun aParallelStreetFixIsNotSnappedToTheWrongBranch() {
        val motion = PuckMotion()
        // 20 m off the route: the opposite pavement, still physically on this street.
        val near = Geo.destination(Geo.destination(base, 90.0, 80.0), 0.0, 20.0)
        val snapped = motion.push(
            eastWest,
            PuckFix(near.lat, near.lng, 8.0, 0.0, -1.0, 0.2, 80.0, offRoute = false, offsetMeters = 20.0, routeBearingDeg = 90.0),
            TravelMode.DRIVE, 0.0, jump = true,
        )
        assertTrue(snapped.coord.distanceTo(Geo.destination(base, 90.0, 80.0)) < 1.0, "an on-route fix is snapped onto the route line")
        assertTrue(snapped.coord.distanceTo(near) in 15.0..25.0, "the opposite pavement is projected, not jumped")

        // 80 m off: a genuinely parallel street. The honest raw point is shown, never another branch.
        val far = Geo.destination(Geo.destination(base, 90.0, 80.0), 0.0, 80.0)
        val raw = motion.push(
            eastWest,
            PuckFix(far.lat, far.lng, 12.0, 0.0, -1.0, 0.2, null, offRoute = true, offsetMeters = 80.0, routeBearingDeg = 90.0),
            TravelMode.DRIVE, 1.0, jump = true,
        )
        assertTrue(raw.coord.distanceTo(far) < 1.0, "an off-route fix must show the true position")
        assertNull(raw.alongMeters)
    }

    // 4. MapKit follow camera: 30 m before Ječmínkova, 3D, zoom 17.5, top 480 / bottom 100.

    @Test
    fun mapKitZoomDistanceKeepsTheMapLibreWidth() {
        val width = 390.0
        val height = 844.0
        val z = 17.5
        val d = AppleCameraMath.distanceForZoom(z, base.lat, width, height)
        val shownWidth = 2.0 * d * tan(AppleCameraMath.VERTICAL_FOV_DEGREES * PI / 360.0) * width / height
        val expected = 40_075_016.686 * cos(base.lat * PI / 180.0) * width / (512.0 * 2.0.pow(z))
        assertEquals(expected, shownWidth, expected * 0.01, "Apple must show the width the zoom asks for")
        assertEquals(z, AppleCameraMath.zoomForDistance(d, base.lat, width, height), 0.001)
    }

    @Test
    fun pitchedFollowTargetProjectsThePuckIntoTheFreeViewport() {
        val width = 390.0
        val height = 844.0
        val z = 17.5
        val topPad = 480.0
        val bottomPad = 100.0
        val d = AppleCameraMath.distanceForZoom(z, base.lat, width, height)
        val target = AppleCameraMath.adjustedCenter(
            base.lat, base.lng, z, bearing = 0.0, pitch = 50.0,
            topPad = topPad, bottomPad = bottomPad, widthPt = width, heightPt = height,
        )
        val shift = LatLng(base.lat, base.lng).distanceTo(LatLng(target.lat, target.lng))
        val offset = AppleCameraMath.projectedOffsetPoints(shift, d, pitch = 50.0, heightPt = height)
        val wanted = (height + topPad - bottomPad) / 2.0 - height / 2.0
        assertTrue(offset.isFinite())
        assertEquals(wanted, offset, 3.0, "puck must land at the centre of the padded viewport")

        // The same anchor in plan view and at the upper end of the 3D range.
        val flatTarget = AppleCameraMath.adjustedCenter(
            base.lat, base.lng, z, bearing = 0.0, pitch = 0.0,
            topPad = topPad, bottomPad = bottomPad, widthPt = width, heightPt = height,
        )
        val flatShift = LatLng(base.lat, base.lng).distanceTo(LatLng(flatTarget.lat, flatTarget.lng))
        assertEquals(wanted, AppleCameraMath.projectedOffsetPoints(flatShift, d, 0.0, height), 3.0)

        val steepTarget = AppleCameraMath.adjustedCenter(
            base.lat, base.lng, z, bearing = 37.0, pitch = 55.0,
            topPad = topPad, bottomPad = bottomPad, widthPt = width, heightPt = height,
        )
        val steepShift = LatLng(base.lat, base.lng).distanceTo(LatLng(steepTarget.lat, steepTarget.lng))
        assertEquals(wanted, AppleCameraMath.projectedOffsetPoints(steepShift, d, 55.0, height), 3.0)
        // The target moves along the heading, not sideways into a different street.
        val movedBearing = Geo.bearing(base, LatLng(steepTarget.lat, steepTarget.lng))
        assertEquals(37.0, movedBearing % 360.0, 1.0)
    }

    @Test
    fun aRouteFitKeepsTheWholeRouteInsideTheViewport() {
        // A 5 km plan: the fit zoom must correspond to a camera distance that really shows it.
        val width = 390.0
        val height = 844.0
        val route = listOf(Geo.destination(base, 45.0, 0.0), Geo.destination(base, 45.0, 5_000.0))
        val boundsMeters = route.first().distanceTo(route.last())
        val fitZoom = AppleCameraMath.zoomForWidth(boundsMeters, base.lat, width)
        val d = AppleCameraMath.distanceForZoom(fitZoom, base.lat, width, height)
        val shownWidth = 2.0 * d * tan(AppleCameraMath.VERTICAL_FOV_DEGREES * PI / 360.0) * width / height
        assertTrue(shownWidth >= boundsMeters * 0.99, "the route must not stick out: $shownWidth of $boundsMeters")
    }
}
