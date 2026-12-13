package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class KitePresentationTests {
    @Test
    fun navigationActionsRespectAvailableWidthAndLargerText() {
        val layout = NavHudLayout.TripPanelLayout
        assertTrue(layout.quickControls(381f, 1f))
        assertFalse(layout.quickControls(363f, 1f))
        assertFalse(layout.quickControls(381f, 1.2f))
        assertFalse(layout.quickControls(800f, 1.7f))
        assertEquals(2, layout.actionColumns(350f, 1f))
        assertEquals(1, layout.actionColumns(300f, 1f))
        assertEquals(1, layout.actionColumns(350f, 1.5f))
    }

    private fun ride(mode: String, id: String, destination: String, time: Long) =
        Transitous.Departure("12", mode, null, null, destination, time, null, tripId = id)

    @Test
    fun lineSelectionKeepsBothDirectionsAndTheExactService() {
        val north = ride("BUS", "a", "North", 100)
        val tram = ride("TRAM", "b", "East", 150)
        val south = ride("BUS", "c", "South", 200).copy(cancelled = true)
        val board = StopDepartures(listOf(north, tram, south), DepartureLine(TransitLeg.Vehicle.BUS, "12"))
        assertEquals(2, board.lines.size)
        assertEquals(listOf(north, south), board.rows)
        assertSame(south, board.rows.last())
        val refresh = StopDepartures(listOf(tram), board.selected)
        assertNull(refresh.selected)
        assertEquals(listOf(tram), refresh.rows)
    }
}
