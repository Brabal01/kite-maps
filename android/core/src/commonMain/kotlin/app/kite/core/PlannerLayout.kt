package app.kite.core

/**
 * Pure presentation policy for the route planner (C2).
 *
 * The planner composables measure real heights; this object owns the decisions that must not
 * drift between the two phones (and that the regression tests pin): which route cards the
 * header shows, how the resting PEEK relates to 1/2/3+ routes, how long endpoint names wrap,
 * and which single recovery action an error state offers.
 *
 * Nothing here changes the Checkpoint 1 first-open contract: [FirstOpenLayout] still measures
 * the natural header and action, so a taller header (a third route, two-line names) grows PEEK
 * instead of clipping Start.
 */
object PlannerLayout {
    /** Resting PEEK before any route has arrived. */
    const val PEEK_NO_ROUTE_DP = 300f
    /** Resting PEEK for one planned route: header + the fixed Start action. */
    const val PEEK_ROUTE_DP = 264f
    /** Transit keeps the compact trip card height. */
    const val PEEK_TRANSIT_DP = 240f
    /** One bonus for a second visible route card, never one per route. */
    const val PEEK_ALT_BONUS_DP = 76f
    const val PEEK_SLOW_BONUS_DP = 20f
    const val PEEK_CLOSING_BONUS_DP = 32f

    /** Below this width (or above this type scale) an endpoint name takes a second line. */
    const val COMPACT_WIDTH_DP = 360f
    const val LARGE_TYPE_SCALE = 1.15f

    /** The fixed Start action is 56dp; tests feed it to the first-open bounds. */
    const val START_ACTION_DP = 56f

    /**
     * The at most two route cards the header shows. One route is one card; a selected third or
     * later route replaces the second card so the user always sees what they picked. Everything
     * else stays reachable in the body's "Other routes" list.
     */
    fun headerRouteIndices(count: Int, selected: Int): List<Int> {
        if (count <= 0) return emptyList()
        if (count == 1) return listOf(0)
        if (selected in 1 until count) return listOf(0, selected)
        return listOf(0, 1)
    }

    /** Routes not represented by a header card; they remain in the body list. */
    fun hiddenRouteCount(count: Int, shown: Int): Int = (count - shown).coerceAtLeast(0)

    /**
     * The resting PEEK for the current planner state. Kept numerically identical to the
     * pre-C2 `tripPeek` for 1 and 2 routes; 3+ routes gain nothing here because the header still
     * shows at most two cards and the body owns the rest.
     */
    fun tripPeekDp(
        transit: Boolean,
        hasRoute: Boolean,
        routeCount: Int,
        slow: Boolean,
        closesBeforeArrival: Boolean,
    ): Float {
        if (transit) return PEEK_TRANSIT_DP
        if (!hasRoute) return PEEK_NO_ROUTE_DP
        var dp = PEEK_ROUTE_DP
        if (routeCount > 1) dp += PEEK_ALT_BONUS_DP
        if (slow) dp += PEEK_SLOW_BONUS_DP
        if (closesBeforeArrival) dp += PEEK_CLOSING_BONUS_DP
        return dp
    }

    /**
     * Lines allowed for a from/to name. At 320–360pt and with large type a single line truncated
     * almost every real destination; a second line keeps the place identifiable without turning
     * the card into a wall of text. Never more than two.
     */
    fun endpointNameLines(widthDp: Float, fontScale: Float): Int =
        if (widthDp < COMPACT_WIDTH_DP || fontScale > LARGE_TYPE_SCALE) 2 else 1

    /** Start exists only for a planned road route; transit boards its own trip and preview has no Go. */
    fun showsStartAction(transit: Boolean, hasRoute: Boolean): Boolean = !transit && hasRoute

    /** The single recovery action an empty/loading planner state offers. */
    enum class StatusAction { NONE, OPEN_SETTINGS, SET_START, TRY_AGAIN }

    fun statusAction(
        loading: Boolean,
        hasRoute: Boolean,
        locationDenied: Boolean,
        locationSystemOff: Boolean,
        needsManualStart: Boolean,
    ): StatusAction = when {
        loading || hasRoute -> StatusAction.NONE
        locationDenied || locationSystemOff -> StatusAction.OPEN_SETTINGS
        needsManualStart -> StatusAction.SET_START
        // No route and nothing else to fix: always leave a way to re-run the request, even
        // when the provider reported no explicit error text.
        else -> StatusAction.TRY_AGAIN
    }
}
