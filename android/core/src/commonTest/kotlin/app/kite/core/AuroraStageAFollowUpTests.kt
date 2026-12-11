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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage A follow-up regressions (review at 9344ef9):
 * - a 1000 km generation must ask a bounded batch of windows, never hundreds;
 * - coverage rolls forward with progress, coalesced, each window once;
 * - antimeridian windows never produce a near-worldwide bbox;
 * - HTTP-200 remark/partial answers are never treated as complete;
 * - real captured STOP and level-crossing positives (Olomouc, below) are accepted
 *   on their own road in their own direction only.
 */
class AuroraStageAFollowUpTests {
    private fun ll(lat: Double, lng: Double) = LatLng(lat, lng)
    private fun b(s: String) = s.encodeToByteArray()

    @Test
    fun longRouteGenerationAsksOnlyABoundedBatch() {
        // ~990 km of route: 100 points, 0.09 degrees of latitude apart.
        val route = (0 until 100).map { ll(10.0 + it * 0.09, 17.2500) }
        val total = Geo.length(route)
        assertTrue(total > 900_000.0, "fixture is a ~1000 km route: $total")
        assertTrue(Overpass.signalWindows(route).size >= 190,
            "the route has hundreds of windows in total, so the batch bound matters")

        val first = Overpass.signalBatchWindows(route, 0.0)
        assertEquals(Overpass.SIGNAL_BATCH_WINDOWS, first.size)
        assertEquals(listOf(0.0, 5000.0, 10000.0, 15000.0), first.map { it.first })

        val mid = Overpass.signalBatchWindows(route, 500_000.0)
        assertEquals(4, mid.size)
        assertTrue(mid.all { it.first >= 499_999.0 })
        assertTrue(mid.last().first + Geo.length(mid.last().second) <= 520_001.0,
            "one batch covers at most ~20 km beyond its start, never the rest of the route")

        val zero = Overpass.signalBatchWindows(route, 0.0, maxWindows = 0)
        assertTrue(zero.isEmpty(), "a zero budget asks nothing")
    }

    @Test
    fun wrappedWindowsStaySmallEdgeBoxesNeverWorldwide() {
        val route = listOf(
            ll(49.0, 179.90), ll(49.01, 179.99), ll(49.02, -179.99), ll(49.03, -179.90),
        )
        val windows = Overpass.signalWindows(route)
        assertTrue(windows.isNotEmpty())
        for ((_, slice) in windows) {
            val span = slice.maxOf { it.lng } - slice.minOf { it.lng }
            assertTrue(span < 1.0, "window slice spans $span degrees of longitude")
            for (box in Overpass.signalWindowBoxes(slice)) {
                assertTrue(box.east - box.west < 1.0, "query box spans ${box.east - box.west} degrees")
            }
        }
        assertEquals(route.last(), windows.last().second.last())
        assertTrue(windows.zipWithNext().all { (a, b) -> b.first > a.first })

        // A slice hard against the antimeridian splits its pad across the edge.
        val edge = Overpass.signalWindowBoxes(listOf(ll(49.0, 179.9995), ll(49.005, 179.9995)))
        assertEquals(2, edge.size)
        assertTrue(edge.any { it.east == 180.0 })
        assertTrue(edge.any { it.west == -180.0 })
        assertTrue(edge.all { it.east - it.west < 0.01 })

        val normal = Overpass.signalWindowBoxes(listOf(ll(49.0, 17.25), ll(49.01, 17.26)))
        assertEquals(1, normal.size)
        assertTrue(normal[0].east - normal[0].west < 0.02)
    }

    @Test
    fun remarkBearingAnswersAreNeverCompleteWindows() {
        val clean = """{"elements":[{"type":"node","id":1,"lat":49.59,"lon":17.25,"tags":{"highway":"traffic_signals"}}]}"""
        assertTrue(Overpass.windowAnswered(b(clean)))
        assertFalse(Overpass.hasRemark(b(clean)))

        // Partial data riding an HTTP-200 remark: elements present, still not complete.
        val partial = """{"remark":"runtime error: Query timed out","elements":[{"type":"node","id":1,"lat":49.59,"lon":17.25}]}"""
        assertFalse(Overpass.windowAnswered(b(partial)))
        assertTrue(Overpass.hasRemark(b(partial)))
        assertTrue(Overpass.timedOut(b(partial)))

        val otherRemark = """{"remark":"Query ran out of time and was terminated","elements":[]}"""
        assertFalse(Overpass.windowAnswered(b(otherRemark)),
            "remark wording the timeout substring check misses still cannot count as answered")

        assertFalse(Overpass.windowAnswered(b("<html>db error</html>")))
        assertFalse(Overpass.windowAnswered(null))
        assertFalse(Overpass.windowAnswered(b("{}")))
    }

