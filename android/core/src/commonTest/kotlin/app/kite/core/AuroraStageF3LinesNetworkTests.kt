package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Stage F-3 (B3/F4/F7) pure-core proof: exact overview palette + non-colour distinction,
 * operator-colour preservation, corridor grouping/band offsets/tap hit-testing, mode
 * isolation/restore, palette persistence contract, contrast incl. satellite, CVD
 * separability, non-collision with walk/approximate/traffic paint, and cache-key rules.
 */
class AuroraStageF3LinesNetworkTests {

    private fun line(
        name: String,
        vehicle: TransitLeg.Vehicle,
        modes: Set<TransitFilterMode>,
        points: List<LatLng>,
        color: Long = 0x365314L,
        colorIsFallback: Boolean = false,
    ) = Transitous.Line(
        points = points,
        color = color,
        metro = vehicle == TransitLeg.Vehicle.METRO,
        names = listOf(name),
        vehicle = vehicle,
        colorIsFallback = colorIsFallback,
        modes = modes,
        routeIds = listOf("route-$name"),
        pathSource = "ROUTED",
    )

    private val street = listOf(LatLng(49.590, 17.250), LatLng(49.591, 17.251), LatLng(49.592, 17.252))

    private fun byMode(line: Transitous.Line, dark: Boolean = false, satellite: Boolean = false) =
        TransitStyle.overviewLineStyle(line, TransitLineColorMode.BY_TRANSPORT_TYPE, dark, satellite)

    @Test
    fun exactOverviewPaletteWidthsAndTreatments() {
        val expected = mapOf(
            TransitFilterMode.BUS to (0x2563EBL to 0x60A5FAL),
            TransitFilterMode.TRAM to (0xC2410CL to 0xFB923CL),
            TransitFilterMode.METRO to (0x0F766EL to 0x2DD4BFL),
            TransitFilterMode.TROLLEYBUS to (0x7C3AEDL to 0xC4B5FDL),
            TransitFilterMode.TRAIN to (0x475569L to 0xCBD5E1L),
            TransitFilterMode.FERRY to (0x0369A1L to 0x38BDF8L),
        )
        for ((mode, pair) in expected) {
            assertEquals(pair.first, TransitStyle.overviewPaletteColor(mode, dark = false), "$mode light")
            assertEquals(pair.second, TransitStyle.overviewPaletteColor(mode, dark = true), "$mode dark")
        }
        val bus = line("9", TransitLeg.Vehicle.BUS, setOf(TransitFilterMode.BUS), street)
        val tram = line("4", TransitLeg.Vehicle.TRAM, setOf(TransitFilterMode.TRAM), street)
        val metro = line("A", TransitLeg.Vehicle.METRO, setOf(TransitFilterMode.METRO), street)
        val train = line("R1", TransitLeg.Vehicle.TRAIN, setOf(TransitFilterMode.TRAIN), street)
        val ferry = line("F1", TransitLeg.Vehicle.FERRY, setOf(TransitFilterMode.FERRY), street)

        assertEquals(1.8, byMode(bus).width)
        assertEquals(2.4, byMode(tram).width)
        assertEquals(3.0, byMode(metro).width)
        assertTrue(byMode(metro).casing)
        assertEquals(TransitOverviewTreatment.CASED, byMode(metro).treatment)
        assertTrue(byMode(train).pairedEdge)
        assertEquals(TransitOverviewTreatment.PAIRED, byMode(train).treatment)
        assertTrue(byMode(ferry).waterRoute)
        assertEquals(TransitOverviewTreatment.WATER, byMode(ferry).treatment)
        assertEquals(TransitOverviewTreatment.CONTINUOUS, byMode(bus).treatment)
        assertEquals("bus", byMode(bus).badge)
        assertEquals("metro", byMode(metro).badge)
    }

