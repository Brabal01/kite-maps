package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage G-6 (G16–G20) pure-core proof: GPX import/export with segment-break fidelity
 * and sensitive-metadata stripping, place collections, travel-mode hysteresis, and
 * planned-route simulation step/isolation semantics.
 */
class AuroraStageG6GpxCollectionsTravelSimTests {

    // ---- G16 GPX import ----

    private val gpxSample = """
        <?xml version="1.0"?>
        <gpx version="1.1" creator="test">
          <trk><name>Morning ride</name>
            <trkseg>
              <trkpt lat="49.5900" lon="17.2500"><ele>210.5</ele><time>2026-12-14T07:00:00Z</time></trkpt>
              <trkpt lat="49.5910" lon="17.2510"><ele>215.0</ele></trkpt>
            </trkseg>
            <trkseg>
              <trkpt lat="49.6000" lon="17.2600"><ele>203.0</ele></trkpt>
              <trkpt lat="49.6010" lon="17.2610"><ele>220.0</ele></trkpt>
            </trkseg>
          </trk>
          <rte><rtept lat="49.5900" lon="17.2500"/></rte>
          <wpt lat="49.5950" lon="17.2550"><name>Cafe</name></wpt>
        </gpx>
    """.trimIndent()

    @Test
    fun gpxImportPreservesSegmentBreaksAndMetadata() {
        val result = GpxParser.parse(gpxSample)
        assertTrue(result is GpxParseResult.Ok, "$result")
        val doc = (result as GpxParseResult.Ok).document
        assertEquals("Morning ride", doc.name)
        assertEquals(2, doc.segmentCount, "two trksegs stay two segments")
        assertEquals(listOf(2, 2), doc.segments.map { it.size })
        assertEquals(1, doc.routePoints.size)
        assertEquals(1, doc.waypointCount)
        assertEquals("Cafe", doc.waypoints.single().name)
        assertEquals(210.5, doc.segments[0][0].elevationMeters)
        assertEquals(
            RouteWeatherClient.isoHourToEpochMillis("2026-12-14T07:00"),
            doc.segments[0][0].timeMillis,
        )
        // Distance sums WITHIN segments only: no connector across the break.
        val seg1 = doc.segments[0][0].point.distanceTo(doc.segments[0][1].point)
        val seg2 = doc.segments[1][0].point.distanceTo(doc.segments[1][1].point)
        assertEquals(seg1 + seg2, doc.totalDistanceMeters, 1e-6)
        val connector = doc.segments[0].last().point.distanceTo(doc.segments[1].first().point)
        assertTrue(doc.totalDistanceMeters < seg1 + seg2 + connector - 100.0)
        // Elevation gain: +4.5 in seg1, +17 in seg2.
        assertEquals(21.5, doc.elevationGainMeters!!, 1e-9)
        val bounds = doc.bounds!!
        assertEquals(49.601, bounds.north, 1e-9)
        assertEquals(49.590, bounds.south, 1e-9)
    }

    @Test
    fun selfClosingTrackPointDoesNotStealTheNextPointsMetadata() {
        val xml = """
            <gpx version="1.1" creator="test">
              <trk><trkseg>
                <trkpt lat="49.5900" lon="17.2500"/>
                <trkpt lat="49.5910" lon="17.2510"><ele>250</ele><time>2026-12-14T07:00:00Z</time></trkpt>
              </trkseg></trk>
            </gpx>
        """.trimIndent()
        val doc = (GpxParser.parse(xml) as GpxParseResult.Ok).document
        val points = doc.segments.single()
        assertEquals(2, points.size)
        assertNull(points[0].elevationMeters, "a self-closing point has no body")
        assertNull(points[0].timeMillis)
        assertEquals(250.0, points[1].elevationMeters)
        assertEquals(RouteWeatherClient.isoHourToEpochMillis("2026-12-14T07:00"), points[1].timeMillis)
    }

