package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage B regressions: Oběhy contract, aligned vehicle cells, empty-vs-failure, midnight boards,
 * two directions of one line, exact trip-id enrichment and the three independent transit layers.
 */
class AuroraStageBTransitTests {
    private fun b(s: String) = s.encodeToByteArray()

    private fun trip(motis: String, tag: String, reversed: Boolean = false): TransitTrip {
        val a = LatLng(49.59, 17.27)
        val z = LatLng(49.60, 17.28)
        val from = if (reversed) z else a
        val to = if (reversed) a else z
        val leg = TransitLeg(
            isWalk = false, mode = "TRAM", routeType = 0, line = "3", headsign = "Fibichova",
            fromName = if (reversed) "B" else "A", toName = if (reversed) "A" else "B",
            depart = 1_000, arrive = 2_000, tripId = motis, provider = TransitProvider.TRANSITOUS,
            stopTimes = listOf(
                TransitStop("A", "A", from.lat, from.lng, 1_000, null, null, false, 0),
                TransitStop("B", "B", to.lat, to.lng, 2_000, null, null, false, 1),
            ),
        )
        return TransitTrip(1_000, 2_000, 1_000.0, 0, listOf(leg), id = "plan-$tag")
    }

    @Test
    fun statusNamesTheReleaseAndCountsRealtimeSources() {
        val json = """
        {"release_id":"20261207T042434Z-b7db6e23559c","generated_at":"2026-12-08T04:05:37+01:00",
         "realtime":[{"source":"pid"},{"source":"idsok"}]}
        """.trimIndent()
        val status = assertNotNull(Obehy.parseStatus(b(json)))
        assertEquals("20261207T042434Z-b7db6e23559c", status.releaseId)
        assertEquals(2, status.realtimeSources)
        assertNotNull(status.generatedAt)
    }

    @Test
    fun stopsKeepTheChildAndParentIdentity() {
        val json = """
        {"release_id":"r","generated_at":"2026-12-08T04:05:59+01:00","stops":[
          {"location_id":"jdf:stop:19571","name":"Olomouc,U Sv. Mořice","kind":"stop_place","domain":"surface",
           "latitude":49.59547,"longitude":17.25124,"coordinate_precision":"exact","modes":["tram","bus"],"group":null}
        ]}
        """.trimIndent()
        val stops = Obehy.parseStops(b(json))
        assertEquals(1, stops.size)
        assertEquals("jdf:stop:19571", stops[0].id)
        assertEquals("jdf:stop:19571", stops[0].parentId)
        assertEquals(TransitProvider.OBEHY, stops[0].provider)
        assertEquals(listOf("tram", "bus"), stops[0].modes)
        assertEquals("transit-place:obehy:jdf:stop:19571", stops[0].pinId)
    }

    @Test
    fun transitousStopsKeepTheChildAndParentIdentity() {
        val json = """
        [{"name":"Olomouc hlavní nádraží","stopId":"cz:platform:8","parentId":"cz:station:1",
          "lat":49.591476,"lon":17.278942,"vertexType":"TRANSIT","modes":["REGIONAL_RAIL"]}]
        """.trimIndent()
        val stop = Transitous.parseStops(b(json)).single()
        assertEquals("cz:platform:8", stop.id)
        assertEquals("cz:station:1", stop.parentId)
        assertEquals(TransitProvider.TRANSITOUS, stop.provider)
        assertEquals("transit-place:transitous:cz:platform:8", stop.pinId)
    }

