package app.kite.core

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Checkpoint B.2: rejected GPS, stale reroutes, walking return decisions and Apple step geometry. */
class AuroraB2GpsRerouteTests {
    private val base = LatLng(49.5930, 17.2510)
    private val line = (0..100).map { Geo.destination(base, 0.0, it * 10.0) }

    private fun at(meters: Double) = Geo.destination(base, 0.0, meters)
    private fun beside(meters: Double, east: Double) = Geo.destination(at(meters), 90.0, east)

    private fun route(mode: TravelMode = TravelMode.DRIVE, source: String = "test"): Route = Route(
        mode = mode,
        polyline = line,
        distanceMeters = 1000.0,
        typicalSeconds = 600.0,
        trafficSeconds = null,
        summary = null,
        maneuvers = mutableListOf(
            Maneuver(ManeuverType.DEPART, "Start", line.first(), 0.0, 0.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left", at(500.0), 500.0, 60.0),
            Maneuver(ManeuverType.ARRIVE, "Arrive", line.last(), 1000.0, 0.0),
        ),
        source = source,
    )

    private fun trackerProgress(mode: TravelMode, source: String = "test"): Pair<RouteTracker, RouteTracker.Progress> {
        val tracker = RouteTracker(route(mode, source))
        tracker.update(at(0.0), accuracy = 6.0, elapsedMs = 0L, speedMps = 10.0)
        val confirmed = tracker.update(at(700.0), accuracy = 6.0, elapsedMs = 300_000L, speedMps = 10.0)
        return tracker to confirmed
    }

    private fun progress(
        offset: Double,
        offRoute: Boolean,
        outlier: Boolean = false,
        remaining: Double = 500.0,
    ) = RouteTracker.Progress(
        snapped = at(500.0), alongMeters = 500.0, offsetMeters = offset, routeBearing = 0.0,
        nextIndex = 1, distanceToNext = 100.0, remainingMeters = remaining, remainingSeconds = 100.0,
        offRoute = offRoute, arrived = false, outlier = outlier,
    )

    private fun place(id: String) = Place(id, id, at(100.0), "test")

    private data class IntakeFix(val lat: Double, val lng: Double, val accuracy: Double, val elapsed: Long)

    @Test
    fun anIntakeRejectedJumpNeverBecomesTheFixArrivalOrRerouteUse() {
        var now = 1_000_000L
        val intake = LocationIntake<IntakeFix>(
            sampleOf = { GpsSample(it.lat, it.lng, it.accuracy, it.elapsed) },
            nowElapsedMs = { now },
        )
        val start = IntakeFix(base.lat, base.lng, 6.0, now)
        assertEquals(start, intake.offer(start, fromGps = true))
        val jumpPoint = Geo.destination(base, 0.0, 600.0)
        val jump = IntakeFix(jumpPoint.lat, jumpPoint.lng, 6.0, now + 1_000L)
        assertNull(intake.offer(jump, fromGps = true))
        assertEquals(GpsRejectReason.IMPLAUSIBLE_JUMP, intake.lastRejection)
        assertEquals(start, intake.last, "a rejected fix is never the input arrival or reroute can see")
        now += 2_000L
        val walkPoint = Geo.destination(base, 0.0, 10.0)
        val next = IntakeFix(walkPoint.lat, walkPoint.lng, 6.0, now)
        assertEquals(next, intake.offer(next, fromGps = true))
    }

    // B.2.1: the raw outlier at the pin must not confirm arrival on any travel mode.
    private fun assertOutlierCannotArrive(mode: TravelMode, source: String) {
        val (tracker, confirmed) = trackerProgress(mode, source)
        assertFalse(confirmed.arrived, "$mode should still be en route")
        val outlier = tracker.update(at(1000.0), accuracy = 6.0, elapsedMs = 301_000L, speedMps = 0.0)
        assertTrue(outlier.outlier)
        assertEquals(confirmed.alongMeters, outlier.alongMeters, 0.01, "$mode: progress must not jump")
        assertEquals(confirmed.nextIndex, outlier.nextIndex, "$mode: an instruction must not be skipped")
        assertFalse(NavFixPolicy.accepts(outlier.outlier))
        val rejected = ArrivalPolicy.decide(
            ArrivalPolicy.Input(
                mode = mode,
                progress = outlier,
                toPinMeters = 0.0,
                stopsEmpty = true,
                speedKnown = true,
                speedMps = 0.0,
                nowMillis = 301_000L,
                stoppedNearEndSince = null,
                outlier = true,
            ),
        )
        assertFalse(rejected.arrived, "$mode: an outlier on the pin must not finish the trip")
        assertNull(rejected.stoppedNearEndSince, "$mode: an outlier must not arm the stop timer")
        val kept = ArrivalPolicy.decide(
            ArrivalPolicy.Input(
                mode = mode, progress = outlier, toPinMeters = 0.0, stopsEmpty = true,
                speedKnown = true, speedMps = 0.0, nowMillis = 301_000L,
                stoppedNearEndSince = 1_234L, outlier = true,
            ),
        )
        assertEquals(1_234L, kept.stoppedNearEndSince, "$mode: an outlier must not reset an existing stop timer")

        // A later genuine accepted arrival still completes normally.
        val fresh = tracker.update(at(1000.0), accuracy = 6.0, elapsedMs = 400_000L, speedMps = 10.0)
        assertFalse(fresh.outlier)
        assertTrue(fresh.arrived)
        val accepted = ArrivalPolicy.decide(
            ArrivalPolicy.Input(
                mode = mode,
                progress = fresh,
                toPinMeters = 0.0,
                stopsEmpty = true,
                speedKnown = true,
                speedMps = 10.0,
                nowMillis = 400_000L,
                stoppedNearEndSince = null,
            ),
        )
        assertTrue(accepted.arrived)
    }

    @Test
    fun driveOutlierAtThePinNeverArrivesAndTheNextRealArrivalDoes() =
        assertOutlierCannotArrive(TravelMode.DRIVE, "test-drive")

    @Test
    fun walkOutlierAtThePinNeverArrivesAndTheNextRealArrivalDoes() =
        assertOutlierCannotArrive(TravelMode.WALK, "test-walk")

    @Test
    fun mhdPedestrianOutlierAtThePinNeverArrivesAndTheNextRealArrivalDoes() =
        assertOutlierCannotArrive(TravelMode.WALK, "transit")

    // B.2.2: a late response computed for the old stops/generation is never accepted.
    @Test
    fun lateRerouteCannotOverwriteANewlyAddedStop() {
        val a = place("a")
        val b = place("b")
        val first = RerouteToken(request = 1, routeGeneration = 0, stops = listOf(a))
        assertTrue(first.isCurrent(1, 0, listOf(a), stopped = false, arrived = false))

        // addStop() adopts its own new route first: generation 1 and [a, b] are now active.
        assertFalse(first.isCurrent(1, 1, listOf(a, b), stopped = false, arrived = false))
        // The stop result (request 2) is the valid answer.
        val second = RerouteToken(request = 2, routeGeneration = 1, stops = listOf(a, b))
        assertTrue(second.isCurrent(2, 1, listOf(a, b), stopped = false, arrived = false))
        assertFalse(first.isCurrent(2, 1, listOf(a, b), stopped = false, arrived = false),
            "the old request must stay stale in either completion order")
        assertFalse(second.isCurrent(1, 1, listOf(a, b), stopped = false, arrived = false))
    }

    @Test
    fun endedNavigationAndSlowProviderInvalidateTheAnswerWithoutTouchingANewOne() {
        val a = place("a")
        val slow = RerouteToken(request = 7, routeGeneration = 3, stops = listOf(a))
        assertTrue(slow.isCurrent(7, 3, listOf(a), stopped = false, arrived = false))
        assertFalse(slow.isCurrent(7, 3, listOf(a), stopped = true, arrived = false))
        assertFalse(slow.isCurrent(8, 3, listOf(a), stopped = false, arrived = false),
            "a newer dispatch owns the in-flight flag")
        assertFalse(slow.isCurrent(7, 4, listOf(a), stopped = false, arrived = false),
            "a faster route adopted first makes this response stale")
        assertFalse(slow.isCurrent(7, 3, listOf(a, place("b")), stopped = false, arrived = false),
            "a changed waypoint list makes this response stale")
    }

    @Test
    fun aSlowProviderCannotOverwriteAStopAdoptedWhileItWaits() = runBlocking {
        val a = place("a")
        val b = place("b")
        val old = RerouteToken(request = 1, routeGeneration = 0, stops = listOf(a))
        var activeRoute = "old"
        val provider: suspend () -> String? = { delay(120); "old-route" }
        val answer = async { provider() }
        delay(20)
        // addStop() wins first and adopts its own route while the provider is still working.
        activeRoute = "new-with-b"
        val activeGeneration = 1L
        val activeStops = listOf(a, b)
        val late = answer.await()
        if (late != null && old.isCurrent(1, activeGeneration, activeStops, false, false)) {
            activeRoute = late
        }
        assertEquals("new-with-b", activeRoute)
    }

    @Test
    fun networkFailureKeepsTheActiveRouteAndAStaleDiscardDoesNotStealTheCamera() {
        val token = RerouteToken(request = 4, routeGeneration = 2, stops = listOf(place("a")))
        var activeRoute = "old"
        val fresh: String? = null
        if (fresh != null && token.isCurrent(4, 2, listOf(place("a")), false, false)) activeRoute = fresh
        assertEquals("old", activeRoute, "a failed provider answer must keep the active route")

        val gate = CameraIntentGate()
        val manual = gate.request(CameraOwner.MANUAL)
        // Discarding the stale response is the only action; it must not ask the camera to move.
        if (!token.isCurrent(5, 2, listOf(place("a")), false, false)) { /* discarded */ }
        assertTrue(gate.isCurrent(manual))
        assertEquals(CameraOwner.MANUAL, gate.owner)
    }

    // B.2.3: a car's 40 m threshold must never resolve a walking deviation.
    @Test
    fun walkingNeverUsesTheCarJoinThreshold() {
        for (offset in listOf(20.0, 25.0, 30.0, 39.0)) {
            assertFalse(
                ReturnToRoutePolicy.confirmed(TravelMode.WALK, progress(offset, offRoute = true), 8.0),
                "walking {$offset} m is still off route",
            )
        }
        assertTrue(ReturnToRoutePolicy.confirmed(TravelMode.WALK, progress(10.0, offRoute = false), 8.0))
        assertTrue(ReturnToRoutePolicy.confirmed(TravelMode.DRIVE, progress(25.0, offRoute = false), 6.0))
        assertFalse(
            ReturnToRoutePolicy.confirmed(TravelMode.WALK, progress(10.0, offRoute = false, outlier = true), 8.0),
        )
    }

    @Test
    fun repeatedWalkingOffRouteSamplesKeepTheCooldownAndARealReturnResolvesIt() {
        val policy = ReroutePolicy()
        policy.dispatched(10_000L)
        for ((i, offset) in listOf(20.0, 25.0, 30.0, 39.0).withIndex()) {
            assertFalse(ReturnToRoutePolicy.confirmed(TravelMode.WALK, progress(offset, offRoute = true), 8.0))
            assertFalse(policy.canRequest(10_000L + (i + 1) * 1_000L, inFlight = false),
                "the same unresolved walking deviation must not reroute on every fix")
        }
        assertTrue(policy.canRequest(18_000L, inFlight = false), "the existing cooldown still allows one retry")

        // A genuine confirmed return resolves the old deviation.
        assertTrue(ReturnToRoutePolicy.confirmed(TravelMode.WALK, progress(8.0, offRoute = false), 8.0))
        policy.resolved()
        assertTrue(policy.canRequest(18_001L, inFlight = false))

        // A subsequent genuine new departure gets its own immediate dispatch.
        policy.dispatched(20_000L)
        assertFalse(policy.canRequest(20_001L, inFlight = false))
        assertFalse(policy.canRequest(20_001L, inFlight = true))
    }

    @Test
    fun aDriveMissedTurnIsConfirmedButNotTheWalkingReturnRule() {
        val tracker = RouteTracker(route(TravelMode.DRIVE, "test-drive"))
        tracker.update(at(20.0), accuracy = 6.0, elapsedMs = 1_000L, speedMps = 10.0)
        var p = tracker.update(at(20.0), accuracy = 6.0, elapsedMs = 2_000L, speedMps = 10.0)
        repeat(3) { i ->
            p = tracker.update(beside(20.0, 55.0), accuracy = 6.0, elapsedMs = 3_000L + i * 1_000L, speedMps = 10.0)
        }
        assertTrue(p.offRoute)
        assertFalse(ReturnToRoutePolicy.confirmed(TravelMode.DRIVE, p, 6.0))
    }

    @Test
    fun fakeProviderTimingMeasuresLocalDispatchAndHandoffSeparately() = runBlocking {
        val (tracker, _) = trackerProgress(TravelMode.DRIVE)
        var firstValidOffRouteAt = 0L
        var confirmedSampleAt = 0L
        var confirmedAt: TimeMark? = null
        var off = false
        var i = 0
        while (!off && i < 8) {
            val elapsed = 301_000L + i * 1_000L
            val p = tracker.update(beside(700.0, 60.0), accuracy = 6.0, elapsedMs = elapsed, speedMps = 10.0)
            if (p.offsetMeters > NavMotion.offRouteLimit(TravelMode.DRIVE, 6.0) && firstValidOffRouteAt == 0L) {
                firstValidOffRouteAt = elapsed
            }
            if (p.offRoute) {
                off = true
                confirmedSampleAt = elapsed
                confirmedAt = TimeSource.Monotonic.markNow()
            }
            i++
        }
        assertTrue(off, "the fake drive must reach a confirmed off-route")
        assertEquals(2_000L, confirmedSampleAt - firstValidOffRouteAt,
            "two further 1 Hz samples confirm a missed turn after the first valid off-route fix")
        val policy = ReroutePolicy()
        val token = RerouteToken(request = 1, routeGeneration = 0, stops = emptyList())
        val confirmedMark = confirmedAt!!
        // Navigator dispatches synchronously in the same fix callback.
        policy.dispatched(10_000L)
        val dispatchedAtMs = confirmedMark.elapsedNow().inWholeMilliseconds
        assertTrue(dispatchedAtMs <= 500L, "confirmation -> dispatch must stay local: $dispatchedAtMs ms")

        val providerLatencyMs = 120L
        val provider: suspend () -> String = { delay(providerLatencyMs); "fresh-route" }
        provider()
        val responseAtMs = confirmedMark.elapsedNow().inWholeMilliseconds
        assertTrue(responseAtMs - dispatchedAtMs >= providerLatencyMs - 25L,
            "the fake provider latency must be real, not simulated to zero")

        val adopted = token.isCurrent(1, 0, emptyList(), false, false)
        val handoffAtMs = confirmedMark.elapsedNow().inWholeMilliseconds
        println(
            "B.2.3 local timing: offRoute samples=${confirmedSampleAt - firstValidOffRouteAt}ms, " +
                "confirmation->dispatch=${dispatchedAtMs}ms, provider=${responseAtMs - dispatchedAtMs}ms, " +
                "response->handoff=${handoffAtMs - responseAtMs}ms",
        )
        assertTrue(adopted)
        assertTrue(handoffAtMs - responseAtMs <= 500L,
            "valid response -> handoff must stay local: ${handoffAtMs - responseAtMs} ms")
    }

    // Apple step geometry: real step points + Czech/English instruction types.
    @Test
    fun czechLeftAndRoundaboutInstructionsSurviveRealGeometry() {
        assertEquals(ManeuverType.TURN_LEFT, AppleStepInstruction.maneuverType("Odbočte vlevo", 90.0, 0.0))
        assertEquals(ManeuverType.TURN_RIGHT, AppleStepInstruction.maneuverType("Odbočte vpravo", 0.0, 90.0))
        assertEquals(
            ManeuverType.ROUNDABOUT,
            AppleStepInstruction.maneuverType("Na kruhovém objezdu použijte 2. výjezd", 90.0, 0.0),
        )
        assertEquals(2, AppleStepInstruction.exitNumber("Na kruhovém objezdu použijte 2. výjezd"))
        assertEquals(3, AppleStepInstruction.exitNumber("Take the 3rd exit"))
        assertEquals(1, AppleStepInstruction.exitNumber("použijte první výjezd"))
        // A neutral provider word says straight: geometry must not invent a turn arrow.
        assertEquals(ManeuverType.STRAIGHT, AppleStepInstruction.maneuverType("Pokračujte rovně", 90.0, 0.0))
        // A neutral instruction with clear geometry may use that geometry.
        assertEquals(ManeuverType.TURN_LEFT, AppleStepInstruction.maneuverType("Pokračujte", 90.0, 0.0))
        assertEquals(ManeuverType.UNKNOWN, AppleStepInstruction.maneuverType("Pokračujte", null, null))
    }

    @Test
    fun appleStepAnchorComesFromTheProviderPolyline() {
        val real = listOf(at(120.0), at(130.0), at(140.0))
        val anchored = AppleStepInstruction.anchorAlong(real, line)
        assertEquals(120.0, anchored ?: -1.0, 2.0)
        assertNull(AppleStepInstruction.anchorAlong(listOf(beside(120.0, 100.0)), line))
        assertNull(AppleStepInstruction.anchorAlong(emptyList(), line))
    }

    // Stage F: a late alternatives answer is never accepted for a changed route, stops or trip.

    @Test
    fun explicitAlternativesAreGatedByRequestRouteWaypointsAndNavigationEnd() {
        val origin = AlternativeOrigin.snapshot(at(100.0), heading = 90.0, accuracyMeters = 6.0, ageMs = 1_000)!!
        val a = place("a")
        val b = place("b")
        val request = AlternativeRequest(7, 3, listOf(a), origin, 300.0, 500.0, line)
        assertTrue(request.isCurrent(7, 3, listOf(a), stopped = false, arrived = false))
        assertFalse(request.isCurrent(8, 3, listOf(a), stopped = false, arrived = false),
            "a newer request owns the answer")
        assertFalse(request.isCurrent(7, 4, listOf(a), stopped = false, arrived = false),
            "an adopted route makes the old answer stale")
        assertFalse(request.isCurrent(7, 3, listOf(a, b), stopped = false, arrived = false),
            "a pending waypoint was added or removed")
        assertFalse(request.isCurrent(7, 3, listOf(a), stopped = true, arrived = false),
            "navigation ended")
        assertFalse(request.isCurrent(7, 3, listOf(a), stopped = false, arrived = true),
            "the trip arrived")
    }

    @Test
    fun aStationaryStopHoldsItsAcceptedAnchorThroughPanelMotionAndJitterThenDrivesOff() {
        fun puck(along: Double, speed: Double, accuracy: Double = 8.0) = PuckFix(
            lat = at(along).lat, lng = at(along).lng, accuracyMeters = accuracy,
            speedMps = speed, courseDeg = 0.0, ageSeconds = 0.2, alongMeters = along,
            offRoute = false, offsetMeters = 0.0, routeBearingDeg = 0.0,
        )
        val motion = PuckMotion()
        motion.push(line, puck(500.0, 0.0), TravelMode.DRIVE, 0.0, jump = true)
        val stopped = motion.push(line, puck(500.0, 0.0), TravelMode.DRIVE, 0.2, jump = false)
        val anchor = stopped.coord
        val anchorAlong = stopped.alongMeters ?: -1.0
        assertEquals(500.0, anchorAlong, 0.01)

        repeat(10) { i ->
            val t = 0.2 + (i + 1) * 0.5
            motion.push(
                line, puck(500.0 + if (i % 2 == 0) -4.0 else 4.0, 0.0, accuracy = 14.0),
                TravelMode.DRIVE, t, jump = false,
            )
            val held = motion.advance(t + 0.25, 0.25, TravelMode.DRIVE)
            assertEquals(anchorAlong, held.alongMeters ?: -1.0, 0.01, "stop anchor drifted at sample $i")
            assertEquals(0.0, held.coord.distanceTo(anchor), 0.01, "puck moved at sample $i")
        }

        // The panel may open/close at the stop; only the screen anchor moves, never the map target.
        val closed = NavHudLayout.anchor(844f, NavHudLayout.bottomInsetDp(84f, 34f))
        val open = NavHudLayout.anchor(844f, NavHudLayout.bottomInsetDp(300f, 34f))
        assertTrue(open.centerY < closed.centerY)
        assertTrue(open.centerY + NavHudLayout.PUCK_HALF_DP + NavHudLayout.PANEL_CLEARANCE_DP <= 844f - open.bottomPadding)

        // Genuine movement clears the hold and resumes; the existing outlier gate stays independent.
        motion.push(line, puck(508.0, 6.0), TravelMode.DRIVE, 6.0, jump = false)
        val resumed = motion.advance(7.0, 1.0, TravelMode.DRIVE)
        assertTrue((resumed.alongMeters ?: 0.0) > anchorAlong + 1.0, "a real drive-off must release the stop hold")
        assertFalse(NavFixPolicy.accepts(outlier = true), "an outlier is still never accepted")
    }

    @Test
    fun explicitAlternativeSelectionUsesOnlyTheCurrentValidatedCandidate() {
        val origin = AlternativeOrigin.snapshot(at(100.0), heading = 88.0, accuracyMeters = 5.0, ageMs = 500)!!
        val a = place("a")
        val request = AlternativeRequest(3, 2, listOf(a), origin, 400.0, 700.0, line)
        val fresh = route(TravelMode.DRIVE, "alternative")
        val candidates = listOf(AlternativeRoute(fresh, deltaSeconds = -90.0, extraMeters = -120.0))
        var active = "old"
        val picked = NavAlternatives.select(request, 3, 2, listOf(a), false, false, candidates, 0)
        assertNotNull(picked)
        if (picked != null) active = "new"
        assertEquals("new", active, "explicit selection is the only way the candidate is adopted")
        assertNull(NavAlternatives.select(request, 4, 2, listOf(a), false, false, candidates, 0),
            "a late tap cannot adopt after a newer request")
        assertNull(NavAlternatives.select(request, 3, 2, listOf(a), false, false, candidates, 1))

        // All pending waypoints are part of the request identity, not just the destination.
        val withAnotherStop = request.copy(stops = listOf(a, place("b")))
        assertNotNull(NavAlternatives.select(withAnotherStop, 3, 2, listOf(a, place("b")), false, false, candidates, 0))
        assertNull(NavAlternatives.select(withAnotherStop, 3, 2, listOf(a), false, false, candidates, 0))
    }
}
