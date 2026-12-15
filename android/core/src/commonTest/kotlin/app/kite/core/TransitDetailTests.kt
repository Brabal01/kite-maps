package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stage E1: provider identity, ordered stops, scheduled-vs-live and full-line detail parsing. */
class TransitDetailTests {
    private val planJson = """
    {"itineraries":[{"startTime":"2026-12-07T20:02:00Z","endTime":"2026-12-07T20:40:00Z","duration":2280,"transfers":0,
      "legs":[
        {"mode":"WALK","startTime":"2026-12-07T20:02:00Z","endTime":"2026-12-07T20:07:00Z","duration":300,"distance":350,
         "from":{"name":"Start","lat":49.5900,"lon":17.2500},"to":{"name":"Stop A","stopId":"stop-a","lat":49.5910,"lon":17.2510}},
        {"mode":"TRAM","startTime":"2026-12-07T20:07:00Z","endTime":"2026-12-07T20:30:00Z","duration":1380,
         "scheduledStartTime":"2026-12-07T20:06:00Z","scheduledEndTime":"2026-12-07T20:30:00Z","realTime":true,
         "headsign":"Univerzita","tripId":"trip-1","routeId":"route-1","directionId":"0","routeShortName":"2",
         "routeColor":"1f6feb","routeTextColor":"ffffff","agencyName":"DPMO","tripShortName":"2",
         "from":{"name":"Stop A","stopId":"stop-a","platform":"1","lat":49.5910,"lon":17.2510,"scheduledDeparture":"2026-12-07T20:06:00Z","departure":"2026-12-07T20:07:00Z"},
         "to":{"name":"Stop C","stopId":"stop-c","lat":49.5930,"lon":17.2530,"scheduledArrival":"2026-12-07T20:30:00Z","arrival":"2026-12-07T20:30:00Z"},
         "intermediateStops":[{"name":"Stop B","stopId":"stop-b","lat":49.5920,"lon":17.2520,"scheduledArrival":"2026-12-07T20:20:00Z","scheduledDeparture":"2026-12-07T20:21:00Z","arrival":"2026-12-07T20:20:00Z","departure":"2026-12-07T20:21:00Z","platform":"2"}]},
        {"mode":"WALK","startTime":"2026-12-07T20:30:00Z","endTime":"2026-12-07T20:40:00Z","duration":600,"distance":700,
         "from":{"name":"Stop C","lat":49.5930,"lon":17.2530},"to":{"name":"End","lat":49.5950,"lon":17.2550}}
      ]}]}
    """.trimIndent()

    @Test
    fun aPlanKeepsTripRouteDirectionStopsAndLiveState() {
        val trips = Transitous.parse(planJson.encodeToByteArray())
        assertEquals(1, trips.size)
        val trip = trips.first()
        assertEquals("trip-1", trip.id)
        val ride = trip.rides.single()
        assertEquals("trip-1", ride.tripId)
        assertEquals("route-1", ride.routeId)
        assertEquals("0", ride.directionId)
        assertEquals("2", ride.line)
        assertEquals("DPMO", ride.agencyName)
        assertTrue(ride.realtime)
        assertEquals(1, ride.delayMinutes)
        assertEquals(3, ride.stopTimes.size)
        assertEquals(listOf("Stop A", "Stop B", "Stop C"), ride.stopTimes.map { it.name })
        assertEquals(listOf(0, 1, 2), ride.stopTimes.map { it.sequence })
        assertEquals("2", ride.stopTimes[1].platform)
        assertEquals("stops", ride.shapeKind, "no legGeometry: use the real stop positions, not a straight guess")
        assertTrue(trip.path.size >= 4)
    }

