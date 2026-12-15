package app.kite.core

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage C-1b, C3. One palette and one label/hit policy for both renderers: cyan selected,
 * violet / contrasting blue alternatives, casing for every basemap, distinct non-overlapping
 * time labels and a shared-corridor hit rule that cannot let a buried alternative win silently.
 */
class AuroraStageC3RouteStyleTests {
    private fun route(id: String, line: List<LatLng>, seconds: Double = 600.0, meters: Double = 5_000.0): Route =
        Route(
            mode = TravelMode.DRIVE,
            polyline = line,
            distanceMeters = meters,
            typicalSeconds = seconds,
            trafficSeconds = null,
            summary = null,
            maneuvers = mutableListOf(),
            source = "osm",
            id = id,
        )

    private fun red(c: Long) = ((c shr 16) and 0xFF).toInt()
    private fun green(c: Long) = ((c shr 8) and 0xFF).toInt()
    private fun blue(c: Long) = (c and 0xFF).toInt()

    // --------------------------------------------------------------- palette

    @Test
    fun selectedRouteIsCyanAndReadableOnEveryBasemap() {
        val light = RouteAlternativeStyle.selected(RouteBackdrop.LIGHT)
        val dark = RouteAlternativeStyle.selected(RouteBackdrop.DARK)
        val satellite = RouteAlternativeStyle.selected(RouteBackdrop.SATELLITE)

        assertEquals(RouteAlternativeStyle.SELECTED_LIGHT, light.core)
        assertTrue(TransitStyle.contrast(light.core, TransitStyle.LIGHT_GROUND) >= 3.0,
            "light cyan needs >=3:1 on the light ground: ${TransitStyle.contrast(light.core, TransitStyle.LIGHT_GROUND)}")
        assertTrue(TransitStyle.contrast(dark.core, TransitStyle.DARK_GROUND) >= 4.5,
            "dark cyan needs >=4.5:1 on the dark ground")
        // Cyan still reads as cyan: blue > green > red on every basemap.
        for (paint in listOf(light, dark, satellite)) {
            assertTrue(blue(paint.core) > green(paint.core), "blue > green: $paint")
            assertTrue(green(paint.core) > red(paint.core), "green > red: $paint")
            assertTrue(paint.casingWidth > paint.coreWidth, "casing must be wider: $paint")
        }
        // Satellite rides on arbitrary imagery: the protective casing is black and wider.
        assertEquals(0x000000L, satellite.casing)
        assertTrue(satellite.casingWidth - satellite.coreWidth >
            light.casingWidth - light.coreWidth)
        assertNotEquals(light.core, dark.core)
        assertNotEquals(dark.core, satellite.core)
    }

    @Test
    fun alternativesAreVioletThenContrastingBlueAndCycle() {
        for (backdrop in RouteBackdrop.entries) {
            val first = RouteAlternativeStyle.alternative(0, backdrop)
            val second = RouteAlternativeStyle.alternative(1, backdrop)
            val third = RouteAlternativeStyle.alternative(2, backdrop)
            assertEquals(first.core, third.core, "3rd alternative cycles back to violet on $backdrop")
            assertNotEquals(first.core, second.core)
            // Violet leans red over green; the contrasting blue leans blue over red.
            assertTrue(red(first.core) > green(first.core), "violet first: ${first.core}")
            assertTrue(blue(second.core) > red(second.core), "blue second: ${second.core}")
            for (paint in listOf(first, second)) {
                assertTrue(paint.casingWidth > paint.coreWidth)
                assertTrue(paint.coreWidth == RouteAlternativeStyle.ALT_WIDTH)
            }
            // Diverged stretches are visibly thicker than the normal alternative but never
            // thicker than the selected route.
            val diverged = RouteAlternativeStyle.divergedWidth(0, backdrop)
            assertTrue(diverged > first.coreWidth)
            assertTrue(diverged < RouteAlternativeStyle.selected(backdrop).coreWidth,
                "diverged $diverged must stay below selected on $backdrop")
        }
    }

