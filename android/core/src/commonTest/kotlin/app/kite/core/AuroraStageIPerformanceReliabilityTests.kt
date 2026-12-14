package app.kite.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stage I (I1–I7): performance counters, work budgets, cache caps, cold start, GPS stress, recovery, redaction. */
class AuroraStageIPerformanceReliabilityTests {

    // ------------------------------------------------------------------ I1 / I2

    @Test
    fun i1BenchmarkGuardsSteadyGpsTicksAndBoundsRouteUpdates() {
        PerformanceProfiler.reset()
        val guard = OverlayKeyGuard()
        // 120 steady ticks with the same route + camera key: first tick paints once, 119 skip.
        var naiveRebuilds = 0
        repeat(120) {
            PerformanceProfiler.recordMapRenderPass()
            naiveRebuilds++
            guard.needsUpdate("route", "route-a|camera-15.0")
        }
        // Three route updates then repaint exactly once each.
        listOf("route-b", "route-c", "route-d").forEach { routeId ->
            guard.needsUpdate("route", "$routeId|camera-15.0")
        }
        val snap = PerformanceProfiler.snapshot()
        assertEquals(120, snap.mapRenderPasses)
        assertEquals(4, snap.overlayUpdates, "one initial paint + three route updates")
        assertEquals(119, snap.overlaySkippedNoOp, "steady ticks skip every redundant overlay rebuild")
        assertTrue(snap.overlayUpdates < naiveRebuilds / 10, "guarded churn stays far below per-tick rebuild")
        assertTrue(snap.overlaySkippedNoOp > snap.overlayUpdates)

        PerformanceProfiler.recordSnapshotBuilt()
        repeat(10) { PerformanceProfiler.recordSnapshotSkippedUnchanged() }
        PerformanceProfiler.recordGpsReceived()
        PerformanceProfiler.recordGpsAccepted()
        PerformanceProfiler.recordFrameMs(12.0)
        PerformanceProfiler.recordFrameMs(20.0)
        val after = PerformanceProfiler.snapshot()
        assertEquals(1, after.snapshotBuilds)
        assertEquals(10, after.snapshotSkippedUnchanged)
        assertEquals(1, after.gpsFixesReceived)
        assertEquals(1, after.gpsFixesAccepted)
        assertNotNull(after.frameP50Ms)
        assertNotNull(after.frameP95Ms)
        assertEquals(20.0, after.frameMaxMs)
        val summary = PerformanceProfiler.summarize(after)
        assertTrue(summary.contains("no Instruments"), summary)
        assertTrue(summary.contains("map render passes: 120"), summary)
        PerformanceProfiler.reset()
    }

    @Test
    fun i1DeduplicatorCountsIssuedAndDeduplicatedRequests() {
        PerformanceProfiler.reset()
        val dedupe = InFlightDeduplicator()
        assertTrue(dedupe.tryStart("viewport:50.0,14.0"))
        assertFalse(dedupe.tryStart("viewport:50.0,14.0"))
        assertTrue(dedupe.tryStart("other"))
        dedupe.finish("viewport:50.0,14.0")
        assertTrue(dedupe.tryStart("viewport:50.0,14.0"))
        val snap = PerformanceProfiler.snapshot()
        assertEquals(3, snap.networkRequestsIssued)
        assertEquals(1, snap.networkRequestsDeduplicated)
        PerformanceProfiler.reset()
    }

