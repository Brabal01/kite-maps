package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Stage E: layer filter policy, multi-mode stations and disconnected transit geometry. */
class AuroraStageELayersTransitTests {
    private fun ll(lat: Double, lng: Double) = LatLng(lat, lng)

    private fun line(
        name: String,
        modes: Set<TransitFilterMode>,
        points: List<LatLng>,
        pathSource: String = "ROUTED",
        routeIdx: Long = name.hashCode().toLong(),
    ) = Transitous.Line(
        points = points,
        color = 0x1F6FEBL,
        metro = TransitFilterMode.METRO in modes,
        names = listOf(name),
        modes = modes,
        pathSource = pathSource,
        routeIdx = routeIdx,
        routeId = name,
        key = "transitous:$name:$routeIdx:${Geo.revision(points)}",
    )

    private val tram = line("tram", setOf(TransitFilterMode.TRAM),
        listOf(ll(49.5900, 17.2500), ll(49.5904, 17.2500), ll(49.5908, 17.2500)))
    private val bus = line("bus", setOf(TransitFilterMode.BUS),
        listOf(ll(49.5800, 17.2400), ll(49.5800, 17.2405), ll(49.5800, 17.2410)))
    private val metro = line("metro", setOf(TransitFilterMode.METRO),
        listOf(ll(49.5700, 17.2300), ll(49.5704, 17.2300), ll(49.5708, 17.2300)))
    private val all = listOf(tram, bus, metro)

    private fun stop(id: String, parent: String, modes: List<String>, lat: Double = 49.59, lng: Double = 17.25) =
        TransitStopPlace(TransitProvider.TRANSITOUS, id, parent, "Stop $id", ll(lat, lng), modes)

    // 1. The all-off default means no restriction; each chip is additive and independent.

    @Test
    fun defaultAllOffShowsAllModesThenTramBusAndToggleOff() {
        assertTrue(TransitLayers.filterLines(all, emptySet()).map { it.names.first() }.toSet() == setOf("tram", "bus", "metro"))
        assertEquals(
            listOf("tram"),
            TransitLayers.filterLines(all, setOf(TransitFilterMode.TRAM)).map { it.names.first() },
        )
        val tramBus = setOf(TransitFilterMode.TRAM, TransitFilterMode.BUS)
        assertEquals(
            setOf("tram", "bus"),
            TransitLayers.filterLines(all, tramBus).map { it.names.first() }.toSet(),
        )
        // Tapping the active chip removes it; an empty set is the all-off/no-filter state again.
        assertEquals(
            listOf("tram"),
            TransitLayers.filterLines(all, tramBus - TransitFilterMode.BUS).map { it.names.first() },
        )
        assertEquals(all, TransitLayers.filterLines(all, emptySet()))
    }

    @Test
    fun stopsFollowTheSameFilterAndClearFiltersRestoresAll() {
        val stops = listOf(
            stop("t1", "tram-parent", listOf("TRAM")),
            stop("b1", "bus-parent", listOf("BUS")),
            stop("m1", "multi-parent", listOf("TRAM", "BUS")),
        )
        assertEquals(
            listOf("m1", "t1"),
            TransitLayers.filterStops(stops, setOf(TransitFilterMode.TRAM)).map { it.id }.sorted(),
        )
        assertTrue(TransitLayers.filterStops(stops, emptySet()).containsAll(stops))
    }

    @Test
    fun oneParentStationWithSeveralModesIsDrawnOnceWithMergedModes() {
        val parent = listOf(
            stop("p1", "station-1", listOf("TRAM")),
            stop("p2", "station-1", listOf("BUS")),
            stop("p3", "station-2", listOf("METRO")),
        )
        val deduped = TransitLayers.dedupeStops(parent)
        assertEquals(2, deduped.size)
        val station = deduped.first { it.parentId == "station-1" }
        assertEquals(setOf("TRAM", "BUS"), station.modes.toSet())
        // The tap identity stays a provider stop pin and is not duplicated per platform.
        assertTrue(station.pinId.startsWith("transit-place:transitous:"))
    }

    @Test
    fun lineOwnedStopsOnlyFromCityZoomAndOnlyWithFilterAndNoStandaloneStops() {
        val selected = setOf(TransitFilterMode.TRAM)
        assertTrue(TransitLayers.lineOwnedStopsAllowed(14.0, linesOn = true, stopsOn = false, selected = selected))
        assertFalse(TransitLayers.lineOwnedStopsAllowed(13.9, linesOn = true, stopsOn = false, selected = selected))
        assertFalse(TransitLayers.lineOwnedStopsAllowed(16.0, linesOn = true, stopsOn = true, selected = selected))
        assertFalse(TransitLayers.lineOwnedStopsAllowed(16.0, linesOn = true, stopsOn = false, selected = emptySet()))
        assertFalse(TransitLayers.lineOwnedStopsAllowed(16.0, linesOn = false, stopsOn = false, selected = selected))
        assertEquals(
            listOf("p1", "p2"),
            TransitLayers.lineOwnedStops(
                listOf(stop("p1", "s1", listOf("TRAM")), stop("p2", "s2", listOf("BUS"))),
            ).map { it.id }.sorted(),
        )
    }