    @Test
    fun operatorColorsSurviveInDataAndOperatorMode() {
        val operatorHex = 0x365314L
        val opLine = line("12", TransitLeg.Vehicle.BUS, setOf(TransitFilterMode.BUS), street, color = operatorHex)
        // BY_MODE recolours only the overview paint; the data (and thus badges/detail/nav) is untouched.
        assertEquals(0x2563EBL, byMode(opLine).color)
        assertEquals(operatorHex, opLine.color)
        val operatorStyle = TransitStyle.overviewLineStyle(
            opLine, TransitLineColorMode.OPERATOR_COLORS, dark = false,
        )
        assertEquals(TransitStyle.mapLineColor(opLine, false), operatorStyle.color)
        // Identical operator colours + identical line numbers across modes: BY_MODE separates them.
        val sameNumberTram = opLine.copy(
            names = listOf("12"), vehicle = TransitLeg.Vehicle.TRAM,
            modes = setOf(TransitFilterMode.TRAM), metro = false,
        )
        assertEquals(opLine.color, sameNumberTram.color)
        assertFalse(byMode(opLine).color == byMode(sameNumberTram).color)
        assertEquals(0xC2410CL, byMode(sameNumberTram).color)
    }

    @Test
    fun missingProviderColorsAndCoachUnknownStayDistinct() {
        val coach = line(
            "IC", TransitLeg.Vehicle.BUS, setOf(TransitFilterMode.COACH), street,
            color = TransitStyle.fallbackColor(TransitFilterMode.COACH, dark = false),
            colorIsFallback = true,
        )
        assertEquals(0x9D174DL, byMode(coach).color)
        assertEquals("coach", byMode(coach).badge)
        val unknown = line(
            "X", TransitLeg.Vehicle.OTHER, emptySet(), street,
            color = 0x64748BL, colorIsFallback = true,
        )
        val unknownStyle = byMode(unknown)
        assertEquals(0x64748BL, unknownStyle.color)
        assertEquals("unknown", unknownStyle.badge)
        assertEquals(null, unknownStyle.mode)
        // Every light palette colour is pairwise distinct (no collisions by design).
        val modeColors = TransitFilterMode.entries.map { TransitStyle.overviewPaletteColor(it, false) }
        assertEquals(modeColors.size, modeColors.toSet().size)
        val darkColors = TransitFilterMode.entries.map { TransitStyle.overviewPaletteColor(it, true) }
        assertEquals(darkColors.size, darkColors.toSet().size)
        assertTrue(0x9D174DL in modeColors, "coach keeps its own distinct palette colour")
    }

    @Test
    fun contrastHoldsOnLightDarkAndSatellite() {
        for (mode in TransitFilterMode.entries) {
            val light = TransitStyle.overviewPaletteColor(mode, dark = false)
            val dark = TransitStyle.overviewPaletteColor(mode, dark = true)
            assertTrue(
                TransitStyle.contrast(light, TransitStyle.LIGHT_GROUND) >= TransitStyle.MIN_LINE_CONTRAST,
                "$mode light vs light ground",
            )
            assertTrue(
                TransitStyle.contrast(dark, TransitStyle.DARK_GROUND) >= TransitStyle.MIN_LINE_CONTRAST,
                "$mode dark vs dark ground",
            )
            val probe = line("P", TransitLeg.Vehicle.BUS, setOf(mode), street)
            for (isDark in listOf(false, true)) {
                val satelliteStyle = byMode(probe, dark = isDark, satellite = true)
                assertTrue(
                    TransitStyle.contrast(satelliteStyle.color, TransitStyle.SATELLITE_GROUND) >=
                        TransitStyle.MIN_LINE_CONTRAST,
                    "$mode satellite lift (dark=$isDark) reads on imagery",
                )
            }
        }
    }

    @Test
    fun overviewNeverCollidesWithWalkApproximateOrTrafficPaint() {
        val traffic = (1..4).map { RouteTraffic.colorHex(it) }.toSet()
        for (mode in TransitFilterMode.entries) {
            val probe = line("P", TransitLeg.Vehicle.BUS, setOf(mode), street)
            val style = byMode(probe)
            assertFalse(style.color in traffic, "$mode must not reuse traffic colours")
            assertFalse(style.dashed, "dashed stays reserved for approximate/walk geometry")
            assertEquals(TransitLayers.BACKGROUND_LINE_ALPHA, style.alpha)
        }
        // Walking keeps its own dotted treatment in the shared style helpers.
        assertTrue(TransitStyle.dashed(walk = true, approximate = false))
        assertTrue(TransitStyle.dashed(walk = false, approximate = true))
    }

