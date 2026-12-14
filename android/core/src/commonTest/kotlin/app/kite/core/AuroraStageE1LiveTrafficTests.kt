package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage E-1 (E1 only): the full live-traffic trace — real observation -> directed match
 * -> accepted route revision -> 4-tier severity + casing on both renderer contracts
 * (MapOverlayPlanner for Apple Maps, paintKey for MapLibre) — plus stale/out-of-order
 * reconciliation, expiry, moving grey prefix, and honest coverage states.
 */
class AuroraStageE1LiveTrafficTests {
    private val now = 1_800_000_000_000L
    private val corridor = listOf(LatLng(49.5900, 17.2500), LatLng(49.6000, 17.2500))
    private val corridorCum = Geo.cumulative(corridor)
    private val corridorTotal = corridorCum.last()

    private fun route(
        spans: List<TrafficSpan> = emptyList(),
        measured: List<MeasuredTrafficSpan> = emptyList(),
        line: List<LatLng> = corridor,
        typical: Double = 600.0,
        trafficSeconds: Double? = null,
        attribution: String? = null,
    ) = Route(
        mode = TravelMode.DRIVE, polyline = line, distanceMeters = Geo.length(line),
        typicalSeconds = typical, trafficSeconds = trafficSeconds, summary = "test",
        maneuvers = mutableListOf(), trafficSpans = spans, measuredTrafficSpans = measured,
        source = "google", trafficAttribution = attribution,
    )

    private fun segment(
        start: Double, end: Double, level: Int, observedAt: Long,
        lineToMatch: List<LatLng> = corridor,
    ): TrafficFlowSegment {
        val cum = Geo.cumulative(lineToMatch)
        val piece = Geo.slice(lineToMatch, start, end, cum)
        return TrafficFlowSegment(
            id = "seg-$start-$level", line = piece,
            bearingDegrees = Geo.bearing(piece.first(), piece.last()),
            level = level, observedAtMillis = observedAt, confidence = 0.9,
        )
    }

    // ---- Tier derivation + palette ----

    @Test
    fun levelForDerivesFourTiersAndPreservesFrozenBoundaries() {
        // Frozen contract (H.1): these three ratios keep their established tiers.
        assertEquals(3, TrafficFlowMatcher.levelFor(speedKmh = 10.0, freeFlowKmh = 80.0))
        assertEquals(2, TrafficFlowMatcher.levelFor(speedKmh = 30.0, freeFlowKmh = 80.0))
        assertEquals(1, TrafficFlowMatcher.levelFor(speedKmh = 50.0, freeFlowKmh = 80.0))
        assertEquals(null, TrafficFlowMatcher.levelFor(speedKmh = 75.0, freeFlowKmh = 80.0))
        // E1 tier 4: below 10% of free flow is near-standstill.
        assertEquals(4, TrafficFlowMatcher.levelFor(speedKmh = 5.0, freeFlowKmh = 80.0))
        assertEquals(4, TrafficFlowMatcher.levelFor(speedKmh = 7.0, freeFlowKmh = 80.0))
        assertEquals(3, TrafficFlowMatcher.levelFor(speedKmh = 9.0, freeFlowKmh = 80.0))
        assertEquals(4, BrnoWazeFlow.severity(5))
        assertEquals(3, BrnoWazeFlow.severity(4), "frozen Brno mapping: Waze 4 stays tier 3")
    }

