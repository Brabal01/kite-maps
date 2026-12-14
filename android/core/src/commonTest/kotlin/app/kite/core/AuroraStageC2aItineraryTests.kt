package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage C-2a, C6. Reorder with fixed endpoints, exact optimal-order previews, dwell-aware
 * arrival/departure propagation, and draft safety that never touches the accepted route.
 */
class AuroraStageC2aItineraryTests {
    private fun place(id: String, lat: Double, lng: Double): Place =
        Place(id, id, LatLng(lat, lng), "osm")

    private fun draft(
        stops: List<Place>,
        destination: Place,
        generation: Long = 7,
        request: Int = 3,
    ) = ItineraryDraft(
        stops = stops,
        destination = destination,
        baseStops = stops,
        routeGeneration = generation,
        requestId = request,
    )

    // ---------------------------------------------------------------- reorder

    @Test
    fun reorderMovesOnlyIntermediateStopsAndKeepsBothEndpoints() {
        val a = place("a", 50.00, 14.00)
        val b = place("b", 50.01, 14.00)
        val c = place("c", 50.02, 14.00)
        val d = place("d", 50.03, 14.00)
        val destination = place("dest", 50.10, 14.00)
        val stops = listOf(a, b, c, d)

        assertEquals(listOf(b, a, c, d), NavItinerary.move(stops, 0, 1))
        assertEquals(listOf(a, b, d, c), NavItinerary.move(stops, 2, 3))
        assertEquals(listOf(a, b, d, c), NavItinerary.moveUp(listOf(a, b, c, d), 3))
        assertEquals(listOf(a, c, b, d), NavItinerary.moveDown(stops, 1))
        assertNull(NavItinerary.move(stops, -1, 0))
        assertNull(NavItinerary.move(stops, 0, stops.size))
        assertNull(NavItinerary.move(stops, 2, 2))

        // The destination is not part of the reorderable list and stays the last row.
        val moved = draft(NavItinerary.move(stops, 0, 3)!!, destination)
        assertEquals(listOf("b", "c", "d", "a"), moved.rows.dropLast(1).map { it.place.id })
        assertEquals("dest", moved.rows.last().place.id)
        assertEquals(true, moved.rows.last().isDestination)
    }

    // ------------------------------------------------------------- optimization

    @Test
    fun optimizationFindsTheExactBestOrderWithFixedStartAndEnd() {
        val start = LatLng(50.00, 14.00)
        val a = place("a", 50.00, 14.01)
        val b = place("b", 50.00, 14.02)
        val c = place("c", 50.00, 14.03)
        val destination = place("dest", 50.00, 14.04)
        val current = listOf(c, a, b)
        val preview = StopItineraryPlanner.optimize(current, start, destination)
        assertTrue(preview.improved)
        assertEquals(listOf("a", "b", "c"), preview.proposed.map { it.id })
        assertTrue(preview.savedMeters > 0.0)
        // Destination is fixed and never appears inside the proposed intermediate list.
        assertFalse(preview.proposed.any { it.id == destination.id })
        // Port candidates are preserved exactly once.
        assertEquals(current.map { it.id }.toSet(), preview.proposed.map { it.id }.toSet())
    }

    @Test
    fun anAlreadyOptimalOrderIsANoOpAndHasNoSavings() {
        val start = LatLng(50.00, 14.00)
        val a = place("a", 50.00, 14.01)
        val b = place("b", 50.00, 14.02)
        val c = place("c", 50.00, 14.03)
        val destination = place("dest", 50.00, 14.04)
        val exact = StopItineraryPlanner.optimize(listOf(a, b, c), start, destination)
        assertFalse(exact.improved)
        assertFalse(exact.reordered)
        assertEquals(exact.current, exact.proposed)
        assertEquals(0.0, exact.savedMeters)

        // Equal-cost permutations must also keep the current order.
        val flat = StopItineraryPlanner.optimize(listOf(c, b, a), from = null, destination = destination) { _, _ -> 0.0 }
        assertFalse(flat.improved, "ties never churn the current order")
        assertEquals(listOf(c, b, a), flat.proposed)
    }

    @Test
    fun customCostAndStartCostMustUseTheSameUnits() {
        // Costs are seconds, not meters. b is actually farthest from the start, so a meter-based
        // first leg could never propose it even though startCost says it is the cheap first stop.
        val start = LatLng(50.0, 14.0)
        val a = place("a", 50.0001, 14.0)
        val b = place("b", 51.0, 14.0)
        val destination = place("dest", 51.001, 14.0)
        val hops = mapOf(
            "a" to mapOf("b" to 5.0, "dest" to 1.0),
            "b" to mapOf("a" to 5.0, "dest" to 5.0),
        )
        val cost = { p: Place, q: Place -> hops[p.id]?.get(q.id) ?: 0.0 }
        val startCost = { _: LatLng, p: Place -> if (p.id == "b") 1.0 else 100.0 }
        val preview = StopItineraryPlanner.optimize(
            listOf(a, b), start, destination, startCost = startCost, cost = cost,
        )
        assertTrue(preview.improved)
        assertEquals(listOf("b", "a"), preview.proposed.map { it.id })
        assertEquals(110.0, preview.currentCostMeters, 0.001) // start a 100 + a→b 5 + b→dest 5
        assertEquals(7.0, preview.proposedCostMeters, 0.001) // start b 1 + b→a 5 + a→dest 1
    }

