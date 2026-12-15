package app.kite.core

/**
 * Stage J1: bounded, opt-in, redacted traffic-paint diagnostics.
 *
 * Default OFF. When enabled it keeps only the last [MAX_ENTRIES] snapshot summaries in a
 * ring buffer: generation + anonymized shape fingerprint (a hash, never coordinates),
 * source category, observation age, span counts with rejection reasons, severities and
 * clipped interval lengths, paint key / traffic revision, layer-order summary and draw
 * count. No coordinates, no raw user trips, no API keys, no network telemetry — recording
 * is a pure in-memory append that costs nothing while disabled.
 */

enum class TrafficSourceCategory { REGIONAL_FLOW, DIRECTIONS_FLOW, PROVIDER_NATIVE, NONE }

data class TrafficPaintDiagnostic(
    val routeGeneration: Long,
    /** Hash of the route polyline (Geo.revision) — correlation without coordinates. */
    val shapeFingerprint: Long,
    val sourceCategory: TrafficSourceCategory,
    val observationAgeMs: Long? = null,
    val inputSpanCount: Int = 0,
    val matchedSpanCount: Int = 0,
    val rejectedSpanCount: Int = 0,
    val rejectionCounts: Map<TrafficRejectionReason, Int> = emptyMap(),
    val severities: List<Int> = emptyList(),
    val clippedIntervalLengthsMeters: List<Double> = emptyList(),
    val paintKey: String = "",
    val trafficRevision: Long = 0L,
    val layerOrderSummary: String = "",
    val drawCount: Int = 0,
)

class TrafficPaintDiagnostics(
    /** Opt-in switch; default off so production pays nothing and stores nothing. */
    var enabled: Boolean = false,
    private val maxEntries: Int = MAX_ENTRIES,
) {
    private val lock = KLock()
    private val ring = ArrayDeque<TrafficPaintDiagnostic>(maxEntries.coerceAtLeast(1))

    /** Appends when enabled (evicting the oldest past capacity); returns whether it stored. */
    fun record(entry: TrafficPaintDiagnostic): Boolean {
        if (!enabled) return false
        lock.locked {
            ring.addLast(entry)
            while (ring.size > maxEntries.coerceAtLeast(1)) ring.removeFirst()
        }
        return true
    }

    fun snapshot(): List<TrafficPaintDiagnostic> = lock.locked { ring.toList() }

    fun clear() {
        lock.locked { ring.clear() }
    }

    val size: Int get() = lock.locked { ring.size }

    companion object {
        const val MAX_ENTRIES = 48

        /** Shared layer-order description both renderers must satisfy (traffic over blue core). */
        const val LAYER_ORDER_SUMMARY = "done<route-main<casing:traffic<traffic<turn-arrow"

        fun fingerprint(route: Route): Long = Geo.revision(route.polyline)

        fun sourceCategory(route: Route): TrafficSourceCategory = when {
            route.measuredTrafficSpans.any { it.fromDirections } -> TrafficSourceCategory.DIRECTIONS_FLOW
            route.measuredTrafficSpans.isNotEmpty() -> TrafficSourceCategory.REGIONAL_FLOW
            route.trafficSpans.isNotEmpty() -> TrafficSourceCategory.PROVIDER_NATIVE
            else -> TrafficSourceCategory.NONE
        }

        /** Matcher-level entry: real input/matched/rejected counts with per-reason tallies. */
        fun entryFromMatch(
            route: Route,
            routeGeneration: Long,
            sourceCategory: TrafficSourceCategory,
            nowMillis: Long,
            result: TrafficFlowMatchResult,
            intervals: List<RouteTrafficInterval>,
            paintKey: String,
            trafficRevision: Long,
            layerOrderSummary: String = LAYER_ORDER_SUMMARY,
        ): TrafficPaintDiagnostic {
            val newest = route.measuredTrafficSpans.maxOfOrNull { it.observedAtMillis }?.takeIf { it > 0L }
            return TrafficPaintDiagnostic(
                routeGeneration = routeGeneration,
                shapeFingerprint = fingerprint(route),
                sourceCategory = sourceCategory,
                observationAgeMs = newest?.let { (nowMillis - it).coerceAtLeast(0L) },
                inputSpanCount = result.inputCount,
                matchedSpanCount = result.matches.size,
                rejectedSpanCount = result.rejectedCount,
                rejectionCounts = result.rejections,
                severities = intervals.map { it.level },
                clippedIntervalLengthsMeters = intervals.map { it.lengthMeters },
                paintKey = paintKey,
                trafficRevision = trafficRevision,
                layerOrderSummary = layerOrderSummary,
                drawCount = intervals.size,
            )
        }

        /** Paint-level entry used by Navigator refreshes (no matcher tally available there). */
        fun entryFromPaint(
            route: Route,
            routeGeneration: Long,
            nowMillis: Long,
            intervals: List<RouteTrafficInterval>,
            paintKey: String,
        ): TrafficPaintDiagnostic {
            val newest = route.measuredTrafficSpans.maxOfOrNull { it.observedAtMillis }?.takeIf { it > 0L }
            val spans = route.effectiveTrafficSpans.size
            return TrafficPaintDiagnostic(
                routeGeneration = routeGeneration,
                shapeFingerprint = fingerprint(route),
                sourceCategory = sourceCategory(route),
                observationAgeMs = newest?.let { (nowMillis - it).coerceAtLeast(0L) },
                inputSpanCount = spans,
                matchedSpanCount = spans,
                rejectedSpanCount = 0,
                severities = intervals.map { it.level },
                clippedIntervalLengthsMeters = intervals.map { it.lengthMeters },
                paintKey = paintKey,
                trafficRevision = RouteTraffic.trafficRevision(route),
                layerOrderSummary = LAYER_ORDER_SUMMARY,
                drawCount = intervals.size,
            )
        }
    }
}
