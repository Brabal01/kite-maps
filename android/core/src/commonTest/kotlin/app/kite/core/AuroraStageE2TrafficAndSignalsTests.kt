package app.kite.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage E-2 (E2–E6) pure-core contracts: credible faster offers + rate limiting,
 * delay-summary deduplication, signal-prefetch prioritization/status/backoff,
 * incident filtering, and honest data-status aggregation. Frozen FasterRoutes.choose
 * and TrafficFlowMatcher contracts live in their own suites and stay untouched.
 */
class AuroraStageE2TrafficAndSignalsTests {
    private val now = 1_800_000_000_000L
    private val corridor = listOf(LatLng(49.5900, 17.2500), LatLng(49.6000, 17.2500))

    private fun driveRoute(
        spans: List<TrafficSpan> = emptyList(),
        measured: List<MeasuredTrafficSpan> = emptyList(),
        typical: Double = 600.0,
        trafficSeconds: Double? = null,
        attribution: String? = null,
        line: List<LatLng> = corridor,
    ) = Route(
        mode = TravelMode.DRIVE, polyline = line, distanceMeters = Geo.length(line),
        typicalSeconds = typical, trafficSeconds = trafficSeconds, summary = "test",
        maneuvers = mutableListOf(), trafficSpans = spans, measuredTrafficSpans = measured,
        source = "google", trafficAttribution = attribution,
    )

    private fun choice(kind: FasterKind, saving: Double, signature: String = "sig") =
        FasterChoice(index = 0, kind = kind, savingSeconds = saving, extraMeters = 0.0, divergence = 0.5, signature = signature)

    // ---- E2 credible offer + limiter ----

    @Test
    fun fasterOfferRequiresCredibleSaving() {
        // Wobble and non-FASTER kinds never interrupt.
        assertFalse(FasterOfferPolicy.isCredible(choice(FasterKind.FASTER, 30.0), 600.0))
        assertFalse(FasterOfferPolicy.isCredible(choice(FasterKind.FASTER, 59.0), 600.0))
        assertFalse(FasterOfferPolicy.isCredible(choice(FasterKind.SAME, 0.0), 600.0))
        assertFalse(FasterOfferPolicy.isCredible(choice(FasterKind.APPROX, 10.0), 600.0))
        assertFalse(FasterOfferPolicy.isCredible(choice(FasterKind.APPROX, 300.0), 600.0), "APPROX never interrupts")
        // 60s floor + 5% relative gain on a short remainder (30s of 600) is credible via %.
        assertTrue(FasterOfferPolicy.isCredible(choice(FasterKind.FASTER, 60.0), 600.0))
        assertTrue(FasterOfferPolicy.isCredible(choice(FasterKind.FASTER, 90.0), 1800.0), "90s is exactly 5% of 1800")
        // Below 5% on a long remainder needs the 180s absolute clause.
        assertFalse(FasterOfferPolicy.isCredible(choice(FasterKind.FASTER, 90.0), 3600.0))
        assertTrue(FasterOfferPolicy.isCredible(choice(FasterKind.FASTER, 180.0), 3600.0))
        assertTrue(FasterOfferPolicy.isCredible(choice(FasterKind.FASTER, 600.0), 20_000.0))
        assertFalse(FasterOfferPolicy.isCredible(choice(FasterKind.FASTER, Double.NaN), 600.0))
    }

    @Test
    fun fasterOfferLimiterEnforcesRejectionAndGlobalCooldowns() {
        val limiter = FasterOfferLimiter()
        assertTrue(limiter.canOffer("sig-a", 1_000_000L))
        limiter.recordOffer(1_000_000L)
        assertFalse(limiter.canOffer("sig-b", 1_000_000L + 60_000L), "global cooldown after an offer")
        assertTrue(limiter.canOffer("sig-b", 1_000_000L + FasterOfferLimiter.GLOBAL_COOLDOWN_MS + 1L))
        limiter.recordRejection("sig-b", 2_000_000L)
        assertFalse(limiter.canOffer("sig-b", 2_000_000L + 60_000L), "rejected signature cools down")
        assertFalse(limiter.canOffer("sig-b", 2_000_000L + FasterOfferLimiter.REJECTION_COOLDOWN_MS - 1L))
        assertTrue(
            limiter.canOffer("sig-b", 2_000_000L + FasterOfferLimiter.REJECTION_COOLDOWN_MS + 1L),
            "rejection expires; global cooldown from the older offer has lapsed too",
        )
        limiter.reset()
        assertTrue(limiter.canOffer("sig-b", 2_000_000L))
    }

