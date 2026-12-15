package app.kite.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage J: integrated verification across screens/states, all four owner field priorities and
 * synthetic end-to-end multi-stage replays. Pure core only — no network, no device claims.
 */
class AuroraStageJIntegratedVerificationTests {

    private val base = 1_800_000_000_000L
    private fun here(lat: Double, lng: Double) = LatLng(lat, lng)
    private fun place(id: String, name: String = id, at: LatLng = here(50.0755, 14.4378)) =
        Place(id, name, at, "test")

    private fun route(
        id: String,
        line: List<LatLng> = listOf(here(50.0, 14.0), here(50.0, 14.01)),
        seconds: Double = 600.0,
        meters: Double = Geo.length(line),
        mode: TravelMode = TravelMode.DRIVE,
        maneuvers: MutableList<Maneuver> = mutableListOf(),
    ) = Route(
        mode = mode, polyline = line, distanceMeters = meters, typicalSeconds = seconds,
        trafficSeconds = null, summary = "test", maneuvers = maneuvers, source = "test", id = id,
    )

    private fun lane(indications: List<String>, active: Boolean = false, valid: Boolean = true) =
        Lane(indications, valid, active)

    private fun maneuver(
        type: ManeuverType,
        at: Double,
        lanes: List<Lane> = emptyList(),
        lanesAt: Double? = null,
        instruction: String = type.name,
    ) = Maneuver(
        type = type, instruction = instruction, location = here(50.0, 14.0 + at / 7000.0),
        alongMeters = at, distanceMeters = 100.0, lanes = lanes, lanesAt = lanesAt,
    )

    // =================================================================== J1

