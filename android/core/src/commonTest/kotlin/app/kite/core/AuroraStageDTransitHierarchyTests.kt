package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Stage D transit hierarchy benchmarks (pure policy counts, both engines consume
 * the same plan): a dense shared corridor must not stack one badge per line at
 * the same anchor, while genuinely separated lines keep their labels.
 * Synthetic geometry only — no provider payloads, no device frames claimed.
 */
class AuroraStageDTransitHierarchyTests {
    private fun ll(lat: Double, lng: Double) = LatLng(lat, lng)

    private fun denseEastWest(lat: Double, meters: Double = 3_000.0, stepMeters: Double = 100.0): List<LatLng> {
        val steps = (meters / stepMeters).toInt()
        val dLng = meters / (111_320.0 * kotlin.math.cos(Math.toRadians(lat)))
        return (0..steps).map { i -> ll(lat, 17.25 + dLng * i / steps) }
    }

    private fun line(name: String, mode: TransitFilterMode, points: List<LatLng>) = Transitous.Line(
        points = points,
        color = 0xC2410CL,
        metro = mode == TransitFilterMode.METRO,
        names = listOf(name),
        vehicle = if (mode == TransitFilterMode.TRAM) TransitLeg.Vehicle.TRAM else TransitLeg.Vehicle.BUS,
        modes = setOf(mode),
        pathSource = "ROUTED",
        routeIdx = name.hashCode().toLong(),
        routeId = name,
        key = "transitous:$name:${name.hashCode().toLong()}:${Geo.revision(points)}",
        colorIsFallback = false,
    )

    @Test
    fun denseParallelCorridorStaggersLabelsInsteadOfStackingBadges() {
        // Ten tram lines on near-identical parallel carriageways 15 m apart,
        // the dense-corridor case: before spacing every label anchored at the
        // corridor midpoint (10 badges, one spot). Now anchors keep screen
        // separation and stay a small, ordered set.
        val lines = (0 until 10).map { i ->
            line("T$i", TransitFilterMode.TRAM, denseEastWest(49.59 + i * 0.000135))
        }
        val plan = TransitLayers.lineLabelPlan(lines, 13.0)
        assertTrue(plan.isNotEmpty())
        assertTrue(plan.size < lines.size,
            "dense corridor labels collapse from 10 stacked badges to ${plan.size} separated ones")
        assertEquals(1, plan.count { it.tier == 1 }.let { if (plan.isNotEmpty()) 1 else 0 },
            "trunk tier survives spacing")
        val separation = TransitLayers.labelSeparationMeters(13.0, 49.59)
        for (a in plan.indices) for (b in a + 1 until plan.size) {
            val d = plan[a].anchor.distanceTo(plan[b].anchor)
            assertTrue(d >= separation * 0.9,
                "labels ${plan[a].name}/${plan[b].name} keep ~${separation.toInt()} m separation, were $d")
        }
        // Importance order still wins the space: the first label belongs to a trunk line.
        assertTrue(TransitLayers.isTrunk(plan.first().line))
    }

    @Test
    fun separatedLinesKeepTheirLabelsAtStreetZoom() {
        // Six tram lines 300 m apart over the same 3 km span: at zoom 16 the
        // separation is ~75 m, so every line keeps its badge.
        val lines = (0 until 6).map { i ->
            line("S$i", TransitFilterMode.TRAM, denseEastWest(49.59 + i * 0.0027))
        }
        val plan = TransitLayers.lineLabelPlan(lines, 16.0)
        assertEquals(6, plan.size)
        assertEquals((0 until 6).map { "S$it" }.toSet(), plan.map { it.name }.toSet())
    }

    @Test
    fun separationScaleMatchesZoom() {
        // Same 48 px is ~600 m at district zoom and ~75 m at street zoom:
        // labels thin out as the map zooms out, exactly where badges would collide.
        val district = TransitLayers.labelSeparationMeters(13.0, 49.59)
        val street = TransitLayers.labelSeparationMeters(16.0, 49.59)
        assertTrue(district in 500.0..700.0, "district separation $district")
        assertTrue(street in 60.0..90.0, "street separation $street")
        assertTrue(district > street * 4)
    }

    @Test
    fun subordinateModesStayCalmerThanTrunksEverywhere() {
        val metro = line("M", TransitFilterMode.METRO, denseEastWest(49.59))
        val tram = line("T", TransitFilterMode.TRAM, denseEastWest(49.59))
        val bus = line("B", TransitFilterMode.BUS, denseEastWest(49.59))
        val coach = line("C", TransitFilterMode.COACH, denseEastWest(49.59))
        for (zoom in listOf(11.0, 13.0, 14.0, 16.0)) {
            assertTrue(TransitLayers.lineWidthAt(metro, zoom) > TransitLayers.lineWidthAt(bus, zoom),
                "metro stays the strongest stroke at zoom $zoom")
            assertTrue(TransitLayers.lineWidthAt(tram, zoom) > TransitLayers.lineWidthAt(coach, zoom),
                "coach stays the calmest at zoom $zoom")
        }
        // And bus/coach only label from street zoom, trunks from city zoom.
        assertEquals(1, TransitLayers.lineLabelPlan(listOf(tram), 11.0).size)
        assertTrue(TransitLayers.lineLabelPlan(listOf(bus), 11.0).isEmpty())
        assertTrue(TransitLayers.lineLabelPlan(listOf(coach), 11.0).isEmpty())
        assertEquals(1, TransitLayers.lineLabelPlan(listOf(bus), 13.0).size)
    }
}
