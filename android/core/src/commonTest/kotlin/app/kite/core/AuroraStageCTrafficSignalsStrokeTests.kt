package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Stage C deterministic seams (no device, no network):
 * 1. Traveled-stroke transaction: quantized hold + planner identity across
 *    progress-only ticks, jitter/stop-start, quantum crossings and a
 *    severity-only traffic refresh.
 * 2. Planning signal selection: verified traffic lights only.
 * 3. Congestion paint: full upcoming stroke only, exact tiling, severity
 *    revisions, per-observation expiry, FAILED keeps / NOT_COVERED clears
 *    regional spans without touching provider spans or geometry.
 */
class AuroraStageCTrafficSignalsStrokeTests {
    private fun ll(lat: Double, lng: Double) = LatLng(lat, lng)

    // ---------- 1. Hold quantum + planner transactions ----------

    @Test
    fun quantizedHoldIsStableUnderJitterAndStopStart() {
        val hold = RouteProgressHold(quantumMeters = 5.0)
        val key = "route-A:7"
        assertEquals(100.0, hold.update(key, 100.0, 500.0), 1e-9)
        // Sub-quantum creep and jitter never move the rendered cut.
        for (raw in listOf(101.2, 99.0, 102.0, 104.9, 102.5, 100.1)) {
            assertEquals(100.0, hold.update(key, raw, 500.0), 1e-9, "raw=$raw")
        }
        // Crossing the next quantum (past the 2 m release from the last held value)
        // moves the cut exactly once, to the grid point.
        assertEquals(105.0, hold.update(key, 107.0, 500.0), 1e-9)
        assertEquals(105.0, hold.update(key, 103.0, 500.0), 1e-9, "jitter back does not drag the seam back")
        assertEquals(105.0, hold.update(key, 109.9, 500.0), 1e-9)
        assertEquals(110.0, hold.update(key, 112.0, 500.0), 1e-9)
        // A new route/geometry identity rebases (reroute), reset returns to zero.
        assertEquals(0.0, hold.update("route-B:9", 0.0, 500.0), 1e-9)
        assertEquals(20.0, hold.update("route-B:9", 23.0, 500.0), 1e-9)
        hold.reset()
        assertEquals(0.0, hold.update("route-B:9", 0.0, 500.0), 1e-9)
        // Unquantized default keeps the established exact-hold behaviour.
        val plain = RouteProgressHold()
        assertEquals(102.0, plain.update("k", 102.0, 500.0), 1e-9)
    }

    private fun snapshot(fromMeters: Double, trafficLevel: Int, routeHash: Long, total: Double): List<MapOverlayLine> {
        val doneRev = Geo.sliceRevision(routeHash, 0.0, fromMeters)
        val mainRev = Geo.sliceRevision(routeHash, fromMeters, total)
        val spans = listOf(TrafficSpan(trafficLevel, 50.0, 200.0))
        val intervals = RouteTraffic.intervals(spans, total, fromMeters)
        val spansRev = RouteTraffic.spansRevision(spans)
        val out = mutableListOf(
            MapOverlayLine("casing:route-done", MapOverlayRole.DRIVEN_CASING, doneRev, 6),
            MapOverlayLine("route-done", MapOverlayRole.DRIVEN, doneRev, 6),
            MapOverlayLine("casing:route-main-R", MapOverlayRole.ACTIVE_ROUTE_CASING, mainRev, 8),
            MapOverlayLine("route-main-R", MapOverlayRole.ACTIVE_ROUTE, mainRev, 8),
        )
        intervals.forEachIndexed { idx, interval ->
            out += MapOverlayLine(
                "traffic-$idx", MapOverlayRole.TRAFFIC,
                RouteTraffic.intervalRevision(routeHash, spansRev, interval), 4,
            )
        }
        return out
    }

    private fun renderedOf(lines: List<MapOverlayLine>): List<MapOverlayRendered> =
        MapOverlayPlanner.normalize(lines).map { MapOverlayRendered(it.id, it.revision, it.pointCount) }

