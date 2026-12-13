package app.kite.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stage C: real OSM turn:lanes enrichment for Apple routes that carry no lanes of their own. */
class AuroraStageCTurnLaneTests {
    // Captured OSM way 29117099 (Vinohradská, Prague): oneway=yes, turn:lanes=through|through;right.
    private val nodes = listOf(
        524680898L, 12923918083L, 14139728476L, 11584732338L,
        8999342423L, 8999333816L, 8415347508L,
    )
    private val points = listOf(
        LatLng(50.0790861, 14.4332764),
        LatLng(50.0790924, 14.4332588),
        LatLng(50.0791098, 14.4332098),
        LatLng(50.0791672, 14.4330486),
        LatLng(50.0791855, 14.4330109),
        LatLng(50.0792053, 14.4329751),
        LatLng(50.0792259, 14.4329436),
    )
    private val baseTags = mapOf(
        "highway" to "tertiary_link",
        "name" to "Vinohradská",
        "oneway" to "yes",
        "turn:lanes" to "through|through;right",
    )

    private fun way(tags: Map<String, String> = baseTags) =
        Roundabouts.Way(29117099, nodes, points, tags)

    private fun route(
        line: List<LatLng>,
        maneuverAt: Double,
        type: ManeuverType = ManeuverType.TURN_RIGHT,
    ): Route {
        val maneuver = Maneuver(
            type = type,
            instruction = if (type == ManeuverType.TURN_RIGHT) "Turn right" else "Continue straight",
            location = Geo.point(line, maneuverAt),
            alongMeters = maneuverAt,
            distanceMeters = 40.0,
        )
        return Route(
            mode = TravelMode.DRIVE,
            polyline = line,
            distanceMeters = Geo.length(line),
            typicalSeconds = 60.0,
            trafficSeconds = null,
            summary = "Vinohradská",
            maneuvers = mutableListOf(
                Maneuver(ManeuverType.DEPART, "Start", line.first(), 0.0, maneuverAt),
                maneuver,
                Maneuver(ManeuverType.ARRIVE, "You have arrived", line.last(), Geo.length(line), 0.0),
            ),
            source = "apple",
        )
    }

    private fun withTurn(wayPoints: List<LatLng>): List<LatLng> {
        val last = wayPoints.last()
        val before = wayPoints[wayPoints.size - 2]
        val turn = Geo.destination(last, Geo.bearing(before, last) + 90.0, 80.0)
        return wayPoints + turn
    }

    @Test
    fun capturedVinohradskaWayFillsOnlyAppleLaneFieldsAndKeepsItsSteps() {
        val line = withTurn(points)
        val original = route(line, Geo.length(points))
        val enriched = assertNotNull(TurnLaneGuide.apply(original, listOf(way())))
        assertEquals(original.polyline, enriched.polyline)
        assertEquals(original.maneuvers.map { it.instruction }, enriched.maneuvers.map { it.instruction })
        assertEquals(original.maneuvers.map { it.type }, enriched.maneuvers.map { it.type })
        val turn = enriched.maneuvers.first { it.type == ManeuverType.TURN_RIGHT }
        assertEquals(2, turn.lanes.size)
        assertEquals(turn.alongMeters, turn.lanesAt)
        assertEquals(listOf("straight"), turn.lanes[0].indications)
        assertFalse(turn.lanes[0].valid)
        assertEquals(listOf("straight", "right"), turn.lanes[1].indications)
        assertTrue(turn.lanes[1].valid)
        assertTrue(turn.lanes.all { it.mapped && it.known })
        assertEquals("Use right lane", LaneGuidance.useLaneText(LaneGuidance.advice(turn.lanes), false))
        assertEquals(turn.lanes, LaneGuidance.hudStrip(turn, 100.0, TravelMode.DRIVE))
        assertTrue(TurnLaneGuide.spots(enriched).isEmpty(),
            "an already-filled approach is not queried again when the next batch advances")
    }

    @Test
    fun aStraightApproachShowsItsArrowsWithoutInventingARecommendation() {
        val line = points + Geo.destination(points.last(), Geo.bearing(points[points.size - 2], points.last()), 80.0)
        val original = route(line, Geo.length(points), ManeuverType.STRAIGHT)
        val enriched = assertNotNull(TurnLaneGuide.apply(original, listOf(way())))
        val straight = enriched.maneuvers.first { it.type == ManeuverType.STRAIGHT }
        assertEquals(listOf(true, true), straight.lanes.map { it.valid })
        assertNull(LaneGuidance.advice(straight.lanes))
        assertEquals(2, LaneGuidance.hudStrip(straight, 100.0, TravelMode.DRIVE)?.size)
    }

