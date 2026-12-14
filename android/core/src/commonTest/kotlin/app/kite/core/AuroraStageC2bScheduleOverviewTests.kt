package app.kite.core

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage C-2b (C7 + C8), pure core. Every expectation is computed from real zone rules:
 * Prague springs forward 2026-03-29 02:00→03:00 and falls back 2026-10-25 03:00→02:00;
 * New York springs 2026-03-08 and falls 2026-11-01. No fixed offsets anywhere.
 */
class AuroraStageC2bScheduleOverviewTests {
    private fun instant(isoLocal: String, zoneId: String): Long =
        LocalDateTime.parse(isoLocal).toInstant(TimeZone.of(zoneId)).toEpochMilliseconds()

    private fun route(
        mode: TravelMode = TravelMode.DRIVE,
        line: List<LatLng> = listOf(LatLng(50.0, 14.0), LatLng(50.01, 14.01), LatLng(50.02, 14.02)),
        maneuvers: MutableList<Maneuver> = mutableListOf(
            Maneuver(ManeuverType.DEPART, "Head out", line.first(), 0.0, 500.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left", line.getOrElse(1) { line.last() }, 500.0, 500.0),
            Maneuver(ManeuverType.ARRIVE, "You have arrived", line.last(), 1000.0, 0.0),
        ),
        duration: Double = 1800.0,
        source: String = "valhalla",
    ) = Route(
        mode = mode, polyline = line, distanceMeters = 1000.0,
        typicalSeconds = duration, trafficSeconds = null, summary = null,
        maneuvers = maneuvers, source = source,
    )

    // ---- C7 timing math ----

    @Test
    fun leaveNowDepartsAtNowAndAddsDurationPlusDwell() {
        val now = instant("2026-06-15T10:00:00", "Europe/Prague")
        val t = ScheduleSupport.times(TripSchedule.leaveNow("Europe/Prague"), now, 3600.0, dwellSeconds = 600.0)
        assertEquals(now, t.departureMillis)
        assertEquals(now + 4_200_000L, t.arrivalMillis)
        assertFalse(t.crossesMidnight)
        assertEquals(0L, t.arrivalDayOffsetDays)
    }

    @Test
    fun departAtAddsRouteDurationAndDwell() {
        val depart = instant("2026-06-15T14:30:00", "Europe/Prague")
        val t = ScheduleSupport.times(
            TripSchedule.departAt(depart, "Europe/Prague"), nowMillis = depart - 3_600_000L,
            durationSeconds = 1800.0, dwellSeconds = 900.0,
        )
        assertEquals(depart, t.departureMillis)
        assertEquals(depart + 2_700_000L, t.arrivalMillis)
        assertEquals("14:30", ScheduleSupport.formatClock(t.departureMillis, "Europe/Prague"))
        assertEquals("15:15", ScheduleSupport.formatClock(t.arrivalMillis, "Europe/Prague"))
    }

    @Test
    fun arriveBySubtractsRouteDurationAndDwellToShowRequiredDeparture() {
        val arrive = instant("2026-06-15T18:00:00", "Europe/Prague")
        val t = ScheduleSupport.times(
            TripSchedule.arriveBy(arrive, "Europe/Prague"), nowMillis = arrive - 86_400_000L,
            durationSeconds = 3600.0, dwellSeconds = 600.0,
        )
        assertEquals(arrive, t.arrivalMillis)
        assertEquals(arrive - 4_200_000L, t.departureMillis)
        assertEquals("16:50", ScheduleSupport.formatClock(t.departureMillis, "Europe/Prague"))
    }

    @Test
    fun earlierClockTimeTodayRollsToTomorrowAndLaterClockStaysToday() {
        val zone = "Europe/Prague"
        val now = instant("2026-06-15T22:00:00", zone)
        val early = ScheduleSupport.resolveClockTime(now, 1, 0, zone)
        assertEquals("2026-06-16", ScheduleSupport.formatDate(early, zone))
        assertEquals("01:00", ScheduleSupport.formatClock(early, zone))
        val late = ScheduleSupport.resolveClockTime(now, 23, 0, zone)
        assertEquals("2026-06-15", ScheduleSupport.formatDate(late, zone))
        assertEquals("23:00", ScheduleSupport.formatClock(late, zone))
    }

    @Test
    fun arrivalCrossingMidnightReportsNextDay() {
        val zone = "Europe/Prague"
        val depart = instant("2026-06-15T23:30:00", zone)
        val t = ScheduleSupport.times(TripSchedule.departAt(depart, zone), depart, 3600.0)
        assertTrue(t.crossesMidnight)
        assertEquals(1L, t.arrivalDayOffsetDays)
        assertEquals("2026-06-16", ScheduleSupport.formatDate(t.arrivalMillis, zone))
        assertEquals("00:30", ScheduleSupport.formatClock(t.arrivalMillis, zone))
    }

    @Test
    fun timezoneOffsetsAreResolvedPerInstantNotFixed() {
        val pragueWinter = instant("2026-01-15T12:00:00", "Europe/Prague")
        val pragueSummer = instant("2026-07-15T12:00:00", "Europe/Prague")
        assertEquals(3600, ScheduleSupport.offsetSecondsAt(pragueWinter, "Europe/Prague"))
        assertEquals(7200, ScheduleSupport.offsetSecondsAt(pragueSummer, "Europe/Prague"))
        val nyWinter = instant("2026-01-15T12:00:00", "America/New_York")
        val nySummer = instant("2026-07-15T12:00:00", "America/New_York")
        assertEquals(-5 * 3600, ScheduleSupport.offsetSecondsAt(nyWinter, "America/New_York"))
        assertEquals(-4 * 3600, ScheduleSupport.offsetSecondsAt(nySummer, "America/New_York"))
        // The same epoch instant renders different wall clocks per zone.
        assertEquals("12:00", ScheduleSupport.formatClock(pragueWinter, "Europe/Prague"))
        assertEquals("06:00", ScheduleSupport.formatClock(pragueWinter, "America/New_York"))
    }

    @Test
    fun dstSpringForwardGapNeverProducesANonexistentLocalTime() {
        // 2026-03-29 in Prague: 02:00 CET jumps to 03:00 CEST, so 02:30 does not exist.
        val zone = "Europe/Prague"
        val before = instant("2026-03-29T01:30:00", zone)
        val resolved = ScheduleSupport.resolveClockTime(before, 2, 30, zone)
        val local = ScheduleSupport.local(resolved, zone)
        assertEquals("2026-03-29", ScheduleSupport.formatDate(resolved, zone))
        assertEquals(3, local.hour, "gap time must resolve after the jump, was $local")
        assertEquals(7200, ScheduleSupport.offsetSecondsAt(resolved, zone))
        // A normal post-gap clock time keeps its face value with the new offset.
        val four = ScheduleSupport.resolveClockTime(before, 4, 0, zone)
        assertEquals("04:00", ScheduleSupport.formatClock(four, zone))
        assertEquals(7200, ScheduleSupport.offsetSecondsAt(four, zone))
        // New York: 2026-03-08 02:00 EST -> 03:00 EDT.
        val nyZone = "America/New_York"
        val nyBefore = instant("2026-03-08T01:30:00", nyZone)
        val nyResolved = ScheduleSupport.resolveClockTime(nyBefore, 2, 30, nyZone)
        assertEquals(3, ScheduleSupport.local(nyResolved, nyZone).hour)
        assertEquals(-4 * 3600, ScheduleSupport.offsetSecondsAt(nyResolved, nyZone))
    }

    @Test
    fun dstFallBackOverlapUsesTheFirstOccurrence() {
        // 2026-10-25 in Prague: 03:00 CEST falls back to 02:00 CET, so 02:30 occurs twice.
        val zone = "Europe/Prague"
        val before = instant("2026-10-25T01:30:00", zone) // unambiguous CEST
        val resolved = ScheduleSupport.resolveClockTime(before, 2, 30, zone)
        assertEquals("02:30", ScheduleSupport.formatClock(resolved, zone))
        assertEquals(7200, ScheduleSupport.offsetSecondsAt(resolved, zone), "first occurrence is still CEST (+02)")
        // New York: 2026-11-01, 01:30 occurs first in EDT (-04).
        val nyZone = "America/New_York"
        val nyBefore = instant("2026-11-01T00:30:00", nyZone)
        val nyResolved = ScheduleSupport.resolveClockTime(nyBefore, 1, 30, nyZone)
        assertEquals("01:30", ScheduleSupport.formatClock(nyResolved, nyZone))
        assertEquals(-4 * 3600, ScheduleSupport.offsetSecondsAt(nyResolved, nyZone))
    }

    @Test
    fun rollingToTomorrowPreservesTheClockAcrossADstTransition() {
        // Picked 09:00 on the spring-forward day already passed: tomorrow-of-pick is the
        // transition day itself, and the answer keeps 09:00 wall time at the new offset
        // (23 epoch hours later, not 24).
        val zone = "Europe/Prague"
        val picked = instant("2026-03-28T09:00:00", zone)
        val now = instant("2026-03-28T10:00:00", zone)
        val resolved = ScheduleSupport.resolveScheduleInstant(TripScheduleKind.DEPART_AT, picked, now, zone)
        assertEquals("2026-03-29", ScheduleSupport.formatDate(resolved, zone))
        assertEquals("09:00", ScheduleSupport.formatClock(resolved, zone))
        assertEquals(7200, ScheduleSupport.offsetSecondsAt(resolved, zone))
        assertEquals(23 * 3600_000L, resolved - picked)
    }

    // ---- C7 provider capability + encodings ----

    @Test
    fun providerCapabilityMatrixIsHonestPerProvider() {
        for (provider in listOf(ScheduleProvider.TRANSIT, ScheduleProvider.VALHALLA, ScheduleProvider.APPLE)) {
            for (kind in TripScheduleKind.entries) {
                assertTrue(ScheduleSupport.supports(provider, kind), "$provider/$kind")
            }
        }
        for (provider in listOf(ScheduleProvider.OSRM, ScheduleProvider.GOOGLE)) {
            assertTrue(ScheduleSupport.supports(provider, TripScheduleKind.LEAVE_NOW), "$provider leave now")
            assertFalse(ScheduleSupport.supports(provider, TripScheduleKind.DEPART_AT), "$provider depart")
            assertFalse(ScheduleSupport.supports(provider, TripScheduleKind.ARRIVE_BY), "$provider arrive")
        }
        assertTrue(ScheduleSupport.supports(RouteEngine.VALHALLA, TripScheduleKind.ARRIVE_BY))
        assertTrue(ScheduleSupport.supports(RouteEngine.APPLE, TripScheduleKind.DEPART_AT))
        assertFalse(ScheduleSupport.supports(RouteEngine.OSRM, TripScheduleKind.DEPART_AT))
        assertFalse(ScheduleSupport.supports(RouteEngine.GOOGLE, TripScheduleKind.ARRIVE_BY))
        assertTrue(ScheduleSupport.supports(RouterChoice.AUTO, TripScheduleKind.DEPART_AT))
        assertFalse(ScheduleSupport.supports(RouterChoice.OSRM, TripScheduleKind.DEPART_AT))
        assertTrue(ScheduleSupport.supports("valhalla", TripScheduleKind.ARRIVE_BY))
        assertFalse(ScheduleSupport.supports("osm", TripScheduleKind.DEPART_AT))
        assertFalse(ScheduleSupport.supports("mystery", TripScheduleKind.DEPART_AT))
        assertTrue(ScheduleSupport.supports("mystery", TripScheduleKind.LEAVE_NOW))
    }

    @Test
    fun scheduleReportNamesUnsupportedSchedulingOnTheActualEngine() {
        val depart = TripSchedule.departAt(instant("2026-06-15T14:30:00", "Europe/Prague"), "Europe/Prague")
        assertEquals(
            ScheduleReport(ScheduleProvider.OSRM, TripScheduleKind.DEPART_AT, supported = false),
            ScheduleSupport.reportForSource("osm", depart),
        )
        assertFalse(ScheduleSupport.reportForSource("osm", depart)!!.usesSchedule)
        assertTrue(ScheduleSupport.reportForSource("valhalla", depart)!!.usesSchedule)
        assertTrue(ScheduleSupport.reportForSource("apple", depart)!!.usesSchedule)
        assertFalse(ScheduleSupport.reportForSource("google", depart)!!.supported)
        assertNull(ScheduleSupport.reportForSource("unknown", depart))
        val now = TripSchedule.leaveNow("Europe/Prague")
        assertTrue(ScheduleSupport.reportForSource("osm", now)!!.supported)
        assertFalse(ScheduleSupport.reportForSource("osm", now)!!.usesSchedule)
    }

    @Test
    fun valhallaDateTimeEncodesTypeAndLocalWallTimeExactly() {
        val zone = "Europe/Prague"
        val at = instant("2026-06-15T14:30:00", zone)
        val earlier = at - 3_600_000L
        assertEquals(
            mapOf("type" to 1, "value" to "2026-06-15T14:30"),
            ScheduleSupport.valhallaDateTime(TripSchedule.departAt(at, zone), earlier),
        )
        assertEquals(
            mapOf("type" to 2, "value" to "2026-06-15T14:30"),
            ScheduleSupport.valhallaDateTime(TripSchedule.arriveBy(at, zone), earlier),
        )
        assertNull(ScheduleSupport.valhallaDateTime(TripSchedule.leaveNow(zone), earlier))
        // Zone matters: the same instant in New York is 08:30 wall time.
        val nyAt = instant("2026-06-15T08:30:00", "America/New_York")
        assertEquals(
            "2026-06-15T08:30",
            ScheduleSupport.valhallaDateTime(TripSchedule.departAt(nyAt, "America/New_York"), nyAt - 1000L)?.get("value"),
        )
    }

    @Test
    fun valhallaRequestBodyCarriesDateTimeOnlyForASchedule() {
        val a = LatLng(50.0, 14.0); val b = LatLng(50.02, 14.02)
        val zone = "Europe/Prague"
        val at = instant("2026-06-15T14:30:00", zone)
        val scheduled = ValhallaRouting.requestBody(
            a, b, TravelMode.DRIVE, RouteOptions(), emptyList(), false,
            schedule = TripSchedule.arriveBy(at, zone), scheduleNowMillis = at - 3_600_000L,
        )
        assertEquals(mapOf("type" to 2, "value" to "2026-06-15T14:30"), scheduled["date_time"])
        val historical = ValhallaRouting.requestBody(a, b, TravelMode.DRIVE, RouteOptions(), emptyList(), true, heading = 90.0)
        assertFalse(historical.containsKey("date_time"))
        val leaveNow = ValhallaRouting.requestBody(
            a, b, TravelMode.WALK, RouteOptions(), emptyList(), false,
            schedule = TripSchedule.leaveNow(zone), scheduleNowMillis = at,
        )
        assertFalse(leaveNow.containsKey("date_time"))
    }

    @Test
    fun appleScheduleCarriesExactlyOneDateOrNone() {
        val zone = "Europe/Prague"
        val at = instant("2026-06-15T14:30:00", zone)
        assertEquals(AppleSchedule(at, null), ScheduleSupport.appleSchedule(TripSchedule.departAt(at, zone), at - 1000L))
        assertEquals(AppleSchedule(null, at), ScheduleSupport.appleSchedule(TripSchedule.arriveBy(at, zone), at - 1000L))
        assertEquals(AppleSchedule(null, null), ScheduleSupport.appleSchedule(TripSchedule.leaveNow(zone), at))
    }

    @Test
    fun transitScheduleRoundTripsThroughTheLegacyPair() {
        val zone = "Europe/Prague"
        val at = instant("2026-06-15T14:30:00", zone)
        assertEquals(TripSchedule.leaveNow(zone), TripSchedule.fromTransit(null, false, zone))
        assertEquals(TripSchedule.departAt(at, zone), TripSchedule.fromTransit(at, false, zone))
        assertEquals(TripSchedule.arriveBy(at, zone), TripSchedule.fromTransit(at, true, zone))
        assertEquals(0, TripSchedule.leaveNow(zone).kind.transitKindInt)
        assertEquals(1, TripSchedule.departAt(at, zone).kind.transitKindInt)
        assertEquals(2, TripSchedule.arriveBy(at, zone).kind.transitKindInt)
        assertEquals(at, TripSchedule.arriveBy(at, zone).toTransitTime())
        assertTrue(TripSchedule.arriveBy(at, zone).arriveBy)
        assertEquals(TripScheduleKind.ARRIVE_BY, TripScheduleKind.ofTransit(1, arriveBy = true))
        assertEquals(TripScheduleKind.DEPART_AT, TripScheduleKind.ofTransit(1, arriveBy = false))
        assertEquals(TripScheduleKind.LEAVE_NOW, TripScheduleKind.ofTransit(0, arriveBy = false))
    }

    @Test
    fun comparisonArrivalsFollowTheScheduleWithDwell() {
        val zone = "Europe/Prague"
        val at = instant("2026-06-15T14:00:00", zone)
        val fast = route(duration = 1800.0)
        val slow = route(duration = 3600.0)
        val routes = listOf(fast, slow)
        val departRows = RouteComparison.planningRows(
            routes, 0, nowMillis = at - 86_400_000L, schedule = TripSchedule.departAt(at, zone), dwellSeconds = 600.0,
        )
        assertEquals(at + 2_400_000L, departRows[0].arrivalMillis)
        assertEquals(at + 4_200_000L, departRows[1].arrivalMillis)
        val arriveRows = RouteComparison.planningRows(
            routes, 0, nowMillis = at - 86_400_000L, schedule = TripSchedule.arriveBy(at, zone), dwellSeconds = 600.0,
        )
        assertEquals(at, arriveRows[0].arrivalMillis)
        assertEquals(at, arriveRows[1].arrivalMillis)
        val nowRows = RouteComparison.planningRows(routes, 0, nowMillis = at)
        assertEquals(at + 1_800_000L, nowRows[0].arrivalMillis)
    }

    // ---- C8 overview steps + junctions ----

    @Test
    fun overviewStepsPreserveOrderFoldSilentAndKeepOriginalIndexes() {
        val line = listOf(LatLng(50.0, 14.0), LatLng(50.001, 14.0), LatLng(50.002, 14.0), LatLng(50.003, 14.0))
        val r = route(line = line, maneuvers = mutableListOf(
            Maneuver(ManeuverType.DEPART, "Head out", line[0], 0.0, 100.0),
            Maneuver(ManeuverType.STRAIGHT, "Continue on Main", line[1], 100.0, 50.0, silent = true),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left", line[2], 150.0, 200.0),
            Maneuver(ManeuverType.ARRIVE, "You have arrived", line[3], 350.0, 0.0),
        ))
        val steps = RouteOverview.steps(r)
        assertEquals(listOf(0, 2, 3), steps.map { it.originalIndex })
        assertEquals(150.0, steps[0].distanceMeters)
        assertEquals("Head out", steps[0].instruction)
        assertEquals(ManeuverType.TURN_LEFT, steps[1].type)
        // `from` starts mid-route like the navigation steps list.
        assertEquals(listOf(2, 3), RouteOverview.steps(r, from = 2).map { it.originalIndex })
    }

    @Test
    fun complexJunctionDetectionUsesOnlyTheManeuversOwnEvidence() {
        val at = LatLng(50.0, 14.0)
        fun m(type: ManeuverType, lanes: List<Lane> = emptyList(), lanesAt: Double? = null) =
            Maneuver(type, "x", at, 100.0, 10.0, lanes = lanes, lanesAt = lanesAt)
        assertEquals(JunctionKind.ROUNDABOUT, RouteOverview.complexKind(m(ManeuverType.ROUNDABOUT)))
        assertEquals(JunctionKind.RAMP, RouteOverview.complexKind(m(ManeuverType.RAMP_RIGHT)))
        assertEquals(JunctionKind.FORK, RouteOverview.complexKind(m(ManeuverType.FORK_LEFT)))
        assertEquals(JunctionKind.KEEP, RouteOverview.complexKind(m(ManeuverType.KEEP_RIGHT)))
        assertEquals(JunctionKind.MERGE, RouteOverview.complexKind(m(ManeuverType.MERGE)))
        assertEquals(JunctionKind.UTURN, RouteOverview.complexKind(m(ManeuverType.UTURN)))
        assertNull(RouteOverview.complexKind(m(ManeuverType.STRAIGHT)))
        assertNull(RouteOverview.complexKind(m(ManeuverType.TURN_RIGHT)))
        // Verified provider lanes make an ordinary turn lane-guided…
        val lanes = listOf(
            Lane(listOf("left"), valid = true),
            Lane(listOf("straight"), valid = true),
            Lane(listOf("straight"), valid = false),
        )
        assertEquals(JunctionKind.LANE_GUIDED, RouteOverview.complexKind(m(ManeuverType.TURN_LEFT, lanes, 100.0)))
        assertTrue(RouteOverview.hasVerifiedLanes(m(ManeuverType.TURN_LEFT, lanes, 100.0)))
        // …but synthetic merge geometry never does, and neither do stale lanes from another junction.
        val synthetic = lanes.map { it.copy(synthetic = true) }
        assertNull(RouteOverview.complexKind(m(ManeuverType.STRAIGHT, synthetic, 100.0)))
        assertNull(RouteOverview.complexKind(m(ManeuverType.TURN_LEFT, lanes, 500.0)))
    }

    // ---- C8 restrictions (evidence only) ----

    @Test
    fun restrictionsComeFromRealEvidenceOnly() {
        val london = listOf(LatLng(51.60, -0.60), LatLng(51.5074, -0.1278), LatLng(51.50, -0.12))
        val r = route(line = london, maneuvers = mutableListOf(
            Maneuver(ManeuverType.DEPART, "Head out", london[0], 0.0, 100.0),
            Maneuver(ManeuverType.STRAIGHT, "Take the ferry across", london[1], 100.0, 100.0),
            Maneuver(ManeuverType.ARRIVE, "You have arrived", london[2], 200.0, 0.0),
        ))
        val restrictions = RouteOverview.restrictions(
            r,
            tollInfo = RouteTollInfo(TollEvidence.HAS_TOLLS, listOf("M6 Toll")),
            cleanCar = false,
            avoidNames = listOf("Bassett Avenue"),
            options = RouteOptions(avoidFerries = true, avoidStairs = true),
        )
        assertEquals(TollEvidence.HAS_TOLLS, restrictions.tollEvidence)
        assertEquals(listOf("M6 Toll"), restrictions.tollNames)
        assertTrue(restrictions.ferryEvidence)
        assertFalse(restrictions.stairsEvidence, "requested avoidance is not route evidence")
        assertFalse(restrictions.unpavedEvidence)
        assertEquals(listOf("Bassett Avenue"), restrictions.avoidedRoadNames)
        assertTrue(restrictions.requestedAvoidOptions.contains(RouteOption.FERRIES))
        // C5 mode filtering is preserved: stairs avoidance is a walking option, so a drive
        // request never lists it (and the route text above gives no stairs evidence either).
        assertFalse(restrictions.requestedAvoidOptions.contains(RouteOption.STAIRS))
        assertTrue(
            restrictions.cleanAirZoneNames.contains("London ULEZ"),
            "route really enters ${restrictions.cleanAirZoneNames}",
        )
        // A clean car still pays in a charge-every-car zone only; London ULEZ drops out.
        val clean = RouteOverview.restrictions(r, cleanCar = true)
        assertFalse(clean.cleanAirZoneNames.contains("London ULEZ"))
        // Walking through the zone is not a car charge.
        val walk = RouteOverview.restrictions(route(mode = TravelMode.WALK, line = london))
        assertTrue(walk.cleanAirZoneNames.isEmpty())
        assertTrue(walk.chargeNames.isEmpty())
    }

    @Test
    fun unknownTollEvidenceNeverBecomesNoTolls() {
        val r = route()
        val unknown = RouteOverview.restrictions(r, tollInfo = RouteTollInfo(TollEvidence.UNKNOWN, listOf("M6 Toll")))
        assertEquals(TollEvidence.UNKNOWN, unknown.tollEvidence)
        assertTrue(unknown.tollNames.isEmpty(), "names without HAS_TOLLS evidence must not be shown as tolls")
        val free = RouteOverview.restrictions(r, tollInfo = TollEvidencePolicy.fromMapMatch(emptyList()))
        assertEquals(TollEvidence.TOLL_FREE_CONFIRMED, free.tollEvidence)
        assertTrue(free.tollNames.isEmpty())
        assertNull(TollEvidencePolicy.fromMapMatch(null).let { if (it.evidence == TollEvidence.UNKNOWN) null else it })
    }

    @Test
    fun chargeEvidenceIsOnlyWhereTheRouteReallyGoes() {
        val dartford = listOf(LatLng(51.46, 0.25), LatLng(51.4647, 0.2586), LatLng(51.47, 0.27))
        val r = route(line = dartford)
        val restrictions = RouteOverview.restrictions(r)
        assertTrue(restrictions.chargeNames.contains("Dartford Crossing"), "was ${restrictions.chargeNames}")
        val elsewhere = RouteOverview.restrictions(route())
        assertTrue(elsewhere.chargeNames.isEmpty())
        assertFalse(elsewhere.hasAnyEvidence)
    }

    // ---- C8 elevation ----

    @Test
    fun elevationSummarizesOnlyRealOrderedSamples() {
        val s = ElevationSupport.summarize(listOf(100.0, 110.0, 105.0, 120.0))
        assertNotNull(s)
        assertEquals(25.0, s.ascentMeters)
        assertEquals(5.0, s.descentMeters)
        assertEquals(100.0, s.minMeters)
        assertEquals(120.0, s.maxMeters)
        assertEquals(4, s.samples)
        assertNull(ElevationSupport.summarize(emptyList()))
        assertNull(ElevationSupport.summarize(listOf(100.0)))
        assertNull(ElevationSupport.summarize(listOf(100.0, Double.NaN)))
        assertNull(ElevationSupport.summarize(listOf(100.0, 99_000.0)))
    }

    @Test
    fun valhallaHeightParsingAcceptsRangeHeightAndRejectsGarbage() {
        val parsed = ElevationSupport.parseHeightResponse(
            mapOf("range_height" to listOf(listOf(0.0, 100.0), listOf(0.1, 115.0), listOf(0.2, 90.0)))
        )
        assertNotNull(parsed)
        assertEquals(15.0, parsed.ascentMeters)
        assertEquals(25.0, parsed.descentMeters)
        assertEquals(3, parsed.samples)
        assertNotNull(ElevationSupport.parseHeightResponse(mapOf("height" to listOf(10.0, 20.0, 15.0))))
        assertNull(ElevationSupport.parseHeightResponse(mapOf("shape" to listOf(1.0, 2.0))))
        assertNull(ElevationSupport.parseHeightResponse(null))
        assertNull(ElevationSupport.parseHeightResponse(mapOf("range_height" to listOf(listOf(0.0, 100.0)))))
    }

    @Test
    fun elevationCacheKeysOnGeometryAndEvictsBoundedly() {
        val cache = ElevationCache(capacity = 2)
        val lineA = listOf(LatLng(50.0, 14.0), LatLng(50.01, 14.01))
        val lineB = listOf(LatLng(50.0, 14.0), LatLng(50.02, 14.02))
        val summary = ElevationSupport.summarize(listOf(1.0, 2.0))!!
        assertTrue(cache.key("r1", lineA) != cache.key("r1", lineB), "different geometry, different key")
        cache.put(cache.key("r1", lineA), summary)
        cache.put(cache.key("r2", lineA), summary)
        cache.put(cache.key("r3", lineA), summary)
        assertNull(cache.get(cache.key("r1", lineA)))
        assertEquals(summary, cache.get(cache.key("r3", lineA)))
    }

    @Test
    fun valhallaHeightRequestsAreBoundedAndShapedLikeTheEndpoint() {
        assertTrue(ValhallaHeight.endpoint().endsWith("/height"))
        val long = (0..500).map { LatLng(50.0 + it * 0.001, 14.0) }
        val body = ValhallaHeight.requestBody(long)
        val shape = body["shape"] as List<*>
        assertTrue(shape.size <= 101, "shape must be sampled down, was ${shape.size}")
        // `/height` contract: range=true yields range_height; costing is not a height
        // parameter and a fixed resample would explode long routes past provider limits.
        assertEquals(true, body["range"])
        assertFalse(body.containsKey("costing"))
        assertFalse(body.containsKey("resample_distance"))
        assertNull(ElevationSupport.parseHeightResponse(mapOf("range_height" to "nope")))
    }

    // ---- C8 preview framing + restore machine ----

    @Test
    fun junctionPreviewFrameAnchorsOnTheManeuverWithRealGeometry() {
        val line = (0..10).map { LatLng(0.0, it * 0.001) }
        val maneuver = Maneuver(ManeuverType.TURN_RIGHT, "Turn right", line[5], 555.0, 100.0)
        val r = route(line = line, maneuvers = mutableListOf(
            Maneuver(ManeuverType.DEPART, "Head out", line[0], 0.0, 555.0),
            maneuver,
            Maneuver(ManeuverType.ARRIVE, "You have arrived", line.last(), 655.0, 0.0),
        ))
        val frame = RouteOverview.previewFrame(r, 1, 400f, 600f)
        assertNotNull(frame)
        assertEquals(line[5].lat, frame.target.lat, 0.01)
        assertEquals(line[5].lng, frame.target.lng, 0.01)
        assertTrue(frame.zoom.isFinite() && frame.zoom > 1.0)
        assertTrue(frame.halfHeightMeters >= 60.0)
        assertNull(RouteOverview.previewFrame(r, 9, 400f, 600f))
        assertNull(RouteOverview.previewFrame(route(line = listOf(line[0])), 0, 400f, 600f))
    }

    @Test
    fun previewSessionSnapshotsOnceAndRestoresExactlyOnDismiss() {
        val camera = CameraSnapshot(LatLng(50.0, 14.0), zoom = 13.5, bearing = 42.0, tilt = 0.0, padding = listOf(0.0, 120.0, 0.0, 300.0))
        val snapshot = PlannerPreviewSnapshot(selectedRouteIndex = 2, detentName = "PEEK", camera = camera)
        val session = PlannerPreviewSession()
        assertFalse(session.active)
        assertNull(session.dismiss(), "dismiss with no preview restores nothing")
        assertTrue(session.enter(snapshot, routeId = "route-a", maneuverIndex = 3))
        assertTrue(session.active)
        // A second enter (e.g. tapping another row while the card is up) must not overwrite
        // the original snapshot; prev/next only moves the maneuver.
        assertFalse(session.enter(PlannerPreviewSnapshot(0, "FULL", null), "route-b", 0))
        assertEquals(snapshot, session.snapshot)
        assertEquals("route-a", session.routeId)
        assertTrue(session.moveTo(4))
        assertEquals(4, session.maneuverIndex)
        assertEquals(snapshot, session.snapshot, "moving must never rewrite the restore point")
        val restored = session.dismiss()
        assertEquals(snapshot, restored)
        assertEquals(2, restored!!.selectedRouteIndex)
        assertEquals("PEEK", restored.detentName)
        assertEquals(camera, restored.camera)
        assertFalse(session.active)
        assertNull(session.maneuverIndex)
        assertNull(session.dismiss(), "second dismiss is a no-op, not a stale restore")
        // Fresh preview after dismiss snapshots afresh.
        val next = PlannerPreviewSnapshot(1, "HALF", null)
        assertTrue(session.enter(next, "route-c", 0))
        assertEquals(next, session.snapshot)
    }

    @Test
    fun routeChangeEndsThePreviewAndHandsBackTheSnapshot() {
        val session = PlannerPreviewSession()
        val snapshot = PlannerPreviewSnapshot(1, "HALF", CameraSnapshot(LatLng(1.0, 2.0), 10.0, 0.0, 0.0))
        assertTrue(session.enter(snapshot, "route-a", 2))
        assertFalse(session.moveTo(-1))
        val handed = session.onRouteChanged()
        assertEquals(snapshot, handed)
        assertFalse(session.active)
        assertNull(session.routeId)
        session.clear()
        assertFalse(session.active)
    }
}
