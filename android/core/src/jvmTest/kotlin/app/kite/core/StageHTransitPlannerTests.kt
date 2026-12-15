package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage H (KITE_NEON_MUSE_V2): Photo 7 panelKey regression, Transitous v6 parsing/paging/
 * dedupe (Czech + non-Czech fixtures), door-to-door comparison ranking, shared timeline
 * scaling, transfer margins, and live-guidance advice. Fixtures are sanitized shapes
 * mirroring Neon's live-verified v6/v1 payloads — no network, no real-time claims.
 */
class StageHPhoto7RegressionTests {

    @Test fun panelKeySwitchWhileBodyAllowedKeepsBodyVisible() {
        // The exact Photo 7 sequence: sheet already above MINIMUM (bodyAllowed stays true)
        // while panelKey changes Drive -> Transit. The latch must read true immediately.
        var everShown = SheetReveal.nextEverShown(wasEverShown = false, bodyAllowed = true)
        assertTrue(everShown, "new panelKey at bodyAllowed=true must show its body at once")
        everShown = SheetReveal.nextEverShown(wasEverShown = everShown, bodyAllowed = false)
        assertTrue(everShown, "latch holds while the sheet settles back down")
        assertFalse(SheetReveal.nextEverShown(wasEverShown = false, bodyAllowed = false))
    }
}

class StageHTransitousV6Tests {

    private fun legJson(
        mode: String,
        line: String,
        fromName: String,
        toName: String,
        depart: String,
        arrive: String,
        tripId: String,
        routeId: String = "route-$line",
        routeType: Int = 3,
        fromLat: Double = 49.59, fromLng: Double = 17.25,
        toLat: Double = 49.60, toLng: Double = 17.26,
        cancelled: Boolean = false,
    ) = """
        {"mode":"$mode","routeShortName":"$line","displayName":"$line","routeType":$routeType,
         "routeColor":"C2410C","routeTextColor":"FFFFFF","headsign":"$toName","tripId":"$tripId","routeId":"$routeId",
         "directionId":"0","agencyName":"Test Agency","realTime":true,"cancelled":$cancelled,
         "departure":"$depart","arrival":"$arrive","scheduledDeparture":"$depart","scheduledArrival":"$arrive",
         "from":{"name":"$fromName","lat":$fromLat,"lon":$fromLng,"stopId":"stop-a","platform":"1","scheduledDeparture":"$depart","departure":"$depart"},
         "to":{"name":"$toName","lat":$toLat,"lon":$toLng,"stopId":"stop-b","scheduledArrival":"$arrive","arrival":"$arrive"},
         "intermediateStops":[{"name":"Mid","lat":49.595,"lon":17.255,"stopId":"stop-m","scheduledArrival":"$depart","scheduledDeparture":"$depart"}],
         "legGeometry":{"points":"_p~iF~}~uU}{zX","precision":5}}
    """.trimIndent()

    private fun itineraryJson(legs: List<String>, start: String, end: String) =
        """{"startTime":"$start","endTime":"$end","duration":1800,"transfers":${legs.count { !it.contains("\"WALK\"") } - 1},"legs":[${legs.joinToString(",")}]}"""

    private fun walkLeg(depart: String, arrive: String) = """
        {"mode":"WALK","duration":300,
         "departure":"$depart","arrival":"$arrive","scheduledDeparture":"$depart","scheduledArrival":"$arrive",
         "from":{"name":"Here","lat":49.59,"lon":17.25},"to":{"name":"Stop A","lat":49.59,"lon":17.25}}
    """.trimIndent()

