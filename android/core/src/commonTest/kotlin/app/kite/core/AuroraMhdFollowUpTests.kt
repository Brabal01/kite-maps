package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Targeted post-G MHD follow-up: stationary polling and reliably paired map-stop boards. */
class AuroraMhdFollowUpTests {
    private val base = LatLng(49.5930, 17.2510)

    private fun stop(
        provider: TransitProvider,
        id: String,
        parent: String,
        name: String = "Hlavní nádraží",
        code: String? = null,
        at: LatLng = base,
        modes: List<String> = emptyList(),
    ) = TransitStopPlace(provider, id, parent, name, at, modes = modes, code = code)

    private fun vehicle(id: String, at: Long) = TransitVehicle(
        provider = TransitProvider.OBEHY,
        id = id,
        line = "11",
        mode = "bus",
        color = null,
        textColor = null,
        headsign = "Lošov",
        location = base,
        bearing = null,
        tripId = "trip-$id",
        serviceDate = "2026-12-08",
        positionAt = at,
        lastSeen = at,
        state = "running",
        punctuality = "on_time",
        delayMinutes = 0,
    )

    private fun departure(
        line: String,
        tripId: String?,
        provider: TransitProvider,
        time: Long,
        headsign: String = "Centrum",
        serviceDate: String = "2026-12-08",
    ) = Transitous.Departure(
        line = line, mode = "bus", color = null, textColor = null, headsign = headsign,
        time = time, delayMinutes = null, tripId = tripId, provider = provider, serviceDate = serviceDate,
    )

    private fun board(provider: TransitProvider, vararg rows: Transitous.Departure) =
        Transitous.Board("Hlavní nádraží", rows.toList(), "station-1", provider)

    @Test
    fun twoStationaryRefreshCyclesFetchAgainAfterTtlAndPublishNewPositions() {
        val store = ObehyVehicleStore()
        val cell = assertNotNull(Obehy.cellFor(base.lat, base.lng, 0.25))
        var now = 1_800_000_000_000L
        val published = mutableListOf<Long>()

        repeat(2) { cycle ->
            now += ObehyVehicleStore.freshMs + 1_000L
            val due = TransitVehicleRefresh.dueCells(listOf(cell), store, now)
            assertEquals(listOf(cell), due, "stationary cycle ${cycle + 1} must be due after TTL")
            val answer = Obehy.VehiclesAnswer(listOf(vehicle("v1", now)), 200)
            val gate = TransitResponseGate()
            val token = gate.begin()
            assertTrue(TransitVehicleRefresh.accepts(answer, gate, token, active = true))
            assertTrue(TransitVehicleRefresh.publish(store, cell.key, answer))
            val snap = store.snapshot(now)
            assertEquals(now, snap.single().positionAt)
            assertTrue(snap.single().isLive)
            published += snap.single().positionAt!!
        }
        assertEquals(2, published.size)
        assertTrue(published[1] > published[0], "the second fetch must publish a newer position")
        assertTrue(published[1] - published[0] > ObehyVehicleStore.freshMs)
    }

    @Test
    fun turningTheLayerOffRejectsALateAnswerAndLeavesTheLayerEmpty() {
        val store = ObehyVehicleStore()
        val cell = assertNotNull(Obehy.cellFor(base.lat, base.lng, 0.25))
        val gate = TransitResponseGate()
        val token = gate.begin()
        gate.invalidate() // layer off / viewport reset
        val late = Obehy.VehiclesAnswer(listOf(vehicle("late", 1_800_000_000_000L)), 200)
        assertFalse(TransitVehicleRefresh.accepts(late, gate, token, active = true))
        assertFalse(TransitVehicleRefresh.accepts(late, gate, token, active = false))
        assertTrue(store.snapshot(1_800_000_000_000L).isEmpty(), "a late answer must not repopulate the layer")
        assertFalse(TransitVehicleRefresh.shouldPoll(
            layerOn = false, rideActive = false, mapVisible = true, zoom = 16.0, provider = TransitProvider.OBEHY,
        ))
    }

