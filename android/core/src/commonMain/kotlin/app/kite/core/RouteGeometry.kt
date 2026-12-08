package app.kite.core

/**
 * Geometry hygiene for provider shapes. It removes only consecutive duplicates/invalid points and
 * duplicate leg-boundary points; it never simplifies, reorders or smooths a road. Intersections,
 * roundabouts, bridges and a provider's real detail therefore survive untouched.
 */
object RouteGeometry {
    /** Two consecutive coordinates closer than this are the same point, not geometry. */
    const val DUPLICATE_METERS = 0.05

    /** A leg join may differ by provider rounding; more than this would need a fake connector. */
    const val LEG_JOIN_TOLERANCE_METERS = 2.0

    fun clean(line: List<LatLng>): List<LatLng> {
        if (line.size < 2) return emptyList()
        val out = ArrayList<LatLng>(line.size)
        for (p in line) {
            if (!p.lat.isFinite() || !p.lng.isFinite()) continue
            val last = out.lastOrNull()
            if (last == null || last.distanceTo(p) > DUPLICATE_METERS) out += p
        }
        return if (out.size >= 2) out else emptyList()
    }

    /**
     * Joins provider legs without inventing a straight connector. A duplicate boundary point is
     * dropped; a real gap larger than [LEG_JOIN_TOLERANCE_METERS] returns null, so the caller can
     * choose a transparent fallback instead of drawing across buildings or water.
     */
    fun joinLegs(legs: List<List<LatLng>>): List<LatLng>? {
        val cleaned = legs.map { clean(it) }
        if (cleaned.any { it.size < 2 }) return null
        val out = ArrayList<LatLng>()
        for (leg in cleaned) {
            if (out.isEmpty()) {
                out += leg
                continue
            }
            val last = out.last()
            val first = leg.first()
            if (last.distanceTo(first) > LEG_JOIN_TOLERANCE_METERS) return null
            out += leg.drop(1)
        }
        return clean(out).ifEmpty { null }
    }

    /** The along-route point a provider step starts at, clamped to the real line. */
    fun pointAt(line: List<LatLng>, alongMeters: Double): LatLng {
        if (line.isEmpty()) return LatLng(0.0, 0.0)
        if (line.size == 1) return line[0]
        return Geo.point(line, alongMeters.coerceIn(0.0, Geo.length(line)))
    }
}