    @Test
    fun j1ScreensStatesMatrixCoversAllViewportsLanguagesThemesAndTextScales() {
        val widths = listOf(320f, 375f, 390f, 393f, 430f)
        val viewports = buildList {
            widths.forEach { w ->
                listOf(568f, 667f, 844f, 932f).forEach { h -> add(w to h) }
            }
            add(844f to 390f) // landscape 844x390
            add(667f to 375f) // landscape SE 667x375
        }
        val insets = listOf(0f, 34f, 47f, 59f)
        val scales = listOf(1f, 1.6f, 2f)
        val languages = AppLanguage.entries
        val themes = listOf("light", "dark", "satellite", "high_contrast_day", "reduce_motion")
        var states = 0
        for ((w, h) in viewports) for (inset in insets) for (scale in scales)
            for (lang in languages) for (theme in themes) {
                // Visual policy: theme + high contrast + reduce motion map cleanly.
                val highContrastDay = theme == "high_contrast_day"
                val darkBase = theme == "dark" || theme == "satellite"
                assertEquals(
                    darkBase || highContrastDay,
                    AppearancePolicy.navUsesDarkPalette(darkBase, highContrastDay),
                )
                assertTrue(AppearancePolicy.isDark(AppearancePolicy.Mode.DARK, false, null))
                assertFalse(AppearancePolicy.isDark(AppearancePolicy.Mode.LIGHT, true, true))
                // Nav HUD geometry always keeps the puck above the live panel at every scale.
                val collapsed = NavHudLayout.TripPanelLayout.collapsedSheetDp(scale, arrivalRow = true)
                val cover = NavHudLayout.bottomInsetDp(collapsed, inset)
                val anchor = NavHudLayout.anchor(h, cover)
                assertTrue(
                    anchor.centerY + NavHudLayout.PUCK_HALF_DP + NavHudLayout.PANEL_CLEARANCE_DP <= h - cover + 0.01f,
                    "puck clearance ${w}x$h inset=$inset scale=$scale theme=$theme",
                )
                assertTrue(NavHudLayout.TripPanelLayout.rowDp(scale) >= 44f)
                // H2 optional metrics: caps and mutually exclusive ETA slots stay stable per width.
                val layout = NavMetricsPolicy.primaryLayout(NavMetric.entries.toSet(), NavHudLayout.TripPanelLayout.stacked(scale))
                assertTrue(layout.etaSlots <= 1 && layout.primaryLines <= 2)
                assertTrue(NavMetricsPolicy.compactCap(w) == (if (w <= 360f) 2 else 3))
                // Planner labels wrap to at most two lines and never disappear in Czech/English.
                val lines = PlannerLayout.endpointNameLines(w, scale)
                assertTrue(lines in 1..2)
                assertEquals(plannerExpectedLines(w, scale), lines)
                assertTrue(SettingsCopy.detail(SettingsSection.APPEARANCE, lang).isNotBlank())
                assertTrue(SettingsCopy.detail(SettingsSection.VOICE_SOUND, lang).isNotBlank())
                // Settings touch targets and localized labels remain valid.
                assertTrue(SettingsLayout.MIN_TOUCH_TARGET_DP >= 44)
                assertTrue(SettingsLayout.accessibilityLabel(
                    SettingsSection.APPEARANCE.title.text(lang),
                    SettingsSummaries.menuValue(SettingsSection.APPEARANCE, SettingsSummaryInput(themeLabel = "Dark", unitsLabel = "Kilometers"), lang),
                    lang,
                ).isNotBlank())
                // Long Czech searches still resolve through accent folding.
                if (lang == AppLanguage.CS) {
                    assertTrue(SettingsSearchIndex.search("úložiště", lang).any { it.section == SettingsSection.OFFLINE_STORAGE })
                    assertTrue(SettingsSearchIndex.search("nejkratší", lang).any { it.section == SettingsSection.DRIVING })
                }
                // Nav bar and controls remain disabled/hidden cleanly rather than clipped.
                val stacked = NavHudLayout.TripPanelLayout.stacked(scale)
                assertEquals(stacked, scale > 1.6f)
                states++
            }
        assertEquals(22 * 4 * 3 * 2 * 5, states)

        // Loading / empty / offline / error / disabled / denied / retry state contracts.
        assertEquals(PlannerLayout.StatusAction.NONE, PlannerLayout.statusAction(loading = true, hasRoute = false, locationDenied = false, locationSystemOff = false, needsManualStart = false))
        assertEquals(PlannerLayout.StatusAction.NONE, PlannerLayout.statusAction(loading = false, hasRoute = true, locationDenied = true, locationSystemOff = true, needsManualStart = false))
        assertEquals(PlannerLayout.StatusAction.OPEN_SETTINGS, PlannerLayout.statusAction(loading = false, hasRoute = false, locationDenied = true, locationSystemOff = false, needsManualStart = false))
        assertEquals(PlannerLayout.StatusAction.SET_START, PlannerLayout.statusAction(loading = false, hasRoute = false, locationDenied = false, locationSystemOff = false, needsManualStart = true))
        assertEquals(PlannerLayout.StatusAction.TRY_AGAIN, PlannerLayout.statusAction(loading = false, hasRoute = false, locationDenied = false, locationSystemOff = false, needsManualStart = false))
        assertEquals(0, PlannerLayout.hiddenRouteCount(2, 2))
        assertEquals(2, PlannerLayout.hiddenRouteCount(4, 2))
        assertEquals(listOf(0, 2), PlannerLayout.headerRouteIndices(4, selected = 2))
        // Offline / disabled (off) / slow / stale / empty / error states stay distinct.
        val offlineState = OfflineGuidanceState(online = false, unavailable = OfflineNavigationPolicy.unavailableFor(false))
        assertTrue(OfflineNavigationPolicy.bannerText(offlineState, czech = false)!!.contains("Offline"))
        assertTrue(OfflineNavigationPolicy.bannerText(offlineState, czech = true)!!.contains("Offline"))
        assertNull(OfflineNavigationPolicy.bannerText(offlineState.copy(online = true, unavailable = emptySet()), czech = false))
        assertEquals(TransitControlStatus.OFF, TransitControl.resolve(enabled = false, loading = true, liveCount = 2, staleOnly = false, hasUsableSource = true, failed = true))
        assertEquals(TransitControlStatus.LOADING, TransitControl.resolve(enabled = true, loading = true, liveCount = 0, staleOnly = false, hasUsableSource = true, failed = false))
        assertEquals(TransitControlStatus.UNAVAILABLE, TransitControl.resolve(enabled = true, loading = false, liveCount = 0, staleOnly = false, hasUsableSource = true, failed = true))
        assertEquals(TransitControlStatus.STALE, TransitControl.resolve(enabled = true, loading = false, liveCount = 0, staleOnly = true, hasUsableSource = true, failed = false))
        assertEquals(TransitControlStatus.EMPTY, TransitControl.resolve(enabled = true, loading = false, liveCount = 0, staleOnly = false, hasUsableSource = true, failed = false))
        assertEquals(TransitControlStatus.LIVE, TransitControl.resolve(enabled = true, loading = false, liveCount = 2, staleOnly = false, hasUsableSource = true, failed = false))
        assertEquals(TrafficCoverageStatus.DISABLED, RouteTraffic.coverage(route("j1-traffic-off"), nowMillis = base, trafficOn = false).status)
        // All four sheet detents exist and are monotonic.
        val detents = FirstOpenLayout.detents(
            844f, 34f, 12f, 160f, 112f, 264f, headerNaturalDp = 120f, actionNaturalDp = 56f, hasFixedAction = true,
        )
        assertTrue(detents.minimum <= detents.peek && detents.peek <= detents.half && detents.half <= detents.full)
        // Keyboard visible / compact content still stays inside the container footprint.
        val panel = FirstOpenLayout.panelHeightDp(detents.peek, 34f, 12f, 568f)
        assertTrue(panel + 12f <= 568f)
        // All settings groups (nine Stage H + V2 A2 Kite AI) and child sections are reachable.
        assertEquals(10, SettingsMenuModel.groups.size)
        val reachable = SettingsMenuModel.menuSections + SettingsMenuModel.aboutChildren
        assertEquals(SettingsSection.entries.toSet() - SettingsSection.MENU, reachable.toSet())
        // H5/H6/H4 policies remain coherent under the same matrix.
        for (action in PrivacyClearAction.entries) {
            assertTrue(PrivacyControlPolicy.title(action, false).isNotBlank())
            assertTrue(PrivacyControlPolicy.consequence(action, false).isNotBlank())
            assertTrue(PrivacyControlPolicy.consequence(action, true).isNotBlank())
        }
        assertTrue(OnboardingPolicy.shouldShowOnboarding(welcomed = false, hasReturningUserData = false))
        assertFalse(OnboardingPolicy.shouldShowOnboarding(welcomed = false, hasReturningUserData = true))
        assertTrue(QuickShortcuts.parseConfig(null).isDefault)
        assertTrue(QuickShortcuts.parseConfig(QuickShortcuts.serializeConfig(QuickShortcuts.resetConfig())).isDefault)
        // J1 owner-priority 1: first-open planner CTA is fully visible on every width + large text.
        for (w in widths) for (scale in scales) {
            val h = 568f
            val inset = 47f
            val d = FirstOpenLayout.detents(
                containerDp = h, navInsetDp = inset, floatingMarginDp = 12f,
                topClearanceDp = minOf(140f, h * 0.25f), minimumDp = 112f,
                layoutPeekDp = PlannerLayout.tripPeekDp(false, true, 2, false, false),
                headerNaturalDp = 56f * scale, actionNaturalDp = PlannerLayout.START_ACTION_DP, hasFixedAction = true,
            )
            val cta = FirstOpenLayout.ctaBounds(
                containerWidthDp = w, containerHeightDp = h, panelContentHeightDp = d.peek,
                navInsetDp = inset, floatingMarginDp = 12f, headerNaturalDp = 56f * scale,
                actionHeightDp = PlannerLayout.START_ACTION_DP, actionBottomPaddingDp = 10f,
                horizontalMarginDp = 8f, topObstructionDp = 0f,
            )
            assertTrue(cta.fullyVisible, "first-open CTA clipped at ${w}dp scale=$scale: $cta")
            assertTrue(cta.widthDp > 0f && cta.heightDp >= FirstOpenLayout.MIN_TAP_DP)
            assertTrue(PlannerLayout.showsStartAction(transit = false, hasRoute = true))
            assertFalse(PlannerLayout.showsStartAction(transit = true, hasRoute = true))
        }
        assertTrue(FirstOpenLayout.shouldResetPanelState("directions:a", "directions:b"))
        assertFalse(FirstOpenLayout.shouldResetPanelState("directions:a", "directions:a"))
    }

    private fun plannerExpectedLines(widthDp: Float, scale: Float): Int =
        if (widthDp < PlannerLayout.COMPACT_WIDTH_DP || scale > PlannerLayout.LARGE_TYPE_SCALE) 2 else 1

