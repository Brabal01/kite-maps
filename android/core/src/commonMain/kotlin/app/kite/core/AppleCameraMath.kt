package app.kite.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/** A geographic camera centre exchanged with the native Apple host. */
data class CameraTarget(val lat: Double, val lng: Double)

/**
 * Camera arithmetic shared by the native MapKit host and the deterministic tests.
 *
 * MapLibre's zoom is defined as "meters across the full view width". MKMapCamera uses a camera
 * distance with a fixed vertical aperture, so the two are not interchangeable: converting zoom to
 * distance must include the 30° vertical field of view and the view's aspect ratio. Mixing in the
 * old flat 1.45 heuristics made the Apple camera roughly 2.8x closer than requested.
 */
object AppleCameraMath {
    /** Documented-by-measurement aperture of MKMapCamera, vertical degrees. */
    const val VERTICAL_FOV_DEGREES = 30.0

    private const val EARTH_CIRCUMFERENCE = 40_075_016.686
    private const val TILE = 512.0

    private fun width(w: Double) = if (w.isFinite() && w > 1.0) w else 390.0
    private fun height(h: Double) = if (h.isFinite() && h > 1.0) h else 844.0

    /** Meters across the full view at [zoom], matching MapLibre's zoom definition. */
    fun metersAcross(zoom: Double, lat: Double, widthPt: Double): Double {
        val w = width(widthPt)
        val cosLat = max(cos(lat * PI / 180.0), 0.15)
        return EARTH_CIRCUMFERENCE * cosLat * w / (TILE * 2.0.pow(min(max(zoom, 1.0), 20.0)))
    }

    /** The zoom whose full view width is [metersAcross]. */
    fun zoomForWidth(metersAcross: Double, lat: Double, widthPt: Double): Double {
        val w = width(widthPt)
        val cosLat = max(cos(lat * PI / 180.0), 0.15)
        val z = ln(EARTH_CIRCUMFERENCE * cosLat * w / (TILE * max(metersAcross, 1.0))) / ln(2.0)
        return min(max(z, 1.0), 20.0)
    }

    /**
     * MKMapCamera's `fromDistance` that makes the view show the same width as MapLibre at [zoom].
     * Vertical ground span at the centre is `2 * distance * tan(fov/2)`; width follows the aspect
     * ratio. Regression baseline: the old 1.45 factor ignored both the aperture and the aspect.
     */
    fun distanceForZoom(zoom: Double, lat: Double, widthPt: Double, heightPt: Double): Double {
        val w = width(widthPt)
        val h = height(heightPt)
        val meters = metersAcross(zoom, lat, w)
        val vertical = meters * h / w
        return max(vertical / (2.0 * tan(VERTICAL_FOV_DEGREES * PI / 360.0)), 60.0)
    }

    /** Inverse of [distanceForZoom], used when MapKit reports its real camera distance. */
    fun zoomForDistance(distance: Double, lat: Double, widthPt: Double, heightPt: Double): Double {
        val cosLat = max(cos(lat * PI / 180.0), 0.15)
        val w = width(widthPt)
        val h = height(heightPt)
        val meters = max(distance * 2.0 * tan(VERTICAL_FOV_DEGREES * PI / 360.0) * w / h, 20.0)
        val z = ln(EARTH_CIRCUMFERENCE * cosLat * w / (TILE * meters)) / ln(2.0)
        return min(max(z, 1.0), 20.0)
    }

    /**
     * The camera centre that puts the user at the centre of the padded viewport.
     *
     * Padding is expressed as the top and bottom inset in points; the anchor below the screen
     * centre is `(topPad - bottomPad) / 2`. A pitched camera foreshortens ground distance, so the
     * metric shift is solved through the real perspective projection rather than a flat guess.
     */
    fun adjustedCenter(
        lat: Double,
        lng: Double,
        zoom: Double,
        bearing: Double,
        pitch: Double,
        topPad: Double,
        bottomPad: Double,
        widthPt: Double,
        heightPt: Double,
        shiftScale: Double = 1.0,
    ): CameraTarget {
        val netShiftPt = (topPad - bottomPad) * 0.5
        if (kotlin.math.abs(netShiftPt) < 1.0) return CameraTarget(lat, lng)
        val w = width(widthPt)
        val h = height(heightPt)
        val distance = distanceForZoom(zoom, lat, w, h)
        val focal = h / (2.0 * tan(VERTICAL_FOV_DEGREES * PI / 360.0))
        val clampedTilt = min(max(pitch, 0.0), 65.0)
        val p = clampedTilt * PI / 180.0
        // Solve the real perspective projection for the ground shift that puts the user exactly at
        // the padded anchor. The old flat "net / cos(pitch)" estimate was too far forward at 3D.
        // The empirical scale multiplies the requested offset *before* this solve, so a host whose
        // real FOV differs from the model stays linear in the scale and one correction is enough.
        val scale = shiftScale.coerceIn(MIN_SHIFT_SCALE, MAX_SHIFT_SCALE)
        val effectiveNetShiftPt = netShiftPt * scale
        val denom = focal * cos(p) + effectiveNetShiftPt * sin(p)
        if (denom <= 1.0) return CameraTarget(lat, lng)
        val shiftMeters = (effectiveNetShiftPt * distance / denom)
            .coerceIn(-0.85 * distance, 0.85 * distance)
        val rad = bearing * PI / 180.0
        val dLat = (shiftMeters * cos(rad)) / 111_320.0
        val dLng = (shiftMeters * sin(rad)) / (111_320.0 * max(cos(lat * PI / 180.0), 0.15))
        return CameraTarget(
            lat = min(max(lat + dLat, -85.0), 85.0),
            lng = lng + dLng,
        )
    }

