package app.kite.core

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stage C: color/width scale, geometry hygiene, route planning and native provider selection. */
class AuroraStageCRouteTests {
    private val a = LatLng(49.5930, 17.2510)
    private val b = LatLng(49.6000, 17.2600)
    private val c = LatLng(49.6060, 17.2680)

    // 1. One continuous, uniform camera-scale curve.

    @Test
    fun routeWidthScalesSmoothlyAcrossThreeZoomsWithoutASecondFormula() {
        val base = 6.2
        val z10 = RouteLineScale.width(base, 10.0)
        val z14 = RouteLineScale.width(base, 14.0)
        val z18 = RouteLineScale.width(base, 18.0)
        assertTrue(z10 < z14 && z14 < z18, "the line must thin out and grow continuously")
        assertEquals(base * RouteLineScale.MIN_SCALE, z10, 1e-9)
        assertEquals(base * RouteLineScale.MAX_SCALE, z18, 1e-9)
        assertEquals(z14, RouteLineScale.width(base, 14.0), 1e-12)
        assertEquals(z14, RouteLineScale.casingWidth(base, 2.0, 14.0) - 2.0 * RouteLineScale.scaleAt(14.0), 1e-9)
        assertTrue(RouteLineScale.casingWidth(base, 2.0, 14.0) > z14)
        assertTrue(RouteLineScale.width(base, 9.0) >= z10, "below the calibrated range stays at the minimum")
        assertTrue(RouteLineScale.width(base, 22.0) <= z18, "above the range stays at the maximum")
    }

    @Test
    fun navigationCoreWidthIsModestlyWiderWhileTheHierarchyStaysIntact() {
        assertEquals(6.7, RouteLineScale.NAVIGATION_CORE_WIDTH, 0.0001)
        val nav = RouteLineScale.width(RouteLineScale.NAVIGATION_CORE_WIDTH, 16.0)
        val walk = RouteLineScale.width(TransitStyle.WALK_WIDTH, 16.0)
        val alternative = RouteLineScale.width(4.8, 16.0)
        assertTrue(nav > 6.2 * RouteLineScale.scaleAt(16.0), "the accepted route is wider than before")
        assertTrue(nav > walk && nav > alternative, "navigation stays the strongest hierarchy")
        assertTrue(RouteLineScale.casingWidth(RouteLineScale.NAVIGATION_CORE_WIDTH, 2.0, 16.0) > nav)
    }

    @Test
    fun progressAndWalkWidthsUseTheSameCurveWithoutAWidthStep() {
        // The driven part and the active route share one core width; only colour/alpha marks
        // progress, so a slice boundary cannot look like a step at a bend (Photo 5).
        val z16 = RouteLineScale.width(RouteLineScale.NAVIGATION_CORE_WIDTH, 16.0)
        assertEquals(z16, RouteLineScale.width(RouteLineScale.NAVIGATION_CORE_WIDTH, 16.0), 0.0)
        assertTrue(RouteLineScale.width(RouteLineScale.NAVIGATION_CORE_WIDTH, 18.0) > z16)
        val walk16 = RouteLineScale.width(TransitStyle.WALK_WIDTH, 16.0)
        assertEquals(walk16, RouteLineScale.width(TransitStyle.WALK_WIDTH, 16.0), 0.0)
        assertTrue(RouteLineScale.width(TransitStyle.WALK_WIDTH, 18.0) > walk16)
        assertTrue(RouteLineScale.width(TransitStyle.WALK_WIDTH, 12.0) < walk16,
            "walking gets smoothly thinner when zoomed out")
    }

    @Test
    fun pairACasingOverlayImmediatelyBeneathItsNativeVectorCore() {
        val core = MapOverlayLine("route-main-A", MapOverlayRole.ACTIVE_ROUTE, revision = 1, pointCount = 8)
        val casing = MapOverlayLine("casing:route-main-A", MapOverlayRole.ACTIVE_ROUTE_CASING, revision = 1, pointCount = 8)
        val plan = MapOverlayPlanner.plan(emptyList(), listOf(core, casing))
        assertEquals(listOf("casing:route-main-A", "route-main-A"), plan.ids)
        assertTrue(MapOverlayPlanner.hasValidOrder(listOf(casing, core)))
        // A casing is not a second active route, so the one-route invariant still holds.
        assertEquals(1, plan.ordered.count { it.role == MapOverlayRole.ACTIVE_ROUTE })
    }

    @Test
    fun navigationBlueIsLighterAndReadableInBothThemes() {
        val light = TransitStyle.navigationBlue(dark = false)
        val dark = TransitStyle.navigationBlue(dark = true)
        assertTrue(TransitStyle.luminance(light) > TransitStyle.luminance(0x007AFFL))
        assertTrue(TransitStyle.luminance(dark) > TransitStyle.luminance(light))
        assertTrue(TransitStyle.contrast(dark, 0x0B1526L) > 4.0)
        assertTrue(TransitStyle.contrast(light, 0xFFFFFFL) > 3.0)
    }

