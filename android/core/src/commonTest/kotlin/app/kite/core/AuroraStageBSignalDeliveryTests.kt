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
import kotlin.test.assertTrue

/**
 * Stage B (signal delivery): the seams between a delayed real Overpass reply and
 * the renderers' actual input. Each test names the production caller inputs it
 * models; the shared-module Navigator/AppModel wiring itself is compile-checked
 * and discriminated on device by the Map Diagnostics counts.
 */
class AuroraStageBSignalDeliveryTests {
    private fun ll(lat: Double, lng: Double) = LatLng(lat, lng)
    private fun light(id: String, along: Double, lat: Double = 49.595, lng: Double = 17.255) = RoadSignal(
        id = id, kind = RoadSignalKind.TRAFFIC_SIGNALS,
        location = ll(lat, lng), alongMeters = along,
    )

    private fun bounds() = SignalBounds(49.605, 17.265, 49.575, 17.235)

    @Test
    fun guidanceStaysVisibleOnADriveAndHidesOnlyForTheOpenItineraryEditor() {
        // Production caller state on a real drive: Navigator live, in-drive itinerary
        // editor closed, planning state retained (AppModel.directions stays alive
        // for the whole drive — Start never clears it). The retained state must not
        // gate guidance; only the actually-open editor does.
        val signals = listOf(light("osm:node:1", 300.0), light("osm:node:2", 900.0))
        val driving = Signals.guidance(
            active = Signals.guidanceActive(navigatorActive = true, itineraryOpen = false),
            route = signals, viewport = emptyList(), bounds = bounds(), zoom = 16.0,
            center = ll(49.59, 17.25), traveledMeters = 0.0,
        )
        assertEquals(2, driving.signals.size, "signals must reach the renderer input on a normal drive")
        val shown = Signals.forMode(
            Signals.withoutNavigationOverlap(driving.signals, puck = null, nextTurn = null),
            TravelMode.DRIVE,
        )
        assertEquals(2, shown.size, "renderer-side mode/overlap filters keep the drive signals")

        val editing = Signals.guidance(
            active = Signals.guidanceActive(navigatorActive = true, itineraryOpen = true),
            route = signals, viewport = emptyList(), bounds = bounds(), zoom = 16.0,
            center = ll(49.59, 17.25), traveledMeters = 0.0,
        )
        assertTrue(editing.signals.isEmpty(), "the open itinerary editor still wins over guidance")
    }

    @Test
    fun retainedPlanPaintsInPlanningAndTheSameEvidenceDrivesGuidanceAfterStart() {
        // The plan is deliberately retained across Start (never cleared to fix the
        // gate): the same exact-route evidence paints planning lights first, then
        // becomes the guidance set once the Navigator owns the screen.
        val evidence = listOf(light("osm:node:1", 300.0), light("osm:node:2", 900.0))
        val planned = Signals.planningLights(evidence, bounds(), zoom = 12.0)
        assertEquals(2, planned.signals.size, "planned paint at route-overview zoom")

        val guided = Signals.guidance(
            active = Signals.guidanceActive(navigatorActive = true, itineraryOpen = false),
            route = evidence, viewport = emptyList(), bounds = bounds(), zoom = 16.0,
            traveledMeters = 0.0,
        )
        assertEquals(planned.signals.map { it.id }, guided.signals.map { it.id },
            "Start keeps the plan and its evidence: same objects, guidance gate open")
    }

    @Test
    fun rerouteReplacesTheShownSetWithTheNewRouteSignalsOnly() {
        val before = listOf(light("osm:node:1", 300.0), light("osm:node:2", 900.0))
        val after = listOf(light("osm:node:7", 350.0), light("osm:node:8", 1200.0))
        val shown = Signals.guidance(
            active = Signals.guidanceActive(navigatorActive = true, itineraryOpen = false),
            route = after, viewport = emptyList(), bounds = bounds(), zoom = 16.0,
            traveledMeters = 100.0,
        ).signals
        assertEquals(listOf("osm:node:7", "osm:node:8"), shown.map { it.id },
            "after reroute only the adopted route's signals are renderer input")
        assertTrue(before.none { b -> shown.any { it.id == b.id } })
    }

    @Test
    fun guidanceZoomFloorCoversWideFollowFramingButViewportPathStaysStrict() {
        val signals = (1..50).map { light("osm:node:$it", it * 40.0) }
        // FAR follow band at Czech latitudes is ≈13.4 (WIDER ≈12.9): guidance must show.
        val far = Signals.selection(signals, emptyList(), bounds(), zoom = 13.4, traveledMeters = 0.0)
        assertTrue(far.signals.isNotEmpty(), "far-band follow framing must keep route signals")
        assertTrue(far.signals.size <= 30, "density stays bounded at the wide framing: ${far.signals.size}")
        val wider = Signals.selection(signals, emptyList(), bounds(), zoom = 12.9, traveledMeters = 0.0)
        assertTrue(wider.signals.isNotEmpty(), "Wider setting in the FAR band must keep route signals")
        // Below the guidance floor nothing shows, and the legacy viewport path is unchanged.
        assertTrue(
            Signals.selection(signals, emptyList(), bounds(), zoom = 12.4, traveledMeters = 0.0).signals.isEmpty(),
            "below GUIDANCE_MIN_ZOOM guidance stays empty",
        )
        assertTrue(
            Signals.selection(emptyList(), signals, bounds(), zoom = 13.4).signals.isEmpty(),
            "viewport/browse selection keeps the MIN_ZOOM floor",
        )
        assertEquals(0, Signals.guidanceLimitForZoom(12.4))
        assertEquals(30, Signals.guidanceLimitForZoom(13.4))
        assertEquals(60, Signals.guidanceLimitForZoom(14.0))
    }

