package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage F-1 (F1–F7 core) pure contracts: stop-filter preservation, departure states +
 * midnight/agency clock, bounded vehicle interpolation + follow exits, directional line
 * identity, live journey margins/reminders, bounded favourite boards, and geographic
 * source discovery. Existing provider suites stay untouched.
 */
class AuroraStageF1TransitCoreTests {
    private val now = 1_800_000_000_000L

    private fun departure(
        line: String = "12",
        mode: String = "BUS",
        headsign: String = "North",
        time: Long = now + 600_000L,
        scheduled: Long? = null,
        delayMinutes: Int? = null,
        realtime: Boolean = false,
        cancelled: Boolean = false,
        tripId: String? = null,
        routeId: String? = null,
        directionId: String? = null,
        platform: String? = null,
        provider: TransitProvider = TransitProvider.TRANSITOUS,
        serviceDate: String? = null,
        agencyOffsetMinutes: Int? = null,
    ) = Transitous.Departure(
        line = line, mode = mode, color = null, textColor = null, headsign = headsign,
        time = time, delayMinutes = delayMinutes, tripId = tripId, routeId = routeId,
        directionId = directionId, scheduled = scheduled, realtime = realtime,
        cancelled = cancelled, platform = platform, provider = provider,
        serviceDate = serviceDate, agencyOffsetMinutes = agencyOffsetMinutes,
    )

    private fun vehicle(
        id: String = "v1",
        line: String = "12",
        headsign: String? = "North",
        provider: TransitProvider = TransitProvider.OBEHY,
        tripId: String? = null,
        fresh: Boolean = true,
    ) = TransitVehicle(
        provider = provider, id = id, line = line, mode = "BUS", color = null, textColor = null,
        headsign = headsign, location = LatLng(49.59, 17.25), bearing = 90.0,
        tripId = tripId, serviceDate = null, positionAt = now, lastSeen = now,
        state = "", punctuality = null, delayMinutes = 0, fresh = fresh, stale = !fresh,
    )

    // ---- F1 stop filter preservation ----

    @Test
    fun stopLineFilterSurvivesEmptyAndStaleRefreshes() {
        val bus = departure(line = "12", mode = "BUS", tripId = "a")
        val tram = departure(line = "4", mode = "TRAM", tripId = "b")
        val requested = DepartureLine(TransitLeg.Vehicle.BUS, "12")
        val first = StopDepartures(listOf(bus, tram), requested)
        assertEquals(requested, first.selected)
        assertEquals(listOf(bus), first.rows)
        assertFalse(first.filteredEmpty)

        // A refresh that temporarily has no 12s (stale/empty answer) keeps the request.
        val refresh = StopDepartures(listOf(tram), requested)
        assertEquals(requested, refresh.requestedLine, "filter must not be cleared by a refresh")
        assertNull(refresh.selected)
        assertTrue(refresh.filteredEmpty)

        val empty = StopDepartures(emptyList(), requested)
        assertEquals(requested, empty.requestedLine)
        assertTrue(empty.filteredEmpty)
        assertFalse(StopDepartures(listOf(tram), null).filteredEmpty)
    }

    // ---- F2 departure states, midnight rollover, agency timezone ----