    @Test
    fun aBoardPastMidnightKeepsTheRealOrderAndProvider() {
        val json = """
        {"release_id":"r","generated_at":"2026-12-08T23:55:00+01:00",
         "stop":{"location_id":"jdf:stop:1","name":"Olomouc,U Sv. Mořice"},
         "departures":[
          {"trip_id":"jdf:trip:2","service_date":"2026-12-09","location_id":"jdf:stop:1","sequence":1,
           "line":{"route_id":"jdf:route:2","short_name":"2","long_name":"","mode":"tram","color":"#7a0200","text_color":"#ffffff"},
           "trip_short_name":"2","headsign":"Fibichova","scheduled":"2026-12-09T00:05:00+01:00","estimated":null,
           "delay_min":null,"punctuality":"unknown","status":"scheduled","source_class":null,"stale":null,"platform":"2"},
          {"trip_id":"jdf:trip:1","service_date":"2026-12-08","location_id":"jdf:stop:1","sequence":1,
           "line":{"route_id":"jdf:route:1","short_name":"1","long_name":"","mode":"tram","color":"#7a0200","text_color":"#ffffff"},
           "trip_short_name":"1","headsign":"Nádraží","scheduled":"2026-12-08T23:58:00+01:00","estimated":null,
           "delay_min":null,"punctuality":"unknown","status":"scheduled","source_class":null,"stale":null,"platform":null}
         ]}
        """.trimIndent()
        val board = assertNotNull(Obehy.parseDepartures(b(json)))
        assertEquals(TransitProvider.OBEHY, board.provider)
        assertEquals(listOf("1", "2"), board.departures.map { it.line })
        assertEquals("2026-12-09", board.departures[1].serviceDate)
        assertTrue(board.departures[0].time < board.departures[1].time)
    }

    @Test
    fun wholeTripUsesCallsAndProviderShapeWithoutInventingAConnector() {
        val json = """
        {"trip_id":"jdf:trip:1","service_date":"2026-12-08","agency":"DPMO","trip_short_name":"1","headsign":"Nádraží",
         "line":{"route_id":"jdf:route:1","short_name":"1","long_name":"","mode":"tram","color":"#7a0200","text_color":"#ffffff"},
         "calls":[
          {"sequence":0,"location_id":"jdf:stop:1","name":"A","latitude":49.59,"longitude":17.27,"boarding":"regular",
           "alighting":"regular","flags":[],"platform":"1","scheduled_arrival":null,"scheduled_departure":"2026-12-08T23:58:00+01:00",
           "estimated_arrival":null,"estimated_departure":null,"status":"scheduled","source_class":null,"delay_min":null,
           "punctuality":"unknown","passed":false},
          {"sequence":1,"location_id":"jdf:stop:2","name":"B","latitude":49.60,"longitude":17.28,"boarding":"regular",
           "alighting":"regular","flags":[],"platform":null,"scheduled_arrival":"2026-12-09T00:05:00+01:00","scheduled_departure":null,
           "estimated_arrival":null,"estimated_departure":null,"status":"scheduled","source_class":null,"delay_min":null,
           "punctuality":"unknown","passed":false}],
         "shape":{"type":"LineString","coordinates":[[17.27,49.59],[17.275,49.595],[17.28,49.60]]},
         "realtime":null}
        """.trimIndent()
        val trip = assertNotNull(Obehy.parseTrip(b(json)))
        assertTrue(trip.fullService)
        assertEquals(TransitProvider.OBEHY, trip.provider)
        assertEquals("2026-12-08", trip.serviceDate)
        assertEquals(2, trip.legs[0].stopTimes.size)
        assertEquals("provider", trip.legs[0].shapeKind)
        assertEquals(3, trip.legs[0].path.size)
        assertNull(trip.note)
        val noShape = Obehy.parseTrip(b(json.replace("\"shape\":{\"type\":\"LineString\",\"coordinates\":[[17.27,49.59],[17.275,49.595],[17.28,49.60]]}", "\"shape\":null")))
        assertEquals("none", noShape?.legs?.first()?.shapeKind)
        assertNotNull(noShape?.note)
    }

    @Test
    fun twoDirectionsOfTheSameLineStayDifferentTrips() {
        val a = trip("motis:a", "a")
        val b = trip("motis:b", "b", reversed = true)
        assertEquals("motis:a", a.legs[0].tripId)
        assertEquals("motis:b", b.legs[0].tripId)
        assertEquals("A", a.legs[0].fromName)
        assertEquals("B", b.legs[0].fromName)
        assertEquals("A", b.legs[0].toName)
        assertEquals(setOf(a.serviceKey, b.serviceKey).size, 2)
    }

