package app.kite.core

import kotlin.math.abs
import kotlin.test.*

class NavZoomTests {
    private val mph30 = 13.4
    private val mph70 = 31.3

    @Test fun normalBetweenTurns() {
        val v = NavZoom.view(mph30, 500.0, ManeuverType.TURN_LEFT, true)
        assertEquals(702.0, v.across, 1.0)
        assertEquals(50.0, v.pitch)
    }
    @Test fun pullsBackOnLongStretch() {
        val v = NavZoom.view(mph70, 5000.0, ManeuverType.RAMP_LEFT, true)
        assertEquals(1549.0, v.across, 1.0)
        assertEquals(55.0, v.pitch)
    }
    @Test fun zoomsInBeforeTurn() {
        val far = NavZoom.view(mph30, 300.0, ManeuverType.TURN_LEFT, true)
        val mid = NavZoom.view(mph30, 180.0, ManeuverType.TURN_LEFT, true)
        val close = NavZoom.view(mph30, 50.0, ManeuverType.TURN_LEFT, true)
        assertTrue(far.across > mid.across && mid.across > close.across)
        assertEquals(330.0, close.across, 0.1)
        assertEquals(35.0, close.pitch)
    }
    @Test fun motorwayExitStaysFurtherOut() {
        val v = NavZoom.view(mph70, 50.0, ManeuverType.RAMP_LEFT, true)
        assertEquals(mph70 * 14, v.across, 0.1)
    }
    @Test fun noCloseInForStraightOrArrive() {
        assertEquals(50.0, NavZoom.view(mph30, 100.0, ManeuverType.STRAIGHT, true).pitch)
        assertEquals(50.0, NavZoom.view(mph30, 100.0, ManeuverType.ARRIVE, true).pitch)
    }
    @Test fun roundaboutStaysClose() {
        assertEquals(330.0, NavZoom.view(mph30, 50.0, ManeuverType.ROUNDABOUT, true).across, 0.1)
        assertTrue(NavZoom.view(mph30, 340.0, ManeuverType.ROUNDABOUT, true).across <= 380.0)
    }
    @Test fun walking() {
        // The old fixed 300 m frame is replaced by a live profile: context early, junction detail late.
        val far = NavZoom.view(1.4, 230.0, ManeuverType.TURN_LEFT, TravelMode.WALK)
        val mid = NavZoom.view(1.4, 150.0, ManeuverType.TURN_LEFT, TravelMode.WALK)
        val near = NavZoom.view(1.4, 70.0, ManeuverType.TURN_LEFT, TravelMode.WALK)
        val turn = NavZoom.view(1.4, 25.0, ManeuverType.TURN_LEFT, TravelMode.WALK)
        assertTrue(far.across >= mid.across, "context at 230 m")
        assertTrue(mid.across > near.across && near.across > turn.across, "continuously closer")
        assertTrue(far.across in 225.0..245.0, "wide walking context, was ${far.across}")
        assertTrue(turn.across in 20.0..45.0, "detail at the junction, was ${turn.across}")
        assertEquals(42.0, turn.pitch)
    }

    @Test
    fun walkStrokeIsUniformAtOneZoomAndSmoothlyThinnerWhenZoomedOut() {
        val near = RouteLineScale.width(TransitStyle.WALK_WIDTH, 16.0)
        val mid = RouteLineScale.width(TransitStyle.WALK_WIDTH, 14.0)
        val wide = RouteLineScale.width(TransitStyle.WALK_WIDTH, 11.0)
        assertEquals(near, RouteLineScale.width(TransitStyle.WALK_WIDTH, 16.0), 0.0)
        assertTrue(wide < mid && mid < near, "walk width thins continuously with camera distance")
        assertTrue(RouteLineScale.width(TransitStyle.WALK_WIDTH, 18.0) > near)
        // Guided MHD walk uses the active route core, without changing the walk's own base.
        assertTrue(RouteLineScale.width(RouteLineScale.NAVIGATION_CORE_WIDTH, 14.0) > mid)
    }

