package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Muse Stage A: one zoom-aware transit-map policy for both engines.
 *
 * Covers the recorded Olomouc (tram 6 TIMETABLE + bus 364 ROUTED) and Vienna (S7 SUBURBAN)
 * payloads at city vs street zoom, tram/bus separately and together, shared corridors,
 * provider/fallback colours in both themes, and route-owned/proximity stop dots.
 * Physical-device rendering remains pending (see docs/AURORA_MUSE_STAGE_A_TRANSIT_MAP.md).
 */
class AuroraStageATransitMapTests {
    private fun ll(lat: Double, lng: Double) = LatLng(lat, lng)

    /** Dense routed geometry (<=~120 m hops) so urban split rules keep the part intact. */
    private fun dense(from: LatLng, to: LatLng, steps: Int = 12): List<LatLng> =
        (0..steps).map { i ->
            val f = i.toDouble() / steps
            ll(from.lat + (to.lat - from.lat) * f, from.lng + (to.lng - from.lng) * f)
        }

    private fun line(
        name: String,
        modes: Set<TransitFilterMode>,
        points: List<LatLng>,
        color: Long = 0x1F6FEBL,
        colorIsFallback: Boolean = false,
        vehicle: TransitLeg.Vehicle = TransitLeg.Vehicle.BUS,
        routeIdx: Long = name.hashCode().toLong(),
    ) = Transitous.Line(
        points = points,
        color = color,
        metro = TransitFilterMode.METRO in modes,
        names = listOf(name),
        vehicle = vehicle,
        modes = modes,
        pathSource = "ROUTED",
        routeIdx = routeIdx,
        routeId = name,
        key = "transitous:$name:$routeIdx:${Geo.revision(points)}",
        colorIsFallback = colorIsFallback,
    )

    private fun stop(id: String, modes: List<String>, at: LatLng) =
        TransitStopPlace(TransitProvider.TRANSITOUS, id, "parent-$id", "Stop $id", at, modes)

    @Test
    fun bandsAndThinWidthsTransitionWithZoomUnderOneCurve() {
        assertEquals(TransitZoomBand.CITY, TransitLayers.bandFor(10.0))
        assertEquals(TransitZoomBand.CITY, TransitLayers.bandFor(12.4))
        assertEquals(TransitZoomBand.DISTRICT, TransitLayers.bandFor(12.5))
        assertEquals(TransitZoomBand.DISTRICT, TransitLayers.bandFor(14.4))
        assertEquals(TransitZoomBand.STREET, TransitLayers.bandFor(14.5))

        val metro = line("m", setOf(TransitFilterMode.METRO), dense(ll(49.59, 17.25), ll(49.60, 17.26)))
        val tram = line("t", setOf(TransitFilterMode.TRAM), dense(ll(49.59, 17.25), ll(49.60, 17.26)))
        val bus = line("b", setOf(TransitFilterMode.BUS), dense(ll(49.59, 17.25), ll(49.60, 17.26)))
        val coach = line("c", setOf(TransitFilterMode.COACH), dense(ll(49.59, 17.25), ll(49.60, 17.26)))
        // Thin, consistent, mode-ordered reference widths at zoom 14.
        assertTrue(TransitLayers.lineBaseWidth(metro) > TransitLayers.lineBaseWidth(tram))
        assertTrue(TransitLayers.lineBaseWidth(tram) > TransitLayers.lineBaseWidth(bus))
        assertTrue(TransitLayers.lineBaseWidth(bus) > TransitLayers.lineBaseWidth(coach))
        assertTrue(TransitLayers.lineBaseWidth(metro) <= 2.6)
        // Slightly more prominent at street zoom through the shared curve both engines use.
        assertTrue(TransitLayers.lineWidthAt(tram, 11.0) < TransitLayers.lineWidthAt(tram, 16.0))
        assertEquals(
            TransitLayers.lineWidthAt(tram, 16.0),
            RouteLineScale.width(TransitLayers.lineBaseWidth(tram), 16.0),
            1e-9,
            "Apple (base x RouteLineScale) and MapLibre (expression stops) converge on one width",
        )
        assertTrue(TransitLayers.isTrunk(tram))
        assertFalse(TransitLayers.isTrunk(bus))
        assertFalse(TransitLayers.isTrunk(coach))
    }