    // ---- E3 delay summary dedup ----

    @Test
    fun delaySummaryDeduplicatesOverlappingIntervalsAndAlerts() {
        val route = driveRoute(
            measured = listOf(
                MeasuredTrafficSpan(TrafficSpan(2, 100.0, 300.0), observedAtMillis = now - 1_000L),
                MeasuredTrafficSpan(TrafficSpan(3, 300.0, 200.0), observedAtMillis = now - 1_000L),
            ),
            typical = 600.0, trafficSeconds = 900.0, attribution = "src",
        )
        val intervals = RouteTraffic.intervals(route)
        assertEquals(listOf(2, 3), intervals.map { it.level })
        val jamInside = PlacedAlert(
            WazeAlert("j1", WazeAlert.Kind.JAM, "JAM_HEAVY_TRAFFIC", LatLng(49.592, 17.25), street = "Main Street", reportedAtMillis = now - 2_000L),
            along = 250.0,
        )
        val jamOutside = PlacedAlert(
            WazeAlert("j2", WazeAlert.Kind.JAM, "JAM_STAND_STILL_TRAFFIC", LatLng(49.598, 17.25), street = "River Road", reportedAtMillis = now - 3_000L),
            along = 800.0,
        )
        val summary = TrafficDelayPlanner.summarize(route, intervals, listOf(jamInside, jamOutside), now)
        assertEquals(400.0, summary.affectedMeters, 1e-9, "union of affected ranges (100..500), no double count")
        assertTrue(summary.totalDelaySeconds != null && kotlin.math.abs(summary.totalDelaySeconds!! - 300.0) < 1e-9,
            "ETA delta paired with real sections: ${summary.totalDelaySeconds}")
        assertEquals(3, summary.sections.size, "inside alert labels its section; outside alert is a point section")
        assertEquals("Main Street", summary.sections[0].label)
        assertEquals(800.0, summary.sections.last().startMeters, 1e-9)
        assertEquals(0.0, summary.sections.last().lengthMeters, 1e-9, "point alert adds no distance")
        assertEquals(now - 1_000L, summary.newestObservedAtMs)
        assertEquals("src", summary.attribution)
        assertEquals(summary.sections.first(), summary.primary)
    }

    @Test
    fun delaySummaryIsHonestWhenNothingSupportsIt() {
        // ETA delay alone: no sections, no invented delay.
        val etaOnly = driveRoute(typical = 600.0, trafficSeconds = 5000.0)
        val empty = TrafficDelayPlanner.summarize(etaOnly, emptyList(), emptyList(), now)
        assertNull(empty.totalDelaySeconds)
        assertEquals(0.0, empty.affectedMeters, 1e-9)
        assertTrue(empty.sections.isEmpty())
        // Sections without an ETA delta: affected distance known, delay honestly unknown.
        val spansOnly = driveRoute(measured = listOf(MeasuredTrafficSpan(TrafficSpan(2, 0.0, 200.0), now)))
        val withSections = TrafficDelayPlanner.summarize(spansOnly, RouteTraffic.intervals(spansOnly), emptyList(), now)
        assertNull(withSections.totalDelaySeconds)
        assertEquals(200.0, withSections.affectedMeters, 1e-9)
        // Non-driving routes summarize to nothing.
        val walk = Route(TravelMode.WALK, corridor, 1000.0, 600.0, null, null, mutableListOf(), source = "x")
        assertTrue(TrafficDelayPlanner.summarize(walk, emptyList(), emptyList(), now).sections.isEmpty())
    }

    // ---- E4 prefetch prioritization / status / backoff ----

