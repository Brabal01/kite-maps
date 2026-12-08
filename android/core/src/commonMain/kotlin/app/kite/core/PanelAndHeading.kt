package app.kite.core

import kotlin.math.abs
import kotlin.math.max

/**
 * The compass heading used for the browse cone. It is separate from GPS course: standing still
 * must still show where the phone points. A poor compass accuracy keeps the last direction but
 * marks it unusable, so the UI can dim or hide the cone instead of flickering.
 */
data class DeviceHeading(
    val degrees: Double,
    val accuracyDegrees: Double,
    val atMillis: Long,
) {
    val usable: Boolean
        get() = degrees.isFinite() && accuracyDegrees.isFinite() &&
            accuracyDegrees in 0.0..25.0

    /** 1 for a good compass, less for a rough one, 0 when it must not be drawn. */
    val opacity: Float
        get() = when {
            !usable -> 0f
            accuracyDegrees <= 8.0 -> 1f
            accuracyDegrees <= 15.0 -> 0.65f
            else -> 0.35f
        }
}

/** Shortest signed turn from one compass bearing to another (359 -> 1 is +2, never -358). */
fun shortestHeadingDelta(from: Double, to: Double): Double {
    var d = (to - from) % 360.0
    if (d > 180.0) d -= 360.0
    if (d < -180.0) d += 360.0
    return d
}

/** Rotation of a cone/image against a rotated map. */
fun headingOnMap(heading: Double, mapBearing: Double): Double =
    (heading - mapBearing + 720.0) % 360.0

/**
 * Small circular smoother for the compass. It uses the short arc and a light blend so a hand
 * tremor does not make the cone jitter, while a real turn still follows within a few updates.
 */
class HeadingSmoother(
    private val blend: Double = 0.35,
    private val maxAccuracyDegrees: Double = 25.0,
) {
    var current: Double? = null
        private set
    var accuracyDegrees: Double = 180.0
        private set

    fun push(degrees: Double, accuracy: Double, atMillis: Long): DeviceHeading? {
        if (!degrees.isFinite() || !accuracy.isFinite() || accuracy < 0.0) return null
        accuracyDegrees = accuracy
        val target = (degrees % 360.0 + 360.0) % 360.0
        if (accuracy > maxAccuracyDegrees) {
            // A poor compass reading is not a new direction, but it is still a visible state.
            return DeviceHeading(current ?: target, accuracy, atMillis)
        }
        val previous = current
        current = if (previous == null) target
        else (previous + shortestHeadingDelta(previous, target) * blend + 360.0) % 360.0
        return DeviceHeading(current!!, accuracy, atMillis)
    }

    fun reset() {
        current = null
        accuracyDegrees = 180.0
    }
}

/** A tiny monotonic request ticket: an older async answer can be recognised and dropped. */
class LatestRequest {
    private var current = 0

    fun begin(): Int {
        current++
        return current
    }

    fun cancel() {
        current++
    }

    fun isCurrent(ticket: Int): Boolean = ticket == current
}

/** How much a viewport must move before offering "Search here". Small pans stay quiet. */
object SearchViewport {
    fun shouldOffer(
        anchorCenter: LatLng,
        anchorSpanMeters: Double?,
        currentCenter: LatLng,
        currentSpanMeters: Double?,
        minMoveMeters: Double = 350.0,
        relativeMove: Double = 0.30,
        zoomInRatio: Double = 0.45,
        zoomOutRatio: Double = 2.2,
    ): Boolean {
        val base = anchorSpanMeters ?: currentSpanMeters ?: 0.0
        val moved = anchorCenter.distanceTo(currentCenter)
        if (moved > max(minMoveMeters, base * relativeMove)) return true
        val before = anchorSpanMeters
        val now = currentSpanMeters
        if (before != null && now != null && before > 0.0 && now > 0.0) {
            if (now < before * zoomInRatio || now > before * zoomOutRatio) return true
        }
        return false
    }

    /** Search may hide distraction layers only outside navigation; saved settings never change. */
    fun hidesDistractions(searchActive: Boolean, navigating: Boolean): Boolean =
        searchActive && !navigating
}

/** Four useful panel heights, dropping ones that are not visually distinct on a small screen. */
object PanelDetents {
    fun distinctIndices(heights: List<Float>, minGap: Float = 24f): List<Int> {
        if (heights.isEmpty()) return emptyList()
        val kept = mutableListOf(0)
        for (i in 1 until heights.size) {
            val gap = heights[i] - heights[kept.last()]
            if (gap >= minGap) kept.add(i)
            else if (i == heights.lastIndex) kept[kept.lastIndex] = i
        }
        return kept.distinct()
    }

    fun nearestIndex(heights: List<Float>, target: Float): Int {
        if (heights.isEmpty()) return 0
        var best = 0
        var bestDistance = abs(heights[0] - target)
        for (i in 1 until heights.size) {
            val d = abs(heights[i] - target)
            if (d < bestDistance) {
                best = i
                bestDistance = d
            }
        }
        return best
    }
}
