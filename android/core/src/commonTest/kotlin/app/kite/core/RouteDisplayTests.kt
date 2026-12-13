package app.kite.core

import kotlin.test.*

class RouteDisplayTests {
    private val now = 1_800_000_000_000L
    private val line = (0..10).map { LatLng(35.68 + it * 0.001, 139.76) }
    private val accepted = Route(TravelMode.DRIVE, line, Geo.length(line), 180.0, null,
        null, mutableListOf(), source = "valhalla")
    private val outside = TrafficFlowFetch(BrnoWazeFlow.source, state = TrafficFlowFetchState.NOT_COVERED)

    @Test fun projectedTrimUsesTheSameVertexForBothStrokes() {
        val cum = doubleArrayOf(0.0, 10.0, 10.0, 110.0, 310.0)
        assertEquals(0.0, Geo.vertexAt(cum, -1.0))
        assertEquals(2.5, Geo.vertexAt(cum, 60.0))
        assertEquals(3.75, Geo.vertexAt(cum, 260.0))
        assertEquals(4.0, Geo.vertexAt(cum, 450.0))
    }

    @Test fun matchedJamsRefreshAndExpireOutsideBrno() {
        fun answer(level: Int) = TrafficFlowRoute.directionsSegments(listOf(accepted.copy(
            source = "google", trafficSpans = listOf(TrafficSpan(level, 150.0, 550.0)))), now)
        val slow = TrafficFlowRoute.combine(accepted, outside, answer(1), now)
        val heavy = TrafficFlowRoute.combine(slow, outside, answer(3), now)
        assertEquals(accepted.id, heavy.id)
        assertSame(accepted.polyline, heavy.polyline)
        assertNotEquals(RouteTraffic.paintKey(slow, 0.0, true), RouteTraffic.paintKey(heavy, 0.0, true))
        val interval = RouteTraffic.intervals(heavy, 300.0).single()
        assertEquals(3, interval.level)
        assertEquals(300.0, interval.startMeters)
        assertEquals(700.0, interval.endMeters, 0.1)
        assertTrue(RouteTraffic.intervals(heavy, 701.0).isEmpty())
        assertTrue(TrafficFlowRoute.combine(heavy, outside, emptyList(), now).effectiveTrafficSpans.isEmpty())
        assertEquals(heavy, TrafficFlowRoute.combine(heavy, outside, null, now + 30_000))
        assertTrue(TrafficFlowRoute.combine(heavy, outside, null, now + 360_000).effectiveTrafficSpans.isEmpty())
    }

    @Test fun neitherAnEtaNorCounterflowCanCreateCongestion() {
        val opposite = accepted.copy(polyline = line.reversed(), trafficSpans = listOf(TrafficSpan(2, 0.0, 900.0)))
        val links = TrafficFlowRoute.directionsSegments(listOf(opposite, accepted.copy(trafficSeconds = 600.0)), now)
        assertTrue(links.isNotEmpty())
        assertTrue(TrafficFlowRoute.combine(accepted, outside, links, now).effectiveTrafficSpans.isEmpty())
    }

    @Test fun timeLabelLandsOnTheBranchEvenWithSparseSharedRoads() {
        val branch = accepted.copy(polyline = listOf(line.first(), line[5], LatLng(35.687, 139.763), line.last()))
        val spot = NavAlternatives.labelPoint(branch, listOf(accepted))
        assertTrue(Geo.project(spot, line).offset > 220)
    }

    @Test fun overviewKeepsDestinationSignalsWhenDensityIsCapped() {
        val lights = line.mapIndexed { i, point ->
            RoadSignal(i.toString(), RoadSignalKind.TRAFFIC_SIGNALS, point, alongMeters = i * 100.0)
        }
        val visible = Signals.planningLights(lights, null, 15.0, limit = 3)
        assertEquals(listOf("0", "5", "10"), visible.signals.map { it.id })
    }

    @Test fun walkCanChooseANearbyFootpathWithoutAHeading() {
        val footpath = accepted.copy(mode = TravelMode.WALK,
            polyline = listOf(line.first(), line[5].copy(lng = 139.7603), line.last()))
        val options = NavAlternatives.candidates(listOf(accepted.copy(mode = TravelMode.WALK), footpath),
            line, 800.0, accepted.distanceMeters)
        assertSame(footpath, options.single().route)
        val fix = AdoptionFix(line.first(), null, 8.0, 1000)
        assertTrue(NavAdoption.stillOnEarlyApproach(footpath, fix, 0.0, null))
        assertFalse(NavAdoption.stillOnEarlyApproach(footpath, fix.copy(ageMs = 60_000), 0.0, null))
        assertFalse(NavAdoption.stillOnEarlyApproach(accepted, fix, 0.0, null))
    }

    @Test fun laneBranchesRemainInTravelOrder() {
        val lanes = ValhallaRouting.parseLanes(listOf(
            mapOf("directions" to 10, "valid" to true, "active" to 2),
            mapOf("directions" to 66, "valid" to true),
            mapOf("directions" to 512, "valid" to false),
        ))
        assertEquals(listOf("left", "straight"), lanes[0].indications)
        assertEquals(listOf("straight", "right"), lanes[1].indications)
        assertEquals(listOf("merge left"), lanes[2].indications)
        assertEquals(0, LaneGuidance.advice(lanes)?.first)
    }
}
