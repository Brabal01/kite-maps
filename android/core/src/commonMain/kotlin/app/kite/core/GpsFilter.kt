package app.kite.core

import kotlin.math.max

/** A position sample for the single GPS acceptance rule; platform layers only fill it. */
data class GpsSample(
    val lat: Double,
    val lng: Double,
    val accuracy: Double,
    val elapsedMs: Long,
)

/** Why a sample did not become the accepted session fix. No coordinates belong here. */
enum class GpsRejectReason {
    NON_FINITE,
    OLDER_THAN_ACCEPTED,
    WORSE_CACHED,
    IMPLAUSIBLE_JUMP,
    TOO_OLD,
}

/**
 * One place decides whether a new fix may replace the last accepted one. It never snaps a walker to
 * the opposite pavement: only physically impossible jumps and clearly degraded one-off drifts are
 * dropped. A rejected fix leaves the previous state untouched, so the next good fix is accepted.
 */
object GpsFilter {
    /** Above this horizontal speed a fix is a teleport, not a walk, ride or drive. */
    const val MAX_PLAUSIBLE_MPS = 90.0

    fun accept(prev: GpsSample?, next: GpsSample, fromGps: Boolean): Boolean =
        rejection(prev, next, fromGps) == null

    /** The same rule as [accept], with a concrete reason for the diagnostic state. */
    fun rejection(prev: GpsSample?, next: GpsSample, fromGps: Boolean): GpsRejectReason? {
        if (!next.lat.isFinite() || !next.lng.isFinite() || !next.accuracy.isFinite()) {
            return GpsRejectReason.NON_FINITE
        }
        if (prev == null || !prev.lat.isFinite() || !prev.lng.isFinite()) return null
        val dtMs = next.elapsedMs - prev.elapsedMs
        // A measurement older than the accepted one is not new state. Small negative gaps are clock
        // jitter; a clearly older batch (cold-start cache) must never move the puck backwards.
        if (dtMs < -5_000L) return GpsRejectReason.OLDER_THAN_ACCEPTED
        if (dtMs < 0L) return null
        val dt = dtMs / 1000.0
        val meters = LatLng(prev.lat, prev.lng).distanceTo(LatLng(next.lat, next.lng))

        // A cached/network fix that is worse than a fresh precise one adds no information.
        if (!fromGps && dt < 10.0 && next.accuracy >= prev.accuracy && meters < 50.0) {
            return GpsRejectReason.WORSE_CACHED
        }

        // A single wild fix at low accuracy, right after a precise one, is a drift not a movement.
        if (dt < 5.0 && meters > 35.0 && next.accuracy > 60.0 && prev.accuracy < 25.0 &&
            next.accuracy > prev.accuracy * 2.0
        ) {
            return GpsRejectReason.IMPLAUSIBLE_JUMP
        }

        // Longer silence (tunnel, background, a dead GPS) legitimately means a bigger jump.
        if (dt <= 10.0 && prev.accuracy < 200.0 && next.accuracy < 200.0) {
            val allowed = max(150.0, MAX_PLAUSIBLE_MPS * dt)
            if (meters > allowed) return GpsRejectReason.IMPLAUSIBLE_JUMP
        }
        return null
    }
}