    /**
     * Real STOP capture: OSM node 13464169761 (49.5979736, 17.267987), tags
     * highway=stop + direction=backward, on Sokolovská way 577282463 (Olomouc),
     * fetched live via Overpass on 2026-12-11. Travelling the way in its node
     * order (north-west, bearing ~340 at the node) the backward STOP governs the
     * opposite approach and is rejected; travelling reversed it is ours.
     * Way points below are the captured way geometry (11 nodes).
     */
    @Test
    fun realCapturedBackwardStopAppliesOnlyReversed() {
        val wayOrder = listOf(
            ll(49.5977720, 17.2681055), ll(49.5978500, 17.2680648), ll(49.5978808, 17.2680442),
            ll(49.5979259, 17.2680153), ll(49.5979455, 17.2680030), ll(49.5979736, 17.2679870),
            ll(49.5980419, 17.2679482), ll(49.5982117, 17.2678523), ll(49.5983480, 17.2677766),
            ll(49.5987646, 17.2675378), ll(49.5989742, 17.2674172),
        )
        val stop = Overpass.SignalNode(
            13464169761, ll(49.5979736, 17.2679870), RoadSignalKind.STOP_SIGN, directionTag = "backward",
        )
        val bearings = mapOf(13464169761L to listOf(339.8))
        val ways = mapOf(13464169761L to listOf(wayOrder))
        assertTrue(Overpass.signalsOnRoute(listOf(stop), wayOrder, bearings, ways).isEmpty(),
            "way-order travel: a backward STOP is the opposite approach")
        assertEquals(
            listOf("osm:node:13464169761"),
            Overpass.signalsOnRoute(listOf(stop), wayOrder.reversed(), bearings, ways).map { it.id },
            "reversed travel along the same real way: the STOP governs us",
        )
    }

    /**
     * Real level-crossing capture: OSM nodes 12471834144 (49.5981812, 17.271427) and
     * 12471834145 (49.598131, 17.2714666), railway=level_crossing, traversed by the
     * service/driveway way 1135788417 in Olomouc (captured live via Overpass
     * window query, 2026-12-11). Driving the driveway itself accepts both;
     * the parallel rail-side geometry must not borrow them.
     */
    @Test
    fun realCapturedLevelCrossingsOnTheirOwnRoadAreAccepted() {
        val driveway = listOf(
            ll(49.5983450, 17.2709483), ll(49.5984211, 17.2712406), ll(49.5982804, 17.2713191),
            ll(49.5982105, 17.2714039), ll(49.5981812, 17.2714270), ll(49.5981310, 17.2714666),
            ll(49.5981226, 17.2714732), ll(49.5978770, 17.2716226),
        )
        val crossings = listOf(
            Overpass.SignalNode(12471834144, ll(49.5981812, 17.2714270), RoadSignalKind.LEVEL_CROSSING),
            Overpass.SignalNode(12471834145, ll(49.5981310, 17.2714666), RoadSignalKind.LEVEL_CROSSING),
        )
        val ways = crossings.associate { it.id to listOf(driveway) }
        val found = Overpass.signalsOnRoute(crossings, driveway, wayLines = ways)
        assertEquals(
            setOf("osm:node:12471834144", "osm:node:12471834145"),
            found.map { it.id }.toSet(),
            "crossings on the traversed driveway are real positives",
        )
        // Same crossings beside a parallel road 25 m south: not ours.
        val parallel = driveway.map { ll(it.lat - 0.00025, it.lng) }
        val railWays = crossings.associate { it.id to listOf(driveway) }
        assertTrue(
            Overpass.signalsOnRoute(crossings, parallel, wayLines = railWays).isEmpty(),
            "from the parallel road the crossing's own way no longer runs along us",
        )
    }

    private fun longRoute(id: String): Route {
        val line = (0..20).map { ll(49.59 + it * 0.05, 17.2500) }
        return Route(
            mode = TravelMode.DRIVE,
            polyline = line,
            distanceMeters = Geo.length(line),
            typicalSeconds = 7200.0,
            trafficSeconds = null,
            summary = null,
            maneuvers = mutableListOf(),
            source = "osm",
            id = id,
        )
    }

    private fun light(id: String, along: Double) = RoadSignal(
        id = id, kind = RoadSignalKind.TRAFFIC_SIGNALS,
        location = ll(49.595, 17.255), alongMeters = along,
    )