    @Test
    fun aSlowRequestBlocksOverlapThenReleasesPollingCleanly() {
        assertFalse(TransitVehicleRefresh.canStart(inFlight = true, retryAt = 0L, now = 100_000L))
        assertFalse(TransitVehicleRefresh.canStart(inFlight = false, retryAt = 200_000L, now = 199_999L))
        assertTrue(TransitVehicleRefresh.canStart(inFlight = false, retryAt = 200_000L, now = 200_000L))
        assertTrue(TransitVehicleRefresh.shouldPoll(
            layerOn = true, rideActive = false, mapVisible = true, zoom = 16.0, provider = TransitProvider.OBEHY,
        ))
        assertTrue(TransitVehicleRefresh.shouldPoll(
            layerOn = false, rideActive = true, mapVisible = true, zoom = 16.0, provider = TransitProvider.OBEHY,
        ))
        assertFalse(TransitVehicleRefresh.shouldPoll(
            layerOn = true, rideActive = false, mapVisible = false, zoom = 16.0, provider = TransitProvider.OBEHY,
        ))
    }

    @Test
    fun zoomingOutStopsTheTickAndZoomingBackInStartsAFreshOne() {
        var tickRunning = false

        // Zoomed in: the first map load starts a tick.
        assertTrue(TransitVehicleRefresh.shouldStartTick(
            jobRunning = tickRunning, layerOn = true, rideActive = false,
            mapVisible = true, zoom = 16.0, provider = TransitProvider.OBEHY,
        ))
        tickRunning = true
        assertTrue(TransitVehicleRefresh.tickContinues(
            layerOn = true, rideActive = false, mapVisible = true, zoom = 16.0, provider = TransitProvider.OBEHY,
        ))
        // A running tick is never duplicated.
        assertFalse(TransitVehicleRefresh.shouldStartTick(
            jobRunning = tickRunning, layerOn = true, rideActive = false,
            mapVisible = true, zoom = 16.0, provider = TransitProvider.OBEHY,
        ))

        // Zoom out: the tick loop stops, and its `finally` clears the job reference.
        assertFalse(TransitVehicleRefresh.tickContinues(
            layerOn = true, rideActive = false, mapVisible = true, zoom = 9.9, provider = TransitProvider.OBEHY,
        ))
        tickRunning = false

        // Zoom back in: polling restarts cleanly and the new tick keeps running.
        assertTrue(TransitVehicleRefresh.shouldStartTick(
            jobRunning = tickRunning, layerOn = true, rideActive = false,
            mapVisible = true, zoom = 16.0, provider = TransitProvider.OBEHY,
        ))
        assertTrue(TransitVehicleRefresh.tickContinues(
            layerOn = true, rideActive = false, mapVisible = true, zoom = 16.0, provider = TransitProvider.OBEHY,
        ))

        // A renderer switch drops the map for a moment; the next map starts a new tick too.
        assertFalse(TransitVehicleRefresh.tickContinues(
            layerOn = true, rideActive = false, mapVisible = false, zoom = 16.0, provider = TransitProvider.OBEHY,
        ))
        tickRunning = false
        assertTrue(TransitVehicleRefresh.shouldStartTick(
            jobRunning = tickRunning, layerOn = true, rideActive = false,
            mapVisible = true, zoom = 16.0, provider = TransitProvider.OBEHY,
        ))
    }

    @Test
    fun anObehyStopPairsByExplicitIdentityOrATightUniqueNormalizedName() {
        val primary = stop(TransitProvider.OBEHY, "obehy:1", "station-1", code = "34412")
        val paired = stop(TransitProvider.TRANSITOUS, "cz:1", "cz-station-1", code = "34412",
            at = Geo.destination(base, 0.0, 12.0))
        assertEquals(paired, TransitStopPairing.pair(primary, listOf(paired)))

        // Same code but too far is not the same boarding point.
        val far = stop(TransitProvider.TRANSITOUS, "cz:2", "cz-station-2", code = "34412",
            at = Geo.destination(base, 0.0, 40.0))
        assertNull(TransitStopPairing.pair(primary, listOf(far)))

        // No shared code/id/parent, but the same normalized name, a tight distance, compatible
        // modes and a unique candidate are a reliable Czech cross-provider pair.
        val nameOnly = stop(TransitProvider.TRANSITOUS, "cz:3", "cz-station-3", modes = listOf("bus"))
        val nameOnlyPrimary = stop(TransitProvider.OBEHY, "obehy:3", "station-3", modes = listOf("BUS"))
        assertEquals(nameOnly, TransitStopPairing.pair(nameOnlyPrimary, listOf(nameOnly)))

        // Disjoint known modes are a different boarding point even at the same name/distance.
        val railOnly = stop(TransitProvider.TRANSITOUS, "cz:3b", "cz-station-3b", modes = listOf("rail"))
        assertNull(TransitStopPairing.pair(nameOnlyPrimary, listOf(railOnly)))

        // Two equally good candidates are rejected instead of guessing.
        val second = paired.copy(id = "cz:4")
        assertNull(TransitStopPairing.pair(primary, listOf(paired, second)))
        val secondNameOnly = nameOnly.copy(id = "cz:4b")
        assertNull(TransitStopPairing.pair(nameOnlyPrimary, listOf(nameOnly, secondNameOnly)))

        // A documented shared parent is an equally explicit identity even without a code.
        val parentPrimary = stop(TransitProvider.OBEHY, "obehy:5", "shared-parent")
        val parentPeer = stop(TransitProvider.TRANSITOUS, "cz:5", "shared-parent",
            at = Geo.destination(base, 0.0, 8.0))
        assertEquals(parentPeer, TransitStopPairing.pair(parentPrimary, listOf(parentPeer)))
    }

