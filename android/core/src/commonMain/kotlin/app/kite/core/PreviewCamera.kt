package app.kite.core

import kotlin.math.*

/** The camera a maneuver preview wants: the given anchor in the middle of the free viewport. */
data class PreviewFrame(
    val target: LatLng,
    val zoom: Double,
    val bearing: Double,
    /** Half the fitted free-viewport width/height in metres, useful for a deterministic test. */
    val halfWidthMeters: Double,
    val halfHeightMeters: Double,
)

/**
 * Maneuver-preview geometry. The direction of arrival points up the screen: a southbound approach
 * uses 180°, a westbound one 270°, and a roundabout uses its entry, never its exit.
 *
 * Nothing here reads the phone's compass. The provider's bearing is accepted only when it agrees
 * with the local route tangent; otherwise the tangent wins, which keeps an overpass or a parallel
 * carriageway on the branch the maneuver actually belongs to.
 */
object PreviewCamera {
    const val SAMPLE_METERS = 30.0
    const val MIN_TANGENT_METERS = 3.0
    const val MIN_VIEW_METERS = 120.0
    const val FIT_MARGIN = 1.12
    const val MAX_ZOOM = 17.5
    const val PROVIDER_TOLERANCE_DEG = 45.0

    /**
     * Bearing of travel into [alongMeters]. [providerBearing] is Valhalla's `bearing_before` when
     * present; it is ignored if it disagrees with the local tangent by more than 45°.
     */
    fun arrivalBearing(line: List<LatLng>, alongMeters: Double, providerBearing: Double? = null): Double? {
        val tangent = tangent(line, alongMeters, before = true)
        val provider = providerBearing?.takeIf { it.isFinite() }?.let(::norm)
        return when {
            provider == null -> tangent
            tangent == null -> provider
            bearingDiff(provider, tangent) <= PROVIDER_TOLERANCE_DEG -> provider
            else -> tangent
        }
    }

    /** Direction of the route in the [sampleMeters] before/after [alongMeters]; null when degenerate. */
    fun tangent(line: List<LatLng>, alongMeters: Double, before: Boolean = true, sampleMeters: Double = SAMPLE_METERS): Double? {
        if (line.size < 2) return null
        val cum = Geo.cumulative(line)
        val total = cum.last()
        if (total < MIN_TANGENT_METERS) return null
        val at = alongMeters.coerceIn(0.0, total)
        var first = if (before) max(0.0, at - sampleMeters) else at
        var second = if (before) at else min(total, at + sampleMeters)
        if (second - first < MIN_TANGENT_METERS) {
            // The start/end of a route: use the only tangent that exists, in the same direction.
            first = if (before) at else max(0.0, at - sampleMeters)
            second = if (before) min(total, at + sampleMeters) else at
        }
        if (second - first < MIN_TANGENT_METERS) return null
        val a = Geo.point(line, first, cum)
        val b = Geo.point(line, second, cum)
        return if (a.distanceTo(b) >= MIN_TANGENT_METERS) Geo.bearing(a, b) else null
    }

    /**
     * A flat preview centered on [anchor] with [bearing] up. The free viewport is [freeWidthDp] by
     * [freeHeightDp]; all points are rotated by the bearing and fitted with a small margin, so the
     * asymmetric top/bottom insets never put the approach or exit under a panel.
     */
    fun frame(
        points: List<LatLng>,
        anchor: LatLng,
        bearing: Double,
        freeWidthDp: Float,
        freeHeightDp: Float,
    ): PreviewFrame {
        val heading = norm(bearing)
        val theta = heading * PI / 180.0
        val cosLat = max(cos(anchor.lat * PI / 180.0), 0.15)
        var maxX = 0.0
        var maxY = 0.0
        for (p in points) {
            val east = (p.lng - anchor.lng) * 111_320.0 * cosLat
            val north = (p.lat - anchor.lat) * 111_320.0
            // Screen right/up for a camera whose bearing (compass direction at the top) is heading.
            val x = east * cos(theta) - north * sin(theta)
            val y = east * sin(theta) + north * cos(theta)
            maxX = max(maxX, abs(x))
            maxY = max(maxY, abs(y))
        }
        val halfW = max(maxX * FIT_MARGIN, MIN_VIEW_METERS / 2.0)
        val halfH = max(maxY * FIT_MARGIN, MIN_VIEW_METERS / 2.0)
        val widthDp = max(freeWidthDp, 120f)
        val heightDp = max(freeHeightDp, 160f)
        val zoom = min(
            zoomFor(halfW * 2.0, anchor.lat, widthDp),
            zoomFor(halfH * 2.0, anchor.lat, heightDp),
        ).coerceAtMost(MAX_ZOOM)
        return PreviewFrame(anchor, zoom, heading, halfW, halfH)
    }

    /** MapLibre-compatible zoom: [meters] fill [sizeDp] across the screen at [lat]. */
    fun zoomFor(meters: Double, lat: Double, sizeDp: Float): Double {
        val z = log2(40_075_016.686 * cos(lat * PI / 180.0) * sizeDp / (512.0 * max(meters, 1.0)))
        return z.coerceIn(1.0, 20.0)
    }

    fun norm(deg: Double): Double {
        val d = deg % 360.0
        return if (d < 0) d + 360.0 else d
    }

    /** Absolute shortest separation of two bearings, 0..180. */
    fun bearingDiff(a: Double, b: Double): Double = abs(rawDelta(a, b))

    /** Signed shortest turn from [from] to [to], -180..180 (359° to 1° is +2°). */
    fun shortestDelta(from: Double, to: Double): Double = rawDelta(from, to)

    /** [to] expressed as the shortest rotation from [from], kept in 0..360. */
    fun shortestHeading(from: Double, to: Double): Double = norm(from + rawDelta(from, to))

    private fun rawDelta(from: Double, to: Double): Double {
        var d = (to - from) % 360.0
        if (d > 180.0) d -= 360.0
        if (d < -180.0) d += 360.0
        return d
    }
}
