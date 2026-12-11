package app.kite.core

/**
 * Fixed HUD geometry for the current speed limit and the smaller upcoming-limit tile above it.
 * Keeping these values in core makes the visual hierarchy testable: the upcoming tile must remain
 * clearly smaller than the 66 dp current sign in both round metric and rectangular US layouts.
 */
object SpeedHudLayout {
    const val CURRENT_SIGN_DP = 66f
    const val NEXT_TILE_WIDTH_DP = 56f
    const val NEXT_SIGN_DP = 36f
    const val NEXT_TILE_TOP_PADDING_DP = 4f
    const val NEXT_TILE_BOTTOM_PADDING_DP = 3f
    const val NEXT_TILE_SPACING_DP = 2f
    const val NEXT_DISTANCE_FONT_SP = 12f
    const val NEXT_DISTANCE_LINE_DP = 15f
    const val US_RECT_WIDTH_SCALE = 0.86f
    const val US_RECT_HEIGHT_SCALE = 1.07f

    fun signWidthDp(sizeDp: Float, rectangularMph: Boolean): Float =
        if (rectangularMph) sizeDp * US_RECT_WIDTH_SCALE else sizeDp

    fun signHeightDp(sizeDp: Float, rectangularMph: Boolean): Float =
        if (rectangularMph) sizeDp * US_RECT_HEIGHT_SCALE else sizeDp

    /** Whole tile height: sign, tight padding and one distance line. */
    fun nextTileHeightDp(rectangularMph: Boolean): Float =
        signHeightDp(NEXT_SIGN_DP, rectangularMph) + NEXT_TILE_TOP_PADDING_DP +
            NEXT_TILE_BOTTOM_PADDING_DP + NEXT_TILE_SPACING_DP + NEXT_DISTANCE_LINE_DP

    /** The next tile must read smaller than the current sign in both axes. */
    fun nextTileIsClearlySmaller(rectangularMph: Boolean = false): Boolean =
        NEXT_TILE_WIDTH_DP < CURRENT_SIGN_DP &&
            signWidthDp(NEXT_SIGN_DP, rectangularMph) < CURRENT_SIGN_DP &&
            nextTileHeightDp(rectangularMph) < CURRENT_SIGN_DP

    /**
     * The upcoming tile is a secondary preview. Its own glyphs stay at their compact effective
     * size under Dynamic Type so a three-digit limit and a distance never clip inside 56 dp; the
     * current posted limit and speed readout keep their normal scaling.
     */
    fun textScale(fontScale: Float): Float = 1f / fontScale.coerceIn(1f, 3.2f)
}

/**
 * Lane-strip sizing: the tier width by lane count is a maximum, never a fixed
 * size — at compact widths the fixed tiers overflow the screen before the advice
 * text gets any room. The strip shrinks toward [MIN_LANE_DP] to fit its budget.
 */
object LaneHudLayout {
    const val GAP_DP = 5f
    const val MIN_LANE_DP = 24f

    fun tierWidthDp(count: Int): Float = when {
        count <= 6 -> 44f
        count <= 8 -> 36f
        else -> 30f
    }

    /** Per-lane width so [count] lanes plus gaps fit [availableDp]. */
    fun laneWidthDp(count: Int, availableDp: Float): Float {
        val tier = tierWidthDp(count)
        if (count <= 0 || !availableDp.isFinite() || availableDp <= 0f) return tier
        val fit = (availableDp - GAP_DP * (count - 1)) / count
        return minOf(tier, maxOf(MIN_LANE_DP, fit))
    }

    /** Total strip width (lanes + gaps) at the derived per-lane width. */
    fun stripWidthDp(count: Int, availableDp: Float): Float {
        if (count <= 0) return 0f
        return laneWidthDp(count, availableDp) * count + GAP_DP * (count - 1)
    }
}
