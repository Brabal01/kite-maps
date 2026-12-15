package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage F (KITE_NEON_MUSE_V2): per-visit identity, destination-only changes, swap/promote,
 * duplicate visits with independent dwells, last-target protection, travel-time optimization
 * (exact vs heuristic vs honestly missing), and stale-draft guards.
 */
class StageFItineraryDraftTests {

    private fun place(id: String, lat: Double = 50.0, lng: Double = 14.0) =
        Place(id = id, name = "Place $id", location = LatLng(lat, lng), source = "test")

    private val dest = place("dest", 50.0, 14.10)
    private val a = place("a", 50.01, 14.02)
    private val b = place("b", 50.02, 14.05)

    private fun draft(
        stops: List<Place> = listOf(a, b),
        destination: Place = dest,
        dwells: Map<String, Int> = emptyMap(),
    ): ItineraryDraft {
        val ids = stops.mapIndexed { i, p -> "visit-$i-${p.id}" }
        val visitDwells = stops.mapIndexedNotNull { i, p ->
            dwells[p.id]?.let { ids[i] to it }
        }.toMap()
        return ItineraryDraft(
            stops = stops,
            destination = destination,
            baseStops = stops,
            routeGeneration = 5L,
            requestId = 9,
            dwells = visitDwells,
            baseDwells = visitDwells,
            baseDestination = destination,
            visitIds = ids,
        )
    }

    @Test fun destinationOnlyChangeIsDetectedAndAppliable() {
        val base = draft()
        assertFalse(base.changed)
        val elsewhere = place("elsewhere", 49.9, 14.2)
        val edited = base.replaceDestination(elsewhere)
        assertTrue(edited.changed, "destination-only change must register as changed")
        assertEquals(elsewhere, edited.destination)
        assertEquals(dest, edited.baseDestination)
        // The live trip is untouched by construction: base draft still points at the old final.
        assertEquals(dest, base.destination)
    }

    @Test fun swapFirstStopAndFinalDestination() {
        val swapped = draft().promoteToDestination(0)!!
        assertEquals(a, swapped.destination)
        assertEquals(listOf(b, dest), swapped.stops, "old final becomes the last intermediate stop")
        assertTrue(swapped.changed)
    }

    @Test fun duplicateVisitsKeepDistinctIdentityAndDwells() {
        val dup = place("dup", 50.03, 14.03)
        var d = draft(stops = listOf(dup, dup))
        assertNotEquals(d.visitIds[0], d.visitIds[1])
        d = d.setDwell(0, 10)!!
        d = d.setDwell(1, 30)!!
        assertEquals(10, d.dwell(0))
        assertEquals(30, d.dwell(1))
        // Reorder the duplicate visits: dwells follow their visits.
        val moved = d.move(0, 1)!!
        assertEquals(30, moved.dwell(0))
        assertEquals(10, moved.dwell(1))
        // Removing one duplicate leaves the other's dwell intact.
        val removed = moved.remove(0)!!
        assertEquals(listOf(dup), removed.stops)
        assertEquals(10, removed.dwell(0))
    }

    @Test fun removingFinalPromotesLastStopButLastTargetIsBlocked() {
        val withStops = draft()
        val promoted = withStops.removeDestination()!!
        assertEquals(b, promoted.destination)
        assertEquals(listOf(a), promoted.stops)

        val onlyTarget = draft(stops = emptyList())
        assertNull(onlyTarget.removeDestination(), "removing the only target must be blocked")
    }

    @Test fun staleDraftGuardIncludesDestinationAndGeneration() {
        val base = draft()
        assertTrue(base.isCurrent(9, 5L, base.baseStops, stopped = false, arrived = false, currentDestination = dest))
        assertFalse(base.isCurrent(9, 6L, base.baseStops, stopped = false, arrived = false, currentDestination = dest))
        assertFalse(base.isCurrent(9, 5L, base.baseStops, stopped = false, arrived = false, currentDestination = a))
        assertFalse(base.isCurrent(8, 5L, base.baseStops, stopped = false, arrived = false, currentDestination = dest))
    }
}

class StageFOptimizationTests {

    private fun place(id: String, lat: Double, lng: Double) =
        Place(id = id, name = id, location = LatLng(lat, lng), source = "test")

    private val from = LatLng(50.0, 14.0)
    private val dest = place("dest", 50.0, 14.10)
    private val near = place("near", 50.0, 14.02)
    private val mid = place("mid", 50.0, 14.05)
    private val far = place("far", 50.0, 14.09)

    /** Symmetric travel-time matrix (seconds) over [from] + stops + [dest] in given order. */
    private fun matrixOf(points: List<LatLng>, speed: (LatLng, LatLng) -> Double): List<List<Double?>> =
        points.map { a -> points.map { b -> if (a == b) 0.0 else speed(a, b) } }

