package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stage G: automatic source rules, live-only markers and safe board/vehicle merging. */
class AuroraStageGTransitSourcesTests {
    private val prague = LatLng(50.08, 14.42)
    private val olomouc = LatLng(49.59, 17.25)
    private val vienna = LatLng(48.2082, 16.3738)

    private fun vehicle(
        id: String,
        mode: String = "tram",
        lat: Double = 50.08,
        lng: Double = 14.42,
        fresh: Boolean = false,
        stale: Boolean = false,
        tripId: String? = "trip-1",
        serviceDate: String? = "2026-12-08",
        positionAt: Long? = 1_800_000_000_000L,
    ) = TransitVehicle(
        provider = TransitProvider.OBEHY,
        id = id,
        line = "22",
        mode = mode,
        color = null,
        textColor = null,
        headsign = "Nádraží",
        location = LatLng(lat, lng),
        bearing = 90.0,
        tripId = tripId,
        serviceDate = serviceDate,
        positionAt = positionAt,
        lastSeen = positionAt,
        state = "running",
        punctuality = "on_time",
        delayMinutes = 0,
        fresh = fresh,
        stale = stale,
    )

    private fun dep(
        line: String,
        tripId: String?,
        provider: TransitProvider,
        time: Long,
        headsign: String = "Centrum",
    ) = Transitous.Departure(
        line = line, mode = "bus", color = null, textColor = null, headsign = headsign,
        time = time, delayMinutes = null, tripId = tripId, provider = provider,
        serviceDate = "2026-12-08",
    )

    private fun board(provider: TransitProvider, vararg ds: Transitous.Departure) =
        Transitous.Board("Olomouc,hl.nádr.", ds.toList(), "stop-1", provider)

