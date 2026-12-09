package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage B: Brno's public Waze for Cities jam feed is parsed as independent directed paths, matched
 * to a real route corridor, and attached without changing the route's provider or maneuvers.
 */
class AuroraStageBRouteFlowTests {
    // Real row: Černopolní, Brno, level 4, 4 km/h, published 2026-12-09 22:07:16 UTC.
    private val capturedRow = """
    {"features":[{
      "attributes":{"uuid":"219732142","pubMillis":1796854036955,"level":4,"speedKMH":4,
        "street":"Černopolní","city":"Brno","country":"EZ"},
      "geometry":{"paths":[[[16.617697,49.205502],[16.617866,49.20503],[16.618299,49.203657]]]}
    }]}
    """.trimIndent()

    // Real OSRM driving geometry fetched along the same 210 m street segment.
    private val capturedRoute = listOf(
        LatLng(49.205497, 16.617696),
        LatLng(49.205002, 16.617853),
        LatLng(49.204981, 16.61786),
        LatLng(49.204697, 16.61795),
        LatLng(49.203655, 16.618282),
    )

    private val observedAt = 1796854036955L
    private val now = observedAt + 60_000L

    private fun route(
        line: List<LatLng> = capturedRoute,
        spans: List<TrafficSpan> = emptyList(),
        measuredSpans: List<MeasuredTrafficSpan> = emptyList(),
        attribution: String? = null,
    ) = Route(
        mode = TravelMode.DRIVE,
        polyline = line,
        distanceMeters = Geo.length(line),
        typicalSeconds = 60.0,
        trafficSeconds = null,
        summary = "Černopolní",
        maneuvers = mutableListOf(Maneuver(ManeuverType.DEPART, "Start", line.first(), 0.0, 0.0)),
        trafficSpans = spans,
        measuredTrafficSpans = measuredSpans,
        source = "apple",
        trafficAttribution = attribution,
    )

    @Test
    fun capturedBrnoRowKeepsDocumentedSeverityAndRealDirectedGeometry() {
        val segments = BrnoWazeFlow.parse(capturedRow.encodeToByteArray())
        assertEquals(1, segments.size)
        val s = segments.single()
        assertEquals("219732142", s.id)
        assertEquals(3, s.level, "Waze level 4 is standstill, not an invented speed ratio")
        assertEquals(4.0, s.speedKmh)
        assertEquals(observedAt, s.observedAtMillis)
        assertEquals("Černopolní", s.street)
        assertEquals("Brno", s.region)
        assertNull(s.confidence, "the feed documents no quality score; unknown stays explicit")
        assertTrue(s.line.size >= 2)
        assertEquals(BrnoWazeFlow.attribution, "Waze + City of Brno · CC BY")
        assertEquals("CC BY", BrnoWazeFlow.license)
    }

    @Test
    fun theCapturedJamMatchesTheRealRouteCorridorAcrossItsFullStroke() {
        val segments = BrnoWazeFlow.parse(capturedRow.encodeToByteArray())
        val matches = TrafficFlowMatcher.match(capturedRoute, segments, now)
        assertEquals(1, matches.size)
        val m = matches.single()
        assertEquals(3, m.span.level)
        assertTrue(m.coverageFraction > 0.90, "the real chirp covers the fetched corridor")
        assertTrue(m.span.startMeters < 5.0)
        assertTrue(Geo.length(capturedRoute) - (m.span.startMeters + m.span.lengthMeters) < 5.0)

        val decorated = TrafficFlowRoute.apply(
            route(),
            TrafficFlowFetch(BrnoWazeFlow.source, segments = segments, state = TrafficFlowFetchState.OK),
            now,
        )
        assertEquals("apple", decorated.source, "flow painting never changes route ownership")
        assertEquals(1, decorated.maneuvers.size)
        assertTrue(decorated.trafficSpans.isEmpty(), "regional flow is not provider-native traffic")
        assertEquals(1, decorated.measuredTrafficSpans.size)
        assertEquals("Waze + City of Brno · CC BY", decorated.trafficAttribution)
        assertEquals(observedAt, decorated.measuredTrafficSpans.single().observedAtMillis,
            "expiry belongs to the source observation, not the fetch clock")
        val intervals = RouteTraffic.intervals(decorated, traveledMeters = 0.0)
        assertEquals(1, intervals.size)
        assertEquals(3, intervals.single().level)
        val total = Geo.length(capturedRoute)
        assertTrue(intervals.single().startMeters < 5.0)
        assertTrue(total - intervals.single().endMeters < 5.0, "the whole active stroke is covered")
    }

    @Test
    fun multipartEsriPathsStayIndependentAndInvalidPointsAreSkipped() {
        val json = """
        {"features":[{"attributes":{"uuid":"multi","pubMillis":$observedAt,"level":3,
          "speedKMH":8,"street":"Test","city":"Brno","country":"EZ"},
          "geometry":{"paths":[
            [[16.617697,49.205502],[16.617866,49.20503],[999,49.0],[16.6182,49.2037],[16.6184,49.2036]],
            [[16.6186,49.2035],[16.6188,49.2034]]
          ]}}]}
        """.trimIndent()
        val segments = BrnoWazeFlow.parse(json.encodeToByteArray())
        assertEquals(3, segments.size)
        assertEquals(setOf("multi:0:0", "multi:0:1", "multi:1:0"), segments.map { it.id }.toSet())
        assertTrue(segments.all { s -> s.line.none { it.lng > 180.0 || it.lng == 999.0 } })
        // The invalid point splits the first path; the two valid pieces and the second path stay
        // independent and are never joined by a synthetic vertex.
        assertTrue(segments.none { it.line.size > 2 })
    }

