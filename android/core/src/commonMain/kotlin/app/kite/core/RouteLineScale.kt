package app.kite.core

import kotlin.math.max

/**
 * One continuous camera-scale curve for every route-line role. The same function feeds MapKit's
 * renderer width and MapLibre's zoom expression, so casing and core always scale together and a
 * single route cannot have segments with different widths at the same zoom.
 */
object RouteLineScale {
    /** Base core width of the accepted navigation route, in renderer points. */
    const val NAVIGATION_CORE_WIDTH = 6.7

    const val MIN_ZOOM = 10.0
    const val MAX_ZOOM = 18.0
    /** Wide city views thin the line visibly; close navigation keeps a readable full stroke. */
    const val MIN_SCALE = 0.55
    const val MAX_SCALE = 1.18

    fun scaleAt(zoom: Double): Double {
        val z = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        return MIN_SCALE + (MAX_SCALE - MIN_SCALE) * (z - MIN_ZOOM) / (MAX_ZOOM - MIN_ZOOM)
    }

    /** Core stroke width in screen points for [base] at [zoom]. Uniform for every segment. */
    fun width(base: Double, zoom: Double): Double = max(0.0, base) * scaleAt(zoom)

    /** Casing width uses the identical scale, not a separate constant border. */
    fun casingWidth(base: Double, extra: Double, zoom: Double): Double =
        max(0.0, base + extra) * scaleAt(zoom)

    /** MapLibre line-width stops (pixels) for the same curve. */
    fun stops(base: Double): List<Pair<Double, Double>> = listOf(
        MIN_ZOOM to width(base, MIN_ZOOM),
        14.0 to width(base, 14.0),
        MAX_ZOOM to width(base, MAX_ZOOM),
    )

    /** Defensive clamp for a native renderer that asks outside the calibrated range. */
    fun clampedWidth(base: Double, zoom: Double): Double =
        width(base, zoom).coerceIn(width(base, MIN_ZOOM), width(base, MAX_ZOOM))

    fun roundedWidth(base: Double, zoom: Double, decimals: Int = 2): Double {
        var factor = 1.0
        repeat(decimals.coerceIn(0, 4)) { factor *= 10.0 }
        return kotlin.math.round(width(base, zoom) * factor) / factor
    }
}