    @Test
    fun twoVariantsOfOneLineKeepTheirOwnStopsAndDirections() {
        val short = trip("motis:short", "short")
        val long = trip("motis:long", "long").let { t ->
            val leg = t.legs[0].copy(
                toName = "C",
                stopTimes = t.legs[0].stopTimes + TransitStop(
                    "C", "C", 49.61, 17.29, 2_100, null, "3", false, 2,
                ),
            )
            t.copy(legs = listOf(leg))
        }
        assertTrue(short.serviceKey != long.serviceKey)
        assertEquals(2, short.legs[0].stopTimes.size)
        assertEquals(3, long.legs[0].stopTimes.size)
        assertEquals("B", short.legs[0].toName)
        assertEquals("C", long.legs[0].toName)
        assertEquals("3", long.legs[0].stopTimes.last().platform)
    }

    @Test
    fun enrichmentMatchesOnlyTheExactMotisTripId() {
        val first = trip("motis:1", "1")
        val second = trip("motis:2", "2")
        val json = """
        {"release_id":"r","generated_at":"2026-12-08T04:00:00+01:00","legs":[
          {"motis_trip_id":"motis:1","outcome":"resolved","trip":{"trip_id":"jdf:trip:1","service_date":"2026-12-08"},
           "line":{"route_id":"jdf:route:1","short_name":"3","long_name":"","mode":"tram","color":"#7a0200","text_color":"#ffffff"},
           "headsign":"Fibichova","agency":"DPMO","realtime":{"lifecycle":"running","delay_min":1,"punctuality":"late","off_route":false,"stale":false,"updated_at":"2026-12-08T04:00:00+01:00","sources":[]},
           "leg_calls":true,"calls":[
             {"sequence":0,"location_id":"jdf:stop:1","name":"A","latitude":49.59,"longitude":17.27,"status":"actual"},
             {"sequence":1,"location_id":"jdf:stop:2","name":"B","latitude":49.60,"longitude":17.28,"status":"actual"}]},
          {"motis_trip_id":"motis:9","outcome":"not_found"}
        ]}
        """.trimIndent()
        val mapped = Obehy.applyEnrichment(listOf(first, second), Obehy.parseEnrichment(b(json)))
        assertEquals("jdf:trip:1", mapped[0].legs[0].tripId)
        assertEquals(TransitProvider.OBEHY, mapped[0].provider)
        assertEquals(2, mapped[0].legs[0].stopTimes.size)
        assertEquals("motis:2", mapped[1].legs[0].tripId)
        assertEquals(TransitProvider.TRANSITOUS, mapped[1].provider)
    }

    @Test
    fun vehiclesAcceptOnlyAlignedQuarterHalfAndWholeDegreeCells() {
        val q = assertNotNull(Obehy.cellFor(50.08, 14.42, 0.25))
        assertEquals(14.25, q.west, 1e-9)
        assertEquals(50.0, q.south, 1e-9)
        assertEquals(14.5, q.east, 1e-9)
        assertEquals(50.25, q.north, 1e-9)
        // Canonical minimal text: padded six-decimal values are the 422 the field QA reproduced.
        assertEquals("14.25,50,14.5,50.25", q.bbox)
        assertNull(Obehy.cellFor(50.08, 14.42, 0.3))
        val prague = assertNotNull(Obehy.cellFor(50.08, 14.42, 0.25))
        val brno = assertNotNull(Obehy.cellFor(49.19, 16.61, 0.25))
        assertTrue(prague.key != brno.key)
        val cells = Obehy.cellsForViewport(50.0, 14.25, 50.2, 14.4, 0.25)
        assertEquals(1, cells.size)
        assertEquals(listOf(prague.west, prague.east), listOf(cells[0].west, cells[0].east))
        assertTrue(Obehy.cellsForViewport(49.0, 12.0, 51.0, 18.0, 0.25, max = 4).isEmpty())
    }

