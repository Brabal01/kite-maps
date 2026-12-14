package app.kite.core

/** Primary-action bounds measured from the panel's top edge, in dp. */
data class FirstOpenCtaBounds(
    val topDp: Float,
    val bottomDp: Float,
    val heightDp: Float,
    val widthDp: Float,
    /** Space from the CTA's bottom edge to the container's bottom edge (safe area + margins). */
    val bottomClearanceDp: Float,
    /** Panel top minus the sibling-obstruction bottom; negative means the panel slides under it. */
    val topClearanceDp: Float,
    /** The ENTIRE action (not just its centre) is inside the unobscured viewport. */
    val fullyVisible: Boolean,
)

/** Content heights of the four sheet detents, in dp, excluding the navigation-bar inset. */
data class SheetDetentsDp(
    val minimum: Float,
    val peek: Float,
    val half: Float,
    val full: Float,
)

/**
 * Pure first-open layout policy shared by the production sheets. Every height here is a
 * *content* height: the navigation-bar safe area and the floating bottom margin are accounted
 * separately, so a detent can never silently eat the safe area or overflow the container.
 *
 * The invariants this object enforces (and the tests pin down):
 *  - PEEK is at least the *natural* (unclamped) header height plus the natural fixed-action
 *    height. Measuring a clamped height and trusting it is the half-clipped-button bug.
 *  - HALF is never below PEEK, even when it has no fixed action and even on short screens:
 *    a detent that sits below the header clips whatever the header holds.
 *  - Heights are monotonic: minimum <= peek <= half <= full.
 *  - A whole primary action (>= 44dp) fits inside the panel with clearance above the
 *    navigation bars, or [FirstOpenCtaBounds.fullyVisible] says so honestly.
 */
object FirstOpenLayout {
    const val MIN_TAP_DP = 44f

    /** The full (expanded) content height: everything above the safe area, minus top clearance. */
    fun contentFullDp(containerDp: Float, navInsetDp: Float, topClearanceDp: Float, minimumDp: Float): Float {
        val available = (containerDp - navInsetDp.coerceAtLeast(0f)).coerceAtLeast(0f)
        val raw = if (topClearanceDp > 0f) available - topClearanceDp else available * 0.94f
        return maxOf(raw, minimumDp.coerceAtLeast(0f))
    }

    /**
     * The four detent content heights for one panel. [headerNaturalDp] and [actionNaturalDp]
     * must be measured WITHOUT a height clamp (see the sheet's measurement seams); clamped
     * values reproduce the original first-open clipping this policy exists to prevent.
     */
    fun detents(
        containerDp: Float,
        navInsetDp: Float,
        floatingMarginDp: Float,
        topClearanceDp: Float,
        minimumDp: Float,
        layoutPeekDp: Float,
        headerNaturalDp: Float,
        actionNaturalDp: Float,
        hasFixedAction: Boolean,
    ): SheetDetentsDp {
        val minimum = minimumDp.coerceAtLeast(0f)
        val full = contentFullDp(containerDp, navInsetDp, topClearanceDp, minimum)
        val needed = headerNaturalDp.coerceAtLeast(0f) +
            if (hasFixedAction) actionNaturalDp.coerceAtLeast(0f) else 0f
        // PEEK/HALF are FLOATING panels: their margin renders outside the panel height, so with
        // a top clearance (DirectionsOverlay) they must stop floatingMargin short of FULL or
        // the panel top slides that far UNDER the card the clearance protects. FULL itself is
        // not floating and keeps the full budget.
        val floatingCap = if (topClearanceDp > 0f) {
            val floatingMax = maxOf(
                minimum,
                containerDp - navInsetDp.coerceAtLeast(0f) - floatingMarginDp.coerceAtLeast(0f) - topClearanceDp,
            )
            minOf(floatingMax, full)
        } else full
        val peek = maxOf(layoutPeekDp.coerceAtLeast(0f), needed, minimum).coerceAtMost(floatingCap)
        val halfBudget = (containerDp - navInsetDp.coerceAtLeast(0f) - floatingMarginDp.coerceAtLeast(0f))
            .coerceAtLeast(0f) * 0.46f
        // HALF never below PEEK (even with no fixed action) and never above the floating cap.
        val half = halfBudget.coerceIn(peek, floatingCap)
        val settledMinimum = minimum.coerceAtMost(peek)
        return SheetDetentsDp(
            minimum = settledMinimum,
            peek = peek,
            half = half,
            full = full.coerceAtLeast(half),
        )
    }

