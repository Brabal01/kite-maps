package app.kite.core

import kotlinx.coroutines.runBlocking
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Decoding regressions for real Valhalla fields: lane order, active vs valid, roundabout count, fallback. */
class ValhallaRoutingTests {
    private fun encode(points: List<LatLng>, precision: Double = 1e6): String {
        val out = StringBuilder()
        var lastLat = 0L
        var lastLng = 0L
        fun part(v0: Long) {
            var v = if (v0 < 0) (v0 shl 1).inv() else (v0 shl 1)
            while (v >= 0x20) {
                out.append((((0x20 or (v and 0x1f).toInt())) + 63).toChar())
                v = v shr 5
            }
            out.append((v.toInt() + 63).toChar())
        }
        for (p in points) {
            val lat = (p.lat * precision).roundToLong()
            val lng = (p.lng * precision).roundToLong()
            part(lat - lastLat)
            part(lng - lastLng)
            lastLat = lat
            lastLng = lng
        }
        return out.toString()
    }

    private fun fixture(): Map<String, Any?> = fixtureWithLanes(
        listOf(
            mapOf("directions" to 8, "active" to 8),
            mapOf("directions" to 10, "valid" to 8),
        ),
        exit = 3,
    )

    private fun fixtureWithLanes(lanes: List<Map<String, Any?>>, exit: Int?): Map<String, Any?> {
        val shape = encode(listOf(LatLng(50.90, -1.40), LatLng(50.91, -1.39), LatLng(50.92, -1.38)))
        val roundabout = linkedMapOf<String, Any?>(
            "type" to 26,
            "instruction" to "Enter the roundabout and take the exit onto Ring Road.",
            "begin_shape_index" to 1,
            "length" to 0.2,
            "lanes" to lanes,
        )
        if (exit != null) roundabout["roundabout_exit_count"] = exit
        return mapOf(
            "legs" to listOf(
                mapOf(
                    "shape" to shape,
                    "summary" to mapOf("time" to 120.0),
                    "maneuvers" to listOf(
                        mapOf(
                            "type" to 1, "instruction" to "Drive east.", "begin_shape_index" to 0,
                            "length" to 0.1, "street_names" to listOf("High Street"),
                        ),
                        roundabout,
                        // The paired exit must not become a second, false banner step.
                        mapOf("type" to 27, "instruction" to "Exit the roundabout.", "begin_shape_index" to 2, "length" to 0.05),
                        mapOf("type" to 4, "instruction" to "You have arrived.", "begin_shape_index" to 2, "length" to 0.0),
                    ),
                ),
            ),
            "summary" to mapOf("time" to 120.0),
        )
    }

    @Test
    fun roundaboutPairBecomesOneStepWithNumberAndExitSkipped() {
        val route = assertNotNull(ValhallaRouting.parseTrip(fixture(), TravelMode.DRIVE))
        assertEquals("valhalla", route.source)
        val rounds = route.maneuvers.filter { it.type == ManeuverType.ROUNDABOUT }
        assertEquals(1, rounds.size)
        assertEquals(3, rounds.single().exit)
        assertTrue(route.maneuvers.none { it.instruction.contains("Exit the roundabout") })
        assertEquals(ManeuverType.ARRIVE, route.maneuvers.last().type)
    }

    @Test
    fun lanesKeepLeftToRightOrderAndActiveIsNotMergedWithValid() {
        val route = assertNotNull(ValhallaRouting.parseTrip(fixture(), TravelMode.DRIVE))
        val lanes = route.maneuvers.first { it.type == ManeuverType.ROUNDABOUT }.lanes
        assertEquals(2, lanes.size)
        assertEquals(listOf("left"), lanes[0].indications)
        assertTrue(lanes[0].active)
        assertTrue(lanes[0].valid)
        assertEquals(listOf("left", "straight"), lanes[1].indications)
        assertFalse(lanes[1].active)
        assertTrue(lanes[1].valid)
    }

    @Test
    fun shapeUsesSixDigitPrecision() {
        val route = assertNotNull(ValhallaRouting.parseTrip(fixture(), TravelMode.DRIVE))
        assertEquals(50.90, route.polyline.first().lat, 0.000001)
        assertEquals(-1.40, route.polyline.first().lng, 0.000001)
        assertEquals(3, route.polyline.size)
    }

    @Test
    fun rightTurnAndCombinedLaneKeepEveryDirection() {
        val trip = fixtureWithLanes(
            listOf(
                mapOf("directions" to 2, "valid" to 2),
                mapOf("directions" to 66, "active" to 64),
            ),
            exit = 1,
        )
        val route = assertNotNull(ValhallaRouting.parseTrip(trip, TravelMode.DRIVE))
        val lanes = route.maneuvers.first { it.type == ManeuverType.ROUNDABOUT }.lanes
        assertEquals(listOf("straight"), lanes[0].indications)
        assertTrue(lanes[0].valid)
        assertFalse(lanes[0].active)
        // 66 = straight (2) + right (64); the combined arrow keeps both, right is the active one.
        assertEquals(listOf("straight", "right"), lanes[1].indications)
        assertTrue(lanes[1].active)
        assertEquals(1, route.maneuvers.first { it.type == ManeuverType.ROUNDABOUT }.exit)
    }