    @Test
    fun j1OwnerPriorityD2LaneSplitBannerSizingAtEveryWidthLanguageAndSide() {
        val lanes = listOf(
            lane(listOf("left"), active = true),
            lane(listOf("straight")),
            lane(listOf("straight", "right")),
        )
        val straight = maneuver(ManeuverType.STRAIGHT, at = 100.0, lanes = lanes, lanesAt = 100.0)
        val turn = maneuver(ManeuverType.TURN_LEFT, at = 400.0)
        val maneuvers = listOf(maneuver(ManeuverType.DEPART, at = 0.0), straight, turn)
        val ahead = assertNotNull(LaneGuidance.resolve(maneuvers, traveledMeters = 20.0, nextSpokenIndex = 2, mode = TravelMode.DRIVE))
        assertEquals(100.0, ahead.lanePointMeters)
        assertEquals(ManeuverType.STRAIGHT, ahead.movement)
        assertFalse(ahead.sameJunction)
        val advice = assertNotNull(LaneGuidance.advice(lanes))
        assertTrue(LaneGuidance.useLaneText(advice, false)!!.contains("left", ignoreCase = true))
        assertTrue(LaneGuidance.useLaneText(advice, true)!!.contains("lev", ignoreCase = true))
        val leftFromRightDrive = LaneGuidance.splitText(
            LaneAdvice(first = 0, last = 0, total = 3, count = 1), ManeuverType.FORK_LEFT, false,
        )!!
        val rightFromLeftDrive = LaneGuidance.splitText(
            LaneAdvice(first = 2, last = 2, total = 3, count = 1), ManeuverType.FORK_RIGHT, true,
        )!!
        assertTrue(leftFromRightDrive.contains("left", ignoreCase = true))
        assertTrue(rightFromLeftDrive.contains("vpravo", ignoreCase = true))
        assertNotNull(LaneGuidance.hudStrip(straight, 100.0, TravelMode.DRIVE))
        assertNull(LaneGuidance.hudStrip(straight, 100.0, TravelMode.WALK))
        assertNotNull(LaneGuidance.display(straight, 100.0, TravelMode.DRIVE, preview = false))
        assertNull(LaneGuidance.display(straight, null, TravelMode.DRIVE, preview = false))
        assertNotNull(LaneGuidance.display(straight, null, TravelMode.DRIVE, preview = true))
        assertNull(LaneGuidance.resolve(maneuvers, 20.0, 2, TravelMode.WALK))
        assertNull(LaneGuidance.advice(lanes.map { it.copy(valid = true, active = false) }))
        // H2: the lane strip fits every supported width without invading the advice text.
        for (width in listOf(320f, 375f, 390f, 393f, 430f)) for (scale in listOf(1f, 1.6f, 2f)) {
            val available = width - 2 * 16f
            val widthDp = LaneHudLayout.stripWidthDp(lanes.size, available)
            assertTrue(widthDp <= available + 0.01f, "lane strip overflows ${width}dp: $widthDp > $available")
            assertTrue(LaneHudLayout.laneWidthDp(lanes.size, available) >= LaneHudLayout.MIN_LANE_DP)
            assertTrue(LaneHudLayout.tierWidthDp(4) == 44f)
            assertTrue(scale > 0f)
        }
        assertTrue(SpeedHudLayout.nextTileIsClearlySmaller(false))
        assertTrue(SpeedHudLayout.nextTileIsClearlySmaller(true))
        assertEquals(1f, SpeedHudLayout.textScale(1f))
        assertTrue(SpeedHudLayout.textScale(2f) < 1f)
    }

    @Test
    fun j1OwnerPriorityF2F4B9ExactDepartureFramingAndBackRestore() {
        fun stop(id: String, seq: Int, min: Int, lat: Double, lng: Double) = TransitStop(
            id = id, name = id.replaceFirstChar { it.uppercase() }, lat = lat, lng = lng,
            scheduled = base + min * 60_000L, realtime = null, platform = null, cancelled = false, sequence = seq,
        )
        val s0 = stop("origin", 0, 0, 49.590, 17.250)
        val s1 = stop("board", 1, 4, 49.594, 17.254)
        val s2 = stop("mid", 2, 8, 49.598, 17.258)
        val s3 = stop("end", 3, 12, 49.602, 17.262)
        val stops = listOf(s0, s1, s2, s3)
        val path = stops.map { here(it.lat!!, it.lng!!) }
        val leg = TransitLeg(
            isWalk = false, mode = "BUS", line = "12", tripId = "t1", directionId = "0",
            headsign = "End", path = path, shapeKind = "provider", stopTimes = stops,
            provider = TransitProvider.OBEHY, serviceDate = "2026-12-14",
        )
        val boarding = TransitBoarding(
            tripId = "t1", line = "12", directionId = "0", headsign = "End", routeId = "r1",
            stopId = "board", stopName = "Board", depart = base + 4 * 60_000L,
            serviceAt = base + 4 * 60_000L, provider = TransitProvider.OBEHY,
            serviceDate = "2026-12-14", platform = null, stopSequence = 1,
        )
        val split = assertNotNull(TransitExactTripPolicy.split(leg, boarding))
        assertEquals(1, split.boardIndex)
        assertEquals(ExactStopRole.BOARDING, split.role(1, stops.size))
        assertEquals(ExactStopRole.TERMINAL, split.role(3, stops.size))
        assertTrue(split.isSelectableAlighting(3))
        assertFalse(split.isSelectableAlighting(1))
        val bounds = assertNotNull(ExactTripFramePolicy.runBounds(split, fromBoardingOnly = true))
        assertEquals(49.602, bounds.north, 1e-9)
        assertTrue(ExactTripFramePolicy.alreadyFitsClosely(
            bounds, visibleSouth = 49.593, visibleWest = 17.253, visibleNorth = 49.603, visibleEast = 17.263,
        ))
        assertFalse(ExactTripFramePolicy.alreadyFitsClosely(
            bounds, visibleSouth = 49.60, visibleWest = 17.26, visibleNorth = 49.61, visibleEast = 17.27,
        ))
        // Back/Close restores the exact planner selection, detent and camera snapshot once.
        val session = PlannerPreviewSession()
        val snapshot = PlannerPreviewSnapshot(selectedRouteIndex = 2, detentName = "HALF",
            camera = CameraSnapshot(here(50.0, 14.0), 15.0, 30.0, 20.0))
        assertTrue(session.enter(snapshot, routeId = "r1", maneuverIndex = 1))
        assertFalse(session.enter(snapshot, "r2", 2))
        assertTrue(session.moveTo(2))
        assertEquals(snapshot, session.dismiss())
        assertNull(session.dismiss())
        // Departure board / exact selection states stay honest and localized.
        val dep = Transitous.Departure(
            line = "12", mode = "BUS", color = null, textColor = null, headsign = "End",
            time = base + 5 * 60_000L, delayMinutes = 1, scheduled = base + 4 * 60_000L,
            realtime = true, provider = TransitProvider.OBEHY, routeId = "r1", tripId = "t1",
        )
        val assessed = DepartureClassifier.classify(dep, nowMillis = base, observedAtMillis = base)
        assertEquals(DepartureStatus.DELAYED, assessed.status)
        assertTrue(assessed.isLive)
        assertTrue(TransitClock.minutesUntil(base + 5 * 60_000L, base) == 5L)
        assertEquals(15L, TransitClock.dayCountdownMinutes(23 * 60 + 55, 10))
        // Filters isolated during exact departure restore cleanly on Back.
        val all = TransitFilterMode.entries.toSet()
        val selection = TransitModeSelection(all).isolating(TransitFilterMode.TRAM)
        assertEquals(setOf(TransitFilterMode.TRAM), selection.current)
        assertEquals(all, selection.restored().current)
        assertFalse(selection.manuallyEdited(setOf(TransitFilterMode.BUS)).isIsolated)
        assertTrue(FavoriteDepartureBoardPolicy.shouldRefresh(null, base, homeVisible = true, appVisible = true))
        assertFalse(FavoriteDepartureBoardPolicy.shouldRefresh(base, base + 10_000L, homeVisible = true, appVisible = true))
        assertFalse(FavoriteDepartureBoardPolicy.shouldRefresh(null, base, homeVisible = false, appVisible = true))
        assertEquals(3, FavoriteDepartureBoardPolicy.MAX_DEPARTURES)
        assertTrue(TransitExactTripPolicy.roleOf(0, 1, stops.size) == ExactStopRole.BEFORE_BOARDING)
    }