    @Test
    fun aDepartureBoardKeepsTheTripAndStopIdentity() {
        val json = """
        {"stopTimes":[{"place":{"name":"Olomouc hlavní nádraží","stopId":"platform-8","parentId":"station-1",
          "departure":"2026-12-07T20:32:00Z","scheduledDeparture":"2026-12-07T20:32:00Z","cancelled":false},
          "mode":"REGIONAL_RAIL","realTime":true,"headsign":"Uničov","tripId":"trip-1","routeId":"route-1",
          "directionId":"1","routeShortName":"M2 (Os 3847)","routeColor":"1c1745","routeTextColor":"ffffff",
          "tripTo":{"name":"Uničov"},"tripCancelled":false}]}
        """.trimIndent()
        val d = Transitous.parseStopTimes(json.encodeToByteArray(), "Olomouc hlavní nádraží", "station-1")
        assertEquals(1, d.size)
        assertEquals("trip-1", d[0].tripId)
        assertEquals("route-1", d[0].routeId)
        assertEquals("1", d[0].directionId)
        assertEquals("station-1", d[0].stopId)
        assertTrue(d[0].realtime)
    }

    @Test
    fun aTransitousFlixbusStopTimeKeepsCoachTerminalAndTimetableState() {
        val json = """
        {"stopTimes":[{"place":{"name":"Prague (Central Bus Station Florenc)",
          "stopId":"eu-flixbus_dcbc6452-9603-11e6-9066-549f350fcb0c",
          "departure":"2026-12-09T12:50:00Z","scheduledDeparture":"2026-12-09T12:50:00Z",
          "stopCode":"PRA","modes":["COACH"]},
          "mode":"COACH","realTime":false,"headsign":"Vienna Erdberg (Busterminal VIB)",
          "tripId":"20261209_08:00_eu-flixbus_060-64-0800122026-B#WIG-00",
          "routeId":"eu-flixbus_060","directionId":"0","routeShortName":"FlixBus 060",
          "agencyName":"FlixBus-eu","routeType":3,"tripCancelled":false}]}
        """.trimIndent()
        val row = Transitous.parseStopTimes(
            json.encodeToByteArray(), "Prague (Central Bus Station Florenc)",
            "eu-flixbus_dcbc6452-9603-11e6-9066-549f350fcb0c",
        ).single()
        assertEquals("FlixBus 060", row.line)
        assertEquals("COACH", row.mode)
        assertEquals(TransitFilterMode.COACH, TransitFilterMode.fromRaw(row.mode, row.routeType))
        assertEquals("Vienna Erdberg (Busterminal VIB)", row.headsign)
        assertEquals("PRA", row.platform)
        assertEquals("2026-12-09", row.serviceDate, "the service day comes from the MOTIS trip id")
        assertEquals(row.scheduled, row.time)
        assertFalse(row.realtime, "a timetable-only FlixBus row is never live")
        assertNull(row.delayMinutes)
        assertEquals(TransitProvider.TRANSITOUS, row.provider)

        val unknown = Obehy.parseEnrichment(
            """
            {"legs":[{"motis_trip_id":"20261209_08:00_eu-flixbus_060-64-0800122026-B#WIG-00",
              "outcome":"unknown_dataset","trip":null,"line":null,"realtime":null,"calls":[]}]}
            """.trimIndent().encodeToByteArray(),
        )
        val unchanged = Obehy.applyDepartureEnrichment(listOf(row), unknown).single()
        assertEquals(TransitProvider.TRANSITOUS, unchanged.provider)
        assertEquals(row.tripId, unchanged.tripId)
        assertFalse(unchanged.realtime)
    }

