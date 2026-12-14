package app.kite.core

/**
 * B.2.1: one rejected/estimated GPS sample must not move navigation's confirmed state. Navigator
 * checks this before touching its GPS watchdog, motion, stop timer, arrival or reroute decision.
 */
object NavFixPolicy {
    fun accepts(outlier: Boolean): Boolean = !outlier
}

/**
 * B.2.1: the real arrival decision, kept pure so DRIVE, WALK and the MHD pedestrian leg exercise
 * exactly the same rule. The caller passes the last confirmed progress, not a raw outlier sample.
 */
object ArrivalPolicy {
    data class Input(
        val mode: TravelMode,
        val progress: RouteTracker.Progress,
        val toPinMeters: Double,
        val stopsEmpty: Boolean,
        val speedKnown: Boolean,
        val speedMps: Double,
        val nowMillis: Long,
        val stoppedNearEndSince: Long?,
        val outlier: Boolean = false,
    )

    data class Decision(
        val arrived: Boolean,
        val stoppedNearEndSince: Long?,
        val nearPin: Boolean,
        val offRoad: Boolean,
    )

    fun decide(i: Input): Decision {
        val nearPin = i.progress.remainingMeters < 400 && i.stopsEmpty
        if (i.outlier) {
            // Rejected samples contribute nothing: no stopped timer, no arrival, no state change.
            return Decision(false, i.stoppedNearEndSince, nearPin, false)
        }
        val p = i.progress
        var stopped = i.stoppedNearEndSince
        if (i.speedKnown && i.speedMps <= NavMotion.parkedSpeed(i.mode) &&
            (p.remainingMeters < 150 || i.toPinMeters < 150)
        ) {
            if (stopped == null) stopped = i.nowMillis
        } else stopped = null
        val offRoad = p.offsetMeters > 20 || p.remainingMeters < 40 || (i.toPinMeters < 60 && nearPin)
        val parked = stopped?.let { sinceMillis ->
            val seconds = (i.nowMillis - sinceMillis) / 1000.0
            when (i.mode) {
                TravelMode.WALK -> i.toPinMeters < 20 && seconds > 20
                else -> seconds > (if (p.remainingMeters >= 150 && !nearPin) 180 else if (offRoad) 20 else 90)
            }
        } ?: false
        return Decision(
            arrived = p.arrived || parked || (i.mode == TravelMode.DRIVE && i.toPinMeters < 40 && nearPin),
            stoppedNearEndSince = stopped,
            nearPin = nearPin,
            offRoad = offRoad,
        )
    }
}

/**
 * B.2.3: a deviation is resolved only by a confirmed return to the active route. Walking keeps its
 * own 15-23 m corridor; the car's 40 m join threshold must never be used for a pedestrian.
 */
object ReturnToRoutePolicy {
    fun confirmed(mode: TravelMode, progress: RouteTracker.Progress, accuracyMeters: Double): Boolean =
        !progress.outlier && !progress.offRoute &&
            progress.offsetMeters < NavMotion.offRouteLimit(mode, accuracyMeters.coerceAtLeast(5.0))
}

/**
 * D11: posted-limit state with explicit unknown. A road/generation change clears the
 * limit before anything new is verified (never showing the previous road's number), an
 * unmapped stretch and off-route/unverified samples read as unknown (null), and only a
 * verified limit for the current road key is ever displayed.
 */
class SpeedLimitTracker {
    var limitKmh: Double? = null
        private set
    val reliable: Boolean get() = limitKmh != null
    val isUnknown: Boolean get() = limitKmh == null

    private var roadKey: String? = null
    private var generation: Long = Long.MIN_VALUE

    /**
     * Feed the route's limit at the current position. A changed [roadKey]/[generation]
     * clears first; [verified] false (off-route, unverified direction) forces unknown.
     * Returns the currently displayable limit, or null when unknown.
     */
    fun update(limitKmh: Double?, roadKey: String, generation: Long, verified: Boolean = true): Double? {
        // A sample stamped with an older route generation is stale by definition: it must
        // never repopulate the tracker after a reroute cleared it.
        if (generation < this.generation) return null
        if (roadKey != this.roadKey || generation != this.generation) {
            this.roadKey = roadKey
            this.generation = generation
            this.limitKmh = null
        }
        this.limitKmh = if (verified) limitKmh?.takeIf { it.isFinite() && it > 0.0 } else null
        return this.limitKmh
    }

    /** Clear to unknown but keep the road identity, so the next verified sample repopulates. */
    fun invalidate() {
        limitKmh = null
    }

    /** Reroute/adoption: nothing survives; the new route must verify its own limits. */
    fun onRouteChanged(generation: Long) {
        this.generation = generation
        roadKey = null
        limitKmh = null
    }

    fun reset() {
        roadKey = null
        generation = Long.MIN_VALUE
        limitKmh = null
    }

    companion object {
        /**
         * Unit-aware tolerance over the posted limit: 5 km/h metric, 3 mph imperial.
         * [imperial] is `!Fmt.metric`, covering both US imperial and UK yards/mph.
         */
        fun toleranceKmh(imperial: Boolean): Double = if (imperial) 3.0 * 1.609344 else 5.0

        fun overLimit(speedKmh: Double?, limitKmh: Double?, imperial: Boolean): Boolean {
            if (speedKmh == null || limitKmh == null) return false
            if (!speedKmh.isFinite() || !limitKmh.isFinite() || limitKmh <= 0.0) return false
            return speedKmh > limitKmh + toleranceKmh(imperial)
        }
    }
}

/**
 * B.2.2: identity of one reroute response. A later waypoint edit, faster-route adoption or ended
 * navigation makes this token stale even when its request number is still the latest.
 */
data class RerouteToken(
    val request: Int,
    val routeGeneration: Long,
    val stops: List<Place>,
) {
    fun isCurrent(
        currentRequest: Int,
        currentGeneration: Long,
        currentStops: List<Place>,
        stopped: Boolean,
        arrived: Boolean,
    ): Boolean =
        !stopped && !arrived && request == currentRequest &&
            routeGeneration == currentGeneration && stops == currentStops
}