    @Test
    fun prefetchWindowsPrioritizeViewportThenNearThenRest() {
        val windows = (0..10).map { i ->
            val start = i * 2000.0
            start to listOf(LatLng(48.0 + start / 111_000.0, 17.25))
        }
        val viewport = SignalBounds(north = 48.19, east = 17.26, south = 48.17, west = 17.24)
        val ordered = RouteSignalPrefetch.prioritizeWindows(
            windows, answered = setOf(0.0, 2000.0), nearMeters = 4000.0, viewport = viewport,
        )
        val starts = ordered.map { it.first }
        assertEquals(windows.size - 2, starts.size, "answered windows never reappear")
        assertEquals(20000.0, starts.first(), "visible window (lat ~48.18) jumps the queue")
        assertEquals(listOf(4000.0, 6000.0, 8000.0), starts.subList(1, 4), "then near-term from the frontier")
        assertEquals(10000.0, starts[4])
        // Without a viewport: near-first from the frontier, rest in plan order.
        val noViewport = RouteSignalPrefetch.prioritizeWindows(windows, setOf(0.0), 6000.0, null)
        assertEquals(listOf(6000.0, 8000.0, 10000.0), noViewport.take(3).map { it.first })
    }

    @Test
    fun prefetchStatusesDistinguishPartialEmptyFailureAndCache() {
        // Pure status vocabulary exists and partial is distinct from no-evidence.
        assertTrue(RouteSignalPrefetch.Status.PARTIAL != RouteSignalPrefetch.Status.NO_EVIDENCE)
        assertTrue(RouteSignalPrefetch.Status.PARTIAL != RouteSignalPrefetch.Status.FAILED)
        // Backoff ladder: 15s -> 30s -> 60s capped at every further attempt.
        assertEquals(15_000L, RouteSignalPrefetch.retryDelayMs(1))
        assertEquals(30_000L, RouteSignalPrefetch.retryDelayMs(2))
        assertEquals(60_000L, RouteSignalPrefetch.retryDelayMs(3))
        assertEquals(60_000L, RouteSignalPrefetch.retryDelayMs(9))
        assertEquals(15_000L, RouteSignalPrefetch.retryDelayMs(0))
    }

    @Test
    fun prefetchWindowsAreGlobalWithNoCityWhitelist() {
        // Windows exist for corridors on multiple continents; ordering is purely spatial.
        val cities = listOf(
            LatLng(49.59, 17.25),   // Brno
            LatLng(51.5074, -0.1278), // London
            LatLng(40.7128, -74.0060), // New York
            LatLng(-33.8688, 151.2093), // Sydney
            LatLng(35.6762, 139.6503), // Tokyo
        )
        for (origin in cities) {
            val line = listOf(origin, LatLng(origin.lat + 0.05, origin.lng + 0.05))
            val windows = Overpass.signalWindows(line)
            assertTrue(windows.isNotEmpty(), "windows must exist at $origin")
            assertTrue(windows.all { (start, slice) -> slice.size >= 2 && start >= 0.0 })
        }
    }

    // ---- E5 incident filter ----

    private fun placed(
        id: String, kind: WazeAlert.Kind, along: Double, reportedAt: Long,
        heading: Double? = null, thumbsUp: Int = 0, street: String? = null,
    ) = PlacedAlert(
        WazeAlert(id, kind, "", corridor.first(), street = street, reportedAtMillis = reportedAt, thumbsUp = thumbsUp, heading = heading),
        along,
    )

    @Test
    fun incidentFilterRejectsOppositeDirectionAndExpiredReports() {
        val north: List<PlacedAlert> = listOf(
            placed("same-way", WazeAlert.Kind.HAZARD, 200.0, now - 60_000L, heading = 0.0),
            placed("opposite", WazeAlert.Kind.HAZARD, 300.0, now - 60_000L, heading = 180.0),
            placed("expired-police", WazeAlert.Kind.POLICE, 400.0, now - 16 * 60_000L, heading = 0.0),
            placed("fresh-police", WazeAlert.Kind.POLICE, 500.0, now - 10 * 60_000L, heading = 0.0),
            placed("no-heading", WazeAlert.Kind.ACCIDENT, 600.0, now - 30 * 60_000L),
            placed("future", WazeAlert.Kind.HAZARD, 700.0, now + 120_000L, heading = 0.0),
        )
        val kept = RoadIncidentFilter.filter(north, corridor, now).map { it.alert.id }
        assertEquals(listOf("same-way", "fresh-police", "no-heading"), kept)
        // Source + timestamp survive filtering untouched.
        val keptFull = RoadIncidentFilter.filter(north, corridor, now)
        assertTrue(keptFull.all { it.source == "Waze" })
        assertTrue(keptFull.all { it.freshnessMillis >= 0L })
    }