    @Test
    fun anObehyLiveDepartureKeepsPlannedPredictedAndPlatformIdentitySeparate() {
        val json = """
        {"stop":{"location_id":"jdf:stop:20164","name":"Olomouc,Pavlovická"},
         "departures":[{"trip_id":"jdf:trip:895004:261019:129","service_date":"2026-12-09",
           "location_id":"jdf:stop:20164","sequence":18,
           "line":{"route_id":"jdf:route:895004","short_name":"4",
             "mode":"tram","color":"#7a0200","text_color":"#ffffff"},
           "headsign":"Olomouc,Pavlovičky","scheduled":"2026-12-09T13:57:00+01:00",
           "estimated":"2026-12-09T14:00:07+01:00","delay_min":3,"punctuality":"late",
           "status":"predicted","source_class":"gps","platform":null}]}
        """.trimIndent()
        val row = assertNotNull(Obehy.parseDepartures(json.encodeToByteArray())).departures.single()
        assertEquals("4", row.line)
        assertEquals("tram", row.mode)
        assertEquals(0x7A0200L, row.color)
        assertEquals("Olomouc,Pavlovičky", row.headsign)
        assertEquals("2026-12-09", row.serviceDate)
        assertEquals("jdf:trip:895004:261019:129", row.tripId)
        assertNotNull(row.scheduled)
        assertTrue(row.time > row.scheduled)
        assertEquals(3, row.delayMinutes)
        assertTrue(row.realtime)
        assertNull(row.platform, "a missing provider platform is not invented")
        assertEquals(TransitProvider.OBEHY, row.provider)
    }

    @Test
    fun aFullTripDetailParsesTheWholeService() {
        val json = """
        {"startTime":"2026-12-07T20:02:00Z","endTime":"2026-12-07T21:05:00Z","duration":3780,"transfers":0,
         "legs":[{"mode":"REGIONAL_RAIL","startTime":"2026-12-07T20:02:00Z","endTime":"2026-12-07T21:05:00Z","duration":3780,
           "realTime":true,"headsign":"Uničov","tripId":"trip-1","routeId":"route-1","routeShortName":"M2 (Os 3847)",
           "from":{"name":"Přerov","stopId":"a","lat":49.4471,"lon":17.4453,"departure":"2026-12-07T20:02:00Z"},
           "to":{"name":"Uničov","stopId":"c","lat":49.7792,"lon":17.1158,"arrival":"2026-12-07T21:05:00Z"},
           "intermediateStops":[
             {"name":"Olomouc hl. n.","stopId":"b","lat":49.5915,"lon":17.2789,"arrival":"2026-12-07T20:23:00Z","departure":"2026-12-07T20:32:00Z","scheduledArrival":"2026-12-07T20:21:00Z","scheduledDeparture":"2026-12-07T20:32:00Z","platform":"8"}
           ]}]}
        """.trimIndent()
        val trip = Transitous.parseTripDetail(json.encodeToByteArray())
        assertNotNull(trip)
        val ride = trip.rides.single()
        assertEquals("trip-1", ride.tripId)
        assertEquals(listOf("Přerov", "Olomouc hl. n.", "Uničov"), ride.stopTimes.map { it.name })
        assertEquals("8", ride.stopTimes[1].platform)
        assertTrue(ride.stopTimes[1].at!! > ride.stopTimes[1].scheduled!!)
    }

    @Test
    fun aMissingShapeIsNeverPresentedAsAProviderShape() {
        val json = """
        {"itineraries":[{"legs":[{"mode":"BUS","startTime":"2026-12-07T20:02:00Z","endTime":"2026-12-07T20:20:00Z",
          "tripId":"t2","routeShortName":"7","from":{"name":"A","lat":49.59,"lon":17.25},
          "to":{"name":"B","lat":49.60,"lon":17.26}}]}]}
        """.trimIndent()
        val ride = Transitous.parse(json.encodeToByteArray()).single().rides.single()
        assertEquals("straight", ride.shapeKind)
        assertNull(TransitGeometry.mapPath(ride), "a two-endpoint fallback is not a map shape")
    }

