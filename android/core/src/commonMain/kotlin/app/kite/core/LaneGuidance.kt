package app.kite.core

import kotlin.math.max

/**
 * A nearer provider lane point on a straight-through approach, before the next spoken turn.
 *
 * [laneIndex] and [lanePointMeters] come from the provider's own straight maneuver/`lanesAt`; the
 * lanes are kept in provider left-to-right order. [thenManeuver] is the next spoken instruction, so
 * the banner can show "Continue straight" now and the real turn in its "Then" row.
 */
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
            if (lanes.isEmpty()) continue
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
