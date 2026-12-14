package app.kite.core

import kotlin.math.abs

/**
 * E5 road-incident filtering (pure core): travel-direction rejection, per-kind
 * freshness expiry, and spatial+kind deduplication. Source label ("Waze") and the
 * observation timestamp ride along on every surviving alert; nothing is predicted.
 */
object RoadIncidentFilter {
    /** Per-kind freshness windows (ms). Expired reports are never alerted. */
    fun maxAgeMs(kind: WazeAlert.Kind): Long = when (kind) {
        WazeAlert.Kind.POLICE -> 15 * 60_000L
        WazeAlert.Kind.JAM -> 30 * 60_000L
        WazeAlert.Kind.HAZARD -> 30 * 60_000L
        WazeAlert.Kind.ACCIDENT -> 60 * 60_000L
        WazeAlert.Kind.WEATHER -> 60 * 60_000L
        WazeAlert.Kind.ROADWORKS -> 24 * 60 * 60_000L
        WazeAlert.Kind.CLOSURE -> 24 * 60 * 60_000L
    }

    /** Same-kind reports closer than this along the route are one incident, not many. */
    const val DEDUP_WITHIN_METERS = 150.0

    /** Alert headings further than this from the route's travel direction are rejected. */
    const val MAX_HEADING_DELTA_DEG = 110.0

    data class FilteredIncident(
        val alert: WazeAlert,
        val alongMeters: Double,
        val freshnessMillis: Long,
        val source: String = "Waze",
    )

    fun filter(
        placed: List<PlacedAlert>,
        routeLine: List<LatLng>,
        nowMillis: Long,
    ): List<FilteredIncident> {
        val cum = if (routeLine.size >= 2) Geo.cumulative(routeLine) else null
        val fresh = placed.filter { p ->
            val age = nowMillis - p.alert.reportedAtMillis
            if (age < 0L || age > maxAgeMs(p.alert.kind)) return@filter false
            val heading = p.alert.heading
            if (heading != null && p.alert.kind != WazeAlert.Kind.CLOSURE && cum != null) {
                val routeBearing = Geo.bearing(
                    Geo.point(routeLine, maxOf(0.0, p.along - 30.0), cum),
                    Geo.point(routeLine, p.along + 30.0, cum),
                )
                if (Geo.diff(heading, routeBearing) > MAX_HEADING_DELTA_DEG) return@filter false
            }
            true
        }
        // Exact-id dedup first (refreshes re-deliver the same report), then spatial+kind:
        // within a cluster the strongest report wins (thumbs, then freshest, then earliest).
        val byId = LinkedHashMap<String, PlacedAlert>()
        for (p in fresh) if (p.alert.id !in byId) byId[p.alert.id] = p
        val sorted = byId.values.sortedBy { it.along }
        val clustered = mutableListOf<PlacedAlert>()
        for (candidate in sorted) {
            val rivalIndex = clustered.indexOfFirst {
                it.alert.kind == candidate.alert.kind &&
                    abs(it.along - candidate.along) < DEDUP_WITHIN_METERS
            }
            if (rivalIndex < 0) {
                clustered += candidate
            } else {
                val rival = clustered[rivalIndex]
                val candidateWins = candidate.alert.thumbsUp > rival.alert.thumbsUp ||
                    (candidate.alert.thumbsUp == rival.alert.thumbsUp &&
                        candidate.alert.reportedAtMillis > rival.alert.reportedAtMillis)
                if (candidateWins) clustered[rivalIndex] = candidate
            }
        }
        return clustered.sortedBy { it.along }.map { p ->
            FilteredIncident(p.alert, p.along, nowMillis - p.alert.reportedAtMillis)
        }
    }

    /** Localized freshness phrase only: "3 min ago" / "před 3 min". */
    fun freshnessPhrase(reportedAtMillis: Long, nowMillis: Long, czech: Boolean): String {
        val mins = ((nowMillis - reportedAtMillis) / 60_000L).coerceAtLeast(0L)
        return when {
            mins < 1L -> if (czech) "právě teď" else "just now"
            mins < 60L -> if (czech) "před $mins min" else "$mins min ago"
            mins < 1440L -> if (czech) "před ${mins / 60} h" else "${mins / 60} h ago"
            else -> if (czech) "před ${mins / 1440} d" else "${mins / 1440} d ago"
        }
    }

