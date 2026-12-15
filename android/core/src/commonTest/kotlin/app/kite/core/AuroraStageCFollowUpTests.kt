package app.kite.core

import kotlinx.coroutines.CompletableDeferred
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

/** C follow-up regressions: read-only renderer peek, owner invalidation, refresh gate. */
class AuroraStageCFollowUpTests {
    private fun ll(lat: Double, lng: Double) = LatLng(lat, lng)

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

    private fun light(id: String) = RoadSignal(
        id = id,
        kind = RoadSignalKind.TRAFFIC_SIGNALS,
        location = ll(49.595, 17.255),
        alongMeters = 300.0,
    )

    @Test
    fun rendererPeekNeverInvalidatesOwnerWorkButTakeDoes() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val gate = CompletableDeferred<Unit>()
        val lights = listOf(light("osm:node:1"))
        val originalFetcher = RouteSignalPrefetch.fetcher
        try {
            RouteSignalPrefetch.invalidate()
            RouteSignalPrefetch.fetcher = { gate.await(); lights }
            val a = route("route-A")
            RouteSignalPrefetch.warm(scope, a)

            // While in flight: peek for this route and for an unrelated route both read
            // null WITHOUT cancelling or invalidating the owner's fetch.
            assertNull(RouteSignalPrefetch.peek(a.id))
            assertNull(RouteSignalPrefetch.peek("route-unrelated"))
            assertNull(RouteSignalPrefetch.peek(a.id), "peek must not disturb in-flight work")

            gate.complete(Unit)
            val awaited = withTimeout(5_000) { RouteSignalPrefetch.await(a.id) }
            assertEquals(lights, awaited, "owner await still receives the evidence peek left alone")

            // After landing, an unrelated peek still cannot destroy the owner's evidence.
            assertEquals(lights, RouteSignalPrefetch.peek(a.id))
            assertNull(RouteSignalPrefetch.peek("route-unrelated"))
            assertEquals(lights, RouteSignalPrefetch.peek(a.id))

            // Explicit owner invalidation via take on a mismatch DOES clear it, by design.
            assertNull(RouteSignalPrefetch.take("route-unrelated"))
            assertNull(RouteSignalPrefetch.peek(a.id), "take(mismatch) is the owner's explicit invalidation")
            assertNull(RouteSignalPrefetch.take(a.id))
        } finally {
            RouteSignalPrefetch.fetcher = originalFetcher
            RouteSignalPrefetch.invalidate()
            scope.cancel()
        }
    }

    @Test
    fun refreshGateIsBoundedAndLoadingAware() {
        val t0 = 1_800_000_000_000L
        assertTrue(TrafficRefreshPolicy.due(0L, t0, loading = false), "first refresh is due")
        assertFalse(TrafficRefreshPolicy.due(t0, t0, loading = false))
        assertFalse(TrafficRefreshPolicy.due(t0, t0 + 59_999L, loading = false))
        // J1: the boundary itself is due (>=) so a 60 s tick refreshes at 60 s, not 120 s.
        assertTrue(TrafficRefreshPolicy.due(t0, t0 + 60_000L, loading = false), "interval boundary is due (>=)")
        assertTrue(TrafficRefreshPolicy.due(t0, t0 + 60_001L, loading = false))
        assertFalse(
            TrafficRefreshPolicy.due(t0, t0 + 3_600_000L, loading = true),
            "an in-flight refresh suppresses duplicates however long ago the last one started",
        )
        assertEquals(60_000L, TrafficRefreshPolicy.INTERVAL_MS)
    }

    @Test
    fun planningAndGuidanceZoomFloorsStayReadableInTheirCameras() {
        // Planning overview (whole-route fit) reads lights from z11 with small caps;
        // guidance follow cameras (Stage D floor >= 14) keep the established gate.
        assertEquals(0, Signals.planningLimitForZoom(9.9))
        assertEquals(16, Signals.planningLimitForZoom(10.5))
        assertEquals(24, Signals.planningLimitForZoom(11.0))
        assertEquals(40, Signals.planningLimitForZoom(13.5))
        assertEquals(60, Signals.planningLimitForZoom(14.0))
        assertEquals(14.0, Signals.MIN_ZOOM)
        assertEquals(0, Signals.limitForZoom(13.9))
        assertTrue(Signals.limitForZoom(14.0) > 0)
    }
}
