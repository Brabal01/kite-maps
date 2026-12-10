package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** C.1: Apple's localized step text and geometry keep their own order and meaning. */
class AuroraStageC1AppleInstructionTests {
    private fun ll(lat: Double, lng: Double) = LatLng(lat, lng)

    private fun moment(type: ManeuverType, text: String, at: LatLng, along: Double) =
        Maneuver(type, text, at, along, 20.0)

    @Test
    fun providerTextWinsAndUnrecognizedGeometryIsOnlyUsedWhenUnambiguous() {
        assertEquals(
            ManeuverType.TURN_RIGHT,
            AppleStepInstruction.maneuverType("Turn right onto Main Street", 0.0, 90.0, geometryConfident = false),
        )
        assertEquals(
            ManeuverType.TURN_LEFT,
            AppleStepInstruction.maneuverType("Odbočte vlevo", 0.0, 270.0, geometryConfident = false),
        )
        assertEquals(
            ManeuverType.ROUNDABOUT,
            AppleStepInstruction.maneuverType("At the roundabout, take the 2nd exit", 0.0, 90.0, false),
        )
        assertEquals(2, AppleStepInstruction.exitNumber("At the roundabout, take the 2nd exit"))
        assertEquals(2, AppleStepInstruction.exitNumber("Take the second exit onto the ring road"))
        assertEquals(2, AppleStepInstruction.exitNumber("Na kruhovém objezdu použijte 2. výjezd"))
        assertEquals(3, AppleStepInstruction.exitNumber("použijte třetí výjezd"))
        assertEquals(null, AppleStepInstruction.exitNumber("Turn right onto 2nd Exit Road"))

        assertEquals(ManeuverType.UNKNOWN,
            AppleStepInstruction.maneuverType("Bitte links abbiegen", 0.0, 90.0, geometryConfident = false),
            "an unrecognized provider language is not guessed from one geometry window")
        assertEquals(ManeuverType.TURN_RIGHT,
            AppleStepInstruction.maneuverType("Weiter", 0.0, 90.0, geometryConfident = true))
        assertEquals(ManeuverType.UNKNOWN,
            AppleStepInstruction.maneuverType("Weiter", 0.0, 90.0, geometryConfident = false))
    }

    @Test
    fun destinationWordsDoNotOverrideTheActionOrTheRealArrival() {
        assertEquals(ManeuverType.TURN_LEFT,
            AppleStepInstruction.maneuverType("Turn left toward your destination", 0.0, 90.0, false))
        assertEquals(ManeuverType.TURN_RIGHT,
            AppleStepInstruction.maneuverType("Turn right onto Destination Road", 0.0, 270.0, false))
        assertEquals(ManeuverType.TURN_LEFT,
            AppleStepInstruction.maneuverType("Odbočte vlevo na Cílovou", 0.0, 90.0, false))
        assertEquals(ManeuverType.TURN_RIGHT,
            AppleStepInstruction.maneuverType("Odbočte vpravo směrem k cíli", 0.0, 270.0, false))
        assertEquals(ManeuverType.TURN_RIGHT,
            AppleStepInstruction.maneuverType("Turn right onto Left Lane", 0.0, 270.0, false),
            "a street name must not invert the turn")
        assertEquals(ManeuverType.TURN_LEFT,
            AppleStepInstruction.maneuverType("Turn left onto Right Street", 0.0, 90.0, false))
        assertEquals(ManeuverType.STRAIGHT,
            AppleStepInstruction.maneuverType("Continue to your destination", 0.0, 90.0, false))
        assertEquals(ManeuverType.ARRIVE,
            AppleStepInstruction.maneuverType("Arrive at your destination", 0.0, 90.0, false))
        assertEquals(ManeuverType.ARRIVE,
            AppleStepInstruction.maneuverType("Your destination is on the right", 0.0, 90.0, false))
        assertEquals(ManeuverType.ARRIVE,
            AppleStepInstruction.maneuverType("Dorazili jste do cíle", 0.0, 90.0, false))
        assertEquals(ManeuverType.TURN_RIGHT,
            AppleStepInstruction.maneuverType("Turn right at Destination Road", 0.0, 90.0, false))
    }