    @Test
    fun anOptimizedOrderKeepsEachStopsDwellAttached() {
        val start = LatLng(50.0, 14.0)
        val a = place("a", 50.0, 14.01)
        val b = place("b", 50.0, 14.02)
        val c = place("c", 50.0, 14.03)
        val destination = place("dest", 50.0, 14.04)
        val base = listOf(c, a, b)
        val draft = ItineraryDraft(
            stops = base, destination = destination, baseStops = base,
            routeGeneration = 1, requestId = 1,
            dwells = mapOf("a" to 5, "b" to 10),
        )
        val applied = assertNotNull(
            draft.copy(optimization = StopItineraryPlanner.optimize(base, start, destination))
                .adoptOptimization(),
        )
        assertEquals(listOf("a", "b", "c"), applied.stops.map { it.id })
        assertEquals(5, applied.dwell(0), "dwell follows its place through the reorder")
        assertEquals(10, applied.dwell(1))
        assertEquals(0, applied.dwell(2))
    }

    @Test
    fun optimizationMatchesBruteForceForSmallSets() {
        val stops = listOf(
            place("a", 50.000, 14.002),
            place("b", 50.002, 14.000),
            place("c", 50.004, 14.006),
            place("d", 50.006, 14.001),
        )
        val start = LatLng(50.000, 14.000)
        val destination = place("dest", 50.008, 14.000)
        val preview = StopItineraryPlanner.optimize(stops, start, destination)
        val brute = permute(stops).minOf { order ->
            var at = start
            var total = 0.0
            for (stop in order) {
                total += at.distanceTo(stop.location)
                at = stop.location
            }
            total + at.distanceTo(destination.location)
        }
        assertEquals(brute, preview.proposedCostMeters, 0.01)
        assertTrue(preview.proposedCostMeters <= preview.currentCostMeters + 0.01,
            "the preview never makes the order worse")
    }

    @Test
    fun moreThanEightStopsIsNeverSilentlyReordered() {
        val stops = (0 until 9).map { place("s$it", 50.0 + it * 0.001, 14.0) }
        val destination = place("dest", 50.1, 14.0)
        val preview = StopItineraryPlanner.optimize(stops, LatLng(50.0, 14.0), destination)
        assertFalse(preview.improved)
        assertEquals(stops, preview.proposed)
    }

    private fun permute(items: List<Place>): List<List<Place>> =
        if (items.size <= 1) listOf(items)
        else items.flatMapIndexed { i, item ->
            val rest = items.filterIndexed { j, _ -> j != i }
            permute(rest).map { listOf(item) + it }
        }

    // ------------------------------------------------------------------ timing

    @Test
    fun dwellPropagatesThroughEveryStopToTheFinalEta() {
        val start = LatLng(50.0, 14.0)
        val a = place("a", 50.0, 14.01)
        val b = place("b", 50.0, 14.02)
        val destination = place("dest", 50.0, 14.03)
        val timing = StopItineraryPlanner.timing(
            stops = listOf(a, b),
            destination = destination,
            dwells = mapOf("a" to 5),
            from = start,
            nowMillis = 1_000L,
            totalSeconds = 600.0,
            legSeconds = listOf(120.0, 180.0, 300.0),
        )
        assertEquals(120_000L + 1_000L, timing.stops[0].arrivalAtMillis)
        assertEquals(5, timing.stops[0].dwellMinutes)
        assertEquals(420_000L + 1_000L, timing.stops[0].departureAtMillis)
        assertEquals(600_000L + 1_000L, timing.stops[1].arrivalAtMillis)
        assertEquals(0, timing.stops[1].dwellMinutes)
        assertEquals(900_000L + 1_000L, timing.destinationArrivalAtMillis)
        assertEquals(900.0, timing.totalSeconds, 0.01)
    }

    @Test
    fun aProportionalFallbackIsUsedWhenLegDurationsAreUnavailable() {
        val start = LatLng(50.0, 14.0)
        val a = place("a", 50.0, 14.01)
        val destination = place("dest", 50.0, 14.02)
        val timing = StopItineraryPlanner.timing(
            stops = listOf(a),
            destination = destination,
            dwells = mapOf("a" to 10),
            from = start,
            nowMillis = 0L,
            totalSeconds = 600.0,
            legSeconds = null,
        )
        // Two equal straight-line legs: 300 s each, then 10 min dwell at A.
        assertEquals(300_000L, timing.stops[0].arrivalAtMillis)
        assertEquals(900_000L, timing.stops[0].departureAtMillis)
        assertEquals(1_200_000L, timing.destinationArrivalAtMillis)
        assertEquals(1_200.0, timing.totalSeconds)
    }

