package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Stage C: same count and same first light, but a different second light, must not compare equal. */
class SignalTests {
    @Test
    fun aChangedSecondLightChangesTheSetIdentity() {
        val first = listOf(LatLng(49.5930, 17.2510), LatLng(49.5940, 17.2510), LatLng(49.5950, 17.2510))
        val second = listOf(first[0], LatLng(49.5942, 17.2510), first[2])
        assertNotEquals(RouteSignals.revision(first), RouteSignals.revision(second))
        val idsBefore = first.map(RouteSignals::id).toSet()
        val idsAfter = second.map(RouteSignals::id).toSet()
        assertTrue(idsBefore != idsAfter)
        assertEquals(RouteSignals.id(first[0]), RouteSignals.id(second[0]))
    }

    @Test
    fun anUnchangedSetKeepsEveryIdAndRevision() {
        val a = listOf(LatLng(49.5930, 17.2510), LatLng(49.5940, 17.2510))
        val b = a.map { LatLng(it.lat, it.lng) }
        assertTrue(RouteSignals.revision(a) == RouteSignals.revision(b))
        assertTrue(a.map(RouteSignals::id) == b.map(RouteSignals::id))
    }
}
