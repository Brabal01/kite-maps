package app.kite.core

import kotlin.math.max
import kotlin.math.min

/**
 * The one follow anchor shared by the camera target and the navigation puck.
 *
 * The panel is a Compose overlay above a full-screen map. Its live top edge is the only source of
 * truth: [anchor] keeps the puck centre (and therefore both MapLibre's padded target and Apple's
 * adjusted MKMapCamera centre) at the middle of the free viewport, then clamps it so the puck's
 * visual bounds plus a small clearance stay above the panel even while the sheet is being dragged
 * or is still springing between detents.
 */
object NavHudLayout {
    /** Where the car sits on screen while following: 70% of the way down the free viewport. */
    const val TOP_FRACTION = 0.7f
    /** Half of the 76 dp Compose puck; the native 44 pt arrow is smaller inside the same box. */
    const val PUCK_HALF_DP = 38f
    /** Gap between the puck's visual bottom and the panel's top edge. */
    const val PANEL_CLEARANCE_DP = 8f
    const val DEFAULT_BOTTOM_INSET_DP = 170f

    /**
     * Collapsed trip panel geometry. The handle and the content rows are one measured block:
     * the row centres its icon, time/distance column, arrival column and chevron in exactly the
     * height that [collapsedSheetDp] reserves, so neither a drag handle nor a fixed row can push
     * one of them down. Height follows Dynamic Type so text is never clipped; above
     * [TripPanelLayout.STACK_AT_FONT_SCALE] the arrival group moves to its own line.
     */
    object TripPanelLayout {
        const val GRAB_HANDLE_DP = 26f
        const val ROW_BASE_DP = 58f
        const val STACKED_ICON_ROW_BASE_DP = 54f
        const val STACKED_ARRIVAL_ROW_BASE_DP = 40f
        const val STACK_AT_FONT_SCALE = 1.6f
        const val MIN_TOUCH_TARGET_DP = 44f
        /** Collapsed-row seam shared by the Compose bounds checks and the real layout. */
        const val ICON_BOX_DP = 38f
        const val ICON_GLYPH_DP = 20f
        const val ROW_HORIZONTAL_PADDING_DP = 14f
        const val ROW_ITEM_GAP_DP = 10f
        const val CHEVRON_BOX_DP = 44f

        fun stacked(fontScale: Float): Boolean = fontScale > STACK_AT_FONT_SCALE

        /** The sheet width excludes outer margins and the device's horizontal safe area. */
        fun quickControls(widthDp: Float, fontScale: Float): Boolean {
            val buttons = 2 * MIN_TOUCH_TARGET_DP
            val fixed = 2 * ROW_HORIZONTAL_PADDING_DP + ICON_BOX_DP + 5 * ROW_ITEM_GAP_DP + 1 + buttons
            // Leave room for "1 h 25 min" and a 12-hour arrival time including AM/PM.
            return fontScale <= 1.15f && widthDp >= fixed + 172f * scale(fontScale)
        }

        fun actionColumns(availableDp: Float, fontScale: Float): Int =
            if (availableDp >= 9f + 2 * (61f + 90f * scale(fontScale)) && fontScale <= 1.3f) 2 else 1

        private fun scale(fontScale: Float): Float = fontScale.coerceIn(1f, 3.2f)

        /** The icon/time/chevron row; the arrival column shares this row unless stacked. */
        fun rowDp(fontScale: Float): Float =
            (if (stacked(fontScale)) STACKED_ICON_ROW_BASE_DP else ROW_BASE_DP) * scale(fontScale)

        /** The second, arrival-only row; zero while the single-row layout is in use. */
        fun arrivalRowDp(fontScale: Float): Float =
            if (stacked(fontScale)) STACKED_ARRIVAL_ROW_BASE_DP * scale(fontScale) else 0f

        /** Height below the grab handle: exactly what the collapsed content may use. */
        fun contentDp(fontScale: Float): Float = rowDp(fontScale) + arrivalRowDp(fontScale)

        /** The full collapsed panel target, handle included, in dp from its top edge. */
        fun collapsedSheetDp(fontScale: Float, arrivalRow: Boolean = true): Float =
            GRAB_HANDLE_DP + rowDp(fontScale) + if (arrivalRow) arrivalRowDp(fontScale) else 0f