    @Test
    fun capturedOlomoucCountsAndLabelsCityVsStreetTramAndBusSeparately() {
        val lines = Transitous.parseLines(OLOMOUC_CAPTURED.encodeToByteArray())
        val bounds = SignalBounds(49.605, 17.275, 49.585, 17.245)
        val both = TransitLayers.visibleLines(
            lines, 14.0, setOf(TransitFilterMode.TRAM, TransitFilterMode.BUS), bounds,
        )
        assertEquals(2, both.size, "captured Olomouc payload: one tram + one bus line")
        assertTrue(both.flatMap { TransitLayers.parts(it) }.isNotEmpty())

        // City overview (zoom 11): only the tram trunk is numbered; bus joins at street zoom.
        val cityPlan = TransitLayers.lineLabelPlan(both, 11.0)
        assertEquals(listOf("6"), cityPlan.map { it.name })
        assertEquals(1, cityPlan.single().tier)
        val streetPlan = TransitLayers.lineLabelPlan(both, 14.5)
        assertEquals(setOf("6", "364"), streetPlan.map { it.name }.toSet())
        assertTrue(TransitLayers.lineLabelPlan(both, 10.9).isEmpty(), "no labels below trunk zoom")

        // Separately: bus alone has no city label but keeps its street label; tram keeps both.
        val busOnly = TransitLayers.visibleLines(lines, 14.0, setOf(TransitFilterMode.BUS), bounds)
        assertEquals(1, busOnly.size)
        assertTrue(TransitLayers.lineLabelPlan(busOnly, 11.0).isEmpty())
        assertEquals(listOf("364"), TransitLayers.lineLabelPlan(busOnly, 13.0).map { it.name })
        val tramOnly = TransitLayers.visibleLines(lines, 14.0, setOf(TransitFilterMode.TRAM), bounds)
        assertEquals(listOf("6"), TransitLayers.lineLabelPlan(tramOnly, 11.5).map { it.name })

        // Anchors sit on the line itself (arc-length midpoint of the longest part), within bounds.
        for (label in streetPlan) {
            assertTrue(label.anchor.lat in 49.58..49.61 && label.anchor.lng in 17.24..17.28)
        }
    }

    @Test
    fun capturedViennaTrunkLabelsAtCityZoom() {
        val lines = Transitous.parseLines(VIENNA_CAPTURED.encodeToByteArray())
        val visible = TransitLayers.visibleLines(
            lines, 11.0, setOf(TransitFilterMode.TRAIN),
            SignalBounds(48.218, 16.386, 48.197, 16.360),
        )
        assertEquals(1, visible.size)
        assertTrue(TransitLayers.isTrunk(visible.single()))
        val plan = TransitLayers.lineLabelPlan(visible, 11.0)
        assertEquals(listOf("S7"), plan.map { it.name })
        assertEquals(1, plan.single().tier)
    }

    @Test
    fun labelCapsAreOrderlyAndTrunksOverflowToStreetLabels() {
        // Lines spaced well past label separation at the test zooms (Stage D):
        // this fixture exercises the caps themselves, not the spacing rule.
        val buses = (0 until 60).map { i ->
            val lat = 49.59 + i * 0.015
            line("B$i", setOf(TransitFilterMode.BUS),
                listOf(ll(lat, 17.25), ll(lat + 0.0001, 17.2501), ll(lat + 0.0002, 17.2502)))
        }
        val busPlan = TransitLayers.lineLabelPlan(buses, 16.0)
        assertEquals(TransitLayers.LINE_LABEL_LIMIT, busPlan.size)
        assertTrue(busPlan.all { it.tier == 2 })
        assertTrue(TransitLayers.lineLabelPlan(buses, 12.0).isEmpty(), "buses never label at city zoom")

        val trams = (0 until 40).map { i ->
            val lat = 49.59 + i * 0.015
            line("T$i", setOf(TransitFilterMode.TRAM),
                listOf(ll(lat, 17.25), ll(lat + 0.0001, 17.2501), ll(lat + 0.0002, 17.2502)))
        }
        val city = TransitLayers.lineLabelPlan(trams, 12.0)
        assertEquals(TransitLayers.CITY_TRUNK_LABEL_LIMIT, city.size)
        assertTrue(city.all { it.tier == 1 })
        val street = TransitLayers.lineLabelPlan(trams, 16.0)
        assertEquals(40, street.size, "trunks past the city cap still label at street zoom")
        assertEquals(TransitLayers.CITY_TRUNK_LABEL_LIMIT, street.count { it.tier == 1 })
        assertEquals(16, street.count { it.tier == 2 })
    }