    @Test
    fun departureClassifierCoversEveryState() {
        fun classify(d: Transitous.Departure, stale: Boolean = false, observedAt: Long? = null) =
            DepartureClassifier.classify(d, now, boardStale = stale, observedAtMillis = observedAt).status

        assertEquals(DepartureStatus.CANCELLED, classify(departure(cancelled = true, realtime = true)))
        assertEquals(DepartureStatus.STALE, classify(departure(realtime = true), stale = true))
        assertEquals(
            DepartureStatus.STALE,
            classify(departure(realtime = true), observedAt = now - DepartureClassifier.STALE_AFTER_MS - 1),
        )
        assertEquals(DepartureStatus.ARRIVING, classify(departure(time = now + 30_000)))
        assertEquals(DepartureStatus.ARRIVING, classify(departure(time = now - 30_000, realtime = true)))
        assertEquals(
            DepartureStatus.DELAYED,
            classify(departure(scheduled = now, delayMinutes = 3, realtime = true)),
        )
        assertEquals(
            DepartureStatus.EARLY,
            classify(departure(scheduled = now + 120_000, delayMinutes = -2, realtime = true)),
        )
        assertEquals(DepartureStatus.LIVE, classify(departure(scheduled = now, delayMinutes = 0, realtime = true)))
        assertEquals(DepartureStatus.SCHEDULED, classify(departure()))
        assertEquals(
            DepartureStatus.NO_SERVICE,
            DepartureClassifier.classify(
                timeMillis = null, scheduledMillis = null, delayMinutes = null,
                realtime = false, cancelled = false, nowMillis = now,
            ).status,
        )
        // Delay derived from scheduled vs realtime when the provider sends no delay figure.
        val derived = DepartureClassifier.classify(
            departure(time = now + 600_000, scheduled = now + 420_000, realtime = true), now,
        )
        assertEquals(DepartureStatus.DELAYED, derived.status)
        assertEquals(3, derived.delayMinutes)
        assertTrue(derived.isLive)
        assertFalse(DepartureClassifier.classify(departure(), now).isLive, "scheduled is never live")
    }

    @Test
    fun transitClockHandlesMidnightRolloverAndAgencyOffsets() {
        assertEquals(15L, TransitClock.dayCountdownMinutes(23 * 60 + 55, 10))
        assertEquals(0L, TransitClock.dayCountdownMinutes(10, 10))
        // Epoch: 23:55 -> next-day 00:10 is +15 minutes, never negative.
        val late = (23 * 60 + 55) * 60_000L
        val afterMidnight = late + 15 * 60_000L
        assertEquals(15L, TransitClock.minutesUntil(afterMidnight, late))
        assertEquals("23:55", TransitClock.formatTime(late, 0))
        assertEquals("00:10", TransitClock.formatTime(afterMidnight, 0))
        // Agency offsets wrap across days and format honestly; absent offset stays local/null.
        assertEquals("02:00", TransitClock.formatTime(0L, 120))
        assertEquals("23:00", TransitClock.formatTime(0L, -60))
        assertEquals("UTC+02:00", TransitClock.formatOffset(120))
        assertEquals("UTC-05:30", TransitClock.formatOffset(-330))
        assertEquals("UTC", TransitClock.formatOffset(0))
        assertEquals("02:00 UTC+02:00", TransitClock.agencyTime(0L, 120))
        assertNull(TransitClock.agencyTime(0L, null))
        val withAgency = DepartureClassifier.classify(
            departure(time = 0L + 3_600_000L, agencyOffsetMinutes = 60), 0L,
        )
        assertEquals("02:00 UTC+01:00", withAgency.agencyTime)
        assertEquals("02:00", withAgency.agencyClock, "large clock stays separate from the offset badge")
        assertEquals("UTC+01:00", withAgency.agencyOffsetText)
    }

    // ---- F3 bounded interpolation + follow/manual-exit ----