    @Test
    fun aTwoLegRideIsNeverMergedIntoOneLongLine() {
        val first = TransitLeg(false, "TRAM", line = "4", color = 0xC2410C, path = listOf(LatLng(49.59, 17.25), LatLng(49.60, 17.26)))
        val second = TransitLeg(false, "BUS", line = "7", color = 0x1F6FEB, path = listOf(LatLng(49.70, 17.40), LatLng(49.71, 17.41)))
        first.shapeKind = "provider"
        second.shapeKind = "provider"
        val trip = TransitTrip(null, null, 600.0, 0, listOf(first, second))
        assertEquals(2, TransitGeometry.drawableLegs(trip).size)
        assertEquals(listOf(0, 1), TransitGeometry.drawableLegs(trip).map { it.first })
        assertTrue(TransitGeometry.drawableLegs(trip)[0].second.last().distanceTo(TransitGeometry.drawableLegs(trip)[1].second.first()) > 5000)
    }

    @Test
    fun stopToStopGeometryIsApproximateAndProviderGeometryIsNot() {
        val provider = TransitLeg(false, "TRAM", line = "4", path = listOf(LatLng(49.59, 17.25), LatLng(49.60, 17.26)))
        provider.shapeKind = "provider"
        val stops = TransitLeg(false, "TRAM", line = "4", path = listOf(LatLng(49.59, 17.25), LatLng(49.595, 17.255), LatLng(49.60, 17.26)))
        stops.shapeKind = "stops"
        val straight = TransitLeg(false, "TRAM", line = "4", path = listOf(LatLng(49.59, 17.25), LatLng(49.60, 17.26)))
        straight.shapeKind = "straight"
        assertNotNull(TransitGeometry.mapPath(provider))
        assertNotNull(TransitGeometry.mapPath(stops))
        assertNull(TransitGeometry.mapPath(straight))
        assertTrue(TransitGeometry.isApproximate(stops))
        assertFalse(TransitGeometry.isApproximate(provider))
        assertTrue(TransitStyle.dashed(false, TransitGeometry.isApproximate(stops)))
    }

    @Test
    fun routeTypeTrolleybusAndTheFallbackPaletteAreDistinctByType() {
        val json = """
        {"itineraries":[{"legs":[{"mode":"BUS","routeType":11,"routeShortName":"21","startTime":"2026-12-07T20:02:00Z",
          "endTime":"2026-12-07T20:20:00Z","tripId":"t21","from":{"name":"A","lat":49.59,"lon":17.25},
          "to":{"name":"B","lat":49.60,"lon":17.26}}]}]}
        """.trimIndent()
        val ride = Transitous.parse(json.encodeToByteArray()).single().rides.single()
        assertEquals(11, ride.routeType)
        assertEquals(TransitLeg.Vehicle.TROLLEYBUS, ride.vehicle)
        assertTrue(TransitStyle.isFallback(ride))
        assertEquals(TransitStyle.fallbackColor(TransitLeg.Vehicle.TROLLEYBUS), TransitStyle.baseColor(ride))
        assertTrue(TransitStyle.fallbackColor(TransitLeg.Vehicle.TROLLEYBUS) != TransitStyle.fallbackColor(TransitLeg.Vehicle.BUS))
        assertEquals(TransitStopGlyph.TROLLEYBUS, TransitLayers.stopGlyphForLegs(listOf(ride)))
    }

    @Test
    fun routeDetailsKeepVerifiedStopModesAndUnknownStaysNeutral() {
        val withModes = """
        {"stops":[
          {"name":"Tram stop","stopId":"t1","parentId":"p1","lat":49.59,"lon":17.25,"modes":["TRAM"]},
          {"name":"No mode","stopId":"u1","parentId":"u2","lat":49.591,"lon":17.251}
        ]}
        """.trimIndent()
        val stops = Transitous.parseRouteStops(withModes.encodeToByteArray()).orEmpty()
        assertEquals(listOf("TRAM"), stops.first { it.id == "t1" }.modes)
        assertTrue(stops.first { it.id == "u1" }.modes.isEmpty())
        assertEquals(TransitStopGlyph.TRAM, TransitLayers.stopGlyph(stops.first { it.id == "t1" }.modes))
        assertEquals(TransitStopGlyph.UNKNOWN, TransitLayers.stopGlyph(stops.first { it.id == "u1" }.modes))
    }