    @Test
    fun realOlomoucStopsPairAcrossTheJdfAndMotisIdNamespaces() {
        // Live Olomouc hl. nádraží pattern: Oběhy has no code/group and a jdf id namespace,
        // Transitous has cz-DPMO_.../cz-IDZK_... ids and a municipality-prefixed name.
        val obehy = Obehy.parseStops(
            """
            {"stops":[{"location_id":"jdf:stop:29875","name":"Olomouc,hl.nádr.",
              "latitude":49.5930,"longitude":17.2510,"group":[],"code":null,
              "modes":["bus","tram"]}]}
            """.trimIndent().encodeToByteArray(),
        ).single()
        val dpm = Transitous.parseStops(
            """
            [{"stopId":"cz-DPMO_100","parentId":"cz-DPMO_100","name":"Hlavní nádraží",
              "lat":49.5931,"lon":17.2510,"modes":["BUS"],"vertexType":"STOP"}]
            """.trimIndent().encodeToByteArray(),
        ).single()
        val idzk = Transitous.parseStops(
            """
            [{"stopId":"cz-IDZK_200","parentId":"cz-IDZK_200","name":"Olomouc hlavní nádraží",
              "lat":49.5931,"lon":17.2511,"modes":["bus"],"vertexType":"STOP"}]
            """.trimIndent().encodeToByteArray(),
        ).single()

        assertNull(obehy.code)
        assertTrue(obehy.id.startsWith("jdf:stop:"))
        assertTrue(dpm.id.startsWith("cz-DPMO_"))
        assertTrue(idzk.id.startsWith("cz-IDZK_"))
        assertEquals(dpm, TransitStopPairing.pair(obehy, listOf(dpm)))
        assertEquals(idzk, TransitStopPairing.pair(obehy, listOf(idzk)))

        // Both real Transitous stop entries at the same station are not a unique pairing.
        assertNull(TransitStopPairing.pair(obehy, listOf(dpm, idzk)))

        // The standard Czech abbreviation and comma municipality prefix normalize to the core;
        // the no-comma municipality variant is stripped during matching (asserted above).
        assertEquals("hlavni nadrazi", TransitStopPairing.normalizeStopName("Olomouc,hl.nádr."))
        assertEquals("hlavni nadrazi", TransitStopPairing.normalizeStopName("Hlavní nádraží"))
        assertEquals("olomouc hlavni nadrazi", TransitStopPairing.normalizeStopName("Olomouc hlavní nádraží"))
    }

    @Test
    fun aReliablyPairedTripAppearsOnceAndAnUnpairedFlixbusSurvives() {
        // This is the map-tap seam: the Oběhy stop is paired to the transitous stop first, then
        // the two boards are merged by exact provider/service/trip identity.
        val obehyStop = stop(TransitProvider.OBEHY, "obehy:station-1", "station-1", code = "station-code")
        val transitousStop = stop(TransitProvider.TRANSITOUS, "cz:station-1", "cz-station-1",
            code = "station-code", at = Geo.destination(base, 0.0, 10.0))
        assertNotNull(TransitStopPairing.pair(obehyStop, listOf(transitousStop)))

        val primary = board(
            TransitProvider.OBEHY,
            departure("11", "paired-trip", TransitProvider.OBEHY, 1_000),
            departure("11", "other-local", TransitProvider.OBEHY, 2_000),
        )
        val supplement = board(
            TransitProvider.TRANSITOUS,
            departure("11", "paired-trip", TransitProvider.TRANSITOUS, 1_000),
            departure("FLIX", "flix-1", TransitProvider.TRANSITOUS, 1_500, "Vídeň"),
        )
        val merged = assertNotNull(TransitSourcePolicy.mergeBoards(primary, supplement))
        assertEquals(1, merged.departures.count { it.tripId == "paired-trip" })
        assertTrue(merged.departures.any { it.tripId == "flix-1" })
        assertEquals(setOf("paired-trip", "other-local", "flix-1"), merged.departures.map { it.tripId }.toSet())
    }