    @Test
    fun vehicleInterpolationIsBoundedAndFreezesWhenStale() {
        val prev = VehicleSample(LatLng(49.59, 17.25), 10_000L, 80.0)
        val curr = VehicleSample(LatLng(49.60, 17.26), 20_000L, 90.0)

        val mid = VehicleInterpolator.interpolate(prev, curr, 15_000L)
        assertEquals(49.595, mid!!.location.lat, 1e-9)
        assertEquals(17.255, mid.location.lng, 1e-9)
        assertFalse(mid.stale)

        // Before the first sample: the first observation, not a guess backwards.
        assertEquals(prev.location, VehicleInterpolator.interpolate(prev, curr, 0L)?.location)
        // After the newest sample: frozen at curr (zero extrapolation), however far ahead.
        val later = VehicleInterpolator.interpolate(prev, curr, 25_000L)
        assertEquals(curr.location, later?.location)
        assertFalse(later!!.stale)
        val farFuture = VehicleInterpolator.interpolate(prev, curr, 20_000L + 3_600_000L)
        assertEquals(curr.location, farFuture?.location)
        assertTrue(farFuture!!.stale)
        // Staleness begins immediately past the threshold.
        assertFalse(VehicleInterpolator.interpolate(prev, curr, 20_000L + VehicleInterpolator.STALE_THRESHOLD_MS)!!.stale)
        assertTrue(VehicleInterpolator.interpolate(prev, curr, 20_000L + VehicleInterpolator.STALE_THRESHOLD_MS + 1)!!.stale)
        // Reversed argument order still bounds to the newest observation.
        assertEquals(curr.location, VehicleInterpolator.interpolate(curr, prev, 99_000L)?.location)
        // Single sample freezes; empty input stays null.
        assertEquals(prev.location, VehicleInterpolator.interpolate(prev, null, 500_000L)?.location)
        assertNull(VehicleInterpolator.interpolate(null, null, 0L))
        assertEquals(
            curr.location,
            VehicleInterpolator.at(listOf(prev, curr), 20_000L + VehicleInterpolator.STALE_THRESHOLD_MS + 5)?.location,
        )
    }

    @Test
    fun vehicleFollowExitsImmediatelyOnManualPan() {
        var state = VehicleFollowPolicy.select("v1")
        assertFalse(state.following)
        state = VehicleFollowPolicy.toggleFollow(state)
        assertTrue(state.following)
        state = VehicleFollowPolicy.onManualPan(state)
        assertFalse(state.following, "manual pan/pinch exits follow at once")
        assertEquals("v1", state.selectedVehicleId, "selection itself survives the pan")
        // Updates for the selected vehicle keep the state; another vehicle never steals it.
        state = VehicleFollowPolicy.toggleFollow(state)
        state = VehicleFollowPolicy.onVehicleUpdated(state, vehicle(id = "v1"))
        assertTrue(state.following)
        state = VehicleFollowPolicy.onVehicleUpdated(state, vehicle(id = "other"))
        assertFalse(state.following)
        state = VehicleFollowPolicy.onVehicleUpdated(VehicleFollowPolicy.toggleFollow(VehicleFollowPolicy.select("v1")), null)
        assertFalse(state.following)
        assertFalse(VehicleFollowPolicy.toggleFollow(VehicleFollowState()).following, "no selection, no follow")
    }

    // ---- F4 directional identity + transfers ----

    @Test
    fun oppositeDirectionsAndProvidersNeverMergeByNumberAlone() {
        val north = TransitLineIdentity(
            TransitProvider.OBEHY, "12", routeId = "r1", directionId = "0", headsign = "North",
        )
        val south = north.copy(directionId = "1", headsign = "South")
        val otherProvider = north.copy(provider = TransitProvider.TRANSITOUS)
        val otherRoute = north.copy(routeId = "r2")
        assertTrue(TransitLinePolicy.sameLine(north, north.copy(tripId = "t9")))
        assertFalse(TransitLinePolicy.sameLine(north, south))
        assertFalse(TransitLinePolicy.sameLine(north, otherProvider))
        assertFalse(TransitLinePolicy.sameLine(north, otherRoute))

        val fromDeparture = TransitLineIdentity.of(
            departure(provider = TransitProvider.OBEHY, routeId = "r1", directionId = "0", tripId = "t1"),
        )
        assertTrue(TransitLinePolicy.sameLine(north, fromDeparture))

        // A live vehicle matches by provider + line + headsign (direction), or exact trip.
        assertTrue(north.matchesVehicle(vehicle(headsign = "North", tripId = "other-trip")))
        assertTrue(north.copy(tripId = "t1").matchesVehicle(vehicle(headsign = "South", tripId = "t1")))
        assertFalse(north.matchesVehicle(vehicle(headsign = "South")))
        assertFalse(north.matchesVehicle(vehicle(provider = TransitProvider.TRANSITOUS, headsign = "North")))
        // No direction/headsign and no exact trip: never claimed.
        assertFalse(TransitLineIdentity(TransitProvider.OBEHY, "12").matchesVehicle(vehicle(headsign = "North")))

        val live = TransitLinePolicy.vehiclesOnLine(
            listOf(vehicle(id = "a", headsign = "North"), vehicle(id = "b", headsign = "South"), vehicle(id = "c", headsign = "North", fresh = false)),
            north,
        )
        assertEquals(listOf("a"), live.map { it.id }, "only live vehicles on this direction")
    }

