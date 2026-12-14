package app.kite.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage A field regressions, distilled from a real captured Olomouc route and Overpass
 * answer (17. listopadu / třída Kosmonautů / Masarykova třída): traffic lights that sit
 * exactly on the route line were dropped by the branch-ambiguity guard at junctions,
 * so planning and guidance showed pedestrian crossings only — nothing a driver needs.
 * Coordinates are public street geometry, never a user trace.
 */
class AuroraStageASignalPipelineTests {
    private fun ll(lat: Double, lng: Double) = LatLng(lat, lng)
    private fun b(s: String) = s.encodeToByteArray()

    @Test
    fun cornerLightWithProvenApproachSurvivesTheDepartingArmBranch() {
        // East along the bottom, then north: the stop line on the east arm is also within
        // 24 m of the north arm, which used to make it "ambiguous" and drop it.
        val line = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2450), ll(49.5950, 17.2450))
        val eastWay = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2460))
        val proven = Overpass.SignalNode(1, ll(49.5900, 17.2448), directionTag = "forward")
        val found = Overpass.signalsOnRoute(
            listOf(proven), line,
            wayBearings = mapOf(1L to listOf(90.0)),
            wayLines = mapOf(1L to listOf(eastWay)),
        )
        assertEquals(listOf("osm:node:1"), found.map { it.id },
            "a forward-tagged light on its own road, at a corner, is a real positive")

        // The same node with no directional claim and no parent-way evidence stays out:
        // two branches really could mean two approaches, and guessing is not allowed.
        val bare = Overpass.SignalNode(2, ll(49.5900, 17.2448))
        assertTrue(Overpass.signalsOnRoute(listOf(bare), line).isEmpty(),
            "an unproven object between two branches is not invented into ours")
    }

    @Test
    fun dualCarriagewayLightNeedsItsDirectionProof() {
        // Out east, 11 m north, back west: a node between carriageways is ambiguous
        // until its own tag + parent way say which carriageway's traffic it controls.
        val line = listOf(
            ll(49.5900, 17.2400), ll(49.5900, 17.2500),
            ll(49.5901, 17.2500), ll(49.5901, 17.2400),
        )
        val eastboundWay = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
        val proven = Overpass.SignalNode(20, ll(49.59005, 17.2450), directionTag = "forward")
        assertEquals(
            listOf("osm:node:20"),
            Overpass.signalsOnRoute(
                listOf(proven), line,
                wayBearings = mapOf(20L to listOf(90.0)),
                wayLines = mapOf(20L to listOf(eastboundWay)),
            ).map { it.id },
            "forward on the eastbound way belongs to the eastbound pass",
        )
        val bare = Overpass.SignalNode(21, ll(49.59005, 17.2450))
        assertTrue(Overpass.signalsOnRoute(listOf(bare), line).isEmpty(),
            "the same node undirected is between two approaches and stays out")
    }

    @Test
    fun reverseRouteKeepsOnlyTheReverseApproachLight() {
        val east = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
        val nodes = listOf(
            Overpass.SignalNode(1, ll(49.5900, 17.2430), directionTag = "forward"),
            Overpass.SignalNode(2, ll(49.5900, 17.2460), directionTag = "backward"),
        )
        val bearings = mapOf(1L to listOf(90.0), 2L to listOf(90.0))
        assertEquals(listOf("osm:node:1"),
            Overpass.signalsOnRoute(nodes, east, bearings).map { it.id })
        assertEquals(listOf("osm:node:2"),
            Overpass.signalsOnRoute(nodes, east.reversed(), bearings).map { it.id },
            "driving the same road backwards, the backward light is ours and forward is not")
    }

    @Test
    fun stopOnItsOwnWayAppliesOnlyInItsDirection() {
        val east = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
        val ourWay = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
        // Way drawn eastwards, STOP tagged backward: it governs westbound traffic.
        val stop = Overpass.SignalNode(
            3, ll(49.5900, 17.2450), RoadSignalKind.STOP_SIGN, directionTag = "backward",
        )
        val bearings = mapOf(3L to listOf(90.0))
        val ways = mapOf(3L to listOf(ourWay))
        assertTrue(Overpass.signalsOnRoute(listOf(stop), east, bearings, ways).isEmpty(),
            "eastbound, a backward STOP is the opposite approach")
        assertEquals(listOf("osm:node:3"),
            Overpass.signalsOnRoute(listOf(stop), east.reversed(), bearings, ways).map { it.id },
            "westbound, the same STOP is ours")
    }

    @Test
    fun levelCrossingOnTheRoadItselfStaysParallelRailGoes() {
        val line = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
        val roadWay = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
        val railWay = listOf(ll(49.59012, 17.2400), ll(49.59012, 17.2500))
        val onRoad = Overpass.SignalNode(4, ll(49.5900, 17.2450), RoadSignalKind.LEVEL_CROSSING)
        val onRail = Overpass.SignalNode(5, ll(49.59012, 17.2460), RoadSignalKind.LEVEL_CROSSING)
        val found = Overpass.signalsOnRoute(
            listOf(onRoad, onRail), line,
            wayLines = mapOf(4L to listOf(roadWay), 5L to listOf(railWay)),
        )
        assertEquals(listOf("osm:node:4"), found.map { it.id },
            "the crossing our road traverses stays; the parallel rail-side object goes")
        assertEquals(setOf(RoadSignalKind.LEVEL_CROSSING), found.map { it.kind }.toSet())
    }

    @Test
    fun gradeSeparatedCrossingWayIsNotOurRoad() {
        // A bridge over the route at a right angle: its node sits on our line in 2D,
        // but its parent way leaves at right angles and never runs along the route.
        val line = listOf(ll(49.5900, 17.2400), ll(49.5900, 17.2500))
        val bridgeWay = listOf(ll(49.5890, 17.2470), ll(49.5910, 17.2470))
        val node = Overpass.SignalNode(6, ll(49.5900, 17.2470))
        assertTrue(
            Overpass.signalsOnRoute(listOf(node), line, wayLines = mapOf(6L to listOf(bridgeWay))).isEmpty(),
            "a crossing bridge is not a light on our road",
        )
    }

    @Test
    fun signalWindowsAreNearFirstContiguousAndBounded() {
        val short = Overpass.signalWindows(listOf(ll(49.59, 17.25), ll(49.60, 17.26)))
        assertEquals(1, short.size)
        assertEquals(0.0, short[0].first)

        val route = (0..5).map { ll(49.5900 + it * 0.0100, 17.2500) }
        val windows = Overpass.signalWindows(route)
        assertEquals(listOf(0.0, 2000.0, 4000.0), windows.map { it.first })
        assertTrue(windows.all { it.second.size >= 2 })
        assertEquals(route.last(), windows.last().second.last(),
            "the last window ends at the route end: no stretch is skipped")
    }

    @Test
    fun signalWindowQueryAsksEveryKindWithParentWays() {
        val q = Overpass.signalsWindowQuery(49.58, 17.26, 49.60, 17.28)
        assertTrue(q.contains("[timeout:25]"))
        assertTrue(q.contains("traffic_signals"))
        assertTrue(q.contains("highway\"=\"stop"))
        assertTrue(q.contains("highway\"=\"crossing"))
        assertTrue(q.contains("level_crossing"))
        assertTrue(q.contains("railway\"=\"crossing"))
        assertTrue(q.contains("railway\"=\"signal"))
        assertTrue(q.contains("way(bn.kiteSignals)"), "parent ways carry the direction evidence")
        assertTrue(q.contains("out body geom"))
    }

    @Test
    fun http200RemarkTimeoutIsClassifiedNotServedAsData() {
        val timedOut = """{"version":0.6,"remark":"runtime error: Query timed out in \"query\" statement","elements":[]}"""
        assertTrue(Overpass.timedOut(b(timedOut)))
        val outOfMemory = """{"remark":"runtime error: out of memory","elements":[]}"""
        assertTrue(Overpass.timedOut(b(outOfMemory)))
        val fine = """{"elements":[{"type":"node","id":1,"lat":49.59,"lon":17.25,"tags":{"highway":"traffic_signals"}}]}"""
        assertTrue(!Overpass.timedOut(b(fine)))
        assertTrue(!Overpass.timedOut(b("{}")))
    }

    private fun route(id: String) = Route(
        mode = TravelMode.DRIVE,
        polyline = listOf(ll(49.59, 17.25), ll(49.60, 17.26)),
        distanceMeters = 1300.0,
        typicalSeconds = 120.0,
        trafficSeconds = null,
        summary = null,
        maneuvers = mutableListOf(),
        source = "osm",
        id = id,
    )

    private fun light(id: String, along: Double) = RoadSignal(
        id = id, kind = RoadSignalKind.TRAFFIC_SIGNALS,
        location = ll(49.595, 17.255), alongMeters = along,
    )

    @Test
    fun prefetchPublishesNearWindowBeforeTheFarOneLands() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val gate = CompletableDeferred<Unit>()
        val first = light("osm:node:1", 300.0)
        val second = light("osm:node:2", 4000.0)
        val origDetailed = RouteSignalPrefetch.detailedFetcher
        val origCache = RouteSignalPrefetch.cacheFallback
        try {
            RouteSignalPrefetch.invalidate()
            RouteSignalPrefetch.detailedFetcher = { _, _, onWindow ->
                onWindow(listOf(first))
                gate.await()
                onWindow(listOf(second))
                RouteSignalPrefetch.DetailedResult(listOf(first, second), complete = true)
            }
            RouteSignalPrefetch.cacheFallback = { emptyList() }
            val r = route("route-progressive")
            RouteSignalPrefetch.warm(scope, r)
            withTimeout(5_000) {
                while (RouteSignalPrefetch.peek(r.id) == null) delay(10)
            }
            assertEquals(listOf(first), RouteSignalPrefetch.peek(r.id),
                "the near window paints in planning while far windows are still loading")
            assertEquals(RouteSignalPrefetch.Status.READY, RouteSignalPrefetch.status)
            assertTrue(RouteSignalPrefetch.diagnostics().startsWith("prefetch=ready(1)"), RouteSignalPrefetch.diagnostics())

            gate.complete(Unit)
            assertEquals(listOf(first, second), withTimeout(5_000) { RouteSignalPrefetch.await(r.id) })
            assertTrue(RouteSignalPrefetch.diagnostics().startsWith("prefetch=ready(2)"), RouteSignalPrefetch.diagnostics())
        } finally {
            RouteSignalPrefetch.detailedFetcher = origDetailed
            RouteSignalPrefetch.cacheFallback = origCache
            RouteSignalPrefetch.invalidate()
            scope.cancel()
        }
    }

    @Test
    fun prefetchKeepsCachedEvidenceOnSourceFailureAndLabelsIt() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val cached = light("osm:node:7", 500.0)
        val origDetailed = RouteSignalPrefetch.detailedFetcher
        val origCache = RouteSignalPrefetch.cacheFallback
        try {
            RouteSignalPrefetch.invalidate()
            RouteSignalPrefetch.detailedFetcher = { _, _, _ -> null }
            RouteSignalPrefetch.cacheFallback = { listOf(cached) }
            val r = route("route-cache")
            RouteSignalPrefetch.warm(scope, r)
            assertEquals(listOf(cached), withTimeout(5_000) { RouteSignalPrefetch.await(r.id) },
                "a transient source failure keeps the usable cached evidence")
            assertEquals(RouteSignalPrefetch.Status.READY_FROM_CACHE, RouteSignalPrefetch.status)
            assertTrue(RouteSignalPrefetch.diagnostics().startsWith("prefetch=cache(1)"), RouteSignalPrefetch.diagnostics())
        } finally {
            RouteSignalPrefetch.detailedFetcher = origDetailed
            RouteSignalPrefetch.cacheFallback = origCache
            RouteSignalPrefetch.invalidate()
            scope.cancel()
        }
    }

    @Test
    fun prefetchDistinguishesFailureNoEvidenceAndPartialEmpty() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val origDetailed = RouteSignalPrefetch.detailedFetcher
        val origCache = RouteSignalPrefetch.cacheFallback
        try {
            RouteSignalPrefetch.cacheFallback = { emptyList() }

            RouteSignalPrefetch.invalidate()
            RouteSignalPrefetch.detailedFetcher = { _, _, _ -> null }
            val failed = route("route-failed")
            RouteSignalPrefetch.warm(scope, failed)
            assertNull(withTimeout(5_000) { RouteSignalPrefetch.await(failed.id) })
            assertEquals(RouteSignalPrefetch.Status.FAILED, RouteSignalPrefetch.status)
            assertTrue(RouteSignalPrefetch.diagnostics().startsWith("prefetch=failed"), RouteSignalPrefetch.diagnostics())
            assertNull(RouteSignalPrefetch.peek(failed.id))

            RouteSignalPrefetch.invalidate()
            RouteSignalPrefetch.detailedFetcher = { _, _, _ -> RouteSignalPrefetch.DetailedResult(emptyList(), complete = true) }
            val empty = route("route-empty")
            RouteSignalPrefetch.warm(scope, empty)
            assertEquals(emptyList(), withTimeout(5_000) { RouteSignalPrefetch.await(empty.id) },
                "an answered empty corridor is evidence, not a failure")
            assertEquals(RouteSignalPrefetch.Status.NO_EVIDENCE, RouteSignalPrefetch.status)
            assertEquals(emptyList(), RouteSignalPrefetch.peek(empty.id))

            RouteSignalPrefetch.invalidate()
            RouteSignalPrefetch.detailedFetcher = { _, _, _ -> RouteSignalPrefetch.DetailedResult(emptyList(), complete = false, exhausted = false) }
            val partial = route("route-partial")
            RouteSignalPrefetch.warm(scope, partial)
            assertNull(withTimeout(5_000) { RouteSignalPrefetch.await(partial.id) },
                "a partial empty answer stays retryable instead of masquerading as complete")
            // E4: an incomplete (partial) answer is PARTIAL — never collapsed into NO_EVIDENCE.
            assertEquals(RouteSignalPrefetch.Status.PARTIAL, RouteSignalPrefetch.status)
            assertNull(RouteSignalPrefetch.peek(partial.id))
        } finally {
            RouteSignalPrefetch.detailedFetcher = origDetailed
            RouteSignalPrefetch.cacheFallback = origCache
            RouteSignalPrefetch.invalidate()
            scope.cancel()
        }
    }
}