    private fun minutesMatrix(points: List<LatLng>): List<List<Double?>> =
        matrixOf(points) { a, b -> a.distanceTo(b) / 10.0 } // 10 m/s everywhere

    @Test fun lockedFinalExactOptimizationUsesTravelTime() {
        val points = listOf(from, far.location, near.location, mid.location, dest.location)
        val result = StopItineraryPlanner.optimizeTravelTime(
            stops = listOf(far, near, mid),
            destination = dest,
            lockFinal = true,
            from = from,
            matrix = minutesMatrix(points),
        )
        assertTrue(result.travelTimeBased)
        assertTrue(result.exact)
        assertFalse(result.missingCostData)
        assertEquals(listOf(near, mid, far), result.proposed)
        assertEquals(dest, result.proposedDestination)
        assertTrue(result.improved)
        assertTrue((result.savedSeconds ?: -1.0) > 0.0)
    }

    @Test fun flexibleFinalMayMoveTheFinalDestination() {
        // Origin at west end; "dest" sits mid-way, far stop beyond it: visiting far first and
        // ending at dest (backtracking less) can win when destination is flexible.
        val points = listOf(from, near.location, far.location, dest.location)
        val result = StopItineraryPlanner.optimizeTravelTime(
            stops = listOf(near, far),
            destination = dest,
            lockFinal = false,
            from = from,
            matrix = minutesMatrix(points),
        )
        assertTrue(result.travelTimeBased)
        // Proposed order ends at one of the pool places as the new final destination.
        assertTrue(result.destinationChanged || result.proposed.lastOrNull() == far || result.proposedDestination == dest)
        assertEquals(
            setOf(near.id, far.id, dest.id),
            (result.proposed.map { it.id } + result.proposedDestination!!.id).toSet(),
        )
    }

    @Test fun missingMatrixReportsHonestlyAndKeepsOrder() {
        val result = StopItineraryPlanner.optimizeTravelTime(
            stops = listOf(far, near),
            destination = dest,
            lockFinal = true,
            from = from,
            matrix = null,
        )
        assertTrue(result.missingCostData)
        assertFalse(result.improved)
        assertEquals(listOf(far, near), result.proposed)
        assertEquals(null, result.savedSeconds)
    }

    @Test fun incompleteMatrixIsMissingNotStraightLine() {
        val points = listOf(from, far.location, near.location, dest.location)
        val matrix = minutesMatrix(points).mapIndexed { i, row ->
            row.mapIndexed { j, v -> if (i == 1 && j == 2) null else v }
        }
        val result = StopItineraryPlanner.optimizeTravelTime(
            stops = listOf(far, near),
            destination = dest,
            lockFinal = true,
            from = from,
            matrix = matrix,
        )
        assertTrue(result.missingCostData)
        assertEquals(listOf(far, near), result.proposed)
    }

    @Test fun largePoolIsLabeledHeuristicNotExact() {
        val many = (1..9).map { place("s$it", 50.0, 14.0 + it * 0.01) }
        val points = listOf(from) + many.map { it.location } + dest.location
        val result = StopItineraryPlanner.optimizeTravelTime(
            stops = many,
            destination = dest,
            lockFinal = true,
            from = from,
            matrix = minutesMatrix(points),
        )
        assertTrue(result.travelTimeBased)
        assertFalse(result.exact, "pool > 8 must be heuristic, never labeled exact")
        assertEquals(many.map { it.id }.toSet(), result.proposed.map { it.id }.toSet())
    }

    @Test fun anyManualEditInvalidatesPreview() {
        val base = ItineraryDraft(
            stops = listOf(far, near),
            destination = dest,
            baseStops = listOf(far, near),
            routeGeneration = 1L,
            requestId = 1,
            baseDestination = dest,
            optimization = StopOptimization(
                current = listOf(far, near), proposed = listOf(near, far),
                currentCostMeters = 100.0, proposedCostMeters = 90.0,
                travelTimeBased = true, currentDestination = dest, proposedDestination = dest,
            ),
        )
        assertEquals(null, base.move(0, 1)?.optimization)
        assertEquals(null, base.setDwell(0, 15)?.optimization)
        assertEquals(null, base.remove(0)?.optimization)
        assertEquals(null, base.replaceDestination(near)?.optimization)
        assertEquals(null, base.withLockFinalDestination(false)?.optimization)
    }

    @Test fun dwellAwareTimingKeepsDuplicateDwellsSeparate() {
        val dup = place("dup", 50.0, 14.03)
        val timing = StopItineraryPlanner.timingByIndex(
            stops = listOf(dup, dup),
            destination = dest,
            dwellsByIndex = listOf(10, 30),
            from = from,
            nowMillis = 0L,
            totalSeconds = 1800.0,
        )
        assertEquals(10, timing.stops[0].dwellMinutes)
        assertEquals(30, timing.stops[1].dwellMinutes)
        assertTrue(timing.stops[1].arrivalAtMillis > timing.stops[0].arrivalAtMillis)
    }
}