    @Test fun olomoucV6PageParsesWithCursorsAndModes() {
        val it1 = itineraryJson(
            listOf(
                walkLeg("2026-12-15T08:55:00+01:00", "2026-12-15T09:00:00+01:00"),
                legJson("TRAM", "7", "Stop A", "Stop B", "2026-12-15T09:01:00+01:00", "2026-12-15T09:20:00+01:00", "trip-tram7-early", routeType = 0),
            ),
            "2026-12-15T08:55:00+01:00", "2026-12-15T09:20:00+01:00",
        )
        val it2 = itineraryJson(
            listOf(
                legJson("BUS", "411", "Stop A", "Stop B", "2026-12-15T09:10:00+01:00", "2026-12-15T09:25:00+01:00", "trip-bus411"),
            ),
            "2026-12-15T09:10:00+01:00", "2026-12-15T09:25:00+01:00",
        )
        val pageJson = """{"itineraries":[$it1,$it2],"nextPageCursor":"LATER|abc","previousPageCursor":"EARLIER|xyz"}"""
        val page = Transitous.parsePage(pageJson.toByteArray(), fetchedAtMillis = 42L)
        assertEquals(2, page.trips.size)
        assertEquals("LATER|abc", page.nextPageCursor)
        assertEquals("EARLIER|xyz", page.previousPageCursor)
        assertEquals(42L, page.fetchedAtMillis)
        assertTrue(page.hasLater && page.hasEarlier)
        val tram = page.trips[0].rides.single()
        assertEquals("7", tram.line)
        assertEquals(TransitLeg.Vehicle.TRAM, tram.vehicle)
        assertEquals("trip-tram7-early", tram.tripId)
        assertEquals("Stop A", tram.fromName)
        assertEquals(3, tram.stopTimes.size)
        assertTrue(page.trips[0].realtime)
    }

    @Test fun nonCzechSuburbanAndDisplayNameParse() {
        val it = itineraryJson(
            listOf(
                legJson(
                    mode = "SUBURBAN", line = "S5",
                    fromName = "Zürich HB", toName = "Winterthur",
                    depart = "2026-12-15T10:00:00+01:00", arrive = "2026-12-15T10:24:00+01:00",
                    tripId = "trip-s5", routeId = "zurich:s5", routeType = 2,
                    fromLat = 47.378, fromLng = 8.540, toLat = 47.499, toLng = 8.724,
                ),
            ),
            "2026-12-15T10:00:00+01:00", "2026-12-15T10:24:00+01:00",
        )
        val page = Transitous.parsePage("""{"itineraries":[$it]}""".toByteArray())
        val ride = page.trips.single().rides.single()
        assertEquals("S5", ride.line)
        assertEquals(TransitLeg.Vehicle.TRAIN, ride.vehicle, "SUBURBAN maps to the train family")
    }

    @Test fun dedupeKeepsSameLineDifferentTimesAndCollapsesSameRun() {
        val early = itineraryJson(
            listOf(legJson("TRAM", "7", "A", "B", "2026-12-15T09:01:00+01:00", "2026-12-15T09:20:00+01:00", "trip-early")),
            "2026-12-15T09:01:00+01:00", "2026-12-15T09:20:00+01:00",
        )
        val later = itineraryJson(
            listOf(legJson("TRAM", "7", "A", "B", "2026-12-15T11:01:00+01:00", "2026-12-15T11:20:00+01:00", "trip-later")),
            "2026-12-15T11:01:00+01:00", "2026-12-15T11:20:00+01:00",
        )
        val trips = Transitous.parse("""{"itineraries":[$early,$later,$early]}""".toByteArray())
        assertEquals(2, trips.size, "same line at two times kept; exact duplicate collapsed")
    }

    @Test fun emptyPageAndSingleItineraryStatuses() {
        val empty = Transitous.parsePage("""{"itineraries":[]}""".toByteArray())
        assertEquals(TransitPlanPageStatus.EMPTY, empty.status)
        assertTrue(empty.trips.isEmpty())
        assertNull(empty.nextPageCursor)
    }