    @Test
    fun casingIsMapAwareIncludingSatellite() {
        val light = RouteAlternativeStyle.alternativeCasing(RouteBackdrop.LIGHT)
        val dark = RouteAlternativeStyle.alternativeCasing(RouteBackdrop.DARK)
        val satellite = RouteAlternativeStyle.alternativeCasing(RouteBackdrop.SATELLITE)
        assertEquals(0x000000L, satellite)
        assertNotEquals(light, dark)
        // Light and dark casings both contrast with the brightest alternative core.
        for (backdrop in listOf(RouteBackdrop.LIGHT, RouteBackdrop.DARK)) {
            for (i in 0..3) {
                val paint = RouteAlternativeStyle.alternative(i, backdrop)
                assertTrue(TransitStyle.contrast(paint.core, paint.casing) >= 2.0,
                    "casing must separate the core on $backdrop index $i: $paint")
            }
        }
        assertEquals(RouteBackdrop.SATELLITE, RouteAlternativeStyle.backdrop(dark = false, satellite = true))
        assertEquals(RouteBackdrop.DARK, RouteAlternativeStyle.backdrop(dark = true, satellite = false))
        assertEquals(RouteBackdrop.LIGHT, RouteAlternativeStyle.backdrop(dark = false, satellite = false))
        assertTrue(RouteAlternativeStyle.casingExtra(RouteBackdrop.SATELLITE) >
            RouteAlternativeStyle.casingExtra(RouteBackdrop.LIGHT))
    }

    @Test
    fun transitProviderColoursAreNotRecolouredByTheRoutePalette() {
        // C3 changes only road-route roles; G floors dark provider colours for legibility
        // (hue kept) while baseColor/light rendering keep the provider paint exact.
        assertEquals(0x123456L, TransitStyle.mapColor(0x123456L, TransitLeg.Vehicle.BUS, dark = false))
        assertEquals(0x94A4B3L, TransitStyle.mapColor(0x123456L, TransitLeg.Vehicle.BUS, dark = true))
        assertTrue(
            TransitStyle.contrast(0x94A4B3L, TransitStyle.DARK_GROUND) >= TransitStyle.MIN_LINE_CONTRAST,
        )
        assertEquals(0x123456L, TransitStyle.baseColor(0x123456L, TransitLeg.Vehicle.TRAM))
    }

    // ---------------------------------------------------- divergence emphasis

    @Test
    fun divergenceIsOnlyTheStretchThatLeavesTheSelectedRoute() {
        val shared = listOf(LatLng(50.0, 14.0), LatLng(50.0, 14.02))
        val branch = listOf(LatLng(50.0, 14.0), LatLng(50.0, 14.005), LatLng(50.01, 14.01), LatLng(50.02, 14.02))
        assertTrue(RouteDivergence.segments(shared, shared).isEmpty(), "the same road never diverges")
        val parts = RouteDivergence.segments(branch, shared)
        assertTrue(parts.isNotEmpty(), "a real detour is emphasised")
        assertTrue(parts.all { it.size >= 2 })
        val sharedCum = Geo.cumulative(shared)
        assertTrue(parts.flatten().any { Geo.project(it, shared, sharedCum).offset >= RouteDivergence.SHARED_METERS })
        // The first shared half is not returned as a diverged run on its own.
        assertEquals(1, parts.size)
    }

    // ----------------------------------------------------------- time labels

    @Test
    fun labelsUseDistinctSegmentsNotTheSharedCorridor() {
        val shared = listOf(LatLng(50.0, 14.0), LatLng(50.0, 14.02))
        val branch = listOf(LatLng(50.0, 14.0), LatLng(50.0, 14.005), LatLng(50.01, 14.01), LatLng(50.02, 14.02))
        val selected = route("sel", shared)
        val alternative = route("alt", branch)
        val picks = RouteLabelPlanner.picks(listOf(selected, alternative), "sel", project = null)
        assertEquals(2, picks.size)
        val alt = picks.first { it.routeId == "alt" }
        val sharedCum = Geo.cumulative(shared)
        assertTrue(Geo.project(alt.point, shared, sharedCum).offset >= RouteDivergence.SHARED_METERS,
            "alternative bubble must sit on its own branch: ${alt.point}")
        assertTrue(alt.separationMeters >= RouteDivergence.SHARED_METERS)
    }

    @Test
    fun labelsDoNotCollideOnScreenWhenRoutesShareTheSameRoad() {
        val line = listOf(LatLng(50.0, 14.0), LatLng(50.0, 14.02))
        val a = route("a", line)
        val b = route("b", line)
        val c = route("c", line)
        // 900 screen pixels over the 0.02° line: three 64px labels must fit at distinct points.
        val project: (LatLng) -> Pair<Double, Double> = { p -> (p.lng - 14.0) / 0.02 * 900.0 to 320.0 }
        val picks = RouteLabelPlanner.picks(listOf(a, b, c), "a", project, minGapPx = 64.0)
        assertEquals(3, picks.size)
        for (i in picks.indices) for (j in i + 1 until picks.size) {
            val p = project(picks[i].point)
            val q = project(picks[j].point)
            assertTrue(hypot(p.first - q.first, p.second - q.second) >= 64.0,
                "labels $i and $j collide: ${picks[i].point} / ${picks[j].point}")
        }
        // Same input, same anchors: no drift between recompositions/renderers.
        assertEquals(picks.map { it.point }, RouteLabelPlanner.picks(listOf(a, b, c), "a", project, 64.0).map { it.point })
    }