    @Test
    fun providerColoursSurviveAndTextKeepsContrast() {
        val yellow = TransitLeg(false, "SUBWAY", line = "N", color = 0xFCCC0A, textColor = 0xFFFFFF)
        assertEquals(0xFCCC0A, TransitStyle.baseColor(yellow))
        assertTrue(TransitStyle.contrast(0xFFFFFF, 0xFCCC0A) < TransitStyle.MIN_CONTRAST)
        assertEquals(0x000000L, TransitStyle.textColor(yellow), "white on yellow is replaced by readable black")
        val dark = TransitLeg(false, "TRAM", line = "4", color = 0x1C1745, textColor = 0xFFFFFF)
        assertEquals(0xFFFFFFL, TransitStyle.textColor(dark))
        assertTrue(TransitStyle.contrast(TransitStyle.textColor(dark), TransitStyle.baseColor(dark)) >= TransitStyle.MIN_CONTRAST)
    }

    @Test
    fun providerHashColoursSurviveTheLineAndObehyDepartureParsersExactly() {
        val linesJson = """
        {"routes":[{"mode":"BUS","transitRoutes":[{"id":"R13","shortName":"13","color":"#0076a3","text_color":"#ffffff"}],
          "pathSource":"ROUTED","routeIdx":13}],
         "polylines":[{"polyline":{"points":"_p~iF~ps|U_ulLnnqC_mqNvxq`@","precision":5},"routeIndexes":[0]}]}
        """.trimIndent()
        val line = Transitous.parseLines(linesJson.encodeToByteArray()).single()
        assertEquals(0x0076A3L, line.color, "a valid Transitous route colour is kept exactly")

        val boardJson = """
        {"stop":{"name":"Holická Grapo","location_id":"jdf:stop:13986"},
         "departures":[{"trip_id":"jdf:trip:13","line":{"short_name":"13","mode":"bus",
           "color":"#0076a3","text_color":"#ffffff"},"headsign":"Holice",
           "scheduled":"2026-12-09T04:34:00+01:00","estimated":null,"status":"scheduled",
           "service_date":"2026-12-09"}]}
        """.trimIndent()
        val row = assertNotNull(Obehy.parseDepartures(boardJson.encodeToByteArray())).departures.single()
        assertEquals(0x0076A3L, row.color, "a valid Oběhy route colour is kept exactly")
        assertEquals(0xFFFFFFL, row.textColor)
        assertFalse(row.realtime, "no estimated time means scheduled, never live")
    }

    @Test
    fun realProviderColoursAreExactAndOnlyMissingOnesBecomeLighterOnADarkMap() {
        val exact = TransitLeg(false, "TRAM", line = "4", color = 0x1C1745, textColor = 0xFFFFFF)
        assertEquals(0x1C1745L, TransitStyle.mapColor(exact, dark = false))
        // G: on dark, a near-black provider colour is luminance-floored (hue family kept,
        // blue still dominant) instead of vanishing into the basemap; baseColor stays raw.
        val floored = TransitStyle.mapColor(exact, dark = true)
        assertEquals(0x9997ABL, floored, "dark provider colour floors to a legible blue-grey")
        assertTrue(TransitStyle.contrast(floored, TransitStyle.DARK_GROUND) >= TransitStyle.MIN_LINE_CONTRAST)
        assertEquals(0x1C1745L, TransitStyle.baseColor(exact))

        val missingBus = TransitStyle.mapColor(null, TransitLeg.Vehicle.BUS, dark = false)
        val darkBus = TransitStyle.mapColor(null, TransitLeg.Vehicle.BUS, dark = true)
        assertEquals(TransitStyle.fallbackColor(TransitLeg.Vehicle.BUS), missingBus)
        assertEquals(TransitStyle.darkFallbackColor(TransitLeg.Vehicle.BUS), darkBus)
        assertTrue(TransitStyle.luminance(darkBus) > TransitStyle.luminance(missingBus),
            "the dark-map fallback is lighter and remains visibly a fallback, not a provider claim")
    }

