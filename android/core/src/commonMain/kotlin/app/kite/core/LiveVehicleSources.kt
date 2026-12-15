package app.kite.core

/**
 * C3/C1/C4 (KITE_NEON_MUSE_V2): the reusable live-vehicle source policy, vehicle-run
 * resolution, trustworthy-progress split, and single-line vehicle filter.
 *
 * Provider truth (verified live by Neon, MOTIS v2.11.4): Oběhy publishes observed GPS fixes
 * keylessly in Czechia (position_at, last_seen, trip_id, service_date, line.route_id, and an
 * upstream `source` such as `pid`). Transitous `/api/v6/map/trips` carries only scheduled/
 * delay-adjusted trip shapes — no observed fix coordinates and no observation timestamp —
 * so it can never feed Live vehicles markers. PID's own API needs a personal key and is not
 * used; its vehicles already arrive keyless inside Oběhy with `source = "pid"`.
 */

/** The persisted vehicle-only source preference — independent of routing/boards `transitSource`. */
enum class LiveVehicleSourcePref(val key: String) {
    AUTO("auto"), OBEHY("obehy"), TRANSITOUS("transitous");

    companion object {
        fun of(value: String?): LiveVehicleSourcePref? =
            entries.firstOrNull {
                it.key.equals(value?.trim(), ignoreCase = true) ||
                    it.name.equals(value?.trim(), ignoreCase = true)
            }
    }
}

/**
 * What a [LiveVehicleSourcePref] may actually show right now.
 * [sources] are the providers whose *observed* fixes may be drawn; when empty, [noteKey]
 * says honestly why (timetable-only source, or outside observed coverage).
 */
data class LiveVehicleResolution(
    val sources: Set<TransitProvider>,
    val timetableOnly: Boolean = false,
    val outsideCoverage: Boolean = false,
) {
    val hasLiveSource: Boolean get() = sources.isNotEmpty()
}

object LiveVehicleSourcePolicy {

    fun resolve(pref: LiveVehicleSourcePref, obehyCovers: Boolean): LiveVehicleResolution = when (pref) {
        LiveVehicleSourcePref.TRANSITOUS -> LiveVehicleResolution(
            sources = emptySet(),
            timetableOnly = true,
        )
        LiveVehicleSourcePref.OBEHY -> if (obehyCovers) {
            LiveVehicleResolution(setOf(TransitProvider.OBEHY))
        } else {
            LiveVehicleResolution(emptySet(), outsideCoverage = true)
        }
        LiveVehicleSourcePref.AUTO -> if (obehyCovers) {
            // Auto merges only trustworthy observed-GPS sources. Transitous contributes none
            // today, so Auto never invents markers from timetable shapes.
            LiveVehicleResolution(setOf(TransitProvider.OBEHY))
        } else {
            LiveVehicleResolution(emptySet(), outsideCoverage = true)
        }
    }

    /**
     * A marker may be drawn as a live vehicle only from a genuine observed fix: real
     * coordinates plus an observation timestamp. A scheduled/timetable row (no fix time)
     * is rejected here even if some caller fabricated a location for it.
     */
    fun isVerifiedLiveFix(v: TransitVehicle): Boolean =
        v.location.lat.isFinite() && v.location.lng.isFinite() &&
            v.location.lat in -90.0..90.0 && v.location.lng in -180.0..180.0 &&
            (v.positionAt ?: v.lastSeen ?: 0L) > 0L

    /**
     * Cross-feed identity: upstream sub-source (or provider when absent) + vehicle id +
     * trip + service date. Two agencies sharing a public line number have different trips
     * and vehicles, so they never collapse; the same physical vehicle arriving via two
     * feeds merges to its newest fix.
     */
    fun identityKey(v: TransitVehicle): String =
        listOfNotNull(v.upstreamSource?.takeIf { it.isNotBlank() } ?: v.provider.key, v.id, v.tripId, v.serviceDate)
            .joinToString(":")

    /** Merge feeds by [identityKey], keeping the newest observation per physical vehicle. */
    fun merge(vehicles: List<TransitVehicle>): List<TransitVehicle> {
        val out = LinkedHashMap<String, TransitVehicle>()
        for (v in vehicles) {
            if (!isVerifiedLiveFix(v)) continue
            val key = identityKey(v)
            val old = out[key]
            if (old == null || (v.positionAt ?: v.lastSeen ?: 0L) >= (old.positionAt ?: old.lastSeen ?: 0L)) {
                out[key] = v
            }
        }
        return out.values.toList()
    }
}

