package app.kite.core

import kotlin.math.abs
import kotlin.math.min

/**
 * One measured directed-flow segment from an authorized provider. Geometry is the source's own
 * road line; [bearingDegrees] is the direction of travel. No basemap colour, ETA or incident pin
 * is accepted as a substitute for this evidence.
 */
data class TrafficFlowSegment(
    val id: String = "",
    val line: List<LatLng>,
    val bearingDegrees: Double? = null,
    /** Explicit measured severity, 1 slow / 2 heavy / 3 queue / 4 standstill; 0 derives it from the speeds. */
    val level: Int = 0,
    val speedKmh: Double? = null,
    val freeFlowKmh: Double? = null,
    /** Source observation time. Unknown age (0) is rejected, never treated as fresh. */
    val observedAtMillis: Long = 0L,
    /** Known provider quality, or null when the source documents no score (an authorized feed). */
    val confidence: Double? = null,
    /** Provider context, kept for evidence/attribution; never used as geometry. */
    val street: String? = null,
    val region: String? = null,
    val country: String? = null,
) {
    fun effectiveLevel(): Int? = when {
        level in 1..4 -> level
        else -> TrafficFlowMatcher.levelFor(speedKmh, freeFlowKmh)
    }
}

data class TrafficFlowPolicy(
    val maxObservationAgeMs: Long = 5 * 60_000L,
    val minConfidence: Double = 0.60,
    /** Any source vertex this far from the route makes the segment partly off-route. */
    val maxOffsetMeters: Double = 22.0,
    /** A parallel frontage road is typically >12 m away even when its bearing is identical. */
    val maxMedianOffsetMeters: Double = 12.0,
    val maxHeadingDeltaDegrees: Double = 55.0,
    val minCoveredFraction: Double = 0.65,
    val minMatchedMeters: Double = 25.0,
    /** Reject a tiny source link projected across a route loop or a shared motorway stretch. */
    val maxRouteStretchFactor: Double = 2.5,
)

data class TrafficFlowMatch(
    val segmentId: String,
    val span: TrafficSpan,
    val observedAtMillis: Long,
    val coverageFraction: Double,
    val medianOffsetMeters: Double,
    val headingDeltaDegrees: Double,
)

/**
 * Pure directed matching for a future authorized route-flow adapter.
 *
 * Only a real source road segment is matched, using geometry, spatial proximity, travel direction,
 * coverage and freshness. The opposite carriageway, a parallel frontage road, an off-route ramp and
 * stale/low-confidence evidence are all rejected. The route still comes from its existing provider;
 * flow data only paints measured intervals and never replaces geometry or maneuvers.
 */
object TrafficFlowMatcher {
    /**
     * Speed relative to free flow, from a documented measured flow feed.
     * E1 tiers: ratio < 0.10 standstill (4), < 0.25 queue (3), < 0.50 heavy (2),
     * < 0.75 slowdown (1), otherwise no congestion (null — neutral base, never invented).
     */
    fun levelFor(speedKmh: Double?, freeFlowKmh: Double?): Int? {
        if (speedKmh == null || freeFlowKmh == null) return null
        if (!speedKmh.isFinite() || !freeFlowKmh.isFinite() || freeFlowKmh <= 0.0) return null
        val ratio = (speedKmh / freeFlowKmh).coerceIn(0.0, 2.0)
        return when {
            ratio < 0.10 -> 4
            ratio < 0.25 -> 3
            ratio < 0.50 -> 2
            ratio < 0.75 -> 1
            else -> null
        }
    }

    private fun sanitize(line: List<LatLng>): List<LatLng> {
        val out = ArrayList<LatLng>(line.size)
        for (p in line) {
            if (!p.lat.isFinite() || !p.lng.isFinite() || abs(p.lat) > 90.0 || abs(p.lng) > 180.0) continue
            if (out.lastOrNull()?.let { it.distanceTo(p) < 0.1 } == true) continue
            out.add(p)
        }
        return out
    }

    private fun normalizedBearing(degrees: Double): Double =
        ((degrees % 360.0) + 360.0) % 360.0

