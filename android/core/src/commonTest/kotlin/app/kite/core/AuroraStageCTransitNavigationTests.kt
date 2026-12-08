package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage C: active transit navigation, guarded manual transitions, live/GPS/schedule ride status
 * and early exit to a transfer or the original destination.
 */
class AuroraStageCTransitNavigationTests {
    private val a = LatLng(49.5900, 17.2500)
    private val b = LatLng(49.5910, 17.2510)
    private val c = LatLng(49.5920, 17.2520)
    private val d = LatLng(49.5930, 17.2530)

    private fun stop(id: String, name: String, at: LatLng, time: Long, sequence: Int) =
        TransitStop(id, name, at.lat, at.lng, time, null, "1", false, sequence)

    private fun ride(
        id: String = "trip-1",
        line: String = "2",
        stops: List<TransitStop> = listOf(
            stop("a", "Stop A", a, 1_000, 0),
            stop("b", "Stop B", b, 2_000, 1),
            stop("c", "Stop C", c, 3_000, 2),
            stop("d", "Stop D", d, 4_000, 3),
        ),
        serviceDate: String? = "2026-12-08",
    ): TransitLeg {
        val leg = TransitLeg( false, "TRAM", line = line, path = listOf(a, b, c, d), tripId = id, routeId = "route-$id")
        leg.shapeKind = "provider"
        leg.stopTimes = stops
        leg.fromStopId = stops.first().id
        leg.toStopId = stops.last().id
        leg.serviceDate = serviceDate
        return leg
    }

    private fun phase(
        path: List<LatLng> = listOf(a, b, c, d),
        stops: List<TransitStop> = listOf(
            stop("a", "Stop A", a, 1_000, 0),
            stop("b", "Stop B", b, 2_000, 1),
            stop("c", "Stop C", c, 3_000, 2),
            stop("d", "Stop D", d, 4_000, 3),
        ),
        serviceDate: String? = "2026-12-08",
    ) = TransitPhase(
        kind = TransitPhaseKind.RIDE,
        legIndex = 0,
        line = "2",
        mode = "TRAM",
        routeType = 0,
        fromName = "Stop A",
        toName = "Stop D",
        from = path.firstOrNull(),
        to = path.lastOrNull(),
        depart = 1_000,
        arrive = 4_000,
        durationSeconds = 3.0,
        tripId = "trip-1",
        serviceDate = serviceDate,
        shapeKind = "provider",
        path = path,
        stopTimes = stops,
    )

    private fun vehicle(
        id: String = "v1",
        tripId: String = "trip-1",
        serviceDate: String = "2026-12-08",
        at: LatLng = b,
        fresh: Boolean = true,
        stale: Boolean = false,
    ) = TransitVehicle(
        provider = TransitProvider.OBEHY,
        id = id,
        line = "2",
        mode = "tram",
        color = 0xC2410C,
        textColor = 0xFFFFFF,
        headsign = "D",
        location = at,
        bearing = 90.0,
        tripId = tripId,
        serviceDate = serviceDate,
        positionAt = 2_000,
        lastSeen = 2_100,
        state = "running",
        punctuality = "on_time",
        delayMinutes = 0,
        fresh = fresh,
        stale = stale,
    )

    @Test
    fun liveFixRequiresTheExactTripAndServiceDateAndBeingFresh() {
        val p = phase()
        val live = TransitRides.status(p, now = 2_500, vehicle = vehicle(), user = null)
        assertEquals(TransitPositionSource.LIVE, live.source)
        assertEquals("Stop B", live.currentStopName)
        assertEquals("Stop C", live.nextStopName)
        assertEquals(TransitPositionSource.SCHEDULE, TransitRides.status(p, 2_500, vehicle(tripId = "other"), null).source)
        assertEquals(TransitPositionSource.SCHEDULE, TransitRides.status(p, 2_500, vehicle(serviceDate = "2026-12-09"), null).source)
        // A phase without its service day cannot borrow a live row, even with the same trip id.
        assertEquals(TransitPositionSource.SCHEDULE,
            TransitRides.status(p.copy(serviceDate = null), 2_500, vehicle(), null).source)
        val stale = TransitRides.status(p, 2_500, vehicle(stale = true, fresh = false), null)
        assertEquals(TransitPositionSource.SCHEDULE, stale.source)
        assertTrue(stale.feedStale)
        assertTrue(stale.label.contains("Live feed stale"))
        assertTrue(stale.label.contains("Estimated from timetable"))
    }