    @Test fun pagingPreservesOppositeCursor() {
        // H-review: paging Later must never discard the Earlier cursor (and vice versa).
        val later = TransitPaging.mergedCursors(
            later = true, currentNext = "n1", currentPrevious = "p1",
            pageNext = "n2", pagePrevious = "p2",
        )
        assertEquals("n2", later.next)
        assertEquals("p1", later.previous, "Earlier stays reachable after paging Later")

        val earlier = TransitPaging.mergedCursors(
            later = false, currentNext = "n1", currentPrevious = "p1",
            pageNext = "n2", pagePrevious = "p2",
        )
        assertEquals("n1", earlier.next, "Later stays reachable after paging Earlier")
        assertEquals("p2", earlier.previous)

        // The page's own opposite cursor is used only when none is currently held.
        val fallback = TransitPaging.mergedCursors(
            later = true, currentNext = "n1", currentPrevious = null,
            pageNext = "n2", pagePrevious = "p2",
        )
        assertEquals("p2", fallback.previous)
    }
}

class StageHComparisonTests {

    private fun leg(
        walk: Boolean = false,
        line: String = "7",
        departMin: Long,
        arriveMin: Long,
        tripId: String? = "t-$line",
    ): TransitLeg {
        val base = 1_700_000_000_000L
        return TransitLeg(
            isWalk = walk,
            mode = if (walk) "WALK" else "TRAM",
            fromName = "A", toName = "B",
            depart = base + departMin * 60_000L,
            arrive = base + arriveMin * 60_000L,
            durationSeconds = (arriveMin - departMin) * 60.0,
        ).apply {
            this.line = line
            this.tripId = tripId
            shapeKind = if (walk) "provider" else "provider"
            path = listOf(LatLng(50.0, 14.0), LatLng(50.0, 14.05))
        }
    }

    private fun trip(vararg legs: TransitLeg): TransitTrip {
        val base = 1_700_000_000_000L
        val dur = legs.sumOf { it.durationSeconds } +
            legs.toList().zipWithNext().sumOf { (a, b) -> maxOf(0.0, ((b.depart ?: 0) - (a.arrive ?: 0)) / 1000.0) }
        return TransitTrip(
            depart = legs.first().depart,
            arrive = legs.last().arrive,
            durationSeconds = dur,
            transfers = legs.count { !it.isWalk } - 1,
            legs = legs.toList(),
        )
    }

    @Test fun laterExpressBeatsEarlierLocalOnDoorToDoorCost() {
        // Local: depart 0, arrive 40 (with a 10 min wait implied by transfer legs below).
        val local = trip(leg(departMin = 0, arriveMin = 20), leg(walk = true, departMin = 20, arriveMin = 25), leg(departMin = 35, arriveMin = 55))
        // Express: depart 5, arrive 30 straight.
        val express = trip(leg(departMin = 5, arriveMin = 30, tripId = "express"))
        val rows = TransitComparison.rows(listOf(local, express))
        val expressRow = rows.first { it.trip.id == express.id }
        val localRow = rows.first { it.trip.id == local.id }
        assertTrue(expressRow.totalSeconds < localRow.totalSeconds)
        assertTrue(TransitBadge.FASTEST in expressRow.badges)
        assertTrue(TransitBadge.FEWEST_CHANGES in expressRow.badges)
        // Chronological order by departure for leave-now.
        assertEquals(local.id, rows[0].trip.id)
    }

    @Test fun onlyRealDifferencesEarnBadges() {
        val a = trip(leg(departMin = 0, arriveMin = 20))
        val b = trip(leg(departMin = 0, arriveMin = 25, tripId = "b"))
        val rows = TransitComparison.rows(listOf(a, b))
        assertTrue(rows[0].badges.contains(TransitBadge.FASTEST))
        assertFalse(rows[1].badges.contains(TransitBadge.FASTEST))
        assertFalse(rows.any { TransitBadge.FEWEST_CHANGES in it.badges }, "equal transfers earn no fewest badge")
    }

    @Test fun timelineSegmentsCarryTrueOffsetsWithTinyLegsPreserved() {
        val t = trip(
            leg(walk = true, departMin = 0, arriveMin = 5, tripId = null),
            leg(departMin = 7, arriveMin = 8, tripId = "tiny"), // 1-minute ride
            leg(departMin = 20, arriveMin = 35, tripId = "main"),
        )
        val segments = TransitTimeline.segments(t)
        assertEquals(listOf(TransitTimelineKind.WALK, TransitTimelineKind.WAIT, TransitTimelineKind.RIDE, TransitTimelineKind.WAIT, TransitTimelineKind.RIDE), segments.map { it.kind })
        val tiny = segments.first { it.line == "7" && it.durationSeconds == 60.0 }
        assertTrue(tiny.fractionOf(axisMaxSeconds = 3600.0) >= 0.02, "tiny legs keep a visible floor width")
        assertEquals(60.0, tiny.durationSeconds, "true duration is never faked")
        assertEquals(0.0, segments.first().startOffsetSeconds)
    }

