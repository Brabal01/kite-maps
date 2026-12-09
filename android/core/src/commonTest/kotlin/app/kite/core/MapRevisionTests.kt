package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * Regression for the native renderer's "same id + same point count" trap: a re-route or a shifted
 * active slice must produce a different revision even when the count is unchanged.
 */
class MapRevisionTests {
    private val a = LatLng(51.5000, -0.1200)
    private val b = LatLng(51.5020, -0.1150)
    private val c = LatLng(51.5040, -0.1100)
    private val d = LatLng(51.5050, -0.1050)

    @Test
    fun sameLineHasSameRevision() {
        assertEquals(Geo.revision(listOf(a, b, c)), Geo.revision(listOf(a, b, c)))
    }

    @Test
    fun sameEndpointsAndCountButDifferentMiddleHasDifferentRevision() {
        val straight = listOf(a, b, c)
        val detour = listOf(a, LatLng(51.5030, -0.1180), c)
        assertEquals(straight.size, detour.size)
        assertEquals(straight.first(), detour.first())
        assertEquals(straight.last(), detour.last())
        assertNotEquals(Geo.revision(straight), Geo.revision(detour))
    }

    @Test
    fun aProgressSliceAcrossABendKeepsTheBendVertexAndItsOwnRevision() {
        val bend = LatLng(51.5010, -0.1220)
        val route = listOf(a, bend, c)
        val cum = Geo.cumulative(route)
        val whole = Geo.slice(route, 0.0, cum.last(), cum)
        assertTrue(whole.any { it == bend }, "a round join must have the real bend vertex, not a chord")
        val from = cum[1] - 5.0
        val to = cum[1] + 5.0
        val clipped = Geo.slice(route, from, to, cum)
        assertTrue(clipped.any { it == bend }, "the slice crossing the bend retains the same vertex")
        assertNotEquals(
            Geo.sliceRevision(Geo.revision(route), 0.0, cum.last()),
            Geo.sliceRevision(Geo.revision(route), from, to),
            "a moved progress boundary is a new overlay revision",
        )
    }

    @Test
    fun shiftedActiveSliceChangesRevision() {
        val route = listOf(a, b, c, d)
        val revision = Geo.revision(route)
        assertNotEquals(Geo.sliceRevision(revision, 10.0, 100.0), Geo.sliceRevision(revision, 20.0, 100.0))
        assertNotEquals(Geo.sliceRevision(revision, 0.0, 100.0), Geo.sliceRevision(revision, 0.0, 120.0))
        assertEquals(Geo.sliceRevision(revision, 10.0, 100.0), Geo.sliceRevision(revision, 10.0, 100.0))
    }

    @Test
    fun progressJitterHoldsOneTraveledBoundaryAndRebasesOnlyForRealChanges() {
        val hold = RouteProgressHold(minAdvanceMeters = 1.0)
        val key = "route-A:${Geo.revision(listOf(a, b, c))}"
        assertEquals(100.0, hold.update(key, 100.0, 500.0), 1e-9)
        for (raw in listOf(100.2, 99.7, 100.9, 99.1, 100.4)) {
            assertEquals(100.0, hold.update(key, raw, 500.0), 1e-9, "progress noise must not churn the slice")
        }
        assertEquals(101.2, hold.update(key, 101.2, 500.0), 1e-9, "genuine forward progress releases the hold")
        assertEquals(101.2, hold.update(key, 100.8, 500.0), 1e-9, "small backtrack is still jitter")
        assertEquals(20.0, hold.update("route-B:42", 20.0, 500.0), 1e-9, "a new route rebases")
        assertEquals(20.0, hold.update("route-B:42", 20.4, 500.0), 1e-9)
        hold.reset()
        assertEquals(0.0, hold.update("route-B:42", 0.0, 500.0), 1e-9)
    }

    @Test
    fun aChangedTraveledSliceIsAnInPlaceReplacementWithNoOrderChurn() {
        val rendered = listOf(
            MapOverlayRendered("casing:route-done", 1L, 6),
            MapOverlayRendered("route-done", 1L, 6),
            MapOverlayRendered("casing:route-main-A", 1L, 8),
            MapOverlayRendered("route-main-A", 1L, 8),
        )
        val incoming = listOf(
            MapOverlayLine("casing:route-done", MapOverlayRole.DRIVEN_CASING, 2L, 6),
            MapOverlayLine("route-done", MapOverlayRole.DRIVEN, 2L, 6),
            MapOverlayLine("casing:route-main-A", MapOverlayRole.ACTIVE_ROUTE_CASING, 1L, 8),
            MapOverlayLine("route-main-A", MapOverlayRole.ACTIVE_ROUTE, 1L, 8),
        )
        val plan = MapOverlayPlanner.plan(rendered, incoming)
        assertEquals(listOf("casing:route-done", "route-done"), plan.changed)
        assertTrue(plan.added.isEmpty() && plan.removed.isEmpty())
        assertFalse(plan.orderChanged, "the replacement occupies the same role slots; no reorder flash")
    }

    @Test
    fun repeatedDenseSnapshotsProduceNoOverlayMutationsAndStayLocal() {
        // Same shape as a dense real viewport: 2,000 owned lines across the draw roles.
        val lines = (0 until 2_000).map { i ->
            MapOverlayLine(
                id = when {
                    i == 0 -> "route-main-bench"
                    i % 7 == 0 -> "alt-bench-$i"
                    i % 11 == 0 -> "traffic-bench-$i"
                    else -> "base-bench-$i"
                },
                role = when {
                    i == 0 -> MapOverlayRole.ACTIVE_ROUTE
                    i % 7 == 0 -> MapOverlayRole.ALTERNATIVE
                    i % 11 == 0 -> MapOverlayRole.TRAFFIC
                    else -> MapOverlayRole.BASE
                },
                revision = 40_000L + i,
                pointCount = 8,
            )
        }
        val ordered = MapOverlayPlanner.normalize(lines)
        val rendered = ordered.map { MapOverlayRendered(it.id, it.revision, it.pointCount) }
        val mark = TimeSource.Monotonic.markNow()
        var mutations = 0
        repeat(200) {
            mutations += MapOverlayPlanner.plan(rendered, lines).mutationCount
        }
        val elapsedMs = mark.elapsedNow().inWholeMilliseconds
        println("Stage G dense overlay proof: lines=${lines.size} unchangedFrames=200 mutations=$mutations elapsed=${elapsedMs}ms")
        assertEquals(0, mutations, "an unchanged dense viewport must not touch a single overlay")
        assertTrue(elapsedMs < 2_000, "200 unchanged dense plans should stay local, took ${elapsedMs}ms")
    }
}