    @Test
    fun transferTagsOnlyAppearWhereMultipleLinesOrModesServe() {
        val stops = listOf(
            TransitStop("s1", "Alpha", 49.59, 17.25, null, null, null, false, 0),
            TransitStop("s2", "Beta", 49.60, 17.26, null, null, null, false, 1),
            TransitStop("s3", "Gamma", 49.61, 17.27, null, null, null, false, 2),
        )
        val candidates = listOf(
            TransitStopPlace(TransitProvider.OBEHY, "s1", "s1", "Alpha", LatLng(49.59, 17.25), modes = listOf("BUS")),
            TransitStopPlace(TransitProvider.OBEHY, "s2", "s2", "Beta", LatLng(49.60, 17.26), modes = listOf("BUS")),
            TransitStopPlace(TransitProvider.TRANSITOUS, "x2", "x2", "Beta", LatLng(49.60, 17.26), modes = listOf("TRAM")),
            TransitStopPlace(TransitProvider.OBEHY, "s3", "s3", "Gamma", LatLng(49.61, 17.27), modes = listOf("BUS")),
            TransitStopPlace(TransitProvider.TRANSITOUS, "y3", "y3", "Gamma", LatLng(49.61, 17.27), modes = listOf("BUS")),
        )
        val tags = TransitLinePolicy.transferTags(stops, candidates)
        assertNull(tags[0], "single-mode stop is not a transfer")
        assertEquals(setOf(TransitFilterMode.BUS, TransitFilterMode.TRAM), tags[1]?.modes)
        assertTrue(tags[1]!!.isTransfer)
        assertTrue(tags[2]!!.isTransfer, "two providers at one stop is a transfer")
        assertEquals(emptyMap(), TransitLinePolicy.transferTags(stops, emptyList()))
    }

    // ---- F5 remaining stops, alighting reminder, transfer margin ----

    private fun ridePhase(realtime: Boolean = true): TransitPhase {
        val origin = LatLng(49.590, 17.250)
        val stops = (0..4).map { i ->
            TransitStop(
                id = "stop$i", name = "Stop $i",
                lat = 49.590 + i * 0.002, lng = 17.250,
                scheduled = now + i * 120_000L, realtime = null,
                platform = null, cancelled = false, sequence = i,
            )
        }
        return TransitPhase(
            kind = TransitPhaseKind.RIDE, legIndex = 0, line = "12", mode = "BUS",
            fromName = "Stop 0", toName = "Stop 4", from = stops.first().let { LatLng(it.lat!!, it.lng!!) },
            to = stops.last().let { LatLng(it.lat!!, it.lng!!) },
            fromStopId = "stop0", toStopId = "stop4",
            depart = now, arrive = now + 480_000L, durationSeconds = 480.0, stops = 4,
            tripId = "trip1", routeId = "r1", directionId = "0",
            realtime = realtime, stopTimes = stops, serviceDate = "2026-12-14",
            path = stops.map { LatLng(it.lat!!, it.lng!!) },
        ).also { check(it.from == origin) }
    }

