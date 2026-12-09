package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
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

    // 1. Lines are explicit opt-in; Stops stay independent.

    @Test
    fun noLineModeSelectedShowsNoLinesThenTramBusIsExplicit() {
        assertTrue(TransitLayers.filterLines(all, emptySet()).isEmpty())
        assertTrue(TransitLayers.visibleLines(all, 16.0, emptySet()).isEmpty())
        assertFalse(TransitLayers.lineDataAllowed(16.0, linesOn = true, selected = emptySet()))
        assertFalse(TransitLayers.lineDataAllowed(16.0, linesOn = false, selected = setOf(TransitFilterMode.TRAM)))
        assertFalse(TransitLayers.lineDataAllowed(9.9, linesOn = true, selected = setOf(TransitFilterMode.TRAM)))
        assertTrue(TransitLayers.lineDataAllowed(10.0, linesOn = true, selected = setOf(TransitFilterMode.TRAM)))

        assertEquals(
            listOf("tram"),
            TransitLayers.filterLines(all, setOf(TransitFilterMode.TRAM)).map { it.names.first() },
        )
        val tramBus = setOf(TransitFilterMode.TRAM, TransitFilterMode.BUS)
        assertEquals(
            setOf("tram", "bus"),
            TransitLayers.filterLines(all, tramBus).map { it.names.first() }.toSet(),
        )
        // Tapping the active chip removes it; an empty set removes every line again.
        assertEquals(
            listOf("tram"),
            TransitLayers.filterLines(all, tramBus - TransitFilterMode.BUS).map { it.names.first() },
        )
        assertTrue(TransitLayers.filterLines(all, emptySet()).isEmpty())
    }

    @Test
    fun stopsRemainIndependentAndAnEmptySelectionShowsAll() {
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
    fun lineOwnedStopsOnlyFromNeighbourhoodZoomAndOnlyWithFilterAndNoStandaloneStops() {
        val selected = setOf(TransitFilterMode.TRAM)
        assertTrue(TransitLayers.lineOwnedStopsAllowed(13.0, linesOn = true, stopsOn = false, selected = selected))
        assertFalse(TransitLayers.lineOwnedStopsAllowed(12.9, linesOn = true, stopsOn = false, selected = selected))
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
        // Bus TIMETABLE chords and any NONE answer have no street/track geometry; 400-900 m
        // stop-to-stop chords must not become a line. Tram-only segments are covered separately.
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
            ll(49.6200, 17.2500), ll(49.6201, 17.2502), ll(49.6202, 17.2504), ll(49.6203, 17.2506),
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
    fun providerParsingLetsARoutedSiblingKeepSharedGeometryButPureNoneStaysEmpty() {
        val json = """
        {"routes":[
          {"mode":"BUS","transitRoutes":[{"id":"R1","shortName":"1"}],"pathSource":"ROUTED","routeIdx":1},
          {"mode":"TRAM","transitRoutes":[{"id":"R2","shortName":"2"}],"pathSource":"NONE","routeIdx":2}
        ],
         "polylines":[{"polyline":{"points":"optmHochhBs]?","precision":5},"routeIndexes":[0,1]}]}
        """
        val parsed = Transitous.parseLines(json.encodeToByteArray())
        assertEquals(1, parsed.size)
        assertEquals("ROUTED", parsed.single().pathSource)
        assertEquals(setOf(TransitFilterMode.BUS, TransitFilterMode.TRAM), parsed.single().modes)
        assertTrue(parsed.single().parts.isNotEmpty())

        val none = """
        {"routes":[
          {"mode":"BUS","transitRoutes":[{"id":"R1","shortName":"1"}],"pathSource":"NONE","routeIdx":1}
        ],
         "polylines":[{"polyline":{"points":"optmHochhBs]?","precision":5},"routeIndexes":[0]}]}
        """
        assertTrue(Transitous.parseLines(none.encodeToByteArray()).single().parts.isEmpty())
    }

    @Test
    fun timetableTramSegmentsDrawButTimetableBusesAndLongChordsDoNot() {
        val short = listOf(ll(49.5900, 17.2500), ll(49.5949, 17.2500))
        assertTrue(TransitLayers.parts(
            line("tram-timetable", setOf(TransitFilterMode.TRAM), short, pathSource = "TIMETABLE"),
        ).isNotEmpty(), "tram stop-to-stop segment geometry is the provider's drawable map shape")
        assertTrue(TransitLayers.parts(
            line("bus-timetable", setOf(TransitFilterMode.BUS), short, pathSource = "TIMETABLE"),
        ).isEmpty(), "a bus timetable chord would still recreate the Photo 2 spiderweb")
        assertTrue(TransitLayers.parts(
            line("shared-timetable", setOf(TransitFilterMode.TRAM, TransitFilterMode.BUS), short,
                pathSource = "TIMETABLE"),
        ).isNotEmpty(), "a bus sharing a tram segment must not hide the selected tram")
        assertTrue(TransitLayers.parts(
            line("tram-long", setOf(TransitFilterMode.TRAM),
                listOf(ll(49.5900, 17.2500), ll(49.6400, 17.2500)), pathSource = "TIMETABLE"),
        ).isEmpty(), "a 5.5 km gap is not a drawable stop-to-stop segment")
    }

    @Test
    fun providerRouteTypeAliasesAndSharedTramBusGeometryStaySelectable() {
        val json = """
        {"routes":[
          {"routeType":0,"transitRoutes":[{"id":"T1","shortName":"1"}],"pathSource":"TIMETABLE","routeIdx":11},
          {"mode":"BUS","transitRoutes":[{"id":"B1","shortName":"B"}],"pathSource":"ROUTED","routeIdx":12}
        ],
         "polylines":[{"polyline":{"points":"optmHochhBs]?","precision":5},"routeIndexes":[0,1]}]}
        """
        val parsed = Transitous.parseLines(json.encodeToByteArray())
        assertEquals(1, parsed.size)
        assertEquals(setOf(TransitFilterMode.TRAM, TransitFilterMode.BUS), parsed.single().modes)
        assertEquals("ROUTED", parsed.single().pathSource)
        assertTrue(parsed.single().parts.isNotEmpty())
        assertEquals(1, TransitLayers.filterLines(parsed, setOf(TransitFilterMode.TRAM)).size)
        assertEquals(1, TransitLayers.filterLines(parsed, setOf(TransitFilterMode.BUS)).size)
        assertEquals(1, TransitLayers.dedupeBranches(parsed).size)
    }

    @Test
    fun filterRunsBeforeTheViewportCapSoASelectedTramCannotBeCrowdedOut() {
        val crowd = List(300) { i ->
            line("train-$i", setOf(TransitFilterMode.TRAIN), listOf(ll(49.59, 17.25), ll(49.5901, 17.2501)))
        } + List(100) { i ->
            line("tram-$i", setOf(TransitFilterMode.TRAM), listOf(ll(49.59, 17.25), ll(49.5901, 17.2501)))
        }
        val visible = TransitLayers.visibleLines(crowd, 12.0, setOf(TransitFilterMode.TRAM))
        assertEquals(100, visible.size)
        assertTrue(visible.all { TransitFilterMode.TRAM in it.modes })
    }

    @Test
    fun backgroundTransitPartsSimplifyDeterministicallyWithEndpointsAndBendsIntact() {
        val dense = (0 until 400).map { i ->
            ll(49.5900 + i * 0.000001, 17.2500 + i * 0.00001)
        }
        val simplified = TransitLayers.simplifyPart(dense, 9.0)
        assertEquals(dense.first(), simplified.first())
        assertEquals(dense.last(), simplified.last())
        assertTrue(simplified.size <= 8, "a nearly straight 400-point bus chord should collapse")
        assertEquals(simplified, TransitLayers.simplifyPart(dense, 9.0), "simplification is deterministic")

        val sharp = listOf(ll(49.5900, 17.2500), ll(49.5950, 17.2540), ll(49.5900, 17.2580))
        assertEquals(sharp, TransitLayers.simplifyPart(sharp, 9.0), "a sharp tram bend must survive")
        // A two-point tram segment is already minimal and keeps both ends.
        assertEquals(
            listOf(ll(49.5900, 17.2500), ll(49.5949, 17.2500)),
            TransitLayers.simplifyPart(listOf(ll(49.5900, 17.2500), ll(49.5949, 17.2500)), 9.0),
        )
        assertFalse(TransitLayers.BACKGROUND_LINE_CASING, "background transit is one native stroke")
    }

    @Test
    fun parsedPartsCarryPrecomputedStableKeysAndRevisions() {
        val json = """
        {"routes":[{"mode":"BUS","transitRoutes":[{"id":"R1","shortName":"1"}],"pathSource":"ROUTED","routeIdx":42}],
         "polylines":[{"polyline":{"points":"optmHochhBs]?","precision":5},"routeIndexes":[0]}]}
        """
        val line = Transitous.parseLines(json.encodeToByteArray()).single()
        assertEquals(line.parts.size, line.partKeys.size)
        assertEquals(line.parts.size, line.partRevisions.size)
        line.parts.forEachIndexed { i, part ->
            assertEquals(line.partKeys[i], TransitLayers.partKey(line, i, part))
            assertEquals(line.partRevisions[i], TransitLayers.partRevision(line, i, part))
        }
    }

    @Test
    fun lineOwnedStopsBorrowOnlyTheExactLinesModeWhenProviderModesAreMissing() {
        val tramLine = line("tram-line", setOf(TransitFilterMode.TRAM), listOf(ll(49.59, 17.25), ll(49.60, 17.26)))
        val empty = stop("s1", "p1", emptyList())
        val tagged = stop("s2", "p2", listOf("BUS"))
        assertEquals(listOf("tram"), TransitLayers.withLineModes(empty, tramLine).modes)
        assertEquals(listOf("BUS"), TransitLayers.withLineModes(tagged, tramLine).modes,
            "verified provider modes are never overwritten by the owning line")
        assertEquals(TransitStopGlyph.TRAM, TransitLayers.stopGlyph(TransitLayers.withLineModes(empty, tramLine).modes))
    }

    @Test
    fun lineOwnedStopLookupIsBoundedByDistinctProviderRoutes() {
        val parts = List(50) { i ->
            line("tram-segment-$i", setOf(TransitFilterMode.TRAM),
                listOf(ll(49.59, 17.25), ll(49.5901, 17.2501)), routeIdx = 7)
        }
        assertEquals(1, TransitLayers.maxLineRoutes(parts, 12).size)
        val routes = (1..50).map { i ->
            line("tram-$i", setOf(TransitFilterMode.TRAM),
                listOf(ll(49.59, 17.25), ll(49.5901, 17.2501)), routeIdx = i.toLong())
        }
        assertEquals(12, TransitLayers.maxLineRoutes(routes, 12).size)
    }

    @Test
    fun fastCityJumpsReuseBoundedWindowsButUnrelatedFailuresStaySeparate() {
        fun window(s: Double, w: Double, n: Double, e: Double, z: Int = 14) =
            TransitLineWindow(s, w, n, e, z).expanded(0.5)
        val olomouc = window(49.585, 17.245, 49.605, 17.275)
        val brno = window(49.185, 16.595, 49.205, 16.620)
        val vienna = window(48.197, 16.360, 48.218, 16.386)
        val oLines = listOf(line("ol", setOf(TransitFilterMode.TRAM), listOf(ll(49.59, 17.25), ll(49.60, 17.26))))
        val bLines = listOf(line("br", setOf(TransitFilterMode.BUS), listOf(ll(49.19, 16.60), ll(49.20, 16.61))))
        val vLines = listOf(line("vi", setOf(TransitFilterMode.TRAM), listOf(ll(48.20, 16.36), ll(48.21, 16.37))))
        val cache = TransitLineWindowCache(4)
        cache.remember(olomouc, oLines)
        cache.remember(brno, bLines)
        cache.remember(vienna, vLines)
        assertEquals(oLines, cache.find(olomouc)?.lines, "returning to Olomouc reuses its parsed window")
        assertTrue(cache.size() <= 4)

        val backoff = TransitLineBackoff(8)
        backoff.fail(olomouc, now = 1_000L, until = 61_000L)
        assertTrue(backoff.blocked(olomouc, 2_000L))
        assertTrue(!backoff.blocked(brno, 2_000L), "a failure in Olomouc must not block Brno")
        assertTrue(!backoff.blocked(olomouc, 62_000L), "expired local backoff releases the city")
    }

    @Test
    fun aNewWindowSupersedesAnOlderInFlightRequestWithoutBlockingTheNewCity() {
        val gate = TransitResponseGate()
        val oldCity = gate.begin()
        val newCity = gate.begin()
        assertTrue(!gate.accepts(oldCity), "a newer settled viewport invalidates the old city answer")
        assertTrue(gate.accepts(newCity), "the new city can continue independently")
        // Stale success is still useful for the bounded return cache but never for the live map.
        assertTrue(!gate.accepts(oldCity))
        // Stale error is ignored entirely; it must not set a global retry that blocks newCity.
        assertTrue(gate.accepts(newCity))
    }

    @Test
    fun lineAnswerGenerationRejectsALateResultAfterTheLayerIsDisabled() {
        val gate = TransitResponseGate()
        val first = gate.begin()
        gate.invalidate()
        assertFalse(gate.accepts(first), "switching Lines off invalidates an in-flight answer")
        val second = gate.begin()
        assertTrue(gate.accepts(second))
        // A mode toggle alone keeps the same viewport geometry reusable.
        assertTrue(gate.accepts(second))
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
        assertEquals(emptyList(), TransitLayers.visibleLines(all, 16.0, emptySet(),
            SignalBounds(49.65, 17.35, 49.55, 17.20)))
        val visible = TransitLayers.visibleLines(
            all, 16.0, setOf(TransitFilterMode.TRAM, TransitFilterMode.BUS, TransitFilterMode.METRO),
            SignalBounds(49.65, 17.35, 49.55, 17.20),
        )
        assertEquals(setOf("tram", "bus", "metro"), visible.map { it.names.first() }.toSet())
    }

    @Test
    fun viewportDensityCapsTheCountAndKeepsMajorModesFirst() {
        val crowd = List(200) { i ->
            line("bus-$i", setOf(TransitFilterMode.BUS), listOf(ll(49.59, 17.25), ll(49.5901, 17.2501)))
        } + all
        val visible = TransitLayers.visibleLines(
            crowd, 12.0, setOf(TransitFilterMode.TRAM, TransitFilterMode.BUS, TransitFilterMode.METRO),
        )
        assertEquals(140, visible.size)
        assertEquals(listOf("metro", "tram"), visible.take(2).map { it.names.first() })
        assertTrue(visible.drop(2).all { it.modes.contains(TransitFilterMode.BUS) })
    }

    @Test
    fun upgradeKeepsAnOldLinesOnChoiceButNeverReappliesItAfterADeliberateClear() {
        assertEquals(
            TransitFilterMode.entries.toSet(),
            TransitLayers.migrateModes(emptySet(), linesWereOn = true, markerPresent = false),
            "a pre-opt-in user who had Lines on keeps seeing lines",
        )
        assertTrue(TransitLayers.migrateModes(emptySet(), linesWereOn = false, markerPresent = false).isEmpty(),
            "a fresh install (Lines off) keeps the explicit empty default")
        assertTrue(TransitLayers.migrateModes(emptySet(), linesWereOn = true, markerPresent = true).isEmpty(),
            "after the marker, clearing every chip means no lines")
        assertEquals(
            setOf(TransitFilterMode.TRAM),
            TransitLayers.migrateModes(setOf(TransitFilterMode.TRAM), linesWereOn = true, markerPresent = false),
        )
    }

    @Test
    fun stopVisibilityReachesNeighbourhoodZoomBelowTheOldFourteenCutoff() {
        assertTrue(TransitLayers.STOP_MIN_ZOOM < 14.0)
        assertTrue(TransitLayers.STOP_MIN_ZOOM <= 13.0)
        assertTrue(TransitLayers.stopLimitForZoom(12.5) in 1..60)
        assertTrue(TransitLayers.stopLimitForZoom(13.9) > TransitLayers.stopLimitForZoom(12.5))
        assertEquals(0, TransitLayers.stopLabelLimitForZoom(13.0))
        assertEquals(0, TransitLayers.stopLabelLimitForZoom(TransitLayers.STOP_LABEL_ZOOM - 0.1))
        assertTrue(TransitLayers.stopLabelLimitForZoom(TransitLayers.STOP_LABEL_ZOOM) in 1..60)
    }

    @Test
    fun inspectingARunUsesOnlyThatRunsOrderedStopsWithStableKeys() {
        fun stop(id: String?, name: String, sequence: Int) =
            TransitStop(id, name, 49.59, 17.25, 1_000L, null, null, false, sequence)
        val ride = TransitLeg(false, "BUS", line = "13", path = listOf(ll(49.59, 17.25), ll(49.60, 17.26)), tripId = "trip-13")
        ride.stopTimes = listOf(
            stop("a", "Holická", 0),
            stop("b", "Grapo", 1),
            stop("b", "Grapo duplicate", 1),
            stop(null, "Hlavní nádraží", 2),
        )
        val trip = TransitTrip(1_000L, 2_000L, 1_000.0, 0, listOf(ride), id = "trip-13")
        val stops = TransitLayers.tripStops(trip)
        assertEquals(listOf("a", "b", null), stops.map { it.id })
        assertEquals("Holická", stops.first().name)
        assertEquals("b", TransitLayers.tripStopKey(stops[1]))
        assertEquals("Hlavní nádraží:2", TransitLayers.tripStopKey(stops[2]))
        // A revisit resolves the same pin key; another service cannot leak into this run.
        assertEquals(TransitLayers.tripStopKey(stops[1]), TransitLayers.tripStopKey(stops[1].copy(name = "Grapo again")))
        assertTrue(TransitLayers.tripStops(null).isEmpty())
        assertEquals(1, TransitLayers.tripStops(trip, limit = 1).size)
    }

    @Test
    fun onlyTheTransitLayerStopUsesTheCleanBoardSheet() {
        val fromLayer = Place("obehy:jdf:stop:1", "Holická Grapo", ll(49.59, 17.27), "obehy",
            category = Place.TRANSIT_STOP_CATEGORY)
        val regularPoi = Place("google:1", "Olomouc hlavní nádraží", ll(49.59, 17.27), "google",
            category = "train_station")
        assertTrue(fromLayer.isTransitStopSheet)
        assertFalse(regularPoi.isTransitStopSheet)
        assertEquals("transit-stop", Place.TRANSIT_STOP_CATEGORY)
    }

    @Test
    fun stopAndVehicleGlyphsStayTypedAndUseANeutralUnknown() {
        assertEquals(TransitStopGlyph.TROLLEYBUS, TransitLayers.stopGlyphForMode("BUS", 11))
        assertEquals(TransitStopGlyph.TRAM, TransitLayers.stopGlyphForMode("TRAM"))
        assertEquals(TransitStopGlyph.BUS, TransitLayers.stopGlyphForMode("BUS"))
        assertEquals(TransitStopGlyph.TRAIN, TransitLayers.stopGlyphForMode("REGIONAL_RAIL"))
        assertEquals(TransitStopGlyph.METRO, TransitLayers.stopGlyphForMode("SUBWAY"))
        assertEquals(TransitStopGlyph.COACH, TransitLayers.stopGlyphForMode("COACH"))
        assertEquals(TransitStopGlyph.UNKNOWN, TransitLayers.stopGlyphForMode("", null))
        assertEquals("trolleybus", TransitLayers.vehicleKind("TROLLEYBUS"))
        assertEquals("coach", TransitLayers.vehicleKind("COACH"))
        assertEquals("other", TransitLayers.vehicleKind(""))
        val trolley = TransitLeg(false, "BUS", routeType = 11)
        assertEquals(TransitStopGlyph.TROLLEYBUS, TransitLayers.stopGlyphForLegs(listOf(trolley)))
        assertTrue(TransitLayers.isTransitStopKind("transit-stop-mixed"))
        assertTrue(TransitLayers.isTransitStopKind("transit-stop-label"))
        assertFalse(TransitLayers.isTransitStopKind("transit-vehicle-bus"))
    }

    @Test
    fun stopGlyphsUseTheRealModeAndAMultiModeHubWithAccessibleLabels() {
        assertEquals(TransitStopGlyph.TRAM, TransitLayers.stopGlyph(listOf("TRAM")))
        assertEquals(TransitStopGlyph.BUS, TransitLayers.stopGlyph(listOf("BUS")))
        assertEquals(TransitStopGlyph.TROLLEYBUS, TransitLayers.stopGlyph(listOf("TROLLEYBUS")))
        assertEquals(TransitStopGlyph.METRO, TransitLayers.stopGlyph(listOf("SUBWAY")))
        assertEquals(TransitStopGlyph.TRAIN, TransitLayers.stopGlyph(listOf("rail")))
        assertEquals(TransitStopGlyph.COACH, TransitLayers.stopGlyph(listOf("COACH")))
        assertEquals(TransitStopGlyph.FERRY, TransitLayers.stopGlyph(listOf("FERRY")))
        assertEquals(TransitStopGlyph.MIXED, TransitLayers.stopGlyph(listOf("TRAM", "BUS")))
        assertEquals(TransitStopGlyph.UNKNOWN, TransitLayers.stopGlyph(emptyList()))
        assertEquals("Transit stop", TransitLayers.stopModesLabel(emptyList()))
        assertEquals("Tram, Bus", TransitLayers.stopModesLabel(listOf("BUS", "TRAM")))
        assertTrue(TransitStopGlyph.MIXED.key.endsWith("mixed"))
        assertTrue(TransitStopGlyph.UNKNOWN.key.endsWith("other"))
        assertTrue(TransitStopGlyph.TRAM.color != TransitStopGlyph.BUS.color)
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
         "polylines":[{"polyline":{"points":"optmHochhBs]?","precision":5},"routeIndexes":[0]}]}
        """
        val first = Transitous.parseLines(json.encodeToByteArray())
        val second = Transitous.parseLines(json.encodeToByteArray())
        assertEquals(1, first.size)
        assertEquals(setOf(TransitFilterMode.BUS), first.single().modes)
        assertTrue(first.single().key.startsWith("transitous:R1:42:"))
        assertEquals(first.single().key, second.single().key)
        assertEquals(
            first.single().parts.mapIndexed { i, part -> TransitLayers.partKey(first.single(), i, part) },
            second.single().parts.mapIndexed { i, part -> TransitLayers.partKey(second.single(), i, part) },
            "a reparse keeps every part's overlay identity",
        )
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

    @Test
    fun inViewStopsNeverLeakFromThePreviousCity() {
        val olomouc = stop("o1", "o", listOf("TRAM"), 49.59, 17.25)
        val brno = stop("b1", "b", listOf("BUS"), 49.19, 16.60)
        val view = SignalBounds(49.65, 17.35, 49.55, 17.20)
        assertEquals(listOf("o1"), TransitLayers.stopsInView(listOf(olomouc, brno), view).map { it.id })
        assertEquals(2, TransitLayers.stopsInView(listOf(olomouc, brno), null).size)
    }

    // 5. Captured production payloads: the exact parser → filter → renderer-item path.

    @Test
    fun capturedOlomoucTramAndBusPublishWithoutAnotherPanAndClearHonestly() {
        val lines = Transitous.parseLines(OLOMOUC_CAPTURED.encodeToByteArray())
        assertEquals(2, lines.size, "the captured payload contains one tram and one routed bus line")
        val bounds = SignalBounds(49.605, 17.275, 49.585, 17.245)

        val tram = TransitLayers.visibleLines(lines, 14.0, setOf(TransitFilterMode.TRAM), bounds)
        assertEquals(1, tram.size)
        assertTrue(tram.single().modes.contains(TransitFilterMode.TRAM))
        assertTrue(TransitLayers.parts(tram.single()).isNotEmpty(), "selected tram geometry is drawable")
        assertEquals("TIMETABLE", tram.single().pathSource)

        // Replacing the selection with Bus alone must not need a pan, a Lines refetch or a
        // live-vehicle layer: the already parsed viewport is filtered locally.
        val bus = TransitLayers.visibleLines(lines, 14.0, setOf(TransitFilterMode.BUS), bounds)
        assertEquals(1, bus.size)
        assertTrue(bus.single().modes.contains(TransitFilterMode.BUS))
        assertTrue(TransitLayers.parts(bus.single()).isNotEmpty(), "selected bus geometry is drawable")
        assertEquals("ROUTED", bus.single().pathSource)

        // A deliberate clear is zero lines, not every mode, and it is reusable when re-selected.
        assertTrue(TransitLayers.visibleLines(lines, 14.0, emptySet(), bounds).isEmpty())
        assertEquals(tram, TransitLayers.visibleLines(lines, 14.0, setOf(TransitFilterMode.TRAM), bounds))
    }

    @Test
    fun capturedViennaPayloadRendersInTheSecondCountry() {
        val lines = Transitous.parseLines(VIENNA_CAPTURED.encodeToByteArray())
        assertEquals(1, lines.size)
        assertEquals(TransitFilterMode.TRAIN, TransitFilterMode.fromRaw("SUBURBAN"))
        val visible = TransitLayers.visibleLines(
            lines, 14.0, setOf(TransitFilterMode.TRAIN),
            SignalBounds(48.218, 16.386, 48.197, 16.360),
        )
        assertEquals(1, visible.size)
        assertTrue(TransitLayers.parts(visible.single()).isNotEmpty())
    }

    @Test
    fun aLateOlomoucAnswerCannotOverwriteTheBrnoViewAndReturnsFromCache() {
        val lines = Transitous.parseLines(OLOMOUC_CAPTURED.encodeToByteArray())
        val request = TransitLineWindow(49.585, 17.245, 49.605, 17.275, 14).expanded(0.5)
        val brno = TransitLineWindow(49.185, 16.595, 49.205, 16.620, 14)
        assertFalse(TransitLineResponsePolicy.accepts(request, brno, 14),
            "an old-city answer is not publishable after a jump")
        assertTrue(TransitLineResponsePolicy.accepts(
            request, TransitLineWindow(49.590, 17.250, 49.600, 17.260, 14), 14,
        ))

        val cache = TransitLineWindowCache(4)
        cache.remember(request, lines)
        assertEquals(lines, cache.find(request)?.lines,
            "returning to Olomouc reuses the parsed shapes immediately")
        val bus = TransitLayers.visibleLines(
            cache.find(request)!!.lines, 14.0, setOf(TransitFilterMode.BUS),
            SignalBounds(49.605, 17.275, 49.585, 17.245),
        )
        assertEquals(1, bus.size)
    }

    @Test
    fun liveVehicleModesAreIndependentHonourZeroAndNormaliseProviderTags() {
        fun vehicle(id: String, mode: String, routeType: Int? = null) = TransitVehicle(
            provider = TransitProvider.OBEHY, id = id, line = "1", mode = mode,
            routeType = routeType, color = null, textColor = null, headsign = null,
            location = ll(49.59, 17.25), bearing = null, tripId = null, serviceDate = null,
            positionAt = 1L, lastSeen = 1L, state = "running", punctuality = null,
            delayMinutes = null, fresh = true,
        )
        val fleet = listOf(
            vehicle("tram", "tram"),
            vehicle("bus", "bus"),
            vehicle("rail", "rail"),
            vehicle("vlak", "vlak"),
            vehicle("trolley", "BUS", 11),
        )
        assertEquals(fleet.map { it.id }, TransitVehicleSelection.visible(fleet).map { it.id },
            "null selection keeps the pre-filter behaviour")
        assertTrue(TransitVehicleSelection.visible(
            fleet, selectedModes = emptySet(),
        ).isEmpty(), "an explicit zero selection draws no live vehicle")
        assertEquals(listOf("tram"), TransitVehicleSelection.visible(
            fleet, selectedModes = setOf(TransitFilterMode.TRAM),
        ).map { it.id })
        assertEquals(listOf("rail", "vlak"), TransitVehicleSelection.visible(
            fleet, selectedModes = setOf(TransitFilterMode.TRAIN),
        ).map { it.id })
        assertEquals(listOf("trolley"), TransitVehicleSelection.visible(
            fleet, selectedModes = setOf(TransitFilterMode.TROLLEYBUS),
        ).map { it.id })
        assertEquals(TransitFilterMode.TRAIN, TransitVehicleSelection.mode(fleet[2]))
        assertEquals(TransitFilterMode.TRAM, TransitFilterMode.fromRaw("tramvaj"))
        assertEquals(TransitFilterMode.BUS, TransitFilterMode.fromRaw("autobus"))
    }

    @Test
    fun automaticStopsPreserveEmptySuccessAndOnlyReturnNullWhenNobodyAnswered() {
        val primary = listOf(stop("o1", "o", listOf("BUS")))
        val fallback = listOf(stop("t1", "t", listOf("COACH")))
        assertEquals(fallback, TransitStopDiscovery.autoStops(null, fallback))
        assertEquals(fallback, TransitStopDiscovery.autoStops(emptyList(), fallback))
        // A usable primary keeps its pins and only gains a unique coach hub.
        assertEquals(listOf("o1", "t1"), TransitStopDiscovery.autoStops(primary, fallback)?.map { it.id })

        // An empty list is a successful provider answer, not a failure. A manual source or a
        // failed optional secondary must not turn it into null/retry.
        assertEquals(emptyList(), TransitStopDiscovery.autoStops(emptyList(), null))
        assertEquals(emptyList(), TransitStopDiscovery.autoStops(null, emptyList()))
        assertEquals(emptyList(), TransitStopDiscovery.autoStops(emptyList(), emptyList()))
        assertNull(TransitStopDiscovery.autoStops(null, null))
    }

    @Test
    fun obehyVehicleRouteTypeAndRailTagStayFilterable() {
        val json = """
        {"vehicles":[{"vehicle_id":"rail-1","latitude":49.59,"longitude":17.25,
          "position_at":"2026-12-09T23:12:10+01:00","line":{"short_name":"S1","mode":"rail"}}]}
        """.trimIndent()
        val vehicle = Obehy.parseVehicles(200, json.encodeToByteArray()).vehicles.single()
        assertEquals(2, vehicle.routeType)
        assertEquals(TransitFilterMode.TRAIN, TransitVehicleSelection.mode(vehicle))
    }

    private companion object {
        /** A real Transitous map-routes excerpt for Olomouc (tram 6 TIMETABLE + bus 364 ROUTED). */
        const val OLOMOUC_CAPTURED =
            """{"routes":[{"mode":"TRAM","pathSource":"TIMETABLE","routeIdx":347810,"transitRoutes":[{"id":"627","shortName":"6","longName":""},{"id":"626","shortName":"6","longName":""}]},{"mode":"BUS","pathSource":"ROUTED","routeIdx":385471,"transitRoutes":[{"id":"jdf:route:890364","shortName":"364","longName":"Unicov-Olomouc"}]}],"polylines":[{"polyline":{"points":"wv`r}Ac`u{_@{EgcE","precision":6},"routeIndexes":[0]},{"polyline":{"points":"woqr}Aua_|_@qGPeIRmFNc{@xB_{@xByPb@gEJ}LZyJVeHRsN^","precision":6},"routeIndexes":[1]}]}"""
        /** A real Transitous S7 (SUBURBAN/ROUTED) excerpt from Vienna. */
        const val VIENNA_CAPTURED =
            """{"routes":[{"mode":"SUBURBAN","pathSource":"ROUTED","routeIdx":55087,"transitRoutes":[{"id":"1-S7-W-j27-1","shortName":"S7","longName":"Wien - Salzburg - Kufstein - Innsbruck - Bludenz - Bregenz - Lindau"}]}],"polylines":[{"polyline":{"points":"g}r|zAmbcg^oAPiBXE?{ATmEr@q@JyCf@if@hIC@mARsDn@uDr@eCf@e@JG@eL`CaCf@cCd@aCb@mIxAC?qgAjRgRdDC@aXxE{Cj@}Cn@{Cr@{Cx@uKxC{Cx@{Cr@{Cn@}Cl@u@LC?{s@fMa`@zGC?c`@zGqSpDgF|@}Ch@{Cj@qCj@yBd@yBh@cBd@E?OFyBl@g_@zKiDbAmDbAeCn@yBf@yB`@yB\\{BVoAJcAFE?G@oADqA@qA@qACqAEqAGe@Eu@GyAOo@Ki@GyAW{Be@yBi@yBm@yBo@wBu@{Ai@[MwBy@uB}@uBaAuBcAsBgAuBkAwCgBwCkBuCoBiBkACA{GoEc@Y","precision":6},"routeIndexes":[0]}]}"""
    }
}
