package app.kite.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Stage J red/green replay: same-geometry severity lifecycle at a stationary GPS,
 * clipping behind the puck, the directions-matching rescue (roundabout/endpoint drift),
 * strict rejections (parallel/opposite/ramp), refresh-gate boundary, opt-in diagnostics
 * and the dense-bus overlay budget. Deterministic geometry only — no network/GPS.
 */
class StageJTrafficRepaintTests {

    private val now = 1_800_000_000_000L

    // Straight eastbound route: points every ~100 m for ~2 km.
    private val line: List<LatLng> = (0..20).map { i -> LatLng(50.0, 14.0 + i * 0.0014) }
    private val cum = Geo.cumulative(line)
    private val total = cum.last()

    private fun route(
        measured: List<TrafficSpan> = emptyList(),
        id: String = "r1",
    ): Route = Route(
        id = id,
        mode = TravelMode.DRIVE,
        polyline = line,
        distanceMeters = total,
        typicalSeconds = 180.0,
        trafficSeconds = null,
        summary = "test",
        maneuvers = mutableListOf(),
        measuredTrafficSpans = measured.map { MeasuredTrafficSpan(it, now) },
        source = "apple",
    )

    private fun at(alongMeters: Double, offsetMeters: Double = 0.0): LatLng {
        val p = Geo.point(line, alongMeters, cum)
        return LatLng(p.lat + offsetMeters / 110_540.0, p.lng)
    }

    private fun segment(
        id: String,
        samples: List<LatLng>,
        level: Int = 2,
        observedAt: Long = now,
        bearing: Double? = null,
    ): TrafficFlowSegment = TrafficFlowSegment(
        id = id, line = samples, bearingDegrees = bearing, level = level, observedAtMillis = observedAt,
    )

    private val directionsPolicy = TrafficFlowPolicy(
        minCoveredFraction = 0.75,
        maxRouteStretchFactor = 1.3,
        minMatchedMeters = 15.0,
        maxMedianOffsetMeters = 12.0,
        maxHeadingDeltaDegrees = 55.0,
        allowEndpointRescue = true,
    )
    private val oldStrictPolicy = TrafficFlowPolicy(
        minCoveredFraction = 1.0, maxRouteStretchFactor = 1.3, minMatchedMeters = 10.0,
    )

    // ---- 1. Same-geometry, stationary lifecycle: revision + paint must change every step ----

    @Test fun severityLifecycleChangesRevisionPaintKeyAndRestoresBlueOnClear() {
        val steps: List<List<TrafficSpan>> = listOf(
            emptyList(),
            listOf(TrafficSpan(1, 400.0, 500.0)),
            listOf(TrafficSpan(2, 400.0, 500.0)),
            listOf(TrafficSpan(3, 400.0, 500.0)),
            listOf(TrafficSpan(4, 400.0, 500.0)),
            listOf(TrafficSpan(2, 600.0, 300.0)), // partial clear
            emptyList(), // all clear
        )
        val routes = steps.map { route(it) }
        for (i in 1 until routes.size) {
            assertNotEquals(
                RouteTraffic.trafficRevision(routes[i - 1]), RouteTraffic.trafficRevision(routes[i]),
                "step $i must change trafficRevision on identical geometry",
            )
            assertNotEquals(
                RouteTraffic.paintKey(routes[i - 1], 0.0, trafficOn = true),
                RouteTraffic.paintKey(routes[i], 0.0, trafficOn = true),
                "step $i must change paintKey",
            )
        }
        // Severity-only change on identical bounds changes the native interval revision.
        val hash = Geo.revision(line)
        val i1 = RouteTraffic.intervals(steps[1], total).single()
        val i2 = RouteTraffic.intervals(steps[2], total).single()
        assertNotEquals(i1.level, i2.level)
        assertNotEquals(
            RouteTraffic.intervalRevision(hash, RouteTraffic.spansRevision(steps[1]), i1),
            RouteTraffic.intervalRevision(hash, RouteTraffic.spansRevision(steps[2]), i2),
        )
        // Colors: each tier paints its shared palette color; clear restores the blue core fully.
        for (level in 1..4) {
            val intervals = RouteTraffic.intervals(listOf(TrafficSpan(level, 400.0, 500.0)), total)
            val plan = RouteTraffic.paintPlan(total, 0.0, intervals)
            val traffic = plan.filter { it.kind == RoutePaintKind.TRAFFIC }
            assertEquals(listOf(level), traffic.map { it.level })
            assertEquals(RouteTraffic.colorHex(level), RouteTraffic.colorHex(traffic.single().level ?: 0))
            assertEquals(RoutePaintKind.BLUE, plan.first().kind)
            assertEquals(RoutePaintKind.BLUE, plan.last().kind)
        }
        val cleared = RouteTraffic.paintPlan(total, 0.0, RouteTraffic.intervals(steps.last(), total))
        assertEquals(listOf(RoutePaintKind.BLUE), cleared.map { it.kind }, "all-clear restores 100% blue core")
        assertEquals(total, cleared.single().endMeters, 1e-9)
    }