    @Test
    fun labelsFallBackToGeographyWithoutAProjection() {
        val a = route("a", listOf(LatLng(50.0, 14.0), LatLng(50.0, 14.02)))
        val b = route("b", listOf(LatLng(50.0, 14.0), LatLng(50.0, 14.02)))
        val picks = RouteLabelPlanner.picks(listOf(a, b), "a", project = null)
        assertEquals(setOf("a", "b"), picks.map { it.routeId }.toSet())
        assertTrue(picks.all { it.alongMeters > 0.0 })
        assertTrue(picks[0].point.distanceTo(picks[1].point) >= RouteLabelPlanner.MIN_LABEL_GAP_METERS,
            "labels stay apart even before a projection is available")
    }

    @Test
    fun labelCacheKeyCoarsensPanButNotZoomRotationOrLabels() {
        fun key(
            center: LatLng = LatLng(50.0025, 14.0025),
            zoom: Double = 14.1,
            bearing: Double = 200.0,
            tilt: Double = 30.0,
            labels: List<String> = listOf("12 min", "15 min"),
            routes: List<String> = listOf("a", "b"),
            progress: Double = 150.0,
        ) = RouteLabelCacheKey.build(
            routeIds = routes,
            labels = labels,
            selectedId = "a",
            previewIndex = null,
            center = center,
            zoom = zoom,
            bearing = bearing,
            tilt = tilt,
            north = 50.0125,
            south = 49.9925,
            east = 14.0125,
            west = 13.9925,
            progressMeters = progress,
        )

        val base = key()
        // A 10 m pan and a 40 m progress tick stay inside the coarse buckets.
        assertEquals(base, key(center = LatLng(50.0035, 14.0035), progress = 190.0))
        // A half-zoom step, a 15° rotation, a 15° tilt step and new label text all recompute.
        assertNotEquals(base, key(zoom = 14.6))
        assertNotEquals(base, key(bearing = 215.1))
        assertNotEquals(base, key(tilt = 45.1))
        assertNotEquals(base, key(labels = listOf("13 min", "15 min")))
        assertNotEquals(base, key(routes = listOf("a", "c")))
        // A real half-viewport pan crosses a bucket.
        assertNotEquals(base, key(center = LatLng(50.0105, 14.0025)))
    }

    // ------------------------------------------------------------ hit testing

    @Test
    fun sharedCorridorKeepsTheSelectedRoute() {
        assertTrue(RouteHitTesting.prefersSelected(4.0, 5.0))
        assertTrue(RouteHitTesting.prefersSelected(5.0, 5.0), "a tie belongs to the selected route")
        assertTrue(RouteHitTesting.prefersSelected(5.0, 12.0), "within the shared bias")
        assertFalse(RouteHitTesting.prefersSelected(30.0, 4.0), "a clearly diverged alternative wins")
        assertFalse(RouteHitTesting.prefersSelected(Double.POSITIVE_INFINITY, 3.0))
        assertTrue(RouteHitTesting.prefersSelected(4.0, Double.POSITIVE_INFINITY))
    }

    @Test
    fun chooseIndexNeverLetsABuriedAlternativeStealSelection() {
        assertEquals(0, RouteHitTesting.chooseIndex(listOf(4.0, 5.0), selectedIndex = 0))
        assertEquals(1, RouteHitTesting.chooseIndex(listOf(30.0, 4.0), selectedIndex = 0))
        assertEquals(0, RouteHitTesting.chooseIndex(listOf(4.0, 5.0, 25.0), selectedIndex = 0),
            "a nearby alternative on the shared corridor never steals the tap")
        assertEquals(2, RouteHitTesting.chooseIndex(listOf(null, 9.0, 4.0), selectedIndex = 0))
        assertEquals(2, RouteHitTesting.chooseIndex(listOf(null, null, 4.0), selectedIndex = -1))
        assertNull(RouteHitTesting.chooseIndex(listOf(null, null), selectedIndex = 0))
    }
}
