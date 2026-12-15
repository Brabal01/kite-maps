package app.kite.core

import kotlin.math.max
import kotlin.math.min

/** One overlap-free congested interval on the selected route, in metres from its start. */
data class RouteTrafficInterval(
    val level: Int,
    val startMeters: Double,
    val endMeters: Double,
) {
    val lengthMeters: Double get() = max(0.0, endMeters - startMeters)
}

enum class RoutePaintKind { DONE, BLUE, TRAFFIC }

/** E1: what the traffic layer can honestly claim about this route right now. */
enum class TrafficCoverageStatus { LIVE_CONGESTED, LIVE_CLEAR, PARTIAL, UNAVAILABLE, STALE, DISABLED }

/** E1 coverage snapshot: status + attribution + newest real observation + span count. */
data class RouteTrafficCoverage(
    val status: TrafficCoverageStatus,
    val attribution: String?,
    val newestObservedAtMs: Long?,
    val intervalCount: Int,
)

/** A contiguous paint span; together these tile the whole route with no gap or overlap. */
data class RoutePaintSlice(
    val kind: RoutePaintKind,
    val startMeters: Double,
    val endMeters: Double,
    val level: Int? = null,
)

/**
 * Deterministic route-traffic interval slicer shared by Apple Maps and MapLibre.
 *
 * Confirmed slow/heavy spans replace the whole active stroke across their measured interval.
 * Overlaps resolve by the higher severity, adjacent equal severities merge, and the traveled part
 * is always clipped away before the renderer sees the intervals. No renderer ever guesses a
 * congestion extent from an ETA, an incident pin or a basemap colour.
 */
object RouteTraffic {
    const val MIN_SPAN_METERS = 1.0
    const val BOUNDARY_EPSILON_METERS = 0.25
    const val JOIN_EPSILON_METERS = 0.5

    /**
     * E1 four-tier semantic palette used by both renderers; opaque cores, never translucent
     * traffic paint. 1 yellow slowdown, 2 orange heavy, 3 red queue, 4 deep red standstill.
     * The cyan base route ([MapLineStyle.activeColor]) is separate and sits UNDER traffic.
     */
    fun colorHex(level: Int): Long = when (level) {
        1 -> 0xFACC15L
        2 -> 0xF97316L
        3 -> 0xEF4444L
        // G: tier 4 lifted from #991B1B keeping the deep-red family (measured >=3:1 styled).
        else -> 0xE11D48L
    }

    fun intervals(
        spans: List<TrafficSpan>,
        routeLengthMeters: Double,
        traveledMeters: Double = 0.0,
        enabled: Boolean = true,
    ): List<RouteTrafficInterval> {
        if (!enabled || spans.isEmpty()) return emptyList()
        val total = max(0.0, routeLengthMeters)
        if (total <= 1.0) return emptyList()
        val floor = traveledMeters.coerceIn(0.0, total)

        data class Clamped(val start: Double, val end: Double, val level: Int)

        val valid = spans.mapNotNull { span ->
            if (!span.startMeters.isFinite() || !span.lengthMeters.isFinite() || span.lengthMeters <= 0.0) return@mapNotNull null
            val start = max(floor, span.startMeters)
            val end = min(total, span.startMeters + span.lengthMeters)
            if (end - start < MIN_SPAN_METERS) return@mapNotNull null
            Clamped(start, end, span.level.coerceIn(1, 4))
        }
        if (valid.isEmpty()) return emptyList()

        val boundaries = valid.flatMap { listOf(it.start, it.end) }.sorted()
        val unique = ArrayList<Double>(boundaries.size)
        for (value in boundaries) {
            if (unique.lastOrNull()?.let { kotlin.math.abs(it - value) < BOUNDARY_EPSILON_METERS } == true) continue
            unique.add(value)
        }

        val out = ArrayList<RouteTrafficInterval>(unique.size)
        for (i in 0 until max(0, unique.size - 1)) {
            val start = unique[i]
            val end = unique[i + 1]
            if (end - start < JOIN_EPSILON_METERS) continue
            val mid = (start + end) * 0.5
            val winner = valid
                .filter { it.start <= mid && mid <= it.end }
                .maxWithOrNull(compareBy<Clamped> { it.level }.thenBy { it.start })
                ?: continue
            val last = out.lastOrNull()
            if (last != null && last.level == winner.level && kotlin.math.abs(last.endMeters - start) < JOIN_EPSILON_METERS) {
                out[out.size - 1] = last.copy(endMeters = end)
            } else {
                out.add(RouteTrafficInterval(winner.level, start, end))
            }
        }
        return out
    }

    fun intervals(route: Route, traveledMeters: Double = 0.0, enabled: Boolean = true): List<RouteTrafficInterval> =
        intervals(route.effectiveTrafficSpans, Geo.length(route.polyline), traveledMeters, enabled)