    @Test
    fun routeOnlyGpxProducesADrawableSegment() {
        val xml = """
            <gpx version="1.1" creator="test">
              <rte><name>Route only</name>
                <rtept lat="49.5900" lon="17.2500"/>
                <rtept lat="49.5910" lon="17.2510"/>
                <rtept lat="49.5920" lon="17.2520"/>
              </rte>
            </gpx>
        """.trimIndent()
        val doc = (GpxParser.parse(xml) as GpxParseResult.Ok).document
        assertEquals(0, doc.segmentCount)
        assertEquals(3, doc.routePoints.size)
        assertEquals(1, doc.drawableSegments.size)
        assertEquals(3, doc.drawableSegments.single().size)
        val onePoint = GpxDocument(null, emptyList(), routePoints = doc.routePoints.take(1))
        assertTrue(onePoint.drawableSegments.isEmpty(), "a single point cannot draw a line")
    }

    @Test
    fun gpxImportRejectsMalformedEmptyOversizeAndTooManyPoints() {
        assertEquals(GpxParseResult.Error(GpxErrorKind.EMPTY), GpxParser.parse("  "))
        assertEquals(GpxParseResult.Error(GpxErrorKind.EMPTY), GpxParser.parse("<gpx></gpx>"))
        assertEquals(GpxParseResult.Error(GpxErrorKind.MALFORMED), GpxParser.parse("<html>nope</html>"))
        assertEquals(
            GpxParseResult.Error(GpxErrorKind.MALFORMED),
            GpxParser.parse("""<gpx><trk><trkseg><trkpt lat="x" lon="17.0"></trkpt></trkseg></trk></gpx>"""),
        )
        val oversize = ByteArray(GpxParser.MAX_BYTES + 1) { ' '.code.toByte() }
        assertEquals(GpxParseResult.Error(GpxErrorKind.TOO_LARGE), GpxParser.parseBytes(oversize))
        val manyPoints = buildString {
            append("<gpx><trk><trkseg>")
            repeat(GpxParser.MAX_POINTS + 1) {
                append("""<trkpt lat="49.59" lon="17.25"></trkpt>""")
            }
            append("</trkseg></trk></gpx>")
        }
        assertEquals(GpxParseResult.Error(GpxErrorKind.TOO_MANY_POINTS), GpxParser.parse(manyPoints))
        assertTrue(GpxParser.errorText(GpxErrorKind.TOO_LARGE, czech = false).contains("5 MB"))
        assertTrue(GpxParser.errorText(GpxErrorKind.MALFORMED, czech = true).contains("platný GPX"))
    }

    // ---- G17 GPX export ----

    private fun route() = Route(
        mode = TravelMode.DRIVE,
        polyline = listOf(LatLng(49.590, 17.250), LatLng(49.595, 17.255), LatLng(49.600, 17.260)),
        distanceMeters = 2000.0, typicalSeconds = 300.0, trafficSeconds = null,
        summary = "Home — Office", maneuvers = mutableListOf(), source = "test", id = "route1",
    )

    @Test
    fun gpxExportStripsSensitiveMetadataByDefault() {
        val xml = GpxExporter.exportRoute(route())
        assertTrue(xml.contains("<gpx version=\"1.1\""), xml)
        assertFalse(xml.contains("Home — Office"), "personal names stripped by default")
        assertFalse(xml.contains("<time>"), "raw timestamps stripped by default")
        assertTrue(xml.contains("<trkpt lat=\"49.590000\" lon=\"17.250000\">"), xml)

        val included = GpxExporter.exportRoute(route(), stripSensitiveMetadata = false)
        assertTrue(included.contains("Home — Office"), included)
    }