    @Test
    fun enrichmentDedupesAMotisTripToItsExactJdfTripWhileUnresolvedFlixbusStays() {
        // Live Oběhy departures use jdf:trip:... while Transitous board rows carry MOTIS ids.
        val primary = board(
            TransitProvider.OBEHY,
            departure("11", "jdf:trip:987", TransitProvider.OBEHY, 1_000),
        )
        val motisRow = departure("11", "motis:trip:abc", TransitProvider.TRANSITOUS, 1_000)
        val flixRow = departure("FLIX", "flix:motis:xyz", TransitProvider.TRANSITOUS, 1_500, "Vídeň")

        // Shape of a documented POST /journeys/enrich response: one provably resolved MOTIS leg
        // maps to its exact jdf trip, while the FlixBus leg stays unresolved.
        val payload = """
            {"legs":[
              {"motis_trip_id":"motis:trip:abc","outcome":"resolved",
               "trip":{"trip_id":"jdf:trip:987","service_date":"2026-12-08"},
               "line":{"short_name":"11","route_id":"jdf:route:1"},
               "headsign":"Centrum","agency":"DPMO",
               "realtime":{"lifecycle":"running"},"leg_calls":false},
              {"motis_trip_id":"flix:motis:xyz","outcome":"unmatched"}
            ]}
        """.trimIndent().encodeToByteArray()
        val enriched = Obehy.applyDepartureEnrichment(
            listOf(motisRow, flixRow),
            Obehy.parseEnrichment(payload),
        )
        assertEquals("jdf:trip:987", enriched[0].tripId)
        assertEquals(TransitProvider.OBEHY, enriched[0].provider)
        assertEquals("flix:motis:xyz", enriched[1].tripId)
        assertEquals(TransitProvider.TRANSITOUS, enriched[1].provider)

        val supplement = board(TransitProvider.TRANSITOUS, *enriched.toTypedArray())
        val merged = assertNotNull(TransitSourcePolicy.mergeBoards(primary, supplement))
        assertEquals(1, merged.departures.count { it.tripId == "jdf:trip:987" })
        assertEquals(1, merged.departures.count { it.tripId == "flix:motis:xyz" })
        assertEquals(2, merged.departures.size)
        assertEquals(TransitProvider.OBEHY, merged.departures.first { it.tripId == "jdf:trip:987" }.provider)
        assertEquals(TransitProvider.TRANSITOUS, merged.departures.first { it.tripId == "flix:motis:xyz" }.provider)
    }

    @Test
    fun confirmedTripIdentityPrefersRealtimeKeepsPlatformsAndNeverInventsATime() {
        fun row(
            trip: String,
            time: Long,
            serviceDate: String = "2026-12-08",
            realtime: Boolean = false,
            platform: String? = null,
            provider: TransitProvider = TransitProvider.OBEHY,
        ) = Transitous.Departure(
            line = "13", mode = "bus", color = 0x1F6FEB, textColor = 0xFFFFFF,
            headsign = "Holice", time = time, delayMinutes = null, tripId = trip,
            stopId = "stop-1", scheduled = time, realtime = realtime,
            platform = platform, provider = provider, serviceDate = serviceDate,
        )
        val primary = board(
            TransitProvider.OBEHY,
            row("trip-13", 1_000L, realtime = false, platform = "1"),
        )
        val supplement = board(
            TransitProvider.OBEHY,
            row("trip-13", 1_060L, realtime = true, platform = "1"),
            row("trip-13", 1_120L, realtime = true, platform = "2"),
            row("trip-13", 1_180L, realtime = true, platform = null),
            row("trip-13", 2_000L, serviceDate = "2026-12-09", realtime = false, platform = "1"),
        )
        val merged = assertNotNull(TransitSourcePolicy.mergeBoards(primary, supplement))
        // The scheduled primary row is replaced by the realtime row at the same platform.
        assertEquals(1_060L, merged.departures.first { it.platform == "1" && it.serviceDate == "2026-12-08" }.time)
        assertTrue(merged.departures.first { it.platform == "1" && it.serviceDate == "2026-12-08" }.realtime)
        // Platform 2 is a separate concrete call, not a duplicate.
        assertEquals(1, merged.departures.count { it.platform == "2" })
        // A null platform is not evidence of another call; it dedupes with the compatible row.
        assertEquals(1, merged.departures.count { it.serviceDate == "2026-12-08" && it.platform == "1" })
        assertEquals(0, merged.departures.count { it.platform == null })
        // A different service day is a different service identity, and remains scheduled.
        val otherDay = merged.departures.single { it.serviceDate == "2026-12-09" }
        assertFalse(otherDay.realtime)
        assertEquals(3, merged.departures.size)
        assertTrue(merged.departures.none { it.time == 1_180L }, "the null-platform duplicate must not survive")
        assertEquals(TransitProvider.OBEHY, merged.provider)
    }

