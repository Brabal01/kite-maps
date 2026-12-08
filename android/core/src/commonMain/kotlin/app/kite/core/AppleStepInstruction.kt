package app.kite.core

import kotlin.math.abs

/**
 * B.2 extra: Apple's MKRoute steps carry their own polyline. Use that real geometry to place each
 * maneuver and to derive a turn only when the instruction is neutral. Czech and English provider
 * words always win, so a roundabout or a left turn is never replaced by an invented arrow.
 */
object AppleStepInstruction {
    private val czechOrdinals = mapOf(
        "první" to 1, "druhý" to 2, "třetí" to 3, "čtvrtý" to 4, "pátý" to 5,
        "šestý" to 6, "sedmý" to 7, "osmý" to 8,
    )

    fun maneuverType(instruction: String, incomingBearing: Double?, outgoingBearing: Double?): ManeuverType {
        val t = instruction.lowercase()
        if (t.contains("arrive") || t.contains("destination") || t.contains("cíl")) return ManeuverType.ARRIVE
        if (t.contains("roundabout") || t.contains("kruhov") || t.contains("kruž")) return ManeuverType.ROUNDABOUT
        if (t.contains("u-turn") || t.contains("uturn") || t.contains("otočte")) return ManeuverType.UTURN

        val left = t.contains("left") || t.contains("vlevo") || t.contains("doleva")
        val right = t.contains("right") || t.contains("vpravo") || t.contains("doprava")
        val slight = t.contains("slight") || t.contains("mírně") || t.contains("mirne")
        val sharp = t.contains("sharp") || t.contains("ostře") || t.contains("ostre")
        val keep = t.contains("keep") || t.contains("držte") || t.contains("drzte")
        val ramp = t.contains("ramp") || t.contains("sjezd")
        val merge = t.contains("merge") || t.contains("připoj") || t.contains("pripoj")

        if (keep && left) return ManeuverType.KEEP_LEFT
        if (keep && right) return ManeuverType.KEEP_RIGHT
        if (merge) return ManeuverType.MERGE
        if (ramp && left) return ManeuverType.RAMP_LEFT
        if (ramp && right) return ManeuverType.RAMP_RIGHT
        if (left) return when {
            slight -> ManeuverType.SLIGHT_LEFT
            sharp -> ManeuverType.SHARP_LEFT
            else -> ManeuverType.TURN_LEFT
        }
        if (right) return when {
            slight -> ManeuverType.SLIGHT_RIGHT
            sharp -> ManeuverType.SHARP_RIGHT
            else -> ManeuverType.TURN_RIGHT
        }
        if (t.contains("straight") || t.contains("head ") ||
            t.contains("rovně") || t.contains("rovne")
        ) return ManeuverType.STRAIGHT

        val turn = signedTurn(incomingBearing, outgoingBearing) ?: return ManeuverType.UNKNOWN
        return when {
            abs(turn) < 20.0 -> ManeuverType.STRAIGHT
            abs(turn) < 60.0 -> if (turn > 0) ManeuverType.SLIGHT_RIGHT else ManeuverType.SLIGHT_LEFT
            abs(turn) < 135.0 -> if (turn > 0) ManeuverType.TURN_RIGHT else ManeuverType.TURN_LEFT
            abs(turn) < 160.0 -> if (turn > 0) ManeuverType.SHARP_RIGHT else ManeuverType.SHARP_LEFT
            else -> ManeuverType.UTURN
        }
    }

    fun exitNumber(instruction: String): Int? {
        val t = instruction.lowercase()
        Regex("""(\d+)\s*(?:\.\s*)?(?:exit|výjezd|vyjezd)""", RegexOption.IGNORE_CASE).find(t)
            ?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        Regex("""(\d+)(?:st|nd|rd|th)\s+exit""", RegexOption.IGNORE_CASE).find(t)
            ?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        for ((word, value) in czechOrdinals) {
            if (t.contains("$word výjezd") || t.contains("$word vyjezd")) return value
        }
        return null
    }

    /**
     * The step's own first point projected onto the route. Returns null when the provider point is
     * too far from the route (a malformed step) so the caller falls back to its previous distance.
     */
    fun anchorAlong(
        stepPolyline: List<LatLng>,
        route: List<LatLng>,
        cumulative: DoubleArray = Geo.cumulative(route),
    ): Double? {
        val first = stepPolyline.firstOrNull() ?: return null
        if (route.size < 2) return null
        val p = Geo.project(first, route, cumulative)
        return if (p.offset <= 30.0) p.along else null
    }

    /** Positive turns right, negative turns left. Null when there is no usable geometry. */
    fun signedTurn(incomingBearing: Double?, outgoingBearing: Double?): Double? {
        if (incomingBearing == null || outgoingBearing == null) return null
        return (outgoingBearing - incomingBearing + 540.0) % 360.0 - 180.0
    }
}
