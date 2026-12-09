package app.kite.core

import kotlin.math.abs

/**
 * The position captured when the driver explicitly asks for alternative routes. A later fix is
 * not used: the candidates must start from the same place as the request the driver saw.
 */
data class AlternativeOrigin(
    val location: LatLng,
    val heading: Double?,
    val accuracyMeters: Double,
    val ageMs: Long,
) {
    val usable: Boolean
        get() = location.lat.isFinite() && location.lng.isFinite() &&
            accuracyMeters.isFinite() && accuracyMeters <= MAX_ACCURACY_METERS &&
            ageMs in 0..MAX_AGE_MS

    companion object {
        const val MAX_ACCURACY_METERS = 50.0
        const val MAX_AGE_MS = 10_000L

        /** A snapshot only when the fix is recent and accurate enough to route from. */
        fun snapshot(
            location: LatLng,
            heading: Double?,
            accuracyMeters: Double,
            ageMs: Long,
        ): AlternativeOrigin? = AlternativeOrigin(location, heading, accuracyMeters, ageMs)
            .takeIf { it.usable }
    }
}

/**
 * Identity of one explicit-alternatives answer. A response is stale when the accepted route,
 * pending waypoints, request number or navigation session has changed since the tap.
 */
data class AlternativeRequest(
    val id: Int,
    val routeGeneration: Long,
    val stops: List<Place>,
    val origin: AlternativeOrigin,
    val referenceSeconds: Double,
    val referenceMeters: Double,
    val currentPolyline: List<LatLng>,
) {
    fun isCurrent(
        currentId: Int,
        currentGeneration: Long,
        currentStops: List<Place>,
        stopped: Boolean,
        arrived: Boolean,
    ): Boolean = !stopped && !arrived && id == currentId &&
        routeGeneration == currentGeneration && stops == currentStops
}

/** One distinct choice: its ETA and distance are compared with the route left at tap time. */
data class AlternativeRoute(
    val route: Route,
    val deltaSeconds: Double,
    val extraMeters: Double,
) {
    val faster: Boolean get() = deltaSeconds < -FasterRoutes.BAND
    val sameTime: Boolean get() = abs(deltaSeconds) <= FasterRoutes.BAND

    val signature: String
        get() = FasterRoutes.signature(
            FasterCandidate(
                durationSeconds = route.durationSeconds,
                distanceMeters = route.distanceMeters,
                polyline = route.polyline,
                summary = route.summary,
                hasLiveTraffic = route.trafficSeconds != null,
            ),
        )
}

sealed interface AlternativeOutcome {
    data class Ready(val candidates: List<AlternativeRoute>) : AlternativeOutcome
    data object NoAlternatives : AlternativeOutcome
    data class Failed(val message: String) : AlternativeOutcome
}

/**
 * Stage F: explicit in-navigation alternatives. Unlike the automatic faster-route card, this
 * list is requested by the driver and may include slower or same-time choices, but it never
 * includes the route already being driven or a cosmetic geometry duplicate.
 */
object NavAlternatives {
    /** A candidate must visibly leave the active route; a returned copy is not a choice. */
    const val MIN_DIVERGENCE = 0.04

    fun candidates(
        routes: List<Route>,
        currentPolyline: List<LatLng>,
        referenceSeconds: Double,
        referenceMeters: Double,
    ): List<AlternativeRoute> {
        if (currentPolyline.size < 2) return emptyList()
        val seen = mutableSetOf<Long>()
        return routes.asSequence()
            .filter { it.polyline.size >= 2 && it.durationSeconds.isFinite() && it.durationSeconds > 0.0 }
            .filter { FasterRoutes.divergence(it.polyline, currentPolyline) >= MIN_DIVERGENCE }
            .filter { seen.add(Geo.revision(it.polyline)) }
            .map {
                AlternativeRoute(
                    route = it,
                    deltaSeconds = it.durationSeconds - referenceSeconds,
                    extraMeters = it.distanceMeters - referenceMeters,
                )
            }
            .sortedWith(compareBy({ it.route.durationSeconds }, { it.signature }))
            .toList()
    }

    fun outcome(
        routes: List<Route>,
        currentPolyline: List<LatLng>,
        referenceSeconds: Double,
        referenceMeters: Double,
        error: String? = null,
    ): AlternativeOutcome {
        if (!error.isNullOrBlank()) return AlternativeOutcome.Failed(error)
        val found = candidates(routes, currentPolyline, referenceSeconds, referenceMeters)
        return if (found.isEmpty()) AlternativeOutcome.NoAlternatives else AlternativeOutcome.Ready(found)
    }

    /** What both renderers draw: nothing after dismissal, otherwise the same candidates as the list. */
    fun visibleRoutes(open: Boolean, candidates: List<AlternativeRoute>): List<Route> =
        if (open) candidates.map { it.route } else emptyList()

    /** The only route the UI may adopt, after the request and navigation session both still match. */
    fun select(
        request: AlternativeRequest,
        currentId: Int,
        currentGeneration: Long,
        currentStops: List<Place>,
        stopped: Boolean,
        arrived: Boolean,
        candidates: List<AlternativeRoute>,
        index: Int,
    ): Route? {
        if (!request.isCurrent(currentId, currentGeneration, currentStops, stopped, arrived)) return null
        return candidates.getOrNull(index)?.route
    }
}