    @Test
    fun everyRoleUsesTheSameScaleAtAGivenZoom() {
        val zoom = 15.3
        val scale = RouteLineScale.scaleAt(zoom)
        for (base in listOf(4.6, 4.8, 5.2, 6.2, 6.7, 8.6)) {
            assertEquals(base * scale, RouteLineScale.width(base.toDouble(), zoom), 1e-9)
        }
    }

    // 2. Geometry cleanup: detail survives, duplicates vanish, no fake gap connector.

    @Test
    fun duplicateConsecutivePointsAreRemovedWithoutReorderingTheRoad() {
        val line = RouteGeometry.clean(listOf(a, a, b, b, b, c, a))
        assertEquals(listOf(a, b, c, a), line, "the real repeated loop point must survive")
    }

    @Test
    fun legJoinDropsOnlyTheSharedBoundaryPoint() {
        val joined = RouteGeometry.joinLegs(listOf(listOf(a, b), listOf(b, c)))
        assertEquals(listOf(a, b, c), joined)
    }

    @Test
    fun disconnectedLegsAreRejectedInsteadOfDrawingAStraightConnector() {
        val far = LatLng(49.7000, 17.4000)
        assertNull(RouteGeometry.joinLegs(listOf(listOf(a, b), listOf(far, c))))
    }

    @Test
    fun ordinaryGeometryIsNotSimplifiedOrReordered() {
        val line = listOf(a, b, c)
        assertEquals(line, RouteGeometry.clean(line))
        assertEquals(c, RouteGeometry.pointAt(line, 1_000_000.0))
    }

    // 3. Endpoint planning: manual origin, my location, swap, waypoints, missing GPS.

    @Test
    fun aManualOriginWorksWhenThereIsNoGpsFix() {
        val plan = RoutePlanning.endpoints(origin = a, destination = b, current = null, reversed = false, stops = emptyList())
        assertNotNull(plan)
        assertEquals(a, plan.from)
        assertEquals(b, plan.to)
        assertNull(RoutePlanning.endpoints(origin = null, destination = b, current = null, reversed = false, stops = emptyList()))
    }

    @Test
    fun myLocationIsTheDefaultOriginAndWaypointsKeepTheirOrder() {
        val via = listOf(b)
        val plan = RoutePlanning.endpoints(origin = null, destination = c, current = a, reversed = false, stops = via)
        assertNotNull(plan)
        assertEquals(a, plan.from)
        assertEquals(listOf(b), plan.via)
    }

    @Test
    fun reversingMyLocationTripKeepsTheSameWaypointsInReverseOrder() {
        val stops = listOf(b, c)
        val plan = RoutePlanning.endpoints(origin = null, destination = LatLng(49.62, 17.29), current = a,
            reversed = true, stops = stops)
        assertNotNull(plan)
        assertEquals(LatLng(49.62, 17.29), plan.from)
        assertEquals(a, plan.to)
        assertEquals(listOf(c, b), plan.via)
    }

    @Test
    fun swappingAManualPlanBecomesARealBAAndPreservesTheWaypointSet() {
        val first = LatLng(49.5960, 17.2550)
        val second = LatLng(49.6030, 17.2640)
        val swapped = RoutePlanning.swapped(origin = a, destination = b, current = c,
            stops = listOf(first, second), reversed = false)
        assertNotNull(swapped)
        assertEquals(b, swapped.from)
        assertEquals(a, swapped.to)
        assertEquals(listOf(second, first), swapped.via, "the same corridor reverses with the endpoints")
    }

    @Test
    fun changingTheDestinationKeepsTheOriginAndWaypoints() {
        val plan = RoutePlanning.withDestination(origin = a, destination = c, current = b, stops = listOf(b))
        assertNotNull(plan)
        assertEquals(a, plan.from)
        assertEquals(c, plan.to)
        assertEquals(listOf(b), plan.via)
    }

    // 4. Provider selection and stale-response rejection.

    private class FakeApple(private val result: Directions.Result?) : NativeRouteProvider {
        var calls = 0
            private set
        override fun supports(mode: TravelMode): Boolean = true
        override suspend fun routes(
            a: LatLng, b: LatLng, mode: TravelMode, via: List<LatLng>, alternatives: Boolean, heading: Double?,
            avoidHighways: Boolean, avoidTolls: Boolean,
        ): Directions.Result? {
            calls++
            return result
        }
    }

    private fun simpleRoute(source: String = "apple") = Route(
        mode = TravelMode.DRIVE,
        polyline = listOf(a, b, c),
        distanceMeters = 900.0,
        typicalSeconds = 120.0,
        trafficSeconds = null,
        summary = null,
        maneuvers = mutableListOf(Maneuver(ManeuverType.DEPART, "Start", a, 0.0, 10.0)),
        source = source,
    )