    @Test
    fun remainingStopsComeFromVerifiedPositionOnly() {
        val phase = ridePhase()
        // Rider GPS placed on Stop 2: next is Stop 3, two stops remain (3 and the alighting 4).
        val gps = TransitRides.status(phase, now + 240_000L, vehicle = null, user = LatLng(49.594, 17.250))
        assertEquals(TransitPositionSource.GPS, gps.source)
        assertEquals(2, gps.currentStopIndex)
        assertEquals(3, gps.nextStopIndex)
        assertEquals(4, gps.alightingStopIndex)
        assertEquals(2, gps.stopsRemaining)

        val reminder = AlightingReminderPolicy.evaluate(phase, gps)
        assertEquals("Stop 4", reminder?.stopName)
        assertEquals(2, reminder?.stopsRemaining)

        // The same position from the timetable alone never triggers the reminder.
        val schedule = TransitRides.status(phase, now + 250_000L, vehicle = null, user = null)
        assertEquals(TransitPositionSource.SCHEDULE, schedule.source)
        assertEquals(2, schedule.stopsRemaining)
        assertNull(AlightingReminderPolicy.evaluate(phase, schedule), "timetable estimate never auto-alights")
        val lost = TransitRides.status(phase, now + 250_000L, vehicle = null, user = null, gpsLost = true)
        assertEquals(TransitPositionSource.LOST, lost.source)
        assertNull(AlightingReminderPolicy.evaluate(phase, lost))
    }

    @Test
    fun transferMarginBandsAndReplacementTrigger() {
        val arrival = 1_000_000L
        assertEquals(TransferMargin.COMFORTABLE, TransferMarginPolicy.evaluate(arrival, arrival + 400_000).margin)
        assertEquals(TransferMargin.TIGHT, TransferMarginPolicy.evaluate(arrival, arrival + 200_000).margin)
        val atRisk = TransferMarginPolicy.evaluate(arrival, arrival + 60_000)
        assertEquals(TransferMargin.AT_RISK, atRisk.margin)
        assertTrue(atRisk.needsReplacement)
        val missed = TransferMarginPolicy.evaluate(arrival, arrival - 1)
        assertEquals(TransferMargin.MISSED, missed.margin)
        assertTrue(missed.needsReplacement)
        assertFalse(TransferMarginPolicy.needsReplacement(TransferMargin.COMFORTABLE))
        assertFalse(TransferMarginPolicy.needsReplacement(TransferMargin.TIGHT))
        // Missing realtime / walking-only arrival stays honestly unknown, never a false margin.
        val unknown = TransferMarginPolicy.evaluate(null, arrival + 60_000)
        assertEquals(TransferMargin.UNKNOWN, unknown.margin)
        assertFalse(unknown.needsReplacement)
        assertEquals(TransferMargin.UNKNOWN, TransferMarginPolicy.evaluate(arrival, null).margin)
    }

    @Test
    fun liveVehicleDelayShiftsTransferFromComfortableToMissed() {
        val plannedArrive = 2_000_000L
        val departure = plannedArrive + 400_000L
        // On the planned delay the transfer is comfortable…
        val planned = TransferMarginPolicy.effectiveArrival(plannedArrive, plannedDelayMin = 0, liveDelayMin = null)
        assertEquals(plannedArrive, planned)
        assertEquals(TransferMargin.COMFORTABLE, TransferMarginPolicy.evaluate(planned, departure).margin)
        // …the same train slipping +8 min live mid-ride shifts arrival past the departure.
        val slipped = TransferMarginPolicy.effectiveArrival(plannedArrive, plannedDelayMin = 0, liveDelayMin = 8)
        assertEquals(plannedArrive + 480_000L, slipped)
        val missed = TransferMarginPolicy.evaluate(slipped, departure)
        assertEquals(TransferMargin.MISSED, missed.margin)
        assertTrue(missed.needsReplacement)
        // Only the delay beyond what was already planned shifts the arrival.
        assertEquals(
            plannedArrive + 180_000L,
            TransferMarginPolicy.effectiveArrival(plannedArrive, plannedDelayMin = 2, liveDelayMin = 5),
        )
        assertEquals(
            TransferMargin.AT_RISK,
            TransferMarginPolicy.evaluate(
                TransferMarginPolicy.effectiveArrival(plannedArrive, 0, 5),
                plannedArrive + 400_000L,
            ).margin,
        )
        assertNull(TransferMarginPolicy.effectiveArrival(null, 0, 8))
    }