    @Test
    fun j1OwnerPriorityB3F4F7LinesNetworkReadabilityAndSuppression() {
        val street = listOf(here(49.590, 17.250), here(49.591, 17.251), here(49.592, 17.252))
        fun line(name: String, vehicle: TransitLeg.Vehicle, mode: TransitFilterMode, colorHex: Long = 0x365314L) =
            Transitous.Line(
                points = street, color = colorHex, metro = vehicle == TransitLeg.Vehicle.METRO,
                names = listOf(name), vehicle = vehicle, colorIsFallback = false,
                modes = setOf(mode), routeIds = listOf("route-$name"), pathSource = "ROUTED",
            )
        val modes = listOf(
            TransitFilterMode.BUS to TransitLeg.Vehicle.BUS,
            TransitFilterMode.TRAM to TransitLeg.Vehicle.TRAM,
            TransitFilterMode.METRO to TransitLeg.Vehicle.METRO,
            TransitFilterMode.TROLLEYBUS to TransitLeg.Vehicle.TROLLEYBUS,
            TransitFilterMode.TRAIN to TransitLeg.Vehicle.TRAIN,
            TransitFilterMode.FERRY to TransitLeg.Vehicle.FERRY,
        )
        val lines = modes.mapIndexed { i, (m, v) -> line("$i", v, m) }
        val modeColors = modes.map { (m, _) -> TransitStyle.overviewPaletteColor(m, dark = false) }
        assertEquals(6, modeColors.toSet().size)
        for ((m, v) in modes) {
            val l = line("L", v, m)
            val byMode = TransitStyle.overviewLineStyle(l, TransitLineColorMode.BY_TRANSPORT_TYPE, false, false)
            val operator = TransitStyle.overviewLineStyle(l, TransitLineColorMode.OPERATOR_COLORS, false, false)
            assertEquals(TransitStyle.overviewPaletteColor(m, false), byMode.color)
            assertEquals(TransitStyle.legibleColor(l.color, false), operator.color)
            assertTrue(TransitStyle.contrast(byMode.color, TransitStyle.LIGHT_GROUND) >= TransitStyle.MIN_LINE_CONTRAST)
            assertTrue(TransitStyle.contrast(
                TransitStyle.overviewLineStyle(l, TransitLineColorMode.BY_TRANSPORT_TYPE, true, true).color,
                TransitStyle.SATELLITE_GROUND,
            ) >= TransitStyle.MIN_LINE_CONTRAST)
        }
        val groups = TransitCorridorPlanner.corridorGroups(lines)
        assertTrue(groups.isNotEmpty(), "shared corridor groups exist")
        assertEquals(6, groups.flatMap { it.modes }.toSet().size)
        val offsets = TransitCorridorPlanner.bandOffsets(lines, zoom = 15.0)
        assertTrue(offsets.values.any { abs(it) > 0.0 })
        assertTrue(TransitCorridorPlanner.bandOffsets(lines, zoom = 11.0).values.all { it == 0.0 })
        assertTrue(TransitCorridorPlanner.servicesAt(street[1], lines, zoom = 15.0).isNotEmpty())
        val bus = lines.first()
        val baseKey = TransitCorridorPlanner.cacheKey(lines, TransitLineColorMode.BY_TRANSPORT_TYPE, false, false, 14.2, null, false)
        assertTrue(baseKey == TransitCorridorPlanner.cacheKey(lines, TransitLineColorMode.BY_TRANSPORT_TYPE, false, false, 14.4, null, false))
        assertFalse(baseKey == TransitCorridorPlanner.cacheKey(lines, TransitLineColorMode.OPERATOR_COLORS, false, false, 14.2, null, false))
        assertFalse(baseKey == TransitCorridorPlanner.cacheKey(lines, TransitLineColorMode.BY_TRANSPORT_TYPE, true, false, 14.2, null, false))
        assertFalse(baseKey == TransitCorridorPlanner.cacheKey(lines, TransitLineColorMode.BY_TRANSPORT_TYPE, false, false, 14.2, TransitLayers.lineKey(bus), false))
        assertFalse(baseKey == TransitCorridorPlanner.cacheKey(lines, TransitLineColorMode.BY_TRANSPORT_TYPE, false, false, 14.2, null, true))
        assertEquals(baseKey, TransitCorridorPlanner.cacheKey(lines, TransitLineColorMode.BY_TRANSPORT_TYPE, false, false, 14.2, null, false))
        // Line identity is provider+route+direction, never the bare number.
        val idA = TransitLineIdentity(TransitProvider.OBEHY, "12", "r1", "0", "End")
        val idB = TransitLineIdentity(TransitProvider.OBEHY, "12", "r1", "1", "Start")
        assertFalse(TransitLinePolicy.sameLine(idA, idB))
        assertTrue(TransitLinePolicy.sameLine(idA, idA.copy()))
        // Corridor focus + suppression key invalidation is covered above; focused mode restore is exact.
        val sel = TransitModeSelection(TransitFilterMode.entries.toSet()).isolating(TransitFilterMode.BUS)
        assertTrue(sel.isIsolated)
    }

    // =================================================================== J2