    // 2. Photo 2: a provider gap becomes separate parts; no line connects the gap.

    @Test
    fun aDisconnectedProviderShapeBecomesStablePartsWithNoConnector() {
        val a = listOf(ll(49.590, 17.250), ll(49.591, 17.250), ll(49.592, 17.250))
        val b = listOf(ll(49.650, 17.300), ll(49.651, 17.300), ll(49.652, 17.300))
        val shape = line("gap", setOf(TransitFilterMode.TRAM), a + b)
        val parts = TransitLayers.parts(shape)
        assertEquals(2, parts.size)
        assertTrue(parts.all { it.size >= 2 })
        assertTrue(parts[0].all { it.lat < 49.60 } && parts[1].all { it.lat > 49.64 })
        assertNotEquals(
            TransitLayers.partKey(shape, 0, parts[0]),
            TransitLayers.partKey(shape, 1, parts[1]),
        )
        // Re-parsing the same provider object gives the same part keys; a list index is not used.
        val again = TransitLayers.parts(shape.copy(parts = emptyList()))
        assertEquals(
            parts.mapIndexed { i, p -> TransitLayers.partKey(shape, i, p) },
            again.mapIndexed { i, p -> TransitLayers.partKey(shape, i, p) },
        )
    }

    // Olomouc-scale stop-to-stop hops: 445 m, 667 m and 890 m.
    private val olomoucStopHops = listOf(
        ll(49.5900, 17.2500), ll(49.5940, 17.2500), ll(49.6000, 17.2500), ll(49.6080, 17.2500),
    )

    @Test
    fun unroutedStopToStopChordsAreNeverDrawnAsPhoto2Spiderweb() {
        // TIMETABLE and NONE have no street/track geometry; 400-900 m chords must produce no line.
        assertTrue(TransitLayers.parts(
            line("ol-timetable", setOf(TransitFilterMode.BUS), olomoucStopHops, pathSource = "TIMETABLE"),
        ).isEmpty())
        assertTrue(TransitLayers.parts(
            line("ol-none", setOf(TransitFilterMode.TRAM), olomoucStopHops, pathSource = "NONE"),
        ).isEmpty())
        // Blank/unknown provenance may not pass the same sparse chords off as local street geometry.
        assertTrue(TransitLayers.parts(
            line("ol-unknown", setOf(TransitFilterMode.BUS), olomoucStopHops, pathSource = ""),
        ).isEmpty())
    }

    @Test
    fun aDenseRoutedStreetPolylineRendersIntactAndSplitsAtAnImplausibleJump() {
        val first = listOf(
            ll(49.5900, 17.2500), ll(49.5901, 17.2502), ll(49.5902, 17.2504), ll(49.5903, 17.2506),
        )
        val second = listOf(
            ll(49.5960, 17.2500), ll(49.5961, 17.2502), ll(49.5962, 17.2504), ll(49.5963, 17.2506),
        )
        val intact = TransitLayers.parts(
            line("ol-dense", setOf(TransitFilterMode.TRAM), first, pathSource = "ROUTED"),
        )
        assertEquals(1, intact.size)
        assertEquals(first, intact.single())
        val split = TransitLayers.parts(
            line("ol-two-branches", setOf(TransitFilterMode.TRAM), first + second, pathSource = "ROUTED"),
        )
        assertEquals(2, split.size)
        assertEquals(first, split[0])
        assertEquals(second, split[1])
    }

    @Test
    fun providerParsingKeepsNoneAndSharedUnroutedGeometryUnrouted() {
        val json = """
        {"routes":[
          {"mode":"BUS","transitRoutes":[{"id":"R1","shortName":"1"}],"pathSource":"ROUTED","routeIdx":1},
          {"mode":"TRAM","transitRoutes":[{"id":"R2","shortName":"2"}],"pathSource":"NONE","routeIdx":2}
        ],
         "polylines":[{"polyline":{"points":"_p~iF~ps|U_ulLnnqC_mqNvxq`@","precision":5},"routeIndexes":[0,1]}]}
        """
        val parsed = Transitous.parseLines(json.encodeToByteArray())
        assertEquals(1, parsed.size)
        assertEquals("NONE", parsed.single().pathSource)
        assertTrue(parsed.single().parts.isEmpty())
    }

    @Test
    fun aLineWithoutValidPartsIsNotDrawableButKeepsItsIdentityForTheSource() {
        val gap = line("timetable-gap", setOf(TransitFilterMode.TRAIN),
            listOf(ll(49.59, 17.25), ll(50.10, 17.80)), pathSource = "TIMETABLE")
        assertTrue(TransitLayers.parts(gap).isEmpty())
        assertTrue(TransitLayers.lineKey(gap).startsWith("transitous:timetable-gap:"))
    }