    @Test
    fun appleTransitWidthsStayThinAndActiveWiderThanContext() {
        assertEquals(4.2, TransitStyle.width(context = false, walk = false, approximate = false))
        assertEquals(2.8, TransitStyle.width(context = true, walk = false, approximate = false))
        assertEquals(2.8, TransitStyle.width(context = false, walk = false, approximate = true))
        assertEquals(3.2, TransitStyle.width(context = true, walk = true, approximate = false))
        assertTrue(TransitStyle.ACTIVE_RIDE_WIDTH in 3.0..5.0)
        assertTrue(TransitStyle.CONTEXT_RIDE_WIDTH in 2.0..3.0)
    }

    @Test
    fun aTransitJourneyHasTheFullWalkWaitRideAlightWalkSequence() {
        val json = """
        {"itineraries":[{"startTime":"2026-12-07T20:02:00Z","endTime":"2026-12-07T20:40:00Z","duration":2280,"transfers":0,
          "legs":[
            {"mode":"WALK","startTime":"2026-12-07T20:02:00Z","endTime":"2026-12-07T20:04:00Z","duration":120,"distance":350,
             "from":{"name":"Start","lat":49.5900,"lon":17.2500},"to":{"name":"Stop A","stopId":"stop-a","lat":49.5910,"lon":17.2510}},
            {"mode":"TRAM","startTime":"2026-12-07T20:09:00Z","endTime":"2026-12-07T20:30:00Z","duration":1260,
             "tripId":"trip-1","routeId":"route-1","directionId":"0","routeShortName":"2",
             "from":{"name":"Stop A","stopId":"stop-a","lat":49.5910,"lon":17.2510,"departure":"2026-12-07T20:09:00Z"},
             "to":{"name":"Stop C","stopId":"stop-c","lat":49.5930,"lon":17.2530,"arrival":"2026-12-07T20:30:00Z"},
             "intermediateStops":[{"name":"Stop B","stopId":"stop-b","lat":49.5920,"lon":17.2520,"arrival":"2026-12-07T20:20:00Z","departure":"2026-12-07T20:21:00Z"}]},
            {"mode":"WALK","startTime":"2026-12-07T20:30:00Z","endTime":"2026-12-07T20:40:00Z","duration":600,"distance":700,
             "from":{"name":"Stop C","lat":49.5930,"lon":17.2530},"to":{"name":"End","lat":49.5950,"lon":17.2550}}
          ]}]}
        """.trimIndent()
        val trip = Transitous.parse(json.encodeToByteArray()).single()
        val plan = TransitPhases.build(trip, destination = Place("end", "End", LatLng(49.5950, 17.2550), "test"))
        assertNotNull(plan)
        assertEquals(
            listOf(TransitPhaseKind.WALK, TransitPhaseKind.WAIT, TransitPhaseKind.RIDE, TransitPhaseKind.ALIGHT, TransitPhaseKind.WALK),
            plan.phases.map { it.kind },
        )
        assertEquals(listOf("trip-1"), plan.tripIds)
        assertEquals("Stop A", plan.phases[1].fromName)
        assertEquals("Stop C", plan.phases[3].fromName)
        var state = TransitJourneyState(plan)
        assertEquals(TransitPhaseKind.WALK, state.phase?.kind)
        state = state.advance()
        assertEquals(TransitPhaseKind.WAIT, state.phase?.kind)
        state = state.board()
        assertEquals(TransitPhaseKind.RIDE, state.phase?.kind)
        assertEquals("trip-1", state.phase?.tripId)
        state = state.advance()
        assertEquals(TransitPhaseKind.ALIGHT, state.phase?.kind)
        state = state.alight()
        assertEquals(TransitPhaseKind.WALK, state.phase?.kind)
        state = state.advance()
        assertTrue(state.done)
    }