    @Test
    fun fourTierPaletteIsDistinctAndCasingRanksBelowTrafficAboveBase() {
        val colors = (1..4).map { RouteTraffic.colorHex(it) }
        assertEquals(listOf(0xFACC15L, 0xF97316L, 0xEF4444L, 0x991B1BL), colors)
        assertEquals(4, colors.distinct().size)
        assertEquals(MapOverlayRole.TRAFFIC_CASING, MapOverlayPlanner.roleOf("casing:traffic-100.0-300.0"))
        assertEquals(39, MapOverlayRole.TRAFFIC_CASING.rank)
        assertTrue(MapOverlayRole.ACTIVE_ROUTE.rank < MapOverlayRole.TRAFFIC_CASING.rank)
        assertTrue(MapOverlayRole.TRAFFIC_CASING.rank < MapOverlayRole.TRAFFIC.rank)
        // Normalize: casing lands directly under its core, both above the cyan base route.
        val ordered = MapOverlayPlanner.normalize(
            listOf(
                MapOverlayLine("traffic-100.0-300.0", MapOverlayRole.TRAFFIC, revision = 5L, pointCount = 6),
                MapOverlayLine("route-main-A", MapOverlayRole.ACTIVE_ROUTE, revision = 5L, pointCount = 9),
                MapOverlayLine("casing:traffic-100.0-300.0", MapOverlayRole.TRAFFIC_CASING, revision = 5L, pointCount = 6),
            )
        )
        assertEquals(
            listOf("route-main-A", "casing:traffic-100.0-300.0", "traffic-100.0-300.0"),
            ordered.map { it.id },
        )
        assertTrue(MapOverlayPlanner.hasValidOrder(ordered))
    }

    // ---- Same geometry, changed traffic revision: repaint without any GPS move ----

    @Test
    fun severityOnlyChangeOnSameGeometryRepaintsBothEnginesWithoutProgress() {
        val before = route(spans = listOf(TrafficSpan(2, 100.0, 200.0)))
        val after = before.copy(trafficSpans = listOf(TrafficSpan(4, 100.0, 200.0)))
        assertEquals(before.id, after.id, "fixture: same route identity, same geometry")
        // MapLibre: paintKey changes at the SAME traveled distance (no GPS move needed).
        assertNotEquals(
            RouteTraffic.paintKey(before, 0.0, trafficOn = true),
            RouteTraffic.paintKey(after, 0.0, trafficOn = true),
        )
        assertEquals(
            RouteTraffic.paintKey(before, 0.0, trafficOn = true),
            RouteTraffic.paintKey(before, 0.0, trafficOn = true),
            "unchanged traffic keeps a stable key (no rebuild churn)",
        )
        // Apple: interval revision changes (paint) while geometry-only revision is identical,
        // which is exactly the in-place repaint condition in AppleMapHost.
        val hash = Geo.revision(corridor)
        val iBefore = RouteTraffic.intervals(before).single()
        val iAfter = RouteTraffic.intervals(after).single()
        assertEquals(Geo.sliceRevision(hash, 100.0, 300.0), Geo.sliceRevision(hash, 100.0, 300.0))
        assertEquals(iBefore.startMeters, iAfter.startMeters, 1e-9)
        assertNotEquals(
            RouteTraffic.intervalRevision(hash, RouteTraffic.spansRevision(before.trafficSpans), iBefore),
            RouteTraffic.intervalRevision(hash, RouteTraffic.spansRevision(after.trafficSpans), iAfter),
        )
        // Planner contract: same ids/geometry, changed revision = changed, nothing added/removed.
        val rendered = listOf(
            MapOverlayRendered("casing:traffic-100.0-300.0", 9L, 6),
            MapOverlayRendered("traffic-100.0-300.0", 9L, 6),
        )
        val incoming = listOf(
            MapOverlayLine("casing:traffic-100.0-300.0", MapOverlayRole.TRAFFIC_CASING, revision = 10L, pointCount = 6),
            MapOverlayLine("traffic-100.0-300.0", MapOverlayRole.TRAFFIC, revision = 10L, pointCount = 6),
        )
        val plan = MapOverlayPlanner.plan(rendered, incoming)
        assertEquals(listOf("casing:traffic-100.0-300.0", "traffic-100.0-300.0"), plan.changed)
        assertTrue(plan.added.isEmpty() && plan.removed.isEmpty())
        assertFalse(plan.orderChanged)
    }

    // ---- Moving grey prefix ----