    fun match(
        routeLine: List<LatLng>,
        segments: List<TrafficFlowSegment>,
        nowMillis: Long,
        policy: TrafficFlowPolicy = TrafficFlowPolicy(),
    ): List<TrafficFlowMatch> {
        val route = sanitize(routeLine)
        if (route.size < 2 || segments.isEmpty()) return emptyList()
        val cum = Geo.cumulative(route)
        val total = cum.last()
        if (total <= 1.0) return emptyList()

        val out = ArrayList<TrafficFlowMatch>()
        for (segment in segments) {
            val line = sanitize(segment.line)
            if (line.size < 2) continue
            val level = segment.effectiveLevel() ?: continue
            // Unknown quality is allowed only for an authorized feed with no documented score
            // (Brno); every geometric, freshness and direction threshold below still applies.
            val confidence = segment.confidence
            if (confidence != null && (!confidence.isFinite() || confidence < policy.minConfidence)) continue
            if (segment.observedAtMillis <= 0L) continue
            val age = nowMillis - segment.observedAtMillis
            if (age < 0L || age > policy.maxObservationAgeMs) continue

            val heading = segment.bearingDegrees
                ?.takeIf { it.isFinite() }
                ?.let(::normalizedBearing)
                ?: normalizedBearing(Geo.bearing(line.first(), line.last()))

            val projections = line.map { Geo.project(it, route, cum) }
            val offsets = projections.map { it.offset }
            // A ramp that leaves the selected carriageway has an endpoint off the route.
            if (offsets.first() > policy.maxOffsetMeters || offsets.last() > policy.maxOffsetMeters) continue

            var matchedLength = 0.0
            var sourceLength = 0.0
            for (i in 0 until line.size - 1) {
                val length = line[i].distanceTo(line[i + 1])
                sourceLength += length
                if (offsets[i] <= policy.maxOffsetMeters && offsets[i + 1] <= policy.maxOffsetMeters) {
                    matchedLength += length
                }
            }
            if (sourceLength <= 0.0) continue
            val coverage = matchedLength / sourceLength
            if (coverage < policy.minCoveredFraction) continue

            val matchedAlongs = projections.indices
                .filter { offsets[it] <= policy.maxOffsetMeters }
                .map { projections[it].along }
            if (matchedAlongs.size < 2) continue
            val start = matchedAlongs.min()
            val end = matchedAlongs.max()
            val intervalLength = end - start
            if (intervalLength < policy.minMatchedMeters) continue
            if (intervalLength > sourceLength * policy.maxRouteStretchFactor + 100.0) continue

            val medianOffset = offsets.sorted()[offsets.size / 2]
            if (medianOffset > policy.maxMedianOffsetMeters) continue

            // Direction is measured over the matched route interval, not a whole curving link.
            val bearingFrom = Geo.point(route, start + min(10.0, intervalLength / 4.0), cum)
            val bearingTo = Geo.point(route, end, cum)
            val headingDelta = Geo.diff(heading, Geo.bearing(bearingFrom, bearingTo))
            if (headingDelta > policy.maxHeadingDeltaDegrees) continue

            out.add(
                TrafficFlowMatch(
                    segmentId = segment.id,
                    span = TrafficSpan(level, start, intervalLength),
                    observedAtMillis = segment.observedAtMillis,
                    coverageFraction = coverage,
                    medianOffsetMeters = medianOffset,
                    headingDeltaDegrees = headingDelta,
                ),
            )
        }
        return out.sortedBy { it.span.startMeters }
    }

    /** Matched measured flow, already overlap-resolved by [RouteTraffic]. */
    fun intervals(
        routeLine: List<LatLng>,
        segments: List<TrafficFlowSegment>,
        nowMillis: Long,
        policy: TrafficFlowPolicy = TrafficFlowPolicy(),
    ): List<RouteTrafficInterval> = RouteTraffic.intervals(
        match(routeLine, segments, nowMillis, policy).map { it.span },
        Geo.length(routeLine),
    )
}

/**
 * The one bounded refresh gate for measured route flow (C follow-up): at most one fetch
 * per [INTERVAL_MS] while guidance is live, however often GPS fixes or the periodic
 * foreground tick ask. Pure and clock-injected so the gate is JVM-testable; the actual
 * fetch additionally respects traffic consent, provider caching and per-observation
 * expiry downstream.
 */
object TrafficRefreshPolicy {
    const val INTERVAL_MS = 60_000L

    fun due(lastMillis: Long, nowMillis: Long, loading: Boolean, intervalMs: Long = INTERVAL_MS): Boolean =
        !loading && nowMillis - lastMillis > intervalMs
}

/**
 * Attach measured flow to an existing route without touching its geometry, maneuvers or provider.
 * A failed fetch keeps the last confirmed spans; a successful empty answer clears them. This is the
 * single path used by preview, Start, reroute and the periodic refresh.
 */
object TrafficFlowRoute {
    /** Build short, directed links only from reported congestion. An unrelated ETA,
     * or a directions reply with just endpoints, cannot colour a route. */
    fun directionsSegments(routes: List<Route>, receivedAt: Long): List<TrafficFlowSegment> = buildList {
        for (route in routes) {
            if (route.mode != TravelMode.DRIVE || route.polyline.size < 3 || route.trafficSpans.isEmpty()) continue
            val cum = Geo.cumulative(route.polyline)
            for (interval in RouteTraffic.intervals(route.trafficSpans, cum.last())) {
                // Short links retain common stretches where two routes diverge, and
                // sampling inside each link rejects shortcuts across a long bend.
                val pieces = kotlin.math.ceil(interval.lengthMeters / 250.0).toInt().coerceAtLeast(1)
                val step = interval.lengthMeters / pieces
                for (i in 0 until pieces) {
                    val line = List(6) { j ->
                        Geo.point(route.polyline, interval.startMeters + step * (i + j / 5.0), cum)
                    }
                    add(TrafficFlowSegment(line = line, level = interval.level, observedAtMillis = receivedAt))
                }
            }
        }
    }