    @Test
    fun incidentFilterDeduplicatesSpatialClustersAndPreservesFreshnessLabel() {
        val cluster = listOf(
            placed("a", WazeAlert.Kind.JAM, 200.0, now - 120_000L, thumbsUp = 5),
            placed("b", WazeAlert.Kind.JAM, 280.0, now - 60_000L, thumbsUp = 9),
            placed("a", WazeAlert.Kind.JAM, 200.0, now - 120_000L, thumbsUp = 5),
            placed("c", WazeAlert.Kind.JAM, 900.0, now - 60_000L, thumbsUp = 1),
            placed("d", WazeAlert.Kind.POLICE, 260.0, now - 60_000L, thumbsUp = 0),
        )
        val kept = RoadIncidentFilter.filter(cluster, corridor, now)
        // Same kind within 150 m collapses to the strongest report; other kinds survive.
        assertEquals(listOf("d", "b", "c"), kept.map { it.alert.id })
        assertEquals(2, kept.count { it.alert.kind == WazeAlert.Kind.JAM })
        assertEquals(
            "Waze · 3 min ago",
            RoadIncidentFilter.freshnessLabel(now - 3 * 60_000L, now, czech = false),
        )
        assertEquals(
            "Waze · před 3 min",
            RoadIncidentFilter.freshnessLabel(now - 3 * 60_000L, now, czech = true),
        )
        assertEquals(
            "Waze · just now",
            RoadIncidentFilter.freshnessLabel(now - 10_000L, now, czech = false),
        )
    }

    // ---- E6 data status honesty ----

    @Test
    fun dataStatusNeverClaimsLiveWithoutFreshRealTimeEvidence() {
        val freshTraffic = RouteTrafficCoverage(TrafficCoverageStatus.LIVE_CONGESTED, "Waze + City of Brno · CC BY", now - 60_000L, 2)
        val snapshot = DataStatus.build(
            traffic = freshTraffic,
            signalsStatus = RouteSignalPrefetch.Status.READY,
            signalsUpdatedAtMs = now - 60_000L,
            incidentsState = DataSourceState.STALE,
            incidentsUpdatedAtMs = now - 3_600_000L,
            incidentsReason = DataSourceReason.OUTDATED,
            routingAvailable = true,
            routingAttribution = "OpenStreetMap",
            nowMillis = now,
        )
        assertTrue(snapshot.hasLiveIndicator, "fresh live traffic lights the indicator")
        assertEquals(DataSourceState.LIVE, snapshot.entry("traffic")?.state)
        assertEquals("OpenStreetMap", snapshot.entry("signals")?.attribution)
        assertEquals("Waze + City of Brno · CC BY", snapshot.entry("traffic")?.attribution)
        assertEquals("Waze", snapshot.entry("incidents")?.attribution)
        assertEquals("OpenStreetMap", snapshot.entry("routing")?.attribution)

        // Stale traffic + cached signals + routing only: NO live indicator.
        val stale = DataStatus.build(
            traffic = RouteTrafficCoverage(TrafficCoverageStatus.STALE, "src", now - 3_600_000L, 1),
            signalsStatus = RouteSignalPrefetch.Status.READY_FROM_CACHE,
            signalsUpdatedAtMs = now - 60_000L,
            incidentsState = DataSourceState.CACHED,
            incidentsUpdatedAtMs = now - 60_000L,
            incidentsReason = null,
            routingAvailable = true,
            routingAttribution = "Google Maps",
            nowMillis = now,
        )
        assertFalse(stale.hasLiveIndicator, "stale/cached/routing must never read live")
        assertEquals(DataSourceState.CACHED, stale.entry("signals")?.state)

        // Clear-but-old traffic is not live either (freshness is part of the claim).
        val oldClear = DataStatus.build(
            traffic = RouteTrafficCoverage(TrafficCoverageStatus.LIVE_CLEAR, "src", now - 6 * 60_000L, 0),
            signalsStatus = RouteSignalPrefetch.Status.NO_EVIDENCE,
            signalsUpdatedAtMs = null,
            incidentsState = DataSourceState.OFF,
            incidentsUpdatedAtMs = null,
            incidentsReason = null,
            routingAvailable = false,
            routingAttribution = null,
            nowMillis = now,
        )
        assertFalse(oldClear.hasLiveIndicator)
        assertEquals(DataSourceState.OFF, oldClear.entry("incidents")?.state)
        assertEquals(DataSourceState.UNAVAILABLE, oldClear.entry("routing")?.state)
        assertEquals(DataSourceState.CLEAR, oldClear.entry("signals")?.state, "complete-empty signals read CLEAR")
    }

