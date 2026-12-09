package app.kite.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Checkpoint H.1: shared route-traffic slicing, directed matching and renderer revisions. */
class AuroraStageH1RouteTrafficTests {
    private val routeLine = listOf(
        LatLng(49.5900, 17.2500),
        LatLng(49.5900, 17.2600),
        LatLng(49.5960, 17.2600),
        LatLng(49.5960, 17.2700),
    )
    private val total = Geo.length(routeLine)
    private val now = 1_800_000_000_000L

    private fun route(spans: List<TrafficSpan>) = Route(
        mode = TravelMode.DRIVE,
        polyline = routeLine,
        distanceMeters = total,
        typicalSeconds = 600.0,
        trafficSeconds = null,
        summary = "test",
        maneuvers = mutableListOf(),
        trafficSpans = spans,
        source = "google",
    )

    @Test
    fun overlappingSpansSliceIntoContinuousSeverityIntervals() {
        val intervals = RouteTraffic.intervals(
            listOf(
                TrafficSpan(1, 100.0, 400.0),
                TrafficSpan(2, 250.0, 150.0),
                TrafficSpan(3, 300.0, 60.0),
            ),
            total,
        )
        assertEquals(listOf(1, 2, 3, 2, 1), intervals.map { it.level })
        assertEquals(listOf(100.0, 250.0, 300.0, 360.0, 400.0), intervals.map { it.startMeters })
        for (i in 1 until intervals.size) {
            assertEquals(intervals[i - 1].endMeters, intervals[i].startMeters, 1e-9)
        }

        // Full paint coverage: done, measured traffic, then blue wherever no span applies.
        val plan = RouteTraffic.paintPlan(total, 330.0, intervals)
        assertEquals(RoutePaintKind.DONE, plan.first().kind)
        assertEquals(330.0, plan.first().endMeters, 1e-9)
        assertEquals(total, plan.last().endMeters, 1e-9)
        for (i in 1 until plan.size) assertEquals(plan[i - 1].endMeters, plan[i].startMeters, 1e-9)
        assertTrue(plan.filter { it.kind == RoutePaintKind.TRAFFIC }.all { it.startMeters >= 330.0 })
    }

    @Test
    fun severityOnlyRefreshChangesTheMapLibreKeyAndEveryAppleRevision() {
        val before = listOf(TrafficSpan(1, 100.0, 200.0))
        val after = listOf(TrafficSpan(2, 100.0, 200.0))
        assertNotEquals(RouteTraffic.spansRevision(before), RouteTraffic.spansRevision(after))

        val first = RouteTraffic.intervals(before, total).single()
        val second = RouteTraffic.intervals(after, total).single()
        assertEquals(first.startMeters, second.startMeters, 1e-9)
        assertEquals(first.endMeters, second.endMeters, 1e-9)
        val hash = Geo.revision(routeLine)
        assertNotEquals(
            RouteTraffic.intervalRevision(hash, RouteTraffic.spansRevision(before), first),
            RouteTraffic.intervalRevision(hash, RouteTraffic.spansRevision(after), second),
        )
        val stable = route(before)
        val changed = stable.copy(trafficSpans = after)
        assertNotEquals(
            RouteTraffic.paintKey(stable, 0.0, trafficOn = true),
            RouteTraffic.paintKey(changed, 0.0, trafficOn = true),
        )
        assertEquals(
            RouteTraffic.paintKey(stable, 0.0, trafficOn = true),
            RouteTraffic.paintKey(stable, 0.0, trafficOn = true),
        )
        // Same spans and bounds, only a refreshed live ETA/freshness: still a repaint.
        val refreshed = stable.copy(trafficSeconds = 900.0)
        assertNotEquals(RouteTraffic.trafficRevision(stable), RouteTraffic.trafficRevision(refreshed))
        assertNotEquals(
            RouteTraffic.paintKey(stable, 0.0, trafficOn = true),
            RouteTraffic.paintKey(refreshed, 0.0, trafficOn = true),
        )
        // The native overlay plan sees the same interval id with a new revision, not a stale one.
        val oldLine = MapOverlayLine("traffic-0", MapOverlayRole.TRAFFIC, revision = 10L, pointCount = 5)
        val newLine = oldLine.copy(revision = 11L)
        val plan = MapOverlayPlanner.plan(listOf(MapOverlayRendered("traffic-0", 10L, 5)), listOf(newLine))
        assertTrue("traffic-0" in plan.changed)
    }

