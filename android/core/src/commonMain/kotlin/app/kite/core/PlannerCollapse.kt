package app.kite.core

/**
 * D1 (KITE_NEON_MUSE_V2): when the planner header compresses from full route cards to the
 * compact time strip, driven directly by the body's real scroll offset (dp).
 *
 * Hysteresis keeps a dead band so the header cannot flicker against the scroll that caused
 * it: collapsing needs [COLLAPSE_DP] of scroll into the details, restoring needs the offset
 * back under [EXPAND_DP]. With Reduce Motion the switch is a clean snap at one threshold.
 * Offset 0 (top, first open) always shows the full cards; a new plan resets the offset to 0
 * by construction (the caller keys the scroll state by plan identity).
 */
object PlannerHeaderCollapsePolicy {
    const val COLLAPSE_DP = 72f
    const val EXPAND_DP = 16f

    fun isCollapsed(
        scrollOffsetDp: Float,
        previouslyCollapsed: Boolean,
        reduceMotion: Boolean,
    ): Boolean {
        if (scrollOffsetDp <= 0f) return false
        return if (reduceMotion) {
            scrollOffsetDp >= COLLAPSE_DP
        } else if (previouslyCollapsed) {
            scrollOffsetDp > EXPAND_DP
        } else {
            scrollOffsetDp >= COLLAPSE_DP
        }
    }

    /** Plan identity for scroll-reset keying: a new destination/origin/mode starts at the top. */
    fun planKey(destinationId: String?, originId: String?, modeKey: String?): String =
        "${destinationId.orEmpty()}|${originId.orEmpty()}|${modeKey.orEmpty()}"
}