        /** The icon's optical centre is the row centre, including at large Dynamic Type. */
        fun iconCenterDp(fontScale: Float): Float = rowDp(fontScale) / 2f

        fun iconBoxTopDp(fontScale: Float): Float =
            (iconCenterDp(fontScale) - ICON_BOX_DP / 2f).coerceAtLeast(0f)

        /** Remaining width for time/distance and ETA after padding, icon, gaps and chevron. */
        fun textWidthDp(containerWidthDp: Float): Float =
            (containerWidthDp - 2f * ROW_HORIZONTAL_PADDING_DP - ICON_BOX_DP -
                3f * ROW_ITEM_GAP_DP - CHEVRON_BOX_DP).coerceAtLeast(0f)

        /**
         * Width budget for the arrival column inside [textWidthDp]: capped so its
         * intrinsic width can never squeeze the duration column out (the weighted
         * column otherwise gets only whatever the unbounded arrival leaves).
         */
        fun arrivalMaxWidthDp(containerWidthDp: Float): Float =
            (textWidthDp(containerWidthDp) * 0.42f).coerceAtLeast(56f)
    }

    /**
     * Bottom lift for the rail/speed/CTA controls above the trip panel. When the
     * Waze-info card is up, its MEASURED height (plus a gap) lifts the controls —
     * a fixed constant left them covered by the card at every font scale.
     */
    fun controlsLiftDp(panelLiftDp: Float, wazeCardHeightDp: Float): Float =
        panelLiftDp + if (wazeCardHeightDp > 0f) wazeCardHeightDp + 12f else 0f

    data class Anchor(
        /** Screen-space centre of the puck, in dp from the top. */
        val centerY: Float,
        /** Camera top padding that puts the projected target at [centerY]. */
        val topPadding: Float,
        /** Camera bottom padding: the live panel top edge. */
        val bottomPadding: Float,
    )

    /**
     * The live panel top edge: sheet body, its 6 dp bottom gap and the navigation-bar safe area,
     * never a settle guess.
     */
    fun bottomInsetDp(
        sheetDp: Float,
        navigationBarDp: Float,
        bottomGapDp: Float = 6f,
    ): Float = max(0f, sheetDp + navigationBarDp + bottomGapDp)

    /** Full panel cover from a measured top edge to the screen bottom, including safe-area gap. */
    fun fullBottomCoverDp(containerHeightDp: Float, panelTopDp: Float): Float =
        max(0f, containerHeightDp - panelTopDp)

    fun anchor(
        heightDp: Float,
        bottomInsetDp: Float,
        northBlend: Float = 0f,
        puckHalfDp: Float = PUCK_HALF_DP,
        clearanceDp: Float = PANEL_CLEARANCE_DP,
        headerHeightDp: Float = 0f,
    ): Anchor {
        val height = max(1f, heightDp)
        val bottom = bottomInsetDp.coerceIn(0f, height)
        val freeBottom = height - bottom
        val north = northBlend.coerceIn(0f, 1f)
        // The measured instruction/alert header at the top owns its stack: the puck
        // centre (and its whole visual box) must stay clear of it, not only of the
        // panel. Default 0 keeps the legacy reserve for callers without a header.
        val headerReserve = if (headerHeightDp > 0f) headerHeightDp + 8f else 0f
        var topInset = min(height * TOP_FRACTION, max(0f, freeBottom - maxOf(60f, headerReserve)))
        if (height < 500f) topInset = max(0f, min(topInset, freeBottom - maxOf(100f, headerReserve)))
        val rawCenter = (topInset * (1f - north) + freeBottom) * 0.5f
        val minCenter = maxOf(
            puckHalfDp + clearanceDp,
            if (headerHeightDp > 0f) headerHeightDp + puckHalfDp + clearanceDp else 0f,
        )
        val maxCenter = freeBottom - puckHalfDp - clearanceDp
        val center = if (maxCenter >= minCenter) {
            rawCenter.coerceIn(minCenter, maxCenter)
        } else {
            // The panel leaves less than one puck of room: stay as high as the panel permits.
            maxCenter.coerceAtLeast(0f)
        }
        val topPadding = (2f * center - freeBottom).coerceAtLeast(0f)
        return Anchor(centerY = center, topPadding = topPadding, bottomPadding = bottom)
    }
}