    @Test
    fun delayAndMetroAreVisibleButNeverTurnAnEstimateIntoALiveFix() {
        val delayed = phase().copy(delayMinutes = 3, mode = "SUBWAY", routeType = 1)
        val estimate = TransitRides.status(delayed, 2_500, vehicle = null, user = null, gpsLost = true)
        assertEquals(TransitPositionSource.LOST, estimate.source)
        assertTrue(estimate.label.contains("Metro"))
        assertTrue(estimate.label.contains("GPS lost"))
        assertTrue(estimate.label.contains("Estimated from timetable"))
        assertTrue(estimate.label.contains("3 min late"))
        assertEquals(3, estimate.delayMinutes)
    }

    @Test
    fun gpsIsDistinctFromLiveAndScheduleAndLostSignalIsExplicit() {
        val p = phase()
        val gps = TransitRides.status(p, 2_500, vehicle = null, user = b)
        assertEquals(TransitPositionSource.GPS, gps.source)
        assertEquals("Your GPS", gps.label)
        val schedule = TransitRides.status(p, 2_500, vehicle = null, user = null)
        assertEquals(TransitPositionSource.SCHEDULE, schedule.source)
        assertTrue(schedule.label.startsWith("Estimated from timetable"))
        val lost = TransitRides.status(p, 2_500, vehicle = null, user = null, gpsLost = true)
        assertEquals(TransitPositionSource.LOST, lost.source)
        assertTrue(lost.label.contains("GPS lost"))
        // The same provider trip on another day is not a live fix.
        assertEquals(TransitPositionSource.GPS, TransitRides.status(p, 2_500, vehicle(serviceDate = "2026-12-09"), b).source)
    }

    @Test
    fun theWholeJourneyRunsWalkWaitRideAlightWalkExactlyOnce() {
        val walk = TransitLeg(true, "WALK", fromName = "Your location", toName = "Stop A", path = listOf(a, a))
        val tram = ride()
        val trip = TransitTrip(500, 4_000, 3_500.0, 0, listOf(walk, tram), id = "service")
        val destination = Place("dest", "Home", LatLng(49.5940, 17.2540), source = "test")
        var state = TransitJourneyState(assertNotNull(TransitPhases.build(trip, destination = destination)))
        assertEquals(TransitPhaseKind.WALK, state.phase?.kind)
        state = state.advance()
        assertEquals(TransitPhaseKind.WAIT, state.phase?.kind)
        state = state.board()
        assertEquals(TransitPhaseKind.RIDE, state.phase?.kind)
        assertEquals("trip-1", state.phase?.tripId)
        state = state.advance()
        assertEquals(TransitPhaseKind.ALIGHT, state.phase?.kind)
        state = state.alight()
        assertEquals(TransitPhaseKind.WALK, state.phase?.kind)
        assertEquals("Home", state.phase?.toName)
        state = state.advance()
        assertTrue(state.done)
        assertEquals(state.phaseIndex, state.advance().phaseIndex)
    }

    @Test
    fun aTimetableEstimateUsesOnlyTheVerifiedStopOrder() {
        val p = phase()
        val early = TransitRides.status(p, 500, vehicle = null, user = null)
        assertEquals(TransitPositionSource.SCHEDULE, early.source)
        assertEquals("Stop A", early.nextStopName)
        val late = TransitRides.status(p, 3_500, vehicle = null, user = null)
        assertEquals("Stop C", late.currentStopName)
        assertEquals("Stop D", late.nextStopName)
        assertEquals(4_000, late.nextStopAt)
    }

    @Test
    fun boardingFromTheWalkSkipsWalkAndWaitExactlyOnce() {
        val walk = TransitLeg(true, "WALK", fromName = "Your location", toName = "Stop A", path = listOf(a, a))
        val tram = ride()
        val trip = TransitTrip(500, 4_000, 3_500.0, 0, listOf(walk, tram), id = "service")
        val plan = assertNotNull(TransitPhases.build(trip))
        var state = TransitJourneyState(plan)
        assertEquals(TransitPhaseKind.WALK, state.phase?.kind)
        assertTrue(state.canBoardFromWalk)
        state = state.board()
        assertEquals(TransitPhaseKind.RIDE, state.phase?.kind)
        val again = state.board()
        assertEquals(state.phaseIndex, again.phaseIndex, "a repeated tap must not advance twice")
    }

    @Test
    fun alightIsGuardedAndOnlyTheAlightPhaseLeavesTheRide() {
        val trip = TransitTrip(1_000, 4_000, 3_000.0, 0, listOf(ride()), id = "service")
        var state = TransitJourneyState(assertNotNull(TransitPhases.build(trip)))
        state = state.board() // WAIT -> RIDE
        assertEquals(TransitPhaseKind.RIDE, state.phase?.kind)
        val same = state.alight()
        assertEquals(state.phaseIndex, same.phaseIndex, "RIDE needs a confirmed early-exit plan")
        state = state.advance() // RIDE -> ALIGHT
        state = state.alight()
        assertTrue(state.done)
        val done = state.alight()
        assertEquals(state.phaseIndex, done.phaseIndex, "a repeated alight must not advance twice")
    }