    @Test
    fun coverageRollsForwardWithProgressEachWindowOnce() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val calls = mutableListOf<Double>()
        val origDetailed = RouteSignalPrefetch.detailedFetcher
        val origCache = RouteSignalPrefetch.cacheFallback
        try {
            RouteSignalPrefetch.invalidate()
            RouteSignalPrefetch.cacheFallback = { emptyList() }
            RouteSignalPrefetch.detailedFetcher = { route, from, _ ->
                calls += from
                val total = Geo.length(route.polyline)
                val covered = minOf(from + 2000.0, total)
                RouteSignalPrefetch.DetailedResult(
                    signals = listOf(light("osm:node:${from.toInt()}", from + 1000.0)),
                    complete = true,
                    exhausted = covered >= total - 1.0,
                    coveredUntilMeters = covered,
                    totalMeters = total,
                )
            }
            val r = longRoute("route-roll")
            RouteSignalPrefetch.warm(scope, r)
            val initial = withTimeout(5_000) { RouteSignalPrefetch.await(r.id) }
            assertEquals(4, initial?.size, "initial generation covers ~8 km in 2 km batches: $calls")
            assertEquals(listOf(0.0, 2000.0, 4000.0, 6000.0), calls.toList())
            assertTrue(RouteSignalPrefetch.diagnostics().contains("covered=8000"), RouteSignalPrefetch.diagnostics())

            // Progress advanced to 50 km: coverage rolls to ~58 km, each batch once.
            RouteSignalPrefetch.extend(scope, r, nearMeters = 50_000.0)
            withTimeout(5_000) { RouteSignalPrefetch.await(r.id) }
            assertEquals((0..28).map { it * 2000.0 }, calls.toList(),
                "batches are strictly sequential from coveredUntil, none repeated: $calls")
            assertTrue(RouteSignalPrefetch.diagnostics().contains("covered=58000"), RouteSignalPrefetch.diagnostics())

            // Same progress again: already covered, asks nothing.
            val before = calls.size
            RouteSignalPrefetch.extend(scope, r, nearMeters = 50_000.0)
            delay(50)
            assertEquals(before, calls.size)
        } finally {
            RouteSignalPrefetch.detailedFetcher = origDetailed
            RouteSignalPrefetch.cacheFallback = origCache
            RouteSignalPrefetch.invalidate()
            scope.cancel()
        }
    }

    @Test
    fun extendCoalescesWhileBatchesRunAndBacksOffAfterFailure() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val origDetailed = RouteSignalPrefetch.detailedFetcher
        val origCache = RouteSignalPrefetch.cacheFallback
        try {
            RouteSignalPrefetch.invalidate()
            RouteSignalPrefetch.cacheFallback = { emptyList() }
            RouteSignalPrefetch.detailedFetcher = { route, from, _ ->
                calls++
                if (from == 0.0) gate.await()
                val total = Geo.length(route.polyline)
                val covered = minOf(from + 2000.0, total)
                RouteSignalPrefetch.DetailedResult(
                    signals = listOf(light("osm:node:${from.toInt()}", from + 1000.0)),
                    complete = true,
                    exhausted = covered >= total - 1.0,
                    coveredUntilMeters = covered,
                    totalMeters = total,
                )
            }
            val r = longRoute("route-coalesce")
            RouteSignalPrefetch.warm(scope, r)
            // Two progress pushes while the first batch is gated: coalesced into the
            // running generation's horizon, never parallel duplicate jobs.
            RouteSignalPrefetch.extend(scope, r, nearMeters = 90_000.0)
            RouteSignalPrefetch.extend(scope, r, nearMeters = 90_000.0)
            gate.complete(Unit)
            val got = withTimeout(5_000) { RouteSignalPrefetch.await(r.id) }
            assertEquals(49, got?.size, "coverage honoured the coalesced horizon (90 km progress + 8 km lookahead)")
            assertEquals(49, calls, "one 2 km batch per window up to the horizon, none duplicated")

            // Failure backoff: a dead source is retried only after progress moves on.
            RouteSignalPrefetch.invalidate()
            var failCalls = 0
            RouteSignalPrefetch.detailedFetcher = { _, _, _ -> failCalls++; null }
            val f = longRoute("route-backoff")
            RouteSignalPrefetch.warm(scope, f)
            assertNull(withTimeout(5_000) { RouteSignalPrefetch.await(f.id) })
            assertEquals(RouteSignalPrefetch.Status.FAILED, RouteSignalPrefetch.status)
            val afterWarm = failCalls
            RouteSignalPrefetch.extend(scope, f, nearMeters = 0.0)
            delay(50)
            assertEquals(afterWarm, failCalls, "same progress position must not re-ask a failed batch")
            RouteSignalPrefetch.extend(scope, f, nearMeters = 600.0)
            withTimeout(5_000) { RouteSignalPrefetch.await(f.id) }
            assertEquals(afterWarm + 1, failCalls, "progress past the backoff retries exactly once")
        } finally {
            RouteSignalPrefetch.detailedFetcher = origDetailed
            RouteSignalPrefetch.cacheFallback = origCache
            RouteSignalPrefetch.invalidate()
            scope.cancel()
        }
    }
}
