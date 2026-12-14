package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Stage C-1a, C2. The planner's presentation policy is pure so the two phones cannot drift:
 * 1/2/3+ routes, loading/error/retry, long names and the first-open Start CTA are pinned here
 * against the same [FirstOpenLayout] contract the production sheet renders from.
 */
class AuroraStageC2PlannerTests {
    private val navInset = 34f
    private val floatingMargin = 8f
    private val actionFootprint = PlannerLayout.START_ACTION_DP + 10f

    // ------------------------------------------------------ route card selection

    @Test
    fun headerShowsTheFastestAndTheSelectedRoute() {
        assertEquals(emptyList<Int>(), PlannerLayout.headerRouteIndices(0, 0))
        assertEquals(listOf(0), PlannerLayout.headerRouteIndices(1, 0))
        assertEquals(listOf(0, 1), PlannerLayout.headerRouteIndices(2, 0))
        assertEquals(listOf(0, 1), PlannerLayout.headerRouteIndices(2, 1))
        // A third route is reachable by selecting it: it replaces the second card.
        assertEquals(listOf(0, 1), PlannerLayout.headerRouteIndices(3, 0))
        assertEquals(listOf(0, 2), PlannerLayout.headerRouteIndices(3, 2))
        assertEquals(listOf(0, 4), PlannerLayout.headerRouteIndices(5, 4))
        // Out-of-range or stale selection falls back to the first two instead of crashing.
        assertEquals(listOf(0, 1), PlannerLayout.headerRouteIndices(3, -1))
        assertEquals(listOf(0, 1), PlannerLayout.headerRouteIndices(3, 3))
    }

    @Test
    fun routesBeyondTheTwoHeaderCardsAreCountedForTheBodyList() {
        assertEquals(0, PlannerLayout.hiddenRouteCount(2, 2))
        assertEquals(1, PlannerLayout.hiddenRouteCount(3, 2))
        assertEquals(3, PlannerLayout.hiddenRouteCount(5, 2))
        assertEquals(0, PlannerLayout.hiddenRouteCount(1, 2))
    }

    // --------------------------------------------------------------- resting peek

    @Test
    fun restingPeekMatchesThePreC2Numbers() {
        // No route / transit / one route / two routes.
        assertEquals(300f, PlannerLayout.tripPeekDp(transit = false, hasRoute = false, routeCount = 0, slow = false, closesBeforeArrival = false))
        assertEquals(240f, PlannerLayout.tripPeekDp(transit = true, hasRoute = false, routeCount = 0, slow = false, closesBeforeArrival = false))
        assertEquals(264f, PlannerLayout.tripPeekDp(transit = false, hasRoute = true, routeCount = 1, slow = false, closesBeforeArrival = false))
        assertEquals(340f, PlannerLayout.tripPeekDp(transit = false, hasRoute = true, routeCount = 2, slow = false, closesBeforeArrival = false))
        // Three or more routes do not grow the header PEEK: it still shows at most two cards.
        assertEquals(340f, PlannerLayout.tripPeekDp(transit = false, hasRoute = true, routeCount = 3, slow = false, closesBeforeArrival = false))
        // Traffic and a closing warning each add their one line.
        assertEquals(360f, PlannerLayout.tripPeekDp(transit = false, hasRoute = true, routeCount = 2, slow = true, closesBeforeArrival = false))
        assertEquals(372f, PlannerLayout.tripPeekDp(transit = false, hasRoute = true, routeCount = 2, slow = false, closesBeforeArrival = true))
        assertEquals(392f, PlannerLayout.tripPeekDp(transit = false, hasRoute = true, routeCount = 2, slow = true, closesBeforeArrival = true))
        // Transit keeps its compact card even when a trip and traffic data exist.
        assertEquals(240f, PlannerLayout.tripPeekDp(transit = true, hasRoute = true, routeCount = 4, slow = true, closesBeforeArrival = true))
    }

    // ------------------------------------------------------------- long names

    @Test
    fun endpointNamesWrapToTwoLinesOnCompactWidthsOrLargeType() {
        // 320pt phone and 430pt phone at normal type.
        assertEquals(2, PlannerLayout.endpointNameLines(320f, 1.0f))
        assertEquals(2, PlannerLayout.endpointNameLines(359f, 1.0f))
        assertEquals(1, PlannerLayout.endpointNameLines(360f, 1.0f))
        assertEquals(1, PlannerLayout.endpointNameLines(430f, 1.0f))
        // Large type on a wide phone needs the second line too.
        assertEquals(1, PlannerLayout.endpointNameLines(430f, 1.15f))
        assertEquals(2, PlannerLayout.endpointNameLines(430f, 1.16f))
        assertEquals(2, PlannerLayout.endpointNameLines(430f, 2.0f))
    }

    @Test
    fun startExistsOnlyForAPlannedRoadRoute() {
        assertTrue(PlannerLayout.showsStartAction(transit = false, hasRoute = true))
        assertFalse(PlannerLayout.showsStartAction(transit = true, hasRoute = true))
        assertFalse(PlannerLayout.showsStartAction(transit = false, hasRoute = false))
    }

    // ---------------------------------------------------------- loading and errors