    // ---- 2. Movement through an interval: nothing but DONE behind the puck ----

    @Test fun clippingBehindPuckLeavesOnlyDoneAndExactRemainderAhead() {
        val spans = listOf(TrafficSpan(3, 400.0, 500.0)) // 400..900
        val intervals = RouteTraffic.intervals(spans, total, traveledMeters = 650.0)
        assertEquals(650.0, intervals.single().startMeters, 1e-9)
        assertEquals(900.0, intervals.single().endMeters, 1e-9)
        val plan = RouteTraffic.paintPlan(total, 650.0, intervals)
        assertEquals(RoutePaintKind.DONE, plan[0].kind)
        assertEquals(650.0, plan[0].endMeters, 1e-9)
        assertTrue(plan.none { it.kind == RoutePaintKind.TRAFFIC && it.startMeters < 650.0 })
        assertEquals(650.0, plan.first { it.kind == RoutePaintKind.TRAFFIC }.startMeters, 1e-9)

        // Interval ending exactly at the puck contributes nothing ahead of it.
        val done = RouteTraffic.intervals(listOf(TrafficSpan(2, 100.0, 400.0)), total, traveledMeters = 500.0)
        assertTrue(done.isEmpty())
        val planDone = RouteTraffic.paintPlan(total, 500.0, done)
        assertEquals(RoutePaintKind.DONE, planDone.first().kind)
        assertEquals(RoutePaintKind.BLUE, planDone.last().kind)
        assertTrue(planDone.none { it.kind == RoutePaintKind.TRAFFIC })
    }

    // ---- 3. Matching: old strict policy drops drifted segments; J1 policy keeps them ----

    @Test fun endpointDriftRescueKeepsDirectionsSegmentThatStrictPolicyDropped() {
        // 6 samples x 50 m (the directionsSegments sampling), last sample drifts 30 m off
        // the Apple line at a ramp lip.
        val samples = (0..5).map { i -> at(400.0 + i * 50.0, if (i == 5) 30.0 else 0.0) }
        val seg = segment("drift-end", samples)
        assertTrue(
            TrafficFlowMatcher.match(line, listOf(seg), now, oldStrictPolicy).isEmpty(),
            "old 1.0-coverage + endpoint policy drops the whole 250 m link",
        )
        val rescued = TrafficFlowMatcher.match(line, listOf(seg), now, directionsPolicy)
        assertEquals(1, rescued.size, "inner run (0..200 m) rescues the segment")
        assertTrue(abs(rescued.single().span.startMeters - 400.0) < 30.0)
        assertTrue(rescued.single().span.lengthMeters >= 150.0)
        assertTrue(rescued.single().coverageFraction >= 0.75)
        assertTrue(rescued.single().medianOffsetMeters <= 12.0)
    }

    @Test fun middleRoundaboutDriftPassesWith075Coverage() {
        // 21 samples x 12.5 m, middle sample 30 m off (roundabout): the two slanted
        // edges drop out, leaving ~0.79 coverage — the old 1.0 gate discarded the link.
        val samples = (0..20).map { i -> at(400.0 + i * 12.5, if (i == 10) 30.0 else 0.0) }
        val seg = segment("drift-mid", samples)
        assertTrue(TrafficFlowMatcher.match(line, listOf(seg), now, oldStrictPolicy).isEmpty())
        val matched = TrafficFlowMatcher.match(line, listOf(seg), now, directionsPolicy)
        assertEquals(1, matched.size)
        assertTrue(matched.single().coverageFraction >= 0.75)
    }