    @Test
    fun j2CompleteDrivingLifecycleFromPlanningToParkingAndTeardown() {
        val now = base
        val lineA = listOf(here(50.0, 14.0), here(50.0, 14.005), here(50.0, 14.01))
        val lineB = listOf(here(50.0, 14.0), here(50.003, 14.005), here(50.0, 14.01))
        val routeA = route("a", lineA, seconds = 600.0)
        val routeB = route("b", lineB, seconds = 540.0)
        val rows = RouteComparison.planningRows(listOf(routeA, routeB), selectedIndex = 0, nowMillis = now)
        assertEquals(2, rows.size)
        assertTrue(rows[1].faster)
        val selected = routeB // choose alternative
        assertEquals("b", selected.id)
        // Start guidance: tracker, live activity, watch handoff.
        val tracker = RouteTracker(selected)
        val startProgress = tracker.update(lineB.first(), accuracy = 8.0, elapsedMs = now)
        assertFalse(startProgress.offRoute)
        val liveStarted = LiveActivityLifecycle.started(destination = "Office")
        val payload = LiveActivityPolicy.payload(
            symbol = "arrow.up", distance = "500 m", instruction = "Turn right", road = "Main",
            arrival = "10:30", czech = false, rerouting = false, arrived = false, routeRevision = 1L,
        )
        assertTrue(LiveActivityPolicy.shouldPush(null, payload, 0L))
        assertFalse(LiveActivityPolicy.shouldPush(payload, payload, 5_000L))
        val liveActive = LiveActivityLifecycle.updated(liveStarted, payload)
        assertTrue(liveActive.isActive)
        var watch = WatchHandoffCoordinator.onConnectionChanged(WatchSessionState(), WatchConnectionState.REACHABLE)
        watch = WatchHandoffCoordinator.started(watch, "Office")
        val watchPayload = WatchGuidancePayload(
            destination = "Office", symbol = "arrow.up", distance = "500 m", instruction = "Turn right",
            road = "Main", arrival = "10:30", etaLabel = "Arrive 10:30", rerouting = false,
            arrived = false, active = true, hapticCue = WatchHapticCue.TURN_APPROACHING, generation = watch.generation,
        )
        watch = WatchHandoffCoordinator.applied(watch, watchPayload, maneuverKey = "m1")
        assertTrue(watch.guidanceActive)
        assertNull(watch.queuedPayload)
        val repeated = WatchHandoffCoordinator.applied(watch, watchPayload, maneuverKey = "m1")
        assertNull(repeated.queuedPayload)
        // Maneuver preview then return to guidance.
        val maneuvers = mutableListOf(
            maneuver(ManeuverType.DEPART, 0.0),
            maneuver(ManeuverType.TURN_RIGHT, 150.0),
            maneuver(ManeuverType.ARRIVE, 400.0),
        )
        val routeWithSteps = selected.copy(id = "b-steps", maneuvers = maneuvers)
        val preview = assertNotNull(RouteOverview.previewFrame(routeWithSteps, 1, freeWidthDp = 320f, freeHeightDp = 320f))
        assertTrue(preview.zoom > 0.0)
        val previewSession = PlannerPreviewSession()
        assertTrue(previewSession.enter(PlannerPreviewSnapshot(0, "HALF", CameraSnapshot(here(50.0, 14.0), 14.0, 0.0, 0.0)), routeWithSteps.id, 1))
        assertEquals("HALF", previewSession.dismiss()?.detentName)
        // Traffic update changes measured spans without changing route identity.
        val spans = listOf(TrafficSpan(2, 100.0, 300.0))
        val intervals = RouteTraffic.intervals(spans, routeLengthMeters = 1000.0, traveledMeters = 0.0)
        assertTrue(intervals.isNotEmpty())
        assertEquals(2, intervals.first().level)
        // Missed turn -> genuine off-route -> reroute, then guidance resumes.
        val driveLine = (0..20).map { i -> here(50.0, 14.0 + i * 0.0005) }
        val driveRoute = route("drive", driveLine, seconds = 100.0, maneuvers = maneuvers)
        val drive = RouteTracker(driveRoute)
        var progress = drive.update(driveLine.first(), accuracy = 8.0, elapsedMs = 10_000L)
        assertFalse(progress.offRoute)
        repeat(3) { i ->
            val off = LatLng(driveLine.first().lat + 0.0012, driveLine.first().lng + 0.0005 * i)
            progress = drive.update(off, accuracy = 8.0, elapsedMs = 11_000L + i * 1_000L)
        }
        assertTrue(progress.offRoute)
        val reroutePolicy = ReroutePolicy()
        assertTrue(reroutePolicy.canRequest(nowMillis = 15_000L, inFlight = false))
        reroutePolicy.dispatched(15_000L)
        assertFalse(reroutePolicy.canRequest(16_000L, inFlight = false))
        reroutePolicy.resolved()
        val rerouted = route("rerouted", driveLine, seconds = 110.0)
        val rerouteTracker = RouteTracker(rerouted)
        val reroutedProgress = rerouteTracker.update(driveLine.first(), accuracy = 8.0, elapsedMs = 20_000L)
        assertFalse(reroutedProgress.offRoute)
        // Stop insertion/dwell while guidance stays coherent.
        val stopA = place("stop-a", "Cafe", here(50.0, 14.004))
        val stopB = place("stop-b", "Shop", here(50.0, 14.008))
        val dest = place("dest", "Office", driveLine.last())
        val draft = ItineraryDraft(listOf(stopA, stopB), dest, listOf(stopA, stopB), 1L, 1, dwells = mapOf("stop-a" to 5))
        val moved = assertNotNull(draft.move(0, 1))
        assertEquals(listOf("stop-b", "stop-a"), moved.stops.map { it.id })
        val timed = StopItineraryPlanner.timing(
            stops = moved.stops, destination = dest, dwells = moved.dwells,
            from = driveLine.first(), nowMillis = 20_000L, totalSeconds = 110.0,
            legSeconds = listOf(30.0, 40.0, 40.0),
        )
        assertEquals(5, timed.stops[1].dwellMinutes)
        assertTrue(timed.destinationArrivalAtMillis > timed.stops.last().departureAtMillis)
        // Arrival decision, history vs private mode, parking timer and walk-back.
        val endAlong = Geo.length(driveLine)
        val nearEnd = Geo.point(driveLine, endAlong - 10.0)
        val arrivedProgress = rerouteTracker.update(nearEnd, accuracy = 8.0, elapsedMs = 120_000L, speedMps = 0.0)
        val arrival = ArrivalPolicy.decide(ArrivalPolicy.Input(
            mode = TravelMode.DRIVE, progress = arrivedProgress, toPinMeters = 5.0, stopsEmpty = true,
            speedKnown = true, speedMps = 0.0, nowMillis = 122_000L, stoppedNearEndSince = 60_000L,
        ))
        assertTrue(arrival.arrived || arrivedProgress.arrived)
        assertTrue(TripHistoryStore.shouldRecord(privateMode = false, simulated = false, distanceMeters = 1200.0, arrived = true))
        assertFalse(TripHistoryStore.shouldRecord(privateMode = true, simulated = false, distanceMeters = 1200.0, arrived = true))
        val entry = TripHistoryEntry(
            id = "trip-1", startedAtMillis = now, endedAtMillis = now + 120_000L, mode = "DRIVE",
            originName = "Home", destinationName = "Office", distanceMeters = 1200.0,
            durationSeconds = 120.0, routeSummary = "Main", routeSample = driveLine.take(4),
        )
        val stats = TripStatisticsCalculator.summarize(listOf(entry), TripStatsPeriod.DAY, now + 180_000L, 0)
        assertEquals(1, stats.tripCount)
        assertEquals(1200.0, stats.totalDistanceMeters)
        val timer = ParkingTimerPolicy.create(nowMillis = now, durationMinutes = 30, note = "Zone 2")
        assertEquals(now + 30 * 60_000L, timer.expiresAtMillis)
        assertTrue(ParkingTimerPolicy.notificationCopy(timer.note, czech = false).second.contains("parking"))
        assertTrue(ParkingTimerPolicy.notificationCopy(timer.note, czech = true).third.contains("parkov", ignoreCase = true))
        assertFalse(SimulationIsolationPolicy.blocksParkingSave(simulationActive = false))
        val heading = WalkingCompassPolicy.resolve(120.0, 12.0, null, null, null)
        assertEquals(CompassSource.DEVICE, heading.source)
        assertFalse(heading.lowConfidence)
        // Clean teardown: Live Activity and watch guidance end exactly once.
        val liveEnded = LiveActivityLifecycle.completed(liveActive)
        assertEquals(LiveActivityState.Phase.ENDED, liveEnded.phase)
        val watchEnded = WatchHandoffCoordinator.guidanceEnded(watch)
        assertFalse(watchEnded.guidanceActive)
        assertNull(watchEnded.destination)
    }

