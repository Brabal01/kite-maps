package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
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
    }
}