    @Test
    fun tripsSharingOnlyALineNumberAreNeverMerged() {
        val primary = board(TransitProvider.OBEHY, departure("11", "obehy-11", TransitProvider.OBEHY, 1_000))
        val supplement = board(
            TransitProvider.TRANSITOUS,
            departure("11", "transitous-11", TransitProvider.TRANSITOUS, 1_000),
            departure("11", "transitous-12", TransitProvider.TRANSITOUS, 1_100),
        )
        val merged = assertNotNull(TransitSourcePolicy.mergeBoards(primary, supplement))
        assertEquals(
            setOf("obehy-11", "transitous-11", "transitous-12"),
            merged.departures.map { it.tripId }.toSet(),
        )
    }

    @Test
    fun theAppBboxIsCanonicalAtEveryGridSizeAndCellEdge() {
        // The exact app-emitted request from Olomouc-Holice at city zoom. The old client sent the
        // six-decimal text below; Oběhy rejects it with 422 "bbox must be a cell of the map's grid".
        val quarter = assertNotNull(Obehy.cellFor(49.5930, 17.2510, 0.25))
        val oldAppText = "${fmt("%.6f", quarter.west)},${fmt("%.6f", quarter.south)}," +
            "${fmt("%.6f", quarter.east)},${fmt("%.6f", quarter.north)}"
        assertEquals("17.250000,49.500000,17.500000,49.750000", oldAppText)
        assertEquals("17.25,49.5,17.5,49.75", quarter.bbox)
        assertNotEquals(oldAppText, quarter.bbox)
        assertFalse(quarter.bbox.contains("000000"))

        // The three documented control cells that answered 200 when sent canonically.
        assertEquals("17.25,49.5,17.5,49.75", assertNotNull(Obehy.cellFor(49.5930, 17.2510, 0.25)).bbox)
        assertEquals("17,49.5,17.5,50", assertNotNull(Obehy.cellFor(49.5930, 17.2510, 0.5)).bbox)
        assertEquals("17,49,18,50", assertNotNull(Obehy.cellFor(49.5930, 17.2510, 1.0)).bbox)
        // A zero meridian edge is written as `0`, never `-0` or a padded zero.
        assertEquals("-0.25,51.5,0,51.75", assertNotNull(Obehy.cellFor(51.5, -0.13, 0.25)).bbox)

        // A viewport touching the 17.5° edge spans both aligned cells; every bbox is minimal.
        // North stays just below its grid line so this asserts the horizontal edge only.
        val edge = Obehy.cellsForViewport(49.5, 17.25, 49.749, 17.5, 0.25)
        assertEquals(listOf("17.25,49.5,17.5,49.75", "17.5,49.5,17.75,49.75"), edge.map { it.bbox })
        val half = Obehy.cellsForViewport(49.5, 17.0, 49.999, 17.5, 0.5)
        assertEquals(listOf("17,49.5,17.5,50", "17.5,49.5,18,50"), half.map { it.bbox })
        val whole = Obehy.cellsForViewport(49.0, 17.0, 49.999, 18.0, 1.0)
        assertEquals(listOf("17,49,18,50", "18,49,19,50"), whole.map { it.bbox })
        // Exactly on a corner includes both touching rows as well (four cells, no rounding).
        val corner = Obehy.cellsForViewport(49.5, 17.25, 49.75, 17.5, 0.25)
        assertEquals(
            listOf(
                "17.25,49.5,17.5,49.75", "17.5,49.5,17.75,49.75",
                "17.25,49.75,17.5,50", "17.5,49.75,17.75,50",
            ),
            corner.map { it.bbox },
        )

        // Non-grid sizes, non-finite viewports and viewports outside the coordinate range are refused.
        assertTrue(Obehy.cellsForViewport(49.5, 17.25, 49.75, 17.5, 0.3).isEmpty())
        assertTrue(Obehy.cellsForViewport(Double.NaN, 17.25, 49.75, 17.5, 0.25).isEmpty())
        assertTrue(Obehy.cellsForViewport(49.5, 17.25, 49.75, 181.0, 0.25).isEmpty())
        assertNull(Obehy.cellFor(49.5, 17.25, 0.3))
    }

