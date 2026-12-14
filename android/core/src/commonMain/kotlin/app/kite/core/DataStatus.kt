package app.kite.core

/** E6 per-source honesty states. CLEAR = checked, nothing wrong. LIVE = real-time fresh. */
enum class DataSourceState { LIVE, CLEAR, PARTIAL, CACHED, STALE, LOADING, UNAVAILABLE, OFF }

/** One source's honest status: state, last real update, why (when not fine), attribution. */
data class DataSourceEntry(
    val id: String,
    val state: DataSourceState,
    val lastUpdateMillis: Long?,
    val reason: String?,
    val attribution: String?,
)

/**
 * E6 aggregated snapshot. [hasLiveIndicator] is true ONLY when a real-time source
 * (traffic or incidents) is LIVE/CLEAR with a fresh timestamp — never for stale,
 * cached, unavailable, loading or off sources, and never for on-demand routing.
 */
data class DataStatusSnapshot(
    val entries: List<DataSourceEntry>,
    val nowMillis: Long,
) {
    fun entry(id: String): DataSourceEntry? = entries.firstOrNull { it.id == id }

    val hasLiveIndicator: Boolean
        get() = entries.any { entry ->
            entry.id in LIVE_SOURCE_IDS &&
                (entry.state == DataSourceState.LIVE || entry.state == DataSourceState.CLEAR) &&
                entry.lastUpdateMillis != null &&
                nowMillis - entry.lastUpdateMillis in 0..LIVE_FRESH_MS
        }

    companion object {
        const val LIVE_FRESH_MS = 5 * 60_000L
        val LIVE_SOURCE_IDS: Set<String> = setOf("traffic", "incidents")

        const val ROUTING = "routing"
        const val TRAFFIC = "traffic"
        const val SIGNALS = "signals"
        const val INCIDENTS = "incidents"
    }
}

object DataStatus {
    fun build(
        traffic: RouteTrafficCoverage,
        signalsStatus: RouteSignalPrefetch.Status,
        signalsUpdatedAtMs: Long?,
        incidentsState: DataSourceState,
        incidentsUpdatedAtMs: Long?,
        incidentsReason: String?,
        routingAvailable: Boolean,
        routingAttribution: String?,
        nowMillis: Long,
    ): DataStatusSnapshot {
        val trafficEntry = DataSourceEntry(
            id = DataStatusSnapshot.TRAFFIC,
            state = when (traffic.status) {
                TrafficCoverageStatus.LIVE_CONGESTED -> DataSourceState.LIVE
                TrafficCoverageStatus.LIVE_CLEAR -> DataSourceState.CLEAR
                TrafficCoverageStatus.PARTIAL -> DataSourceState.PARTIAL
                TrafficCoverageStatus.STALE -> DataSourceState.STALE
                TrafficCoverageStatus.UNAVAILABLE -> DataSourceState.UNAVAILABLE
                TrafficCoverageStatus.DISABLED -> DataSourceState.OFF
            },
            lastUpdateMillis = traffic.newestObservedAtMs,
            reason = when (traffic.status) {
                TrafficCoverageStatus.STALE -> "Outdated"
                TrafficCoverageStatus.UNAVAILABLE -> "Unavailable"
                TrafficCoverageStatus.DISABLED -> "Off"
                else -> null
            },
            attribution = traffic.attribution,
        )
        val signalsEntry = DataSourceEntry(
            id = DataStatusSnapshot.SIGNALS,
            state = when (signalsStatus) {
                RouteSignalPrefetch.Status.READY -> DataSourceState.CLEAR
                RouteSignalPrefetch.Status.PARTIAL -> DataSourceState.PARTIAL
                RouteSignalPrefetch.Status.READY_FROM_CACHE -> DataSourceState.CACHED
                RouteSignalPrefetch.Status.NO_EVIDENCE -> DataSourceState.CLEAR
                RouteSignalPrefetch.Status.LOADING -> DataSourceState.LOADING
                RouteSignalPrefetch.Status.FAILED -> DataSourceState.UNAVAILABLE
                RouteSignalPrefetch.Status.IDLE -> DataSourceState.UNAVAILABLE
            },
            lastUpdateMillis = signalsUpdatedAtMs,
            reason = when (signalsStatus) {
                RouteSignalPrefetch.Status.FAILED -> "Unavailable"
                RouteSignalPrefetch.Status.PARTIAL -> "Incomplete"
                else -> null
            },
            attribution = "OpenStreetMap",
        )
        return DataStatusSnapshot(
            entries = listOf(
                DataSourceEntry(
                    id = DataStatusSnapshot.ROUTING,
                    state = if (routingAvailable) DataSourceState.CLEAR else DataSourceState.UNAVAILABLE,
                    lastUpdateMillis = if (routingAvailable) nowMillis else null,
                    reason = if (routingAvailable) null else "No route",
                    attribution = routingAttribution,
                ),
                trafficEntry,
                signalsEntry,
                DataSourceEntry(
                    id = DataStatusSnapshot.INCIDENTS,
                    state = incidentsState,
                    lastUpdateMillis = incidentsUpdatedAtMs,
                    reason = incidentsReason,
                    attribution = "Waze",
                ),
            ),
            nowMillis = nowMillis,
        )
    }
}