package app.kite.core

/** One observed vehicle fix. [atMillis] is the provider observation time, never a fetch guess. */
data class VehicleSample(
    val location: LatLng,
    val atMillis: Long,
    val bearing: Double? = null,
)

/** A bounded interpolation result: always between (or at) observed samples, never past the newest. */
data class VehicleInterpolation(
    val location: LatLng,
    val atMillis: Long,
    val stale: Boolean,
    val bearing: Double? = null,
)

/**
 * F3 smooth bounded interpolation. Between two samples the vehicle is linearly interpolated;
 * at/after the newest sample it freezes there. The instant the newest observation is older
 * than [STALE_THRESHOLD_MS] the result is flagged stale — extrapolation never invents a
 * position past the last real fix.
 */
object VehicleInterpolator {
    /** Matches the Oběhy live freshness band (see ObehyVehicleStore.freshMs). */
    const val STALE_THRESHOLD_MS = 90_000L

    fun sample(vehicle: TransitVehicle): VehicleSample? {
        val at = vehicle.positionAt ?: vehicle.lastSeen ?: return null
        if (at <= 0L) return null
        return VehicleSample(vehicle.location, at, vehicle.bearing)
    }

    fun interpolate(previous: VehicleSample?, current: VehicleSample?, nowMillis: Long): VehicleInterpolation? {
        val newest = listOfNotNull(previous, current).maxByOrNull { it.atMillis } ?: return null
        val stale = nowMillis - newest.atMillis > STALE_THRESHOLD_MS
        if (previous == null || current == null || previous.atMillis == current.atMillis) {
            return VehicleInterpolation(newest.location, newest.atMillis, stale, newest.bearing)
        }
        // Normalise order so reversed arguments still bound correctly.
        val (older, newer) = if (previous.atMillis <= current.atMillis) previous to current else current to previous
        if (nowMillis <= older.atMillis) {
            return VehicleInterpolation(older.location, older.atMillis, stale, older.bearing)
        }
        if (nowMillis >= newer.atMillis) {
            // Freeze at the newest observation. Never extrapolate beyond it.
            return VehicleInterpolation(newer.location, newer.atMillis, stale, newer.bearing)
        }
        val t = ((nowMillis - older.atMillis).toDouble() / (newer.atMillis - older.atMillis).toDouble())
            .coerceIn(0.0, 1.0)
        val location = LatLng(
            older.location.lat + (newer.location.lat - older.location.lat) * t,
            older.location.lng + (newer.location.lng - older.location.lng) * t,
        )
        return VehicleInterpolation(location, nowMillis, stale, newer.bearing ?: older.bearing)
    }

    /** Interpolate across an ordered sample list, bounded by the newest sample in it. */
    fun at(samples: List<VehicleSample>, nowMillis: Long): VehicleInterpolation? {
        if (samples.isEmpty()) return null
        val ordered = samples.sortedBy { it.atMillis }
        val before = ordered.lastOrNull { it.atMillis <= nowMillis }
        val after = ordered.firstOrNull { it.atMillis > nowMillis }
        return interpolate(before, after ?: before, nowMillis)
    }
}

/** F3 follow-vehicle state machine: selection is explicit, following exits on manual pan. */
data class VehicleFollowState(
    val selectedVehicleId: String? = null,
    val following: Boolean = false,
)

object VehicleFollowPolicy {
    fun select(vehicleId: String): VehicleFollowState = VehicleFollowState(vehicleId, following = false)

    fun toggleFollow(state: VehicleFollowState): VehicleFollowState =
        if (state.selectedVehicleId == null) state else state.copy(following = !state.following)

    /** Any manual pan/pinch leaves vehicle-follow immediately; selection itself is kept. */
    fun onManualPan(state: VehicleFollowState): VehicleFollowState = state.copy(following = false)

    /** A fresh row for the selected vehicle keeps following; another vehicle never steals it. */
    fun onVehicleUpdated(state: VehicleFollowState, vehicle: TransitVehicle?): VehicleFollowState {
        if (vehicle == null) return state.copy(following = false)
        return if (vehicle.id == state.selectedVehicleId) state else state.copy(following = false)
    }

    fun clear(): VehicleFollowState = VehicleFollowState()
}
