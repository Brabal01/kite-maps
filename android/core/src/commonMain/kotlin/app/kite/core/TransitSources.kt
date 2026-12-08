package app.kite.core

/** What a transit source is being asked for; Automatic combines them by capability. */
enum class TransitCapability { PLANNING, STOPS, BOARDS, LIVE_VEHICLES, ENRICHMENT }

/**
 * Stage G: capability-based selection for the English/Czech source row.
 *
 * Automatic inside Czechia uses Oběhy for stops, departure boards, live positions and exact-trip
 * enrichment, while A→B planning always stays with Transitous. Outside Czechia it uses Transitous.
 * Manual choices keep their existing semantics and are never silently migrated.
 */
object TransitSourcePolicy {
    fun providerAt(setting: TransitProvider, point: LatLng?, capability: TransitCapability): TransitProvider =
        when (setting) {
            TransitProvider.TRANSITOUS -> TransitProvider.TRANSITOUS
            TransitProvider.OBEHY ->
                if (capability != TransitCapability.PLANNING && point != null && Geo.inCzechia(point))
                    TransitProvider.OBEHY
                else TransitProvider.TRANSITOUS
            TransitProvider.AUTO ->
                if (capability != TransitCapability.PLANNING && point != null && Geo.inCzechia(point))
                    TransitProvider.OBEHY
                else TransitProvider.TRANSITOUS
        }

    /**
     * Automatic may supplement Oběhy with Transitous for boards/stops when Oběhy has no data.
     * Live vehicles have no Transitous counterpart, so a failed live request must keep the cache
     * and never be replaced by a timetable guess.
     */
    fun fallbackFor(
        setting: TransitProvider,
        point: LatLng?,
        capability: TransitCapability,
        primary: TransitProvider,
    ): TransitProvider? {
        if (setting != TransitProvider.AUTO) return null
        if (primary != TransitProvider.OBEHY) return null
        if (capability != TransitCapability.BOARDS && capability != TransitCapability.STOPS) return null
        return if (point != null && Geo.inCzechia(point)) TransitProvider.TRANSITOUS else null
    }

    /** The provider named by a concrete stop pin wins over the generic setting. */
    fun boardPrimary(setting: TransitProvider, point: LatLng?, placeSource: String?): TransitProvider =
        when (placeSource) {
            TransitProvider.OBEHY.key -> TransitProvider.OBEHY
            TransitProvider.TRANSITOUS.key -> TransitProvider.TRANSITOUS
            else -> providerAt(setting, point, TransitCapability.BOARDS)
        }

    fun boardFallback(
        setting: TransitProvider,
        point: LatLng?,
        placeSource: String?,
        primary: TransitProvider,
    ): TransitProvider? {
        if (placeSource == TransitProvider.OBEHY.key || placeSource == TransitProvider.TRANSITOUS.key) return null
        return fallbackFor(setting, point, TransitCapability.BOARDS, primary)
    }

    /**
     * A valid non-empty primary wins when only one source was fetched. When both sources answer,
     * merge exact provider/service/trip rows, keep unpaired services (FlixBus), and sort by time.
     * A line number alone is never an identity.
     */
    fun chooseBoard(
        primary: Transitous.Board?,
        fallback: Transitous.Board?,
    ): Transitous.Board? = when {
        primary != null && primary.departures.isNotEmpty() -> primary
        fallback != null -> fallback
        else -> primary
    }

    fun mergeBoards(primary: Transitous.Board?, fallback: Transitous.Board?): Transitous.Board? {
        if (primary == null) return fallback
        if (fallback == null) return primary
        val seen = HashSet<String>()
        val rows = (primary.departures + fallback.departures)
            .filter { seen.add(departureKey(it)) }
            .sortedBy { it.time }
        if (rows.isEmpty()) return primary
        val providers = rows.map { it.provider }.distinct()
        return primary.copy(
            departures = rows,
            provider = if (providers.size == 1) providers.single() else TransitProvider.AUTO,
        )
    }

    private fun departureKey(d: Transitous.Departure): String =
        if (!d.tripId.isNullOrBlank()) {
            "${d.provider.key}:${d.serviceDate ?: ""}:${d.tripId}"
        } else {
            // No provider trip id: do not collapse different directions/branches that happen to
            // share a line number. Time, headsign and stop remain part of the identity.
            "${d.provider.key}:${d.serviceDate ?: ""}:${d.line}:${d.headsign}:${d.time}:${d.stopId ?: ""}"
        }
}

/** Freshness/type/viewport gate shared by MapLibre and Apple snapshots. */
object TransitVehicleSelection {
    fun mode(v: TransitVehicle): TransitFilterMode? = TransitFilterMode.fromRaw(v.mode)

    fun visible(
        vehicles: List<TransitVehicle>,
        bounds: SignalBounds? = null,
        selectedModes: Set<TransitFilterMode> = emptySet(),
        freshOnly: Boolean = true,
    ): List<TransitVehicle> = vehicles.filter { v ->
        ((if (freshOnly) v.isLive else (v.fresh || v.stale))) &&
            (bounds == null || bounds.contains(v.location)) &&
            (selectedModes.isEmpty() || mode(v) in selectedModes)
    }

    /** Exact trip/service matching for an active ride; stale rows remain available for status. */
    fun matching(vehicles: List<TransitVehicle>, tripId: String?, serviceDate: String?): TransitVehicle? {
        if (tripId.isNullOrEmpty() || serviceDate.isNullOrEmpty()) return null
        fun matches(v: TransitVehicle) = v.tripId == tripId && v.serviceDate == serviceDate
        return vehicles.firstOrNull { matches(it) && it.isLive } ?: vehicles.firstOrNull(::matches)
    }
}