    @Test
    fun earlyExitWalksToTheNextTransferAndKeepsTheSameTripIdentity() {
        val first = ride("trip-1", "2")
        val second = ride("trip-2", "7", stops = listOf(
            stop("x", "Transfer", c, 5_000, 0),
            stop("y", "End", d, 6_000, 1),
        ))
        val transferWalk = TransitLeg(true, "WALK", fromName = "Stop D", toName = "Transfer", path = listOf(d, c))
        val trip = TransitTrip(1_000, 6_000, 5_000.0, 1, listOf(first, transferWalk, second), id = "service")
        val plan = assertNotNull(TransitPhases.build(trip))
        val rideIndex = plan.phases.indexOfFirst { it.kind == TransitPhaseKind.RIDE }
        val early = assertNotNull(TransitPhases.earlyExit(plan, rideIndex, b, 2_100))
        assertEquals(TransitPhaseKind.WALK, early.phases[rideIndex + 1].kind)
        assertEquals("Transfer", early.phases[rideIndex + 1].toName)
        assertEquals("trip-1", early.phases[rideIndex].tripId)
        assertEquals("2026-12-08", early.phases[rideIndex].serviceDate)
        assertEquals(listOf("trip-1", "trip-2"), early.rides.mapNotNull { it.tripId })
        assertNull(TransitPhases.earlyExit(early, rideIndex + 1, b, 2_200))
    }

    @Test
    fun earlyExitToTheOriginalDestinationSkipsTheOldAlightAndDuplicateWalk() {
        val trip = TransitTrip(1_000, 4_000, 3_000.0, 0, listOf(ride()), id = "service")
        val destination = Place("dest", "Home", d, source = "test")
        val plan = assertNotNull(TransitPhases.build(trip, destination = destination))
        val rideIndex = plan.phases.indexOfFirst { it.kind == TransitPhaseKind.RIDE }
        val early = assertNotNull(TransitPhases.earlyExit(plan, rideIndex, b, 2_100))
        val walk = early.phases[rideIndex + 1]
        assertEquals(TransitPhaseKind.WALK, walk.kind)
        assertEquals("Home", walk.toName)
        assertEquals(d, walk.to)
        assertEquals(1, early.phases.count { it.kind == TransitPhaseKind.WALK })
    }

    @Test
    fun twoRidesInOneJourneyKeepTheRealTransferCountAndBothTripIds() {
        val first = ride("trip-1", "2")
        val second = ride("trip-2", "7", stops = listOf(
            stop("x", "Transfer", c, 5_000, 0),
            stop("y", "End", d, 6_000, 1),
        ))
        val transferWalk = TransitLeg(true, "WALK", fromName = "Stop D", toName = "Transfer", path = listOf(d, c))
        val trip = TransitTrip(1_000, 6_000, 5_000.0, 1, listOf(first, transferWalk, second), id = "service")
        val plan = assertNotNull(TransitPhases.build(trip))
        assertEquals(1, trip.transfers)
        assertEquals(listOf("trip-1", "trip-2"), trip.rides.mapNotNull { it.tripId })
        assertEquals(2, plan.rides.size)
        assertEquals(2, plan.phases.count { it.kind == TransitPhaseKind.WAIT })
        assertEquals(2, plan.phases.count { it.kind == TransitPhaseKind.ALIGHT })
    }

    @Test
    fun selectedBoardingKeepsTheExactServiceDateInTheRidePhase() {
        val leg = ride()
        val trip = TransitTrip(1_000, 4_000, 3_000.0, 0, listOf(leg), id = "service", serviceDate = "2026-12-08")
        val boarding = TransitBoarding("trip-1", "2", "0", "D", "route-trip-1", "b", "Stop B", 2_000, 2_000,
            provider = TransitProvider.OBEHY, serviceDate = "2026-12-08")
        val plan = assertNotNull(TransitPhases.build(trip, boarding, alightStopId = "d"))
        val ridePhase = plan.rides.single()
        assertEquals("trip-1", ridePhase.tripId)
        assertEquals("2026-12-08", ridePhase.serviceDate)
        assertEquals("Stop B", ridePhase.fromName)
        assertEquals("Stop D", ridePhase.toName)
    }

    @Test
    fun aTripLevelServiceDateFillsAPhaseWhoseLegOmitsIt() {
        val leg = ride().also { it.serviceDate = null }
        val trip = TransitTrip(1_000, 4_000, 3_000.0, 0, listOf(leg), id = "service", serviceDate = "2026-12-08")
        val plan = assertNotNull(TransitPhases.build(trip))
        assertEquals("2026-12-08", plan.rides.single().serviceDate)
        assertEquals("2026-12-08", plan.phases.first { it.kind == TransitPhaseKind.WAIT }.serviceDate)
    }
}