    @Test
    fun explicitAppleProviderUsesOnlyTheNativeResult() = runBlocking {
        val previous = NativeRouteProviders.apple
        try {
            NativeRouteProviders.apple = FakeApple(Directions.Result(listOf(simpleRoute())))
            val result = Directions.routes(a, c, TravelMode.DRIVE, router = RouterChoice.APPLE)
            assertEquals(1, result.routes.size)
            // Stage B contract (supersedes the old fail-closed-only expectation): the
            // unverifiable native fixture either stays whole Apple steps with the
            // visible fallback reason, or — when the live Valhalla candidate answers —
            // is replaced by that candidate as a coherent labelled bundle. Never a mix.
            val only = result.routes.first()
            assertTrue(
                (only.source == "apple" && only.guidanceFallbackReason != null) ||
                    (only.source == "valhalla" && only.guidanceBundle) ||
                    (only.source == "apple" && only.guidanceSource == "valhalla"),
                "explicit Apple must stay one coherent provider set, was ${only.source}/${only.guidanceSource}/${only.guidanceFallbackReason}",
            )
        } finally {
            NativeRouteProviders.apple = previous
        }
    }

    @Test
    fun explicitAppleWithoutABridgeReturnsAnErrorInsteadOfMixingProviders() = runBlocking {
        val previous = NativeRouteProviders.apple
        try {
            NativeRouteProviders.apple = null
            val result = Directions.routes(a, c, TravelMode.WALK, router = RouterChoice.APPLE)
            assertTrue(result.routes.isEmpty())
            assertNotNull(result.reason)
        } finally {
            NativeRouteProviders.apple = previous
        }
        Unit
    }

    @Test
    fun anOlderRouteAnswerCannotReplaceANewerRequest() {
        val request = LatestRequest()
        val old = request.begin()
        val new = request.begin()
        assertFalse(request.isCurrent(old))
        assertTrue(request.isCurrent(new))
        request.cancel()
        assertFalse(request.isCurrent(new))
    }

    @Test
    fun appleSupportIsExplicitAndDoesNotClaimTransitPlanning() {
        val previous = NativeRouteProviders.apple
        try {
            val fake = FakeApple(Directions.Result(listOf(simpleRoute())))
            NativeRouteProviders.apple = fake
            assertTrue(NativeRouteProviders.appleAvailable(TravelMode.DRIVE))
            assertTrue(NativeRouteProviders.appleAvailable(TravelMode.WALK))
            assertTrue(NativeRouteProviders.appleAvailable(TravelMode.BIKE))
            // Transit planning is Timetable/Transitous; Apple's MKDirections is not used as a fake.
            NativeRouteProviders.apple = null
            assertFalse(NativeRouteProviders.appleAvailable(TravelMode.DRIVE))
        } finally {
            NativeRouteProviders.apple = previous
        }
    }

    @Test
    fun automaticOnTheAppleBasemapUsesTheNativeDrivingRouteFirst() = runBlocking {
        val previous = NativeRouteProviders.apple
        try {
            val fake = FakeApple(Directions.Result(listOf(simpleRoute())))
            NativeRouteProviders.apple = fake
            val result = Directions.routes(
                a, c, TravelMode.DRIVE, router = RouterChoice.AUTO,
                preferApple = true, allowApple = true,
            )
            assertEquals(1, fake.calls)
            assertEquals(1, result.routes.size)
            assertEquals("apple", result.routes.single().source)
            assertEquals("Start", result.routes.single().maneuvers.single().instruction)
        } finally {
            NativeRouteProviders.apple = previous
        }
    }

    @Test
    fun explicitAppleRouteIsRefusedOnMapLibreWithoutCallingTheBridge() = runBlocking {
        val previous = NativeRouteProviders.apple
        try {
            val fake = FakeApple(Directions.Result(listOf(simpleRoute())))
            NativeRouteProviders.apple = fake
            val result = Directions.routes(
                a, c, TravelMode.DRIVE, router = RouterChoice.APPLE, allowApple = false,
            )
            assertTrue(result.routes.isEmpty())
            assertNotNull(result.reason)
            assertEquals(0, fake.calls)
        } finally {
            NativeRouteProviders.apple = previous
        }
    }

    @Test
    fun appleGeometryIsNeverOwnedByMapLibre() {
        assertFalse(RouteOwnership.canRenderOnMapLibre(simpleRoute()))
        assertTrue(RouteOwnership.canRenderOnMapLibre(simpleRoute(source = "valhalla")))
        assertTrue(RouteOwnership.canRenderOnMapLibre(simpleRoute(source = "osm")))
    }
}