    @Test
    fun sharedStreetCorridorGroupsModesAndBands() {
        val bus = line("12", TransitLeg.Vehicle.BUS, setOf(TransitFilterMode.BUS), street)
        val tram = line("4", TransitLeg.Vehicle.TRAM, setOf(TransitFilterMode.TRAM), street)
        val lines = listOf(bus, tram)

        val groups = TransitCorridorPlanner.corridorGroups(lines)
        assertEquals(1, groups.size)
        assertEquals(setOf(TransitFilterMode.BUS, TransitFilterMode.TRAM), groups.single().modes)

        // Street scale: tram ranks before bus; offsets fan symmetrically, capped tight.
        val streetOffsets = TransitCorridorPlanner.bandOffsets(lines, zoom = 15.0)
        assertEquals(-1.5, streetOffsets[TransitLayers.lineKey(tram)]!!, 1e-9)
        assertEquals(1.5, streetOffsets[TransitLayers.lineKey(bus)]!!, 1e-9)
        // City scale: no displacement at all.
        val cityOffsets = TransitCorridorPlanner.bandOffsets(lines, zoom = 11.0)
        assertEquals(0.0, cityOffsets[TransitLayers.lineKey(bus)]!!, 1e-9)
        assertEquals(0.0, cityOffsets[TransitLayers.lineKey(tram)]!!, 1e-9)
        // Deterministic draw order: tram before bus, stable across runs.
        assertEquals(
            listOf(tram, bus).map { TransitLayers.lineKey(it) },
            TransitCorridorPlanner.drawOrder(lines).map { TransitLayers.lineKey(it) },
        )
        // Geometry itself is never mutated by planning.
        assertEquals(street, bus.points)
        assertEquals(street, tram.points)
    }

    @Test
    fun interchangeOfThreeModesOrdersAndBadges() {
        val bus = line("12", TransitLeg.Vehicle.BUS, setOf(TransitFilterMode.BUS), street)
        val tram = line("4", TransitLeg.Vehicle.TRAM, setOf(TransitFilterMode.TRAM), street)
        val metro = line("A", TransitLeg.Vehicle.METRO, setOf(TransitFilterMode.METRO), street)
        val busTwin = line("21", TransitLeg.Vehicle.BUS, setOf(TransitFilterMode.BUS), street)
        val lines = listOf(bus, tram, metro, busTwin)

        val offsets = TransitCorridorPlanner.bandOffsets(lines, zoom = 16.0)
        assertEquals(-3.0, offsets[TransitLayers.lineKey(metro)]!!, 1e-9)
        assertEquals(0.0, offsets[TransitLayers.lineKey(tram)]!!, 1e-9)
        assertEquals(3.0, offsets[TransitLayers.lineKey(bus)]!!, 1e-9)
        assertEquals(3.0, offsets[TransitLayers.lineKey(busTwin)]!!, 1e-9)

        // City zoom: one badge per mode in the corridor (both buses share theirs).
        val badges = TransitCorridorPlanner.visibleBadgeKeys(lines, zoom = 11.0)
        assertEquals(3, badges.size)
        assertTrue(TransitLayers.lineKey(tram) in badges)
        assertTrue(TransitLayers.lineKey(metro) in badges)
        val busBadges = badges.count { it == TransitLayers.lineKey(bus) || it == TransitLayers.lineKey(busTwin) }
        assertEquals(1, busBadges)
        // Street zoom: every line may badge again.
        assertEquals(4, TransitCorridorPlanner.visibleBadgeKeys(lines, zoom = 15.0).size)
    }