    @Test
    fun movingGreyPrefixClipsTrafficAndTilesWithoutOverlap() {
        val spans = listOf(TrafficSpan(3, 100.0, 600.0), TrafficSpan(1, 800.0, 200.0))
        val hold = RouteProgressHold(quantumMeters = 5.0)
        val key = "route:${Geo.revision(corridor)}"
        var from = hold.update(key, 0.0, corridorTotal)
        val plan0 = RouteTraffic.paintPlan(corridorTotal, from, RouteTraffic.intervals(spans, corridorTotal, from))
        assertTrue(plan0.none { it.kind == RoutePaintKind.DONE })
        // Drive into the jam: the grey prefix advances atomically, traffic starts at the cut.
        from = hold.update(key, 450.0, corridorTotal)
        val intervals = RouteTraffic.intervals(spans, corridorTotal, from)
        assertTrue(intervals.all { it.startMeters >= from - 1e-9 }, "no traffic behind the puck: $intervals")
        val plan = RouteTraffic.paintPlan(corridorTotal, from, intervals)
        assertEquals(RoutePaintKind.DONE, plan.first().kind)
        assertEquals(from, plan.first().endMeters, 1e-9)
        for (i in 1 until plan.size) assertEquals(plan[i - 1].endMeters, plan[i].startMeters, 1e-9, "paint tiles without gap/overlap")
        assertEquals(corridorTotal, plan.last().endMeters, 1e-9)
        // Past the jam entirely: congestion clears, base cyan resumes after the grey prefix.
        val past = hold.update(key, 1100.0, corridorTotal)
        val cleared = RouteTraffic.intervals(spans, corridorTotal, past)
        assertTrue(cleared.isEmpty())
        val planPast = RouteTraffic.paintPlan(corridorTotal, past, cleared)
        assertEquals(listOf(RoutePaintKind.DONE, RoutePaintKind.BLUE), planPast.map { it.kind })
    }

    // ---- Directional matching: opposite, parallel, branch isolation ----

    @Test
    fun oppositeAndParallelFrontageAreRejectedAndBranchesStayIsolated() {
        val line = Geo.slice(corridor, 100.0, 600.0, corridorCum)
        val bearing = Geo.bearing(line.first(), line.last())
        val opposite = segment(100.0, 600.0, level = 3, observedAt = now - 60_000L)
            .copy(line = line.map { Geo.destination(it, bearing = 90.0, meters = 8.0) }.reversed(), bearingDegrees = bearing + 180.0)
        assertTrue(TrafficFlowMatcher.match(corridor, listOf(opposite), now).isEmpty(), "opposite carriageway")
        val frontage = segment(100.0, 600.0, level = 3, observedAt = now - 60_000L)
            .copy(line = line.map { Geo.destination(it, bearing = 90.0, meters = 16.0) })
        assertTrue(TrafficFlowMatcher.match(corridor, listOf(frontage), now).isEmpty(), "parallel frontage street")

        // Overlapping alternatives: a jam on the north branch matches only the route that
        // follows it; the south alternative sharing the corridor start stays clean, while
        // a shared-corridor jam matches both geometries independently.
        // Both alternatives share the meridian corridor first, then diverge east/west
        // and rejoin at the corridor end — a shared start, distinct branches.
        val sharedMid = LatLng(49.596, 17.250)
        val northBranch = listOf(
            corridor.first(), sharedMid, LatLng(49.60, 17.258), corridor.last(),
        )
        val southBranch = listOf(
            corridor.first(), sharedMid, LatLng(49.60, 17.242), corridor.last(),
        )
        val onNorth = Geo.slice(northBranch, 750.0, 1150.0, Geo.cumulative(northBranch))
        val seg = TrafficFlowSegment(
            id = "branch-jam", line = onNorth,
            bearingDegrees = Geo.bearing(onNorth.first(), onNorth.last()),
            level = 4, observedAtMillis = now - 30_000L, confidence = 0.9,
        )
        assertTrue(TrafficFlowMatcher.match(northBranch, listOf(seg), now).isNotEmpty(), "branch jam matches its own route")
        assertTrue(
            TrafficFlowMatcher.match(southBranch, listOf(seg), now).isEmpty(),
            "branch jam must not bleed onto the parallel alternative",
        )
        val shared = segment(150.0, 450.0, level = 2, observedAt = now - 30_000L)
        assertTrue(TrafficFlowMatcher.match(northBranch, listOf(shared), now).isNotEmpty())
        assertTrue(TrafficFlowMatcher.match(southBranch, listOf(shared), now).isNotEmpty())
    }

    // ---- Split / merge / clear ----