    @Test
    fun progressOnlyTicksProduceNoOverlayMutationsBelowQuantum() {
        val hash = 4242L
        val total = 1000.0
        val hold = RouteProgressHold(quantumMeters = 5.0)
        val key = "route-R:$hash"
        val from0 = hold.update(key, 100.0, total)
        val rendered = renderedOf(snapshot(from0, trafficLevel = 2, routeHash = hash, total = total))

        // GPS ticks creeping 100 -> 104.9 m: the held cut (and every revision) is unchanged,
        // so the native transaction is a no-op: no replacement, no reorder, no blink path.
        for (raw in listOf(101.0, 102.3, 103.8, 104.9, 104.0)) {
            val from = hold.update(key, raw, total)
            val plan = MapOverlayPlanner.plan(rendered, snapshot(from, trafficLevel = 2, routeHash = hash, total = total))
            assertTrue(plan.added.isEmpty() && plan.changed.isEmpty() && plan.removed.isEmpty(), "raw=$raw plan=$plan")
            assertFalse(plan.orderChanged)
        }

        // Crossing 105 m replaces exactly the driven/active pair (+casings) and the traffic
        // span whose clipped start moved with the seam — nothing added/removed/reordered.
        val from105 = hold.update(key, 107.0, total)
        assertEquals(105.0, from105, 1e-9)
        val crossing = MapOverlayPlanner.plan(
            rendered, snapshot(from105, trafficLevel = 2, routeHash = hash, total = total),
        )
        assertEquals(
            setOf("casing:route-done", "route-done", "casing:route-main-R", "route-main-R", "traffic-0"),
            crossing.changed.toSet(),
        )
        assertTrue(crossing.added.isEmpty() && crossing.removed.isEmpty())
        assertFalse(crossing.orderChanged, "replacements keep their role slots; no reorder flash")
    }

    @Test
    fun severityOnlyRefreshRepaintsTrafficWithoutTouchingTraveledStroke() {
        val hash = 777L
        val total = 1000.0
        val before = snapshot(200.0, trafficLevel = 1, routeHash = hash, total = total)
        val rendered = renderedOf(before)
        // Same bounds, same count, level 1 -> 3: only the traffic overlay identity changes.
        val plan = MapOverlayPlanner.plan(rendered, snapshot(200.0, trafficLevel = 3, routeHash = hash, total = total))
        assertEquals(listOf("traffic-0"), plan.changed)
        assertFalse(plan.orderChanged)
    }

    // ---------- 2. Planning signal selection ----------

    private fun signal(kind: RoadSignalKind, lat: Double, lng: Double, along: Double? = null) =
        RoadSignal("osm:${kind.key}:$lat:$lng", kind, ll(lat, lng), alongMeters = along)

    @Test
    fun planningLightsShowVerifiedTrafficLightsOnly() {
        val bounds = SignalBounds(49.61, 17.28, 49.58, 17.24)
        val route = listOf(
            signal(RoadSignalKind.TRAFFIC_SIGNALS, 49.595, 17.255, 300.0),
            signal(RoadSignalKind.STOP_SIGN, 49.596, 17.256, 400.0),
            signal(RoadSignalKind.LEVEL_CROSSING, 49.597, 17.257, 500.0),
            signal(RoadSignalKind.TRAFFIC_SIGNALS, 49.599, 17.259, 900.0),
            // On the route but outside the visible bounds: selection still filters by bounds.
            signal(RoadSignalKind.TRAFFIC_SIGNALS, 49.700, 17.400, 5000.0),
        )
        val shown = Signals.planningLights(route, bounds, zoom = 15.0)
        assertEquals(2, shown.signals.size)
        assertTrue(shown.signals.all { it.kind == RoadSignalKind.TRAFFIC_SIGNALS })
        // Planning stays readable at route-overview zoom (whole-route fit), below the
        // guidance floor; below the planning floor nothing shows.
        assertEquals(2, Signals.planningLights(route, bounds, zoom = 11.0).signals.size)
        assertEquals(2, Signals.planningLights(route, bounds, zoom = 12.0).signals.size)
        assertTrue(Signals.planningLights(route, bounds, zoom = 10.9).signals.isEmpty())
        // Route order, not kind/distance order, in planning.
        assertEquals(listOf(300.0, 900.0), Signals.planningLights(route, bounds, zoom = 12.0).signals.map { it.alongMeters })
        // Guidance selection downstream still drops passed objects by kilometrage.
        val guided = Signals.selection(
            route, emptyList(), bounds, zoom = 15.0, traveledMeters = 850.0,
        )
        assertTrue(guided.signals.none { (it.alongMeters ?: 0.0) < 850.0 - Signals.PASSED_TOLERANCE_METERS })
    }

    // ---------- 3. Congestion paint seams ----------

