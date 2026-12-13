package app.kite.core

import kotlin.math.max

/**
 * A nearer provider lane point on a straight-through approach, before the next spoken turn.
 *
 * [laneIndex] and [lanePointMeters] come from the provider's own straight maneuver/`lanesAt`; the
 * lanes are kept in provider left-to-right order. [thenManeuver] is the next spoken instruction, so
 * the banner can show "Continue straight" now and the real turn in its "Then" row.
 */
data class LaneAdvice(
    val first: Int,
    val last: Int,
    val total: Int,
    val count: Int,
)

data class LaneAhead(
    val laneIndex: Int,
    val lanePointMeters: Double,
    val distanceMeters: Double,
    val lanes: List<Lane>,
    val thenManeuver: Maneuver?,
    val thenGapMeters: Double?,
)

/**
 * Chooses the provider lane point for a straight-ahead approach. It never invents lanes: the
 * maneuver must carry its own [Maneuver.usableLanes], and the point must be ahead of the vehicle and
 * strictly before the next spoken maneuver. A regular turn, roundabout or walking route returns
 * null, leaving the standard banner untouched.
 */
object LaneGuidance {
    const val LIVE_LEAD = 350.0

    fun display(step: Maneuver?, distance: Double?, mode: TravelMode, preview: Boolean): List<Lane>? {
        if (mode != TravelMode.DRIVE || step == null) return null
        if (!preview && (distance == null || distance !in 0.0..LIVE_LEAD)) return null
        return LaneGuide.strip(step)
    }

    const val MAX_AHEAD_METERS = 1_500.0

    /** Do not flash a lane state for a point already under the bumper. */
    const val MIN_DISTANCE_METERS = 8.0

    /** A lane point and the next spoken turn at the same spot are one instruction, not two cards. */
    const val MIN_GAP_TO_TURN_METERS = 15.0

    /** Keep a following turn in "Then" only while it is useful context, not an entire motorway leg. */
    const val MAX_THEN_METERS = 1_500.0

    fun resolve(
        maneuvers: List<Maneuver>,
        traveledMeters: Double,
        nextSpokenIndex: Int?,
        mode: TravelMode,
        maxAheadMeters: Double = MAX_AHEAD_METERS,
    ): LaneAhead? {
        if (mode != TravelMode.DRIVE) return null
        val nextIndex = nextSpokenIndex?.takeIf { it in maneuvers.indices } ?: return null
        val nextSpoken = maneuvers[nextIndex]

        var bestIndex = -1
        var bestPoint = Double.MAX_VALUE
        for (i in maneuvers.indices) {
            val m = maneuvers[i]
            if (m.type != ManeuverType.STRAIGHT) continue
            val lanes = m.usableLanes
            if (lanes.isEmpty() || lanes.any { it.synthetic }) continue
            val at = m.lanesAt ?: m.alongMeters
            if (!at.isFinite()) continue
            val distance = at - traveledMeters
            if (distance < MIN_DISTANCE_METERS || distance > maxAheadMeters) continue
            // A straight lane point is relevant when it is before the next spoken instruction, or
            // when it is that instruction itself ("Continue straight", then the real turn).
            val beforeNext = at < nextSpoken.alongMeters - MIN_GAP_TO_TURN_METERS
            if (!beforeNext && i != nextIndex) continue
            if (at < bestPoint) {
                bestPoint = at
                bestIndex = i
            }
        }
        if (bestIndex < 0) return null

        val lane = maneuvers[bestIndex]
        val then = nextDirectionalTurn(maneuvers, bestIndex)
            ?.takeIf { it.alongMeters > bestPoint && it.alongMeters - bestPoint <= MAX_THEN_METERS }
        return LaneAhead(
            laneIndex = bestIndex,
            lanePointMeters = bestPoint,
            distanceMeters = max(0.0, bestPoint - traveledMeters),
            lanes = lane.usableLanes,
            thenManeuver = then,
            thenGapMeters = then?.let { max(0.0, it.alongMeters - bestPoint) },
        )
    }

    /**
     * The provider lanes only when they genuinely distinguish a recommendation. All-valid lanes
     * with no provider-active lane are not a recommendation and return null; lane count alone can
     * never manufacture advice.
     */
    fun advice(lanes: List<Lane>): LaneAdvice? {
        if (lanes.isEmpty() || lanes.any { it.synthetic || !it.known }) return null
        val active = lanes.any { it.active }
        val valid = lanes.indices.filter {
            val lane = lanes[it]
            if (active) lane.active else lane.recommendedDirections?.isNotEmpty() ?: lane.valid
        }
        val first = valid.firstOrNull() ?: return null
        if (!active && valid.size >= lanes.size) return null
        return LaneAdvice(first = first, last = valid.last(), total = lanes.size, count = valid.size)
    }

