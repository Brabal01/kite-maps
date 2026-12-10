package app.kite.core

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/**
 * Keeps the rendered traveled/remaining boundary stable across sub-threshold GPS progress noise.
 *
 * The route geometry itself is never simplified: only the cut distance is held. Both the gray
 * `route-done` slice and the blue `route-main` slice consume the same returned value, so their
 * join remains exactly one coordinate. A real move of [minAdvanceMeters] releases the hold; a
 * materially backward move (a route rebase, not jitter) also releases it. A new route/geometry
 * key starts a fresh anchor.
 *
 * Stage C: with [quantumMeters] > 0 the returned cut is floored to that grid. Both renderers
 * use the same quantum, so the gray/active boundary — and therefore every slice revision,
 * overlay replacement and MapLibre source rebuild downstream — changes only at quantum
 * crossings, never on sub-quantum progress ticks, jitter or stop/start creep. The exact held
 * value is still tracked internally; only the rendered cut is quantized (both slices consume
 * it, so the join stays exact and the puck leads the seam by strictly less than one quantum).
 */
class RouteProgressHold(
    private val minAdvanceMeters: Double = 2.0,
    private val backtrackResetMeters: Double = 20.0,
    private val quantumMeters: Double = 0.0,
) {
    private var key: String? = null
    private var held = 0.0

    fun update(key: String, rawMeters: Double, totalMeters: Double): Double {
        val upper = max(0.0, totalMeters - 0.5)
        val wanted = if (rawMeters.isFinite()) rawMeters.coerceIn(0.0, upper) else held
        if (this.key != key || !held.isFinite()) {
            this.key = key
            held = wanted
            return cut(upper)
        }
        val delta = wanted - held
        val step = minAdvanceMeters.coerceAtLeast(0.01)
        val reset = backtrackResetMeters.coerceAtLeast(step)
        if (delta >= step || delta <= -reset) held = wanted
        return cut(upper)
    }

    private fun cut(upper: Double): Double {
        if (quantumMeters <= 0.0) return held
        val q = floor(held / quantumMeters) * quantumMeters
        return q.coerceIn(0.0, upper)
    }

    fun reset() {
        key = null
        held = 0.0
    }

    /** Test/debug visibility only; the rendered boundary is always [update]'s return value. */
    internal val value: Double get() = held
}
