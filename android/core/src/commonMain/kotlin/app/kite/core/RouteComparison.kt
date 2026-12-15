package app.kite.core

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What a provider actually told us about tolls on a route.
 *
 * [TOLL_FREE_CONFIRMED] is only ever produced by an authoritative answer that contained no toll
 * road. Missing or failed data is [UNKNOWN]: it must never be shown as "no tolls".
 */
enum class TollEvidence { HAS_TOLLS, TOLL_FREE_CONFIRMED, UNKNOWN }

data class RouteTollInfo(
    val evidence: TollEvidence = TollEvidence.UNKNOWN,
    val names: List<String> = emptyList(),
)

/** The one mapping from a provider/matcher answer to evidence. A null answer is not "no tolls". */
object TollEvidencePolicy {
    fun fromMapMatch(names: List<String>?): RouteTollInfo = when {
        names == null -> RouteTollInfo(TollEvidence.UNKNOWN)
        names.isEmpty() -> RouteTollInfo(TollEvidence.TOLL_FREE_CONFIRMED)
        else -> RouteTollInfo(
            evidence = TollEvidence.HAS_TOLLS,
            names = names.filter { it.isNotBlank() }.distinct(),
        )
    }
}

/** A factual difference worth showing, never a guess. */
enum class RouteBenefit { FASTEST, SHORTEST, LESS_DELAY, AVOIDS_TOLLS, TOLL_FREE, USES_TOLLS }

/** One route compared with the route currently selected/driven. */
data class RouteComparisonRow(
    val routeId: String,
    val index: Int,
    val isSelected: Boolean,
    val durationSeconds: Double,
    val distanceMeters: Double,
    /** Candidate minus selected. Positive is slower/longer. */
    val deltaSeconds: Double,
    val deltaMeters: Double,
    val arrivalMillis: Long,
    val tollEvidence: TollEvidence,
    val tollNames: List<String>,
    val benefits: List<RouteBenefit>,
    /**
     * D1: signed delta between the *displayed* (minute-rounded) durations of candidate and
     * selected, so "13 min" cards can never claim "+1 min" against each other — the delta
     * is derived from the same rounded values the cards show.
     */
    val displayDeltaMinutes: Int = 0,
) {
    val sameTime: Boolean get() = abs(deltaSeconds) <= RouteComparison.SAME_TIME_SECONDS
    val sameDistance: Boolean get() = abs(deltaMeters) <= RouteComparison.SAME_DISTANCE_METERS
    val faster: Boolean get() = deltaSeconds < -RouteComparison.SAME_TIME_SECONDS
    val slower: Boolean get() = deltaSeconds > RouteComparison.SAME_TIME_SECONDS
}

/**
 * C4: the same comparison for planning cards and live alternatives. The reference is always the
 * route currently selected (planning) or the accepted route with its remaining ETA (live).
 *
 * Toll evidence is copied, never derived: an unknown route produces no toll-free and no
 * avoidance benefit.
 */
object RouteComparison {
    const val SAME_TIME_SECONDS = 30.0
    const val SAME_DISTANCE_METERS = 100.0
    const val LESS_DELAY_SECONDS = 120.0

    /** The one minute-rounding every displayed duration/delta/arrival derives from. */
    fun roundedMinutes(seconds: Double): Long =
        if (seconds.isFinite() && seconds > 0.0) kotlin.math.round(seconds / 60.0).toLong() else 0L

    data class Candidate(
        val route: Route,
        val index: Int,
        /** Planning uses the full route; live passes the remaining ETA/distance for the accepted route. */
        val durationSeconds: Double = route.durationSeconds,
        val distanceMeters: Double = route.distanceMeters,
        val tollEvidence: TollEvidence = TollEvidence.UNKNOWN,
        val tollNames: List<String> = emptyList(),
    )