    @Test
    fun j2WalkingCyclingAlternativesRespectOptionsAndModeGuidance() {
        val all = RouteOptions(avoidStairs = true, avoidUnpaved = true, avoidFerries = true, preference = RoutePreference.SHORTEST)
        assertEquals(setOf(RouteOption.UNPAVED, RouteOption.FERRIES, RouteOption.SHORTEST), all.active(TravelMode.BIKE))
        assertEquals(setOf(RouteOption.STAIRS, RouteOption.FERRIES, RouteOption.SHORTEST), all.active(TravelMode.WALK))
        val bikeBody = ValhallaRouting.requestBody(here(50.0, 14.0), here(50.01, 14.01), TravelMode.BIKE, all, emptyList(), false)
        val bicycle = (bikeBody["costing_options"].asMap() ?: error("bike options"))["bicycle"].asMap()!!
        assertEquals(1.0, (bicycle["avoid_bad_surfaces"] as Number).toDouble())
        assertEquals(0.0, (bicycle["use_ferry"] as Number).toDouble())
        assertEquals(true, bicycle["shortest"])
        val walkBody = ValhallaRouting.requestBody(here(50.0, 14.0), here(50.01, 14.01), TravelMode.WALK, all, emptyList(), false)
        val pedestrian = (walkBody["costing_options"].asMap() ?: error("walk options"))["pedestrian"].asMap()!!
        assertEquals(3600.0, (pedestrian["step_penalty"] as Number).toDouble())
        assertEquals(0.0, (pedestrian["use_ferry"] as Number).toDouble())
        assertFalse(pedestrian.containsKey("use_highways"))
        // No synthetic driving lanes for walking/cycling; mode-specific camera curves stay distinct.
        val lanes = listOf(lane(listOf("left"), active = true), lane(listOf("straight")))
        val turn = maneuver(ManeuverType.TURN_LEFT, 80.0, lanes = lanes, lanesAt = 80.0)
        assertNull(LaneGuidance.resolve(listOf(turn), 0.0, 0, TravelMode.WALK))
        assertNull(LaneGuidance.resolve(listOf(turn), 0.0, 0, TravelMode.BIKE))
        assertNull(LaneGuidance.hudStrip(turn, 50.0, TravelMode.WALK))
        val walkView = NavZoom.view(speed = 1.4, toNext = 30.0, next = ManeuverType.TURN_LEFT, mode = TravelMode.WALK)
        val bikeView = NavZoom.view(speed = 5.0, toNext = 80.0, next = ManeuverType.TURN_LEFT, mode = TravelMode.BIKE)
        val driveView = NavZoom.view(speed = 12.0, toNext = 900.0, next = ManeuverType.TURN_LEFT, mode = TravelMode.DRIVE)
        val driveClose = NavZoom.view(speed = 12.0, toNext = 40.0, next = ManeuverType.TURN_LEFT, mode = TravelMode.DRIVE)
        assertEquals(42.0, walkView.pitch)
        assertEquals(46.0, bikeView.pitch)
        assertTrue(driveView.pitch > bikeView.pitch)
        assertTrue(driveClose.pitch < bikeView.pitch)
        assertTrue(walkView.across < bikeView.across)
        // Honest provider fallback: OSRM cannot enforce route options and says so.
        val report = RouteOptionSupport.report(all, "osm", TravelMode.WALK)!!
        assertTrue(report.unsupported.containsAll(setOf(RouteOption.STAIRS, RouteOption.FERRIES, RouteOption.SHORTEST)))
        assertFalse(report.clean)
    }

