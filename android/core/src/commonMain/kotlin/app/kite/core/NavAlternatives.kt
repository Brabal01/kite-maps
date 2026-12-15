package app.kite.core

import kotlin.math.abs
import kotlin.math.roundToInt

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

    /** Signed minutes against the current remaining ETA at the same instant. */
    val deltaLabel: String get() = NavAlternatives.deltaLabel(deltaSeconds)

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

    /** D2: stable identity for atomic adoption — never a mutable list index. */
    val candidateId: String get() = signature
}

/** D2: what a deliberate tap on a map stroke / time bubble / strip card decided. */
sealed interface AlternativeTapDecision {
    /** Adopt exactly this candidate now (single unambiguous tap, guards passed). */
    data class Adopt(val route: Route, val candidateId: String) : AlternativeTapDecision

    /** The tap hit several close alternatives: ask, never guess. */
    data class Disambiguate(val candidates: List<AlternativeRoute>) : AlternativeTapDecision

    /** Tapped the current route (or nothing valid): keep the accepted route. */
    data object KeepCurrent : AlternativeTapDecision

    /** Stale request or the driver has moved past the option: keep route, offer refresh. */
    data class Stale(val reason: String) : AlternativeTapDecision
}

/**
 * D2 atomic tap resolution: request generation + route generation + waypoint sequence must
 * still match, the GPS/early-approach guard must pass for the tapped candidate, and only an
 * unambiguous tap adopts. This is the single decision point behind map taps, time bubbles,
 * strip cards, and VoiceOver — all keyed by stable candidate identity, never list index.
 */
object NavAlternativeAdoption {

    fun resolveTap(
        request: AlternativeRequest,
        currentId: Int,
        currentGeneration: Long,
        currentStops: List<Place>,
        stopped: Boolean,
        arrived: Boolean,
        candidates: List<AlternativeRoute>,
        tappedCandidateIds: List<String>,
        fix: AdoptionFix?,
        expectedAlongMeters: Double,
        routeBearing: Double?,
    ): AlternativeTapDecision {
        if (!request.isCurrent(currentId, currentGeneration, currentStops, stopped, arrived)) {
            return AlternativeTapDecision.Stale("request-changed")
        }
        val tapped = tappedCandidateIds
            .mapNotNull { id -> candidates.firstOrNull { it.candidateId == id } }
            .distinctBy { it.candidateId }
        if (tapped.isEmpty()) return AlternativeTapDecision.KeepCurrent
        if (tapped.size > 1) return AlternativeTapDecision.Disambiguate(tapped)
        val candidate = tapped.single()
        if (!NavAdoption.stillOnEarlyApproach(candidate.route, fix, expectedAlongMeters, routeBearing)) {
            return AlternativeTapDecision.Stale("moved")
        }
        return AlternativeTapDecision.Adopt(candidate.route, candidate.candidateId)
    }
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
    /** Prefer the most separated branch, measuring against segments so a
     * sparse, shared straight road cannot look like a fork. */
    fun labelPoint(route: Route, others: List<Route>): LatLng {
        val cum = Geo.cumulative(route.polyline)
        val lines = others.filter { it.polyline.size >= 2 }.map { it.polyline to Geo.cumulative(it.polyline) }
        return (2..18).map { Geo.point(route.polyline, cum.last() * it / 20, cum) }.maxBy { point ->
            lines.minOfOrNull { (line, lengths) -> Geo.project(point, line, lengths).offset } ?: 0.0
        }
    }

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
            .filter {
                // A distinct footpath can stay within a single city block of the original.
                if (it.mode == TravelMode.WALK) {
                    val cum = Geo.cumulative(it.polyline)
                    val current = Geo.cumulative(currentPolyline)
                    (1..39).count { i ->
                        Geo.project(Geo.point(it.polyline, cum.last() * i / 40, cum), currentPolyline, current).offset >= 15.0
                    } >= 2
                } else FasterRoutes.divergence(it.polyline, currentPolyline) >= MIN_DIVERGENCE
            }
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

    /**
     * A chosen row is only a preview. It never changes guidance; the map can emphasise it while
     * the accepted remaining route keeps its own blue line and progress.
     */
    fun preview(candidates: List<AlternativeRoute>, index: Int): AlternativeRoute? =
        candidates.getOrNull(index)

    /** Signed minutes, neutral for a tie, and an explicit unavailable state rather than a fake ETA. */
    fun deltaLabel(deltaSeconds: Double): String {
        if (!deltaSeconds.isFinite()) return "ETA unavailable"
        val minutes = (deltaSeconds / 60.0).roundToInt()
        return when {
            minutes < 0 -> "-${-minutes} min"
            minutes > 0 -> "+$minutes min"
            else -> "±0 min"
        }
    }

    /** Explicit confirmation of the previewed row; a missing preview cannot adopt anything. */
    fun confirm(
        request: AlternativeRequest,
        currentId: Int,
        currentGeneration: Long,
        currentStops: List<Place>,
        stopped: Boolean,
        arrived: Boolean,
        candidates: List<AlternativeRoute>,
        previewIndex: Int?,
    ): Route? {
        val index = previewIndex ?: return null
        if (preview(candidates, index) == null) return null
        return select(request, currentId, currentGeneration, currentStops, stopped, arrived, candidates, index)
    }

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
