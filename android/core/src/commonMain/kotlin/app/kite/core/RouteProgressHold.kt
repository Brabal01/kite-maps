package app.kite.core

import kotlin.math.abs
import kotlin.math.max

/**
 * Keeps the rendered traveled/remaining boundary stable across sub-threshold GPS progress noise.
 *
 * The route geometry itself is never simplified: only the cut distance is held. Both the gray
 * `route-done` slice and the blue `route-main` slice consume the same returned value, so their
 * join remains exactly one coordinate. A real move of [minAdvanceMeters] releases the hold; a
 * materially backward move (a route rebase, not jitter) also releases it. A new route/geometry
 * key starts a fresh anchor.
 */
class RouteProgressHold(
    private val minAdvanceMeters: Double = 2.0,
    private val backtrackResetMeters: Double = 20.0,
) {
    private var key: String? = null
    private var held = 0.0

    fun update(key: String, rawMeters: Double, totalMeters: Double): Double {
        val upper = max(0.0, totalMeters - 0.5)
        val wanted = if (rawMeters.isFinite()) rawMeters.coerceIn(0.0, upper) else held
        if (this.key != key || !held.isFinite()) {
            this.key = key
            held = wanted
            return held
        }
        val delta = wanted - held
        val step = minAdvanceMeters.coerceAtLeast(0.01)
        val reset = backtrackResetMeters.coerceAtLeast(step)
        if (delta >= step || delta <= -reset) held = wanted
        return held
    }

    fun reset() {
        key = null
        held = 0.0
    }

    /** Test/debug visibility only; the rendered boundary is always [update]'s return value. */
    internal val value: Double get() = held
}
