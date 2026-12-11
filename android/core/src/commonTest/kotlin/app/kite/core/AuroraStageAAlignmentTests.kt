package app.kite.core

import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Stage A (blue-line alignment): provider stitch and tracker/puck branch seams,
 * exercised through the production entry points (`ValhallaRouting.parseTrip`,
 * `RouteTracker.update`, `PuckMotion.push`/`advance`).
 */
class AuroraStageAAlignmentTests {
    private val origin = LatLng(49.5900, 17.2500)
    private fun en(e: Double, n: Double) = LatLng(origin.lat + n / 110_540.0, origin.lng + e / (111_320.0 * cos(origin.lat * Math.PI / 180)))

    private fun encode(points: List<LatLng>): String {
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
            val lat = (p.lat * 1e6).roundToLong()
            val lng = (p.lng * 1e6).roundToLong()
            part(lat - lastLat); part(lng - lastLng)
            lastLat = lat; lastLng = lng
        }
        return out.toString()
    }

    private fun twoLegTrip(b2North: Double): Map<String, Any?> {
        val a = en(0.0, 0.0)
        val b1 = en(100.0, 0.0)          // leg 1 ends here (via snap on leg 1's road)
        val b2 = en(100.0, b2North)      // leg 2 starts here (via snap on leg 2's own edge)
        val c = en(220.0, b2North)
        val d = en(220.0, b2North + 100.0)
        return mapOf(
            "legs" to listOf(
                mapOf(
                    "shape" to encode(listOf(a, b1)),
                    "summary" to mapOf("time" to 10.0),
                    "maneuvers" to listOf(
                        mapOf("type" to 1, "instruction" to "Drive east.", "begin_shape_index" to 0, "length" to 0.1),
                        mapOf("type" to 4, "instruction" to "You have arrived at the stop.", "begin_shape_index" to 1, "length" to 0.0),
                    ),
                ),
                mapOf(
                    "shape" to encode(listOf(b2, c, d)),
                    "summary" to mapOf("time" to 20.0),
                    "maneuvers" to listOf(
                        mapOf("type" to 1, "instruction" to "Drive east.", "begin_shape_index" to 0, "length" to 0.12),
                        mapOf("type" to 10, "instruction" to "Turn left onto the second leg.", "begin_shape_index" to 1, "length" to 0.1),
                        mapOf("type" to 4, "instruction" to "You have arrived.", "begin_shape_index" to 2, "length" to 0.0),
                    ),
                ),
            ),
            "summary" to mapOf("time" to 30.0),
        )
    }

    @Test
    fun valhallaLegStitchKeepsNearSeamVerticesWithinToleranceAndKilometrageAgreesWithDrawnLine() {
        // Seam points 1.2 m apart (within LEG_JOIN_TOLERANCE_METERS): both are genuine
        // provider vertices and both must survive; no vertex is dropped or invented.
        val b1 = en(100.0, 0.0)
        val b2 = en(100.0, 1.2)
        val route = ValhallaRouting.parseTrip(twoLegTrip(1.2), TravelMode.DRIVE)!!
        assertTrue(route.polyline.any { it.distanceTo(b1) < 0.5 }, "leg 1 seam vertex kept: ${route.polyline}")
        assertTrue(route.polyline.any { it.distanceTo(b2) < 0.5 }, "leg 2 seam vertex kept: ${route.polyline}")
        assertEquals(5, route.polyline.size, "both seam vertices, nothing dropped: ${route.polyline}")
        for (m in route.maneuvers) {
            val onDrawn = Geo.point(route.polyline, m.alongMeters)
            assertTrue(
                onDrawn.distanceTo(m.location) < 2.0,
                "maneuver ${m.type} along=${m.alongMeters} location must lie at that kilometrage on the drawn line, off by ${onDrawn.distanceTo(m.location)} m",
            )
        }
    }

    @Test
    fun valhallaDisconnectedLegSeamIsRejectedInsteadOfDrawingAChord() {
        // Seam points 30 m apart (beyond LEG_JOIN_TOLERANCE_METERS): the legs do not
        // provably meet, so the route is rejected cleanly and the caller keeps its
        // existing fallback. No straight connector is ever drawn between the points.
        val route = ValhallaRouting.parseTrip(twoLegTrip(30.0), TravelMode.DRIVE)
        assertEquals(null, route, "disconnected leg seam must reject the route, not draw a chord")
    }

    @Test
    fun valhallaInvalidShapeIndicesAreRejectedNotCoerced() {
        // Out-of-range and missing begin_shape_index must not be coerced onto a nearby
        // vertex: the maneuver would land on the wrong point of the road.
        fun tripWith(begin: Any?): Map<String, Any?> {
            val shape = encode(listOf(en(0.0, 0.0), en(100.0, 0.0), en(200.0, 0.0)))
            val turn = mutableMapOf<String, Any?>(
                "type" to 10, "instruction" to "Turn left.", "length" to 0.1,
            )
            if (begin != null) turn["begin_shape_index"] = begin
            return mapOf(
                "legs" to listOf(
                    mapOf(
                        "shape" to shape,
                        "summary" to mapOf("time" to 10.0),
                        "maneuvers" to listOf(
                            mapOf("type" to 1, "instruction" to "Drive east.", "begin_shape_index" to 0, "length" to 0.1),
                            turn,
                            mapOf("type" to 4, "instruction" to "You have arrived.", "begin_shape_index" to 2, "length" to 0.0),
                        ),
                    ),
                ),
                "summary" to mapOf("time" to 10.0),
            )
        }
        assertEquals(null, ValhallaRouting.parseTrip(tripWith(99), TravelMode.DRIVE), "index past shape end must reject")
        assertEquals(null, ValhallaRouting.parseTrip(tripWith(-1), TravelMode.DRIVE), "negative index must reject")
        assertEquals(null, ValhallaRouting.parseTrip(tripWith(null), TravelMode.DRIVE), "missing index must reject")
        assertNotNull(ValhallaRouting.parseTrip(tripWith(1), TravelMode.DRIVE), "valid index still parses")
    }

    private fun hairpinRoute(): Route {
        val line = listOf(en(0.0, 0.0), en(100.0, 0.0), en(200.0, 0.0), en(300.0, 0.0), en(300.0, 20.0), en(200.0, 20.0), en(100.0, 20.0), en(0.0, 20.0))
        return Route(
            mode = TravelMode.DRIVE, polyline = line, distanceMeters = Geo.length(line),
            typicalSeconds = 60.0, trafficSeconds = null, summary = null,
            maneuvers = mutableListOf(
                Maneuver(ManeuverType.DEPART, "Head east", line.first(), 0.0, 600.0),
                Maneuver(ManeuverType.ARRIVE, "You have arrived", line.last(), Geo.length(line), 0.0),
            ),
            source = "apple",
        )
    }

    @Test
    fun trackerStaysOnOutgoingLegWhenParallelReturnLegIsCloserToBiasedFix() {
        val t = RouteTracker(hairpinRoute())
        // Drive east along the outgoing leg.
        val p0 = t.update(en(100.0, 0.0), accuracy = 10.0, heading = 90.0, elapsedMs = 1_000, speedMps = 25.0)
        val p1 = t.update(en(150.0, 0.0), accuracy = 10.0, heading = 90.0, elapsedMs = 2_000, speedMps = 25.0)
        assertEquals(150.0, p1.alongMeters, 3.0)
        // GPS biased 12 m toward the return leg (20 m away): nearer to the wrong leg than the right one.
        val p2 = t.update(en(200.0, 12.0), accuracy = 10.0, heading = 90.0, elapsedMs = 3_000, speedMps = 25.0)
        val p3 = t.update(en(210.0, 12.0), accuracy = 10.0, heading = 90.0, elapsedMs = 4_000, speedMps = 25.0)
        assertTrue(p2.alongMeters < 300.0, "first biased fix must stay on outgoing leg, along=${p2.alongMeters}")
        assertTrue(p3.alongMeters < 300.0, "second biased fix must stay on outgoing leg, along=${p3.alongMeters}")
        assertTrue(p3.offRoute || p3.offsetMeters > 5.0, "a fix between legs is honest progress, not a branch teleport: along=${p3.alongMeters} off=${p3.offsetMeters}")

        // Production puck seam: tracker progress feeds PuckMotion, whose frame is the
        // coordinate both renderers draw. It must glide on the outgoing leg, not teleport
        // across to the parallel return leg 20 m north.
        val route = hairpinRoute()
        val motion = PuckMotion()
        fun push(p: RouteTracker.Progress, fix: LatLng, atSeconds: Double, jump: Boolean) = motion.push(
            route.polyline,
            PuckFix(
                lat = fix.lat, lng = fix.lng,
                accuracyMeters = 10.0, speedMps = 25.0, courseDeg = 90.0, ageSeconds = 0.2,
                alongMeters = p.alongMeters, offRoute = p.offRoute, offsetMeters = p.offsetMeters,
                routeBearingDeg = p.routeBearing,
            ),
            TravelMode.DRIVE, atSeconds, jump,
        )
        push(p0, en(100.0, 0.0), 1.0, true)
        push(p1, en(150.0, 0.0), 2.0, false); motion.advance(3.0, 1.0, TravelMode.DRIVE)
        push(p2, en(200.0, 12.0), 3.0, false); motion.advance(4.0, 1.0, TravelMode.DRIVE)
        push(p3, en(210.0, 12.0), 4.0, false)
        val frame = motion.advance(6.0, 2.0, TravelMode.DRIVE)
        assertTrue(
            frame.coord.lat < en(0.0, 6.0).lat,
            "displayed puck must stay on the outgoing leg (lat=${frame.coord.lat}), not on the return leg 20 m north",
        )
        assertTrue(
            frame.coord.distanceTo(en(210.0, 0.0)) < 30.0,
            "displayed puck must be near the true outgoing position, at ${frame.coord} along=${frame.alongMeters}",
        )
    }
}
