package app.kite.core

/**
 * F4 directional line identity. A displayed line number alone is never an identity:
 * provider + routeId (or line) + direction/headsign define one directional line, so
 * opposite directions and different providers sharing a number never merge.
 */
data class TransitLineIdentity(
    val provider: TransitProvider,
    val line: String,
    val routeId: String? = null,
    val directionId: String? = null,
    val headsign: String? = null,
    val tripId: String? = null,
) {
    val key: String get() {
        val normalizedLine = Place.fold(line.trim())
        val routePart = routeId?.trim()?.takeIf { it.isNotEmpty() } ?: "line:$normalizedLine"
        val directionPart = directionId?.trim()?.takeIf { it.isNotEmpty() }
            ?: "headsign:${Place.fold(headsign?.trim().orEmpty())}"
        return "${provider.key}|$routePart|$directionPart"
    }

    /** True only when [vehicle] belongs to this exact directional line (or its exact trip). */
    fun matchesVehicle(vehicle: TransitVehicle): Boolean {
        if (provider != TransitProvider.AUTO && vehicle.provider != provider) return false
        if (Place.fold(vehicle.line.trim()) != Place.fold(line.trim())) return false
        if (!tripId.isNullOrBlank() && vehicle.tripId == tripId) return true
        val wantedDirection = directionId?.trim().orEmpty()
        val wantedHeadsign = Place.fold(headsign?.trim().orEmpty())
        if (wantedHeadsign.isEmpty() && wantedDirection.isEmpty()) return false
        val vehicleHeadsign = Place.fold(vehicle.headsign?.trim().orEmpty())
        return wantedHeadsign.isNotEmpty() && vehicleHeadsign == wantedHeadsign
    }

    companion object {
        fun of(departure: Transitous.Departure): TransitLineIdentity = TransitLineIdentity(
            provider = departure.provider,
            line = departure.line,
            routeId = departure.routeId,
            directionId = departure.directionId,
            headsign = departure.headsign,
            tripId = departure.tripId,
        )

        fun of(leg: TransitLeg): TransitLineIdentity = TransitLineIdentity(
            provider = leg.provider,
            line = leg.line,
            routeId = leg.routeId,
            directionId = leg.directionId,
            headsign = leg.headsign,
            tripId = leg.tripId,
        )
    }
}

/** F4: what other lines/modes serve one ordered stop, for transfer badges in the line sheet. */
data class StopTransferTag(
    val modes: Set<TransitFilterMode>,
    val providers: Set<TransitProvider>,
) {
    val isTransfer: Boolean get() = modes.size >= 2 || providers.size >= 2
}

object TransitLinePolicy {
    fun sameLine(a: TransitLineIdentity, b: TransitLineIdentity): Boolean = a.key == b.key

    fun vehiclesOnLine(
        vehicles: List<TransitVehicle>,
        identity: TransitLineIdentity,
    ): List<TransitVehicle> = vehicles.filter { identity.matchesVehicle(it) && it.isLive }

    /**
     * Tag each ordered stop by index. A candidate matches by exact provider stop id/parent
     * or by a tight location + normalised-name agreement; ambiguous or absent candidate
     * data simply yields no transfer tag rather than a guessed one.
     */
    fun transferTags(
        stops: List<TransitStop>,
        candidates: List<TransitStopPlace>,
    ): Map<Int, StopTransferTag> {
        if (stops.isEmpty() || candidates.isEmpty()) return emptyMap()
        val out = mutableMapOf<Int, StopTransferTag>()
        stops.forEachIndexed { index, stop ->
            val matches = candidates.filter { candidate ->
                val sameId = stop.id != null && (candidate.id == stop.id || candidate.parentId == stop.id)
                val samePlace = stop.lat != null && stop.lng != null &&
                    LatLng(stop.lat, stop.lng).distanceTo(candidate.location) <= 75.0 &&
                    Place.fold(stop.name.trim()) == Place.fold(candidate.name.trim())
                sameId || samePlace
            }
            if (matches.isEmpty()) return@forEachIndexed
            val modes = matches.flatMap { it.modes }.mapNotNull { TransitFilterMode.fromRaw(it) }.toSet()
            val providers = matches.map { it.provider }.toSet()
            val tag = StopTransferTag(modes, providers)
            if (tag.isTransfer) out[index] = tag
        }
        return out
    }

    /** Favourite-line storage: identity keys only, so direction/provider survive a restart. */
    fun serializeFavorites(identities: Set<TransitLineIdentity>): Set<String> =
        identities.map { it.key }.toSet()

    fun parseFavoriteKeys(keys: Set<String>): Set<String> = keys.map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    fun toggleFavorite(keys: Set<String>, identity: TransitLineIdentity): Set<String> =
        if (identity.key in keys) keys - identity.key else keys + identity.key
}