    @Test
    fun forwardBackwardTagsAndOnewayMinusOneFollowTheWayOrientation() {
        val twoWay = mapOf(
            "highway" to "tertiary",
            "oneway" to "no",
            "turn:lanes:forward" to "left|left;right",
            "turn:lanes:backward" to "through|through;right",
        )
        val forward = assertNotNull(TurnLaneGuide.apply(
            route(withTurn(points), Geo.length(points)),
            listOf(way(twoWay)),
        ))
        val forwardTurn = forward.maneuvers.first { it.type == ManeuverType.TURN_RIGHT }
        assertEquals(listOf("left"), forwardTurn.lanes[0].indications)
        assertFalse(forwardTurn.lanes[0].valid)
        assertTrue(forwardTurn.lanes[1].valid)
        assertEquals(listOf("left", "right"), forwardTurn.lanes[1].indications)

        val backwardLine = withTurn(points.reversed())
        val backward = assertNotNull(TurnLaneGuide.apply(
            route(backwardLine, Geo.length(points)),
            listOf(way(twoWay)),
        ))
        val backwardTurn = backward.maneuvers.first { it.type == ManeuverType.TURN_RIGHT }
        assertTrue(backwardTurn.lanes[1].valid)
        assertEquals(listOf("straight", "right"), backwardTurn.lanes[1].indications)

        val reverseOneWay = mapOf(
            "highway" to "tertiary",
            "oneway" to "-1",
            "turn:lanes" to "through|through;right",
        )
        val reverse = assertNotNull(TurnLaneGuide.apply(
            route(backwardLine, Geo.length(points)),
            listOf(way(reverseOneWay)),
        ))
        assertTrue(reverse.maneuvers.first { it.type == ManeuverType.TURN_RIGHT }.lanes[1].valid)
        assertNull(TurnLaneGuide.apply(
            route(withTurn(points), Geo.length(points)),
            listOf(way(reverseOneWay)),
        ), "a oneway=-1 way is not used in the node-order direction")
    }

    @Test
    fun oppositeApproachAndUnknownLaneNeverProduceAdvice() {
        val opposite = withTurn(points.reversed())
        assertNull(TurnLaneGuide.apply(
            route(opposite, Geo.length(points)),
            listOf(way()),
        ), "the route approaches against a oneway way")

        val unknown = mapOf("highway" to "tertiary", "oneway" to "yes", "turn:lanes" to "none|left")
        assertNull(TurnLaneGuide.apply(
            route(withTurn(points), Geo.length(points)),
            listOf(way(unknown)),
        ), "no lane explicitly serves the right turn")

        val mixedUnknown = mapOf("highway" to "tertiary", "oneway" to "yes", "turn:lanes" to "none|right")
        val enriched = assertNotNull(TurnLaneGuide.apply(
            route(withTurn(points), Geo.length(points)),
            listOf(way(mixedUnknown)),
        ))
        val lanes = enriched.maneuvers.first { it.type == ManeuverType.TURN_RIGHT }.lanes
        assertTrue(lanes.all { it.mapped })
        assertEquals(listOf(false, true), lanes.map { it.known })
        assertNull(LaneGuidance.advice(lanes), "an unknown lane suppresses a recommendation")
    }

    @Test
    fun theSpecProbeWays4277856And577282462AttachOnlyInTheirRealDirection() {
        // Real OSM way 4277856, 17. listopadu: two-way, turn:lanes:forward=left|through|right.
        val seventeen = Roundabouts.Way(
            4277856,
            listOf(13031455180, 923938623, 13362531523, 13056857471, 2025540462),
            listOf(
                LatLng(49.5952282, 17.2652867), LatLng(49.5955870, 17.2656392),
                LatLng(49.5956817, 17.2657324), LatLng(49.5957231, 17.2657732),
                LatLng(49.5957539, 17.2658035),
            ),
            mapOf(
                "highway" to "tertiary", "name" to "17. listopadu", "oneway" to "no",
                "turn:lanes:forward" to "left|through|right",
            ),
        )
        val fwdLine = withTurn(seventeen.points)
        val fwd = assertNotNull(TurnLaneGuide.apply(
            route(fwdLine, Geo.length(seventeen.points)),
            listOf(seventeen),
        ))
        val fwdLanes = fwd.maneuvers.first { it.type == ManeuverType.TURN_RIGHT }.lanes
        assertEquals(3, fwdLanes.size)
        assertEquals(listOf("left", "straight", "right"),
            fwdLanes.map { it.indications.singleOrNull() ?: it.indications.first() })
        assertEquals(listOf(false, false, true), fwdLanes.map { it.valid })
        assertEquals("Use right lane", LaneGuidance.useLaneText(LaneGuidance.advice(fwdLanes), false))

        // Real OSM way 577282462, Husova: two-way with only turn:lanes:backward=left|through;right.
        val husova = Roundabouts.Way(
            577282462,
            listOf(13031454549, 577291380, 13031454660, 13362531522, 14419257249, 13710617915),
            listOf(
                LatLng(49.5958970, 17.2659633), LatLng(49.5959560, 17.2660217),
                LatLng(49.5960121, 17.2660733), LatLng(49.5960453, 17.2661019),
                LatLng(49.5963514, 17.2663661), LatLng(49.5964037, 17.2664113),
            ),
            mapOf(
                "highway" to "tertiary", "name" to "Husova", "oneway" to "no",
                "turn:lanes:backward" to "left|through;right",
            ),
        )
        val backLine = withTurn(husova.points.reversed())
        val back = assertNotNull(TurnLaneGuide.apply(
            route(backLine, Geo.length(husova.points)),
            listOf(husova),
        ))
        val backLanes = back.maneuvers.first { it.type == ManeuverType.TURN_RIGHT }.lanes
        assertEquals(2, backLanes.size)
        assertTrue(backLanes[1].valid, "the backward direction is the one this route travels")
        assertEquals(listOf("straight", "right"), backLanes[1].indications)
        assertNull(TurnLaneGuide.apply(
            route(withTurn(husova.points), Geo.length(husova.points)),
            listOf(husova),
        ), "a forward approach has no forward lane tag and must not borrow backward lanes")
    }