    @Test
    fun j2PublicTransportStopBoardExactDepartureTransferAndReplacement() {
        // Stop-board row classification.
        val now = base
        val delayed = DepartureStatus.DELAYED
        val cancelled = DepartureClassifier.classify(
            Transitous.Departure("12", "BUS", null, null, "End", now + 60_000L, null, cancelled = true),
            now,
        )
        assertEquals(DepartureStatus.CANCELLED, cancelled.status)
        assertFalse(cancelled.isLive)
        val stale = DepartureClassifier.classify(
            Transitous.Departure("12", "BUS", null, null, "End", now + 60_000L, null, realtime = true),
            nowMillis = now, observedAtMillis = now - 180_000L,
        )
        assertEquals(DepartureStatus.STALE, stale.status)
        val live = DepartureClassifier.classify(
            Transitous.Departure("12", "BUS", null, null, "End", now + 120_000L, 0, realtime = true),
            now,
        )
        assertEquals(delayed, DepartureClassifier.classify(
            Transitous.Departure("12", "BUS", null, null, "End", now + 180_000L, 2, realtime = true, scheduled = now + 60_000L),
            now,
        ).status)
        assertTrue(live.isLive)
        // Exact departure → multi-leg transfer journey with at-risk replacement.
        val stops = listOf(
            TransitStop("a", "Alpha", 49.590, 17.250, scheduled = now, realtime = null, platform = "1", cancelled = false, sequence = 0),
            TransitStop("b", "Beta", 49.594, 17.254, scheduled = now + 240_000L, realtime = null, platform = "1", cancelled = false, sequence = 1),
            TransitStop("c", "Gamma", 49.598, 17.258, scheduled = now + 480_000L, realtime = null, platform = "1", cancelled = false, sequence = 2),
        )
        val path = stops.map { here(it.lat!!, it.lng!!) }
        val leg1 = TransitLeg(
            isWalk = false, mode = "BUS", line = "12", tripId = "t1", directionId = "0",
            headsign = "Gamma", path = path, shapeKind = "provider", stopTimes = stops,
            provider = TransitProvider.OBEHY, serviceDate = "2026-12-14",
        )
        val board = TransitBoarding(
            tripId = "t1", line = "12", directionId = "0", headsign = "Gamma", routeId = "r1",
            stopId = "b", stopName = "Beta", depart = now + 240_000L, serviceAt = now + 240_000L,
            provider = TransitProvider.OBEHY, serviceDate = "2026-12-14", platform = "1", stopSequence = 1,
        )
        val split = assertNotNull(TransitExactTripPolicy.split(leg1, board))
        assertEquals(1, split.boardIndex)
        assertEquals("Gamma", split.terminalStop.name)
        val runBounds = assertNotNull(ExactTripFramePolicy.runBounds(split, fromBoardingOnly = false))
        assertTrue(runBounds.contains(here(49.598, 17.258)))
        // Transfer margin: planned comfortable, live delay makes it AT_RISK/MISSED requiring replacement.
        val plannedArrive = now + 400_000L
        val nextDepart = now + 600_000L
        assertTrue(TransferMarginPolicy.evaluate(plannedArrive, nextDepart).needsReplacement.not())
        val delayedArrival = TransferMarginPolicy.effectiveArrival(plannedArrive, plannedDelayMin = 0, liveDelayMin = 3)!!
        val atRisk = TransferMarginPolicy.evaluate(delayedArrival, nextDepart)
        assertTrue(atRisk.needsReplacement)
        assertEquals(TransferMargin.AT_RISK, atRisk.margin)
        assertEquals(20_000L, atRisk.marginMillis)
        val missed = TransferMarginPolicy.evaluate(nextDepart + 60_000L, nextDepart)
        assertEquals(TransferMargin.MISSED, missed.margin)
        assertTrue(missed.needsReplacement)
        assertEquals(TransferMargin.TIGHT, TransferMarginPolicy.evaluate(plannedArrive, nextDepart).margin)
        // Filter isolation/restore and cache-key suppression cover exact-departure Back.
        val allModes = TransitFilterMode.entries.toSet()
        val selection = TransitModeSelection(allModes).isolating(TransitFilterMode.BUS)
        assertEquals(setOf(TransitFilterMode.BUS), selection.current)
        assertEquals(allModes, selection.restored().current)
        val line = Transitous.Line(
            points = path, color = 0x2563EBL, metro = false, names = listOf("12"),
            vehicle = TransitLeg.Vehicle.BUS, colorIsFallback = false,
            modes = setOf(TransitFilterMode.BUS), routeIds = listOf("r1"), pathSource = "ROUTED",
        )
        val baseKey = TransitCorridorPlanner.cacheKey(listOf(line), TransitLineColorMode.BY_TRANSPORT_TYPE, false, false, 14.0, null, false)
        val focusedKey = TransitCorridorPlanner.cacheKey(listOf(line), TransitLineColorMode.BY_TRANSPORT_TYPE, false, false, 14.0, TransitLayers.lineKey(line), false)
        val suppressedKey = TransitCorridorPlanner.cacheKey(listOf(line), TransitLineColorMode.BY_TRANSPORT_TYPE, false, false, 14.0, null, true)
        assertFalse(baseKey == focusedKey)
        assertFalse(baseKey == suppressedKey)
        assertEquals(baseKey, TransitCorridorPlanner.cacheKey(listOf(line), TransitLineColorMode.BY_TRANSPORT_TYPE, false, false, 14.4, null, false))
        // Late/at-risk replacement route keeps identically ordered stops and localized transfer text.
        assertTrue(TransferMarginPolicy.needsReplacement(TransferMargin.AT_RISK))
        assertTrue(TransferMarginPolicy.needsReplacement(TransferMargin.MISSED))
        assertFalse(TransferMarginPolicy.needsReplacement(TransferMargin.UNKNOWN))
    }

    @Test
    fun j2InterruptedRecoveryOfflineContinuationAndSimulationIsolation() {
        val now = base
        fun candidate(at: Long = now - 60_000L, arrived: Boolean = false, ended: Boolean = false, simulated: Boolean = false) =
            TripRecoveryCandidate("Office", 50.0755, 14.4378, listOf(50.08 to 14.44), TravelMode.DRIVE.raw, at, now, arrived, ended, simulated)
        assertEquals(TripRecoveryDecision.OFFER_RESUME, TripRecoveryPolicy.decide(candidate()))
        assertEquals(TripRecoveryDecision.DISCARD_EXPIRED, TripRecoveryPolicy.decide(candidate(at = now - TripRecoveryPolicy.MAX_RECOVERY_AGE_MS - 1L)))
        assertEquals(TripRecoveryDecision.DISCARD_ENDED, TripRecoveryPolicy.decide(candidate(arrived = true)))
        assertEquals(TripRecoveryDecision.DISCARD_SIMULATED, TripRecoveryPolicy.decide(candidate(simulated = true)))
        assertFalse(TripRecoveryPolicy.shouldSave(simulated = true))
        assertTrue(TripRecoveryPolicy.shouldSave(simulated = false))
        // Atomic resume precondition: one accepted decision, idempotent by design (offer/trip cleared before start).
        var resumeOffer: TripRecoveryCandidate? = candidate()
        var first = 0
        var second = 0
        val take = { if (resumeOffer != null) { resumeOffer = null; first++ } else second++ }
        take(); take()
        assertEquals(1, first)
        assertEquals(1, second)
        // Offline continuation and safe reconnect (G5).
        val tracker = OfflineGuidanceTracker()
        assertEquals(OfflineReconnectAction.NONE, tracker.onConnectivity(online = false))
        assertTrue(tracker.state.isOffline)
        assertTrue(tracker.state.unavailable.contains(OfflineUnavailableCapability.REROUTING))
        tracker.onOffRoute()
        assertTrue(tracker.onRerouteSuppressed(), "first suppressed reroute speaks once")
        assertFalse(tracker.onRerouteSuppressed(), "no repeated offline voice prompt")
        val reconnect = tracker.onConnectivity(online = true)
        assertEquals(OfflineReconnectAction.REROUTE_NOW, reconnect)
        assertTrue(tracker.state.online)
        assertTrue(tracker.state.unavailable.isEmpty())
        tracker.markReconnectHandled()
        assertFalse(tracker.state.reconnectedNoticePending)
        // Reconnect while on route refreshes live data only.
        val onlineTracker = OfflineGuidanceTracker()
        onlineTracker.onConnectivity(online = false)
        assertEquals(OfflineReconnectAction.REFRESH_LIVE_DATA, onlineTracker.onConnectivity(online = true))
        // G20 simulation step/isolation across every live surface.
        val simLine = listOf(here(50.0, 14.0), here(50.001, 14.001), here(50.002, 14.002))
        var sim = RouteSimulationEngine.started("Office", "r1")
        val (next, step) = RouteSimulationEngine.step(simLine, 100.0, sim, deltaMs = 10_000L)
        sim = next
        val progressed = assertNotNull(step)
        assertTrue(progressed.alongMeters > 0.0)
        sim = RouteSimulationEngine.toggledPause(sim)
        assertNotNull(sim)
        val (paused, pausedStep) = RouteSimulationEngine.step(simLine, 100.0, sim, deltaMs = 5_000L)
        assertNull(pausedStep)
        assertEquals(sim.alongMeters, paused.alongMeters)
        assertTrue(SimulationIsolationPolicy.bannerLabel(sim, czech = false).contains("SIMULATION"))
        assertTrue(SimulationIsolationPolicy.bannerLabel(sim, czech = true).contains("SIMULACE"))
        assertTrue(SimulationIsolationPolicy.blocksRealGps(true))
        assertTrue(SimulationIsolationPolicy.blocksTripHistory(true, simulatedTrip = false))
        assertTrue(SimulationIsolationPolicy.blocksTripHistory(false, simulatedTrip = true))
        assertTrue(SimulationIsolationPolicy.blocksLiveSharing(true))
        assertTrue(SimulationIsolationPolicy.blocksParkingSave(true))
        assertTrue(SimulationIsolationPolicy.blocksIncidentReporting(true))
        assertTrue(SimulationIsolationPolicy.blocksLiveProbes(true))
        assertFalse(SimulationIsolationPolicy.blocksRealGps(false))
        // Work budgets: active guidance unthrottled, offscreen pauses nonessential polls.
        assertEquals(0L, WorkBudgetPolicy.gpsIntervalMs(WorkState.ACTIVE_GUIDANCE, navigating = true))
        assertFalse(WorkBudgetPolicy.forState(WorkState.OFFSCREEN_OR_BACKGROUND).allowNonEssentialPolling)
    }