    @Test
    fun theErrorStateOffersExactlyOneRecoveryAction() {
        fun action(
            loading: Boolean = false,
            hasRoute: Boolean = false,
            hasError: Boolean = true,
            denied: Boolean = false,
            systemOff: Boolean = false,
            needsStart: Boolean = false,
        ) = PlannerLayout.statusAction(loading, hasRoute, hasError, denied, systemOff, needsStart)

        assertEquals(PlannerLayout.StatusAction.NONE, action(loading = true))
        assertEquals(PlannerLayout.StatusAction.NONE, action(hasRoute = true))
        // Location off wins over a manual start and over retry.
        assertEquals(PlannerLayout.StatusAction.OPEN_SETTINGS, action(denied = true, needsStart = true))
        assertEquals(PlannerLayout.StatusAction.OPEN_SETTINGS, action(systemOff = true))
        // No usable origin: ask where to start from.
        assertEquals(PlannerLayout.StatusAction.SET_START, action(needsStart = true))
        // Any provider error can be retried, not only a hand-picked few strings.
        assertEquals(PlannerLayout.StatusAction.TRY_AGAIN, action(hasError = true))
        assertEquals(PlannerLayout.StatusAction.NONE, action(hasError = false))
    }

    // ------------------------------------------------- first-open layout contract

    @Test
    fun startIsFullyVisibleOnFirstOpenWithOneTwoAndThreeRoutes() {
        // Natural header heights as measured by the production sheet: modes + route cards + hints.
        val headers = mapOf(1 to 250f, 2 to 300f, 3 to 320f)
        for (width in listOf(320f, 375f, 390f, 393f, 430f)) {
            for (height in listOf(844f, 740f, 667f)) {
                for ((count, header) in headers) {
                    val peek = PlannerLayout.tripPeekDp(
                        transit = false, hasRoute = true, routeCount = count,
                        slow = false, closesBeforeArrival = false,
                    )
                    val detents = FirstOpenLayout.detents(
                        containerDp = height,
                        navInsetDp = navInset,
                        floatingMarginDp = floatingMargin,
                        topClearanceDp = 210f,
                        minimumDp = 112f,
                        layoutPeekDp = peek,
                        headerNaturalDp = header,
                        actionNaturalDp = actionFootprint,
                        hasFixedAction = true,
                    )
                    val bounds = FirstOpenLayout.ctaBounds(
                        containerWidthDp = width,
                        containerHeightDp = height,
                        panelContentHeightDp = detents.peek,
                        navInsetDp = navInset,
                        floatingMarginDp = floatingMargin,
                        headerNaturalDp = header,
                        actionHeightDp = actionFootprint,
                        actionBottomPaddingDp = 10f,
                        horizontalMarginDp = 16f,
                        topObstructionDp = 210f,
                    )
                    assertTrue(
                        bounds.fullyVisible,
                        "count=$count w=$width h=$height header=$header peek=${detents.peek} bounds=$bounds",
                    )
                    assertTrue(detents.minimum <= detents.peek && detents.peek <= detents.half && detents.half <= detents.full)
                    assertTrue(bounds.heightDp >= FirstOpenLayout.MIN_TAP_DP)
                    assertEquals(header + actionFootprint, bounds.bottomDp, 0.001f)
                }
            }
        }
    }

    @Test
    fun aShortScreenWithThreeRoutesReportsHonestlyInsteadOfClippingSilently() {
        // iPhone landscape: 390pt container, 210pt of endpoints card and chrome, a 320pt header
        // and the Start footprint cannot physically fit. PEEK clamps to the floating budget and
        // the bounds say the action is not fully visible rather than pretending it is.
        val height = 390f
        val header = 320f
        val peek = PlannerLayout.tripPeekDp(
            transit = false, hasRoute = true, routeCount = 3, slow = false, closesBeforeArrival = false,
        )
        val detents = FirstOpenLayout.detents(
            containerDp = height, navInsetDp = navInset, floatingMarginDp = floatingMargin,
            topClearanceDp = 210f, minimumDp = 112f, layoutPeekDp = peek,
            headerNaturalDp = header, actionNaturalDp = actionFootprint, hasFixedAction = true,
        )
        assertEquals(height - navInset - floatingMargin - 210f, detents.peek, 0.001f)
        val bounds = FirstOpenLayout.ctaBounds(
            containerWidthDp = 844f, containerHeightDp = height, panelContentHeightDp = detents.peek,
            navInsetDp = navInset, floatingMarginDp = floatingMargin, headerNaturalDp = header,
            actionHeightDp = actionFootprint, actionBottomPaddingDp = 10f,
            horizontalMarginDp = 16f, topObstructionDp = 210f,
        )
        assertFalse(bounds.fullyVisible)
        assertTrue(bounds.topClearanceDp >= 0f)
    }

    @Test
    fun loadingAndErrorNeverOwnTheFixedStartAction() {
        assertFalse(PlannerLayout.showsStartAction(transit = false, hasRoute = false))
        // The no-route PEEK is the floor the loading/error panel sits at; it still clears nav+margin.
        val peek = PlannerLayout.tripPeekDp(false, false, 0, false, false)
        val detents = FirstOpenLayout.detents(
            containerDp = 667f, navInsetDp = navInset, floatingMarginDp = floatingMargin,
            topClearanceDp = 210f, minimumDp = 112f, layoutPeekDp = peek,
            headerNaturalDp = 150f, actionNaturalDp = 0f, hasFixedAction = false,
        )
        assertEquals(300f, detents.peek)
        assertTrue(detents.peek <= detents.half && detents.half <= detents.full)
        val panel = FirstOpenLayout.panelHeightDp(detents.peek, navInset, floatingMargin, 667f)
        assertTrue(panel + floatingMargin <= 667f)
    }
}