    /**
     * The rendered panel height (including the safe-area band inside it) for a live content
     * height. The footprint — panel plus the floating bottom margin rendered outside it —
     * never exceeds the container.
     */
    fun panelHeightDp(contentDp: Float, navInsetDp: Float, floatingMarginDp: Float, containerDp: Float): Float {
        val wanted = contentDp.coerceAtLeast(0f) + navInsetDp.coerceAtLeast(0f)
        val budget = (containerDp - floatingMarginDp.coerceAtLeast(0f)).coerceAtLeast(0f)
        return wanted.coerceAtMost(budget)
    }

    /**
     * Bounds of the primary action inside a panel of [panelContentHeightDp] content height.
     * The action sits directly under the header; its bottom padding and the safe area sit
     * below it. [topObstructionDp] is the height from the container's top already occupied by
     * a sibling overlay (endpoints card, header chrome): a panel sliding under it obscures
     * the action's top rows.
     */
    fun ctaBounds(
        containerWidthDp: Float,
        containerHeightDp: Float,
        panelContentHeightDp: Float,
        navInsetDp: Float,
        floatingMarginDp: Float,
        headerNaturalDp: Float,
        actionHeightDp: Float,
        actionBottomPaddingDp: Float,
        horizontalMarginDp: Float,
        topObstructionDp: Float = 0f,
    ): FirstOpenCtaBounds {
        val height = actionHeightDp.coerceAtLeast(0f)
        val top = headerNaturalDp.coerceAtLeast(0f)
        val bottom = top + height
        val width = (containerWidthDp - 2f * horizontalMarginDp.coerceAtLeast(0f)).coerceAtLeast(0f)
        val bottomClearance = floatingMarginDp.coerceAtLeast(0f) + navInsetDp.coerceAtLeast(0f) +
            actionBottomPaddingDp.coerceAtLeast(0f)
        val panelTop = containerHeightDp - floatingMarginDp.coerceAtLeast(0f) -
            navInsetDp.coerceAtLeast(0f) - panelContentHeightDp.coerceAtLeast(0f)
        val topClearance = panelTop - topObstructionDp.coerceAtLeast(0f)
        val fullyVisible = height >= MIN_TAP_DP &&
            width > 0f &&
            bottom <= panelContentHeightDp.coerceAtLeast(0f) &&
            topClearance >= 0f &&
            bottomClearance >= floatingMarginDp.coerceAtLeast(0f) + navInsetDp.coerceAtLeast(0f)
        return FirstOpenCtaBounds(
            topDp = top,
            bottomDp = bottom,
            heightDp = height,
            widthDp = width,
            bottomClearanceDp = bottomClearance,
            topClearanceDp = topClearance,
            fullyVisible = fullyVisible,
        )
    }

    /** Natural height of a compact sheet: grabber + header row + one compact row + spacing. */
    fun compactHeaderHeightDp(
        grabberDp: Float,
        headerNaturalDp: Float,
        compactRowDp: Float,
        spacingDp: Float,
        bottomPaddingDp: Float,
    ): Float = grabberDp.coerceAtLeast(0f) + headerNaturalDp.coerceAtLeast(0f) +
        // ONE inter-row gap: the grabber sits in the outer column (no spacing) and the header
        // and compact rows are the inner column's two children with a single spacedBy gap.
        compactRowDp.coerceAtLeast(0f) + spacingDp.coerceAtLeast(0f) +
        bottomPaddingDp.coerceAtLeast(0f)

    /**
     * Panel-context switch policy: stale drag, scroll and reveal state resets only when the
     * context actually changes. Returning to the SAME context (same key) keeps intentional
     * restoration — e.g. the Results list scroll position.
     */
    fun shouldResetPanelState(previousKey: String?, currentKey: String): Boolean =
        !previousKey.isNullOrEmpty() && currentKey.isNotEmpty() && previousKey != currentKey
}