    /** Null denotes an unsuccessful request. Keep each source's last fresh reply independently. */
    fun combine(route: Route, regional: TrafficFlowFetch, directions: List<TrafficFlowSegment>?, now: Long): Route {
        if (route.mode != TravelMode.DRIVE) return route
        val current = expire(route, now)
        val local = apply(current, regional, now).measuredTrafficSpans.filterNot { it.fromDirections }
        val existingGlobal = current.measuredTrafficSpans.filter { it.fromDirections }
        val freshGlobal = if (directions == null) existingGlobal
        else TrafficFlowMatcher.match(route.polyline, directions, now,
            TrafficFlowPolicy(minCoveredFraction = 1.0, maxRouteStretchFactor = 1.3, minMatchedMeters = 10.0))
            .map { MeasuredTrafficSpan(it.span, it.observedAtMillis, fromDirections = true) }
        // E1 out-of-order guard: a directions answer stamped older than the fresher global
        // spans already on the route must never overwrite them.
        val global = if (freshGlobal.isNotEmpty() && existingGlobal.isNotEmpty() &&
            (freshGlobal.maxOfOrNull { it.observedAtMillis } ?: Long.MIN_VALUE) <
            (existingGlobal.maxOfOrNull { it.observedAtMillis } ?: Long.MIN_VALUE)
        ) existingGlobal else freshGlobal
        val labels = listOfNotNull(
            regional.source.attribution.takeIf { local.isNotEmpty() },
            "Google Maps".takeIf { global.isNotEmpty() },
        )
        return current.copy(
            measuredTrafficSpans = local + global,
            trafficAttribution = labels.takeIf { it.isNotEmpty() }?.joinToString(" · "),
            // A successful refresh supersedes a Google route's original, untimed snapshot.
            trafficSpans = if (directions != null && route.source == "google") emptyList() else current.trafficSpans,
        )
    }


    fun apply(route: Route, fetch: TrafficFlowFetch, nowMillis: Long): Route {
        if (route.mode != TravelMode.DRIVE) return route
        // Expire old observations even on a failed refresh: each span owns its source UTC.
        val current = expire(route, nowMillis)
        // A failed refresh keeps the still-fresh confirmed regional spans. Any successful answer,
        // including NOT_COVERED and EMPTY, clears only the regional layer; provider-native
        // Google spans in Route.trafficSpans are never overwritten.
        if (fetch.state == TrafficFlowFetchState.FAILED) return current
        val segments = if (fetch.state == TrafficFlowFetchState.OK) fetch.segments else emptyList()
        val incoming = TrafficFlowMatcher.match(route.polyline, segments, nowMillis)
            .map {
                MeasuredTrafficSpan(
                    span = TrafficSpan(it.span.level, it.span.startMeters, it.span.lengthMeters),
                    observedAtMillis = it.observedAtMillis,
                )
            }
            .sortedBy { it.span.startMeters }
        // E1 out-of-order guard (per span): an incoming span that overlaps a still-valid
        // regional span observed AFTER it must never overwrite the fresher evidence.
        // Non-overlapping incoming spans still land; a successful empty answer above
        // already returned the cleared layer, so this only protects fresher overlaps.
        val existingRegional = current.measuredTrafficSpans.filterNot { it.fromDirections }
        val measured = if (incoming.isEmpty() || existingRegional.isEmpty()) incoming else {
            val accepted = incoming.filter { span ->
                existingRegional.none { old ->
                    old.observedAtMillis > span.observedAtMillis &&
                        span.span.startMeters < old.span.startMeters + old.span.lengthMeters &&
                        old.span.startMeters < span.span.startMeters + span.span.lengthMeters
                }
            }
            val retained = existingRegional.filter { old ->
                incoming.any { span ->
                    span.observedAtMillis < old.observedAtMillis &&
                        span.span.startMeters < old.span.startMeters + old.span.lengthMeters &&
                        old.span.startMeters < span.span.startMeters + span.span.lengthMeters
                }
            }
            (accepted + retained).sortedBy { it.span.startMeters }
        }
        return current.copy(
            measuredTrafficSpans = measured,
            trafficAttribution = if (measured.isEmpty()) null else fetch.source.attribution,
        )
    }

    /** Clear each regional interval once its own source observation is older than the contract. */
    fun expire(route: Route, nowMillis: Long, maxAgeMs: Long = BrnoWazeFlow.maxObservationAgeMs): Route {
        if (route.measuredTrafficSpans.isEmpty()) return route
        val kept = route.measuredTrafficSpans.filter { nowMillis - it.observedAtMillis in 0..maxAgeMs }
        if (kept.size == route.measuredTrafficSpans.size) return route
        return route.copy(
            measuredTrafficSpans = kept,
            trafficAttribution = if (kept.isEmpty()) null else route.trafficAttribution,
        )
    }
}
