package app.kite.core

import kotlin.math.abs

/** The part of a fix that "centre on me" needs: no speed, course or route state. */
data class RecenterFix(
    val lat: Double,
    val lng: Double,
    val ageMs: Long,
    val accuracyMeters: Double,
) {
    val hasPosition: Boolean
        get() = lat.isFinite() && lng.isFinite() &&
            !(abs(lat) < 1e-7 && abs(lng) < 1e-7)

    /**
     * A fix the map may centre on as "here now": not a route origin, not a two-minute-old cache.
     * Matches routing's 200 m accuracy ceiling so sustained 101-200 m fixes never freeze the
     * return-flight/recenter camera.
     */
    val fresh: Boolean
        get() = hasPosition && ageMs in 0..30_000L &&
            accuracyMeters.isFinite() && accuracyMeters in 0.0..MAX_FRESH_ACCURACY_METERS

    /** A fresh but coarse fix from approximate location permission. Real, just not precise. */
    val approximate: Boolean
        get() = hasPosition && ageMs in 0..30_000L &&
            accuracyMeters.isFinite() && accuracyMeters > MAX_FRESH_ACCURACY_METERS &&
            accuracyMeters <= MAX_APPROXIMATE_ACCURACY_METERS

    companion object {
        const val MAX_FRESH_ACCURACY_METERS = 200.0
        const val MAX_APPROXIMATE_ACCURACY_METERS = 5_000.0
    }

    /** A fix that may move the camera now: precise by default, coarse only when that is all we have. */
    fun usable(allowApproximate: Boolean): Boolean = fresh || (allowApproximate && approximate)
}

/**
 * One user request to centre the map.
 *
 * The request is a separate intent from GPS updates and from camera automation:
 * - a stale fix is never presented as "here now"; the request waits for a fresh one;
 * - it is applied at most once;
 * - a later manual map gesture cancels the waiting request instead of being overridden;
 * - a 20 s status timeout may explain the delay but must not throw the user's request away;
 * - a renderer/layout change keeps the request until a map can really apply it.
 */
class RecenterIntent {
    var waiting: Boolean = false
        private set
    var generation: Long = 0L
        private set

    /** True when the request can be applied now; false means it is waiting for a fresh fix/map. */
    fun request(fix: RecenterFix?, mapReady: Boolean, allowApproximate: Boolean = false): Boolean {
        generation++
        val canApply = fix != null && fix.usable(allowApproximate) && mapReady
        waiting = !canApply
        if (canApply) generation++
        return canApply
    }

    /** A valid fix arrived. Consumes the pending request exactly once. */
    fun onFix(fix: RecenterFix, allowApproximate: Boolean = false): Boolean {
        if (!waiting) return false
        if (!fix.usable(allowApproximate)) return false
        waiting = false
        generation++
        return true
    }

    /** A map became ready after the request: apply the current fresh fix if there is one. */
    fun onMapReady(fix: RecenterFix?, allowApproximate: Boolean = false): Boolean {
        if (!waiting) return false
        if (fix == null || !fix.usable(allowApproximate)) return false
        waiting = false
        generation++
        return true
    }

    /** The user moved the map by hand: their new view owns the camera. */
    fun onManualGesture() {
        generation++
        waiting = false
    }

    /** The 20 s status line may change, but the request keeps waiting. */
    fun onTimeout() {
        generation++
    }

    fun cancel() {
        generation++
        waiting = false
    }
}