    @Test
    fun aRejectedCellDoesNotDiscardTheWorkingCellsAndStaysBounded() {
        val store = ObehyVehicleStore()
        val now = 1_800_000_000_000L
        val working = assertNotNull(Obehy.cellFor(base.lat, base.lng, 0.25))
        val empty = Obehy.VehicleCell(0.25, 17.5, 49.5, 17.75, 49.75)
        val rejected = Obehy.VehicleCell(0.25, 17.0, 49.5, 17.25, 49.75)
        val answers = listOf(
            VehicleCellFetch(working, Obehy.VehiclesAnswer(listOf(vehicle("pid:1", now)), 200)),
            // The rejected cell sits in the middle: the cell fetched after it must still publish.
            VehicleCellFetch(rejected, Obehy.VehiclesAnswer(emptyList(), 422, "invalid cell")),
            VehicleCellFetch(empty, Obehy.VehiclesAnswer(emptyList(), 200)),
        )

        val outcome = TransitVehicleRefresh.applyCellAnswers(answers, store, emptyMap(), now)
        assertEquals(listOf(working, empty), outcome.published, "a 422 must not stop later or earlier cells")
        assertEquals(now, store.snapshot(now).single().positionAt)
        assertEquals(1, outcome.backoff.size)
        val failed = assertNotNull(outcome.backoff[rejected.key])
        assertEquals(1, failed.attempts)
        assertEquals(422, failed.code)
        assertEquals(now + TransitVehicleRefresh.invalidCellRetryMs, failed.retryAt)
        assertNull(outcome.rateLimitedUntil)

        val status = TransitVehicleRefresh.status(
            fresh = 1, stale = 0, expectedCells = 3, backoff = outcome.backoff.values,
        )
        assertEquals(TransitVehicleFreshness.FRESH, status.freshness)
        assertTrue(status.partial)
        assertEquals(setOf(TransitVehicleFailure.INVALID_CELL), status.failures)
        assertEquals(2, status.validCells)
        assertEquals(1, status.failedCells)

        // The rejected cell is not retried inside its window; the working cells are.
        assertEquals(listOf(working, empty), TransitVehicleRefresh.retryable(
            listOf(working, empty, rejected), outcome.backoff, now + 1,
        ))
        assertTrue(TransitVehicleRefresh.retryable(
            listOf(rejected), outcome.backoff, now + TransitVehicleRefresh.invalidCellRetryMs - 1,
        ).isEmpty())
        assertEquals(
            listOf(rejected),
            TransitVehicleRefresh.retryable(
                listOf(rejected), outcome.backoff, now + TransitVehicleRefresh.invalidCellRetryMs,
            ),
        )
    }

    @Test
    fun aPartialEmptyBatchIsNotReportedAsATotalFailure() {
        val now = 1_800_000_000_000L
        // One aligned cell answered a valid empty 200; the other was rejected.
        val rejected = VehicleCellBackoff(1, now + TransitVehicleRefresh.invalidCellRetryMs, 422)
        val partial = TransitVehicleRefresh.status(0, 0, 2, listOf(rejected))
        assertEquals(TransitVehicleFreshness.NONE, partial.freshness)
        assertTrue(partial.partial, "an empty 200 plus one failed cell is partial, not a total outage")
        assertEquals(setOf(TransitVehicleFailure.INVALID_CELL), partial.failures)
        assertEquals(1, partial.validCells)

        // Every cell failed: no valid-empty cell exists, so this is a full failure.
        val allFailed = TransitVehicleRefresh.status(0, 0, 1, listOf(rejected))
        assertFalse(allFailed.partial)
        assertEquals(0, allFailed.validCells)
        assertFalse(TransitVehicleRefresh.status(0, 0, 1, emptyList()).partial)
    }

