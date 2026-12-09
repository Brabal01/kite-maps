package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stage B.1 field regression: camera ownership, braking before a turn, outliers and HUD priority. */
class AuroraStageB1FieldTests {
    private val base = LatLng(49.5930, 17.2510)
    private val line = (0..240).map { Geo.destination(base, 0.0, it.toDouble()) }

    private fun at(meters: Double) = Geo.destination(base, 0.0, meters)

    private fun fix(
        along: Double,
        speed: Double,
        age: Double = 0.2,
        accuracy: Double = 6.0,
        maneuver: Double? = 100.0,
        onRoute: Boolean = true,
        offset: Double = 0.0,
        keepAlongOffRoute: Boolean = false,
        bearing: Double = 0.0,
    ): PuckFix {
        val p = at(along)
        return PuckFix(
            lat = p.lat, lng = p.lng,
            accuracyMeters = accuracy,
            speedMps = speed,
            courseDeg = 0.0,
            ageSeconds = age,
            alongMeters = if (onRoute || keepAlongOffRoute) along else null,
            offRoute = !onRoute,
            offsetMeters = offset,
            routeBearingDeg = bearing,
            maneuverAlongMeters = maneuver,
        )
    }

    // 1. Braking before a left turn: every frame must stay before the confirmed stop/boundary.

    @Test
    fun brakingToStopNeverAnimatesTheArrowThroughTheNextTurn() {
        val motion = PuckMotion()
        motion.push(line, fix(80.0, speed = 12.0), TravelMode.DRIVE, 0.0, jump = true)
        var t = 0.0
        var maxAlong = 80.0
        repeat(10) {
            t += 0.1
            maxAlong = maxOf(maxAlong, motion.advance(t, 0.1, TravelMode.DRIVE).alongMeters ?: 0.0)
        }
        assertTrue(maxAlong < 100.0, "coasting must not cross the junction boundary: $maxAlong")

        // The credible stop arrives after a short gap and is one metre before the stop position.
        val stopped = motion.push(line, fix(97.0, speed = 0.0, age = 0.2), TravelMode.DRIVE, 1.0, jump = false)
        assertEquals(97.0, stopped.alongMeters ?: -1.0, 0.01)
        repeat(20) {
            t += 0.05
            val f = motion.advance(t, 0.05, TravelMode.DRIVE)
            assertTrue((f.alongMeters ?: 0.0) <= 97.01, "no overshoot after the stop sample: ${f.alongMeters}")
        }
    }

    @Test
    fun aConfirmedStopHoldsThePuckAndPanelAnchorThroughJitterThenDrivesOff() {
        val motion = PuckMotion()
        motion.push(line, fix(80.0, speed = 12.0), TravelMode.DRIVE, 0.0, jump = true)
        var t = 0.0
        repeat(8) { t += 0.1; motion.advance(t, 0.1, TravelMode.DRIVE) }

        val stopped = motion.push(
            line, fix(97.0, speed = 0.0, accuracy = 12.0), TravelMode.DRIVE, t + 0.2, jump = false,
        )
        val held = stopped.coord
        assertEquals(97.0, stopped.alongMeters ?: -1.0, 0.01)

        // Repeated stationary fixes with +/-2.5 m along-route noise must not move the accepted
        // anchor or rebuild a different camera target. The panel may open and close at the stop.
        repeat(8) { i ->
            t += 0.5
            val jitter = if (i % 2 == 0) 94.5 else 99.5
            motion.push(
                line, fix(jitter, speed = 0.0, accuracy = 12.0, bearing = if (i % 2 == 0) 8.0 else -3.0),
                TravelMode.DRIVE, t, jump = false,
            )
            val frame = motion.advance(t + 0.5, 0.5, TravelMode.DRIVE)
            assertEquals(97.0, frame.alongMeters ?: -1.0, 0.01, "stationary anchor drifted at frame $i")
            assertEquals(0.0, frame.coord.distanceTo(held), 0.01, "stationary puck moved at frame $i")
            assertEquals(0.0, frame.bearing, 0.01, "stationary route bearing noise leaked into the puck at frame $i")
        }
        // A weaker 0-speed fix remains noise at the accepted stop, not a new camera target.
        motion.push(line, fix(94.0, speed = 0.0, accuracy = 80.0), TravelMode.DRIVE, t + 0.5, jump = false)
        val weak = motion.advance(t + 1.0, 0.5, TravelMode.DRIVE)
        assertEquals(97.0, weak.alongMeters ?: -1.0, 0.01, "a poor-accuracy stop fix must not move the anchor")
        assertEquals(0.0, weak.coord.distanceTo(held), 0.01)

        val closed = NavHudLayout.anchor(844f, NavHudLayout.bottomInsetDp(84f, 34f))
        val open = NavHudLayout.anchor(844f, NavHudLayout.bottomInsetDp(300f, 34f))
        assertTrue(open.centerY < closed.centerY)
        assertTrue(closed.centerY + NavHudLayout.PUCK_HALF_DP + NavHudLayout.PANEL_CLEARANCE_DP <= 844f - closed.bottomPadding)
        assertTrue(open.centerY + NavHudLayout.PUCK_HALF_DP + NavHudLayout.PANEL_CLEARANCE_DP <= 844f - open.bottomPadding)

        // A genuine drive-off clears the hold and moves smoothly; a confirmed stop does not stick.
        motion.push(
            line, fix(101.0, speed = 5.0, accuracy = 8.0), TravelMode.DRIVE, t + 1.0, jump = false,
        )
        val resumed = motion.advance(t + 2.0, 1.0, TravelMode.DRIVE)
        assertTrue((resumed.alongMeters ?: 0.0) > 97.5, "drive-off must resume after the stationary hold")
    }