    @Test
    fun easeSteppingStaysBetweenSamplesAndEndsAtNewest() {
        val older = VehicleSample(LatLng(49.59, 17.25), 10_000L)
        val newer = VehicleSample(LatLng(49.60, 17.26), 20_000L)
        val span = newer.atMillis - older.atMillis
        var lastLat = older.location.lat
        for (step in 1..14) {
            val t = step / 14.0
            val at = older.atMillis + (span * t).toLong()
            val shown = VehicleInterpolator.interpolate(older, newer, at)!!
            assertTrue(shown.location.lat in older.location.lat..newer.location.lat, "step $step within older..newer")
            assertTrue(shown.location.lng in older.location.lng..newer.location.lng, "step $step within older..newer")
            assertTrue(shown.location.lat >= lastLat, "ease never jumps backwards")
            lastLat = shown.location.lat
        }
        assertEquals(newer.location.lat, lastLat, 1e-9)
        // And past the newest observation the ease target stays frozen there.
        assertEquals(newer.location, VehicleInterpolator.interpolate(older, newer, newer.atMillis + 600_000L)?.location)
    }

    // ---- F6 favourite board caps + offscreen pause ----

    @Test
    fun favoriteBoardIsCappedAndPausesOffscreen() {
        val stops = (1..5).map { "stop$it" }
        assertEquals(listOf("stop1", "stop2", "stop3"), FavoriteDepartureBoardPolicy.cappedStops(stops))
        val rows = (1..5).map { departure(time = now + it * 60_000L) }
        assertEquals(3, FavoriteDepartureBoardPolicy.cappedDepartures(rows).size)

        assertTrue(FavoriteDepartureBoardPolicy.shouldRefresh(null, now, homeVisible = true))
        assertFalse(FavoriteDepartureBoardPolicy.shouldRefresh(null, now, homeVisible = false), "searching/planning/navigating pauses")
        assertFalse(FavoriteDepartureBoardPolicy.shouldRefresh(null, now, homeVisible = true, appVisible = false), "backgrounded pauses")
        assertFalse(FavoriteDepartureBoardPolicy.shouldRefresh(now, now + 44_999L, homeVisible = true))
        assertTrue(FavoriteDepartureBoardPolicy.shouldRefresh(now, now + 45_000L, homeVisible = true))
    }

    // ---- F7 geographic discovery, overlap, outages, never spoofing live ----