    @Test
    fun panningAwayFromARejectedCellIsNotGloballyPaused() {
        val now = 1_800_000_000_000L
        val rejected = Obehy.VehicleCell(0.25, 17.25, 49.5, 17.5, 49.75)
        val nextView = Obehy.VehicleCell(0.25, 17.5, 49.5, 17.75, 49.75)
        val outcome = TransitVehicleRefresh.applyCellAnswers(
            listOf(VehicleCellFetch(rejected, Obehy.VehiclesAnswer(emptyList(), 422, "invalid cell"))),
            ObehyVehicleStore(), emptyMap(), now,
        )

        // A 422 sets no global deadline; its own bounded backoff is all that applies.
        assertNull(outcome.rateLimitedUntil)
        assertEquals(setOf(rejected.key), outcome.backoff.keys)
        assertTrue(TransitVehicleRefresh.canStart(inFlight = false, retryAt = 0L, now = now))
        assertEquals(listOf(nextView), TransitVehicleRefresh.retryable(listOf(nextView), outcome.backoff, now))

        // A 429 is the only failure that pauses the whole layer.
        val limited = TransitVehicleRefresh.applyCellAnswers(
            listOf(VehicleCellFetch(rejected, Obehy.VehiclesAnswer(emptyList(), 429, "rate limited", retryAfterMs = 60_000L))),
            ObehyVehicleStore(), emptyMap(), now,
        )
        val deadline = assertNotNull(limited.rateLimitedUntil)
        assertFalse(TransitVehicleRefresh.canStart(inFlight = false, retryAt = deadline, now = now + 1))
    }

    @Test
    fun a429HonoursRetryAfterAndDoesNotHammerTheProvider() {
        val store = ObehyVehicleStore()
        val cell = assertNotNull(Obehy.cellFor(base.lat, base.lng, 0.25))
        val now = 1_800_000_000_000L
        val limited = Obehy.VehiclesAnswer(emptyList(), 429, "rate limited", retryAfterMs = 90_000L)

        val first = TransitVehicleRefresh.applyCellAnswers(
            listOf(VehicleCellFetch(cell, limited)), store, emptyMap(), now,
        )
        assertEquals(now + 90_000L, first.rateLimitedUntil)
        assertEquals(90_000L, assertNotNull(first.backoff[cell.key]).retryAt - now)
        assertTrue(first.published.isEmpty())
        assertTrue(TransitVehicleRefresh.retryable(listOf(cell), first.backoff, now + 89_999L).isEmpty())
        assertEquals(listOf(cell), TransitVehicleRefresh.retryable(listOf(cell), first.backoff, now + 90_000L))

        // A second 429 honours the provider again instead of growing unbounded or retrying at once.
        val second = TransitVehicleRefresh.applyCellAnswers(
            listOf(VehicleCellFetch(cell, limited)), store, first.backoff, now + 90_000L,
        )
        val paused = assertNotNull(second.backoff[cell.key])
        assertEquals(2, paused.attempts)
        assertEquals(now + 180_000L, paused.retryAt)

        // Without Retry-After the documented one-minute floor applies, capped for safety.
        val noHeader = TransitVehicleRefresh.failureBackoff(limited.copy(retryAfterMs = null), 1, now)
        assertEquals(now + TransitVehicleRefresh.rateLimitRetryMs, noHeader.retryAt)
        val huge = TransitVehicleRefresh.failureBackoff(limited.copy(retryAfterMs = 86_400_000L), 1, now)
        assertEquals(now + TransitVehicleRefresh.maxRetryMs, huge.retryAt)
    }

    @Test
    fun emptyStaleAndUnavailableStatesAreNotInterchangeable() {
        val now = 1_800_000_000_000L
        val empty = Obehy.parseVehicles(200, """{"vehicles":[]}""".encodeToByteArray())
        assertTrue(empty.valid)
        assertTrue(empty.empty)
        val emptyStatus = TransitVehicleRefresh.status(0, 0, 1, emptyList())
        assertEquals(TransitVehicleFreshness.NONE, emptyStatus.freshness)
        assertFalse(emptyStatus.partial)
        assertTrue(emptyStatus.failures.isEmpty())

        val store = ObehyVehicleStore()
        val cell = assertNotNull(Obehy.cellFor(base.lat, base.lng, 0.25))
        store.put(cell.key, listOf(vehicle("stale", now - 120_000L)), now)
        val stale = store.snapshot(now).single()
        assertTrue(stale.stale)
        assertFalse(stale.isLive)
        assertTrue(TransitVehicleSelection.visible(listOf(stale), freshOnly = true).isEmpty())
        val staleStatus = TransitVehicleRefresh.status(0, 1, 1, emptyList())
        assertEquals(TransitVehicleFreshness.STALE, staleStatus.freshness)

        val unavailable = TransitVehicleRefresh.status(
            0, 0, 1, listOf(TransitVehicleRefresh.failureBackoff(Obehy.VehiclesAnswer(emptyList(), 0, "network"), 1, now)),
        )
        assertEquals(setOf(TransitVehicleFailure.UNAVAILABLE), unavailable.failures)
        assertFalse(unavailable.partial, "all cells failed: unavailable, not partially empty")
        assertEquals(0, unavailable.validCells)
    }

