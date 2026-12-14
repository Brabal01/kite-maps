package app.kite.core

/** E6 per-source honesty states. CLEAR = checked, nothing wrong. LIVE = real-time fresh. */
enum class DataSourceState { LIVE, CLEAR, PARTIAL, CACHED, STALE, LOADING, UNAVAILABLE, OFF }

/** Typed unavailable/stale reasons, localized in the UI (never raw English in the model). */
enum class DataSourceReason { OUTDATED, UNAVAILABLE, OFF, INCOMPLETE, NO_ROUTE }

/** One source's honest status: state, last real update, why (when not fine), attribution. */
data class DataSourceEntry(
    val id: String,
    val state: DataSourceState,
    val lastUpdateMillis: Long?,
    val reason: DataSourceReason?,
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
        incidentsReason: DataSourceReason?,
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
                TrafficCoverageStatus.STALE -> DataSourceReason.OUTDATED
                TrafficCoverageStatus.UNAVAILABLE -> DataSourceReason.UNAVAILABLE
                TrafficCoverageStatus.DISABLED -> DataSourceReason.OFF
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
                RouteSignalPrefetch.Status.FAILED -> DataSourceReason.UNAVAILABLE
                RouteSignalPrefetch.Status.PARTIAL -> DataSourceReason.INCOMPLETE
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
                    reason = if (routingAvailable) null else DataSourceReason.NO_ROUTE,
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