    // ---- 4. Strict rejections survive the rescue ----

    @Test fun parallelStreetAndOppositeCarriagewayStayRejected() {
        val parallel = segment("parallel", (0..5).map { i -> at(400.0 + i * 50.0, 20.0) })
        val opposite = segment(
            "opposite",
            (0..5).map { i -> at(650.0 - i * 50.0, 0.0) },
            bearing = 270.0,
        )
        val result = TrafficFlowMatcher.matchWithDiagnostics(line, listOf(parallel, opposite), now, directionsPolicy)
        assertTrue(result.matches.isEmpty(), "parallel (>12 m median) and opposite direction must not paint")
        assertEquals(1, result.rejections[TrafficRejectionReason.MEDIAN_OFFSET])
        assertEquals(1, result.rejections[TrafficRejectionReason.HEADING_MISMATCH])
    }

    @Test fun leavingRampEndpointStaysRejected() {
        // On-route for 100 m, then veering north away (off-ramp): inner run coverage too low.
        val samples = listOf(
            at(400.0), at(450.0), at(500.0, 40.0), at(520.0, 120.0), at(540.0, 220.0), at(560.0, 330.0),
        )
        val seg = segment("ramp", samples)
        val matched = TrafficFlowMatcher.match(line, listOf(seg), now, directionsPolicy)
        assertTrue(matched.isEmpty(), "a leaving ramp must never paint the route")
    }

    @Test fun shortFifteenMeterSegmentMatchesOnlyWithFifteenMeterGate() {
        val seg = segment("short", listOf(at(500.0), at(507.5), at(515.0)))
        assertEquals(1, TrafficFlowMatcher.match(line, listOf(seg), now, directionsPolicy).size)
        assertTrue(
            TrafficFlowMatcher.match(line, listOf(seg), now).isEmpty(),
            "default 25 m gate still refuses the 15 m snippet",
        )
    }

    // ---- 5. Diagnostics: reasons counted, ring bounded, opt-in, redacted ----

    @Test fun rejectionTalliesAndOptInRingBuffer() {
        val good = segment("good", (0..5).map { i -> at(400.0 + i * 50.0) })
        val stale = segment("stale", (0..5).map { i -> at(400.0 + i * 50.0) }, observedAt = now - 3_600_000L)
        val parallel = segment("par", (0..5).map { i -> at(400.0 + i * 50.0, 20.0) })
        val result = TrafficFlowMatcher.matchWithDiagnostics(line, listOf(good, stale, parallel), now)
        assertEquals(1, result.matches.size)
        assertEquals(1, result.rejections[TrafficRejectionReason.STALE])
        assertEquals(1, result.rejections[TrafficRejectionReason.MEDIAN_OFFSET])
        assertEquals(3, result.inputCount)

        val diagnostics = TrafficPaintDiagnostics()
        val entry = TrafficPaintDiagnostics.entryFromMatch(
            route = route(result.matches.map { it.span }),
            routeGeneration = 7L,
            sourceCategory = TrafficSourceCategory.DIRECTIONS_FLOW,
            nowMillis = now,
            result = result,
            intervals = RouteTraffic.intervals(result.matches.map { it.span }, total),
            paintKey = "k",
            trafficRevision = 42L,
        )
        assertFalse(diagnostics.record(entry), "default off: nothing stored")
        assertEquals(0, diagnostics.size)
        diagnostics.enabled = true
        repeat(60) { i -> diagnostics.record(entry.copy(routeGeneration = i.toLong())) }
        assertEquals(TrafficPaintDiagnostics.MAX_ENTRIES, diagnostics.size)
        assertEquals(12L, diagnostics.snapshot().first().routeGeneration, "ring evicts oldest first")
        assertEquals(Geo.revision(line), entry.shapeFingerprint, "hash only — never coordinates")
        assertEquals(1, entry.rejectionCounts[TrafficRejectionReason.STALE])
    }

    // ---- 6. Refresh gate boundary ----

    @Test fun refreshDueAtExactlySixtySeconds() {
        assertTrue(TrafficRefreshPolicy.due(lastMillis = 1_000L, nowMillis = 61_000L, loading = false))
        assertFalse(TrafficRefreshPolicy.due(lastMillis = 1_000L, nowMillis = 60_999L, loading = false))
        assertFalse(TrafficRefreshPolicy.due(lastMillis = 1_000L, nowMillis = 61_000L, loading = true))
    }