    @Test
    fun servicesAtHitTestsCorridorTaps() {
        val bus = line("12", TransitLeg.Vehicle.BUS, setOf(TransitFilterMode.BUS), street)
        val tram = line("4", TransitLeg.Vehicle.TRAM, setOf(TransitFilterMode.TRAM), street)
        val far = line("9", TransitLeg.Vehicle.BUS, setOf(TransitFilterMode.BUS),
            listOf(LatLng(49.700, 17.400), LatLng(49.710, 17.410)))
        val onStreet = LatLng(49.591, 17.251)
        val hits = TransitCorridorPlanner.servicesAt(onStreet, listOf(bus, tram, far), zoom = 15.0)
        assertEquals(2, hits.size)
        assertEquals(
            listOf(tram, bus).map { TransitLayers.lineKey(it) },
            hits.map { TransitLayers.lineKey(it) },
            "equidistant tap resolves by stable mode order (tram before bus)",
        )
        assertEquals(
            emptyList(),
            TransitCorridorPlanner.servicesAt(LatLng(50.0, 18.0), listOf(bus, tram), zoom = 15.0),
        )
        assertEquals(
            listOf(TransitLayers.lineKey(bus)),
            TransitCorridorPlanner.servicesAt(LatLng(49.591, 17.251), listOf(bus, far), zoom = 15.0)
                .map { TransitLayers.lineKey(it) },
            "a single-service tap resolves directly",
        )
    }

    @Test
    fun isolateKeepsExactPreviousSelectionForRestore() {
        val all = TransitFilterMode.entries.toSet()
        var selection = TransitModeSelection(all)
        selection = selection.isolating(TransitFilterMode.BUS)
        assertEquals(setOf(TransitFilterMode.BUS), selection.current)
        assertTrue(selection.isIsolated)
        assertEquals(all, selection.beforeIsolation)
        // Isolating another mode keeps the ORIGINAL set, not the isolated one.
        selection = selection.isolating(TransitFilterMode.TRAM)
        assertEquals(setOf(TransitFilterMode.TRAM), selection.current)
        assertEquals(all, selection.beforeIsolation)
        selection = selection.restored()
        assertEquals(all, selection.current)
        assertFalse(selection.isIsolated)
        assertEquals(null, selection.beforeIsolation)
    }

    @Test
    fun colorModePersistenceContractIsAppendOnly() {
        assertEquals("by_mode", SettingsPreferenceContract.spec("transitLineColorMode")?.defaultValue)
        assertTrue(SettingsPreferenceContract.validate())
        assertEquals(TransitLineColorMode.BY_TRANSPORT_TYPE, TransitLineColorMode.of(null))
        assertEquals(TransitLineColorMode.BY_TRANSPORT_TYPE, TransitLineColorMode.of("bogus"))
        assertEquals(TransitLineColorMode.OPERATOR_COLORS, TransitLineColorMode.of("operator"))
        assertEquals("operator", TransitLineColorMode.OPERATOR_COLORS.key)
        // Historical keys untouched: the F-3 key sits after favoriteTransitLines. Later stages
        // appended offlineRegions/G-4/G-6 keys, Stage H added navMetrics/locationMarkerStyle,
        // and V2 A1 appended aiEnabled/aiEngine/aiWifiOnly after them.
        val keys = SettingsPreferenceContract.specs.map { it.key }
        assertEquals("fuelGrade", keys.last())
        assertEquals("transitVehicleSource", keys[keys.lastIndex - 1])
        assertEquals("transitStopModes", keys[keys.lastIndex - 2])
        assertEquals("aiWifiOnly", keys[keys.lastIndex - 3])
        assertEquals("aiEngine", keys[keys.lastIndex - 4])
        assertEquals("aiEnabled", keys[keys.lastIndex - 5])
        assertEquals("locationMarkerStyle", keys[keys.lastIndex - 6])
        assertEquals("navMetrics", keys[keys.lastIndex - 7])
        assertEquals("travelMode", keys[keys.lastIndex - 8])
        assertEquals("placeCollections", keys[keys.lastIndex - 9])
        assertEquals("evProfile", keys[keys.lastIndex - 10])
        assertEquals("parkingNote", keys[keys.lastIndex - 11])
        assertEquals("parkingTimer", keys[keys.lastIndex - 12])
        assertEquals("tripHistory", keys[keys.lastIndex - 13])
        assertEquals("privateMode", keys[keys.lastIndex - 14])
        assertEquals("offlineRegions", keys[keys.lastIndex - 15])
        assertEquals("false", SettingsPreferenceContract.spec("speedingAlert")?.defaultValue)
    }

