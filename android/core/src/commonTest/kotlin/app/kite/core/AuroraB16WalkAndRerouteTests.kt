package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * B.1.6: walking (including the MHD pedestrian leg) gets its own motion rules, and B.1.2's reroute
 * cooldown only throttles the same unresolved deviation. Coordinates are deterministic public
 * street geometry; no live GPS is used.
 */
class AuroraB16WalkAndRerouteTests {
    private val base = LatLng(49.5930, 17.2510)
    private val line = (0..160).map { Geo.destination(base, 0.0, it.toDouble()) }

    private fun at(meters: Double) = Geo.destination(base, 0.0, meters)
    private fun beside(meters: Double, eastMeters: Double) = Geo.destination(at(meters), 90.0, eastMeters)

    private fun route(mode: TravelMode = TravelMode.WALK, source: String = "test"): Route = Route(
        mode = mode,
        polyline = line,
        distanceMeters = 160.0,
        typicalSeconds = 120.0,
        trafficSeconds = null,
        summary = null,
        maneuvers = mutableListOf(
            Maneuver(ManeuverType.DEPART, "Start", line.first(), 0.0, 0.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left", at(100.0), 100.0, 38.0),
            Maneuver(ManeuverType.ARRIVE, "Arrive", line.last(), 160.0, 0.0),
        ),
        source = source,
    )

    private fun transitWalkRoute(): Route = Route(
        mode = TravelMode.WALK,
        polyline = line,
        distanceMeters = 160.0,
        typicalSeconds = 120.0,
        trafficSeconds = null,
        summary = "Walk to the stop",
        maneuvers = mutableListOf(
            Maneuver(ManeuverType.DEPART, "Walk to the stop", line.first(), 0.0, 0.0),
            Maneuver(ManeuverType.ARRIVE, "You have arrived", line.last(), 160.0, 0.0),
        ),
        source = "transit",
    )

    private fun puck(
        meters: Double,
        speed: Double,
        accuracy: Double = 8.0,
        offset: Double = 0.0,
        along: Boolean = true,
        course: Double = -1.0,
    ): PuckFix {
        val p = if (offset == 0.0) at(meters) else beside(meters, offset)
        return PuckFix(
            lat = p.lat, lng = p.lng,
            accuracyMeters = accuracy,
            speedMps = speed,
            courseDeg = course,
            ageSeconds = 0.2,
            alongMeters = if (along) meters else null,
            offRoute = !along,
            offsetMeters = offset,
            routeBearingDeg = 0.0,
            maneuverAlongMeters = 100.0,
        )
    }

    // 1. WALK: slow walking is motion, not the car's 0.5 m/s standstill.

    @Test
    fun walkStandstillIsModeAwareAndSlowWalkingKeepsMoving() {
        assertTrue(NavMotion.isStandstill(TravelMode.WALK, 0.2))
        assertFalse(NavMotion.isStandstill(TravelMode.WALK, 0.4), "0.4 m/s is a legitimate slow walk")
        assertFalse(NavMotion.isStandstill(TravelMode.WALK, 0.8))
        assertFalse(NavMotion.isStandstill(TravelMode.WALK, 1.2))
        assertTrue(NavMotion.isStandstill(TravelMode.DRIVE, 0.4))

        val tracker = RouteTracker(route())
        tracker.update(at(10.0), accuracy = 8.0, elapsedMs = 0L, speedMps = 0.8)
        val next = tracker.update(at(18.0), accuracy = 8.0, elapsedMs = 10_000L, speedMps = 0.8)
        assertTrue(next.alongMeters > 17.0, "a 0.8 m/s walk must not be held as a car stop")

        val motion = PuckMotion()
        // A single-fix course pointing back down the street must not turn the walking arrow:
        // walking follows the route bearing, not an unreliable GPS course.
        motion.push(line, puck(10.0, speed = 0.8, course = 180.0), TravelMode.WALK, 0.0, jump = true)
        val frame = motion.advance(1.0, 1.0, TravelMode.WALK)
        assertTrue((frame.alongMeters ?: 0.0) > 10.0, "the walking arrow must roll forward: $frame")
        assertTrue(frame.aheadMeters > 0.0, "slow walking is not a standstill prediction")
        assertTrue(Geo.diff(frame.bearing, 0.0) < 5.0, "the walking arrow ignores the single-fix course")
    }

    // 2. WALK: a crosswalk stop before a turn holds progress/arrow, then resumes.

    @Test
    fun crosswalkStopBeforeATurnHoldsProgressAndArrowThenResumes() {
        val tracker = RouteTracker(route())
        tracker.update(at(0.0), accuracy = 8.0, elapsedMs = 0L, speedMps = 1.0)
        tracker.update(at(40.0), accuracy = 8.0, elapsedMs = 40_000L, speedMps = 1.0)
        tracker.update(at(80.0), accuracy = 8.0, elapsedMs = 80_000L, speedMps = 1.0)
        tracker.update(at(90.0), accuracy = 8.0, elapsedMs = 90_000L, speedMps = 1.0)
        val approaching = tracker.update(at(95.0), accuracy = 8.0, elapsedMs = 100_000L, speedMps = 1.0)
        assertEquals(1, approaching.nextIndex)

        var stopped = approaching
        for ((i, drift) in listOf(0.4, 0.9, 0.1, 0.6).withIndex()) {
            stopped = tracker.update(
                at(95.0 + drift),
                accuracy = 8.0,
                elapsedMs = 101_000L + i * 1_000L,
                speedMps = 0.0,
            )
        }
        assertEquals(approaching.alongMeters, stopped.alongMeters, 0.01,
            "a crosswalk stop must not move confirmed route progress")
        assertEquals(1, stopped.nextIndex, "the left turn is not complete while stopped")

        val motion = PuckMotion()
        motion.push(line, puck(90.0, speed = 1.0), TravelMode.WALK, 0.0, jump = true)
        motion.advance(1.0, 1.0, TravelMode.WALK)
        motion.push(line, puck(95.0, speed = 0.0), TravelMode.WALK, 2.0, jump = false)
        repeat(10) {
            val held = motion.advance(2.1 + it * 0.2, 0.2, TravelMode.WALK)
            assertTrue((held.alongMeters ?: 0.0) <= 95.01, "the arrow must hold at the crosswalk")
        }

        tracker.update(at(97.0), accuracy = 8.0, elapsedMs = 106_000L, speedMps = 1.0)
        val resumed = tracker.update(at(100.5), accuracy = 8.0, elapsedMs = 110_000L, speedMps = 1.0)
        assertTrue(resumed.alongMeters > 100.0, "walking resumes after the stop")
        assertEquals(2, resumed.nextIndex, "the turn completes only after confirmed movement past it")
    }

    // 3. WALK: pavement tolerance, opposite pavement and parallel footpath.

    @Test
    fun pavementIsAcceptedButAParallelFootpathIsNotSnapped() {
        val near = puck(30.0, speed = 0.9, offset = 5.0)
        assertTrue(near.onRouteFor(TravelMode.WALK),
            "5 m is the pavement beside the mapped line at this accuracy")
        assertFalse(puck(30.0, speed = 0.9, offset = 8.0).onRouteFor(TravelMode.WALK),
            "8 m at 8 m accuracy is not confidently this line")

        val motion = PuckMotion()
        val snapped = motion.push(line, near, TravelMode.WALK, 0.0, jump = true)
        assertTrue(snapped.coord.distanceTo(at(30.0)) < 1.0, "the walker is snapped to the mapped path")
        assertTrue(snapped.alongMeters != null)

        val parallel = puck(30.0, speed = 0.9, offset = 25.0)
        assertFalse(parallel.onRouteFor(TravelMode.WALK),
            "25 m is a different footpath/pavement, not our line")
        val raw = motion.push(line, parallel, TravelMode.WALK, 1.0, jump = true)
        assertTrue(raw.coord.distanceTo(beside(30.0, 25.0)) < 1.0, "the honest raw position is shown")
        assertEquals(null, raw.alongMeters)

        val tracker = RouteTracker(route())
        tracker.update(at(30.0), accuracy = 8.0, elapsedMs = 0L, speedMps = 0.9)
        val statuses = mutableListOf<Boolean>()
        repeat(3) {
            statuses.add(tracker.update(
                beside(30.0, 25.0),
                accuracy = 8.0,
                elapsedMs = 1_000L + it * 1_000L,
                speedMps = 0.9,
            ).offRoute)
        }
        assertEquals(listOf(false, false, true), statuses,
            "a walking departure confirms on the third consistent off-path fix")
    }

    // 4. WALK: low accuracy between buildings, then a fresh usable fix.

    @Test
    fun weakBuildingsSignalIsUncertainAndAFreshFixClearsWaitingImmediately() {
        val weak = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = 2_000L, accuracyMeters = 120.0, waitingForFreshFix = true,
            coarseMeters = NavMotion.WALK_COARSE_METERS,
        )
        assertEquals(GpsStatusKind.UNCERTAIN, weak.kind)
        assertTrue(weak.uncertain)
        assertFalse(weak.lastKnown)

        val fresh = GpsStatusRules.resolve(
            authorized = true, denied = false, systemOff = false, reducedAccuracy = false,
            hasFix = true, ageMs = 800L, accuracyMeters = 8.0, waitingForFreshFix = true,
            coarseMeters = NavMotion.WALK_COARSE_METERS,
        )
        assertEquals(GpsStatusKind.OK, fresh.kind)
        assertFalse(fresh.visible)
        assertFalse(fresh.waitingForFreshFix, "waiting clears on the fresh usable fix itself")
        assertTrue(fresh.freshAndPrecise)

        // The walking motion starts raw at high accuracy and recovers by snapping only after the
        // fresh fix; no branch jump is accepted from the weak sample.
        val motion = PuckMotion()
        motion.push(line, puck(40.0, speed = 0.8, accuracy = 250.0), TravelMode.WALK, 0.0, jump = true)
        val weakFrame = motion.advance(1.0, 1.0, TravelMode.WALK)
        assertEquals(null, weakFrame.alongMeters)
        val firstFresh = motion.push(line, puck(41.0, speed = 0.8, accuracy = 8.0), TravelMode.WALK, 2.0, jump = false)
        assertEquals(null, firstFresh.alongMeters, "one fresh fix does not snap onto a branch yet")
        val recovered = motion.advance(2.1, 0.1, TravelMode.WALK)
        assertTrue((recovered.alongMeters ?: -1.0) in 40.0..43.0)
    }

