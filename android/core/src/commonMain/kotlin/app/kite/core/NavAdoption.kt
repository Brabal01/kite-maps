package app.kite.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The current position and direction used before an alternatives/itinerary answer is adopted. */
data class AdoptionFix(
    val location: LatLng,
    /** GPS course or measured displacement direction; null at a standstill/without a course. */
    val heading: Double?,
    val accuracyMeters: Double,
    val ageMs: Long,
)

/**
 * The final adoption gate for a route that was computed from an earlier position. A driver may
 * pass the branch while an alternatives panel or a slow itinerary apply is open; adopting such a
 * route would immediately guide them backwards. This checks the current credible fix against the
 * candidate's early approach, constrained around the distance actually travelled since the request.
 */
object NavAdoption {
    /**
     * Expected progress on the candidate since the request. The accepted route's remaining drop is
     * the primary measure; direct distance from the request origin is a lower bound when an
     * off-route fix makes that remaining value unreliable. The initial snapped point alone is never
     * used, because it would keep allowing a branch the driver has already passed.
     */
    fun expectedAlongMeters(
        start: LatLng,
        startRemainingMeters: Double?,
        currentRemainingMeters: Double?,
        fix: LatLng?,
        candidateMeters: Double,
    ): Double {
        val driven = if (startRemainingMeters != null && currentRemainingMeters != null) {
            (startRemainingMeters - currentRemainingMeters).coerceAtLeast(0.0)
        } else 0.0
        val direct = fix?.let { start.distanceTo(it) } ?: 0.0
        return max(driven, direct).coerceIn(0.0, candidateMeters.coerceAtLeast(0.0))
    }

    /** Reuse the same routability bounds as the alternatives tap snapshot. */
    const val MAX_AGE_MS = AlternativeOrigin.MAX_AGE_MS
    const val MAX_ACCURACY_METERS = AlternativeOrigin.MAX_ACCURACY_METERS

    /** A fix this far off the candidate's early approach is on a different branch, not that route. */
    const val MAX_OFFSET_METERS = 30.0

    /** Near-term route curvature is allowed; a reverse/opposite carriageway is not. */
    const val MAX_DIRECTION_DIFF = 60.0

    /** Allow for GPS noise, short curves and the difference between remaining-route progress and map distance. */
    const val ALONG_WINDOW_METERS = 140.0

    fun stillOnEarlyApproach(
        candidate: Route,
        fix: AdoptionFix?,
        expectedAlongMeters: Double,
        fallbackBearing: Double?,
    ): Boolean {
        val f = fix ?: return false
        if (!f.location.lat.isFinite() || !f.location.lng.isFinite()) return false
        if (f.ageMs !in 0..MAX_AGE_MS || !f.accuracyMeters.isFinite() ||
            f.accuracyMeters !in 0.0..MAX_ACCURACY_METERS
        ) return false
        if (candidate.polyline.size < 2 || !expectedAlongMeters.isFinite()) return false
        val cum = Geo.cumulative(candidate.polyline)
        val total = cum.last()
        if (total <= 5.0) return false
        val expected = expectedAlongMeters.coerceIn(0.0, total)
        val p = Geo.projectNear(
            f.location, candidate.polyline, cum, expected,
            windowMeters = max(ALONG_WINDOW_METERS, f.accuracyMeters * 2),
        )
        val allowedOffset = max(MAX_OFFSET_METERS, f.accuracyMeters + 10.0)
        if (p.offset > allowedOffset) return false
        // Do not let a self-crossing or later rejoin masquerade as the early approach.
        if (abs(p.along - expected) > max(ALONG_WINDOW_METERS, f.accuracyMeters * 2)) return false

        // An explicitly chosen footpath may start with a turn back. Pedestrians
        // standing at the fork also have no reliable vehicle heading.
        if (candidate.mode == TravelMode.WALK) return true
        val before = Geo.point(candidate.polyline, max(0.0, p.along - 12.0), cum)
        val after = Geo.point(candidate.polyline, min(total, p.along + 20.0), cum)
        if (before.distanceTo(after) < 6.0) return false
        val candidateBearing = Geo.bearing(before, after)
        val motion = f.heading ?: fallbackBearing ?: return false
        return Geo.diff(motion, candidateBearing) <= MAX_DIRECTION_DIFF
    }
}