    @Test
    fun aValidEmptyCellIsNotAFailure() {
        val ok = Obehy.parseVehicles(200, b("""{"release_id":"r","generated_at":"2026-12-08T04:00:00+01:00","vehicles":[]}"""))
        assertTrue(ok.valid)
        assertTrue(ok.empty)
        assertNull(ok.error)
        val bad = Obehy.parseVehicles(422, b("""{"detail":[{"msg":"cell"}]}"""))
        assertFalse(bad.valid)
        assertFalse(bad.empty)
        assertEquals(422, bad.code)
        assertEquals("invalid cell", bad.error)
        val limited = Obehy.parseVehicles(429, ByteArray(0))
        assertEquals(429, limited.code)
        assertEquals("rate limited", limited.error)
    }

    @Test
    fun vehiclesFromTwoRegionsAndBoundariesAreDedupedByProviderId() {
        fun v(id: String, lat: Double, lng: Double, at: Long) = TransitVehicle(
            provider = TransitProvider.OBEHY, id = id, line = "3", mode = "tram", color = 0x7A0200L,
            textColor = 0xFFFFFFL, headsign = "Fibichova", location = LatLng(lat, lng), bearing = 90.0,
            tripId = "t", serviceDate = "2026-12-08", positionAt = at, lastSeen = at + 100,
            state = "running", punctuality = "on_time", delayMinutes = 0,
        )
        val older = v("pid:1", 50.0, 14.25, 1_000)
        val newer = v("pid:1", 50.01, 14.26, 3_000)
        val brno = v("ids-jmk:2", 49.19, 16.61, 2_000)
        val merged = Obehy.dedupe(listOf(older, newer, brno))
        assertEquals(setOf("pid:1", "ids-jmk:2"), merged.map { it.id }.toSet())
        assertEquals(3_000, merged.first { it.id == "pid:1" }.positionAt)
    }

    @Test
    fun vehicleStoreSeparatesFreshStaleAndExpired() {
        val store = ObehyVehicleStore()
        fun v(id: String, at: Long) = TransitVehicle(
            provider = TransitProvider.OBEHY, id = id, line = "1", mode = "bus", color = null,
            textColor = null, headsign = null, location = LatLng(50.0, 14.0), bearing = null,
            tripId = null, serviceDate = null, positionAt = at, lastSeen = at, state = "running",
            punctuality = null, delayMinutes = null,
        )
        val now = 1_800_000_000_000L
        store.put("obehy:0.25:14.000,50.000", listOf(v("fresh", now - 10_000), v("stale", now - 2 * 60_000)), now)
        store.put("obehy:0.25:14.250,50.000", listOf(v("expired", now - 6 * 60_000)), now)
        val snap = store.snapshot(now)
        assertEquals(setOf("fresh", "stale"), snap.map { it.id }.toSet())
        assertTrue(snap.first { it.id == "fresh" }.fresh)
        assertTrue(snap.first { it.id == "stale" }.stale)
        assertEquals(
            listOf("obehy:0.25:14.000,50.000", "obehy:0.25:14.250,50.000"),
            store.due(listOf("obehy:0.25:14.000,50.000", "obehy:0.25:14.250,50.000"), now + ObehyVehicleStore.revalidationMs + 1),
        )
    }

    @Test
    fun aProviderSwitchOrLayerOffInvalidatesAnOlderAnswer() {
        val gate = TransitResponseGate()
        val obehy = gate.begin()
        assertTrue(gate.accepts(obehy))
        gate.invalidate()
        assertFalse(gate.accepts(obehy))
        val transitous = gate.begin()
        assertTrue(gate.accepts(transitous))
        assertFalse(gate.accepts(obehy))
    }

    @Test
    fun providerScopeIsCzechiaForObehyAndTransitousElsewhere() {
        assertTrue(Geo.inCzechia(LatLng(49.5930, 17.2510)))
        assertFalse(Geo.inCzechia(LatLng(48.2082, 16.3738)))
        assertEquals("obehy", TransitProvider.OBEHY.key)
        assertEquals("Oběhy", TransitProvider.OBEHY.label)
        // Oběhy's nearest-stop path is bounded to Czechia by its own service; Transitous remains
        // the only choice for the Vienna point in the model.
    }
}