    @Test
    fun cacheKeyIsStableWithinBandAndInvalidatesOnEveryRealChange() {
        val bus = line("12", TransitLeg.Vehicle.BUS, setOf(TransitFilterMode.BUS), street)
        val tram = line("4", TransitLeg.Vehicle.TRAM, setOf(TransitFilterMode.TRAM), street)
        val lines = listOf(bus, tram)
        fun key(
            zoom: Double = 14.2,
            dark: Boolean = false,
            satellite: Boolean = false,
            mode: TransitLineColorMode = TransitLineColorMode.BY_TRANSPORT_TYPE,
            focus: String? = null,
            suppressed: Boolean = false,
        ) = TransitCorridorPlanner.cacheKey(lines, mode, dark, satellite, zoom, focus, suppressed)

        // GPS ticks / minor pans within the same band+settled lines: identical key.
        assertEquals(key(zoom = 14.2), key(zoom = 14.4))
        assertEquals(key(zoom = 15.0), key(zoom = 17.9))
        // Palette, theme, satellite, band, focus and suppression all invalidate.
        assertFalse(key() == key(mode = TransitLineColorMode.OPERATOR_COLORS))
        assertFalse(key() == key(dark = true))
        assertFalse(key() == key(satellite = true))
        assertFalse(key() == key(zoom = 12.0))
        assertFalse(key() == key(focus = TransitLayers.lineKey(bus)))
        assertFalse(key() == key(suppressed = true))
        // Back from exact-departure suppression restores the overview key exactly.
        assertEquals(key(), key(suppressed = false))
        // A different settled line set is a different key.
        assertFalse(
            key() == TransitCorridorPlanner.cacheKey(
                listOf(bus), TransitLineColorMode.BY_TRANSPORT_TYPE, false, false, 14.2, null, false,
            ),
        )
    }

    @Test
    fun denseCityVersusSingleRouteAndEmptyNetwork() {
        val bus = line("12", TransitLeg.Vehicle.BUS, setOf(TransitFilterMode.BUS), street)
        assertEquals(emptyList(), TransitCorridorPlanner.corridorGroups(listOf(bus)))
        assertEquals(emptyList(), TransitCorridorPlanner.corridorGroups(emptyList()))
        assertEquals(0.0, TransitCorridorPlanner.bandOffsets(listOf(bus), zoom = 16.0)[TransitLayers.lineKey(bus)]!!, 1e-9)
        assertEquals(
            setOf(TransitLayers.lineKey(bus)),
            TransitCorridorPlanner.visibleBadgeKeys(listOf(bus), zoom = 10.0),
        )
        assertEquals(listOf(bus), TransitCorridorPlanner.drawOrder(listOf(bus)))
        assertEquals("by_mode", TransitLineColorMode.BY_TRANSPORT_TYPE.key)
    }

    // ---- F3 review regressions ----

    @Test
    fun perpendicularCrossingDoesNotFormCorridor() {
        val horizontal = line(
            "12", TransitLeg.Vehicle.BUS, setOf(TransitFilterMode.BUS),
            listOf(LatLng(49.591, 17.248), LatLng(49.591, 17.251), LatLng(49.591, 17.254)),
        )
        val vertical = line(
            "4", TransitLeg.Vehicle.TRAM, setOf(TransitFilterMode.TRAM),
            listOf(LatLng(49.588, 17.251), LatLng(49.591, 17.251), LatLng(49.594, 17.251)),
        )
        val lines = listOf(horizontal, vertical)
        assertEquals(
            emptyList(),
            TransitCorridorPlanner.corridorGroups(lines),
            "a single 90° intersection point is not a shared corridor",
        )
        val offsets = TransitCorridorPlanner.bandOffsets(lines, zoom = 16.0)
        assertEquals(0.0, offsets[TransitLayers.lineKey(horizontal)]!!, 1e-9)
        assertEquals(0.0, offsets[TransitLayers.lineKey(vertical)]!!, 1e-9)
        val badges = TransitCorridorPlanner.visibleBadgeKeys(lines, zoom = 11.0)
        assertEquals(2, badges.size, "both lines keep their city badges")
        // …while a real shared stretch of the same two streets still groups.
        val parallel = line(
            "7", TransitLeg.Vehicle.TRAM, setOf(TransitFilterMode.TRAM),
            listOf(LatLng(49.591, 17.248), LatLng(49.591, 17.251), LatLng(49.591, 17.254)),
        )
        assertEquals(1, TransitCorridorPlanner.corridorGroups(listOf(horizontal, parallel)).size)
    }