    @Test
    fun gpxExportImportRoundTripsRouteAndTrip() {
        val original = route()
        val exported = GpxExporter.exportRoute(original, stripSensitiveMetadata = false)
        val parsed = (GpxParser.parse(exported) as GpxParseResult.Ok).document
        assertEquals(1, parsed.segmentCount)
        assertEquals(original.polyline.size, parsed.segments.single().size)
        parsed.segments.single().zip(original.polyline).forEach { (a, b) ->
            assertEquals(b.lat, a.point.lat, 1e-5)
            assertEquals(b.lng, a.point.lng, 1e-5)
        }

        val entry = TripHistoryEntry(
            id = "t1", startedAtMillis = 1_700_000_000_000L, endedAtMillis = 1_700_000_600_000L,
            mode = "DRIVE", originName = "Home", destinationName = "Office",
            distanceMeters = 1500.0, durationSeconds = 600.0, routeSummary = "D1",
            routeSample = original.polyline.dropLast(1),
        )
        val tripXml = GpxExporter.exportTrip(entry)
        assertFalse(tripXml.contains("Home") && tripXml.contains("Office"), "trip export strips by default")
        assertFalse(tripXml.contains("<time>"))
        val tripIncluded = GpxExporter.exportTrip(entry, stripSensitiveMetadata = false)
        assertTrue(tripIncluded.contains("<time>"))
        val tripParsed = (GpxParser.parse(tripIncluded) as GpxParseResult.Ok).document
        assertEquals(2, tripParsed.segments.single().size)
        assertTrue(tripParsed.segments.single().first().timeMillis != null)
    }

    @Test
    fun emptyTripRouteSampleNeverFabricatesANullIslandPoint() {
        val entry = TripHistoryEntry(
            id = "empty", startedAtMillis = 1_700_000_000_000L, endedAtMillis = 1_700_000_600_000L,
            mode = "DRIVE", originName = "Home", destinationName = "Office",
            distanceMeters = 0.0, durationSeconds = 0.0, routeSummary = "",
            routeSample = emptyList(),
        )
        val xml = GpxExporter.exportTrip(entry)
        assertFalse(xml.contains("<trkpt"), xml)
        assertFalse(xml.contains("0.000000"), xml)
    }

    // ---- G18 collections ----

    @Test
    fun collectionsCrudReorderMoveAndDeletePreservesPlaces() {
        var cols = PlaceCollectionStore.create(emptyList(), "Favorites", "c1")
        cols = PlaceCollectionStore.create(cols, "Work trips", "c2")
        assertEquals(listOf("Favorites", "Work trips"), PlaceCollectionStore.sorted(cols).map { it.name })

        cols = PlaceCollectionStore.rename(cols, "c1", "Saved spots")
        assertEquals("Saved spots", cols.first { it.id == "c1" }.name)

        cols = PlaceCollectionStore.moveDown(cols, "c1")
        assertEquals(listOf("Work trips", "Saved spots"), PlaceCollectionStore.sorted(cols).map { it.name })
        cols = PlaceCollectionStore.moveUp(cols, "c1")
        assertEquals(listOf("Saved spots", "Work trips"), PlaceCollectionStore.sorted(cols).map { it.name })

        cols = PlaceCollectionStore.assignPlace(cols, "p1", "c1")
        cols = PlaceCollectionStore.assignPlace(cols, "p1", "c2")
        assertEquals(emptyList(), cols.first { it.id == "c1" }.placeIds, "assign moves, never duplicates")
        assertEquals(listOf("p1"), cols.first { it.id == "c2" }.placeIds)
        cols = PlaceCollectionStore.removePlace(cols, "p1")
        assertTrue(cols.all { it.placeIds.isEmpty() })

        cols = PlaceCollectionStore.assignPlace(cols, "p9", "c2")
        // Default delete: collection gone, place ids reported as NOTHING to delete.
        assertEquals(emptyList(), PlaceCollectionStore.placesToDelete(cols, "c2", deletePlacesToo = false))
        assertEquals(listOf("p9"), PlaceCollectionStore.placesToDelete(cols, "c2", deletePlacesToo = true))
        cols = PlaceCollectionStore.deleteCollection(cols, "c2")
        assertEquals(listOf("c1"), cols.map { it.id })

        val original = listOf(
            PlaceCollection("x", "X", 2, listOf("a", "b")),
            PlaceCollection("y", "Y", 1, emptyList()),
        )
        assertEquals(PlaceCollectionStore.sorted(original), PlaceCollectionStore.decode(PlaceCollectionStore.encode(original)))
    }

