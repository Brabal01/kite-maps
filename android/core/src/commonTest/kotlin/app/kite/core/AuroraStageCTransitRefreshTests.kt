package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Stage C: Oběhy vehicles disappearing on a stationary viewport.
 *
 * Captured live payloads (Olomouc cell 17.25,49.5,17.5,49.75, 2026-12-11) show
 * upstream fixes advancing only every ~15–60 s and some vehicles' timestamps
 * freezing while the API keeps listing them. The old snapshot aged pins by the
 * fix timestamp alone (45 s), so a live vehicle vanished between the ~30 s
 * revalidations. Freshness is now two clocks: last successful fetch containing
 * the vehicle (presence) and the upstream fix age — live needs both fresh, an
 * ancient fix is never relabelled live, and failed refreshes preserve
 * still-fresh observations until genuine expiry.
 */
class AuroraStageCTransitRefreshTests {
    private val base = LatLng(49.5930, 17.2510)
    private val t0 = 1_800_000_000_000L

    private fun v(id: String, fixAt: Long?) = TransitVehicle(
        provider = TransitProvider.OBEHY,
        id = id, line = "11", mode = "bus", color = null, textColor = null,
        headsign = "Centrum", location = base, bearing = null,
        tripId = "trip-$id", serviceDate = "2026-12-11",
        positionAt = fixAt, lastSeen = fixAt,
        state = "running", punctuality = "on_time", delayMinutes = 0,
    )

    private fun cellKey(): String = assertNotNull(Obehy.cellFor(base.lat, base.lng, 0.25)).key

    @Test
    fun stationaryCellWithSlowFixCadenceKeepsLivePinsAcrossCycles() {
        val store = ObehyVehicleStore()
        val key = cellKey()
        // Fetch at t0: fix is 5 s old. Upstream then reports the same fix for the
        // next cycle (60 s cadence), then a fresh fix at t0+60 s.
        store.put(key, listOf(v("bus-1", t0 - 5_000)), t0)
        assertTrue(store.snapshot(t0).single().isLive)

        // t0+30 s revalidation returns the same fix (provider cadence): fix age
        // 35 s, presence age 0 — live under both old and new rules.
        store.put(key, listOf(v("bus-1", t0 - 5_000)), t0 + 30_000)
        assertTrue(store.snapshot(t0 + 30_000).single().isLive)

        // t0+55 s, no fetch yet: old code already dropped this pin (fix age 60 s
        // past the 45 s band); presence is 25 s old, fix 60 s — still live.
        val mid = store.snapshot(t0 + 55_000).single()
        assertTrue(mid.isLive, "a 60 s fix cadence must not blink the pin out between revalidations")
        assertFalse(mid.stale)

        // t0+60 s fetch brings the next fix; pin never went stale in between.
        store.put(key, listOf(v("bus-1", t0 + 60_000)), t0 + 60_000)
        assertTrue(store.snapshot(t0 + 89_000).single().isLive)
    }

    @Test
    fun transientFailuresPreserveFreshObservationsUntilGenuineExpiry() {
        val store = ObehyVehicleStore()
        val key = cellKey()
        store.put(key, listOf(v("tram-2", t0)), t0)
        // Failed refreshes never call put(): the cell clock stands still.
        assertTrue(store.snapshot(t0 + 80_000).single().isLive,
            "80 s after the last good fetch with a fresh fix: still live")
        val stale = store.snapshot(t0 + 100_000).single()
        assertFalse(stale.isLive, "presence older than 90 s must not stay a live pin")
        assertTrue(stale.stale, "but the observation remains for status until expiry")
        assertTrue(TransitVehicleSelection.visible(listOf(stale), freshOnly = true).isEmpty(),
            "a stale row never becomes a pin")
        assertTrue(store.snapshot(t0 + ObehyVehicleStore.staleMs + 1).isEmpty(),
            "past genuine expiry the vehicle is gone entirely")
    }