    @Test
    fun trafficOffClearsSegmentsAndNativeAppleFallbackFollowsTheAcceptedRouteData() {
        val spans = listOf(TrafficSpan(2, 100.0, 300.0))
        val on = RouteTraffic.intervals(route(spans), 0.0)
        assertTrue(on.isNotEmpty())
        assertTrue(RouteTraffic.intervals(route(spans), 0.0, enabled = false).isEmpty())
        assertEquals("off", RouteTraffic.paintKey(route(spans), 0.0, trafficOn = false))

        // Guidance with no measured route data (Valhalla/Apple): public basemap traffic fallback.
        assertTrue(RouteTraffic.useNativeAppleTraffic(trafficOn = true, navigating = true, intervals = emptyList()))
        // Guidance with full-width measured spans: do not double-paint the basemap under them.
        assertFalse(RouteTraffic.useNativeAppleTraffic(trafficOn = true, navigating = true, intervals = on))
        // Preview keeps the surrounding native layer on; off always wins.
        assertTrue(RouteTraffic.useNativeAppleTraffic(trafficOn = true, navigating = false, intervals = on))
        assertFalse(RouteTraffic.useNativeAppleTraffic(trafficOn = false, navigating = false, intervals = on))
    }

    @Test
    fun previewAndStartShareTheSameEligibleSpansAndPaintPlan() {
        val r = route(listOf(TrafficSpan(2, Geo.length(routeLine) * 0.25, Geo.length(routeLine) * 0.25)))
        val preview = RouteTraffic.intervals(r, 0.0)
        // Start keeps the same accepted Route object/spans; only traveled progress starts changing.
        val start = RouteTraffic.intervals(r, 0.0)
        assertEquals(preview, start)
        assertTrue(r.trafficSpans.isNotEmpty())
        assertEquals(2, start.single().level)
    }

    @Test
    fun trafficClipUsesTheSameAtomicTraveledAnchorAsJ2() {
        val hold = RouteProgressHold()
        val key = "route:${Geo.revision(routeLine)}"
        assertEquals(100.0, hold.update(key, 100.0, total), 1e-9)
        // GPS jitter under the stable step does not move the gray/blue seam.
        assertEquals(100.0, hold.update(key, 100.4, total), 1e-9)
        val from = hold.update(key, 100.9, total)
        val clipped = RouteTraffic.intervals(listOf(TrafficSpan(2, 50.0, 200.0)), total, from)
        assertEquals(from, clipped.single().startMeters, 1e-9)
        val plan = RouteTraffic.paintPlan(total, from, clipped)
        assertEquals(RoutePaintKind.DONE, plan.first().kind)
        assertEquals(from, plan.first().endMeters, 1e-9)
        assertEquals(RoutePaintKind.TRAFFIC, plan[1].kind)
        assertEquals(from, plan[1].startMeters, 1e-9)
        // A real 2 m advance moves the same atomic seam for gray, blue and traffic together.
        assertEquals(102.0, hold.update(key, 102.0, total), 1e-9)
    }

    private fun flow(
        line: List<LatLng>,
        bearing: Double?,
        level: Int = 2,
        observedAt: Long = now - 60_000L,
        confidence: Double = 0.9,
    ) = TrafficFlowSegment(
        id = "flow", line = line, bearingDegrees = bearing, level = level,
        observedAtMillis = observedAt, confidence = confidence,
    )