    @Test
    fun intervalsSplitBySeverityMergeAdjacentsAndClear() {
        val split = RouteTraffic.intervals(
            listOf(TrafficSpan(1, 100.0, 500.0), TrafficSpan(4, 250.0, 100.0), TrafficSpan(2, 300.0, 80.0)),
            corridorTotal,
        )
        assertEquals(listOf(1, 4, 2, 1), split.map { it.level }, "higher severity wins each overlap window")
        val merged = RouteTraffic.intervals(
            listOf(TrafficSpan(2, 100.0, 100.0), TrafficSpan(2, 200.0, 100.0), TrafficSpan(3, 400.0, 50.0)),
            corridorTotal,
        )
        assertEquals(listOf(2, 3), merged.map { it.level })
        assertEquals(100.0, merged.first().startMeters, 1e-9)
        assertEquals(300.0, merged.first().endMeters, 1e-9)
        assertTrue(RouteTraffic.intervals(emptyList(), corridorTotal).isEmpty(), "cleared congestion paints nothing")
        assertTrue(
            RouteTraffic.intervals(listOf(TrafficSpan(4, 100.0, 100.0)), corridorTotal, traveledMeters = 500.0).isEmpty(),
            "traffic entirely behind the puck is gone",
        )
        // Level 4 survives slicing intact (never clamped back to 3).
        assertEquals(4, RouteTraffic.intervals(listOf(TrafficSpan(4, 10.0, 50.0)), corridorTotal).single().level)
    }

    // ---- Out-of-order / stale / expiry / late-trip rejection ----

    @Test
    fun olderFetchNeverOverwritesFresherRegionalSpans() {
        val corridorRoute = route(
            measured = listOf(
                MeasuredTrafficSpan(TrafficSpan(2, 100.0, 200.0), observedAtMillis = now - 1_000L),
            ),
            attribution = BrnoWazeFlow.attribution,
        )
        val older = segment(100.0, 300.0, level = 4, observedAt = now - 120_000L)
        val fetch = TrafficFlowFetch(BrnoWazeFlow.source, segments = listOf(older), state = TrafficFlowFetchState.OK)
        val applied = TrafficFlowRoute.apply(corridorRoute, fetch, now)
        val regional = applied.measuredTrafficSpans.filterNot { it.fromDirections }
        assertEquals(1, regional.size)
        assertEquals(2, regional.single().span.level, "fresher level-2 span survives the older level-4 fetch")
        assertEquals(now - 1_000L, regional.single().observedAtMillis)
        // A fresher fetch DOES replace overlapping evidence.
        val fresher = segment(100.0, 300.0, level = 4, observedAt = now - 500L)
        val replaced = TrafficFlowRoute.apply(
            corridorRoute,
            TrafficFlowFetch(BrnoWazeFlow.source, segments = listOf(fresher), state = TrafficFlowFetchState.OK),
            now,
        )
        assertEquals(4, replaced.measuredTrafficSpans.single().span.level)
        // A successful empty answer still clears the regional layer (existing contract).
        val cleared = TrafficFlowRoute.apply(
            corridorRoute,
            TrafficFlowFetch(BrnoWazeFlow.source, state = TrafficFlowFetchState.EMPTY),
            now,
        )
        assertTrue(cleared.measuredTrafficSpans.isEmpty())
    }

    @Test
    fun olderDirectionsAnswerNeverOverwritesFresherGlobalSpans() {
        val withGlobal = route(
            measured = listOf(
                MeasuredTrafficSpan(TrafficSpan(2, 100.0, 200.0), observedAtMillis = now - 1_000L, fromDirections = true),
            ),
            attribution = "Google Maps",
        )
        val olderLinks = listOf(segment(100.0, 300.0, level = 4, observedAt = now - 120_000L))
        val combined = TrafficFlowRoute.combine(
            withGlobal,
            TrafficFlowFetch(BrnoWazeFlow.source, state = TrafficFlowFetchState.EMPTY),
            olderLinks,
            now,
        )
        val global = combined.measuredTrafficSpans.filter { it.fromDirections }
        assertEquals(1, global.size)
        assertEquals(2, global.single().span.level, "older directions answer must not overwrite fresher spans")
    }