// --------------------------------------------------------------------------- C1: vehicle run

/** The vehicle context carried into the exact-trip sheet when opened from a live vehicle. */
data class VehicleRunContext(
    val vehicleId: String,
    val provider: TransitProvider,
    val upstreamSource: String?,
    val routeId: String?,
    val line: String,
    val headsign: String?,
    val tripId: String?,
    val serviceDate: String?,
    val positionAt: Long?,
    val lastSeen: Long?,
    val delayMinutes: Int?,
    val lat: Double = 0.0,
    val lng: Double = 0.0,
) {
    companion object {
        fun of(vehicle: TransitVehicle): VehicleRunContext = VehicleRunContext(
            vehicleId = vehicle.id,
            provider = vehicle.provider,
            upstreamSource = vehicle.upstreamSource,
            routeId = vehicle.routeId,
            line = vehicle.line,
            headsign = vehicle.headsign,
            tripId = vehicle.tripId,
            serviceDate = vehicle.serviceDate,
            positionAt = vehicle.positionAt,
            lastSeen = vehicle.lastSeen,
            delayMinutes = vehicle.delayMinutes,
            lat = vehicle.location.lat,
            lng = vehicle.location.lng,
        )
    }

    /** Synthetic row for policy checks (location is the captured fix, never fabricated later). */
    fun asVehicle(): TransitVehicle = TransitVehicle(
        provider = provider, id = vehicleId, line = line, mode = "", color = null, textColor = null,
        headsign = headsign, location = LatLng(lat, lng), bearing = null,
        tripId = tripId, serviceDate = serviceDate, positionAt = positionAt, lastSeen = lastSeen,
        state = "", punctuality = null, delayMinutes = delayMinutes,
        routeId = routeId, upstreamSource = upstreamSource,
    )

    val observedAt: Long? get() = positionAt ?: lastSeen
}

sealed interface VehicleRunResolution {
    /** The vehicle's exact run (trip id + verified provider/route/service/headsign). */
    data class Exact(val ride: TransitLeg) : VehicleRunResolution

    /** Only a verified line variant (no usable trip id) — must be labeled as such in UI. */
    data class LineVariant(val ride: TransitLeg) : VehicleRunResolution

    /** No honest geometry: explain why instead of substituting another run. */
    data class Unavailable(val reason: String) : VehicleRunResolution
}

object VehicleRunPolicy {

    private fun compatible(vehicle: TransitVehicle, ride: TransitLeg): Boolean {
        if (ride.provider != TransitProvider.AUTO && vehicle.provider != TransitProvider.AUTO &&
            ride.provider != vehicle.provider
        ) return false
        val rideDate = ride.serviceDate
        if (!rideDate.isNullOrEmpty() && !vehicle.serviceDate.isNullOrEmpty() && rideDate != vehicle.serviceDate) {
            return false
        }
        if (!ride.routeId.isNullOrEmpty() && !vehicle.routeId.isNullOrEmpty() && ride.routeId != vehicle.routeId) {
            return false
        }
        if (!TransitExactTripPolicy.destinationCompatible(vehicle.headsign, ride.headsign)) return false
        return true
    }

    /**
     * Resolves a live vehicle's actual run inside a provider trip. A line number alone never
     * matches: exact-trip identity wins first, then a unique verified route variant.
     */
    fun resolveVehicleRun(vehicle: TransitVehicle, trip: TransitTrip?): VehicleRunResolution {
        if (trip == null) return VehicleRunResolution.Unavailable("no-trip")
        val rides = trip.rides
        if (rides.isEmpty()) return VehicleRunResolution.Unavailable("no-rides")
        val tripId = vehicle.tripId?.trim().orEmpty()
        if (tripId.isNotEmpty()) {
            val byId = rides.filter { it.tripId == tripId }
            val verified = byId.filter { compatible(vehicle, it) }
            if (verified.size == 1) return VehicleRunResolution.Exact(verified.single())
            if (verified.isEmpty() && byId.isNotEmpty()) {
                return VehicleRunResolution.Unavailable("trip-id-mismatch")
            }
            if (verified.size > 1) return VehicleRunResolution.Unavailable("ambiguous-trip-id")
        }
        if (!vehicle.routeId.isNullOrBlank()) {
            val variants = rides.filter { it.routeId == vehicle.routeId && compatible(vehicle, it) }
            if (variants.size == 1) return VehicleRunResolution.LineVariant(variants.single())
            return VehicleRunResolution.Unavailable(
                if (variants.isEmpty()) "no-verified-route" else "ambiguous-route",
            )
        }
        return VehicleRunResolution.Unavailable("no-trip-id-or-route")
    }
}