    @Test
    fun aLateButCredibleStopStillCancelsCoastingImmediately() {
        val motion = PuckMotion()
        motion.push(line, fix(80.0, speed = 12.0), TravelMode.DRIVE, 0.0, jump = true)
        var t = 0.0
        repeat(8) {
            t += 0.1
            motion.advance(t, 0.1, TravelMode.DRIVE)
        }
        // Receipt is late (2 s age), but speed 0 and a good on-route accuracy is still a stop.
        val stopped = motion.push(line, fix(96.0, speed = 0.0, age = 2.0), TravelMode.DRIVE, 0.8, jump = false)
        assertEquals(96.0, stopped.alongMeters ?: -1.0, 0.01)
        repeat(20) {
            t += 0.05
            assertEquals(96.0, motion.advance(t, 0.05, TravelMode.DRIVE).alongMeters ?: -1.0, 0.01)
        }
    }

    @Test
    fun aCrediblePullAwayResumesWithoutStickingAtTheBoundary() {
        val motion = PuckMotion()
        motion.push(line, fix(80.0, speed = 8.0), TravelMode.DRIVE, 0.0, jump = true)
        var t = 0.0
        repeat(5) { t += 0.1; motion.advance(t, 0.1, TravelMode.DRIVE) }
        motion.push(line, fix(95.0, speed = 0.0), TravelMode.DRIVE, 0.5, jump = false)
        t += 0.1
        motion.advance(t, 0.1, TravelMode.DRIVE)
        motion.push(line, fix(99.0, speed = 5.0, maneuver = 130.0), TravelMode.DRIVE, t + 1.0, jump = false)
        t += 1.0
        val resumed = motion.advance(t + 0.5, 0.5, TravelMode.DRIVE)
        assertTrue((resumed.alongMeters ?: 0.0) > 96.0, "a confirmed moving fix must resume the arrow")
    }

    @Test
    fun deceleratingApproachTwelveToFiveToZeroNeverOvershootsTheTurn() {
        val motion = PuckMotion()
        motion.push(line, fix(70.0, speed = 12.0), TravelMode.DRIVE, 0.0, jump = true)
        var t = 0.0
        repeat(5) { t += 0.1; motion.advance(t, 0.1, TravelMode.DRIVE) }
        motion.push(line, fix(82.0, speed = 5.0), TravelMode.DRIVE, 0.5, jump = false)
        var maxAlong = 70.0
        repeat(10) {
            t += 0.1
            maxAlong = maxOf(maxAlong, motion.advance(t, 0.1, TravelMode.DRIVE).alongMeters ?: 0.0)
        }
        assertTrue(maxAlong < 100.0, "12 -> 5 m/s must stop extrapolating across the turn: $maxAlong")
        val stopped = motion.push(line, fix(96.0, speed = 0.0), TravelMode.DRIVE, t, jump = false)
        assertEquals(96.0, stopped.alongMeters ?: -1.0, 0.01)
        repeat(20) {
            t += 0.05
            assertTrue((motion.advance(t, 0.05, TravelMode.DRIVE).alongMeters ?: 0.0) <= 96.01)
        }
    }