    fun rows(
        candidates: List<Candidate>,
        selectedId: String,
        nowMillis: Long,
        schedule: TripSchedule? = null,
        dwellSeconds: Double = 0.0,
    ): List<RouteComparisonRow> {
        if (candidates.isEmpty()) return emptyList()
        val selected = candidates.firstOrNull { it.route.id == selectedId } ?: candidates.first()
        val fastest = candidates.minOfOrNull { it.durationSeconds } ?: selected.durationSeconds
        val shortest = candidates.minOfOrNull { it.distanceMeters } ?: selected.distanceMeters
        val selectedDelay = delaySeconds(selected)
        return candidates.map { c ->
            val isSelected = c.route.id == selected.route.id
            val delay = delaySeconds(c)
            val benefits = buildList {
                // "Fastest"/"Shortest" are relative badges: a lone route must not claim them.
                if (candidates.size > 1 && c.durationSeconds <= fastest + 0.5) add(RouteBenefit.FASTEST)
                if (candidates.size > 1 && c.distanceMeters <= shortest + 0.5) add(RouteBenefit.SHORTEST)
                if (!isSelected && delay != null && selectedDelay != null &&
                    delay <= selectedDelay - LESS_DELAY_SECONDS
                ) {
                    add(RouteBenefit.LESS_DELAY)
                }
                if (!isSelected && c.tollEvidence == TollEvidence.TOLL_FREE_CONFIRMED &&
                    selected.tollEvidence == TollEvidence.HAS_TOLLS
                ) {
                    add(RouteBenefit.AVOIDS_TOLLS)
                }
                when (c.tollEvidence) {
                    TollEvidence.TOLL_FREE_CONFIRMED -> add(RouteBenefit.TOLL_FREE)
                    TollEvidence.HAS_TOLLS -> add(RouteBenefit.USES_TOLLS)
                    TollEvidence.UNKNOWN -> Unit
                }
            }
            RouteComparisonRow(
                routeId = c.route.id,
                index = c.index,
                isSelected = isSelected,
                durationSeconds = c.durationSeconds,
                distanceMeters = c.distanceMeters,
                deltaSeconds = c.durationSeconds - selected.durationSeconds,
                deltaMeters = c.distanceMeters - selected.distanceMeters,
                // C7: displayed arrival follows the chosen schedule (depart-at adds travel +
                // dwell; arrive-by lands every candidate on the requested arrival, its
                // required departure differing per route). Leave-now keeps now + duration.
                // D1: leave-now arrival uses the same minute-rounded duration the card shows,
                // so duration + delta + arrival clock are mutually consistent to the minute.
                arrivalMillis = if (schedule != null) {
                    ScheduleSupport.arrivalMillis(schedule, nowMillis, c.durationSeconds, dwellSeconds)
                } else {
                    nowMillis + roundedMinutes(c.durationSeconds) * 60_000L
                },
                tollEvidence = c.tollEvidence,
                tollNames = c.tollNames,
                benefits = benefits,
                displayDeltaMinutes = (roundedMinutes(c.durationSeconds) -
                    roundedMinutes(selected.durationSeconds)).toInt(),
            )
        }
    }

    /** Planning rows over the whole mode's list, with [selectedIndex] resolving to [Route.id]. */
    fun planningRows(
        routes: List<Route>,
        selectedIndex: Int,
        nowMillis: Long,
        tollInfo: Map<String, RouteTollInfo> = emptyMap(),
        schedule: TripSchedule? = null,
        dwellSeconds: Double = 0.0,
    ): List<RouteComparisonRow> {
        if (routes.isEmpty()) return emptyList()
        val selected = routes.getOrNull(selectedIndex) ?: routes.first()
        return rows(
            candidates = routes.mapIndexed { i, r ->
                val toll = tollInfo[r.id] ?: RouteTollInfo()
                Candidate(
                    route = r,
                    index = i,
                    tollEvidence = toll.evidence,
                    tollNames = toll.names,
                )
            },
            selectedId = selected.id,
            nowMillis = nowMillis,
            schedule = schedule,
            dwellSeconds = dwellSeconds,
        )
    }

    /** Delay over the route's own typical time, only when the provider supplied traffic data. */
    fun delaySeconds(c: Candidate): Double? {
        val traffic = c.route.trafficSeconds ?: return null
        val typical = c.route.typicalSeconds
        if (!typical.isFinite() || typical <= 0.0) return null
        return (traffic - typical).coerceAtLeast(0.0)
    }

    /** Signed whole minutes, neutral inside the same-time band; never a fake ETA. */
    fun deltaLabel(seconds: Double): String {
        if (!seconds.isFinite()) return "ETA unavailable"
        if (abs(seconds) <= SAME_TIME_SECONDS) return "Same time"
        val minutes = (seconds / 60.0).roundToInt()
        return when {
            minutes < 0 -> "$minutes min"
            minutes > 0 -> "+$minutes min"
            else -> "Same time"
        }
    }
}