    @Test
    fun aLateAnswerFromAnOlderBatchCannotReplaceTheNewerOne() {
        val store = ObehyVehicleStore()
        val cell = assertNotNull(Obehy.cellFor(base.lat, base.lng, 0.25))
        val now = 1_800_000_000_000L
        val gate = TransitResponseGate()
        val older = gate.begin()
        // Pan/zoom or a newer batch owns the viewport now.
        gate.invalidate()
        val newer = gate.begin()
        val answer = Obehy.VehiclesAnswer(listOf(vehicle("fresh", now)), 200)
        assertFalse(TransitVehicleRefresh.accepts(answer, gate, older, active = true))
        assertTrue(TransitVehicleRefresh.accepts(answer, gate, newer, active = true))

        val freshOutcome = TransitVehicleRefresh.applyCellAnswers(
            listOf(VehicleCellFetch(cell, answer)), store, emptyMap(), now,
        )
        assertEquals(1, freshOutcome.published.size)
        // The old batch is rejected before publication, so it cannot inject a row.
        assertFalse(TransitVehicleRefresh.accepts(answer, gate, older, active = true))
        assertEquals(listOf("fresh"), store.snapshot(now).map { it.id })
    }

    @Test
    fun twoStationaryCyclesRefreshTheWorkingCellWhileTheRejectedOneBacksOff() {
        val store = ObehyVehicleStore()
        var backoff: Map<String, VehicleCellBackoff> = emptyMap()
        val working = assertNotNull(Obehy.cellFor(base.lat, base.lng, 0.25))
        val rejected = Obehy.VehicleCell(0.25, 17.0, 49.5, 17.25, 49.75)
        val cells = listOf(working, rejected)
        var now = 1_800_000_000_000L
        val seen = mutableListOf<Long>()

        repeat(2) { cycle ->
            now += ObehyVehicleStore.freshMs + 1_000L
            val due = TransitVehicleRefresh.dueCells(cells, store, now)
            val pending = TransitVehicleRefresh.retryable(due, backoff, now)
            if (cycle == 0) assertEquals(cells, pending)
            else assertEquals(listOf(working), pending, "the rejected cell must still be backing off")

            val results = buildList {
                add(VehicleCellFetch(working, Obehy.VehiclesAnswer(listOf(vehicle("pid:1", now)), 200)))
                // Production does not fetch the rejected cell again while it is backing off.
                if (cycle == 0) add(VehicleCellFetch(rejected, Obehy.VehiclesAnswer(emptyList(), 422, "invalid cell")))
            }
            val outcome = TransitVehicleRefresh.applyCellAnswers(results, store, backoff, now)
            backoff = outcome.backoff
            val snap = store.snapshot(now).single()
            assertEquals(now, snap.positionAt)
            assertTrue(snap.isLive)
            seen += snap.positionAt!!
        }
        assertEquals(2, seen.size)
        assertTrue(seen[1] > seen[0], "the second stationary fetch must publish a newer position")
        assertEquals(1, backoff.size, "each cycle is one bounded attempt, not an inner retry loop")
        assertTrue(TransitVehicleRefresh.retryable(listOf(rejected), backoff, now).isEmpty())
    }

    @Test
    fun anUnpairableOrFailedSourceLeavesThePrimaryBoardIntact() {
        val primary = board(TransitProvider.OBEHY, departure("11", "obehy-11", TransitProvider.OBEHY, 1_000))
        val unpaired = TransitStopPairing.pair(
            stop(TransitProvider.OBEHY, "obehy:1", "station-1"),
            listOf(stop(TransitProvider.TRANSITOUS, "cz:1", "cz-station-1", name = "Jiná zastávka")),
        )
        assertNull(unpaired)
        assertEquals(primary, TransitSourcePolicy.mergeBoards(primary, null))
        assertEquals(primary, TransitSourcePolicy.mergeBoards(primary, board(TransitProvider.TRANSITOUS)))
    }
}