    @Test fun transferMarginTightAndMissed() {
        val arrive = 1_700_000_000_000L
        assertEquals(
            TransitTransferMargin.COMFORTABLE,
            TransitTransferPolicy.margin(arrive, arrive + 600_000L, walkSeconds = 60.0),
        )
        assertEquals(
            TransitTransferMargin.TIGHT,
            TransitTransferPolicy.margin(arrive, arrive + 240_000L, walkSeconds = 120.0),
        )
        assertEquals(
            TransitTransferMargin.MISSED,
            TransitTransferPolicy.margin(arrive, arrive + 60_000L, walkSeconds = 300.0),
        )
    }

    @Test fun arrivesBySortsByArrival() {
        val earlyDepartLateArrive = trip(leg(departMin = 0, arriveMin = 50))
        val lateDepartEarlyArrive = trip(leg(departMin = 10, arriveMin = 40, tripId = "fast"))
        val rows = TransitComparison.rows(listOf(earlyDepartLateArrive, lateDepartEarlyArrive), arriveBy = true)
        assertEquals(lateDepartEarlyArrive.id, rows[0].trip.id)
    }

    @Test fun leaveInMinutesNegativeZeroPositive() {
        // H-review: negative means departed (never clamped to 0), 0 means now.
        val t = trip(leg(departMin = 10, arriveMin = 20))
        val row = TransitComparison.rows(listOf(t)).single()
        val depart = 1_700_000_000_000L + 10 * 60_000L
        assertEquals(10L, row.leaveInMinutes(depart - 600_000L))
        assertEquals(0L, row.leaveInMinutes(depart))
        assertEquals(-1L, row.leaveInMinutes(depart + 120_000L))
        assertEquals(-2L, row.leaveInMinutes(depart + 180_000L))
    }

    @Test fun fastestWithReferenceTimeRewardsEarlierArrivalNotShortestTrip() {
        // H-review: with a reference time, FASTEST measures (arrive - reference), so the
        // later express arriving first wins and a short trip leaving in 2 hours does not.
        val base = 1_700_000_000_000L
        val local = trip(leg(departMin = 0, arriveMin = 50))
        val express = trip(leg(departMin = 10, arriveMin = 35, tripId = "express"))
        val lateShort = trip(leg(departMin = 120, arriveMin = 130, tripId = "late-short"))

        val withRef = TransitComparison.rows(
            listOf(local, express, lateShort), referenceTimeMillis = base,
        )
        assertTrue(
            TransitBadge.FASTEST in withRef.first { it.trip.id == express.id }.badges,
            "later express arriving sooner is fastest from the reference time",
        )
        assertFalse(
            TransitBadge.FASTEST in withRef.first { it.trip.id == lateShort.id }.badges,
            "a 10-minute trip departing in 2 hours must not be crowned fastest",
        )
        assertFalse(TransitBadge.FASTEST in withRef.first { it.trip.id == local.id }.badges)

        // Without a reference, the raw shortest duration wins (documented fallback).
        val withoutRef = TransitComparison.rows(listOf(local, express, lateShort))
        assertTrue(TransitBadge.FASTEST in withoutRef.first { it.trip.id == lateShort.id }.badges)
    }
}

class StageHGuidanceAdviceTests {

    private fun phase(
        kind: TransitPhaseKind,
        departMin: Long?,
        durationMin: Long = 10,
        arriveMin: Long? = null,
    ): TransitPhase {
        val base = 1_700_000_000_000L
        return TransitPhase(
            kind = kind,
            legIndex = 0,
            depart = departMin?.let { base + it * 60_000L },
            arrive = arriveMin?.let { base + it * 60_000L },
            durationSeconds = durationMin * 60.0,
        )
    }