    @Test
    fun ancientFixJustFetchedIsStaleNeverLive() {
        val store = ObehyVehicleStore()
        val key = cellKey()
        // Provider lists a vehicle whose newest observation is 4 minutes old
        // (captured layover/ghost rows behave exactly like this).
        store.put(key, listOf(v("ghost", t0 - 240_000)), t0)
        val snap = store.snapshot(t0).single()
        assertFalse(snap.isLive, "an ancient fix must never be relabelled live by a fresh fetch")
        assertTrue(snap.stale)
        // Past the stale band the ghost expires even though just fetched.
        store.put(key, listOf(v("ghost", t0 - 400_000)), t0 + 30_000)
        assertTrue(store.snapshot(t0 + 30_000).isEmpty())
    }

    @Test
    fun confirmedEmptyRemovesAndMissingTimestampsUsePresenceOnly() {
        val store = ObehyVehicleStore()
        val key = cellKey()
        store.put(key, listOf(v("bus-3", t0)), t0)
        assertEquals(1, store.snapshot(t0).size)
        // A valid empty answer is confirmed removal for the cell.
        store.put(key, emptyList(), t0 + 30_000)
        assertTrue(store.snapshot(t0 + 30_000).isEmpty())

        // No upstream timestamps at all: no trustworthy observation, so fresh
        // presence alone must never make it live (Stage C correction).
        store.put(key, listOf(v("no-ts", null)), t0 + 60_000)
        val noTs = store.snapshot(t0 + 60_000).single()
        assertFalse(noTs.isLive, "missing provider observation is never live")
        assertTrue(noTs.stale)
        assertTrue(store.snapshot(t0 + 60_000 + ObehyVehicleStore.staleMs + 1).isEmpty(),
            "and it expires with presence like any unverifiable row")
    }

    @Test
    fun stalePositionIsNotPromotedByFreshLastSeenOrPresence() {
        val store = ObehyVehicleStore()
        val key = cellKey()
        // position_at is 200 s old (stale band), last_seen and the fetch itself are
        // brand new: the coordinates being drawn are 200 s old, so this is stale.
        val promoted = v("old-fix", t0 - 200_000).copy(lastSeen = t0)
        store.put(key, listOf(promoted), t0)
        val snap = store.snapshot(t0).single()
        assertFalse(snap.isLive, "positionAt controls freshness; a fresh lastSeen must not promote old coords")
        assertTrue(snap.stale)

        // With no positionAt at all, lastSeen is the only observation and governs.
        val fallback = v("fallback", null).copy(lastSeen = t0)
        store.put(key, listOf(fallback), t0)
        assertTrue(store.snapshot(t0).any { it.id == "fallback" && it.isLive },
            "lastSeen as the sole observation may be live within its bands")
        val staleFallback = v("fallback-old", null).copy(lastSeen = t0 - 200_000)
        store.put(key, listOf(staleFallback), t0)
        val fb = store.snapshot(t0).single { it.id == "fallback-old" }
        assertFalse(fb.isLive)
        assertTrue(fb.stale)
    }

    @Test
    fun futureTimestampsNeedBoundedSkewToBeLive() {
        val store = ObehyVehicleStore()
        val key = cellKey()
        // Within bounded skew (device clock a little behind the provider): live.
        store.put(key, listOf(v("skewed", t0 + 60_000)), t0)
        assertTrue(store.snapshot(t0).single().isLive,
            "a fix 60 s in the future is ordinary clock skew, clamped to age zero")
        // Far future: untrustworthy, stale at best even with fresh presence.
        store.put(key, listOf(v("skewed", t0 + 60_000), v("far-future", t0 + 3_600_000)), t0 + 10_000)
        val far = store.snapshot(t0 + 10_000).single { it.id == "far-future" }
        assertFalse(far.isLive, "an implausibly future observation must never be live")
        assertTrue(far.stale)
        assertTrue(store.snapshot(t0 + 10_000).single { it.id == "skewed" }.isLive,
            "the within-skew vehicle stays live beside the untrustworthy one")
    }

    @Test
    fun overlappingCellsDedupeToNewestFixWithLatestPresence() {
        val store = ObehyVehicleStore()
        val keyA = assertNotNull(Obehy.cellFor(base.lat, base.lng, 0.25)).key
        val keyB = assertNotNull(Obehy.cellFor(base.lat + 0.3, base.lng, 0.25)).key
        store.put(keyA, listOf(v("shared", t0)), t0)
        // The same vehicle in the neighbouring cell fetched 20 s later with a
        // newer fix wins; at t0+100 s presence (80 s) keeps it live while the
        // stale cell alone would have expired its presence.
        store.put(keyB, listOf(v("shared", t0 + 20_000)), t0 + 20_000)
        val snap = store.snapshot(t0 + 100_000)
        assertEquals(1, snap.size, "one row per provider vehicle id across cells")
        assertEquals(t0 + 20_000, snap.single().positionAt)
        assertTrue(snap.single().isLive)
    }