    @Test
    fun sourceDiscoveryFollowsGeographyAndCapability() {
        val prague = LatLng(50.0755, 14.4378)
        val vienna = LatLng(48.2082, 16.3738)
        val newYork = LatLng(40.7128, -74.0060)
        val sydney = LatLng(-33.8688, 151.2093)
        assertTrue(Geo.inCzechia(prague))
        assertFalse(Geo.inCzechia(vienna))
        assertFalse(Geo.inCzechia(newYork))
        assertFalse(Geo.inCzechia(sydney))

        // Automatic: Oběhy inside Czechia for boards/stops, Transitous planning everywhere.
        assertEquals(TransitProvider.OBEHY, TransitSourcePolicy.providerAt(TransitProvider.AUTO, prague, TransitCapability.BOARDS))
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.providerAt(TransitProvider.AUTO, prague, TransitCapability.PLANNING))
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.providerAt(TransitProvider.AUTO, vienna, TransitCapability.BOARDS))
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.providerAt(TransitProvider.AUTO, newYork, TransitCapability.BOARDS))
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.providerAt(TransitProvider.AUTO, sydney, TransitCapability.LIVE_VEHICLES))
        // Cross-city: the board follows the stop's geography; planning is always Transitous.
        assertEquals(TransitProvider.OBEHY, TransitSourcePolicy.providerAt(TransitProvider.AUTO, prague, TransitCapability.STOPS))
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.providerAt(TransitProvider.AUTO, vienna, TransitCapability.STOPS))
        // Manual choices keep their semantics, still bounded by coverage.
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.providerAt(TransitProvider.OBEHY, newYork, TransitCapability.BOARDS))
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.providerAt(TransitProvider.TRANSITOUS, prague, TransitCapability.BOARDS))

        // Outage fallback: boards/stops only, in Czechia, under Automatic; live never falls back.
        assertEquals(
            TransitProvider.TRANSITOUS,
            TransitSourcePolicy.fallbackFor(TransitProvider.AUTO, prague, TransitCapability.BOARDS, TransitProvider.OBEHY),
        )
        assertNull(TransitSourcePolicy.fallbackFor(TransitProvider.AUTO, prague, TransitCapability.LIVE_VEHICLES, TransitProvider.OBEHY))
        assertNull(TransitSourcePolicy.fallbackFor(TransitProvider.AUTO, newYork, TransitCapability.BOARDS, TransitProvider.TRANSITOUS))
        assertNull(TransitSourcePolicy.fallbackFor(TransitProvider.OBEHY, prague, TransitCapability.BOARDS, TransitProvider.OBEHY))
    }

    @Test
    fun agencyOverlapNeverFalselyCollapsesAndScheduledIsNeverLive() {
        val scheduled = now + 600_000L
        val obehy = departure(
            provider = TransitProvider.OBEHY, tripId = "jdf:trip:1", scheduled = scheduled,
            time = scheduled, serviceDate = "2026-12-14",
        )
        val mirror = departure(
            provider = TransitProvider.TRANSITOUS, tripId = "motis:trip:9", scheduled = scheduled,
            time = scheduled, serviceDate = "2026-12-14",
        )
        // Unverified boards: different provider trip ids are separate services.
        assertEquals(2, TransitSourcePolicy.mergeBoards(
            Transitous.Board("Stop", listOf(obehy), provider = TransitProvider.OBEHY),
            Transitous.Board("Stop", listOf(mirror), provider = TransitProvider.TRANSITOUS),
        )!!.departures.size)
        // Verified same stop + every fact agreeing: one unique call collapses.
        assertEquals(1, TransitSourcePolicy.mergeBoards(
            Transitous.Board("Stop", listOf(obehy), provider = TransitProvider.OBEHY),
            Transitous.Board("Stop", listOf(mirror), provider = TransitProvider.TRANSITOUS),
            verifiedStop = true,
        )!!.departures.size)
        // Exact shared trip id collapses even without the verified-stop comparison.
        val sameTrip = mirror.copy(tripId = "jdf:trip:1")
        assertEquals(1, TransitSourcePolicy.mergeBoards(
            Transitous.Board("Stop", listOf(obehy), provider = TransitProvider.OBEHY),
            Transitous.Board("Stop", listOf(sameTrip), provider = TransitProvider.TRANSITOUS),
        )!!.departures.size)

        // Outage: an empty primary yields the fallback board, never an invented one.
        val fallback = Transitous.Board("Stop", listOf(mirror), provider = TransitProvider.TRANSITOUS)
        assertEquals(fallback, TransitSourcePolicy.chooseBoard(null, fallback))
        assertEquals(fallback, TransitSourcePolicy.chooseBoard(Transitous.Board("Stop", emptyList()), fallback))

        // Scheduled rows and stale vehicles are never presented as live.
        assertEquals(DepartureStatus.SCHEDULED, DepartureClassifier.classify(departure(), now).status)
        assertFalse(DepartureClassifier.classify(departure(), now).isLive)
        assertEquals(
            emptyList(),
            TransitVehicleSelection.visible(listOf(vehicle(fresh = false)), freshOnly = true),
        )
        assertEquals(
            1,
            TransitVehicleSelection.visible(listOf(vehicle(fresh = true)), freshOnly = true).size,
        )
    }
}