    @Test
    fun sharedCorridorKeepsEveryRealIdNameModeAndLabel() {
        val json = """
        {"routes":[
          {"mode":"TRAM","pathSource":"ROUTED","routeIdx":11,"transitRoutes":[{"id":"T1","shortName":"1"}]},
          {"mode":"BUS","pathSource":"ROUTED","routeIdx":12,"transitRoutes":[{"id":"B1","shortName":"2"}]}
        ],
         "polylines":[{"polyline":{"points":"optmHochhBs]?","precision":5},"routeIndexes":[0,1]}]}
        """.trimIndent()
        val parsed = Transitous.parseLines(json.encodeToByteArray())
        assertEquals(1, parsed.size, "one shared stroke, drawn once")
        val shared = parsed.single()
        assertEquals(setOf(TransitFilterMode.TRAM, TransitFilterMode.BUS), shared.modes)
        assertEquals(setOf("1", "2"), shared.names.toSet())
        assertEquals(listOf("T1", "B1"), shared.routeIds, "both real route ids retained in priority order")
        assertTrue(shared.key.contains("T1+B1"), "overlay identity carries both ids: ${shared.key}")
        // Each mode selection alone still finds the shared stroke (useful, honest taps).
        assertEquals(1, TransitLayers.filterLines(parsed, setOf(TransitFilterMode.TRAM)).size)
        assertEquals(1, TransitLayers.filterLines(parsed, setOf(TransitFilterMode.BUS)).size)
        assertEquals(1, TransitLayers.dedupeBranches(parsed).size)
        // Both names label the corridor, spread along it, instead of hiding behind the first.
        val plan = TransitLayers.lineLabelPlan(parsed, 13.0)
        assertEquals(setOf("1", "2"), plan.map { it.name }.toSet())
        assertNotEquals(plan[0].anchor, plan[1].anchor)
        assertEquals("Tram, Bus", TransitLayers.lineModesLabel(shared))
    }

    @Test
    fun coloursKeepRealProviderPaintWithLegibilityFloorAndSemanticFallbacks() {
        // Readable provider colours are returned exactly in both themes.
        assertEquals(0xC2410CL, TransitStyle.legibleColor(0xC2410CL, dark = false))
        // G: #1F6FEB clears asphalt but not lighter dark buildings, so it floors to #4C8CEF.
        assertEquals(0x4C8CEFL, TransitStyle.legibleColor(0x1F6FEBL, dark = true))
        assertTrue(TransitStyle.contrast(0x4C8CEFL, TransitStyle.DARK_GROUND) >= TransitStyle.MIN_LINE_CONTRAST)
        assertTrue(TransitStyle.contrast(0x4C8CEFL, 0x39434FL) >= TransitStyle.MIN_LINE_CONTRAST)
        // Dark-red provider paint on a dark ground is lifted until it reads; hue family kept.
        val lifted = TransitStyle.legibleColor(0x7A0200L, dark = true)
        assertNotEquals(0x7A0200L, lifted)
        assertTrue(TransitStyle.contrast(lifted, TransitStyle.DARK_GROUND) >= TransitStyle.MIN_LINE_CONTRAST)
        // Pale paint on a light ground is darkened until it reads.
        val darkened = TransitStyle.legibleColor(0xFDE68AL, dark = false)
        assertTrue(TransitStyle.contrast(darkened, TransitStyle.LIGHT_GROUND) >= TransitStyle.MIN_LINE_CONTRAST)
        // Deterministic per-mode fallback, coach distinct from city bus, per theme.
        assertEquals(
            TransitStyle.fallbackColor(TransitFilterMode.COACH, dark = false),
            TransitStyle.mapLineColor(
                line("coach", setOf(TransitFilterMode.COACH), dense(ll(49.59, 17.25), ll(49.60, 17.26)),
                    color = TransitStyle.fallbackColor(TransitFilterMode.COACH),
                    colorIsFallback = true, vehicle = TransitLeg.Vehicle.BUS),
                dark = false,
            ),
        )
        assertEquals(
            0x38BDF8L,
            TransitStyle.mapLineColor(
                line("coach", setOf(TransitFilterMode.COACH), dense(ll(49.59, 17.25), ll(49.60, 17.26)),
                    color = TransitStyle.fallbackColor(TransitFilterMode.COACH),
                    colorIsFallback = true, vehicle = TransitLeg.Vehicle.BUS),
                dark = true,
            ),
        )
        assertNotEquals(
            TransitStyle.fallbackColor(TransitFilterMode.BUS),
            TransitStyle.fallbackColor(TransitFilterMode.COACH),
        )
        // A parsed line with no provider colour resolves by mode, never by line number.
        val parsedCoach = Transitous.parseLines("""
        {"routes":[{"mode":"COACH","pathSource":"ROUTED","routeIdx":9,
           "transitRoutes":[{"id":"C1","shortName":"IC"}]}],
         "polylines":[{"polyline":{"points":"optmHochhBs]?","precision":5},"routeIndexes":[0]}]}
        """.trimIndent().encodeToByteArray()).single()
        assertTrue(parsedCoach.colorIsFallback)
        assertEquals(
            TransitStyle.fallbackColor(TransitFilterMode.COACH, dark = true),
            TransitStyle.mapLineColor(parsedCoach, dark = true),
        )
    }