    @Test
    fun aBoardingAndAlightingChoiceKeepsTheExactTripAndClipsTheRide() {
        val path = listOf(
            LatLng(49.5900, 17.2500), LatLng(49.5910, 17.2510),
            LatLng(49.5920, 17.2520), LatLng(49.5930, 17.2530),
        )
        val ride = TransitLeg(false, "TRAM", line = "2", color = 0xC2410C, path = path, tripId = "trip-1", routeId = "route-1", directionId = "0")
        ride.shapeKind = "provider"
        ride.stopTimes = listOf(
            TransitStop("a", "Stop A", 49.5900, 17.2500, 1000L, null, "1", false, 0),
            TransitStop("b", "Stop B", 49.5910, 17.2510, 2000L, null, "1", false, 1),
            TransitStop("c", "Stop C", 49.5920, 17.2520, 3000L, null, "1", false, 2),
            TransitStop("d", "Stop D", 49.5930, 17.2530, 4000L, null, "1", false, 3),
        )
        ride.fromStopId = "a"; ride.toStopId = "d"; ride.stops = 3
        val trip = TransitTrip(1000L, 4000L, 3000.0, 0, listOf(ride), id = "service-1")
        val boarding = TransitBoarding("trip-1", "2", "0", "D", "route-1", "b", "Stop B", 2000L, 2000L)
        val plan = TransitPhases.build(trip, boarding, alightStopId = "d")
        assertNotNull(plan)
        assertEquals(listOf(TransitPhaseKind.WAIT, TransitPhaseKind.RIDE, TransitPhaseKind.ALIGHT), plan.phases.map { it.kind })
        val phase = plan.phases[1]
        assertEquals("trip-1", phase.tripId)
        assertEquals("Stop B", phase.fromName)
        assertEquals("Stop D", phase.toName)
        assertEquals(2, phase.stops)
        assertTrue(phase.path.size >= 2)
        assertEquals(2000L, phase.depart)
        assertEquals(4000L, phase.arrive)
        assertEquals(2000L, plan.phases[0].depart, "the wait counts down to this boarding stop, not the line origin")
        assertEquals("Stop B", plan.phases[0].fromName)
        assertNull(TransitPhases.build(trip, boarding, alightStopId = null), "a departure without a chosen exit cannot start")
    }

    @Test
    fun cancelledOrLeftTripsAreReportedInsteadOfStarted() {
        val ride = TransitLeg(false, "BUS", depart = 1_000L, arrive = 2_000L, line = "7", path = listOf(LatLng(49.59, 17.25), LatLng(49.60, 17.26)), tripId = "t1")
        ride.shapeKind = "provider"
        ride.stopTimes = listOf(
            TransitStop("a", "A", 49.59, 17.25, 1_000L, null, null, false, 0),
            TransitStop("b", "B", 49.60, 17.26, 2_000L, null, null, false, 1),
        )
        ride.fromStopId = "a"; ride.toStopId = "b"
        ride.cancelled = true
        val trip = TransitTrip(1_000L, 2_000L, 1_000.0, 0, listOf(ride), id = "t1")
        val plan = TransitPhases.build(trip)!!
        assertTrue(TransitPhases.startProblem(plan, nowMillis = 5_000L)!!.contains("cancelled"))
        ride.cancelled = false
        val live = TransitPhases.build(trip)!!
        assertTrue(TransitPhases.startProblem(live, nowMillis = 500_000L)!!.contains("already left"))
        assertNull(TransitPhases.startProblem(live, nowMillis = 1_500L))
    }
}