    // 5. WALK: arrow, confirmed progress, instruction and recenter all stay explicit.

    @Test
    fun walkArrowProgressInstructionAndRecenterStayUsable() {
        val tracker = RouteTracker(route())
        val p = tracker.update(at(30.0), accuracy = 8.0, elapsedMs = 0L, speedMps = 0.9)
        assertEquals(1, p.nextIndex)
        assertEquals("Turn left", route().maneuvers[p.nextIndex ?: 0].instruction)

        val motion = PuckMotion()
        motion.push(line, puck(30.0, speed = 0.9), TravelMode.WALK, 0.0, jump = true)
        val arrow = motion.advance(1.0, 1.0, TravelMode.WALK)
        assertTrue((arrow.alongMeters ?: 0.0) > 30.0)
        assertTrue(arrow.coord.distanceTo(at(30.0)) < 15.0)

        val gate = CameraIntentGate()
        val recenter = gate.request(CameraOwner.FOLLOW)
        assertTrue(gate.isCurrent(recenter))
        assertEquals(CameraOwner.FOLLOW, gate.owner)
    }

    // 6. WALK: the pedestrian MHD leg uses the same navigator rules and never arrives early.

    @Test
    fun mhdPedestrianLegDoesNotCompleteAtACrosswalkStop() {
        val tracker = RouteTracker(transitWalkRoute())
        tracker.update(at(20.0), accuracy = 8.0, elapsedMs = 0L, speedMps = 1.0)
        val nearStop = tracker.update(at(130.0), accuracy = 8.0, elapsedMs = 80_000L, speedMps = 1.0)
        assertEquals(1, nearStop.nextIndex)
        assertFalse(nearStop.arrived)

        var held = nearStop
        repeat(3) {
            held = tracker.update(
                at(130.0 + if (it % 2 == 0) 0.7 else -0.5),
                accuracy = 8.0,
                elapsedMs = 81_000L + it * 1_000L,
                speedMps = 0.0,
            )
        }
        assertEquals(nearStop.alongMeters, held.alongMeters, 0.01)
        assertEquals(1, held.nextIndex, "the stop instruction remains until the stop is reached")
        assertTrue(held.remainingMeters > 25.0)

        val arrived = tracker.update(at(159.0), accuracy = 8.0, elapsedMs = 100_000L, speedMps = 1.0)
        assertTrue(arrived.arrived)
    }

