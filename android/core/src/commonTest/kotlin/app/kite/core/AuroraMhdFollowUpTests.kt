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
    ) = TransitStopPlace(provider, id, parent, name, at, code = code)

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
    fun anObehyStopPairsWithATransitousStopOnlyByExactIdentityAndTightDistance() {
        val primary = stop(TransitProvider.OBEHY, "obehy:1", "station-1", code = "34412")
        val paired = stop(TransitProvider.TRANSITOUS, "cz:1", "cz-station-1", code = "34412",
            at = Geo.destination(base, 0.0, 12.0))
        assertEquals(paired, TransitStopPairing.pair(primary, listOf(paired)))

        // Same code but too far is not the same boarding point.
        val far = stop(TransitProvider.TRANSITOUS, "cz:2", "cz-station-2", code = "34412",
            at = Geo.destination(base, 0.0, 40.0))
        assertNull(TransitStopPairing.pair(primary, listOf(far)))

        // Same name/distance without identity is ambiguous, not a pair.
        val unnamedIdentity = stop(TransitProvider.TRANSITOUS, "cz:3", "cz-station-3")
        assertNull(TransitStopPairing.pair(primary, listOf(unnamedIdentity)))

        // Two equally good candidates are rejected instead of guessing.
        val second = paired.copy(id = "cz:4")
        assertNull(TransitStopPairing.pair(primary, listOf(paired, second)))

        // A documented shared parent is an equally explicit identity even without a code.
        val parentPrimary = stop(TransitProvider.OBEHY, "obehy:5", "shared-parent")
        val parentPeer = stop(TransitProvider.TRANSITOUS, "cz:5", "shared-parent",
            at = Geo.destination(base, 0.0, 8.0))
        assertEquals(parentPeer, TransitStopPairing.pair(parentPrimary, listOf(parentPeer)))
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