    @Test
    fun automaticCombinesByCapabilityAndManualChoicesStayManual() {
        assertEquals(TransitProvider.OBEHY, TransitSourcePolicy.providerAt(TransitProvider.AUTO, prague, TransitCapability.STOPS))
        assertEquals(TransitProvider.OBEHY, TransitSourcePolicy.providerAt(TransitProvider.AUTO, olomouc, TransitCapability.LIVE_VEHICLES))
        assertEquals(TransitProvider.OBEHY, TransitSourcePolicy.providerAt(TransitProvider.AUTO, prague, TransitCapability.BOARDS))
        assertEquals(TransitProvider.OBEHY, TransitSourcePolicy.providerAt(TransitProvider.AUTO, prague, TransitCapability.ENRICHMENT))
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.providerAt(TransitProvider.AUTO, prague, TransitCapability.PLANNING))
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.providerAt(TransitProvider.AUTO, vienna, TransitCapability.STOPS))
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.providerAt(TransitProvider.AUTO, vienna, TransitCapability.LIVE_VEHICLES))

        assertEquals(TransitProvider.OBEHY, TransitSourcePolicy.providerAt(TransitProvider.OBEHY, prague, TransitCapability.STOPS))
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.providerAt(TransitProvider.OBEHY, vienna, TransitCapability.STOPS))
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.providerAt(TransitProvider.TRANSITOUS, prague, TransitCapability.STOPS))
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.providerAt(TransitProvider.OBEHY, prague, TransitCapability.PLANNING))

        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.fallbackFor(
            TransitProvider.AUTO, prague, TransitCapability.BOARDS, TransitProvider.OBEHY,
        ))
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.fallbackFor(
            TransitProvider.AUTO, prague, TransitCapability.STOPS, TransitProvider.OBEHY,
        ))
        assertNull(TransitSourcePolicy.fallbackFor(
            TransitProvider.AUTO, prague, TransitCapability.LIVE_VEHICLES, TransitProvider.OBEHY,
        ))
        assertNull(TransitSourcePolicy.fallbackFor(
            TransitProvider.OBEHY, prague, TransitCapability.BOARDS, TransitProvider.OBEHY,
        ))
        assertNull(TransitSourcePolicy.fallbackFor(
            TransitProvider.AUTO, vienna, TransitCapability.BOARDS, TransitProvider.OBEHY,
        ))
    }

    @Test
    fun automaticIsTheNewDefaultButStoredManualKeysStillResolve() {
        assertEquals("AUTO", SettingsPreferenceContract.spec("transitSource")?.defaultValue)
        assertEquals("auto", TransitProvider.AUTO.key)
        assertEquals("Automatic", TransitProvider.AUTO.label)
        assertEquals(TransitProvider.OBEHY, TransitProvider.entries.firstOrNull { it.key == "obehy" })
        assertEquals(TransitProvider.TRANSITOUS, TransitProvider.entries.firstOrNull { it.key == "transitous" })
        assertTrue(TransitProvider.AUTO in TransitProvider.entries)
    }

    @Test
    fun boardPinsUseTheirNamedSourceAndAutomaticGenericPlacesMayFallBack() {
        assertEquals(TransitProvider.OBEHY, TransitSourcePolicy.boardPrimary(
            TransitProvider.AUTO, prague, TransitProvider.OBEHY.key,
        ))
        assertNull(TransitSourcePolicy.boardFallback(
            TransitProvider.AUTO, prague, TransitProvider.OBEHY.key, TransitProvider.OBEHY,
        ))
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.boardPrimary(
            TransitProvider.AUTO, prague, TransitProvider.TRANSITOUS.key,
        ))
        assertNull(TransitSourcePolicy.boardFallback(
            TransitProvider.AUTO, prague, TransitProvider.TRANSITOUS.key, TransitProvider.TRANSITOUS,
        ))
        assertEquals(TransitProvider.OBEHY, TransitSourcePolicy.boardPrimary(
            TransitProvider.AUTO, prague, "osm",
        ))
        assertEquals(TransitProvider.TRANSITOUS, TransitSourcePolicy.boardFallback(
            TransitProvider.AUTO, prague, "osm", TransitProvider.OBEHY,
        ))
    }

    @Test
    fun onlyARealFreshPositionCanBecomeAVehiclePin() {
        val now = 1_800_000_000_000L
        val bounds = SignalBounds(50.2, 14.6, 49.9, 14.2)
        val fresh = vehicle("fresh", fresh = true, positionAt = now - 5_000)
        val stale = vehicle("stale", stale = true, positionAt = now - 120_000)
        val scheduled = vehicle("scheduled-flixbus", mode = "coach", fresh = false, stale = false, positionAt = null, tripId = "flix-1")
        val outside = vehicle("outside", lat = 49.0, lng = 13.0, fresh = true)
        val bus = vehicle("bus", mode = "bus", fresh = true)
        val all = listOf(fresh, stale, scheduled, outside, bus)

        assertEquals(listOf("fresh", "bus"), TransitVehicleSelection.visible(all, bounds).map { it.id })
        assertEquals(listOf("fresh"), TransitVehicleSelection.visible(
            all, bounds, setOf(TransitFilterMode.TRAM), freshOnly = true,
        ).map { it.id })
        assertFalse(scheduled.isLive)
        assertTrue(TransitVehicleSelection.visible(all, bounds).none { it.id == "scheduled-flixbus" })
        assertEquals(listOf("fresh", "stale", "bus"), TransitVehicleSelection.visible(
            all, bounds, freshOnly = false,
        ).map { it.id })
    }

    @Test
    fun matchingActiveTripPrefersFreshButKeepsTheExactServiceIdentity() {
        val fresh = vehicle("fresh", fresh = true, tripId = "trip-1", serviceDate = "2026-12-08")
        val stale = vehicle("stale", stale = true, tripId = "trip-1", serviceDate = "2026-12-08")
        assertEquals("fresh", TransitVehicleSelection.matching(listOf(stale, fresh), "trip-1", "2026-12-08")?.id)
        assertEquals("stale", TransitVehicleSelection.matching(listOf(stale), "trip-1", "2026-12-08")?.id)
        assertNull(TransitVehicleSelection.matching(listOf(fresh), "trip-1", "2026-12-09"))
        assertNull(TransitVehicleSelection.matching(listOf(fresh), "other", "2026-12-08"))
    }

    @Test
    fun obehyParseDropsInvalidCoordinatesAndMissingPositionTimes() {
        val json = """
        {"vehicles":[
          {"vehicle_id":"ok","latitude":49.59,"longitude":17.25,"position_at":"2026-12-08T22:34:39+01:00",
           "line":{"short_name":"11","mode":"bus"},"headsign":"Lošov"},
          {"vehicle_id":"bad-lat","latitude":999,"longitude":17.25,"position_at":"2026-12-08T22:34:39+01:00",
           "line":{"short_name":"12","mode":"bus"}},
          {"vehicle_id":"bad-lon","latitude":49.59,"longitude":-999,"position_at":"2026-12-08T22:34:39+01:00",
           "line":{"short_name":"13","mode":"bus"}},
          {"vehicle_id":"no-time","latitude":49.59,"longitude":17.25,
           "line":{"short_name":"14","mode":"bus"}}
        ]}
        """.trimIndent()
        val answer = Obehy.parseVehicles(200, json.encodeToByteArray())
        assertTrue(answer.valid)
        assertEquals(1, answer.vehicles.size)
        assertEquals("ok", answer.vehicles.single().id)
    }

    @Test
    fun boardsMergeExactRowsKeepFlixbusAndSortAcrossMidnight() {
        val ob = board(
            TransitProvider.OBEHY,
            dep("22", "obehy-1", TransitProvider.OBEHY, 1_000),
            dep("22", "obehy-1", TransitProvider.OBEHY, 1_000), // same provider/trip duplicate
            dep("22", "obehy-2", TransitProvider.OBEHY, 2_000, "Airport"),
        )
        val tr = board(
            TransitProvider.TRANSITOUS,
            dep("FLIX", "flix-1", TransitProvider.TRANSITOUS, 500, "Vídeň"),
            dep("22", "transitous-1", TransitProvider.TRANSITOUS, 1_000),
            dep("22", "transitous-2", TransitProvider.TRANSITOUS, 3_000, "Airport"),
        )
        val merged = assertNotNull(TransitSourcePolicy.mergeBoards(ob, tr))
        assertEquals(listOf(500L, 1_000L, 1_000L, 2_000L, 3_000L), merged.departures.map { it.time })
        assertEquals(1, merged.departures.count { it.tripId == "obehy-1" })
        assertTrue(merged.departures.any { it.tripId == "flix-1" }, "unpaired FlixBus must survive")
        val flix = merged.departures.single { it.tripId == "flix-1" }
        assertEquals(TransitProvider.TRANSITOUS, flix.provider, "unpaired FlixBus keeps its provenance")
        assertFalse(flix.realtime, "a scheduled coach row is never relabelled live by merging")
        assertEquals(TransitProvider.AUTO, merged.provider)
        assertTrue(merged.departures.zipWithNext().all { (a, b) -> a.time <= b.time })
        // Parallel departures from the same line are not collapsed by line number.
        assertEquals(2, merged.departures.count { it.line == "22" && it.time == 1_000L })
    }

    @Test
    fun oneBoardSourceFailingOrEmptyNeverDropsTheOther() {
        val primary = board(TransitProvider.OBEHY, dep("1", "obehy-1", TransitProvider.OBEHY, 1_000))
        val fallback = board(TransitProvider.TRANSITOUS, dep("FLIX", "flix-1", TransitProvider.TRANSITOUS, 1_500))
        assertEquals(primary, TransitSourcePolicy.mergeBoards(primary, null))
        assertEquals(fallback, TransitSourcePolicy.mergeBoards(null, fallback))
        assertEquals(primary, TransitSourcePolicy.mergeBoards(primary, board(TransitProvider.TRANSITOUS)))
        assertNull(TransitSourcePolicy.mergeBoards(null, null))
        val mixed = assertNotNull(TransitSourcePolicy.mergeBoards(primary, fallback))
        assertEquals(setOf("obehy-1", "flix-1"), mixed.departures.map { it.tripId }.toSet())
    }

    @Test
    fun aValidEmptyNightBoardIsAnEmptyStateNotAnErrorOrAFakeVehicle() {
        val empty = Obehy.parseVehicles(200, """{"vehicles":[]}""".encodeToByteArray())
        assertTrue(empty.valid)
        assertTrue(empty.empty)
        assertNull(empty.error)
        assertTrue(TransitVehicleSelection.visible(empty.vehicles).isEmpty())
        val noBoard = TransitSourcePolicy.mergeBoards(null, null)
        assertNull(noBoard)
        val emptyBoard = TransitSourcePolicy.mergeBoards(
            board(TransitProvider.OBEHY), board(TransitProvider.TRANSITOUS),
        )
        assertNotNull(emptyBoard)
        assertTrue(emptyBoard.departures.isEmpty())
    }

    @Test
    fun exactTripIdIsRequiredForEnrichmentSoALineNameAloneCannotPair() {
        val sameLineA = trip("motis:a", "22", "Nádraží")
        val sameLineB = trip("motis:b", "22", "Nádraží")
        val json = """
        {"legs":[{"motis_trip_id":"motis:a","outcome":"resolved",
          "trip":{"trip_id":"obehy:a","service_date":"2026-12-08"},
          "line":{"short_name":"22","mode":"bus"}}]}
        """.trimIndent()
        val mapped = Obehy.applyEnrichment(
            listOf(sameLineA, sameLineB),
            Obehy.parseEnrichment(json.encodeToByteArray()),
        )
        assertEquals("obehy:a", mapped[0].rides.single().tripId)
        assertEquals(TransitProvider.OBEHY, mapped[0].provider)
        assertEquals("motis:b", mapped[1].rides.single().tripId)
        assertEquals(TransitProvider.TRANSITOUS, mapped[1].provider)
        assertTrue(mapped[0].rides.single().line == mapped[1].rides.single().line)
    }

    @Test
    fun obehyVehicleBboxUsesTheCanonicalAlignedTextThatTheServerAccepts() {
        // Live controls that returned 200: the same aligned cells written without padding.
        assertEquals("17.25,49.5,17.5,49.75", assertNotNull(Obehy.cellFor(49.5930, 17.2510, 0.25)).bbox)
        assertEquals("17,49.5,17.5,50", assertNotNull(Obehy.cellFor(49.5930, 17.2510, 0.5)).bbox)
        assertEquals("17,49,18,50", assertNotNull(Obehy.cellFor(49.5930, 17.2510, 1.0)).bbox)

        // The filed 422: the provider's grid grammar compares the text, so `17.250000` and
        // `17.50` are rejected even though they are the same aligned square.
        val rejection = Obehy.parseVehicles(
            422,
            """
            {"type":"about:blank","title":"Invalid parameter","status":422,
             "detail":"bbox must be a cell of the map's grid: a 1, 1/2 or 1/4 degree square on its own multiple inside Czechia, such as 14.25,50.5,14.5,50.75"}
            """.trimIndent().encodeToByteArray(),
        )
        assertFalse(rejection.valid)
        assertTrue(rejection.invalidCell)
        assertEquals("invalid cell", rejection.error)
        assertTrue(rejection.vehicles.isEmpty())
    }

    @Test
    fun rateLimitAndRetryAfterStayDistinctFromARejectedCell() {
        assertEquals(120_000L, Obehy.retryAfterMs("120"))
        assertEquals(1_000L, Obehy.retryAfterMs("1"))
        assertNull(Obehy.retryAfterMs("0"))
        assertNull(Obehy.retryAfterMs("-5"))
        assertNull(Obehy.retryAfterMs("Wed, 21 Oct 2015 07:28:00 GMT"))
        assertNull(Obehy.retryAfterMs(null))

        val limited = Obehy.parseVehicles(429, null, Obehy.retryAfterMs("120"))
        assertTrue(limited.rateLimited)
        assertFalse(limited.invalidCell)
        assertEquals(120_000L, limited.retryAfterMs)
        val unavailable = Obehy.parseVehicles(0, null)
        assertFalse(unavailable.valid)
        assertFalse(unavailable.rateLimited)
        assertFalse(unavailable.invalidCell)
    }

    @Test
    fun partialEmptyStaleAndInvalidAreDistinctLayerStates() {
        val now = 1_800_000_000_000L
        val rejected = VehicleCellBackoff(1, now + 300_000L, 422)
        val freshPartial = TransitVehicleRefresh.status(3, 0, 4, listOf(rejected))
        assertEquals(TransitVehicleFreshness.FRESH, freshPartial.freshness)
        assertTrue(freshPartial.partial)
        assertEquals(setOf(TransitVehicleFailure.INVALID_CELL), freshPartial.failures)
        assertEquals(3, freshPartial.validCells)

        val empty = TransitVehicleRefresh.status(0, 0, 1, emptyList())
        assertEquals(TransitVehicleFreshness.NONE, empty.freshness)
        assertFalse(empty.partial)
        assertTrue(empty.failures.isEmpty())

        val stalePartial = TransitVehicleRefresh.status(
            0, 2, 3, listOf(VehicleCellBackoff(1, now + 30_000L, 0)),
        )
        assertEquals(TransitVehicleFreshness.STALE, stalePartial.freshness)
        assertTrue(stalePartial.partial)
        assertEquals(setOf(TransitVehicleFailure.UNAVAILABLE), stalePartial.failures)

        val rateLimited = TransitVehicleRefresh.status(
            0, 0, 1, listOf(VehicleCellBackoff(1, now + 60_000L, 429)),
        )
        assertEquals(TransitVehicleFreshness.NONE, rateLimited.freshness)
        assertFalse(rateLimited.partial, "every cell failed, so this is rate limiting, not partial data")
        assertEquals(setOf(TransitVehicleFailure.RATE_LIMITED), rateLimited.failures)

        val invalid = TransitVehicleRefresh.status(0, 0, 1, listOf(rejected))
        assertEquals(setOf(TransitVehicleFailure.INVALID_CELL), invalid.failures)
        assertFalse(invalid.partial)
    }

    @Test
    fun theAutomaticPlannerKeepsTheTransitousFlixbusCoachExactAndNeverLive() {
        // Live Transitous plan (2026-12-09 14:35 Europe/Prague) Florenc -> Brno: FlixBus 857,
        // agency FlixBus-eu, no realtime, exact MOTIS trip id. Oběhy has no A→B planner and its
        // enrichment must leave an unresolved coach untouched.
        val plan = """
        {"itineraries":[{"startTime":"2026-12-09T13:34:00Z","endTime":"2026-12-09T16:21:00Z",
          "duration":10020,"transfers":0,"legs":[
          {"mode":"WALK","startTime":"2026-12-09T13:34:00Z","endTime":"2026-12-09T13:35:00Z",
           "duration":60,"distance":80,"from":{"name":"Start","lat":50.0893,"lon":14.4401},
           "to":{"name":"Prague (Central Bus Station Florenc)","stopId":"eu-flixbus_PRA","lat":50.08935,"lon":14.44005}},
          {"mode":"COACH","startTime":"2026-12-09T13:35:00Z","endTime":"2026-12-09T15:55:00Z",
           "duration":8400,"realTime":false,"headsign":"Brno (bus station Hotel Grand)",
           "tripId":"20261209_13:35_eu-flixbus_857-4-1335122026-PRA#BRN-00",
           "routeId":"eu-flixbus_857","directionId":"0","routeShortName":"FlixBus 857",
           "agencyName":"FlixBus-eu","routeColor":null,
           "from":{"name":"Prague (Central Bus Station Florenc)","stopId":"eu-flixbus_PRA",
             "lat":50.08935,"lon":14.44005,"departure":"2026-12-09T13:35:00Z"},
           "to":{"name":"Brno (bus station Hotel Grand)","stopId":"eu-flixbus_BRN",
             "lat":49.1899,"lon":16.6120,"arrival":"2026-12-09T15:55:00Z"}},
          {"mode":"WALK","startTime":"2026-12-09T15:55:00Z","endTime":"2026-12-09T16:21:00Z",
           "duration":1560,"distance":1300,"from":{"name":"Brno (bus station Hotel Grand)","lat":49.1899,"lon":16.6120},
           "to":{"name":"End","lat":49.1951,"lon":16.6068}}
        ]}]}
        """.trimIndent()
        val trip = Transitous.parse(plan.encodeToByteArray()).single()
        val ride = trip.rides.single()
        assertEquals(TransitProvider.TRANSITOUS, trip.provider)
        assertEquals(TransitProvider.TRANSITOUS, ride.provider)
        assertEquals("COACH", ride.mode)
        assertEquals("FlixBus 857", ride.line)
        assertEquals("FlixBus-eu", ride.agencyName)
        assertEquals(TransitFilterMode.COACH, TransitFilterMode.fromRaw(ride.mode, ride.routeType))
        assertFalse(ride.realtime)
        assertEquals("20261209_13:35_eu-flixbus_857-4-1335122026-PRA#BRN-00", ride.tripId)

        val unknown = Obehy.parseEnrichment(
            """
            {"legs":[{"motis_trip_id":"20261209_13:35_eu-flixbus_857-4-1335122026-PRA#BRN-00",
              "outcome":"unknown_dataset","detail":"Oběhy has no data of this dataset",
              "trip":null,"line":null,"realtime":null,"calls":[]}]}
            """.trimIndent().encodeToByteArray(),
        )
        val unchanged = Obehy.applyEnrichment(listOf(trip), unknown).single()
        assertEquals(TransitProvider.TRANSITOUS, unchanged.provider)
        assertEquals("20261209_13:35_eu-flixbus_857-4-1335122026-PRA#BRN-00", unchanged.rides.single().tripId)
        assertFalse(unchanged.rides.single().realtime, "an unresolved timetable coach is never made live")
    }

    @Test
    fun anEmptyPrimaryStillShowsTheOnlyCoachSourceAndASparseCompanionNeverLeaks() {
        val coach = Transitous.Departure(
            line = "FlixBus 060", mode = "COACH", color = null, textColor = null,
            headsign = "Vienna Erdberg (Busterminal VIB)", time = 1_500L,
            delayMinutes = null, routeType = 3, tripId = "flix-060",
            stopId = "flix-stop", scheduled = 1_500L, realtime = false,
            platform = "PRA", provider = TransitProvider.TRANSITOUS, serviceDate = "2026-12-09",
        )
        val merged = assertNotNull(TransitSourcePolicy.mergeBoards(
            board(TransitProvider.OBEHY), board(TransitProvider.TRANSITOUS, coach), verifiedStop = true,
        ))
        assertEquals(listOf("flix-060"), merged.departures.map { it.tripId })
        assertEquals(TransitProvider.TRANSITOUS, merged.provider)
        assertFalse(merged.departures.single().realtime)

        // No primary answer and no fallback answer is still a real failure, not an empty board.
        assertNull(TransitSourcePolicy.mergeBoards(null, null))
        // A valid empty primary with a valid empty fallback is a real empty state.
        val empty = assertNotNull(TransitSourcePolicy.mergeBoards(
            board(TransitProvider.OBEHY), board(TransitProvider.TRANSITOUS),
        ))
        assertTrue(empty.departures.isEmpty())
    }

    private fun trip(id: String, line: String, headsign: String): TransitTrip {
        val leg = TransitLeg(
            isWalk = false, mode = "bus", line = line, path = listOf(prague, olomouc),
            tripId = id, headsign = headsign, provider = TransitProvider.TRANSITOUS,
        )
        leg.shapeKind = "provider"
        return TransitTrip(1_000, 2_000, 1_000.0, 0, listOf(leg), id = id)
    }
}