    @Test
    fun expiryClearsToNeutralAndCoverageReportsStaleThenUnavailable() {
        val staleRoute = route(
            measured = listOf(
                MeasuredTrafficSpan(TrafficSpan(3, 100.0, 200.0), observedAtMillis = now - 10 * 60_000L),
            ),
            attribution = BrnoWazeFlow.attribution,
        )
        val staleCoverage = RouteTraffic.coverage(staleRoute, fetch = null, nowMillis = now)
        assertEquals(TrafficCoverageStatus.STALE, staleCoverage.status)
        assertEquals(1, staleCoverage.intervalCount)
        assertEquals(now - 10 * 60_000L, staleCoverage.newestObservedAtMs)
        val expired = TrafficFlowRoute.expire(staleRoute, now)
        assertTrue(expired.measuredTrafficSpans.isEmpty())
        assertEquals(null, expired.trafficAttribution)
        assertTrue(RouteTraffic.intervals(expired).isEmpty(), "expired congestion paints neutral base only")
        val after = RouteTraffic.coverage(
            expired,
            fetch = TrafficFlowFetch(BrnoWazeFlow.source, state = TrafficFlowFetchState.FAILED),
            nowMillis = now,
        )
        assertEquals(TrafficCoverageStatus.UNAVAILABLE, after.status)
    }

    @Test
    fun lateDataForAPreviousTripDoesNotPaintOntoTheNewRoute() {
        // Segments measured on the old trip's corridor are off-route for the new route:
        // the matcher rejects them, so nothing paints on the new geometry.
        val oldCorridor = corridor
        val newRouteLine = listOf(LatLng(48.20, 16.37), LatLng(48.21, 16.38))
        val lateSegments = listOf(segment(100.0, 500.0, level = 4, observedAt = now - 5_000L, lineToMatch = oldCorridor))
        val applied = TrafficFlowRoute.apply(
            route(line = newRouteLine),
            TrafficFlowFetch(BrnoWazeFlow.source, segments = lateSegments, state = TrafficFlowFetchState.OK),
            now,
        )
        assertTrue(applied.measuredTrafficSpans.isEmpty(), "previous-trip segments must not paint the new route")
        // Route replacement changes the geometry revision and the active overlay identity.
        assertNotEquals(Geo.revision(oldCorridor), Geo.revision(newRouteLine))
        val active = MapOverlayPlanner.normalize(
            listOf(
                MapOverlayLine("route-main-old", MapOverlayRole.ACTIVE_ROUTE, revision = 9L, pointCount = 5),
                MapOverlayLine("route-main-new", MapOverlayRole.ACTIVE_ROUTE, revision = 3L, pointCount = 5),
            )
        )
        // With equal claimants the planner keeps the highest revision only — one active route.
        assertEquals(1, active.count { it.role == MapOverlayRole.ACTIVE_ROUTE })
    }

    // ---- Coverage states + ETA honesty ----

    @Test
    fun coverageStatesDeriveStrictlyFromRealObservations() {
        val fresh = listOf(MeasuredTrafficSpan(TrafficSpan(3, 100.0, 200.0), observedAtMillis = now - 1_000L))
        val congested = RouteTraffic.coverage(route(measured = fresh, attribution = "src"), null, now)
        assertEquals(TrafficCoverageStatus.LIVE_CONGESTED, congested.status)
        assertEquals("src", congested.attribution)
        assertEquals(now - 1_000L, congested.newestObservedAtMs)
        assertEquals(1, congested.intervalCount)

        val mixed = fresh + MeasuredTrafficSpan(TrafficSpan(1, 500.0, 100.0), observedAtMillis = now - 10 * 60_000L)
        assertEquals(
            TrafficCoverageStatus.PARTIAL,
            RouteTraffic.coverage(route(measured = mixed), null, now).status,
        )
        assertEquals(
            TrafficCoverageStatus.DISABLED,
            RouteTraffic.coverage(route(measured = fresh), null, now, trafficOn = false).status,
        )
        val clear = RouteTraffic.coverage(
            route(),
            TrafficFlowFetch(BrnoWazeFlow.source, state = TrafficFlowFetchState.OK),
            now,
        )
        assertEquals(TrafficCoverageStatus.LIVE_CLEAR, clear.status)
        assertEquals(BrnoWazeFlow.attribution, clear.attribution)
        assertEquals(
            TrafficCoverageStatus.UNAVAILABLE,
            RouteTraffic.coverage(route(), TrafficFlowFetch(BrnoWazeFlow.source, state = TrafficFlowFetchState.FAILED), now).status,
        )
        assertEquals(
            TrafficCoverageStatus.UNAVAILABLE,
            RouteTraffic.coverage(route(), TrafficFlowFetch(BrnoWazeFlow.source, state = TrafficFlowFetchState.NOT_COVERED), now).status,
        )
        // Provider-native spans without stamps: partial evidence, never LIVE_*.
        val providerOnly = RouteTraffic.coverage(route(spans = listOf(TrafficSpan(2, 0.0, 100.0))), null, now)
        assertEquals(TrafficCoverageStatus.PARTIAL, providerOnly.status)
        assertNull(providerOnly.newestObservedAtMs)
    }