    @Test
    fun stopMarkingUsesOwnershipProximityEndpointsAndNeverInventsStops() {
        val tram = line("tram", setOf(TransitFilterMode.TRAM),
            dense(ll(49.5900, 17.2500), ll(49.6100, 17.2700)), vehicle = TransitLeg.Vehicle.TRAM)
        val bus = line("bus", setOf(TransitFilterMode.BUS),
            dense(ll(49.5900, 17.2700), ll(49.6100, 17.2500)))
        val lines = listOf(tram, bus)
        val terminus = stop("a-terminus", listOf("TRAM"), ll(49.5900, 17.2500))
        val crossing = stop("x-crossing", listOf("TRAM", "BUS"), ll(49.6000, 17.2600))
        val ordinary = stop("o-ordinary", listOf("TRAM"), ll(49.5950, 17.2550))
        val farAway = stop("f-far", listOf("BUS"), ll(49.7000, 17.4000))
        // ~360 m east of the tram shape: only route-details ownership puts it on the line.
        val ownedOnly = stop("w-owned", listOf("TRAM"), ll(49.6050, 17.2700))
        val all = listOf(farAway, ordinary, ownedOnly, terminus, crossing)
        val owners = mapOf(
            terminus.pinId to setOf(TransitLayers.lineKey(tram)),
            ownedOnly.pinId to setOf(TransitLayers.lineKey(tram)),
            crossing.pinId to setOf(TransitLayers.lineKey(tram), TransitLayers.lineKey(bus)),
        )
        val markers = TransitLayers.markStops(all, lines, owners).associateBy { it.stop.id }

        assertTrue(markers.getValue("a-terminus").endpoint && markers.getValue("a-terminus").onLine)
        assertTrue(markers.getValue("x-crossing").interchange && markers.getValue("x-crossing").onLine)
        assertEquals(2, markers.getValue("x-crossing").nearbyLineCount)
        assertEquals(TransitLayers.lineKey(tram), markers.getValue("x-crossing").primaryLineKey)
        assertTrue(markers.getValue("o-ordinary").onLine && !markers.getValue("o-ordinary").isPriority)
        assertTrue(markers.getValue("w-owned").onLine, "ownership is identity even off the drawn shape")
        assertFalse(markers.getValue("f-far").onLine)

        // Ranking: interchange, then endpoint, then on-line; priority beats even nearest.
        val ranked = TransitLayers.rankStops(markers.values.toList(), center = ll(49.7000, 17.4000))
        assertEquals("x-crossing", ranked.first().stop.id)
        assertEquals("a-terminus", ranked[1].stop.id)
        assertEquals("f-far", ranked.last().stop.id)

        // City dots: only priority stops really on a line, capped, subset of held stops.
        val dots = TransitLayers.dotPlan(all, lines, owners)
        assertEquals(listOf("x-crossing", "a-terminus"), dots.map { it.stop.id })
        assertTrue(dots.map { it.pinId }.toSet().subsetOf(all.map { it.pinId }.toSet()))
        assertTrue(TransitLayers.dotPlan(all, emptyList(), owners).isEmpty(), "no lines, no dots")
        assertTrue(TransitLayers.dotsAllowed(11.0, linesOn = true))
        assertFalse(TransitLayers.dotsAllowed(11.0, linesOn = false))
        assertFalse(TransitLayers.dotsAllowed(TransitLayers.STOP_MIN_ZOOM, linesOn = true))
    }