    @Test
    fun arbitraryUndocumentedWazeLevelsDoNotDropKnownSeverity() {
        assertNull(BrnoWazeFlow.severity(0))
        assertEquals(1, BrnoWazeFlow.severity(1))
        assertEquals(2, BrnoWazeFlow.severity(2))
        assertEquals(2, BrnoWazeFlow.severity(3))
        assertEquals(3, BrnoWazeFlow.severity(4))
        assertEquals(3, BrnoWazeFlow.severity(5))
        assertNull(BrnoWazeFlow.severity(6))
        assertNull(BrnoWazeFlow.severity(9))
        assertNull(BrnoWazeFlow.severity(100))
        assertNull(BrnoWazeFlow.severity(-1))
    }

    @Test
    fun newerObservationOfTheSameJamReplacesTheEarlierOne() {
        val json = """
        {"features":[
          {"attributes":{"uuid":"jam","pubMillis":$observedAt,"level":2,"speedKMH":20,
            "street":"Test","city":"Brno","country":"EZ"},
           "geometry":{"paths":[[[16.617697,49.205502],[16.617866,49.20503]]]}},
          {"attributes":{"uuid":"jam","pubMillis":${observedAt + 30_000},"level":4,"speedKMH":4,
            "street":"Test","city":"Brno","country":"EZ"},
           "geometry":{"paths":[[[16.617697,49.205502],[16.617866,49.20503]]]}}
        ]}
        """.trimIndent()
        val segment = BrnoWazeFlow.parse(json.encodeToByteArray()).single()
        assertEquals(3, segment.level)
        assertEquals(observedAt + 30_000, segment.observedAtMillis)
    }

    @Test
    fun olderFlowExpiresPerObservationAndFailedRefreshKeepsOnlyTheFreshSpan() {
        val providerSpans = listOf(TrafficSpan(2, 40.0, 80.0))
        val painted = route(
            spans = providerSpans,
            measuredSpans = listOf(
                MeasuredTrafficSpan(TrafficSpan(3, 0.0, Geo.length(capturedRoute)), now - 4 * 60_000L),
                MeasuredTrafficSpan(TrafficSpan(1, 20.0, 30.0), now - 60_000L),
            ),
            attribution = BrnoWazeFlow.attribution,
        )
        // Advance past the older observation but not the fresher one.
        val later = now + 90_000L
        val expired = TrafficFlowRoute.expire(painted, later)
        assertEquals(providerSpans, expired.trafficSpans, "regional expiry never wipes provider spans")
        assertEquals(1, expired.measuredTrafficSpans.size)
        assertEquals(now - 60_000L, expired.measuredTrafficSpans.single().observedAtMillis)
        assertEquals(BrnoWazeFlow.attribution, expired.trafficAttribution)

        val empty = TrafficFlowRoute.apply(
            painted,
            TrafficFlowFetch(BrnoWazeFlow.source, state = TrafficFlowFetchState.EMPTY),
            now,
        )
        assertEquals(providerSpans, empty.trafficSpans)
        assertTrue(empty.measuredTrafficSpans.isEmpty())
        assertNull(empty.trafficAttribution)

        val outside = TrafficFlowRoute.apply(
            painted,
            TrafficFlowFetch(BrnoWazeFlow.source, state = TrafficFlowFetchState.NOT_COVERED),
            now,
        )
        assertEquals(providerSpans, outside.trafficSpans)
        assertTrue(outside.measuredTrafficSpans.isEmpty())
        assertNull(outside.trafficAttribution)

        val failed = TrafficFlowRoute.apply(
            painted,
            TrafficFlowFetch(BrnoWazeFlow.source, state = TrafficFlowFetchState.FAILED, error = "network"),
            later,
        )
        assertEquals(providerSpans, failed.trafficSpans)
        assertEquals(1, failed.measuredTrafficSpans.size,
            "a failed refresh keeps only the observation that is still fresh")
        assertEquals(now - 60_000L, failed.measuredTrafficSpans.single().observedAtMillis)
        assertEquals(BrnoWazeFlow.attribution, failed.trafficAttribution)
        // The renderer's common input still contains provider and still-fresh regional layers.
        assertEquals(2, failed.effectiveTrafficSpans.size)
        assertTrue(RouteTraffic.intervals(failed, 0.0).isNotEmpty())
    }

    @Test
    fun arcGisHttp200ErrorIsNotAValidEmptyCoverage() {
        val error = """
        {"error":{"code":400,"message":"Invalid query parameters","details":["bad geometry"]}}
        """.trimIndent()
        assertNotNull(BrnoWazeFlow.errorPayload(error.encodeToByteArray()))
        assertNull(BrnoWazeFlow.errorPayload("""{"features":[]}""".encodeToByteArray()))
        assertEquals(emptyList(), BrnoWazeFlow.parse(error.encodeToByteArray()))
    }

    @Test
    fun coverageIsDeliberatelyRegionalAndTheQueryIsBounded() {
        assertTrue(BrnoWazeFlow.covers(capturedRoute))
        assertFalse(BrnoWazeFlow.covers(listOf(LatLng(49.65, 17.25), LatLng(49.70, 17.30))),
            "D35 and other regions are outside the municipal boundary")
        assertFalse(BrnoWazeFlow.covers(listOf(LatLng(48.20, 16.37), LatLng(48.21, 16.38))))
        val url = BrnoWazeFlow.queryUrl(now)
        assertTrue(url.contains("16.35") && url.contains("49.1") && url.contains("16.75") && url.contains("49.32"))
        assertTrue(url.contains("resultRecordCount=500"))
        assertTrue(url.contains("pubMillis%3E") || url.contains("pubMillis%3E%3D"))
        assertTrue(url.contains("outSR=4326"))
    }
}
