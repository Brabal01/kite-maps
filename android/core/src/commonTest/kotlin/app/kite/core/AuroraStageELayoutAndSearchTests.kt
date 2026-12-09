package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Stage E: panel detents, compass smoothing, saved-pin scope and viewport search. */
class AuroraStageELayoutAndSearchTests {
    private val a = LatLng(49.5900, 17.2500)
    private val b = LatLng(49.5930, 17.2530)
    private val farAway = LatLng(49.9000, 17.9000)

    // 1. Four detents, but only the distinct ones on a short screen.

    @Test
    fun fourDetentsKeepMinimumCompactMediumAndExpanded() {
        val heights = listOf(96f, 240f, 420f, 760f)
        assertEquals(listOf(0, 1, 2, 3), PanelDetents.distinctIndices(heights))
        assertEquals(2, PanelDetents.nearestIndex(heights, 400f))
        assertEquals(3, PanelDetents.nearestIndex(heights, 900f))
    }

    @Test
    fun aShortScreenDropsDetentsThatWouldLookAlmostTheSame() {
        val short = listOf(96f, 118f, 136f, 158f)
        val kept = PanelDetents.distinctIndices(short)
        assertTrue(kept.size < 4)
        assertTrue(kept.first() == 0)
        assertTrue(kept.last() == 3, "the expanded state must survive")
        for (i in 1 until kept.size) {
            assertTrue(short[kept[i]] - short[kept[i - 1]] >= 24f)
        }
    }

    // 2. Compass: 359 -> 1 takes the short arc, poor accuracy dims rather than spins.

    @Test
    fun compassSmoothingTakesTheShortArcAcrossNorth() {
        assertEquals(2.0, shortestHeadingDelta(359.0, 1.0), 0.0001)
        assertEquals(-2.0, shortestHeadingDelta(1.0, 359.0), 0.0001)
        val smoother = HeadingSmoother(blend = 0.5)
        assertEquals(359.0, smoother.push(359.0, 5.0, 1_000L)!!.degrees, 0.0001)
        val next = smoother.push(1.0, 5.0, 1_100L)!!
        assertEquals(0.0, next.degrees, 0.0001)
        assertTrue(minOf(next.degrees, 360.0 - next.degrees) < 10.0, "must cross north, not jump to 180")
        assertEquals(1f, next.opacity, 0.0001f)
    }

    @Test
    fun poorCompassQualityHidesTheConeButKeepsTheLastDirection() {
        val smoother = HeadingSmoother()
        smoother.push(45.0, 6.0, 1_000L)
        val rough = smoother.push(200.0, 40.0, 1_100L)!!
        assertFalse(rough.usable)
        assertEquals(0f, rough.opacity, 0.0001f)
        assertEquals(45.0, rough.degrees, 0.0001, "a bad reading must not spin the cone")
        assertEquals(90.0, headingOnMap(90.0, 0.0), 0.0001)
        assertEquals(0.0, headingOnMap(90.0, 90.0), 0.0001)
        assertEquals(350.0, headingOnMap(80.0, 90.0), 0.0001)
    }

    // 3. Saved pins: priority, one POI once, viewport before the cap.

    private fun place(id: String, name: String, at: LatLng) = Place(id, name, at, source = "test")

    @Test
    fun savedPinsKeepHomeWorkThenSavedAndDeduplicateTheSamePlace() {
        val home = place("home", "Home", a)
        val duplicateHome = place("saved-home", "Home", a)
        val work = place("work", "Work", b)
        val cafe = place("cafe", "Cafe", LatLng(49.5910, 17.2510))
        val pins = SavedPins.collect(home, work, null, listOf(duplicateHome, cafe), selected = null)
        assertEquals(listOf("home", "work", "cafe"), pins.map { it.place.id })
        assertEquals("mine-home", pins[0].kind)
        assertEquals("mine-saved", pins[2].kind)
    }

    @Test
    fun theSelectedPlaceIsNotDrawnTwiceAsASavedPin() {
        val home = place("home", "Home", a)
        val pins = SavedPins.collect(home, null, null, listOf(home), selected = home)
        assertTrue(pins.isEmpty())
    }