    @Test
    fun wholeRouteEtaDelayNeverInventsLocalizedCongestion() {
        // trafficSeconds >> typicalSeconds with NO measured spans anywhere.
        val delayed = route(typical = 600.0, trafficSeconds = 1800.0)
        assertTrue(RouteTraffic.intervals(delayed).isEmpty(), "ETA delay alone must not paint any interval")
        assertEquals(
            TrafficCoverageStatus.UNAVAILABLE,
            RouteTraffic.coverage(delayed, fetch = null, nowMillis = now).status,
        )
        assertEquals(
            TrafficCoverageStatus.LIVE_CLEAR,
            RouteTraffic.coverage(
                delayed,
                TrafficFlowFetch(BrnoWazeFlow.source, state = TrafficFlowFetchState.OK),
                now,
            ).status,
            "a successful empty fetch over a delayed ETA still reads clear, not congested",
        )
    }

    // ---- Full trace: observation -> match -> revision -> both renderer keys ----

    @Test
    fun fullTraceObservationToBothRendererRevisions() {
        // 1) Real observation: standstill flow (7 km/h in an 80 km/h free-flow road).
        val observed = TrafficFlowSegment(
            id = "obs-1",
            line = Geo.slice(corridor, 150.0, 650.0, corridorCum),
            bearingDegrees = Geo.bearing(LatLng(49.59, 17.25), LatLng(49.60, 17.25)),
            level = 0, speedKmh = 7.0, freeFlowKmh = 80.0,
            observedAtMillis = now - 30_000L, confidence = 0.9,
        )
        assertEquals(4, observed.effectiveLevel())
        // 2) Directed match onto the accepted route revision's geometry.
        val withFlow = TrafficFlowRoute.apply(
            route(),
            TrafficFlowFetch(BrnoWazeFlow.source, segments = listOf(observed), state = TrafficFlowFetchState.OK),
            now,
        )
        val intervals = RouteTraffic.intervals(withFlow)
        assertEquals(1, intervals.size)
        assertEquals(4, intervals.single().level)
        assertTrue(intervals.single().startMeters in 140.0..160.0)
        // 3) Apple contract: interval revision + geometry-only revision + casing partner.
        val geoHash = Geo.revision(corridor)
        val interval = intervals.single()
        val geometryRevision = Geo.sliceRevision(geoHash, interval.startMeters, interval.endMeters)
        val paintRevision = RouteTraffic.intervalRevision(geoHash, RouteTraffic.trafficRevision(withFlow), interval)
        assertNotEquals(0L, paintRevision)
        // 4) MapLibre contract: paintKey carries the same traffic revision at zero progress.
        val key = RouteTraffic.paintKey(withFlow, 0.0, trafficOn = true)
        val cleared = withFlow.copy(measuredTrafficSpans = emptyList())
        assertNotEquals(key, RouteTraffic.paintKey(cleared, 0.0, trafficOn = true))
        // 5) Style-reload repaint contract: the key is a pure function of route+traffic
        // state, so a fresh renderer (lastRouteKey cleared on style load) repaints the
        // identical traffic without needing any GPS movement.
        assertEquals(key, RouteTraffic.paintKey(withFlow, 0.0, trafficOn = true))
        assertEquals(0x991B1BL, RouteTraffic.colorHex(interval.level))
        assertEquals(geometryRevision, Geo.sliceRevision(geoHash, interval.startMeters, interval.endMeters))
    }
}