    @Test
    fun cellBoundaryPanFetchesNewCellAndKeepsOldRowsFilteredByBounds() {
        val store = ObehyVehicleStore()
        val cellA = assertNotNull(Obehy.cellFor(base.lat, base.lng, 0.25))
        val storeCellB = assertNotNull(Obehy.cellFor(base.lat + 0.3, base.lng, 0.25))
        store.put(cellA.key, listOf(v("in-a", t0)), t0)
        assertEquals(listOf(storeCellB), TransitVehicleRefresh.dueCells(listOf(cellA, storeCellB), store, t0 + 1_000),
            "panning across the boundary makes only the new cell due")
        store.put(storeCellB.key, listOf(v("in-b", t0 + 1_000)), t0 + 1_000)
        val boundsB = SignalBounds(base.lat + 0.45, base.lng + 0.2, base.lat + 0.15, base.lng - 0.2)
        val visible = TransitVehicleSelection.visible(store.snapshot(t0 + 2_000), bounds = boundsB, freshOnly = true)
        assertTrue(visible.none { it.id == "in-a" }, "the old cell's vehicle is outside the new viewport")
        assertTrue(store.snapshot(t0 + 2_000).any { it.id == "in-a" },
            "but it remains cached for a pan back without a refetch")
    }

    @Test
    fun filterCloseAndReopenDecisions() {
        // X on the live-vehicle target switches the layer itself off...
        assertTrue(transitFilterCloseTurnsVehiclesOff(activeTargetIsVehicles = true))
        // ...X on the lines target only closes the strip.
        assertFalse(transitFilterCloseTurnsVehiclesOff(activeTargetIsVehicles = false))

        // Auto-open only on off->on transitions: the X switch-off (vehicles true->false,
        // lines staying on) must not reopen the strip it just closed.
        assertFalse(transitFilterShouldOpen(linesWas = true, vehiclesWas = true, linesNow = true, vehiclesNow = false))
        assertFalse(transitFilterShouldOpen(linesWas = true, vehiclesWas = false, linesNow = true, vehiclesNow = false))
        // Layers -> Live vehicles ON again reopens the strip over the preserved modes.
        assertTrue(transitFilterShouldOpen(linesWas = true, vehiclesWas = false, linesNow = true, vehiclesNow = true))
        assertTrue(transitFilterShouldOpen(linesWas = false, vehiclesWas = false, linesNow = true, vehiclesNow = false))
        assertTrue(transitFilterShouldOpen(linesWas = false, vehiclesWas = false, linesNow = false, vehiclesNow = true))
    }

    @Test
    fun partialCellBatchPublishesSuccessesAndBacksOffOnlyFailures() {
        val store = ObehyVehicleStore()
        val ok = assertNotNull(Obehy.cellFor(base.lat, base.lng, 0.25))
        val bad = assertNotNull(Obehy.cellFor(base.lat + 0.3, base.lng, 0.25))
        store.put(bad.key, listOf(v("kept", t0)), t0)
        val outcome = TransitVehicleRefresh.applyCellAnswers(
            listOf(
                VehicleCellFetch(ok, Obehy.VehiclesAnswer(listOf(v("fresh", t0 + 30_000)), 200)),
                VehicleCellFetch(bad, Obehy.VehiclesAnswer(emptyList(), 0, "network")),
            ),
            store,
            now = t0 + 30_000,
        )
        assertEquals(listOf(ok), outcome.published)
        assertTrue(outcome.backoff.containsKey(bad.key))
        assertFalse(outcome.backoff.containsKey(ok.key))
        val snap = store.snapshot(t0 + 30_000)
        assertTrue(snap.any { it.id == "fresh" && it.isLive }, "the successful cell publishes live")
        assertTrue(snap.any { it.id == "kept" }, "the failed cell's rows survive the transient failure")
    }
}