    @Test
    fun ownedInterchangeCountsDistinctRoutesNotPlatformRows() {
        val tram = line("tram", setOf(TransitFilterMode.TRAM),
            dense(ll(49.5900, 17.2500), ll(49.6100, 17.2700)), vehicle = TransitLeg.Vehicle.TRAM)
        val hub = stop("hub", listOf("TRAM"), ll(49.6000, 17.2600))
        val oneRoute = TransitLayers.markStops(
            listOf(hub), listOf(tram),
            mapOf(hub.pinId to setOf(TransitLayers.lineKey(tram))),
        ).single()
        assertTrue(oneRoute.onLine)
        assertEquals(1, oneRoute.ownedLineKeys.size)
    }

    private companion object {
        /** Real Transitous map-routes excerpt for Olomouc (tram 6 TIMETABLE + bus 364 ROUTED). */
        const val OLOMOUC_CAPTURED =
            """{"routes":[{"mode":"TRAM","pathSource":"TIMETABLE","routeIdx":347810,"transitRoutes":[{"id":"627","shortName":"6","longName":""},{"id":"626","shortName":"6","longName":""}]},{"mode":"BUS","pathSource":"ROUTED","routeIdx":385471,"transitRoutes":[{"id":"jdf:route:890364","shortName":"364","longName":"Unicov-Olomouc"}]}],"polylines":[{"polyline":{"points":"wv`r}Ac`u{_@{EgcE","precision":6},"routeIndexes":[0]},{"polyline":{"points":"woqr}Aua_|_@qGPeIRmFNc{@xB_{@xByPb@gEJ}LZyJVeHRsN^","precision":6},"routeIndexes":[1]}]}"""
        /** Real Transitous S7 (SUBURBAN/ROUTED) excerpt from Vienna. */
        const val VIENNA_CAPTURED =
            """{"routes":[{"mode":"SUBURBAN","pathSource":"ROUTED","routeIdx":55087,"transitRoutes":[{"id":"1-S7-W-j27-1","shortName":"S7","longName":"Wien - Salzburg - Kufstein - Innsbruck - Bludenz - Bregenz - Lindau"}]}],"polylines":[{"polyline":{"points":"g}r|zAmbcg^oAPiBXE?{ATmEr@q@JyCf@if@hIC@mARsDn@uDr@eCf@e@JG@eL`CaCf@cCd@aCb@mIxAC?qgAjRgRdDC@aXxE{Cj@}Cn@{Cr@{Cx@uKxC{Cx@{Cr@{Cn@}Cl@u@LC?{s@fMa`@zGC?c`@zGqSpDgF|@}Ch@{Cj@qCj@yBd@yBh@cBd@E?OFyBl@g_@zKiDbAmDbAeCn@yBf@yB`@yB\\{BVoAJcAFE?G@oADqA@qA@qACqAEqAGe@Eu@GyAOo@Ki@GyAW{Be@yBi@yBm@yBo@wBu@{Ai@[MwBy@uB}@uBaAuBcAsBgAuBkAwCgBwCkBuCoBiBkACA{GoEc@Y","precision":6},"routeIndexes":[0]}]}"""
    }
}

private fun <T> Set<T>.subsetOf(other: Set<T>): Boolean = other.containsAll(this)