    /** Honest localized freshness with source: "Waze · 3 min ago" / "Waze · před 3 min". */
    fun freshnessLabel(reportedAtMillis: Long, nowMillis: Long, czech: Boolean): String =
        "Waze · ${freshnessPhrase(reportedAtMillis, nowMillis, czech)}"
}

/** One non-overlapping affected section for the delay summary (E3). */
data class TrafficDelaySection(
    val startMeters: Double,
    val endMeters: Double,
    val level: Int?,
    val label: String?,
    val coord: LatLng,
) {
    val lengthMeters: Double get() = maxOf(0.0, endMeters - startMeters)
}

/**
 * E3 delay summary: credible total delay, deduplicated affected distance, the primary
 * affected section, freshness and attribution. Delay seconds come only from a real ETA
 * delta (`trafficSeconds - typicalSeconds`) paired with real affected sections; an ETA
 * delta alone (or sections alone) never fabricates the other half.
 */
data class TrafficDelaySummary(
    val totalDelaySeconds: Double?,
    val affectedMeters: Double,
    val sections: List<TrafficDelaySection>,
    val newestObservedAtMs: Long?,
    val attribution: String?,
) {
    val primary: TrafficDelaySection? get() = sections.firstOrNull()
    val hasSections: Boolean get() = sections.isNotEmpty()
}

object TrafficDelayPlanner {
    fun summarize(
        route: Route,
        intervals: List<RouteTrafficInterval>,
        alerts: List<PlacedAlert>,
        nowMillis: Long,
    ): TrafficDelaySummary {
        if (route.mode != TravelMode.DRIVE || route.polyline.size < 2) {
            return TrafficDelaySummary(null, 0.0, emptyList(), null, route.trafficAttribution)
        }
        val cum = Geo.cumulative(route.polyline)
        val total = cum.last()
        val jamAlerts = alerts.filter {
            it.alert.kind == WazeAlert.Kind.JAM || it.alert.kind == WazeAlert.Kind.CLOSURE ||
                it.alert.kind == WazeAlert.Kind.ACCIDENT || it.alert.kind == WazeAlert.Kind.ROADWORKS
        }
        val sections = mutableListOf<TrafficDelaySection>()
        // Affected distance = union of interval ranges (intervals are already disjoint);
        // an alert inside a section labels it, an alert outside becomes a point section
        // that adds no double-counted distance.
        var affected = 0.0
        for (interval in intervals) {
            val start = interval.startMeters.coerceIn(0.0, total)
            val end = interval.endMeters.coerceIn(start, total)
            if (end - start <= 0.0) continue
            affected += end - start
            val inside = jamAlerts.firstOrNull { it.along in start..end }
            val label = inside?.alert?.street ?: inside?.alert?.title
            sections += TrafficDelaySection(
                startMeters = start, endMeters = end, level = interval.level,
                label = label, coord = Geo.point(route.polyline, (start + end) / 2.0, cum),
            )
        }
        for (alert in jamAlerts) {
            val at = alert.along.coerceIn(0.0, total)
            if (sections.any { at in it.startMeters..it.endMeters }) continue
            sections += TrafficDelaySection(
                startMeters = at, endMeters = at, level = null,
                label = alert.alert.street ?: alert.alert.title,
                coord = Geo.point(route.polyline, at, cum),
            )
        }
        sections.sortBy { it.startMeters }
        val etaDelta = (route.trafficSeconds ?: 0.0) - route.typicalSeconds
        val delay = if (sections.isNotEmpty() && etaDelta > 0.0 && etaDelta.isFinite()) etaDelta else null
        val newest = (route.measuredTrafficSpans.maxOfOrNull { it.observedAtMillis } ?: 0L)
            .coerceAtLeast(alerts.maxOfOrNull { it.alert.reportedAtMillis } ?: 0L)
            .takeIf { it > 0L }
        return TrafficDelaySummary(delay, affected, sections, newest, route.trafficAttribution)
    }
}