    /** Empirical correction when MapKit's real vertical projection differs from its 30° model. */
    const val MIN_SHIFT_SCALE = 0.25
    const val MAX_SHIFT_SCALE = 2.0

    /**
     * Learn the camera-shift scale from one actual projection sample. A host with a narrower real
     * field of view projects the same ground shift farther, so this converges in one or two steps.
     */
    fun calibratedShiftScale(
        currentScale: Double,
        targetDeltaPt: Double,
        actualDeltaPt: Double,
    ): Double {
        if (!currentScale.isFinite() || !targetDeltaPt.isFinite() || !actualDeltaPt.isFinite()) {
            return currentScale.coerceIn(MIN_SHIFT_SCALE, MAX_SHIFT_SCALE)
        }
        if (kotlin.math.abs(targetDeltaPt) < 0.01 || kotlin.math.abs(actualDeltaPt) < 0.01) {
            return currentScale.coerceIn(MIN_SHIFT_SCALE, MAX_SHIFT_SCALE)
        }
        // A sign flip means the observed point went to the wrong side of the anchor (gesture or a
        // transient layout), not a field-of-view mismatch. Do not learn from it.
        if (targetDeltaPt * actualDeltaPt <= 0.0) {
            return currentScale.coerceIn(MIN_SHIFT_SCALE, MAX_SHIFT_SCALE)
        }
        return (currentScale * (targetDeltaPt / actualDeltaPt))
            .coerceIn(MIN_SHIFT_SCALE, MAX_SHIFT_SCALE)
    }

    /** Pitch buckets keep a 2D calibration from being reused for a steep pitched camera. */
    fun shiftScaleBucket(pitch: Double): Int = when {
        pitch < 5.0 -> 0
        pitch < 25.0 -> 1
        pitch < 42.0 -> 2
        else -> 3
    }

    /**
     * The follow anchor before a host-specific projection correction. The hard lower bound keeps
     * the complete puck plus the panel clearance above the panel even when the padded centre lands
     * lower than that bound.
     */
    /** Swift-friendly form using the shared puck constants; no Kotlin default arguments cross the bridge. */
    fun followAnchorY(heightPt: Double, topPad: Double, bottomPad: Double): Double =
        paddedAnchorY(heightPt, topPad, bottomPad)

    fun paddedAnchorY(
        heightPt: Double,
        topPad: Double,
        bottomPad: Double,
        puckHalfDp: Double = NavHudLayout.PUCK_HALF_DP.toDouble(),
        clearanceDp: Double = NavHudLayout.PANEL_CLEARANCE_DP.toDouble(),
    ): Double {
        val h = height(heightPt)
        val top = max(0.0, topPad)
        val bottom = bottomPad.coerceIn(0.0, h)
        val raw = (h + top - bottom) * 0.5
        val minY = puckHalfDp + clearanceDp
        val maxY = h - bottom - puckHalfDp - clearanceDp
        return if (maxY >= minY) raw.coerceIn(minY, maxY) else maxY.coerceAtLeast(0.0)
    }

    /** Points of screen offset produced by a ground shift, for tests and Debug diagnostics. */
    fun projectedOffsetPoints(
        groundShiftMeters: Double,
        distanceMeters: Double,
        pitch: Double,
        heightPt: Double,
        verticalFovDegrees: Double = VERTICAL_FOV_DEGREES,
    ): Double {
        val h = height(heightPt)
        val fov = verticalFovDegrees.coerceIn(5.0, 80.0)
        val focal = h / (2.0 * tan(fov * PI / 360.0))
        val p = min(max(pitch, 0.0), 65.0) * PI / 180.0
        val denom = distanceMeters - groundShiftMeters * sin(p)
        if (denom <= 1.0) return Double.MAX_VALUE
        return focal * groundShiftMeters * cos(p) / denom
    }
}