    // ---- G19 travel mode ----

    @Test
    fun travelModeResolvesCountryAndManualOverrides() {
        assertEquals(
            ResolvedTravelMode(metric = true, hour24 = true),
            TravelModeResolver.resolve(TravelModeSetting.AUTO, "CZ", deviceMetric = false, deviceHour24 = false),
        )
        assertEquals(
            ResolvedTravelMode(metric = false, hour24 = false),
            TravelModeResolver.resolve(TravelModeSetting.AUTO, "US", deviceMetric = true, deviceHour24 = true),
        )
        assertEquals(
            ResolvedTravelMode(metric = false, hour24 = false),
            TravelModeResolver.resolve(TravelModeSetting.AUTO, "GB", deviceMetric = true, deviceHour24 = true),
        )
        // Manual overrides always win, immediately.
        assertEquals(
            ResolvedTravelMode(metric = true, hour24 = true),
            TravelModeResolver.resolve(TravelModeSetting.MANUAL_METRIC, "US", deviceMetric = false, deviceHour24 = false),
        )
        assertEquals(
            ResolvedTravelMode(metric = false, hour24 = false),
            TravelModeResolver.resolve(TravelModeSetting.MANUAL_IMPERIAL, "CZ", deviceMetric = true, deviceHour24 = true),
        )
        // OFF keeps the device's own units/clock exactly.
        assertEquals(
            ResolvedTravelMode(metric = false, hour24 = true),
            TravelModeResolver.resolve(TravelModeSetting.OFF, "US", deviceMetric = false, deviceHour24 = true),
        )
        assertEquals(TravelModeSetting.OFF, TravelModeSetting.of("bogus"))
        assertEquals(TravelModeSetting.AUTO, TravelModeSetting.of("auto"))
    }

    @Test
    fun borderHysteresisNeedsDistanceOrDwellBeforeSwitching() {
        val tracker = BorderHysteresisTracker()
        val t0 = 1_000_000L
        // Metric → imperial candidate (US): short hops must NOT flicker.
        assertFalse(tracker.update("US", movedMeters = 500.0, nowMillis = t0, currentImperial = false))
        assertFalse(tracker.update("US", movedMeters = 500.0, nowMillis = t0 + 10_000L, currentImperial = false))
        assertFalse(tracker.update("US", movedMeters = 500.0, nowMillis = t0 + 20_000L, currentImperial = false))
        // Crossing back to metric country cancels the candidate.
        assertFalse(tracker.update("CZ", movedMeters = 100.0, nowMillis = t0 + 30_000L, currentImperial = false))
        // Sustained distance (≥5 km) switches cleanly.
        assertFalse(tracker.update("US", movedMeters = 2_000.0, nowMillis = t0 + 40_000L, currentImperial = false))
        assertFalse(tracker.update("US", movedMeters = 2_000.0, nowMillis = t0 + 50_000L, currentImperial = false))
        assertTrue(tracker.update("US", movedMeters = 1_500.0, nowMillis = t0 + 60_000L, currentImperial = false))
        // …and back via dwell (≥120 s stationary in the new country).
        assertTrue(tracker.update("CZ", movedMeters = 0.0, nowMillis = t0 + 70_000L, currentImperial = true))
        assertTrue(tracker.update("CZ", movedMeters = 0.0, nowMillis = t0 + 100_000L, currentImperial = true))
        assertFalse(tracker.update("CZ", movedMeters = 0.0, nowMillis = t0 + 190_000L, currentImperial = true))
    }

    // ---- G20 simulation ----

    private val simLine = listOf(LatLng(49.590, 17.250), LatLng(49.600, 17.260), LatLng(49.610, 17.270))

