package app.kite.core

/**
 * Joins MKDirections' point-to-point via legs without changing any provider instruction. Each
 * leg's own departure/arrival markers are removed at the internal seams; only the true trip start
 * and final arrival survive. Anchors are shifted onto the already-joined provider line.
 */
object AppleViaLegs {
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