    @Test
    fun missingExitCountStaysUnknownInsteadOfGuessing() {
        val route = assertNotNull(ValhallaRouting.parseTrip(fixtureWithLanes(emptyList(), exit = null), TravelMode.DRIVE))
        val m = route.maneuvers.first { it.type == ManeuverType.ROUNDABOUT }
        assertEquals(null, m.exit)
    }

    @Test
    fun intermediateViaLegIsNotReportedAsArrival() {
        val leg1 = mapOf(
            "shape" to encode(listOf(LatLng(50.90, -1.40), LatLng(50.91, -1.39), LatLng(50.92, -1.38))),
            "summary" to mapOf("time" to 60.0),
            "maneuvers" to listOf(
                mapOf("type" to 1, "instruction" to "Drive east.", "begin_shape_index" to 0, "length" to 0.1),
                mapOf("type" to 4, "instruction" to "You have arrived at the stop.", "begin_shape_index" to 2, "length" to 0.0),
            ),
        )
        val leg2 = mapOf(
            "shape" to encode(listOf(LatLng(50.92, -1.38), LatLng(50.93, -1.37), LatLng(50.94, -1.36))),
            "summary" to mapOf("time" to 60.0),
            "maneuvers" to listOf(
                mapOf("type" to 1, "instruction" to "Drive east.", "begin_shape_index" to 0, "length" to 0.1),
                mapOf("type" to 10, "instruction" to "Turn right onto the second leg.", "begin_shape_index" to 1, "length" to 0.1),
                mapOf("type" to 4, "instruction" to "You have arrived.", "begin_shape_index" to 2, "length" to 0.0),
            ),
        )
        val route = assertNotNull(ValhallaRouting.parseTrip(mapOf(
            "legs" to listOf(leg1, leg2),
            "summary" to mapOf("time" to 120.0),
        ), TravelMode.DRIVE))
        assertEquals(1, route.maneuvers.count { it.type == ManeuverType.ARRIVE })
        assertEquals(route.maneuvers.last().alongMeters, Geo.length(route.polyline), 1.0)
        val turn = route.maneuvers.first { it.type == ManeuverType.TURN_RIGHT }
        assertTrue(turn.alongMeters > 0.0)
        assertTrue(turn.location.lat >= 50.92)
        // The second leg keeps its own offsets; the shared boundary point is not duplicated.
        assertEquals(5, route.polyline.size)
    }

    @Test
    fun valhallaOnlyReportsFailureInsteadOfMixingAnotherProvider() = runBlocking {
        val old = ValhallaRouting.endpoint
        ValhallaRouting.endpoint = "http://127.0.0.1:1/route"
        try {
            val r = Directions.routes(
                LatLng(50.9, -1.4), LatLng(50.91, -1.39), TravelMode.DRIVE,
                useGoogle = false, router = RouterChoice.VALHALLA,
            )
            assertTrue(r.routes.isEmpty())
            assertTrue(r.reason?.contains("Valhalla") == true)
        } finally {
            ValhallaRouting.endpoint = old
        }
    }

    @Test
    fun motorwayPreviewHighlightsOnlyThePreferredExitArrow() {
        val lanes = ValhallaRouting.parseLanes(listOf(
            mapOf("directions" to 2), mapOf("directions" to 2),
            mapOf("directions" to 32, "active" to 32),
        ))
        val step = Maneuver(ManeuverType.KEEP_RIGHT, "D46", LatLng(49.5, 17.1), 1600.0, 100.0, lanes = lanes)
        assertEquals(lanes, LaneGuidance.display(step, 1600.0, TravelMode.DRIVE, preview = true))
        assertEquals(listOf(false, false, true), lanes.map { it.active })
        assertTrue(lanes.take(2).all { it.recommendedDirections?.isEmpty() == true })
        assertEquals(listOf("slight right"), lanes.last().preferredDirections)
        val shared = ValhallaRouting.parseLanes(listOf(mapOf("directions" to 34, "active" to 32))).single()
        assertEquals(listOf("straight", "slight right"), shared.indications)
        assertEquals(listOf("slight right"), shared.preferredDirections)
        val recommended = ValhallaRouting.parseLanes(listOf(
            mapOf("directions" to 2), mapOf("directions" to 34, "valid" to 32),
        ))
        assertEquals(1, LaneGuidance.advice(recommended)?.first)
        assertEquals(listOf("slight right"), recommended.last().recommendedDirections)
        val mapped = TurnLaneGuide.parseLanes("through|through|slight_right", step.type)!!
        assertEquals(listOf(false, false, true), mapped.map { it.valid })
    }
}