    @Test
    fun simulationStepsPausesSpeedsAndFinishes() {
        var state = RouteSimulationEngine.started("Home", "r1")
        assertTrue(state.active)
        val duration = 100.0 // seconds for the whole line at 1×
        val (s1, step1) = RouteSimulationEngine.step(simLine, duration, state, deltaMs = 10_000L)
        state = s1
        assertTrue(step1 != null && step1.alongMeters > 0.0)
        assertTrue(step1!!.bearing in 0.0..360.0)

        // Pause freezes advancement completely.
        state = RouteSimulationEngine.toggledPause(state)
        val (sPaused, pausedStep) = RouteSimulationEngine.step(simLine, duration, state, deltaMs = 60_000L)
        assertEquals(null, pausedStep)
        assertEquals(state.alongMeters, sPaused.alongMeters)
        state = RouteSimulationEngine.toggledPause(sPaused)
        assertFalse(state.paused)

        // Speed cycles 1→2→4→8→1.
        state = RouteSimulationEngine.cycledSpeed(state); assertEquals(2, state.speedMultiplier)
        state = RouteSimulationEngine.cycledSpeed(state); assertEquals(4, state.speedMultiplier)
        state = RouteSimulationEngine.cycledSpeed(state); assertEquals(8, state.speedMultiplier)
        state = RouteSimulationEngine.cycledSpeed(state); assertEquals(1, state.speedMultiplier)

        // Run to completion deterministically.
        var guard = 0
        while (!state.finished && guard++ < 500) {
            val (next, step) = RouteSimulationEngine.step(simLine, duration, state, deltaMs = 1_000L)
            state = next
            if (step?.finished == true) break
        }
        assertTrue(state.finished)
        assertTrue(state.alongMeters > 0.0)

        // Clean exit resets everything a fresh start would.
        val stopped = RouteSimulationEngine.stopped(state)
        assertFalse(stopped.active)
        assertEquals(0.0, stopped.alongMeters)
        assertEquals(1, stopped.speedMultiplier)
        assertFalse(stopped.finished)
    }

    @Test
    fun simulationIsolationBlocksEveryLiveSurface() {
        assertTrue(SimulationIsolationPolicy.blocksRealGps(simulationActive = true))
        assertTrue(SimulationIsolationPolicy.blocksTripHistory(simulationActive = true, simulatedTrip = false))
        assertTrue(SimulationIsolationPolicy.blocksTripHistory(simulationActive = false, simulatedTrip = true))
        assertTrue(SimulationIsolationPolicy.blocksLiveSharing(simulationActive = true))
        assertTrue(SimulationIsolationPolicy.blocksParkingSave(simulationActive = true))
        assertTrue(SimulationIsolationPolicy.blocksIncidentReporting(simulationActive = true))
        assertTrue(SimulationIsolationPolicy.blocksLiveProbes(simulationActive = true))
        assertFalse(SimulationIsolationPolicy.blocksRealGps(simulationActive = false))
        assertFalse(SimulationIsolationPolicy.blocksTripHistory(simulationActive = false, simulatedTrip = false))
        val state = RouteSimulationState(active = true, speedMultiplier = 2)
        assertEquals("SIMULATION · 2×", SimulationIsolationPolicy.bannerLabel(state, czech = false))
        assertEquals("SIMULACE · 2×", SimulationIsolationPolicy.bannerLabel(state, czech = true))
    }

    @Test
    fun settingsContractG6AppendOnly() {
        val keys = SettingsPreferenceContract.specs.map { it.key }
        assertEquals(
            listOf(
                "placeCollections", "travelMode", "navMetrics", "locationMarkerStyle",
                "aiEnabled", "aiEngine", "aiWifiOnly", "transitStopModes", "transitVehicleSource", "fuelGrade",
            ),
            keys.takeLast(10),
        )
        assertEquals("[]", SettingsPreferenceContract.spec("placeCollections")?.defaultValue)
        assertEquals("off", SettingsPreferenceContract.spec("travelMode")?.defaultValue)
        assertEquals("evProfile", keys[keys.lastIndex - 10])
        assertTrue(SettingsPreferenceContract.validate())
    }
}