    @Test
    fun mergedMultiModeLineExpandsIntoPerModeBandsAtStreetZoom() {
        val merged = line(
            "12", TransitLeg.Vehicle.TRAM,
            setOf(TransitFilterMode.TRAM, TransitFilterMode.BUS),
            street,
        )
        val streetBands = TransitCorridorPlanner.bandsFor(listOf(merged), zoom = 15.0)
        assertEquals(listOf(TransitFilterMode.TRAM, TransitFilterMode.BUS), streetBands.map { it.mode })
        assertEquals(-1.5, streetBands[0].offsetPt, 1e-9)
        assertEquals(1.5, streetBands[1].offsetPt, 1e-9)
        // Bus is never hidden under Tram: both bands exist with their own mode paint.
        val busStyle = TransitStyle.overviewLineStyle(
            merged, TransitLineColorMode.BY_TRANSPORT_TYPE, dark = false, modeOverride = TransitFilterMode.BUS,
        )
        assertEquals(0x2563EBL, busStyle.color)
        // Below street zoom: one composite band at zero offset, geometry untouched.
        val cityBands = TransitCorridorPlanner.bandsFor(listOf(merged), zoom = 11.0)
        assertEquals(1, cityBands.size)
        assertEquals(0.0, cityBands.single().offsetPt, 1e-9)
        assertEquals(street, merged.points)
    }

    @Test
    fun bandOffsetsAlignWithStreetBandAndGeoShiftIsClamped() {
        val bus = line("12", TransitLeg.Vehicle.BUS, setOf(TransitFilterMode.BUS), street)
        val tram = line("4", TransitLeg.Vehicle.TRAM, setOf(TransitFilterMode.TRAM), street)
        val lines = listOf(bus, tram)
        // DISTRICT (below 14.5) never fans out — no desync with the cache zoom band.
        assertEquals(0.0, TransitCorridorPlanner.bandOffsets(lines, zoom = 13.0)[TransitLayers.lineKey(bus)]!!, 1e-9)
        assertEquals(0.0, TransitCorridorPlanner.bandOffsets(lines, zoom = 14.4)[TransitLayers.lineKey(bus)]!!, 1e-9)
        assertEquals(1.5, TransitCorridorPlanner.bandOffsets(lines, zoom = 14.5)[TransitLayers.lineKey(bus)]!!, 1e-9)
        // Apple geo-shift clamp: 3pt at zoom 13 would be ~37 m unclamped; never past 4.5 m.
        val clamped = TransitCorridorPlanner.geoOffsetMeters(3.0, zoom = 13.0, lat = 49.59)
        assertEquals(4.5, kotlin.math.abs(clamped), 1e-9)
        assertTrue(kotlin.math.abs(TransitCorridorPlanner.geoOffsetMeters(6.0, 18.0, 49.59)) <= 4.5)
        assertEquals(0.0, TransitCorridorPlanner.geoOffsetMeters(0.0, 15.0, 49.59), 1e-9)
        assertEquals(
            -TransitCorridorPlanner.geoOffsetMeters(3.0, 15.0, 49.59),
            TransitCorridorPlanner.geoOffsetMeters(-3.0, 15.0, 49.59),
            1e-9,
        )
    }

