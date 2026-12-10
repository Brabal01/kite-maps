package app.kite.core

/**
 * Joins MKDirections' point-to-point via legs without changing any provider instruction. Each
 * leg's own departure/arrival markers are removed at the internal seams; only the true trip start
 * and final arrival survive. Anchors are shifted onto the already-joined provider line.
 */
object AppleViaLegs {
    /**
     * Bounded combinations for a multi-leg alternatives request. MKDirections is point-to-point,
     * so Aurora varies the first provider leg and reuses the later legs unchanged; each combination
     * therefore remains a real provider path for the same stop sequence.
     */
    fun variants(legs: List<List<Route>>, max: Int = 3): List<List<Route>> {
        if (legs.isEmpty() || legs.any { it.isEmpty() }) return emptyList()
        val bounded = max.coerceAtLeast(1)
        return legs.first().take(bounded).map { first ->
            listOf(first) + legs.drop(1).map { it.first() }
        }
    }

    /**
     * Joins already-converted provider legs. Geometry, maneuvers and each leg's own time stay
     * together; a disconnected seam is rejected rather than bridged with an invented connector.
     */
    fun join(legs: List<Route>): Route? {
        if (legs.isEmpty() || legs.any { it.polyline.size < 2 }) return null
        val line = RouteGeometry.joinLegs(legs.map { it.polyline }) ?: return null
        val maneuvers = maneuvers(line, legs) ?: return null
        val googleTraffic = if (legs.all { it.trafficSeconds != null }) {
            legs.sumOf { it.trafficSeconds ?: 0.0 }
        } else null
        return Route(
            mode = legs.first().mode,
            polyline = line,
            distanceMeters = legs.sumOf { it.distanceMeters },
            typicalSeconds = legs.sumOf { it.typicalSeconds },
            trafficSeconds = googleTraffic,
            summary = null,
            maneuvers = maneuvers,
            source = legs.first().source,
        )
    }

    fun maneuvers(line: List<LatLng>, legs: List<Route>): MutableList<Maneuver>? {
        if (line.size < 2 || legs.isEmpty()) return null
        val total = Geo.length(line)
        val out = mutableListOf<Maneuver>()
        var offset = 0.0
        legs.forEachIndexed { index, leg ->
            if (leg.polyline.size < 2) return null
            for (m in leg.maneuvers) {
                if (index > 0 && m.type == ManeuverType.DEPART) continue
                if (index < legs.lastIndex && m.type == ManeuverType.ARRIVE) continue
                val at = (offset + m.alongMeters).coerceIn(0.0, total)
                out += m.copy(alongMeters = at, location = RouteGeometry.pointAt(line, at))
            }
            offset += Geo.length(leg.polyline)
        }
        if (out.none { it.type == ManeuverType.ARRIVE }) {
            out += Maneuver(
                type = ManeuverType.ARRIVE,
                instruction = "You have arrived",
                location = line.last(),
                alongMeters = total,
                distanceMeters = 0.0,
            )
        }
        return out
    }
}
