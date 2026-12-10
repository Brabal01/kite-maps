package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Stage E: the expandable banner list and the collapsed-card alignment seam. */
class AuroraStageEUpcomingStepsTests {
    private val a = LatLng(49.5900, 17.2500)
    private val b = LatLng(49.5930, 17.2550)
    private val c = LatLng(49.5960, 17.2600)
    private val d = LatLng(49.6000, 17.2650)

    private fun maneuver(
        line: List<LatLng>,
        type: ManeuverType,
        along: Double,
        silent: Boolean = false,
        leavesRoundabout: Boolean = false,
    ) = Maneuver(
        type = type,
        instruction = type.name,
        location = RouteGeometry.pointAt(line, along),
        alongMeters = along,
        distanceMeters = 0.0,
        silent = silent,
        leavesRoundabout = leavesRoundabout,
    )

    @Test
    fun expandedListSkipsNonInstructionsAndRefreshesFromTheNewPrimary() {
        val line = listOf(a, b, c, d)
        val route = Route(
            mode = TravelMode.DRIVE,
            polyline = line,
            distanceMeters = Geo.length(line),
            typicalSeconds = 500.0,
            trafficSeconds = null,
            summary = null,
            maneuvers = mutableListOf(
                maneuver(line, ManeuverType.DEPART, 0.0),
                maneuver(line, ManeuverType.TURN_LEFT, 100.0),
                maneuver(line, ManeuverType.STRAIGHT, 150.0, silent = true),
                maneuver(line, ManeuverType.TURN_RIGHT, 250.0),
                maneuver(line, ManeuverType.ROUNDABOUT, 300.0, leavesRoundabout = true),
                maneuver(line, ManeuverType.ARRIVE, 500.0),
            ),
            source = "test",
        )
        val before = UpcomingSteps.after(route, primaryIndex = 1, alongMeters = 120.0)
        assertEquals(listOf(3, 5), before.map { it.index })
        assertEquals(130.0, before[0].distanceMeters, 0.001)
        assertEquals(380.0, before[1].distanceMeters, 0.001)

        // Once the right turn is primary, it is not repeated in the list below it.
        val after = UpcomingSteps.after(route, primaryIndex = 3, alongMeters = 260.0)
        assertEquals(listOf(5), after.map { it.index })
        assertEquals(240.0, after[0].distanceMeters, 0.001)
        assertEquals(1, UpcomingSteps.after(route, primaryIndex = 1, alongMeters = 120.0, maxRows = 1).size)
    }

    @Test
    fun anUnknownExitOrUnverifiedLayoutNeverDrawsAFirstExitDiagram() {
        val line = listOf(a, b, c)
        val shape = RoundaboutShape(
            exits = listOf(180.0, 270.0, 0.0), taken = 1,
            clockwise = true, complete = true,
        )
        val base = maneuver(line, ManeuverType.ROUNDABOUT, 120.0)
        assertFalse(UpcomingSteps.verifiedRoundabout(base))
        assertFalse(UpcomingSteps.verifiedRoundabout(base.copy(roundabout = shape, exit = null)))
        assertFalse(UpcomingSteps.verifiedRoundabout(base.copy(roundabout = null, exit = 2)))
        assertTrue(UpcomingSteps.verifiedRoundabout(base.copy(roundabout = shape, exit = 2)))
    }

    @Test
    fun collapsedCardSeamCentresTheIconAndFitsIphone14LargeTextAndSafeArea() {
        for (scale in listOf(1.0f, 1.3f, 1.6f, 2.0f)) {
            val row = NavHudLayout.TripPanelLayout.rowDp(scale)
            assertEquals(row / 2f, NavHudLayout.TripPanelLayout.iconCenterDp(scale), 0.001f)
            assertTrue(NavHudLayout.TripPanelLayout.iconBoxTopDp(scale) >= 0f)
            assertTrue(row >= NavHudLayout.TripPanelLayout.MIN_TOUCH_TARGET_DP)
        }
        // iPhone 14 logical width, after the real row padding, icon, three gaps and chevron.
        assertEquals(250f, NavHudLayout.TripPanelLayout.textWidthDp(390f), 0.001f)
        assertEquals(180f, NavHudLayout.TripPanelLayout.textWidthDp(320f), 0.001f)
        assertEquals(84f, NavHudLayout.TripPanelLayout.collapsedSheetDp(1f), 0.001f)
        assertEquals(
            124f,
            NavHudLayout.bottomInsetDp(NavHudLayout.TripPanelLayout.collapsedSheetDp(1f), navigationBarDp = 34f),
            0.001f,
        )
    }
}