    @Test
    fun planningLightsReadAtWholeRouteFitZoom() {
        val route = listOf(light("osm:node:1", 300.0), light("osm:node:2", 900.0))
        // A ≳9 km whole-route fit in portrait reads ≈10.9: lights must already show.
        assertEquals(2, Signals.planningLights(route, bounds(), zoom = 10.5).signals.size)
        assertTrue(Signals.planningLights(route, bounds(), zoom = 9.9).signals.isEmpty())
        assertEquals(16, Signals.planningLimitForZoom(10.5))
    }

    private fun shortRoute(id: String) = Route(
        mode = TravelMode.DRIVE,
        polyline = listOf(ll(49.5900, 17.2500), ll(49.5950, 17.2550), ll(49.6000, 17.2600)),
        distanceMeters = 900.0, typicalSeconds = 240.0, trafficSeconds = null, summary = null,
        maneuvers = mutableListOf(
            Maneuver(ManeuverType.DEPART, "Head out", ll(49.59, 17.25), 0.0, 900.0),
            Maneuver(ManeuverType.ARRIVE, "You have arrived", ll(49.60, 17.26), 900.0, 0.0),
        ),
        source = "osm", id = id,
    )

    @Test
    fun delayedReplyCallbackSurvivesADefaultWarmWhileStandingAtStart() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val first = light("osm:node:1", 300.0)
        val origDetailed = RouteSignalPrefetch.detailedFetcher
        val origCache = RouteSignalPrefetch.cacheFallback
        try {
            RouteSignalPrefetch.invalidate()
            RouteSignalPrefetch.cacheFallback = { emptyList() }
            RouteSignalPrefetch.detailedFetcher = { _, _, onWindow ->
                started.complete(Unit)
                gate.await() // slow mirror: nothing lands while the driver stands at Start
                onWindow(listOf(first))
                RouteSignalPrefetch.DetailedResult(listOf(first), complete = true, exhausted = true)
            }
            val r = shortRoute("route-standing")
            var publishes = 0
            RouteSignalPrefetch.warm(scope, r) { publishes++ }
            withTimeout(5_000) { started.await() }
            // A second warm with no callback (Navigator's retry shape) must not
            // clobber the registered merge/repaint callback.
            RouteSignalPrefetch.warm(scope, r)
            gate.complete(Unit)
            val got = withTimeout(5_000) { RouteSignalPrefetch.await(r.id) }
            assertEquals(listOf(first), got)
            assertTrue(publishes >= 1, "registered callback must fire for the delayed window publish")
        } finally {
            RouteSignalPrefetch.detailedFetcher = origDetailed
            RouteSignalPrefetch.cacheFallback = origCache
            RouteSignalPrefetch.invalidate()
            scope.cancel()
        }
    }

    @Test
    fun loadedWarmAndCoveredExtendHandEvidenceToANewConsumerImmediately() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val first = light("osm:node:1", 300.0)
        val origDetailed = RouteSignalPrefetch.detailedFetcher
        val origCache = RouteSignalPrefetch.cacheFallback
        try {
            RouteSignalPrefetch.invalidate()
            RouteSignalPrefetch.cacheFallback = { emptyList() }
            RouteSignalPrefetch.detailedFetcher = { route, _, onWindow ->
                onWindow(listOf(first))
                val total = Geo.length(route.polyline)
                RouteSignalPrefetch.DetailedResult(
                    signals = listOf(first), complete = true, exhausted = true,
                    coveredUntilMeters = total, totalMeters = total,
                )
            }
            val r = shortRoute("route-loaded")
            RouteSignalPrefetch.warm(scope, r)
            assertEquals(listOf(first), withTimeout(5_000) { RouteSignalPrefetch.await(r.id) })

            var warmPublishes = 0
            RouteSignalPrefetch.warm(scope, r) { warmPublishes++ }
            assertEquals(1, warmPublishes, "warm on loaded evidence invokes the new consumer once")

            var extendPublishes = 0
            RouteSignalPrefetch.extend(scope, r, nearMeters = 0.0) { extendPublishes++ }
            delay(50)
            assertEquals(1, extendPublishes, "extend at a covered position hands current evidence over")
        } finally {
            RouteSignalPrefetch.detailedFetcher = origDetailed
            RouteSignalPrefetch.cacheFallback = origCache
            RouteSignalPrefetch.invalidate()
            scope.cancel()
        }
    }

    @Test
    fun panToDistantJunctionKeepsUpcomingButHidesPassedLights() {
        val ahead = light("tokyo", 42_000.0, 35.68, 139.76)
        val passed = ahead.copy(id = "passed", alongMeters = 200.0)
        val visible = Signals.guidance(true, listOf(passed, ahead), emptyList(),
            SignalBounds(35.69, 139.77, 35.67, 139.75), 15.0, ahead.location, 500.0)
        assertEquals(listOf(ahead), visible.signals)
        val overview = Signals.guidance(true, listOf(passed, ahead), emptyList(),
            SignalBounds(35.69, 139.77, 35.67, 139.75), 11.0, ahead.location, 500.0, overview = true)
        assertEquals(listOf(ahead), overview.signals)
    }
}