    @Test
    fun viewportFilterRunsBeforeTheCapSoNearbySavedPlacesSurvive() {
        val saved = (0 until 300).map { place("saved-$it", "Saved $it", farAway) } +
            place("near", "Near", a)
        val pins = SavedPins.collect(null, null, null, saved, selected = null)
        val shown = SavedPins.visible(pins, PinBounds(49.6010, 17.2610, 49.5800, 17.2400), limit = 20)
        assertEquals(listOf("near"), shown.map { it.place.id })
    }

    // 4. Search here appears after a real pan or zoom, never after a tiny move.

    @Test
    fun searchHereNeedsAMeaningfulPanOrZoom() {
        assertFalse(SearchViewport.shouldOffer(a, 2_000.0, a, 2_000.0))
        assertTrue(SearchViewport.shouldOffer(a, 2_000.0, farAway, 2_000.0))
        assertTrue(SearchViewport.shouldOffer(a, 2_000.0, a, 500.0), "zooming into a new area is a new search")
        assertTrue(SearchViewport.shouldOffer(a, 2_000.0, a, 8_000.0), "zooming out is a new search")
    }

    @Test
    fun searchOnlyDimsDistractionsOutsideActiveNavigation() {
        assertTrue(SearchViewport.hidesDistractions(searchActive = true, navigating = false))
        assertFalse(SearchViewport.hidesDistractions(searchActive = true, navigating = true))
        assertFalse(SearchViewport.hidesDistractions(searchActive = false, navigating = false))
    }

    @Test
    fun anOlderSearchAnswerIsNotCurrentAfterANewerQuery() {
        val requests = LatestRequest()
        val old = requests.begin()
        assertTrue(requests.isCurrent(old))
        val new = requests.begin()
        assertFalse(requests.isCurrent(old))
        assertTrue(requests.isCurrent(new))
        requests.cancel()
        assertFalse(requests.isCurrent(new))
    }

    @Test
    fun photoSixPreviewClearsLabelsWrapsTextAndFreesTheBottomCluster() {
        assertEquals("", PreviewLayout.destinationLabel("Dropped pin", previewing = true),
            "the selected/destination label is suppressed while previewing, so only Instruction preview remains")
        assertEquals("Dropped pin", PreviewLayout.destinationLabel("Dropped pin", previewing = false))
        assertTrue(PreviewLayout.HEADER_MAX_LINES >= 2)
        assertTrue(PreviewLayout.INSTRUCTION_MAX_LINES >= 3, "arrival and long maneuver names need room to wrap")
        assertTrue(PreviewLayout.MIN_TOUCH_TARGET_DP >= 44)
        assertFalse(PreviewLayout.speedBadgeVisible(following = false),
            "the back-to-guidance pill owns the bottom-left while previewing")
        assertFalse(PreviewLayout.sideRailVisible(following = false),
            "3D/voice controls stand down while the map is being reviewed")
        assertTrue(PreviewLayout.speedBadgeVisible(following = true))
        assertTrue(PreviewLayout.sideRailVisible(following = true))
    }

    @Test
    fun emptyLoadingAndConcurrentNavigationStatesStayLocalAndOrdered() {
        assertEquals(SheetRevealPhase.MINIMUM, SheetReveal.phase(96f, 96f, 240f, 760f))
        assertFalse(SheetReveal.showsBody(96f, 96f), "an empty/loading panel keeps its handle only")
        assertEquals(SheetRevealPhase.MEDIUM, SheetReveal.phase(400f, 96f, 240f, 760f))
        assertTrue(SheetReveal.showsBody(140f, 96f), "loaded content reveals only after real room exists")

        val requests = LatestRequest()
        val first = requests.begin()
        val second = requests.begin()
        assertFalse(requests.isCurrent(first), "a newer navigation/snapshot request owns the answer")
        assertTrue(requests.isCurrent(second))
        requests.cancel()
        assertFalse(requests.isCurrent(second), "closing the panel invalidates a late answer")
    }
}