    /**
     * The compact strip shown directly under the current maneuver: provider arrows only, in the
     * same distance window used by the HUD. Advice is not part of this visibility decision.
     */
    fun hudStrip(m: Maneuver?, distanceMeters: Double?, mode: TravelMode): List<Lane>? =
        if (mode != TravelMode.DRIVE || m == null || distanceMeters == null ||
            distanceMeters < 0.0 || distanceMeters >= MAX_AHEAD_METERS
        ) {
            null
        } else LaneGuide.strip(m)

    /** The short English lane phrase used by the existing voice guidance. */
    fun adviceEnglish(advice: LaneAdvice): String {
        val many = if (advice.count > 1) "${advice.count} lanes" else "lane"
        return when {
            advice.first == 0 -> "Left $many"
            advice.last == advice.total - 1 -> "Right $many"
            advice.count == 1 && advice.total > 3 -> "Lane ${advice.first + 1} from left"
            else -> if (advice.count > 1) "Middle lanes" else "Middle lane"
        }
    }

    /**
     * Localized "Use left/right/middle lane(s)". The caller supplies only a [LaneAdvice] derived
     * from provider lanes, so lane counts or a roundabout icon alone can never create this copy.
     */
    fun useLaneText(advice: LaneAdvice?, czech: Boolean): String? {
        if (advice == null) return null
        fun czechPlural(count: Int, one: String, few: String, many: String): String = when {
            count == 1 -> "Použijte $one pruh"
            count in 2..4 -> "Použijte $count $few pruhy"
            else -> "Použijte $count $many pruhů"
        }
        if (advice.first == 0) {
            return if (czech) czechPlural(advice.count, "levý", "levé", "levých")
            else if (advice.count == 1) "Use left lane" else "Use ${advice.count} left lanes"
        }
        if (advice.last == advice.total - 1) {
            return if (czech) czechPlural(advice.count, "pravý", "pravé", "pravých")
            else if (advice.count == 1) "Use right lane" else "Use ${advice.count} right lanes"
        }
        if (advice.count == 1 && advice.total > 3) {
            return if (czech) "Použijte ${advice.first + 1}. pruh zleva"
            else "Use lane ${advice.first + 1} from left"
        }
        return if (czech) czechPlural(advice.count, "střední", "střední", "středních")
        else if (advice.count == 1) "Use middle lane" else "Use ${advice.count} middle lanes"
    }

    /** The next actual turn after the lane point; another straight is not a "Then" instruction. */
    private fun nextDirectionalTurn(maneuvers: List<Maneuver>, laneIndex: Int): Maneuver? {
        for (j in laneIndex + 1 until maneuvers.size) {
            val m = maneuvers[j]
            if (m.silent) continue
            if (m.type == ManeuverType.STRAIGHT || m.type == ManeuverType.DEPART ||
                m.type == ManeuverType.ARRIVE
            ) continue
            return m
        }
        return null
    }
}

/**
 * Which lanes to use for a step, and the words for them. Only the maneuver's own provider lanes
 * are used: a textual hint, a roundabout lane count or a renderer's synthesized step cannot
 * produce a lane recommendation on its own.
 */
object LaneGuide {
    /**
     * The visible arrow strip. Structure is enough: ≥2 provider arrows on this maneuver's own
     * approach. A preferred-lane recommendation is optional and never required to draw honest
     * ordered arrows. Synthetic merge geometry and textual hints are never lanes.
     */
    fun strip(m: Maneuver): List<Lane>? {
        val lanes = m.usableLanes
        if (lanes.size <= 1 || lanes.any { it.synthetic }) return null
        if (lanes.count { it.indications.isNotEmpty() } < 2) return null
        return lanes
    }

    /** Advice-bearing view kept for callers that need the spoken/visual recommendation. */
    fun lanes(m: Maneuver): Pair<List<Lane>, String>? {
        if (m.usableLanes.size <= 1) return null
        return named(m.usableLanes)
    }

    /** The lanes with the short English phrase for the good ones, by the edge they touch. */
    fun named(lanes: List<Lane>): Pair<List<Lane>, String>? {
        val advice = LaneGuidance.advice(lanes) ?: return null
        return lanes to LaneGuidance.adviceEnglish(advice)
    }
}
