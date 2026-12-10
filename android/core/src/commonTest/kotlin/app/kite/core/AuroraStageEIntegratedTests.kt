package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage E integrated seams (deterministic, source-level only — no runtime claim):
 * planning → Start → driven → reroute-adjacent transitions for signals, traffic
 * paint, the traveled seam, upcoming-step targeting and the follow camera band.
 */
class AuroraStageEIntegratedTests {
    private fun eastLine() = (0..6).map { LatLng(0.0, it * 500.0 / 111_320.0) }

    private fun man(type: ManeuverType, along: Double, silent: Boolean = false) = Maneuver(
        type, type.name, LatLng(0.0, along / 111_320.0), along, 0.0, silent = silent,
    )

    private fun route() = Route(
        mode = TravelMode.DRIVE,
        polyline = eastLine(),
        distanceMeters = 3000.0,
        typicalSeconds = 600.0,
        trafficSeconds = null,
        summary = null,
        maneuvers = mutableListOf(
            man(ManeuverType.DEPART, 0.0),
            man(ManeuverType.TURN_LEFT, 1000.0),
            man(ManeuverType.STRAIGHT, 1500.0, silent = true),
            man(ManeuverType.TURN_RIGHT, 2000.0),
            man(ManeuverType.ARRIVE, 3000.0),
        ),
        trafficSpans = listOf(TrafficSpan(1, 2200.0, 400.0)),
        measuredTrafficSpans = listOf(MeasuredTrafficSpan(TrafficSpan(2, 200.0, 600.0), 1_800_000_000_000L)),
        source = "valhalla",
        id = "integrated-route",
    )

    private fun sig(kind: RoadSignalKind, along: Double) = RoadSignal(
        id = "osm:${kind.key}:$along",
        kind = kind,
        location = LatLng(0.0, along / 111_320.0),
        alongMeters = along,
    )

    @Test
    fun planningToGuidanceSignalsAndTrafficShareOneRouteState() {
        val route = route()
        val signals = listOf(
            sig(RoadSignalKind.TRAFFIC_SIGNALS, 300.0),
            sig(RoadSignalKind.STOP_SIGN, 1200.0),
            sig(RoadSignalKind.TRAFFIC_SIGNALS, 2400.0),
        )
        val bounds = SignalBounds(0.01, 0.05, -0.01, -0.01)

        // Planning at whole-route overview zoom: verified traffic lights only, route order.
        val planning = Signals.planningLights(signals, bounds, zoom = 11.5)
        assertEquals(listOf(300.0, 2400.0), planning.signals.map { it.alongMeters })

        // Guidance at 500 m: the passed light drops, STOP ahead and the far light remain
        // (inside the 2.5 km lookahead), kinds stay mode-allowed for driving.
        val guided = Signals.forMode(
            Signals.selection(signals, emptyList(), bounds, zoom = 15.0, traveledMeters = 500.0).signals,
            TravelMode.DRIVE,
        )
        assertEquals(
            listOf(RoadSignalKind.STOP_SIGN, RoadSignalKind.TRAFFIC_SIGNALS),
            guided.sortedBy { it.alongMeters }.map { it.kind },
        )

        // One atomic traveled seam drives gray, blue and traffic clipping together:
        // jitter under the quantum cannot move any of them.
        val hold = RouteProgressHold(quantumMeters = 5.0)
        val key = "integrated-route:${Geo.revision(route.polyline)}"
        assertEquals(400.0, hold.update(key, 400.0, 3000.0), 1e-9)
        assertEquals(400.0, hold.update(key, 401.5, 3000.0), 1e-9)
        val intervals = RouteTraffic.intervals(route, traveledMeters = 400.0)
        assertEquals(400.0, intervals.first().startMeters, 1e-9, "measured span clipped at the seam")
        assertEquals(2, intervals.first().level)
        val plan = RouteTraffic.paintPlan(3000.0, 400.0, intervals)
        assertEquals(RoutePaintKind.DONE, plan.first().kind)
        assertEquals(400.0, plan.first().endMeters, 1e-9)
        assertEquals(RoutePaintKind.TRAFFIC, plan[1].kind)
        assertEquals(3000.0, plan.sumOf { it.endMeters - it.startMeters }, 1e-9)

        // Severity-only refresh: same bounds/geometry, new paint identity.
        val refreshed = route.copy(
            measuredTrafficSpans = listOf(MeasuredTrafficSpan(TrafficSpan(3, 200.0, 600.0), 1_800_000_060_000L)),
        )
        assertNotEquals2(
            RouteTraffic.paintKey(route, 400.0, trafficOn = true),
            RouteTraffic.paintKey(refreshed, 400.0, trafficOn = true),
        )
        assertEquals(
            RouteTraffic.intervals(route, 400.0).map { it.startMeters to it.endMeters },
            RouteTraffic.intervals(refreshed, 400.0).map { it.startMeters to it.endMeters },
        )
        assertEquals(route.polyline, refreshed.polyline, "flow refresh never moves geometry")
    }

    @Test
    fun upcomingRowAndCameraBandFollowTheSameNextAction() {
        val route = route()
        val steps = UpcomingSteps.after(route, primaryIndex = 1, alongMeters = 400.0)
        assertEquals(listOf(3, 4), steps.map { it.index })
        assertEquals(listOf(1600.0, 2600.0), steps.map { it.distanceMeters })

        val shown = listOf(0, 1, 3, 4)
        assertEquals(3, UpcomingSteps.previewTarget(shown, livePos = 1, tappedIndex = 3))
        assertNull(UpcomingSteps.previewTarget(shown, livePos = 1, tappedIndex = 1))

        // Follow camera: far before the first turn, close at it, far again after passing
        // (new action identity reclassifies instead of inheriting CLOSE hysteresis).
        val policy = DriveCameraPolicy()
        val far = policy.view("integrated-route:0:1:1000", 13.4, 2600.0, ManeuverType.TURN_LEFT)
        assertEquals(NavCameraBand.FAR, policy.band)
        val close = policy.view("integrated-route:0:1:1000", 13.4, 60.0, ManeuverType.TURN_LEFT)
        assertEquals(NavCameraBand.CLOSE, policy.band)
        assertTrue(close.across < far.across)
        val afterPass = policy.view("integrated-route:0:3:2000", 13.4, 1600.0, ManeuverType.TURN_RIGHT)
        assertEquals(NavCameraBand.FAR, policy.band)
        assertTrue(afterPass.across > close.across)
    }

    private fun assertNotEquals2(a: String, b: String) {
        assertTrue(a != b, "expected different paint keys: $a")
    }
}