    @Test fun walkingStaysContinuousAcrossTheApproach() {
        var last = NavZoom.view(1.4, 250.0, ManeuverType.TURN_RIGHT, TravelMode.WALK).across
        var d = 248.0
        while (d >= 0.0) {
            val now = NavZoom.view(1.4, d, ManeuverType.TURN_RIGHT, TravelMode.WALK).across
            assertTrue(now <= last + 0.01, "must not widen while approaching: $d")
            assertTrue(last - now < 6.0, "no zoom jump at $d")
            last = now
            d -= 2.0
        }
    }

    @Test fun cyclingKeepsMoreContextThanWalking() {
        val walk = NavZoom.view(5.5, 200.0, ManeuverType.TURN_LEFT, TravelMode.WALK)
        val bike = NavZoom.view(5.5, 200.0, ManeuverType.TURN_LEFT, TravelMode.BIKE)
        assertTrue(bike.across > walk.across * 1.6, "bike ${bike.across} vs walk ${walk.across}")
        assertEquals(70.0, NavZoom.view(6.0, 20.0, ManeuverType.TURN_LEFT, TravelMode.BIKE).across)
    }

    @Test fun shortSuccessiveTurnsDoNotPumpTheProfile() {
        val first = NavZoom.view(1.4, 18.0, ManeuverType.TURN_LEFT, TravelMode.WALK).across
        val second = NavZoom.view(1.4, 12.0, ManeuverType.TURN_RIGHT, TravelMode.WALK).across
        assertTrue(abs(first - second) < 5.0)
        // An oscillating fix around one boundary must stay inside the same narrow band.
        val values = listOf(149.0, 151.0, 149.5, 150.5).map {
            NavZoom.view(1.4, it, ManeuverType.TURN_LEFT, TravelMode.WALK).across
        }
        assertTrue(values.max() - values.min() < 6.0)
    }

    @Test fun drivingRoundaboutAndLongApproach() {
        val far = NavZoom.view(13.4, 900.0, ManeuverType.ROUNDABOUT, TravelMode.DRIVE)
        val close = NavZoom.view(13.4, 60.0, ManeuverType.ROUNDABOUT, TravelMode.DRIVE)
        assertTrue(far.across > close.across)
        assertTrue(close.across <= 380.0)
        assertTrue(NavZoom.view(0.0, 40.0, ManeuverType.TURN_LEFT, TravelMode.DRIVE).across >= 330.0)
    }

    @Test fun zoomSettingAndLook() {
        val v = NavZoom.View(700.0, 50.0)
        assertEquals(490.0, v.applying(MapZoom.CLOSER, MapLook.TILTED).across, 0.1)
        assertEquals(980.0, v.applying(MapZoom.WIDER, MapLook.TILTED).across, 0.1)
        assertEquals(v, v.applying(MapZoom.NORMAL, MapLook.TILTED))
        assertEquals(0.0, v.applying(MapZoom.NORMAL, MapLook.FLAT).pitch, 0.0)
        assertEquals(0.0, v.applying(MapZoom.NORMAL, MapLook.NORTH).pitch, 0.0)
        assertEquals(MapLook.FLAT, MapLook.TILTED.next)
        assertEquals(MapLook.NORTH, MapLook.FLAT.next)
        assertEquals(MapLook.TILTED, MapLook.NORTH.next)
        assertEquals(MapZoom.NORMAL, MapZoom.of(null))
        assertEquals(MapLook.NORTH, MapLook.of("north"))
    }

    @Test fun nextLimitDrop() {
        val r = Route(TravelMode.DRIVE, emptyList(), 5000.0, 300.0, null, null, mutableListOf(), source = "osm",
            speedLimits = listOf(SpeedLimit(0.0, 96.6), SpeedLimit(1000.0, 48.3), SpeedLimit(2000.0, null),
                SpeedLimit(3000.0, 32.2), SpeedLimit(4000.0, 64.4)))
        assertEquals(48.3, r.nextLimitDrop(700.0, 400.0)?.kmh)
        assertNull(r.nextLimitDrop(100.0, 400.0))
        assertNull(r.nextLimitDrop(1800.0, 400.0))
        assertNull(r.nextLimitDrop(2800.0, 400.0))
        assertNull(r.nextLimitDrop(3800.0, 400.0))
        assertEquals(469.5, NavZoom.limitHeadsUp(31.3), 0.1)
        assertEquals(200.0, NavZoom.limitHeadsUp(5.0), 0.0)
    }
}
