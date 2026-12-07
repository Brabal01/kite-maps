package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Regression for the native renderer's "same id + same point count" trap: a re-route or a shifted
 * active slice must produce a different revision even when the count is unchanged.
 */
class MapRevisionTests {
    private val a = LatLng(51.5000, -0.1200)
    private val b = LatLng(51.5020, -0.1150)
    private val c = LatLng(51.5040, -0.1100)
    private val d = LatLng(51.5050, -0.1050)

    @Test
    fun sameLineHasSameRevision() {
        assertEquals(Geo.revision(listOf(a, b, c)), Geo.revision(listOf(a, b, c)))
    }

    @Test
    fun sameEndpointsAndCountButDifferentMiddleHasDifferentRevision() {
        val straight = listOf(a, b, c)
        val detour = listOf(a, LatLng(51.5030, -0.1180), c)
        assertEquals(straight.size, detour.size)
        assertEquals(straight.first(), detour.first())
        assertEquals(straight.last(), detour.last())
        assertNotEquals(Geo.revision(straight), Geo.revision(detour))
    }

    @Test
    fun shiftedActiveSliceChangesRevision() {
        val route = listOf(a, b, c, d)
        val revision = Geo.revision(route)
        assertNotEquals(Geo.sliceRevision(revision, 10.0, 100.0), Geo.sliceRevision(revision, 20.0, 100.0))
        assertNotEquals(Geo.sliceRevision(revision, 0.0, 100.0), Geo.sliceRevision(revision, 0.0, 120.0))
        assertEquals(Geo.sliceRevision(revision, 10.0, 100.0), Geo.sliceRevision(revision, 10.0, 100.0))
    }
}
