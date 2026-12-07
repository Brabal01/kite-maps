package app.kite.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

/** How an alternative compares with the remaining part of the accepted route. */
enum class FasterKind { SAME, APPROX, FASTER }

/**
 * One usable candidate from the already-authorised route provider. [hasLiveTraffic] records whether
 * its duration came from the same traffic model as the reference; durations from different models
 * must not be compared as seconds.
 */
data class FasterCandidate(
    val durationSeconds: Double,
    val distanceMeters: Double,
    val polyline: List<LatLng>,
    val summary: String? = null,
    val hasLiveTraffic: Boolean = false,
)

/** The single candidate worth showing, with the reason and the real saving. */
data class FasterChoice(
    val index: Int,
    val kind: FasterKind,
    val savingSeconds: Double,
    val extraMeters: Double,
    /** Fraction of sampled candidate points that leave the accepted corridor. */
    val divergence: Double,
    val signature: String,
)

/**
 * Compares candidates to the route that is actually still ahead. Pure and deterministic, so the
 * field-test rules are covered by JVM tests.
 *
 * - Exact equal duration: [FasterKind.SAME].
 * - Within [BAND] seconds either way: [FasterKind.APPROX] ("about the same speed").
 * - More than [BAND] seconds slower: hidden.
 * - More than [BAND] seconds faster: [FasterKind.FASTER] and the saving is shown.
 * - A candidate that mostly follows the same geometry, or only differs by a snap-length amount,
 *   is not an alternative.
 */
object FasterRoutes {
    /** The shared uncertainty band for provider ETA rounding and snap differences. */
    const val BAND = 15.0

    /** A turn must leave the accepted line by at least this fraction of its sampled length. */
    const val MIN_DIVERGENCE = 0.12

    /** And it must actually get this far from the current road somewhere, so a lane offset is not a branch. */
    const val MIN_BRANCH_METERS = 55.0

    private const val SAMPLE = 90

    fun signature(c: FasterCandidate): String =
        "${Geo.revision(c.polyline)}:${(c.durationSeconds / 5).roundToLong()}:${(c.distanceMeters / 50).roundToLong()}"

    /** Share of [candidate] that is more than [away] metres from [current]. */
    fun divergence(candidate: List<LatLng>, current: List<LatLng>, away: Double = 35.0): Double {
        if (candidate.size < 2 || current.size < 2) return 0.0
        val step = max(1, candidate.size / SAMPLE)
        var sampled = 0
        var off = 0
        var farthest = 0.0
        var i = 0
        while (i < candidate.size) {
            val p = candidate[i]
            val d = Geo.project(p, current).offset
            sampled++
            if (d > away) off++
            if (d > farthest) farthest = d
            i += step
        }
        if (sampled == 0 || farthest < MIN_BRANCH_METERS) return 0.0
        return off.toDouble() / sampled
    }

    fun choose(
        referenceSeconds: Double,
        remainingMeters: Double,
        currentPolyline: List<LatLng>,
        candidates: List<FasterCandidate>,
        rejectedSignature: String? = null,
    ): FasterChoice? {
        if (referenceSeconds <= 0.0 || currentPolyline.size < 2) return null
        var best: FasterChoice? = null
        candidates.forEachIndexed { index, c ->
            if (!c.durationSeconds.isFinite() || c.durationSeconds <= 0.0 || c.polyline.size < 2) return@forEachIndexed
            val signature = signature(c)
            if (signature == rejectedSignature) return@forEachIndexed
            // Slower than the shared band: no card at all.
            val saving = referenceSeconds - c.durationSeconds
            if (saving < -BAND) return@forEachIndexed
            val divergence = divergence(c.polyline, currentPolyline)
            if (divergence < MIN_DIVERGENCE) return@forEachIndexed
            val kind = when {
                abs(saving) < 1.0 -> FasterKind.SAME
                abs(saving) <= BAND -> FasterKind.APPROX
                else -> FasterKind.FASTER
            }
            val choice = FasterChoice(index, kind, saving, c.distanceMeters - remainingMeters, divergence, signature)
            val previous = best
            if (previous == null || better(choice, previous, candidates)) best = choice
        }
        return best
    }

    /** Prefer a real saving, then the shorter remaining time; equal candidates keep provider order. */
    private fun better(a: FasterChoice, b: FasterChoice, candidates: List<FasterCandidate>): Boolean {
        if (a.kind != b.kind) return a.kind == FasterKind.FASTER && b.kind != FasterKind.FASTER
        return candidates[a.index].durationSeconds < candidates[b.index].durationSeconds
    }
}
