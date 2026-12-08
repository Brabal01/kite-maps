package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
