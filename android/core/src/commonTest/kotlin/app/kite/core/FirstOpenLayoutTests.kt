package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * First-open sheet layout: the ENTIRE primary action must be inside the unobscured panel on
 * the first settled frame — across widths, compact/landscape heights, Dynamic Type scales,
 * the async loading -> loaded transition and panel-context switches. These tests drive the
 * same [FirstOpenLayout] calculation the production sheets render from; a clamped (measured
 * after clipping) header height is included as the known-bad "before" case.
 */
class FirstOpenLayoutTests {

    private val widths = listOf(320f, 375f, 390f, 393f, 430f)
    private val navInset = 34f
    private val floatingMargin = 8f
    private val actionBottomPadding = 10f

    private fun detents(
        containerHeight: Float,
        headerNatural: Float,
        actionNatural: Float = 66f,
        hasFixedAction: Boolean = true,
        layoutPeek: Float = 264f,
        minimum: Float = 112f,
        topClearance: Float = 0f,
    ) = FirstOpenLayout.detents(
        containerDp = containerHeight,
        navInsetDp = navInset,
        floatingMarginDp = floatingMargin,
        topClearanceDp = topClearance,
        minimumDp = minimum,
        layoutPeekDp = layoutPeek,
        headerNaturalDp = headerNatural,
        actionNaturalDp = actionNatural,
        hasFixedAction = hasFixedAction,
    )

    private fun cta(
        width: Float,
        containerHeight: Float,
        panelContent: Float,
        headerNatural: Float,
        actionHeight: Float = 66f,
        topObstruction: Float = 0f,
    ) = FirstOpenLayout.ctaBounds(
        containerWidthDp = width,
        containerHeightDp = containerHeight,
        panelContentHeightDp = panelContent,
        navInsetDp = navInset,
        floatingMarginDp = floatingMargin,
        headerNaturalDp = headerNatural,
        actionHeightDp = actionHeight,
        actionBottomPaddingDp = actionBottomPadding,
        horizontalMarginDp = 16f,
        topObstructionDp = topObstruction,
    )

    @Test
    fun halfNeverBelowPeekAndDetentsStayMonotonic() {
        // Tall header (large Dynamic Type / two route cards) pushes PEEK past 46% of the
        // container: HALF must follow PEEK up, never sit below it and clip the header.
        for (height in listOf(844f, 740f, 568f, 390f)) {
            for (header in listOf(180f, 320f, 460f)) {
                val d = detents(containerHeight = height, headerNatural = header)
                assertTrue(d.minimum <= d.peek, "min<=peek h=$height header=$header $d")
                assertTrue(d.peek <= d.half, "peek<=half h=$height header=$header $d")
                assertTrue(d.half <= d.full, "half<=full h=$height header=$header $d")
                assertEquals(maxOf(d.peek, header + 66f).coerceAtMost(d.full), d.peek,
                    "peek is the natural header+action when that exceeds the layout floor h=$height header=$header")
            }
        }
        // Even with NO fixed action, HALF must not clip a tall natural header.
        val noAction = detents(containerHeight = 740f, headerNatural = 400f, hasFixedAction = false, layoutPeek = 230f)
        assertTrue(noAction.half >= 400f, "half >= natural header without fixed action: $noAction")
    }

    @Test
    fun primaryActionFullyVisibleOnFirstOpenAtEveryWidthAndHeight() {
        val header = 300f // grabber + endpoints/modes + two route cards, at 1.0x
        for (width in widths) {
            for (height in listOf(844f, 740f, 667f, 568f)) {
                val d = detents(containerHeight = height, headerNatural = header)
                val bounds = cta(width, height, d.peek, header)
                assertTrue(bounds.fullyVisible, "w=$width h=$height bounds=$bounds detents=$d")
                assertTrue(bounds.heightDp >= 44f)
                assertTrue(bounds.bottomDp <= d.peek + 0.001f, "entire action inside panel: $bounds")
                assertTrue(bounds.bottomClearanceDp >= navInset + floatingMargin,
                    "action bottom clears safe area + floating margin: $bounds")
                assertTrue(bounds.widthDp > 0f)
            }
        }
    }

    @Test
    fun landscapeCompactHeightStillFitsOrHonestlyReports() {
        // iPhone landscape: ~390pt tall. Header 300 + action 66 = 366 must fit the budget
        // (390 - 34 nav - 8 margin = 348 content): it cannot, and the bounds must say so
        // instead of pretending — peek is clamped to full and fullyVisible is false.
        val d = detents(containerHeight = 390f, headerNatural = 300f)
        assertTrue(d.peek <= d.full)
        val bounds = cta(844f, 390f, d.peek, 300f)
        assertFalse(bounds.fullyVisible, "366dp of content in a 348dp budget must not claim visible: $bounds")
        // A header that does fit landscape (e.g. compact card) is fully visible there too.
        val small = detents(containerHeight = 390f, headerNatural = 220f)
        assertTrue(cta(844f, 390f, small.peek, 220f).fullyVisible)
    }

