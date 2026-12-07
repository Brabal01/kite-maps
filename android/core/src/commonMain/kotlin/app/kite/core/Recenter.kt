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

    /** A fix the map may centre on as "here now": not a route origin, not a two-minute-old cache. */
    val fresh: Boolean
        get() = hasPosition && ageMs in 0..30_000L &&
            accuracyMeters.isFinite() && accuracyMeters in 0.0..100.0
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
    fun request(fix: RecenterFix?, mapReady: Boolean): Boolean {
        generation++
        val canApply = fix != null && fix.fresh && mapReady
        waiting = !canApply
        if (canApply) generation++
        return canApply
    }

    /** A valid fix arrived. Consumes the pending request exactly once. */
    fun onFix(fix: RecenterFix): Boolean {
        if (!waiting) return false
        if (!fix.fresh) return false
        waiting = false
        generation++
        return true
    }

    /** A map became ready after the request: apply the current fresh fix if there is one. */
    fun onMapReady(fix: RecenterFix?): Boolean {
        if (!waiting) return false
        if (fix == null || !fix.fresh) return false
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