    private fun state(phases: List<TransitPhase>, index: Int = 0): TransitJourneyState {
        val trip = TransitTrip(null, null, 1800.0, 0, emptyList())
        return TransitJourneyState(
            TransitJourneyPlan(trip = trip, phases = phases),
            phaseIndex = index,
            startedAt = 1_700_000_000_000L,
        )
    }

    @Test fun tightWalkToConnectionWarnsAndMissedOffersReplacement() {
        val now = 1_700_000_000_000L
        val walking = state(
            listOf(
                phase(TransitPhaseKind.WALK, departMin = 0, durationMin = 5),
                phase(TransitPhaseKind.WAIT, departMin = 6),
                phase(TransitPhaseKind.RIDE, departMin = 10),
            ),
        )
        // 10 min until the ride, 5 min of walk phases ahead (wait excluded) -> tight-ish slack 5 min.
        assertEquals(TransitTransferMargin.TIGHT, TransitGuidanceAdvice.transferWarning(walking, now + 4 * 60_000L))
        // Past departure while still walking: missed, replacement offered.
        val missed = TransitGuidanceAdvice.transferWarning(walking, now + 11 * 60_000L)
        assertEquals(TransitTransferMargin.MISSED, missed)
        assertTrue(TransitGuidanceAdvice.offerReplacement(walking, now + 11 * 60_000L))
        assertFalse(TransitGuidanceAdvice.offerReplacement(walking, now))
    }

    @Test fun noClockOnlyAutoBoardingInAdvice() {
        // Advice never advances phases: state machine transitions stay manual (board/alight).
        val waiting = state(listOf(phase(TransitPhaseKind.WAIT, departMin = 5), phase(TransitPhaseKind.RIDE, departMin = 9)))
        val advanced = waiting.advance()
        assertEquals(1, advanced.phaseIndex)
        // Boarding from WAIT is the explicit manual action, distinct from time passing.
        assertEquals(1, waiting.board().phaseIndex)
        assertEquals(0, waiting.phaseIndex, "advice/board calls do not mutate the original state")
    }

    @Test fun ridingWithoutNextRideIsComfortable() {
        // H-review regression: during an active RIDE the current ride's past departure
        // must never read as a missed connection.
        val base = 1_700_000_000_000L
        val riding = state(
            listOf(phase(TransitPhaseKind.RIDE, departMin = 0, arriveMin = 30)),
            index = 0,
        )
        assertEquals(
            TransitTransferMargin.COMFORTABLE,
            TransitGuidanceAdvice.transferWarning(riding, base + 10 * 60_000L),
        )
        assertFalse(TransitGuidanceAdvice.offerReplacement(riding, base + 10 * 60_000L))
    }

    @Test fun ridingWithTightOrMissedSecondRide() {
        // Slack is measured from max(now, current ride arrival) minus the walk between
        // rides: arrive 20 + 5 min walk -> depart 26 is tight (1 min), 23 is missed.
        val base = 1_700_000_000_000L
        fun journey(secondDepartMin: Long): TransitJourneyState = state(
            listOf(
                phase(TransitPhaseKind.RIDE, departMin = 0, arriveMin = 20),
                phase(TransitPhaseKind.WALK, departMin = 20, durationMin = 5),
                phase(TransitPhaseKind.RIDE, departMin = secondDepartMin, arriveMin = secondDepartMin + 15),
            ),
            index = 0,
        )
        val now = base + 10 * 60_000L
        assertEquals(TransitTransferMargin.TIGHT, TransitGuidanceAdvice.transferWarning(journey(26), now))
        assertEquals(TransitTransferMargin.MISSED, TransitGuidanceAdvice.transferWarning(journey(23), now))
        assertTrue(TransitGuidanceAdvice.offerReplacement(journey(23), now))
        assertFalse(TransitGuidanceAdvice.offerReplacement(journey(26), now))
    }
}