    @Test
    fun dynamicTypeScalesHeaderIntoPeek() {
        val baseHeader = 200f
        val baseAction = 66f
        for (scale in listOf(1.0f, 1.3f, 1.6f, 2.0f)) {
            val header = baseHeader * scale
            val action = baseAction * scale.coerceAtMost(1.3f) // button grows less than text rows
            val d = detents(containerHeight = 844f, headerNatural = header, actionNatural = action)
            val bounds = cta(390f, 844f, d.peek, header, actionHeight = action)
            assertTrue(bounds.fullyVisible, "scale=$scale header=$header bounds=$bounds detents=$d")
            assertTrue(d.half >= d.peek)
        }
    }

    @Test
    fun asyncLoadingToLoadedTransitionRecomputesPeek() {
        // Loading: header is just the endpoints card (~170dp). Loaded: two route cards and a
        // closing warning arrive WITHOUT any user drag; the settled PEEK must grow to fit.
        val height = 844f
        val loading = detents(containerHeight = height, headerNatural = 170f)
        val loadingBounds = cta(390f, height, loading.peek, 170f)
        assertTrue(loadingBounds.fullyVisible, "loading state itself fits: $loadingBounds")

        val loadedHeader = 320f
        val loaded = detents(containerHeight = height, headerNatural = loadedHeader)
        assertTrue(loaded.peek > loading.peek, "peek grows on async load: $loading -> $loaded")
        val loadedBounds = cta(390f, height, loaded.peek, loadedHeader)
        assertTrue(loadedBounds.fullyVisible, "loaded CTA fully visible without a swipe: $loadedBounds")
        assertEquals(loadedHeader + 66f, loadedBounds.bottomDp)
    }

    @Test
    fun clampedMeasurementIsTheKnownBadBeforeCase() {
        // The original bug: the header was measured AFTER the panel clamped it, so a thin
        // strip stood in for the action and PEEK locked in too short. Reproduce that input:
        // panel stuck at the 264dp layout floor while the natural header needs 320+66.
        val height = 844f
        val naturalHeader = 320f
        val before = cta(390f, height, panelContent = 264f, headerNatural = naturalHeader)
        assertFalse(before.fullyVisible, "clamped peek clips the action: $before")
        assertTrue(before.bottomDp > 264f, "action bottom is below the clamped panel: $before")

        // After the fix the natural (unclamped) measurement drives PEEK.
        val d = detents(containerHeight = height, headerNatural = naturalHeader)
        val after = cta(390f, height, d.peek, naturalHeader)
        assertTrue(after.fullyVisible, "natural measurement fixes first open: $after")
    }

    @Test
    fun siblingOverlayObscuringPanelTopIsReported() {
        // Endpoints card + status chrome occupy the top ~210dp; a PEEK panel whose top slides
        // above that reports the action as obscured even if it fits inside the panel itself.
        val d = detents(containerHeight = 568f, headerNatural = 300f)
        val clear = cta(320f, 568f, d.peek, 300f, topObstruction = 0f)
        assertTrue(clear.fullyVisible, "no obstruction: $clear")
        val obscured = cta(320f, 568f, d.peek, 300f, topObstruction = 400f)
        assertFalse(obscured.fullyVisible, "panel top under sibling overlay: $obscured")
        assertTrue(obscured.topClearanceDp < 0f)
    }

    @Test
    fun floatingMarginAndNavInsetNeverOverflowContainer() {
        for (height in listOf(844f, 568f, 390f, 320f)) {
            val d = detents(containerHeight = height, headerNatural = 260f)
            for (content in listOf(d.minimum, d.peek, d.half, d.full)) {
                val panel = FirstOpenLayout.panelHeightDp(content, navInset, floatingMargin, height)
                assertTrue(panel + floatingMargin <= height + 0.001f,
                    "footprint fits container h=$height content=$content panel=$panel")
                assertTrue(panel <= content + navInset + 0.001f)
            }
        }
        // FULL with zero floating margin may use the whole container minus the safe area.
        val fullPanel = FirstOpenLayout.panelHeightDp(700f, navInset, 0f, 844f)
        assertEquals(734f, fullPanel)
    }