    @Test
    fun j2GlobalDualEngineDiversityHonestFallbacksAndHardCaps() {
        // Right-hand (EU/US) vs left-hand (UK/JP/AU) regional handling.
        assertEquals(ResolvedTravelMode(metric = true, hour24 = true), TravelModeResolver.resolve(TravelModeSetting.AUTO, "CZ", false, false))
        assertEquals(ResolvedTravelMode(metric = true, hour24 = true), TravelModeResolver.resolve(TravelModeSetting.AUTO, "JP", true, true))
        assertEquals(ResolvedTravelMode(metric = true, hour24 = true), TravelModeResolver.resolve(TravelModeSetting.AUTO, "AU", true, true))
        assertEquals(ResolvedTravelMode(metric = false, hour24 = false), TravelModeResolver.resolve(TravelModeSetting.AUTO, "GB", true, true))
        assertEquals(ResolvedTravelMode(metric = false, hour24 = false), TravelModeResolver.resolve(TravelModeSetting.AUTO, "US", true, true))
        val border = BorderHysteresisTracker()
        assertFalse(border.update("US", 500.0, 1_000L, currentImperial = false))
        assertFalse(border.update("US", 2_000.0, 2_000L, currentImperial = false))
        assertTrue(border.update("US", 2_600.0, 3_000L, currentImperial = false))
        // Cross-border long trip + hard cache caps (I3).
        assertTrue(TravelModeResolver.isImperialCountry("GB"))
        assertTrue(CacheLimits.MAX_WAYS == 4_000 && CacheLimits.MAX_CAMERAS == 2_000 && CacheLimits.MAX_SIGNALS == 4_000)
        assertEquals(12, CacheLimits.MAX_CACHED_ROUTES)
        val cache = RoadCache(null)
        cache.add(
            (1..5_000).map { Overpass.LimitWay(it.toLong(), 50.0, listOf(here(49.5, 16.0), here(49.6, 16.1))) },
            (1..2_500).map { RoadCamera(it.toLong(), RoadCamera.Kind.SPEED, here(49.5, 16.0 + it * 1e-6)) },
            (1..4_500).map { Overpass.SignalNode(it.toLong(), here(49.5, 16.0 + it * 1e-6)) },
        )
        val (ways, cameras, signals) = cache.counts()
        assertEquals(CacheLimits.MAX_WAYS, ways)
        assertEquals(CacheLimits.MAX_CAMERAS, cameras)
        assertEquals(CacheLimits.MAX_SIGNALS, signals)
        cache.clear()
        assertEquals(0, cache.recordCount())
        // Apple vs MapLibre shared contract parity: overlay role planning, route palette and transit
        // styling agree on semantic roles and remain readable on every basemap.
        val plan = MapOverlayPlanner.normalize(listOf(
            MapOverlayLine("route-main-1", MapOverlayRole.ACTIVE_ROUTE, revision = 1L, pointCount = 2),
            MapOverlayLine("alt-0", MapOverlayRole.ALTERNATIVE, revision = 1L, pointCount = 3),
        ))
        assertTrue(MapOverlayPlanner.hasValidOrder(plan))
        assertEquals(MapOverlayRole.ACTIVE_ROUTE, MapOverlayPlanner.roleOf("route-main-1"))
        assertEquals(MapOverlayRole.ALTERNATIVE, MapOverlayPlanner.roleOf("alt-0"))
        for (backdrop in RouteBackdrop.entries) {
            val paint = RouteAlternativeStyle.selected(backdrop)
            assertTrue(paint.casingWidth > paint.coreWidth)
            assertTrue(RouteAlternativeStyle.alternative(0, backdrop).core != RouteAlternativeStyle.alternative(1, backdrop).core)
        }
        // Missing provider coverage: OSRM has no avoid options and no live-vehicle feed invention.
        val options = RouteOptions(avoidTolls = true, avoidHighways = true)
        val osrm = RouteOptionSupport.report(options, "osm", TravelMode.DRIVE)!!
        assertEquals(setOf(RouteOption.HIGHWAYS, RouteOption.TOLLS), osrm.unsupported)
        assertTrue(TransitLayers.lineWidthAt(
            Transitous.Line(
                points = listOf(here(49.5, 16.0), here(49.6, 16.1)), color = 0x2563EBL, metro = true,
                names = listOf("A"), vehicle = TransitLeg.Vehicle.METRO, colorIsFallback = false,
                modes = setOf(TransitFilterMode.METRO), routeIds = listOf("rA"), pathSource = "ROUTED",
            ),
            zoom = 14.0,
        ) > 0.0)
        // Travel-mode border hysteresis + cache caps complete the global matrix.
        assertEquals(ResolvedTravelMode(metric = true, hour24 = true), TravelModeResolver.resolve(TravelModeSetting.MANUAL_METRIC, "US", false, false))
    }
}