    @Test
    fun i2WorkBudgetStatesBoundNonEssentialWorkWithoutThrottlingActiveGuidance() {
        val active = WorkBudgetPolicy.forState(WorkState.ACTIVE_GUIDANCE)
        assertEquals(0L, active.gpsMinIntervalMs)
        assertEquals(0L, WorkBudgetPolicy.gpsIntervalMs(WorkState.FOREGROUND_BROWSE, navigating = true))
        assertEquals(0L, WorkBudgetPolicy.gpsIntervalMs(WorkState.OFFSCREEN_OR_BACKGROUND, navigating = true))

        val browse = WorkBudgetPolicy.forState(WorkState.FOREGROUND_BROWSE)
        assertTrue(browse.allowNonEssentialPolling)
        assertTrue(browse.transitRefreshMs >= 20_000L)
        assertTrue(browse.weatherRefreshMs >= 5 * 60_000L)
        assertTrue(browse.evRefreshMs >= 60_000L)
        assertTrue(browse.cameraRefreshMs >= 15_000L)

        val off = WorkBudgetPolicy.forState(WorkState.OFFSCREEN_OR_BACKGROUND)
        assertFalse(off.allowNonEssentialPolling)
        for (kind in PollKind.entries) assertFalse(off.allows(kind), "offscreen pauses $kind")
        assertTrue(active.allows(PollKind.WEATHER))
    }

    // ------------------------------------------------------------------ I3

    @Test
    fun i3RoadCacheAndRoutePrefetchEnforceHardCapsUnderStress() {
        val cache = RoadCache(null)
        val now = nowMillis()
        // Insert 10 000 ways, 5 000 cameras and 5 000 signals in two batches.
        val ways = (1..10_000).map { id ->
            Overpass.LimitWay(id.toLong(), 50.0, listOf(LatLng(50.0, 14.0), LatLng(50.001, 14.0)))
        }
        val cameras = (1..5_000).map { id ->
            RoadCamera(id.toLong(), RoadCamera.Kind.SPEED, LatLng(50.0, 14.0 + id * 0.000001))
        }
        val signals = (1..5_000).map { id ->
            Overpass.SignalNode(id.toLong(), LatLng(50.0, 14.0 + id * 0.000001))
        }
        cache.add(ways.take(5_000), cameras.take(2_500), signals.take(2_500))
        cache.add(ways.drop(5_000), cameras.drop(2_500), signals.drop(2_500))
        val (w, c, s) = cache.counts()
        assertEquals(CacheLimits.MAX_WAYS, w)
        assertEquals(CacheLimits.MAX_CAMERAS, c)
        assertEquals(CacheLimits.MAX_SIGNALS, s)
        assertTrue(cache.recordCount() <= CacheLimits.MAX_WAYS + CacheLimits.MAX_CAMERAS + CacheLimits.MAX_SIGNALS)
        assertTrue(cache.recordCount() > 0)
        assertEquals(0L, cache.cachedBytes())
        cache.clear()
        assertEquals(0, cache.recordCount())

        // Prefetching 50 distinct routes drives the real warm path; the evidence cache keeps
        // exactly the newest 12 (oldest/LRU eviction) and never grows unbounded.
        runBlocking {
            val scope = CoroutineScope(Dispatchers.Unconfined)
            val originalFetcher = RouteSignalPrefetch.fetcher
            try {
                RouteSignalPrefetch.clearEvidenceCache()
                RouteSignalPrefetch.invalidate()
                RouteSignalPrefetch.fetcher = { r ->
                    listOf(RoadSignal("sig-${r.id}", RoadSignalKind.TRAFFIC_SIGNALS, LatLng(50.0, 14.0)))
                }
                repeat(50) { i ->
                    RouteSignalPrefetch.warm(scope, route.copy(id = "stress-route-$i"))
                }
                // One more switch moves the 50th route into the bounded LRU.
                RouteSignalPrefetch.warm(scope, route.copy(id = "stress-route-tail"))
            } finally {
                RouteSignalPrefetch.fetcher = originalFetcher
                RouteSignalPrefetch.invalidate()
                scope.cancel()
            }
        }
        assertEquals(CacheLimits.MAX_CACHED_ROUTES, RouteSignalPrefetch.cachedRouteCount())
        assertFalse(RouteSignalPrefetch.isCached("stress-route-0"))
        assertTrue(RouteSignalPrefetch.isCached("stress-route-49"))
        assertTrue(RouteSignalPrefetch.cachedRouteCount() <= 12)
        RouteSignalPrefetch.clearEvidenceCache()
    }