    // ---- 7. Split / merged / overlap resolution ----

    @Test fun splitMergedAndOverlappingSpansResolveBySeverity() {
        val merged = RouteTraffic.intervals(
            listOf(TrafficSpan(2, 100.0, 200.0), TrafficSpan(2, 300.0, 200.0)), total,
        )
        assertEquals(1, merged.size, "adjacent equal severities merge")
        assertEquals(100.0, merged.single().startMeters, 1e-9)
        assertEquals(500.0, merged.single().endMeters, 1e-9)

        val overlap = RouteTraffic.intervals(
            listOf(TrafficSpan(1, 100.0, 400.0), TrafficSpan(4, 250.0, 100.0)), total,
        )
        assertEquals(listOf(1, 4, 1), overlap.map { it.level }, "higher severity wins the overlap")
        assertEquals(250.0, overlap[1].startMeters, 1e-9)
        assertEquals(350.0, overlap[1].endMeters, 1e-9)
    }

    // ---- 8. Late directions callback for route A never paints route B ----

    @Test fun directionsForOtherRouteNeverMatchThisGeometry() {
        val routeB = route(id = "b")
        val shiftedB = line.map { LatLng(it.lat + 0.01, it.lng) } // ~1.1 km north
        val routeASegments = TrafficFlowRoute.directionsSegments(
            listOf(route(id = "a").copy(trafficSpans = listOf(TrafficSpan(3, 400.0, 500.0)))), now,
        )
        assertTrue(routeASegments.isNotEmpty())
        val matched = TrafficFlowMatcher.match(shiftedB, routeASegments, now, directionsPolicy)
        assertTrue(matched.isEmpty(), "late A-data is strictly rejected on B geometry")
        assertTrue(routeB.polyline == line)
    }

    // ---- 9. Dense bus network budget ----

    private fun transitLine(key: String, mode: TransitFilterMode, lat: Double, lng: Double): Transitous.Line =
        Transitous.Line(
            points = listOf(LatLng(lat, lng), LatLng(lat + 0.001, lng + 0.001)),
            color = 0xFF0000L,
            metro = mode == TransitFilterMode.METRO,
            names = listOf(key),
            vehicle = when (mode) {
                TransitFilterMode.METRO -> TransitLeg.Vehicle.METRO
                TransitFilterMode.TRAM -> TransitLeg.Vehicle.TRAM
                TransitFilterMode.TRAIN -> TransitLeg.Vehicle.TRAIN
                TransitFilterMode.TROLLEYBUS -> TransitLeg.Vehicle.TROLLEYBUS
                else -> TransitLeg.Vehicle.BUS
            },
            modes = setOf(mode),
            key = key,
            parts = listOf(listOf(LatLng(lat, lng), LatLng(lat + 0.001, lng + 0.001))),
        )

    @Test fun appleTransitBudgetCapsAt220WithModePriorityAndFocus() {
        val center = LatLng(50.0, 14.0)
        val focusedTram = transitLine("tram-focus", TransitFilterMode.TRAM, 50.5, 14.5)
        val farMetro = transitLine("metro-far", TransitFilterMode.METRO, 50.4, 14.4)
        val buses = (0 until 400).map { i ->
            transitLine("bus-$i", TransitFilterMode.BUS, 50.0 + i * 0.0001, 14.0 + i * 0.0001)
        }
        val all = buses + farMetro + focusedTram
        val selected = TransitOverlayBudget.selectLines(all, focusedKey = "tram-focus", center = center)
        val selectedKeys = selected.map { TransitLayers.lineKey(it) }
        assertTrue(TransitOverlayBudget.totalParts(selected) <= TransitOverlayBudget.MAX_ITEMS)
        assertTrue(selectedKeys.first() == "tram-focus", "focused line always wins")
        assertTrue("metro-far" in selectedKeys, "metro outranks near buses")
        assertTrue("bus-0" in selectedKeys, "nearest bus to the centre is kept")
        assertTrue("bus-399" !in selectedKeys, "far dense buses fall outside the budget")
    }
}