    @Test
    fun manualFilterEditClearsIsolationCleanly() {
        val all = TransitFilterMode.entries.toSet()
        var selection = TransitModeSelection(all).isolating(TransitFilterMode.BUS)
        assertTrue(selection.isIsolated)
        selection = selection.manuallyEdited(setOf(TransitFilterMode.BUS, TransitFilterMode.TRAM))
        assertFalse(selection.isIsolated)
        assertEquals(null, selection.isolatedMode)
        assertEquals(null, selection.beforeIsolation)
        assertEquals(setOf(TransitFilterMode.BUS, TransitFilterMode.TRAM), selection.current)
        // Clear-all / All edits behave the same way.
        val cleared = TransitModeSelection(all).isolating(TransitFilterMode.TRAM).manuallyEdited(emptySet())
        assertEquals(emptySet(), cleared.current)
        assertFalse(cleared.isIsolated)
    }

    @Test
    fun allFourTreatmentsAreDistinctAndCvdSeparable() {
        val probes = mapOf(
            TransitFilterMode.BUS to TransitLeg.Vehicle.BUS,
            TransitFilterMode.TRAM to TransitLeg.Vehicle.TRAM,
            TransitFilterMode.METRO to TransitLeg.Vehicle.METRO,
            TransitFilterMode.TROLLEYBUS to TransitLeg.Vehicle.TROLLEYBUS,
            TransitFilterMode.TRAIN to TransitLeg.Vehicle.TRAIN,
            TransitFilterMode.COACH to TransitLeg.Vehicle.BUS,
            TransitFilterMode.FERRY to TransitLeg.Vehicle.FERRY,
        )
        val styles = probes.map { (mode, vehicle) ->
            byMode(line(mode.name, vehicle, setOf(mode), street))
        }
        assertEquals(
            setOf(
                TransitOverviewTreatment.CONTINUOUS,
                TransitOverviewTreatment.CASED,
                TransitOverviewTreatment.PAIRED,
                TransitOverviewTreatment.WATER,
            ),
            styles.map { it.treatment }.toSet(),
        )
        assertTrue(styles.first { it.mode == TransitFilterMode.TRAIN }.pairedEdge)
        assertTrue(styles.first { it.mode == TransitFilterMode.FERRY }.waterRoute)
        // CVD separability: no two modes share the full (colour, width, treatment) signature.
        val signatures = styles.map { Triple(it.color, it.width, it.treatment) }
        assertEquals(signatures.size, signatures.toSet().size)
        val widths = styles.map { it.width }.toSet()
        assertTrue(widths.size >= 5, "width alone separates most modes: $widths")
    }

    @Test
    fun mergedLineBandsRespectEnabledModesFilter() {
        // G-1 parity tweak: Apple passes transitFilterModes exactly like MapLibre, so a
        // merged {TRAM, BUS} line with only BUS enabled expands to a BUS band only.
        val merged = line(
            "12", TransitLeg.Vehicle.TRAM,
            setOf(TransitFilterMode.TRAM, TransitFilterMode.BUS),
            street,
        )
        val busOnly = TransitCorridorPlanner.bandsFor(
            listOf(merged), zoom = 15.0, enabledModes = setOf(TransitFilterMode.BUS),
        )
        assertEquals(listOf(TransitFilterMode.BUS), busOnly.map { it.mode })
        assertEquals(0.0, busOnly.single().offsetPt, 1e-9, "single active mode needs no band fan-out")
        val tramOnly = TransitCorridorPlanner.bandsFor(
            listOf(merged), zoom = 15.0, enabledModes = setOf(TransitFilterMode.TRAM),
        )
        assertEquals(listOf(TransitFilterMode.TRAM), tramOnly.map { it.mode })
        // Both enabled: both bands, mode-ordered, geometry untouched.
        val both = TransitCorridorPlanner.bandsFor(
            listOf(merged), zoom = 15.0,
            enabledModes = setOf(TransitFilterMode.TRAM, TransitFilterMode.BUS),
        )
        assertEquals(listOf(TransitFilterMode.TRAM, TransitFilterMode.BUS), both.map { it.mode })
        assertEquals(street, merged.points)
    }
}
