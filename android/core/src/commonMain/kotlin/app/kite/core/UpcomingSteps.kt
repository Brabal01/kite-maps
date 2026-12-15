package app.kite.core

import kotlin.math.max

/** One instruction after the banner's primary maneuver, with its distance from the current fix. */
data class UpcomingStep(
    val index: Int,
    val maneuver: Maneuver,
    val distanceMeters: Double,
)

/**
 * The expanded banner's deterministic list. It follows the same skip rules as the live guidance:
 * silent road-name changes and the secondary exit of a roundabout are not separate instructions.
 */
object UpcomingSteps {
    const val MAX_ROWS = 8

    /** A roundabout diagram is only drawn when both its layout and its exit are provider-verified. */
    fun verifiedRoundabout(maneuver: Maneuver): Boolean =
        maneuver.type == ManeuverType.ROUNDABOUT && maneuver.roundabout != null && maneuver.exit != null

    /**
     * Stage D exact-row tap target. [shownSteps] are the route maneuver indices the banner
     * shows (silent/roundabout-exit steps excluded), [livePos] is the live instruction's
     * position in that list, [tappedIndex] is the tapped row's real route index. Returns
     * the index to preview, or null when the tap must not preview anything: the row is
     * not shown (stale composition), is the live step itself, or is already passed.
     * Guidance itself is never advanced by a tap — the caller only moves the camera.
     */
    fun previewTarget(shownSteps: List<Int>, livePos: Int, tappedIndex: Int): Int? {
        val pos = shownSteps.indexOf(tappedIndex)
        if (pos < 0 || pos <= livePos) return null
        return tappedIndex
    }

    /**
     * E3: display rows for the full All-steps list with ORIGINAL maneuver indices preserved.
     * Silent steps merge their distance into the previous shown row (exactly the historical
     * StepsList behavior); leading silents drop. Roundabout exits keep their own row here
     * (the list is a record, not guidance) at their real index.
     */
    data class StepDisplayRow(
        val maneuver: Maneuver,
        val originalIndex: Int,
        val distanceMeters: Double,
    )

    fun displayRows(route: Route, from: Int = 0): List<StepDisplayRow> {
        val out = mutableListOf<StepDisplayRow>()
        val start = from.coerceIn(0, route.maneuvers.size)
        for (index in start until route.maneuvers.size) {
            val m = route.maneuvers[index]
            if (m.silent && out.isNotEmpty()) {
                val last = out.last()
                out[out.lastIndex] = last.copy(distanceMeters = last.distanceMeters + m.distanceMeters)
            } else if (!m.silent) {
                out += StepDisplayRow(m, index, m.distanceMeters)
            }
        }
        return out
    }

    /**
     * E3 tap guard: a tap previews only when it still belongs to the displayed route
     * generation, is a real maneuver index, and is not a silent merged step. Passed steps
     * are additionally refused by [previewTarget] against the live position.
     */
    fun validTapIndex(
        route: Route,
        tappedIndex: Int,
        generationAtDisplay: Long,
        currentGeneration: Long,
    ): Int? {
        if (generationAtDisplay != currentGeneration) return null
        if (tappedIndex !in route.maneuvers.indices) return null
        if (route.maneuvers[tappedIndex].silent) return null
        return tappedIndex
    }

    fun after(
        route: Route,
        primaryIndex: Int?,
        alongMeters: Double,
        maxRows: Int = MAX_ROWS,
    ): List<UpcomingStep> {
        if (route.maneuvers.isEmpty()) return emptyList()
        val primary = primaryIndex ?: route.maneuvers.indexOfFirst { !it.silent && !it.leavesRoundabout }
        val start = primary + 1
        return route.maneuvers.asSequence()
            .withIndex()
            .filter { (i, m) -> i >= start && !m.silent && !m.leavesRoundabout }
            .take(max(0, maxRows))
            .map { (i, m) -> UpcomingStep(i, m, max(0.0, m.alongMeters - alongMeters)) }
            .toList()
    }
}