    @Test
    fun czechCorridorAcceptsOnlyTheSelectedDirectedCarriageway() {
        val corridor = listOf(LatLng(49.5900, 17.2500), LatLng(49.6000, 17.2500))
        val cum = Geo.cumulative(corridor)
        val line = Geo.slice(corridor, 50.0, 600.0, cum)
        val bearing = Geo.bearing(line.first(), line.last())
        assertTrue(abs(bearing) < 1.0 || abs(bearing - 360.0) < 1.0)

        val accepted = TrafficFlowMatcher.match(corridor, listOf(flow(line, bearing)), now)
        assertEquals(1, accepted.size)
        assertEquals(2, accepted.single().span.level)
        assertTrue(accepted.single().span.startMeters in 49.0..51.0)
        assertTrue(accepted.single().coverageFraction > 0.99)

        // Opposite carriageway, 8 m east and travelling south: geometry is close, direction is not.
        val oppositeLine = line.map { Geo.destination(it, bearing = 90.0, meters = 8.0) }.reversed()
        assertTrue(TrafficFlowMatcher.match(corridor, listOf(flow(oppositeLine, bearing + 180.0)), now).isEmpty())

        // Parallel frontage road, same way and only 16 m away: median offset rejects it.
        val frontage = line.map { Geo.destination(it, bearing = 90.0, meters = 16.0) }
        assertTrue(TrafficFlowMatcher.match(corridor, listOf(flow(frontage, bearing)), now).isEmpty())

        // A ramp that leaves the selected road has its last vertex off the route.
        val ramp = listOf(
            Geo.point(corridor, 100.0, cum),
            Geo.point(corridor, 250.0, cum),
            Geo.destination(Geo.point(corridor, 260.0, cum), bearing = 70.0, meters = 80.0),
        )
        assertTrue(TrafficFlowMatcher.match(corridor, listOf(flow(ramp, bearing + 20.0)), now).isEmpty())

        // Freshness and confidence are explicit gates.
        assertTrue(TrafficFlowMatcher.match(corridor, listOf(flow(line, bearing, observedAt = now - 10 * 60_000L)), now).isEmpty())
        assertTrue(TrafficFlowMatcher.match(corridor, listOf(flow(line, bearing, confidence = 0.3)), now).isEmpty())
    }

    @Test
    fun foreignCrossBorderCorridorUsesTheSameDirectedContract() {
        // Replay a short cross-border Czech→Austria corridor; no country-specific shortcut.
        val corridor = listOf(
            LatLng(48.8200, 16.9400),
            LatLng(48.8100, 16.9600),
            LatLng(48.8000, 16.9900),
            LatLng(48.7900, 17.0200),
        )
        val cum = Geo.cumulative(corridor)
        val line = Geo.slice(corridor, 150.0, 900.0, cum)
        val bearing = Geo.bearing(line.first(), line.last())
        val accepted = TrafficFlowMatcher.match(corridor, listOf(flow(line, bearing, level = 3)), now)
        assertEquals(1, accepted.size)
        assertEquals(3, accepted.single().span.level)

        val opposite = line.map { Geo.destination(it, bearing = bearing + 90.0, meters = 8.0) }.reversed()
        assertTrue(TrafficFlowMatcher.match(corridor, listOf(flow(opposite, bearing + 180.0)), now).isEmpty())

        val intervals = TrafficFlowMatcher.intervals(corridor, listOf(flow(line, bearing, level = 3)), now)
        assertEquals(1, intervals.size)
        assertEquals(3, intervals.single().level)
        assertTrue(intervals.single().startMeters >= 149.0)
    }

    @Test
    fun matchedFlowSpeedDerivesMeasuredSeverityWithoutGuessingFromAnEta() {
        assertEquals(3, TrafficFlowMatcher.levelFor(speedKmh = 10.0, freeFlowKmh = 80.0))
        assertEquals(2, TrafficFlowMatcher.levelFor(speedKmh = 30.0, freeFlowKmh = 80.0))
        assertEquals(1, TrafficFlowMatcher.levelFor(speedKmh = 50.0, freeFlowKmh = 80.0))
        assertEquals(null, TrafficFlowMatcher.levelFor(speedKmh = 75.0, freeFlowKmh = 80.0))
        assertEquals(null, TrafficFlowMatcher.levelFor(speedKmh = null, freeFlowKmh = 80.0))
        assertEquals(null, TrafficFlowMatcher.levelFor(speedKmh = 20.0, freeFlowKmh = null))
    }
}