    @Test
    fun theProportionalFallbackStillCoversEveryLegWithoutAStartFix() {
        val a = place("a", 50.0, 14.01)
        val b = place("b", 50.0, 14.02)
        val destination = place("dest", 50.0, 14.03)
        val timing = StopItineraryPlanner.timing(
            stops = listOf(a, b),
            destination = destination,
            dwells = emptyMap(),
            from = null,
            nowMillis = 0L,
            totalSeconds = 900.0,
            legSeconds = null,
        )
        // Three equal legs: the unknown start leg uses the average of the known ones.
        val first = timing.stops[0].arrivalAtMillis
        val second = timing.stops[1].arrivalAtMillis
        assertTrue(first in 299_000L..301_000L)
        assertTrue(second - first in 299_000L..301_000L)
        assertTrue(timing.destinationArrivalAtMillis - second in 299_000L..301_000L)
        assertEquals(900.0, timing.totalSeconds, 0.01)
    }

    @Test
    fun dwellDefaultsToZeroAndIsClamped() {
        val a = place("a", 50.0, 14.01)
        val destination = place("dest", 50.0, 14.02)
        val timing = StopItineraryPlanner.timing(
            listOf(a), destination, emptyMap(), LatLng(50.0, 14.0), 0L, 60.0, listOf(30.0, 30.0),
        )
        assertEquals(0, timing.stops.single().dwellMinutes)
        val clamped = StopItineraryPlanner.timing(
            listOf(a), destination, mapOf("a" to -5), LatLng(50.0, 14.0), 0L, 60.0, listOf(30.0, 30.0),
        )
        assertEquals(0, clamped.stops.single().dwellMinutes)
    }

    // ------------------------------------------------------------ draft safety

    @Test
    fun dwellAndOrderEditsStayInTheDraftUntilExplicitApply() {
        val a = place("a", 50.0, 14.01)
        val b = place("b", 50.0, 14.02)
        val destination = place("dest", 50.0, 14.03)
        val base = draft(listOf(a, b), destination)
        val dwelled = assertNotNull(base.setDwell(0, 10))
        assertTrue(dwelled.changed)
        assertEquals(10, dwelled.dwell(0))
        assertEquals(listOf(a, b), dwelled.stops, "dwell never reorders or mutates the accepted stops")

        val moved = assertNotNull(dwelled.move(0, 1))
        assertEquals(listOf(b, a), moved.stops)
        assertEquals(10, moved.dwell(1), "dwell follows the stop, not the slot")

        val removed = assertNotNull(moved.remove(1))
        assertEquals(listOf(b), removed.stops)
        assertEquals(0, removed.dwell(0))
    }

    @Test
    fun aPreviewNeverReordersWithoutExplicitConfirmation() {
        val start = LatLng(50.0, 14.0)
        val a = place("a", 50.0, 14.01)
        val b = place("b", 50.0, 14.02)
        val c = place("c", 50.0, 14.03)
        val destination = place("dest", 50.0, 14.04)
        val base = draft(listOf(c, a, b), destination)
        val preview = StopItineraryPlanner.optimize(base.stops, start, destination)
        val withPreview = base.copy(optimization = preview)
        assertEquals(listOf(c, a, b), withPreview.stops, "the preview is not applied by itself")
        assertEquals(listOf(a, b, c), withPreview.optimization!!.proposed)
        val applied = assertNotNull(withPreview.adoptOptimization())
        assertEquals(listOf(a, b, c), applied.stops)
        assertNull(applied.optimization)
    }

    @Test
    fun aStaleFailureOrCancellationCannotAdoptTheDraft() {
        val a = place("a", 50.0, 14.01)
        val b = place("b", 50.0, 14.02)
        val destination = place("dest", 50.0, 14.03)
        val draft = draft(listOf(a, b), destination, generation = 7, request = 3)
        assertTrue(draft.isCurrent(3, 7, listOf(a, b), stopped = false, arrived = false))
        // A reroute, a changed waypoint list, a stop or arrival makes the late answer unusable.
        assertFalse(draft.isCurrent(3, 8, listOf(a, b), stopped = false, arrived = false))
        assertFalse(draft.isCurrent(3, 7, listOf(b, a), stopped = false, arrived = false))
        assertFalse(draft.isCurrent(3, 7, listOf(a, b), stopped = true, arrived = false))
        assertFalse(draft.isCurrent(3, 7, listOf(a, b), stopped = false, arrived = true))
        // A failed/dismissed apply leaves the accepted base untouched and the draft still current.
        assertTrue(draft.baseStops == draft.stops)
        assertEquals(3, draft.requestId)
    }
}
