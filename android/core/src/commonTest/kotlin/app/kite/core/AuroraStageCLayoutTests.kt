package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Stage C measured-layout seams: the numbers the shared UI consumes for the
 * puck anchor, collapsed trip card, lane strip and guidance controls lift.
 * Heights/widths here are the same values the composables read.
 */
class AuroraStageCLayoutTests {

    @Test
    fun puckAnchorStaysClearOfTheMeasuredHeader() {
        // Header stack 200dp on an 844dp screen with the sheet expanded (480dp
        // cover): the puck's whole visual box (centre ±38dp) sits below the
        // header and above the panel instead of sliding under the alerts.
        val header = 200f
        val anchor = NavHudLayout.anchor(
            heightDp = 844f, bottomInsetDp = 480f, headerHeightDp = header,
        )
        assertTrue(
            anchor.centerY - NavHudLayout.PUCK_HALF_DP >= header,
            "puck top ${anchor.centerY - NavHudLayout.PUCK_HALF_DP} must clear header $header",
        )
        assertTrue(
            anchor.centerY + NavHudLayout.PUCK_HALF_DP <= 844f - 480f,
            "puck bottom must stay above the panel",
        )
        // Physically impossible fit (340dp header + 76dp puck > 364dp free space):
        // the panel-safe fallback wins — puck rests just above the panel, never
        // inverted or off-screen. The alert stack yields on short screens instead.
        val impossible = NavHudLayout.anchor(
            heightDp = 844f, bottomInsetDp = 480f, headerHeightDp = 340f,
        )
        assertEquals(844f - 480f - NavHudLayout.PUCK_HALF_DP - NavHudLayout.PANEL_CLEARANCE_DP, impossible.centerY, 0.001f)
        // Default (no header measured) keeps the legacy reserve exactly.
        val legacy = NavHudLayout.anchor(heightDp = 844f, bottomInsetDp = 480f)
        assertEquals(
            NavHudLayout.anchor(heightDp = 844f, bottomInsetDp = 480f, headerHeightDp = 0f).centerY,
            legacy.centerY, 0.001f,
        )
        // A header taller than the free viewport cannot invert the anchor.
        val squeezed = NavHudLayout.anchor(heightDp = 600f, bottomInsetDp = 300f, headerHeightDp = 400f)
        assertTrue(squeezed.centerY in 0f..300f, "anchor stays inside the free viewport: ${squeezed.centerY}")
    }

    @Test
    fun arrivalColumnBudgetProtectsTheDurationColumn() {
        // 320dp compact: text budget 180dp; arrival gets at most 42% so the
        // weighted duration column always keeps the majority.
        assertEquals(180f, NavHudLayout.TripPanelLayout.textWidthDp(320f), 0.001f)
        val arrival = NavHudLayout.TripPanelLayout.arrivalMaxWidthDp(320f)
        assertEquals(75.6f, arrival, 0.001f)
        assertTrue(
            NavHudLayout.TripPanelLayout.textWidthDp(320f) - arrival >= 100f,
            "duration column keeps >=100dp at compact width",
        )
        assertEquals(105f, NavHudLayout.TripPanelLayout.arrivalMaxWidthDp(390f), 0.001f)
        assertTrue(NavHudLayout.TripPanelLayout.arrivalMaxWidthDp(200f) >= 56f, "floor keeps the arrival readable")
    }

    @Test
    fun controlsLiftClearsTheMeasuredWazeCard() {
        assertEquals(120f, NavHudLayout.controlsLiftDp(120f, 0f), 0.001f)
        // Measured card 95dp + 12dp gap clears it exactly; no card, no lift.
        assertEquals(227f, NavHudLayout.controlsLiftDp(120f, 95f), 0.001f)
        assertEquals(262f, NavHudLayout.controlsLiftDp(120f, 130f), 0.001f)
    }

    @Test
    fun laneStripShrinksToFitInsteadOfOverflowing() {
        // 320dp screen: 296dp available, lane bar reserves 72% for the strip when
        // advice text shares the row: 213dp budget.
        assertEquals(44f, LaneHudLayout.laneWidthDp(4, 213f), 0.001f)
        val six = LaneHudLayout.laneWidthDp(6, 213f)
        assertTrue(six < 44f, "6 lanes shrink below the 44dp tier at compact width: $six")
        assertTrue(LaneHudLayout.stripWidthDp(6, 213f) <= 213f + 0.001f)
        val eight = LaneHudLayout.laneWidthDp(8, 296f)
        assertEquals(32.625f, eight, 0.001f)
        assertTrue(LaneHudLayout.stripWidthDp(8, 296f) <= 296f + 0.001f)
        // Never below the readable floor, and the tier caps wide screens.
        assertEquals(LaneHudLayout.MIN_LANE_DP, LaneHudLayout.laneWidthDp(12, 200f), 0.001f)
        assertEquals(44f, LaneHudLayout.laneWidthDp(3, 1000f), 0.001f)
        assertEquals(44f, LaneHudLayout.laneWidthDp(0, 1000f), 0.001f)
    }
}