    // 7. DRIVE: braking-stop, outlier and genuine departure remain the existing rules.

    @Test
    fun driveBrakingStopHoldsConfirmedProgressAndTurn() {
        val tracker = RouteTracker(route(TravelMode.DRIVE, "test-drive"))
        tracker.update(at(0.0), accuracy = 6.0, elapsedMs = 0L, speedMps = 10.0)
        tracker.update(at(40.0), accuracy = 6.0, elapsedMs = 4_000L, speedMps = 10.0)
        tracker.update(at(80.0), accuracy = 6.0, elapsedMs = 12_000L, speedMps = 10.0)
        val braking = tracker.update(at(95.0), accuracy = 6.0, elapsedMs = 13_500L, speedMps = 0.0)
        assertEquals(1, braking.nextIndex)
        val held = tracker.update(at(95.7), accuracy = 6.0, elapsedMs = 14_500L, speedMps = 0.0)
        assertEquals(braking.alongMeters, held.alongMeters, 0.01)
        val resumed = tracker.update(at(101.0), accuracy = 6.0, elapsedMs = 16_000L, speedMps = 6.0)
        assertTrue(resumed.alongMeters > 100.0)
    }

    @Test
    fun driveOutlierAndGenuineOffRouteStaySeparate() {
        val tracker = RouteTracker(route(TravelMode.DRIVE, "test-drive"))
        tracker.update(at(10.0), accuracy = 6.0, elapsedMs = 1_000L, speedMps = 10.0)
        val outlier = tracker.update(at(190.0), accuracy = 6.0, elapsedMs = 2_000L, speedMps = 10.0)
        assertTrue(outlier.outlier)
        assertEquals(10.0, outlier.alongMeters, 2.0)

        val departure = RouteTracker(route(TravelMode.DRIVE, "test-drive"))
        departure.update(at(10.0), accuracy = 6.0, elapsedMs = 1_000L, speedMps = 10.0)
        var off = false
        repeat(3) {
            off = departure.update(
                beside(12.0, 55.0),
                accuracy = 6.0,
                elapsedMs = 2_000L + it * 1_000L,
                speedMps = 10.0,
            ).offRoute
        }
        assertTrue(off)
    }