    @Test
    fun nearTieParallelWaysWithConflictingLayoutsAreRejected() {
        val shifted = way().copy(
            id = 29117100,
            points = points.map { Geo.destination(it, bearing = 90.0, meters = 3.0) },
            tags = baseTags + ("turn:lanes" to "left|right"),
        )
        val line = withTurn(points)
        assertNull(TurnLaneGuide.apply(
            route(line, Geo.length(points)),
            listOf(way(), shifted),
        ), "a three-metre parallel rival with a conflicting layout is not a proven approach")
    }

    @Test
    fun capturedOverpassJsonParsesToTheSameWay() {
        val json = """
        {"elements":[{"type":"way","id":29117099,"nodes":[524680898,12923918083,14139728476,
          11584732338,8999342423,8999333816,8415347508],
          "tags":{"highway":"tertiary_link","name":"Vinohradská","oneway":"yes",
            "turn:lanes":"through|through;right"},
          "geometry":[{"lat":50.0790861,"lon":14.4332764},{"lat":50.0790924,"lon":14.4332588},
            {"lat":50.0791098,"lon":14.4332098},{"lat":50.0791672,"lon":14.4330486},
            {"lat":50.0791855,"lon":14.4330109},{"lat":50.0792053,"lon":14.4329751},
            {"lat":50.0792259,"lon":14.4329436}]}]}
        """.trimIndent()
        val parsed = TurnLaneGuide.parse(json.encodeToByteArray())
        assertEquals(1, parsed.size)
        assertEquals("through|through;right", parsed.single().tags["turn:lanes"])
        assertTrue(parsed.single().points.size == points.size)
        assertTrue(abs(parsed.single().points.first().lat - points.first().lat) < 1e-6)
    }

    @Test
    fun unannouncedJunctionRequiresStraightPathAndConnectedRoad() {
        val start = points.first()
        fun at(m: Double) = Geo.destination(start, 90.0, m)
        val route = route(listOf(start, at(600.0), at(850.0)), 600.0)
        val approach = Roundabouts.Way(1, listOf(1L, 2L), listOf(start, at(200.0)),
            baseTags + ("turn:lanes" to "left|through|through;right"))
        val side = Roundabouts.Way(2, listOf(2L, 3L),
            listOf(at(200.0), Geo.destination(at(200.0), 0.0, 60.0)), mapOf("highway" to "residential"))
        fun find(r: Route, ways: List<Roundabouts.Way>) = TurnLaneGuide.crossings(r, 50.0, ways)
        val ways = listOf(approach, side)
        val crossing = find(route, ways).single()
        assertEquals(200.0, crossing.meters, 0.3)
        assertEquals(listOf(false, true, true), crossing.lanes.map { it.valid })
        assertTrue(find(route, listOf(approach)).isEmpty())
        assertTrue(find(route.copy(mode = TravelMode.WALK), ways).isEmpty())
        assertTrue(find(route(route.polyline, 200.0), ways).isEmpty())
        assertTrue(find(route.copy(polyline = listOf(start, at(200.0), side.points.last())), ways).isEmpty())
        assertTrue(find(route, listOf(approach.copy(points = approach.points.map { Geo.destination(it, 0.0, 16.0) }), side)).isEmpty())
        assertTrue(TurnLaneGuide.crossings(route, 230.0, ways).isEmpty())
    }

    @Test
    fun previewShowsDistantLanesAndLiveGuidanceUsesNovaLead() {
        val step = route(withTurn(points), Geo.length(points)).maneuvers[1]
        step.lanes = TurnLaneGuide.parseLanes("through|right", step.type)!!
        assertEquals(step.lanes, LaneGuidance.display(step, 5000.0, TravelMode.DRIVE, preview = true))
        assertNull(LaneGuidance.display(step, 5000.0, TravelMode.DRIVE, preview = false))
        assertNull(LaneGuidance.display(step, 351.0, TravelMode.DRIVE, preview = false))
        assertEquals(step.lanes, LaneGuidance.display(step, 350.0, TravelMode.DRIVE, preview = false))
        assertNull(LaneGuidance.display(step, 30.0, TravelMode.WALK, preview = true))
    }
}