    private fun driveRoute(spans: List<TrafficSpan>, measured: List<MeasuredTrafficSpan> = emptyList()) = Route(
        mode = TravelMode.DRIVE,
        polyline = listOf(ll(49.19, 16.60), ll(49.20, 16.61), ll(49.21, 16.62)),
        distanceMeters = Geo.length(listOf(ll(49.19, 16.60), ll(49.20, 16.61), ll(49.21, 16.62))),
        typicalSeconds = 600.0,
        trafficSeconds = null,
        summary = null,
        maneuvers = mutableListOf(),
        trafficSpans = spans,
        measuredTrafficSpans = measured,
        source = "valhalla",
    )

    @Test
    fun paintPlanTilesRouteExactlyWithTrafficOnlyAheadOfTheSeam() {
        val plan = RouteTraffic.paintPlan(
            1000.0, 200.0,
            listOf(RouteTrafficInterval(1, 300.0, 500.0), RouteTrafficInterval(2, 700.0, 900.0)),
        )
        assertEquals(
            listOf(
                RoutePaintKind.DONE, RoutePaintKind.BLUE, RoutePaintKind.TRAFFIC,
                RoutePaintKind.BLUE, RoutePaintKind.TRAFFIC, RoutePaintKind.BLUE,
            ),
            plan.map { it.kind },
        )
        assertEquals(1000.0, plan.sumOf { it.endMeters - it.startMeters }, 1e-9, "no gap, no overlap, no seam")
        assertEquals(200.0, plan.first().endMeters, 1e-9)
        assertEquals(300.0, plan[2].startMeters, 1e-9)
        assertEquals(2, plan[4].level)
    }

    @Test
    fun severityOnlyRefreshChangesPaintIdentityNotBounds() {
        val slow = driveRoute(listOf(TrafficSpan(1, 300.0, 200.0)))
        val heavy = driveRoute(listOf(TrafficSpan(3, 300.0, 200.0)))
        val a = RouteTraffic.intervals(slow, 0.0)
        val b = RouteTraffic.intervals(heavy, 0.0)
        assertEquals(a.map { it.startMeters to it.endMeters }, b.map { it.startMeters to it.endMeters })
        assertNotEquals(a.single().level, b.single().level)
        assertNotEquals(RouteTraffic.paintKey(slow, 0.0, true), RouteTraffic.paintKey(heavy, 0.0, true))
        assertNotEquals(
            RouteTraffic.intervalRevision(9L, RouteTraffic.spansRevision(slow.effectiveTrafficSpans), a.single()),
            RouteTraffic.intervalRevision(9L, RouteTraffic.spansRevision(heavy.effectiveTrafficSpans), b.single()),
        )
        // Geometry and steps are never part of a flow refresh.
        assertEquals(slow.polyline, heavy.polyline)
    }

    @Test
    fun failedRefreshKeepsSpansNotCoveredClearsRegionalOnlyAndExpiryIsPerObservation() {
        val now = 1_800_000_000_000L
        val fresh = MeasuredTrafficSpan(TrafficSpan(2, 100.0, 200.0), now - 60_000L)
        val stale = MeasuredTrafficSpan(TrafficSpan(3, 400.0, 100.0), now - BrnoWazeFlow.maxObservationAgeMs - 1L)
        val provider = listOf(TrafficSpan(1, 600.0, 150.0))
        val route = driveRoute(provider, listOf(fresh, stale))

        val failed = TrafficFlowRoute.apply(
            route, TrafficFlowFetch(BrnoWazeFlow.source, state = TrafficFlowFetchState.FAILED), now,
        )
        assertEquals(listOf(fresh), failed.measuredTrafficSpans, "failed refresh keeps still-fresh spans, drops the expired one")
        assertEquals(provider, failed.trafficSpans, "provider spans untouched")
        assertEquals(route.polyline, failed.polyline, "geometry untouched")

        val notCovered = TrafficFlowRoute.apply(
            route, TrafficFlowFetch(BrnoWazeFlow.source, state = TrafficFlowFetchState.NOT_COVERED), now,
        )
        assertTrue(notCovered.measuredTrafficSpans.isEmpty(), "outside coverage the regional layer honestly clears")
        assertEquals(provider, notCovered.trafficSpans, "provider-native spans survive the regional clear")
        assertEquals(route.polyline, notCovered.polyline)

        // Traffic OFF / empty intervals: Apple native fallback decision stays honest.
        assertTrue(RouteTraffic.useNativeAppleTraffic(trafficOn = true, navigating = true, intervals = emptyList()))
        assertFalse(RouteTraffic.useNativeAppleTraffic(trafficOn = false, navigating = true, intervals = emptyList()))
    }
}