    @Test
    fun i3RoutePrefetchSwitchingABackToAReusesBoundedLruWithoutSecondFetch() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val originalFetcher = RouteSignalPrefetch.fetcher
        var fetches = 0
        var readyCallbacks = 0
        try {
            RouteSignalPrefetch.clearEvidenceCache()
            RouteSignalPrefetch.invalidate()
            RouteSignalPrefetch.fetcher = { r ->
                fetches++
                listOf(RoadSignal("lru-${r.id}", RoadSignalKind.TRAFFIC_SIGNALS, LatLng(50.0, 14.0)))
            }
            val a = route.copy(id = "lru-a")
            val b = route.copy(id = "lru-b")
            RouteSignalPrefetch.warm(scope, a) { readyCallbacks++ }
            assertEquals(1, fetches)
            assertEquals(1, RouteSignalPrefetch.peek(a.id)?.size)
            RouteSignalPrefetch.warm(scope, b) { readyCallbacks++ }
            assertEquals(2, fetches)
            // A→B→A: A is still in the 12-route LRU, so it is restored without another fetch.
            RouteSignalPrefetch.warm(scope, a) { readyCallbacks++ }
            assertEquals(2, fetches, "A→B→A must hit the bounded LRU instead of Overpass")
            assertEquals(RouteSignalPrefetch.Status.READY_FROM_CACHE, RouteSignalPrefetch.status)
            assertEquals(1, RouteSignalPrefetch.peek(a.id)?.size)
            assertEquals(1, RouteSignalPrefetch.peek(b.id)?.size, "peek reads the LRU for inactive routes")
            assertTrue(readyCallbacks >= 3)
        } finally {
            RouteSignalPrefetch.fetcher = originalFetcher
            RouteSignalPrefetch.clearEvidenceCache()
            RouteSignalPrefetch.invalidate()
            scope.cancel()
        }
    }

    // ------------------------------------------------------------------ I4

    @Test
    fun i4ColdStartDefersWorkUntilFirstUsableFrameAndReportsTiming() {
        var clock = 1_000L
        val ran = mutableListOf<String>()
        val scheduler = ColdStartScheduler { clock }
        assertTrue(scheduler.defer("watch-start") { ran += "watch-start" })
        assertTrue(scheduler.defer("offline-recovery") { ran += "offline-recovery" })
        assertFalse(scheduler.defer("watch-start") { ran += "duplicate" })
        assertTrue(ran.isEmpty(), "deferred work never runs in init")
        val before = scheduler.snapshot()
        assertNull(before.firstUsableAtMillis)
        assertNull(before.timeToFirstUsableMs)
        assertEquals(2, before.deferredTasksScheduled)
        assertEquals(2, before.deferredTasksPending)
        assertEquals(0, before.deferredTasksExecuted)

        clock = 1_250L
        assertEquals(1_250L, scheduler.markFirstUsableFrame())
        assertEquals(1_250L, scheduler.markFirstUsableFrame(9_999L), "first usable frame is recorded once")
        assertEquals(2, scheduler.runDeferred())
        assertEquals(listOf("watch-start", "offline-recovery"), ran)
        assertEquals(0, scheduler.runDeferred(), "queued tasks run once")
        val after = scheduler.snapshot()
        assertEquals(250L, after.timeToFirstUsableMs)
        assertEquals(2, after.deferredTasksExecuted)
        assertEquals(0, after.deferredTasksPending)
        assertTrue(after.summary(czech = false).contains("250 ms"))
        assertTrue(after.summary(czech = true).contains("Studený start"))
    }

    // ------------------------------------------------------------------ I5 GPS replay

    private val line = (0..30).map { i -> LatLng(50.0, 14.0 + i * 0.0004) }
    private val route = Route(
        mode = TravelMode.DRIVE,
        polyline = line,
        distanceMeters = Geo.length(line),
        typicalSeconds = 90.0,
        trafficSeconds = null,
        summary = "test",
        maneuvers = mutableListOf(),
        source = "test",
        id = "i5-route",
    )
    private val metersPerLng = 111_320.0 * kotlin.math.cos(50.0 * kotlin.math.PI / 180.0)

    private fun sample(elapsedMs: Long, along: Double, latOffset: Double = 0.0, accuracy: Double = 8.0, speed: Double = 12.0) =
        GpsSample(
            lat = 50.0 + latOffset,
            lng = 14.0 + along / metersPerLng,
            accuracy = accuracy,
            elapsedMs = elapsedMs,
        )

    private inner class Replay {
        var clockMs = 0L
        val intake = LocationIntake<GpsSample>(
            sampleOf = { s -> s },
            nowElapsedMs = { clockMs },
            maxAgeMs = 30_000L,
        )
        val tracker = RouteTracker(route = route)
        var accepted = 0
        var rerouteSignals = 0
        var lastProgress: RouteTracker.Progress? = null

        fun feed(s: GpsSample, fromGps: Boolean = true, heading: Double? = null): RouteTracker.Progress? {
            val ok = intake.offer(s, fromGps) ?: return null
            accepted++
            val p = tracker.update(LatLng(ok.lat, ok.lng), ok.accuracy, heading, ok.elapsedMs, speedMps = 12.0)
            if (p.offRoute && lastProgress?.offRoute != true) rerouteSignals++
            lastProgress = p
            return p
        }
    }

    @Test
    fun i5WeakGpsBurstIsRejectedWithZeroFalseReroutesAndRecovers() {
        val r = Replay()
        r.feed(sample(10_000, 0.0))
        r.feed(sample(11_000, 12.0))
        // Weak 200 m burst (accuracy > 60-120 m) at driving speed must be rejected as implausible.
        repeat(4) { i ->
            assertNull(r.feed(sample(12_000L + i * 1_000, 12.0, latOffset = 0.0018, accuracy = 110.0)))
        }
        assertEquals(2, r.accepted)
        assertEquals(0, r.rerouteSignals)
        // Next valid fix continues snapping/advancing cleanly: zero permanent suppression.
        val recovered = r.feed(sample(19_000, 60.0))
        assertNotNull(recovered)
        assertFalse(recovered.offRoute)
        assertTrue(recovered.alongMeters > 50.0)
        assertTrue(ReturnToRoutePolicy.confirmed(TravelMode.DRIVE, recovered, 8.0))
    }

    @Test
    fun i5AgedFixIsRejectedAgainstTheLiveClockAndFreshFixRecovers() {
        val r = Replay()
        r.clockMs = 100_000L
        // 60 s old relative to the running clock, even as the very first fix (maxAge 30 s).
        assertNull(r.feed(sample(40_000, 0.0)))
        assertEquals(GpsRejectReason.TOO_OLD, r.intake.lastRejection)
        assertEquals(0, r.accepted)
        assertEquals(0, r.rerouteSignals)
        // A fresh fix immediately afterwards recovers cleanly with no permanent suppression.
        val fresh = r.feed(sample(100_000, 10.0))
        assertNotNull(fresh)
        assertEquals(1, r.accepted)
        assertFalse(fresh.offRoute)
        assertTrue(fresh.alongMeters >= 9.0)
    }

    @Test
    fun i5StaleFixesAreRejectedWithZeroFalseReroutes() {
        val r = Replay()
        r.feed(sample(50_000, 0.0))
        val stale = sample(20_000, 130.0, latOffset = 0.0018, accuracy = 8.0) // 30 s older timestamp
        assertEquals(GpsRejectReason.OLDER_THAN_ACCEPTED, GpsFilter.rejection(sample(50_000, 0.0), stale, true))
        assertNull(r.feed(stale))
        assertEquals(1, r.accepted)
        assertEquals(0, r.rerouteSignals)
        assertNotNull(r.feed(sample(51_000, 12.0)))
        assertFalse(r.lastProgress!!.offRoute)
    }

    @Test
    fun i5NoisyZigzagAndSingleTeleportSpikeNeverTriggerReroute() {
        val r = Replay()
        var elapsed = 10_000L
        r.feed(sample(elapsed, 0.0))
        repeat(20) { i ->
            elapsed += 1_000
            val along = 12.0 * (i + 1)
            // Small lateral jitter (~8 m), well inside the drive corridor.
            r.feed(sample(elapsed, along, latOffset = if (i % 2 == 0) 0.00007 else -0.00007))
        }
        // Single 200 m teleport spike at good accuracy: rejected before touching the tracker.
        val spike = sample(elapsed + 1_000, 250.0, latOffset = 0.0018, accuracy = 8.0)
        assertEquals(GpsRejectReason.IMPLAUSIBLE_JUMP, GpsFilter.rejection(sample(elapsed, 240.0), spike, true))
        assertNull(r.feed(spike))
        assertEquals(0, r.rerouteSignals)
        assertFalse(r.lastProgress!!.offRoute)
        assertEquals(21, r.accepted)
    }

    @Test
    fun i5TunnelDropoutRecoversImmediatelyAfterValidExitFixes() {
        val r = Replay()
        r.feed(sample(10_000, 0.0))
        val inside = r.feed(sample(11_000, 12.0))
        assertNotNull(inside)
        // No fixes for 45 s in the tunnel; the car exits 500 m later on the same road.
        assertNotNull(r.intake.last)
        val exit = r.feed(sample(56_000, 520.0))
        assertNotNull(exit, "long-gap exit fix must be accepted, never permanently suppressed")
        assertFalse(exit.offRoute)
        assertTrue(ReturnToRoutePolicy.confirmed(TravelMode.DRIVE, exit, 8.0))
        assertTrue(exit.alongMeters > 500.0)
        assertTrue(NavFixPolicy.accepts(exit.outlier))
    }

    @Test
    fun i5BriefWrongDirectionGlitchIgnoredButSustainedReversalHandled() {
        val r = Replay()
        r.feed(sample(10_000, 0.0))
        // One wrong-way heading glitch: not enough to mark the route off.
        val glitch = r.feed(sample(11_000, 12.0), heading = 270.0)
        assertNotNull(glitch)
        assertFalse(glitch.offRoute)
        // Sustained opposite travel for four consecutive valid fixes triggers the real deviation.
        var elapsed = 11_000L
        var last: RouteTracker.Progress? = glitch
        repeat(4) { i ->
            elapsed += 1_000
            last = r.feed(sample(elapsed, 24.0 + i * 12.0), heading = 270.0)
        }
        assertTrue(last!!.offRoute, "sustained opposite travel must be handled as off-route")
        assertEquals(1, r.rerouteSignals)
        val policy = ReroutePolicy(cooldownMs = 8_000L)
        assertTrue(policy.canRequest(nowMillis = 1_000L, inFlight = false))
        policy.dispatched(1_000L)
        assertFalse(policy.canRequest(nowMillis = 2_000L, inFlight = false))
        policy.resolved()
        assertTrue(policy.canRequest(nowMillis = 3_000L, inFlight = false))
    }

    @Test
    fun i5SustainedOffRouteDeviationTriggersRealRerouteThenRecoveryReturns() {
        val r = Replay()
        r.feed(sample(10_000, 0.0))
        var p: RouteTracker.Progress? = null
        repeat(3) { i ->
            p = r.feed(sample(11_000L + i * 1_000L, 12.0 + i * 12.0, latOffset = 0.0011))
        }
        assertNotNull(p)
        assertTrue(p!!.offRoute, "sustained 120 m deviation must trigger a real off-route decision")
        assertEquals(1, r.rerouteSignals)

        // Return to the route: the very next valid on-route fixes snap/advance again.
        val back = r.feed(sample(15_000, 80.0))
        assertNotNull(back)
        assertFalse(back.offRoute)
        assertTrue(ReturnToRoutePolicy.confirmed(TravelMode.DRIVE, back, 8.0))
        assertTrue(back.alongMeters > 60.0)
        val forward = r.feed(sample(16_000, 100.0))
        assertNotNull(forward)
        assertTrue(forward.alongMeters > back.alongMeters)
    }

    // ------------------------------------------------------------------ I6

    @Test
    fun i6TripRecoveryValidatesEveryFieldAndRequiresAtomicResumePreconditions() {
        val now = 1_700_000_000_000L
        fun candidate(
            name: String = "Office",
            lat: Double = 50.0755, lng: Double = 14.4378,
            stops: List<Pair<Double, Double>> = listOf(50.08 to 14.44),
            mode: Int = TravelMode.DRIVE.raw,
            at: Long = now - 60_000L,
            arrived: Boolean = false,
            ended: Boolean = false,
            simulated: Boolean = false,
        ) = TripRecoveryCandidate(name, lat, lng, stops, mode, at, now, arrived, ended, simulated)

        assertEquals(TripRecoveryDecision.OFFER_RESUME, TripRecoveryPolicy.decide(candidate()))
        assertEquals(TripRecoveryDecision.DISCARD_EXPIRED,
            TripRecoveryPolicy.decide(candidate(at = now - TripRecoveryPolicy.MAX_RECOVERY_AGE_MS - 1L)))
        assertEquals(TripRecoveryDecision.DISCARD_INVALID, TripRecoveryPolicy.decide(candidate(name = "  ")))
        assertEquals(TripRecoveryDecision.DISCARD_INVALID, TripRecoveryPolicy.decide(candidate(lat = 91.0)))
        assertEquals(TripRecoveryDecision.DISCARD_INVALID, TripRecoveryPolicy.decide(candidate(lng = -181.0)))
        assertEquals(TripRecoveryDecision.DISCARD_INVALID,
            TripRecoveryPolicy.decide(candidate(stops = listOf(95.0 to 14.0))))
        assertEquals(TripRecoveryDecision.DISCARD_INVALID, TripRecoveryPolicy.decide(candidate(mode = 99)))
        assertEquals(TripRecoveryDecision.DISCARD_INVALID,
            TripRecoveryPolicy.decide(candidate(at = now + TripRecoveryPolicy.FUTURE_TOLERANCE_MS + 1L)))
        assertEquals(TripRecoveryDecision.OFFER_RESUME,
            TripRecoveryPolicy.decide(candidate(at = now + 30_000L)), "small clock skew is tolerated")
        assertEquals(TripRecoveryDecision.DISCARD_ENDED, TripRecoveryPolicy.decide(candidate(ended = true)))
        assertEquals(TripRecoveryDecision.DISCARD_ENDED, TripRecoveryPolicy.decide(candidate(arrived = true)))
        assertEquals(TripRecoveryDecision.DISCARD_SIMULATED, TripRecoveryPolicy.decide(candidate(simulated = true)))
        assertEquals(TripRecoveryDecision.DISCARD_SIMULATED, TripRecoveryPolicy.decide(candidate(simulated = true, name = "")))
        assertFalse(TripRecoveryPolicy.shouldSave(simulated = true))
        assertTrue(TripRecoveryPolicy.shouldSave(simulated = false))
    }

    // ------------------------------------------------------------------ I7

    @Test
    fun i7DiagnosticRedactorScrubsEverySensitiveCategoryByDefault() {
        val context = RedactionContext(
            home = "Dům Praha",
            work = "Kancelář",
            savedPlaceNames = listOf("Café Louvre"),
            tripHistoryPlaceNames = listOf("Letiště Václava Havla"),
            customStrings = listOf("SecretSpot"),
        )
        val raw = listOf(
            "Kite diagnostics",
            "Route: 50.0755, 14.4378 to -33.8688, 151.2093",
            "Point lat=50.0755 lng=14.4378",
            "Home: Dum Praha, work: kancelar, saved: CAFE LOUVRE",
            "Trip: Letiště Václava Havla",
            "Email: user@example.com phone: +420 123 456 789 id: 123e4567-e89b-12d3-a456-426614174000",
            "Link https://maps.example.com/place/secret and kite://route?id=42",
            "Authorization: Bearer abc.def.ghi key AIzaSyA12345678901234567890 token=super-secret api_key=abcd1234",
            "device=ABCDEF123456",
            "Trip history: Home -> Office",
            "Custom SecretSpot and secretspot",
            "Kept counters: map render passes: 42",
        ).joinToString("\n")
        val out = DiagnosticRedactor.redact(raw, context)
        for (needle in listOf(
            "50.0755", "14.4378", "33.8688", "151.2093",
            "Dům Praha", "Dum Praha", "Kancelář", "kancelar", "Café Louvre", "CAFE LOUVRE",
            "Letiště Václava Havla", "user@example.com", "123 456 789",
            "123e4567-e89b-12d3-a456-426614174000", "https://", "kite://",
            "AIzaSy", "Bearer", "super-secret", "abcd1234", "ABCDEF123456",
            "Home -> Office", "SecretSpot", "secretspot",
        )) {
            assertFalse(out.contains(needle), "must redact '$needle' from:\n$out")
        }
        assertTrue(out.contains("[REDACTED_COORD]"))
        assertTrue(out.contains("[REDACTED_PLACE]"))
        assertTrue(out.contains("[REDACTED_ID]"))
        assertTrue(out.contains("[REDACTED_URL]"))
        assertTrue(out.contains("[REDACTED_TOKEN]"))
        assertTrue(out.contains("[REDACTED_TRIP]"))
        assertTrue(out.contains("Kept counters: map render passes: 42"), "ordinary measured counters survive")
        // Without context, generic secrets still scrub while safe text stays intact.
        val plain = DiagnosticRedactor.redact("Nothing personal here")
        assertEquals("Nothing personal here", plain)
    }

    @Test
    fun i7RedactorRespectsWordBoundariesShortNamesIsoDatesAndUnicodeMapping() {
        // Short single-character names are ignored entirely; word boundaries keep diagnostics intact.
        val short = RedactionContext(savedPlaceNames = listOf("Bar", "a"), customStrings = listOf("1"))
        val shortRaw = listOf(
            "Kite diagnostics",
            "map render passes: 42",
            "Barometer reading",
            "Home: Bar",
            "Home: a",
            "data and 1 stays",
        ).joinToString("\n")
        val shortOut = DiagnosticRedactor.redact(shortRaw, short)
        assertTrue(shortOut.contains("Kite diagnostics"), shortOut)
        assertTrue(shortOut.contains("map render passes: 42"), shortOut)
        assertTrue(shortOut.contains("Barometer reading"), shortOut)
        assertTrue(shortOut.contains("Home: [REDACTED_PLACE]"), shortOut)
        assertTrue(shortOut.contains("Home: a"), "single-char place names must not mangle text: $shortOut")
        assertTrue(shortOut.contains("data and 1 stays"), shortOut)

        val map = RedactionContext(savedPlaceNames = listOf("Map"))
        val mapOut = DiagnosticRedactor.redact("MapRender\nHome: Map", map)
        assertTrue(mapOut.contains("MapRender"), "inside-a-word name must not mangle text: $mapOut")
        assertTrue(mapOut.contains("Home: [REDACTED_PLACE]"), mapOut)

        // ISO dates and short numeric counters are never mistaken for phone numbers.
        val dates = DiagnosticRedactor.redact("Created: 2026-12-14\nShort counter 12345678\nPhone +420 123 456 789")
        assertTrue(dates.contains("2026-12-14"), dates)
        assertTrue(dates.contains("Short counter 12345678"), dates)
        assertTrue(dates.contains("[REDACTED_ID]"), dates)
        assertFalse(dates.contains("123 456 789"), dates)

        // Combining marks and casing expansion (İ -> i + combining dot) map back to exact indices.
        val unicode = RedactionContext(savedPlaceNames = listOf("Café", "İstanbul"))
        val unicodeRaw = "Saved: Cafe\u0301\nTrip: İstanbul\nDone"
        val unicodeOut = DiagnosticRedactor.redact(unicodeRaw, unicode)
        assertFalse(unicodeRaw.contains("Cafe\u0301") && unicodeOut.contains("Cafe\u0301"), unicodeOut)
        assertFalse(unicodeOut.contains("İstanbul"), unicodeOut)
        assertFalse(unicodeOut.contains("stanbul"), unicodeOut)
        assertTrue(unicodeOut.contains("Done"), unicodeOut)
        assertEquals(2, Regex("\\[REDACTED_PLACE]").findAll(unicodeOut).count())
    }
}
