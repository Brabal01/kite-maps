package app.kite.core

import kotlin.math.abs
import kotlin.test.*

class NavZoomTests {
    private val mph30 = 13.4
    private val mph70 = 31.3
    private val base = LatLng(49.5930, 17.2510)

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
    fun navigationStrokeIsModestlyWiderWithoutBreakingTheThinnerRoles() {
        assertEquals(6.7, RouteLineScale.NAVIGATION_CORE_WIDTH, 0.0001)
        val nav = RouteLineScale.width(RouteLineScale.NAVIGATION_CORE_WIDTH, 16.0)
        assertTrue(nav > RouteLineScale.width(RouteLineScale.NAVIGATION_CORE_WIDTH - 0.5, 16.0))
        assertTrue(nav > RouteLineScale.width(TransitStyle.WALK_WIDTH, 16.0))
        assertTrue(nav > RouteLineScale.width(4.8, 16.0), "alternatives remain slimmer")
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

    @Test
    fun theLivePanelAnchorKeepsTheWholePuckAboveThePanelAcrossDragAndLook() {
        val puckHalf = NavHudLayout.PUCK_HALF_DP
        val clearance = NavHudLayout.PANEL_CLEARANCE_DP
        // Representative iPhone heights and collapsed, mid-drag, expanded and maximal sheets.
        for (height in listOf(667f, 844f, 932f)) {
            for (bottom in listOf(42f, 84f, 126f, 200f, 300f, 490f, height * 0.72f).distinct()) {
                for (north in listOf(0f, 1f)) {
                    val anchor = NavHudLayout.anchor(height, bottom, north)
                    val panelTop = height - bottom
                    assertTrue(
                        anchor.centerY + puckHalf + clearance <= panelTop + 0.01f,
                        "puck overlaps panel: h=$height bottom=$bottom north=$north center=${anchor.centerY} top=$panelTop",
                    )
                    assertTrue(anchor.topPadding >= 0f)
                    // The camera's padded target centre is exactly the puck centre.
                    assertEquals(anchor.centerY, (anchor.topPadding + panelTop) / 2f, 0.02f)
                }
            }
        }
    }

    @Test
    fun aVisiblePanelHeightIsTheFollowInsetImmediatelyWithNoSettleCorrection() {
        // The UI writes this value in the same composition as the animated sheet height. A drag from
        // collapsed to expanded must therefore change the anchor on the first update and stay there.
        val collapsed = NavHudLayout.bottomInsetDp(84f, 34f)
        val expanded = NavHudLayout.bottomInsetDp(300f, 34f)
        assertEquals(124f, collapsed, 0.01f, "84 dp sheet + 34 dp safe area + 6 dp sheet gap")
        assertEquals(340f, expanded, 0.01f)
        val collapsedAnchor = NavHudLayout.anchor(844f, collapsed)
        val expandedAnchor = NavHudLayout.anchor(844f, expanded)
        assertTrue(expandedAnchor.centerY < collapsedAnchor.centerY, "a taller panel must lift the puck in the same call")
        // No second correction: the expanded anchor is already the final anchor.
        assertEquals(expandedAnchor, NavHudLayout.anchor(844f, expanded))
    }

    @Test
    fun theAppleCameraTargetProjectsToTheSameSharedPuckCentre() {
        val width = 390.0
        val height = 844.0
        val zoom = 17.0
        val distance = AppleCameraMath.distanceForZoom(zoom, base.lat, width, height)
        for (bottom in listOf(124f, 340f, 490f)) {
            val anchor = NavHudLayout.anchor(height.toFloat(), bottom)
            for (pitch in listOf(0.0, 35.0, 50.0, 65.0)) {
                val target = AppleCameraMath.adjustedCenter(
                    base.lat, base.lng, zoom, bearing = 24.0, pitch = pitch,
                    topPad = anchor.topPadding.toDouble(), bottomPad = anchor.bottomPadding.toDouble(),
                    widthPt = width, heightPt = height,
                )
                val shifted = LatLng(target.lat, target.lng)
                val shift = base.distanceTo(shifted)
                val forward = abs(Geo.signedGap(24.0, Geo.bearing(base, shifted))) < 1.0
                val projected = AppleCameraMath.projectedOffsetPoints(
                    if (forward) shift else -shift, distance, pitch, height,
                )
                assertEquals(anchor.centerY - height / 2.0, projected, 3.0,
                    "Apple camera and Compose puck diverged at bottom=$bottom pitch=$pitch")
            }
        }
    }

    @Test
    fun aNarrowMapKitFovCalibratesToTheHardPanelAnchorInTwoSteps() {
        val width = 390.0
        val height = 844.0
        val zoom = 17.0
        val topPad = 590.8
        val bottomPad = 124.0
        val desired = AppleCameraMath.followAnchorY(height, topPad, bottomPad)
        val target = desired - height / 2.0
        val distance = AppleCameraMath.distanceForZoom(zoom, base.lat, width, height)

        fun actualWithScale(pitch: Double, scale: Double): Double {
            val targetPoint = AppleCameraMath.adjustedCenter(
                base.lat, base.lng, zoom, bearing = 0.0, pitch = pitch,
                topPad = topPad, bottomPad = bottomPad, widthPt = width, heightPt = height,
                shiftScale = scale,
            )
            val shifted = LatLng(targetPoint.lat, targetPoint.lng)
            val meters = base.distanceTo(shifted)
            val forward = abs(Geo.signedGap(0.0, Geo.bearing(base, shifted))) < 1.0
            // Simulate a real host whose effective vertical FOV is 20°, i.e. 1.5× narrower than
            // MapKit's modelled 30°; this is the Fotka 3 displacement.
            return AppleCameraMath.projectedOffsetPoints(
                if (forward) meters else -meters, distance, pitch, height, verticalFovDegrees = 20.0,
            )
        }

        for (pitch in listOf(0.0, 50.0)) {
            var scale = 1.0
            var actual = actualWithScale(pitch, scale)
            var steps = 0
            while (abs(actual - target) > 1.5 && steps < 2) {
                scale = AppleCameraMath.calibratedShiftScale(scale, target, actual)
                actual = actualWithScale(pitch, scale)
                steps++
            }
            assertTrue(steps <= 2, "20° host projection did not converge in two steps at pitch $pitch")
            assertEquals(target, actual, 1.5, "calibrated puck missed the desired anchor at pitch $pitch")
            assertTrue(scale in AppleCameraMath.MIN_SHIFT_SCALE..AppleCameraMath.MAX_SHIFT_SCALE)
            // Cached scale: the next frame needs one camera set and no correction.
            assertEquals(target, actualWithScale(pitch, scale), 1.5)
        }

        assertEquals(0, AppleCameraMath.shiftScaleBucket(0.0))
        assertEquals(1, AppleCameraMath.shiftScaleBucket(10.0))
        assertEquals(2, AppleCameraMath.shiftScaleBucket(30.0))
        assertEquals(3, AppleCameraMath.shiftScaleBucket(50.0))
        assertEquals(2.0, AppleCameraMath.calibratedShiftScale(1.0, 100.0, 1.0), 0.0001)
        assertEquals(0.25, AppleCameraMath.calibratedShiftScale(1.0, 1.0, 100.0), 0.0001)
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

    @Test fun nextLimitChangeSupportsIncreasesAndDecreasesWithoutGuessing() {
        val route = Route(TravelMode.DRIVE, emptyList(), 5_000.0, 300.0, null, null, mutableListOf(), source = "test",
            speedLimits = listOf(
                SpeedLimit(0.0, 50.0), SpeedLimit(500.0, 90.0), SpeedLimit(900.0, null),
                SpeedLimit(1_200.0, 30.0),
            ))
        assertEquals(90.0, route.nextLimitChange(100.0, 500.0)?.kmh)
        assertNull(route.nextLimitChange(100.0, 300.0))
        assertNull(route.nextLimitChange(700.0, 500.0), "an unknown next entry is ambiguous")
        assertNull(route.nextLimitChange(1_000.0, 300.0), "an unknown current limit cannot be a base")

        val clear = Route(TravelMode.DRIVE, emptyList(), 5_000.0, 300.0, null, null, mutableListOf(), source = "test",
            speedLimits = listOf(
                SpeedLimit(0.0, 90.0), SpeedLimit(500.0, 50.0),
                SpeedLimit(1_000.0, 50.0), SpeedLimit(1_400.0, 90.0),
            ))
        assertEquals(50.0, clear.nextLimitChange(100.0, 500.0)?.kmh)
        assertEquals(90.0, clear.nextLimitChange(1_100.0, 500.0)?.kmh, "an increase is a valid change")
        assertEquals(1_400.0, clear.nextLimitChange(900.0, 500.0)?.startMeters,
            "a repeated 50 is not a change; the next confirmed change is the 90")
        assertNull(clear.nextLimitChange(1_500.0, 500.0), "a passed boundary is not previewed")
        // The original drop-only API keeps its narrower contract.
        assertEquals(50.0, clear.nextLimitDrop(100.0, 500.0)?.kmh)
        assertNull(clear.nextLimitDrop(1_100.0, 500.0))

        // A reroute starts a new kilometrage: the preview rebases to the new route, never the old one.
        val rebased = clear.copy(
            distanceMeters = 2_000.0,
            speedLimits = listOf(SpeedLimit(0.0, 50.0), SpeedLimit(300.0, 90.0)),
        )
        assertEquals(90.0, rebased.nextLimitChange(100.0, 300.0)?.kmh)
        assertEquals(300.0, rebased.nextLimitChange(100.0, 300.0)?.startMeters)
        assertEquals(1_400.0, clear.nextLimitChange(1_100.0, 500.0)?.startMeters,
            "the old route's boundary is not reused after a reroute")
    }

    @Test fun limitSignageIsReadAndFormattedInMetricAndImperialUnits() {
        assertEquals(50.0, Overpass.maxspeedKmh("50 km/h")!!, 0.01)
        assertEquals(50.0, Overpass.maxspeedKmh("50")!!, 0.01)
        assertEquals(48.28, Overpass.maxspeedKmh("30 mph")!!, 0.01)
        assertEquals(112.65, Overpass.maxspeedKmh("70 mph")!!, 0.01)
        assertNull(Overpass.maxspeedKmh("none"))
        assertNull(Overpass.maxspeedKmh("DE:urban"))

        // A unitless British maxspeed is the posted mph; elsewhere the same number stays km/h.
        val eastleigh = LatLng(50.9, -1.3)
        val prague = LatLng(50.08, 14.44)
        assertEquals(48.28, Overpass.britishLimit(30.0, eastleigh)!!, 0.01)
        assertEquals(30.0, Overpass.britishLimit(30.0, prague)!!, 0.01)

        // The same imperial signage feeds the preview: 30 mph becomes a sourced 50 mph increase.
        val mphRoute = Route(TravelMode.DRIVE, emptyList(), 2_000.0, 200.0, null, null, mutableListOf(),
            source = "osm", speedLimits = listOf(
                SpeedLimit(0.0, Overpass.maxspeedKmh("30 mph")!!),
                SpeedLimit(300.0, Overpass.maxspeedKmh("50 mph")!!),
            ))
        assertEquals(80.47, mphRoute.nextLimitChange(100.0, 300.0)?.kmh!!, 0.01)
    }
}
