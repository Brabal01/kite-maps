package app.kite.core

/** Which content band a bottom sheet is revealing at its current (not target) height. */
enum class SheetRevealPhase { MINIMUM, COMPACT, MEDIUM, EXPANDED }

/**
 * Live-height policy for the remaining map sheets. It deliberately takes only the current height
 * and the measured layout: a target detent, an async payload or a list that has just loaded can
 * never move the panel or decide what is visible on its own.
 */
object SheetReveal {
    /** A few dp around a detent still count as that detent while a finger is settling on it. */
    const val EDGE_SLACK_DP = 8f

    /** A body needs at least this much room after the handle/header before it is revealed. */
    const val MINIMUM_BODY_DP = 24f

    /**
     * Bands: the handle and key action at the safe-area minimum, the summary at the compact
     * height, primary details above it, and the full scrollable body near the top.
     */
    fun phase(
        liveHeightDp: Float,
        minimumDp: Float,
        peekDp: Float,
        fullDp: Float,
    ): SheetRevealPhase {
        val live = liveHeightDp.coerceAtLeast(0f)
        val minimum = minimumDp.coerceAtLeast(0f)
        val peek = peekDp.coerceAtLeast(minimum)
        val full = fullDp.coerceAtLeast(peek)
        return when {
            live <= minimum + EDGE_SLACK_DP -> SheetRevealPhase.MINIMUM
            live <= peek + EDGE_SLACK_DP -> SheetRevealPhase.COMPACT
            live < full - EDGE_SLACK_DP -> SheetRevealPhase.MEDIUM
            else -> SheetRevealPhase.EXPANDED
        }
    }

    /** The handle's key action belongs to the minimum only; above it the summary header takes over. */
    fun showsMinimumAction(phase: SheetRevealPhase): Boolean = phase == SheetRevealPhase.MINIMUM

    /**
     * The body is revealed only once the live panel is taller than the minimum plus a real slice
     * of content. It is never decided by [SheetRevealPhase.EXPANDED] alone: a half-open drag can
     * already show the first rows.
     */
    fun showsBody(liveHeightDp: Float, minimumDp: Float): Boolean =
        liveHeightDp > minimumDp.coerceAtLeast(0f) + MINIMUM_BODY_DP

    /**
     * H1/Photo 7 regression: after a panelKey switch the ever-shown latch must follow the
     * CURRENT allowance immediately (true stays true across keys), never wait for a change.
     */
    fun nextEverShown(wasEverShown: Boolean, bodyAllowed: Boolean): Boolean =
        wasEverShown || bodyAllowed

    /** The actual room left for the body under the measured header at this live height. */
    fun bodyViewportDp(liveHeightDp: Float, headerDp: Float): Float =
        (liveHeightDp - headerDp.coerceAtLeast(0f)).coerceAtLeast(0f)

    /** 0 at the minimum, 1 at full: useful for clipped/alpha reveals, never for a detent jump. */
    fun contentFraction(liveHeightDp: Float, minimumDp: Float, fullDp: Float): Float {
        if (fullDp <= minimumDp) return 0f
        return ((liveHeightDp - minimumDp) / (fullDp - minimumDp)).coerceIn(0f, 1f)
    }
}