    /** Done → blue/traffic alternating → blue, covering exactly [0, routeLength]. */
    fun paintPlan(
        routeLengthMeters: Double,
        traveledMeters: Double,
        intervals: List<RouteTrafficInterval>,
    ): List<RoutePaintSlice> {
        val total = max(0.0, routeLengthMeters)
        if (total <= 0.0) return emptyList()
        val floor = traveledMeters.coerceIn(0.0, total)
        val out = ArrayList<RoutePaintSlice>(intervals.size * 2 + 2)
        if (floor > 0.0) out.add(RoutePaintSlice(RoutePaintKind.DONE, 0.0, floor))
        var cursor = floor
        for (interval in intervals.sortedBy { it.startMeters }) {
            val start = interval.startMeters.coerceIn(cursor, total)
            val end = interval.endMeters.coerceIn(start, total)
            if (end - start <= 0.0) continue
            if (start > cursor) out.add(RoutePaintSlice(RoutePaintKind.BLUE, cursor, start))
            out.add(RoutePaintSlice(RoutePaintKind.TRAFFIC, start, end, interval.level))
            cursor = end
        }
        if (cursor < total) out.add(RoutePaintSlice(RoutePaintKind.BLUE, cursor, total))
        return out
    }

    /** Stable revision of the provider spans: a severity-only update changes it with the same count. */
    fun spansRevision(spans: List<TrafficSpan>): Long {
        var h = -0x340d631b9c28d2b7L
        for (span in spans) {
            h = (h xor span.level.toLong()) * 0x100000001b3L
            h = (h xor span.startMeters.toRawBits()) * 0x100000001b3L
            h = (h xor span.lengthMeters.toRawBits()) * 0x100000001b3L
        }
        return h
    }

    /**
     * Route traffic model revision. Even when a refresh keeps the same interval count and bounds,
     * a changed live ETA (freshness) or any span/style revision must repaint the native overlays.
     */
    fun trafficRevision(route: Route): Long {
        var h = spansRevision(route.effectiveTrafficSpans)
        h = (h xor (route.trafficSeconds ?: 0.0).toRawBits()) * 0x100000001b3L
        h = (h xor route.typicalSeconds.toRawBits()) * 0x100000001b3L
        return h
    }

    /**
     * Revision of one painted interval. Route geometry alone is not enough: a provider refresh
     * that changes only severity (same bounds and count) must produce a new native overlay style.
     */
    fun intervalRevision(
        routeRevision: Long,
        spansRevision: Long,
        interval: RouteTrafficInterval,
    ): Long {
        var h = Geo.sliceRevision(routeRevision, interval.startMeters, interval.endMeters)
        h = (h xor (spansRevision * -7046029254386353131L)) * 0x100000001b3L
        h = (h xor interval.level.toLong()) * 0x100000001b3L
        return h
    }

    /** Stable MapLibre rebuild key; includes severity, bounds and the Traffic-off state. */
    fun paintKey(route: Route, fromMeters: Double, trafficOn: Boolean): String {
        if (!trafficOn) return "off"
        return "${route.id}:${trafficRevision(route)}:" +
            "${(fromMeters / 5.0).toInt()}:${route.effectiveTrafficSpans.size}"
    }

    /**
     * E1 explicit coverage status, derived strictly from real observations and fetch
     * outcomes. Unknown coverage is never dressed up as clear, and a whole-route ETA
     * delta (`trafficSeconds` vs `typicalSeconds`) never becomes localized congestion:
     * only measured spans (or a successful empty fetch) can claim LIVE_* states.
     */
    fun coverage(
        route: Route,
        fetch: TrafficFlowFetch? = null,
        nowMillis: Long,
        trafficOn: Boolean = true,
    ): RouteTrafficCoverage {
        if (!trafficOn) return RouteTrafficCoverage(TrafficCoverageStatus.DISABLED, null, null, 0)
        val measured = route.measuredTrafficSpans
        if (measured.isNotEmpty()) {
            val newest = measured.maxOfOrNull { it.observedAtMillis }?.takeIf { it > 0L }
            val fresh = measured.count { nowMillis - it.observedAtMillis in 0..BrnoWazeFlow.maxObservationAgeMs }
            val status = when {
                fresh > 0 && fresh < measured.size -> TrafficCoverageStatus.PARTIAL
                fresh > 0 -> TrafficCoverageStatus.LIVE_CONGESTED
                else -> TrafficCoverageStatus.STALE
            }
            return RouteTrafficCoverage(status, route.trafficAttribution, newest, measured.size)
        }
        // Provider-native spans carry no observation stamp of their own: real evidence,
        // but of unknown age — partial coverage, never a live claim.
        if (route.trafficSpans.isNotEmpty()) {
            return RouteTrafficCoverage(
                TrafficCoverageStatus.PARTIAL, route.trafficAttribution, null, route.trafficSpans.size,
            )
        }
        return when (fetch?.state) {
            TrafficFlowFetchState.FAILED, TrafficFlowFetchState.NOT_COVERED ->
                RouteTrafficCoverage(TrafficCoverageStatus.UNAVAILABLE, fetch?.source?.attribution, null, 0)
            TrafficFlowFetchState.OK, TrafficFlowFetchState.EMPTY ->
                RouteTrafficCoverage(TrafficCoverageStatus.LIVE_CLEAR, fetch?.source?.attribution, null, 0)
            null -> RouteTrafficCoverage(TrafficCoverageStatus.UNAVAILABLE, null, null, 0)
        }
    }

    /** Stable native configuration. Passing the last measured jam must never
     * trigger a map rebuild. Opaque route strokes cover the native layer. */
    @Suppress("UNUSED_PARAMETER")
    fun useNativeAppleTraffic(
        trafficOn: Boolean,
        navigating: Boolean,
        intervals: List<RouteTrafficInterval>,
    ): Boolean = trafficOn
}