/** Where the vehicle sits along the run's geometry, and whether that may be trusted. */
data class VehicleRunProgress(
    val trustworthy: Boolean,
    val alongMeters: Double,
    val offsetMeters: Double,
    val fraction: Float,
    val observedAt: Long?,
)

object VehicleRunProgressPolicy {

    /** Projection tolerance: beyond this the fix is not credibly on this run's path. */
    const val MAX_OFFSET_METERS = 150.0

    fun progress(
        path: List<LatLng>,
        vehicle: TransitVehicle,
        nowMillis: Long,
        maxAgeMs: Long = ObehyVehicleStore.freshMs,
    ): VehicleRunProgress? {
        if (path.size < 2) return null
        val cum = Geo.cumulative(path)
        val total = cum.lastOrNull() ?: 0.0
        val projected = Geo.project(vehicle.location, path, cum)
        val observed = vehicle.positionAt ?: vehicle.lastSeen
        val age = observed?.let { nowMillis - it }
        val trustworthy = observed != null && observed > 0L &&
            age != null && age in 0..maxAgeMs && projected.offset <= MAX_OFFSET_METERS
        return VehicleRunProgress(
            trustworthy = trustworthy,
            alongMeters = projected.along,
            offsetMeters = projected.offset,
            fraction = if (total > 0.0) (projected.along / total).toFloat().coerceIn(0f, 1f) else 0f,
            observedAt = observed,
        )
    }
}

// --------------------------------------------------------------------------- C4: line filter

/**
 * A scoped "vehicles on this line" filter. Identity is verified: provider namespace plus
 * GTFS route_id when known; the public line name is only a fallback within the same provider.
 */
data class VehicleLineFilter(
    val provider: TransitProvider,
    val routeId: String?,
    val line: String,
    val directionId: String? = null,
    val headsign: String? = null,
)

data class VehicleLineCamera(val lat: Double, val lng: Double, val zoom: Double)

/** Everything Clear/Back must restore after a scoped line filter. */
data class VehicleLineFilterSnapshot(
    val filter: VehicleLineFilter,
    val enabledLayers: Set<TransitMapLayer>,
    val editTarget: TransitMapLayer,
    val panelOpen: Boolean,
    val linesModes: Set<TransitFilterMode>,
    val vehicleModes: Set<TransitFilterMode>,
    val stopModes: Set<TransitFilterMode>,
    val camera: VehicleLineCamera?,
)

enum class VehicleLineFilterStatus { SHOWING, NONE_IN_VISIBLE_AREA, NONE_REPORTED }

object VehicleLineFilterPolicy {

    private fun directionOk(vehicle: TransitVehicle, filter: VehicleLineFilter): Boolean {
        if (!filter.headsign.isNullOrBlank() && !vehicle.headsign.isNullOrBlank() &&
            !TransitExactTripPolicy.destinationCompatible(vehicle.headsign, filter.headsign)
        ) return false
        return true
    }

    /**
     * Strict verified matching: provider namespace must agree; a known route_id must match
     * exactly (never another agency's same-number line); without a route_id the folded line
     * name matches only inside that same provider.
     */
    fun matches(vehicle: TransitVehicle, filter: VehicleLineFilter): Boolean {
        if (filter.provider != TransitProvider.AUTO && vehicle.provider != filter.provider) return false
        if (!filter.routeId.isNullOrBlank()) {
            if (vehicle.routeId != filter.routeId) return false
        } else if (Place.fold(vehicle.line) != Place.fold(filter.line)) {
            return false
        }
        return directionOk(vehicle, filter)
    }

    fun filter(vehicles: List<TransitVehicle>, filter: VehicleLineFilter): List<TransitVehicle> =
        vehicles.filter { matches(it, filter) }

    /** Honest chip status: visible matches vs reported-elsewhere vs none reported at all. */
    fun status(visibleMatches: Int, reportedMatches: Int): VehicleLineFilterStatus = when {
        visibleMatches > 0 -> VehicleLineFilterStatus.SHOWING
        reportedMatches > 0 -> VehicleLineFilterStatus.NONE_IN_VISIBLE_AREA
        else -> VehicleLineFilterStatus.NONE_REPORTED
    }
}