    @Test
    fun orderedAnchoringKeepsALaterStepOffAnEarlierLoopPass() {
        val route = listOf(
            ll(49.5900, 17.2500),
            ll(49.6000, 17.2500),
            ll(49.6000, 17.2600),
            ll(49.5900, 17.2600),
            ll(49.5900, 17.2500), // comes back to the start: the same coordinate already exists at 0
            ll(49.5800, 17.2500),
        )
        val cum = Geo.cumulative(route)
        val stepOnLaterPass = listOf(route[4])
        val global = AppleStepInstruction.anchorAlong(stepOnLaterPass, route, cum)
        val ordered = AppleStepInstruction.anchorAlong(stepOnLaterPass, route, cum, fromMeters = cum[3])
        assertTrue(global != null && global < 10.0, "global projection can choose the first pass")
        assertTrue(ordered != null && ordered > cum[3], "ordered search stays on the later pass")
        assertEquals(cum[4], ordered, 1.0)
    }

    @Test
    fun nearArrivalAndUnknownExitPhrasesDoNotFabricateAnExit() {
        assertEquals(ManeuverType.ARRIVE,
            AppleStepInstruction.maneuverType("You have arrived", null, null, false))
        assertEquals(ManeuverType.ARRIVE,
            AppleStepInstruction.maneuverType("Dorazili jste do cíle", null, null, false))
        assertEquals(null, AppleStepInstruction.exitNumber("Bitte nehmen Sie die Ausfahrt"))
        assertEquals(null, AppleStepInstruction.exitNumber("Take the exit"))
        val route = listOf(ll(49.5900, 17.2500), ll(49.5900, 17.2510))
        val cum = Geo.cumulative(route)
        val last = AppleStepInstruction.anchorAlong(listOf(route.last()), route, cum, cum.last() - 10.0)
        assertTrue(last != null && last >= cum.last() - 10.0)
    }

    @Test
    fun closeTurnsRemainOrderedAndKeepTheirOriginalText() {
        val route = listOf(
            ll(49.5900, 17.2500),
            ll(49.5900, 17.2510),
            ll(49.5900, 17.2520),
            ll(49.5900, 17.2530),
        )
        val cum = Geo.cumulative(route)
        val first = AppleStepInstruction.anchorAlong(listOf(route[1]), route, cum, 0.0)
        val firstAt = first ?: 0.0
        for (step in listOf(route[2], route[3])) {
            val ordered = AppleStepInstruction.anchorAlong(listOf(step), route, cum, firstAt)
            assertTrue(ordered != null && ordered >= firstAt)
            assertNotEquals(0.0, ordered)
        }
        assertTrue(cum[1] < cum[2] && cum[2] < cum[3])
    }

    @Test
    fun viaLegsDoNotLeakInternalDepartOrArriveInstructions() {
        val start = ll(49.5900, 17.2500)
        val mid = Geo.destination(start, 90.0, 200.0)
        val end = Geo.destination(mid, 90.0, 100.0)
        val line = listOf(start, mid, end)
        val firstLeg = Route(
            mode = TravelMode.DRIVE, polyline = listOf(start, mid),
            distanceMeters = 200.0, typicalSeconds = 30.0, trafficSeconds = null,
            summary = null, source = "apple",
            maneuvers = mutableListOf(
                moment(ManeuverType.DEPART, "Start", start, 0.0),
                moment(ManeuverType.TURN_RIGHT, "Turn right onto the via road", mid, 200.0),
                moment(ManeuverType.ARRIVE, "Arrive at the stop", mid, 200.0),
            ),
        )
        val secondLeg = Route(
            mode = TravelMode.DRIVE, polyline = listOf(mid, end),
            distanceMeters = 100.0, typicalSeconds = 20.0, trafficSeconds = null,
            summary = null, source = "apple",
            maneuvers = mutableListOf(
                moment(ManeuverType.DEPART, "Start again", mid, 0.0),
                moment(ManeuverType.TURN_LEFT, "Odbočte vlevo", end, 100.0),
                moment(ManeuverType.ARRIVE, "You have arrived", end, 100.0),
            ),
        )
        val merged = AppleViaLegs.maneuvers(line, listOf(firstLeg, secondLeg))
        assertEquals(
            listOf(
                ManeuverType.DEPART,
                ManeuverType.TURN_RIGHT,
                ManeuverType.TURN_LEFT,
                ManeuverType.ARRIVE,
            ),
            merged?.map { it.type },
        )
        assertEquals("Turn right onto the via road", merged?.get(1)?.instruction)
        assertEquals("Odbočte vlevo", merged?.get(2)?.instruction)
        assertTrue(merged!!.zipWithNext().all { (a, b) -> a.alongMeters <= b.alongMeters })
        assertEquals(Geo.length(line), merged.last().alongMeters, 1e-6)
        assertFalse(merged.any { it.instruction == "Start again" },
            "an internal via departure is not a spoken instruction")
    }
}
