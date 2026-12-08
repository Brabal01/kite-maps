package app.kite.core

/**
 * Pure route-estimation guard used by `Navigator` when GPS is briefly missing in a tunnel.
 * It may carry the car forward at the last confirmed speed, but never across the next real turn.
 */
object RouteEstimation {
    const val TURN_STOP_METERS = 1.0

    /**
     * Returns the estimated along-distance, or null when estimation must stop. A sharply braking
     * vehicle is never extrapolated at its old speed, and a proposed point at/after the next real
     * turn boundary is rejected outright.
     */
    fun along(
        startAlong: Double,
        speedMps: Double,
        elapsedSeconds: Double,
        nextTurnAlong: Double?,
        decelerating: Boolean,
    ): Double? {
        if (decelerating) return null
        if (!startAlong.isFinite() || !speedMps.isFinite() || !elapsedSeconds.isFinite()) return null
        if (elapsedSeconds <= 0.0 || speedMps <= 0.0) return startAlong
        val proposed = startAlong + speedMps * elapsedSeconds
        if (nextTurnAlong != null && nextTurnAlong.isFinite() &&
            nextTurnAlong > startAlong && proposed >= nextTurnAlong - TURN_STOP_METERS
        ) {
            return null
        }
        return proposed
    }

    /** Find the next real turning boundary after [alongMeters]; straight steps do not bound a tunnel. */
    fun nextTurn(maneuvers: List<Maneuver>, alongMeters: Double): Double? = maneuvers
        .asSequence()
        .filter { !it.silent && it.type != ManeuverType.STRAIGHT && it.type != ManeuverType.DEPART &&
            it.type != ManeuverType.ARRIVE && it.alongMeters > alongMeters + 1.0 }
        .map { it.alongMeters }
        .minOrNull()
}