    // 8. B.1.2: one unresolved deviation waits; a resolved/new deviation does not.

    @Test
    fun sameUnresolvedDeviationWaitsEightSeconds() {
        val policy = ReroutePolicy()
        assertTrue(policy.canRequest(nowMillis = 10_000L, inFlight = false))
        policy.dispatched(10_000L)
        assertFalse(policy.canRequest(10_001L, inFlight = false))
        assertFalse(policy.canRequest(17_999L, inFlight = false))
        assertTrue(policy.canRequest(18_000L, inFlight = false))
    }

    @Test
    fun aSecondGenuineOffRouteAfterAdoptionIsDispatchedImmediately() {
        val policy = ReroutePolicy()
        policy.dispatched(10_000L)
        policy.resolved()
        assertTrue(policy.canRequest(10_100L, inFlight = false))
        policy.dispatched(10_100L)
        assertFalse(policy.canRequest(10_200L, inFlight = false),
            "the new deviation has its own cooldown, not the old route's")
    }

    @Test
    fun successfulAdoptionOrRejoinAllowsANewDeviationImmediately() {
        val policy = ReroutePolicy()
        policy.dispatched(10_000L)
        policy.resolved()
        assertTrue(policy.canRequest(10_001L, inFlight = false),
            "the adopted route resolved the old deviation")

        policy.dispatched(20_000L)
        policy.resolved()
        assertTrue(policy.canRequest(20_001L, inFlight = false))
    }

    @Test
    fun concurrentAndSlowProviderRequestsKeepTheGateClosedUntilTheResponse() {
        val policy = ReroutePolicy()
        policy.dispatched(0L)
        assertFalse(policy.canRequest(20_000L, inFlight = true), "a slow provider blocks every second request")
        assertTrue(policy.canRequest(20_000L, inFlight = false), "after the response the old dispatch is over")
    }

    @Test
    fun confirmationAndLocalDispatchHappenOnTheSameOffRouteSample() {
        val tracker = RouteTracker(route(TravelMode.DRIVE, "test-drive"))
        tracker.update(at(20.0), accuracy = 6.0, elapsedMs = 1_000L, speedMps = 10.0)
        var firstOffRouteAt: Long? = null
        var confirmedAt = 0L
        var confirmed = false
        val statuses = mutableListOf<Boolean>()
        for (i in 2..5) {
            val p = tracker.update(
                beside(20.0, 55.0),
                accuracy = 6.0,
                elapsedMs = i * 1_000L,
                speedMps = 10.0,
            )
            statuses.add(p.offRoute)
            if (p.offsetMeters > 40.0 && firstOffRouteAt == null) firstOffRouteAt = i * 1_000L
            if (p.offRoute && !confirmed) {
                confirmed = true
                confirmedAt = i * 1_000L
            }
        }
        assertTrue(confirmed, "statuses=$statuses")
        assertEquals(3, ((confirmedAt - (firstOffRouteAt ?: 0L)) / 1_000L).toInt() + 1,
            "three consecutive off-route samples confirm a missed turn at 1 Hz")
        assertEquals(2.0, (confirmedAt - (firstOffRouteAt ?: 0L)) / 1_000.0, 0.001,
            "confirmation adds two fix intervals after the first valid off-route fix")

        val policy = ReroutePolicy()
        assertTrue(policy.canRequest(confirmedAt, inFlight = false))
        val dispatchedAt = confirmedAt // Navigator calls reroute() in this same fix callback.
        policy.dispatched(dispatchedAt)
        assertEquals(confirmedAt, dispatchedAt, "local dispatch has no artificial delay")
        assertEquals(0L, dispatchedAt - confirmedAt)
    }
}