    @Test
    fun aReversedDuplicateBranchIsDrawnOnce() {
        val forward = line("same", setOf(TransitFilterMode.TRAM), listOf(ll(49.59, 17.25), ll(49.60, 17.26)))
        val reverse = line("same", setOf(TransitFilterMode.TRAM), listOf(ll(49.60, 17.26), ll(49.59, 17.25)))
        assertEquals(1, TransitLayers.dedupeBranches(listOf(forward, reverse)).size)
    }

    @Test
    fun viewportDensityKeepsLocalAndMajorLinesPredictably() {
        assertEquals(emptyList(), TransitLayers.visibleLines(all, 9.9, emptySet()))
        val visible = TransitLayers.visibleLines(all, 16.0, emptySet(), SignalBounds(49.65, 17.35, 49.55, 17.20))
        assertEquals(setOf("tram", "bus", "metro"), visible.map { it.names.first() }.toSet())
    }

    @Test
    fun viewportDensityCapsTheCountAndKeepsMajorModesFirst() {
        val crowd = List(200) { i ->
            line("bus-$i", setOf(TransitFilterMode.BUS), listOf(ll(49.59, 17.25), ll(49.5901, 17.2501)))
        } + all
        val visible = TransitLayers.visibleLines(crowd, 12.0, emptySet())
        assertEquals(140, visible.size)
        assertEquals(listOf("metro", "tram"), visible.take(2).map { it.names.first() })
        assertTrue(visible.drop(2).all { it.modes.contains(TransitFilterMode.BUS) })
    }

    // 3. The basemap grid is one choice; terrain and 3D stay independent.

    @Test
    fun theBasemapGridShowsExactlyOneActiveChoice() {
        assertEquals(BasemapChoice.DEFAULT, BasemapChoice.of(satellite = false))
        assertEquals(BasemapChoice.SATELLITE, BasemapChoice.of(satellite = true))
        assertEquals(setOf(false, true), BasemapChoice.entries.map { it.satellite }.toSet())
        assertEquals(2, BasemapChoice.entries.map { it.label }.toSet().size)
        // The display toggles are not basemap choices.
        assertEquals(MapLook.TILTED, MapLook.of(null))
        assertEquals(MapLook.FLAT, MapLook.TILTED.next)
    }

    // 4. Provider tags classify coach and trolleybus without treating them as a city bus.

    @Test
    fun providerLineParsingKeepsModesAndAStablePerPartKey() {
        val json = """
        {"routes":[{"mode":"BUS","transitRoutes":[{"id":"R1","shortName":"1"}],"pathSource":"ROUTED","routeIdx":42}],
         "polylines":[{"polyline":{"points":"_p~iF~ps|U_ulLnnqC_mqNvxq`@","precision":5},"routeIndexes":[0]}]}
        """
        val first = Transitous.parseLines(json.encodeToByteArray())
        val second = Transitous.parseLines(json.encodeToByteArray())
        assertEquals(1, first.size)
        assertEquals(setOf(TransitFilterMode.BUS), first.single().modes)
        assertTrue(first.single().key.startsWith("transitous:R1:42:"))
        assertEquals(first.single().key, second.single().key)
    }

    @Test
    fun routeDetailsStopsKeepOneProviderParentAndAStablePin() {
        val json = """
        {"stops":[
          {"name":"Envelopa","stopId":"p1","parentId":"station","lat":49.5890,"lon":17.2620},
          {"name":"Envelopa","stopId":"p2","parentId":"station","lat":49.5891,"lon":17.2621}
        ]}
        """
        val stops = Transitous.parseRouteStops(json.encodeToByteArray()).orEmpty()
        assertEquals(1, stops.size)
        assertEquals("station", stops.single().parentId)
        assertEquals(TransitLayers.lineStopPin(stops.single()), stops.single().pinId)
        // Tapping a line-owned stop keeps this provider pin; closing the departure board returns to
        // the same Lines layer, where the stop is still resolved by pin rather than a list index.
        val tapped = stops.single()
        assertEquals(tapped, TransitLayers.lineOwnedStops(stops).firstOrNull { it.pinId == tapped.pinId })
    }

    @Test
    fun providerModeTagsStayDistinct() {
        assertEquals(TransitFilterMode.COACH, TransitFilterMode.fromRaw("COACH"))
        assertEquals(TransitFilterMode.COACH, TransitFilterMode.fromRaw("LONG_DISTANCE_BUS"))
        assertEquals(TransitFilterMode.TROLLEYBUS, TransitFilterMode.fromRaw("TROLLEYBUS", 11))
        assertEquals(TransitFilterMode.TRAM, TransitFilterMode.fromRaw("BUS", 0))
        assertEquals(TransitFilterMode.FERRY, TransitFilterMode.fromRaw("FERRY"))
    }
}