    @Test
    fun dataStatusMapsEveryCoverageAndPrefetchStateHonestly() {
        fun trafficState(status: TrafficCoverageStatus) = DataStatus.build(
            traffic = RouteTrafficCoverage(status, null, now, 0),
            signalsStatus = RouteSignalPrefetch.Status.IDLE,
            signalsUpdatedAtMs = null,
            incidentsState = DataSourceState.OFF,
            incidentsUpdatedAtMs = null,
            incidentsReason = null,
            routingAvailable = false,
            routingAttribution = null,
            nowMillis = now,
        ).entry("traffic")?.state
        assertEquals(DataSourceState.LIVE, trafficState(TrafficCoverageStatus.LIVE_CONGESTED))
        assertEquals(DataSourceState.CLEAR, trafficState(TrafficCoverageStatus.LIVE_CLEAR))
        assertEquals(DataSourceState.PARTIAL, trafficState(TrafficCoverageStatus.PARTIAL))
        assertEquals(DataSourceState.STALE, trafficState(TrafficCoverageStatus.STALE))
        assertEquals(DataSourceState.UNAVAILABLE, trafficState(TrafficCoverageStatus.UNAVAILABLE))
        assertEquals(DataSourceState.OFF, trafficState(TrafficCoverageStatus.DISABLED))

        fun signalsState(status: RouteSignalPrefetch.Status) = DataStatus.build(
            traffic = RouteTrafficCoverage(TrafficCoverageStatus.DISABLED, null, null, 0),
            signalsStatus = status,
            signalsUpdatedAtMs = null,
            incidentsState = DataSourceState.OFF,
            incidentsUpdatedAtMs = null,
            incidentsReason = null,
            routingAvailable = false,
            routingAttribution = null,
            nowMillis = now,
        ).entry("signals")?.state
        assertEquals(DataSourceState.PARTIAL, signalsState(RouteSignalPrefetch.Status.PARTIAL))
        assertEquals(DataSourceState.CACHED, signalsState(RouteSignalPrefetch.Status.READY_FROM_CACHE))
        assertEquals(DataSourceState.LOADING, signalsState(RouteSignalPrefetch.Status.LOADING))
        assertEquals(DataSourceState.UNAVAILABLE, signalsState(RouteSignalPrefetch.Status.FAILED))
        assertEquals(DataSourceState.CLEAR, signalsState(RouteSignalPrefetch.Status.NO_EVIDENCE))
    }

    @Test
    fun partialPrefetchReportsPartialDiagnosticsAndStaysRetryable() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val origDetailed = RouteSignalPrefetch.detailedFetcher
        val origCache = RouteSignalPrefetch.cacheFallback
        try {
            RouteSignalPrefetch.invalidate()
            RouteSignalPrefetch.cacheFallback = { emptyList() }
            RouteSignalPrefetch.detailedFetcher = { _, _, _ ->
                RouteSignalPrefetch.DetailedResult(emptyList(), complete = false, exhausted = false)
            }
            val r = driveRoute()
            RouteSignalPrefetch.warm(scope, r)
            assertNull(
                withTimeout(5_000) { RouteSignalPrefetch.await(r.id) },
                "partial-empty stays retryable (peek null), not masquerading as complete",
            )
            assertEquals(RouteSignalPrefetch.Status.PARTIAL, RouteSignalPrefetch.status)
            assertTrue(
                RouteSignalPrefetch.diagnostics().startsWith("prefetch=partial"),
                RouteSignalPrefetch.diagnostics(),
            )
            assertNull(RouteSignalPrefetch.peek(r.id))
        } finally {
            RouteSignalPrefetch.detailedFetcher = origDetailed
            RouteSignalPrefetch.cacheFallback = origCache
            RouteSignalPrefetch.invalidate()
            scope.cancel()
        }
    }
}