    @Test
    fun aLateStopSlightlyOffRouteFreezesTheRemainingCoast() {
        val motion = PuckMotion()
        motion.push(line, fix(80.0, speed = 12.0), TravelMode.DRIVE, 0.0, jump = true)
        var t = 0.0
        repeat(8) { t += 0.1; motion.advance(t, 0.1, TravelMode.DRIVE) }
        val stopped = motion.push(
            line,
            fix(96.0, speed = 0.0, age = 2.0, onRoute = false, offset = 45.0, keepAlongOffRoute = true),
            TravelMode.DRIVE, t, jump = false,
        )
        val frozen = stopped.coord
        repeat(20) {
            t += 0.05
            val f = motion.advance(t, 0.05, TravelMode.DRIVE)
            assertTrue(f.coord.distanceTo(frozen) < 0.01, "a wide-pocket stop must not keep coasting")
        }
    }

    // Route estimation while GPS is missing must stop at the next real turn, not just at the
    // end of the route.

    @Test
    fun routeEstimationStopsBeforeTheNextTurn() {
        assertEquals(90.0, RouteEstimation.along(80.0, 10.0, 1.0, nextTurnAlong = 100.0,
            decelerating = false) ?: -1.0, 0.001)
        assertNull(RouteEstimation.along(80.0, 10.0, 2.0, nextTurnAlong = 100.0,
            decelerating = false), "the proposed estimate would cross the left turn")
        assertNull(RouteEstimation.along(80.0, 10.0, 0.5, nextTurnAlong = 100.0,
            decelerating = true), "a braking vehicle must stop estimating")
        assertEquals(104.0, RouteEstimation.along(80.0, 12.0, 2.0, nextTurnAlong = null,
            decelerating = false) ?: -1.0, 0.001)
        val maneuvers = listOf(
            Maneuver(ManeuverType.DEPART, "Start", line.first(), 0.0, 0.0),
            Maneuver(ManeuverType.STRAIGHT, "Continue", at(40.0), 40.0, 60.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left", at(100.0), 100.0, 40.0),
        )
        assertEquals(100.0, RouteEstimation.nextTurn(maneuvers, 30.0) ?: -1.0, 0.001,
            "a straight step is not a tunnel boundary")
        assertNull(RouteEstimation.nextTurn(maneuvers, 110.0))
    }

    // 2. Route matching: one outlier does not snap progress to a far branch; a genuine departure
    // still becomes off-route after consecutive evidence.

    private fun trackerRoute(): Route = Route(
        mode = TravelMode.DRIVE,
        polyline = line,
        distanceMeters = Geo.length(line),
        typicalSeconds = 60.0,
        trafficSeconds = null,
        summary = null,
        maneuvers = mutableListOf(
            Maneuver(ManeuverType.DEPART, "Start", line.first(), 0.0, 0.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left", at(100.0), 100.0, 38.0),
            Maneuver(ManeuverType.ARRIVE, "Arrive", line.last(), Geo.length(line), 0.0),
        ),
        source = "test",
    )

    @Test
    fun oneOutlierPastTheJunctionDoesNotMoveConfirmedProgress() {
        val tracker = RouteTracker(trackerRoute())
        val first = tracker.update(at(10.0), accuracy = 6.0, elapsedMs = 1_000L)
        assertEquals(10.0, first.alongMeters, 2.0)
        val outlier = tracker.update(at(190.0), accuracy = 6.0, elapsedMs = 2_000L)
        assertTrue(outlier.outlier, "the rejected jump is marked for the puck/camera path")
        assertEquals(first.alongMeters, outlier.alongMeters, 0.01,
            "a single impossible jump keeps the last confirmed route progress")
        val next = tracker.update(at(12.0), accuracy = 6.0, elapsedMs = 3_000L)
        assertEquals(12.0, next.alongMeters, 2.0)
    }

    @Test
    fun genuineConsecutiveDepartureStillBecomesOffRoute() {
        val tracker = RouteTracker(trackerRoute())
        tracker.update(at(10.0), accuracy = 6.0, elapsedMs = 1_000L)
        // 35 m to the side of the route is a real parallel-street/off-route departure.
        var off = false
        var t = 2_000L
        repeat(4) {
            t += 1_000L
            off = tracker.update(
                Geo.destination(at(12.0), 90.0, 90.0),
                accuracy = 6.0,
                elapsedMs = t,
            ).offRoute
        }
        assertTrue(off, "several consistent off-route fixes must still trigger route departure")
    }

    // 3. Camera: only the latest explicit intent may claim the next move.

    @Test
    fun rapidSwipePanWholeRouteRecenterLeavesOnlyRecenterCurrent() {
        val gate = CameraIntentGate()
        val preview = gate.request(CameraOwner.PREVIEW)
        val manual = gate.request(CameraOwner.MANUAL)
        val overview = gate.request(CameraOwner.OVERVIEW)
        val follow = gate.request(CameraOwner.FOLLOW)
        assertFalse(gate.isCurrent(preview))
        assertFalse(gate.isCurrent(manual))
        assertFalse(gate.isCurrent(overview))
        assertTrue(gate.isCurrent(follow))
        assertEquals(CameraOwner.FOLLOW, gate.owner)
        gate.invalidate()
        assertFalse(gate.isCurrent(follow), "a new map/route instance voids the old ticket")
    }

    @Test
    fun aDeferredIntentRemainsTheOnlyCurrentIntentUntilItIsApplied() {
        val gate = CameraIntentGate()
        val overview = gate.request(CameraOwner.OVERVIEW)
        assertTrue(gate.isCurrent(overview))
        // A layout/renderer invalidation must not resurrect an older preview.
        gate.invalidate()
        assertFalse(gate.isCurrent(overview))
        val follow = gate.request(CameraOwner.FOLLOW)
        assertTrue(gate.isCurrent(follow))
    }

    // 4. Driving HUD priority: iPhone 14, short height, large text, light/dark.

    @Test
    fun iPhone14KeepsEveryCriticalDrivingElement() {
        for (dark in listOf(false, true)) {
            val hud = DrivingLayout.visible(
                heightDp = 844f, fontScale = 1f,
                hasLanes = true, hasWarning = true, hasGps = true, dark = dark,
            )
            assertTrue(DrivingHudItem.ARROW in hud)
            assertTrue(DrivingHudItem.ACTIVE_ROUTE in hud)
            assertTrue(DrivingHudItem.BANNER in hud)
            assertTrue(DrivingHudItem.LANES in hud)
            assertTrue(DrivingHudItem.THEN in hud)
            assertTrue(DrivingHudItem.SPEED_LIMIT in hud)
            assertTrue(DrivingHudItem.WARNING in hud)
            assertTrue(DrivingHudItem.GPS in hud)
            assertTrue(DrivingHudItem.RECENTER in hud)
        }
    }

    @Test
    fun shortHeightLargeTextAndNoLanesShedOnlySecondaryThenDetail() {
        val short = DrivingLayout.visible(600f, 1f, hasLanes = true, hasWarning = true, hasGps = true)
        assertTrue(DrivingHudItem.THEN !in short)
        assertTrue(DrivingHudItem.BANNER in short && DrivingHudItem.LANES in short && DrivingHudItem.RECENTER in short)
        val large = DrivingLayout.visible(844f, 1.5f, hasLanes = true, hasWarning = false, hasGps = true)
        assertTrue(DrivingHudItem.THEN !in large)
        val noLanes = DrivingLayout.visible(844f, 1f, hasLanes = false, hasWarning = true, hasGps = true)
        assertTrue(DrivingHudItem.LANES !in noLanes)
        assertTrue(DrivingHudItem.BANNER in noLanes && DrivingHudItem.SPEED_LIMIT in noLanes)
    }
}