    @Test
    fun panelSwitchResetsStaleStateButSameContextRestores() {
        assertTrue(FirstOpenLayout.shouldResetPanelState("results", "place:42"))
        assertTrue(FirstOpenLayout.shouldResetPanelState("place:42", "place:43"))
        assertTrue(FirstOpenLayout.shouldResetPanelState("directions", "results"))
        // Same context revisited (e.g. Results list): intentional restoration is preserved.
        assertFalse(FirstOpenLayout.shouldResetPanelState("results", "results"))
        assertFalse(FirstOpenLayout.shouldResetPanelState(null, "results"))
        assertFalse(FirstOpenLayout.shouldResetPanelState("results", ""))
    }

    @Test
    fun compactSheetHeightComesFromMeasuredRows() {
        // grabber 30 + header 44 + ONE spacedBy(8) gap + compact row 40 + bottom padding 12.
        val compact = FirstOpenLayout.compactHeaderHeightDp(
            grabberDp = 30f, headerNaturalDp = 44f, compactRowDp = 40f,
            spacingDp = 8f, bottomPaddingDp = 12f,
        )
        assertEquals(134f, compact)
        // The old fixed 112dp collapsed height was smaller than its own content (134dp):
        // the Start/hint row was clipped on first open. Measured rows cannot regress below it.
        assertTrue(compact > 112f)
        val bigType = FirstOpenLayout.compactHeaderHeightDp(30f, 44f, 68f, 8f, 12f)
        assertEquals(162f, bigType)
        assertTrue(bigType > compact, "two-line Dynamic Type compact row grows the sheet: $bigType")
    }

    @Test
    fun actionNaturalHeightIncludesBottomPaddingFootprint() {
        // Carbon review pin: the production measurer sits OUTSIDE the action's padding, so
        // actionNaturalDp is the full footprint — GoButton 56dp + 10dp bottom padding = 66dp.
        // Measuring inside the padding (56dp) made peek and the header scroll reservation
        // 10dp too short, clipping the button's bottom edge on first open.
        val button = 56f
        val bottomPadding = 10f
        val footprint = button + bottomPadding
        val header = 200f
        val d = detents(containerHeight = 844f, headerNatural = header, actionNatural = footprint, layoutPeek = 200f)
        assertEquals(header + footprint, d.peek, "peek includes the action's bottom padding")
        val shortByPadding = detents(containerHeight = 844f, headerNatural = header, actionNatural = button, layoutPeek = 200f)
        assertEquals(d.peek - bottomPadding, shortByPadding.peek,
            "measuring inside the padding loses exactly the bottom padding")
        val bounds = cta(390f, 844f, d.peek, header, actionHeight = footprint)
        assertTrue(bounds.fullyVisible, "full footprint fits at peek: $bounds")
        assertEquals(header + footprint, bounds.bottomDp)
    }

    @Test
    fun floatingPeekAndHalfNeverSlideUnderTopClearance() {
        // DirectionsOverlay: floating PEEK/HALF render their 8dp margin OUTSIDE the panel, so
        // with a top clearance (the endpoints card) they must stop floatingMargin short of
        // FULL — on compact/landscape/large-text heights even when content exceeds the budget.
        val topClearance = 210f
        for (height in listOf(844f, 667f, 568f, 390f)) {
            for (header in listOf(300f, 500f, 700f)) {
                val d = detents(containerHeight = height, headerNatural = header, topClearance = topClearance)
                val floatingMax = height - navInset - floatingMargin - topClearance
                assertTrue(d.peek <= maxOf(112f, floatingMax) + 0.001f,
                    "peek capped at floating budget h=$height header=$header peek=${d.peek} cap=$floatingMax $d")
                assertTrue(d.half <= d.full + 0.001f)
                assertTrue(d.peek <= d.half && d.half <= d.full, "monotonic h=$height header=$header $d")
                val bounds = cta(390f, height, d.peek, header, topObstruction = topClearance)
                assertTrue(bounds.topClearanceDp >= 0f,
                    "panel top must not slide under the endpoints card h=$height header=$header bounds=$bounds detents=$d")
                // FULL is not floating: it may use the whole top-clearance budget.
                assertEquals(height - navInset - topClearance, d.full.coerceAtMost(height - navInset - topClearance))
            }
        }
    }

    @Test
    fun below44PtActionNeverClaimsVisible() {
        val d = detents(containerHeight = 844f, headerNatural = 260f)
        val thin = cta(390f, 844f, d.peek, 260f, actionHeight = 20f)
        assertFalse(thin.fullyVisible, "a 20dp strip is not a tappable action: $thin")
    }
}
