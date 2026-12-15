package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stage H (H1–H6): Settings search/groups, nav metrics, markers, shortcuts, privacy and onboarding. */
class AuroraStageHPersonalizationTests {

    // ------------------------------------------------------------------ H1

    @Test
    fun h1NineGroupsExistInExactOrderInBothLanguages() {
        val expected = listOf(
            "Appearance" to "Vzhled",
            "Map & Layers" to "Mapa a vrstvy",
            "Navigation" to "Navigace",
            "Voice & Sound" to "Hlas a zvuk",
            "Traffic & Alerts" to "Provoz a upozornění",
            "Public Transport" to "Veřejná doprava",
            "Offline & Storage" to "Offline a úložiště",
            "Privacy" to "Soukromí",
            // V2 A2 appended the dedicated Kite AI group before About (order otherwise frozen).
            "Kite AI" to "Kite AI",
            "About Kite Maps" to "O Kite Maps",
        )
        assertEquals(10, SettingsMenuModel.groups.size)
        SettingsMenuModel.groups.forEachIndexed { i, group ->
            assertEquals(expected[i].first, group.title.en, "EN group $i")
            assertEquals(expected[i].second, group.title.cs, "CS group $i")
            assertTrue(group.items.isNotEmpty())
        }
        // Every existing and new section is reachable exactly once; About children stay nested.
        val reachable = SettingsMenuModel.menuSections + SettingsMenuModel.aboutChildren
        assertEquals(SettingsSection.entries.toSet() - SettingsSection.MENU, reachable.toSet())
        assertEquals(reachable.size, reachable.toSet().size)
        assertTrue(SettingsSection.APPEARANCE in SettingsMenuModel.menuSections)
        assertTrue(SettingsSection.VOICE_SOUND in SettingsMenuModel.menuSections)
        assertTrue(SettingsSection.DIAGNOSTICS !in SettingsMenuModel.menuSections)
        assertTrue(SettingsSection.CREDITS !in SettingsMenuModel.menuSections)
        // New sections carry localized details, roles and summaries.
        for (section in listOf(SettingsSection.APPEARANCE, SettingsSection.VOICE_SOUND)) {
            for (lang in AppLanguage.entries) {
                assertTrue(SettingsCopy.detail(section, lang).isNotBlank())
                assertTrue(SettingsSummaries.menuValue(section, SettingsSummaryInput(), lang).isNotBlank())
            }
            assertEquals(SettingsSection.MENU, section.parent)
            assertTrue(section.title.cs.isNotBlank() && section.title.en.isNotBlank())
        }
        // Existing sections' contracts are untouched.
        assertEquals("Map", SettingsSection.MAP.title.en)
        assertEquals("Mapa", SettingsSection.MAP.title.cs)
        assertEquals(FeatureRole.MAP_LAYERS, SettingsSection.MAP.role)
        assertEquals("Apple Maps · Dark",
            SettingsSummaries.menuValue(SettingsSection.MAP, SettingsSummaryInput(mapEngineLabel = "Apple Maps", themeLabel = "Dark"), AppLanguage.EN))
    }

    @Test
    fun h1DeepSearchIndexFindsSectionsAndItemsInBothLanguagesAccentFolded() {
        fun sections(q: String, lang: AppLanguage) = SettingsSearchIndex.search(q, lang)
        // EN section + item hints.
        val voice = sections("voice", AppLanguage.EN)
        assertTrue(voice.any { it.section == SettingsSection.VOICE_SOUND }, "voice -> Voice & Sound")
        assertTrue(voice.first { it.section == SettingsSection.VOICE_SOUND }.matchedItems.any {
            it.en.contains("Voice guidance", ignoreCase = true)
        })
        val marker = sections("marker", AppLanguage.EN)
        assertTrue(marker.any {
            it.section == SettingsSection.MAP &&
                it.matchedItems.any { item -> item.en.contains("Location marker style", ignoreCase = true) }
        })
        val privateMode = sections("private", AppLanguage.EN)
        assertTrue(privateMode.any { it.section == SettingsSection.PRIVACY })
        val ev = sections("ev", AppLanguage.EN)
        assertTrue(ev.any { it.section == SettingsSection.DRIVING })
        val shortcuts = sections("shortcuts", AppLanguage.EN)
        assertTrue(shortcuts.any {
            it.section == SettingsSection.APPEARANCE &&
                it.matchedItems.any { item -> item.en.contains("Quick shortcuts", ignoreCase = true) }
        })
        // CZ, including accent-folded queries without diacritics.
        val jazyk = sections("jazyk", AppLanguage.CS)
        assertTrue(jazyk.any { it.section == SettingsSection.APPEARANCE })
        val sipka = sections("sipka", AppLanguage.CS)
        assertTrue(sipka.any {
            it.section == SettingsSection.MAP && it.matchedItems.any { item -> item.cs.contains("šipka", ignoreCase = true) }
        })
        val uloziste = sections("uloziste", AppLanguage.CS)
        assertTrue(uloziste.any { it.section == SettingsSection.OFFLINE_STORAGE })
        val radary = sections("radary", AppLanguage.CS)
        assertTrue(radary.any { it.section == SettingsSection.CAMERAS })
        val metriky = sections("metriky", AppLanguage.CS)
        assertTrue(metriky.any { it.section == SettingsSection.DRIVING })
        val diagnostika = sections("diagnostika", AppLanguage.CS)
        assertTrue(diagnostika.any { it.section == SettingsSection.DIAGNOSTICS })
        val credits = sections("credits", AppLanguage.EN)
        assertTrue(credits.any { it.section == SettingsSection.CREDITS })
        // Group-title search surfaces the group's sections.
        assertTrue(sections("Appearance", AppLanguage.EN).any { it.section == SettingsSection.APPEARANCE })
        // Logical back hierarchy: children -> About -> Menu, everything else -> Menu.
        for (section in SettingsSection.entries) {
            if (section == SettingsSection.MENU) continue
            val parent = section.parent
            assertTrue(parent == SettingsSection.MENU || parent == SettingsSection.ABOUT)
            if (parent == SettingsSection.ABOUT) assertEquals(SettingsSection.MENU, parent.parent)
        }
    }

    // ------------------------------------------------------------------ H2

    @Test
    fun h2NavMetricsPersistAndRespectWidthBudgetAndNeverBlank() {
        assertEquals(
            setOf(NavMetric.REMAINING_TIME, NavMetric.REMAINING_DISTANCE, NavMetric.ETA),
            NavMetricsConfig.parse(null),
        )
        assertEquals(NavMetricsConfig.DEFAULT, NavMetricsConfig.parse("default"))
        assertEquals("default", NavMetricsConfig.serialize(NavMetricsConfig.DEFAULT))
        val custom = linkedSetOf(NavMetric.REMAINING_DISTANCE, NavMetric.CURRENT_SPEED, NavMetric.ELEVATION_GAIN)
        val round = NavMetricsConfig.parse(NavMetricsConfig.serialize(custom))
        assertEquals(custom, round)
        assertEquals("none", NavMetricsConfig.serialize(emptySet()))
        assertTrue(NavMetricsConfig.parse("none").isEmpty())
        assertTrue(NavMetricsConfig.parse("bogus,speed").contains(NavMetric.CURRENT_SPEED))

        // Hard width caps: 2 compact badges <= 360dp, 3 above.
        val all = NavMetric.entries.toSet()
        assertEquals(2, NavMetricsPolicy.compactCap(320f))
        assertEquals(2, NavMetricsPolicy.compactCap(360f))
        assertEquals(3, NavMetricsPolicy.compactCap(390f))
        assertEquals(2, NavMetricsPolicy.compactMetrics(all, 320f).size)
        assertEquals(
            listOf(NavMetric.CURRENT_SPEED, NavMetric.NEXT_SPEED_LIMIT),
            NavMetricsPolicy.compactMetrics(all, 360f),
        )
        assertEquals(
            listOf(NavMetric.CURRENT_SPEED, NavMetric.NEXT_SPEED_LIMIT, NavMetric.ELEVATION_GAIN),
            NavMetricsPolicy.compactMetrics(all, 390f),
        )
        // Primary summary is never blank: clearing every toggle falls back to remaining time.
        assertEquals(listOf(NavMetric.REMAINING_TIME), NavMetricsPolicy.primaryMetrics(emptySet()))
        assertEquals(
            listOf(NavMetric.REMAINING_DISTANCE, NavMetric.ETA),
            NavMetricsPolicy.primaryMetrics(setOf(NavMetric.REMAINING_DISTANCE, NavMetric.ETA, NavMetric.CURRENT_SPEED)),
        )
        // All 7 non-empty primary subsets never duplicate ETA and never exceed two primary lines.
        val primaries = listOf(NavMetric.REMAINING_TIME, NavMetric.REMAINING_DISTANCE, NavMetric.ETA)
        var masks = 0
        for (bits in 1 until (1 shl primaries.size)) {
            masks++
            val enabled = primaries.filterIndexed { i, _ -> bits and (1 shl i) != 0 }.toSet()
            for (stacked in listOf(false, true)) {
                val layout = NavMetricsPolicy.primaryLayout(enabled, stacked)
                assertEquals(
                    if (NavMetric.ETA in enabled) 1 else 0,
                    layout.etaSlots,
                    "$enabled stacked=$stacked must show ETA once or not at all",
                )
                assertTrue(layout.primaryLines <= 2, "$enabled stacked=$stacked primary lines ${layout.primaryLines}")
                assertTrue(layout.hasAnyPrimary, "$enabled stacked=$stacked must keep one primary summary")
                if (stacked) assertFalse(layout.showEtaRight) else assertFalse(layout.showEtaStacked)
            }
        }
        assertEquals(7, masks)
        // ETA-only uses the left column; time+distance keeps ETA in the right/stacked slot.
        val etaOnly = NavMetricsPolicy.primaryLayout(setOf(NavMetric.ETA), stacked = false)
        assertTrue(etaOnly.showEtaInLeft && !etaOnly.showEtaRight && !etaOnly.showTime && !etaOnly.showDistance)
        val timeDistanceEta = NavMetricsPolicy.primaryLayout(
            setOf(NavMetric.REMAINING_TIME, NavMetric.REMAINING_DISTANCE, NavMetric.ETA), stacked = false,
        )
        assertTrue(timeDistanceEta.showTime && timeDistanceEta.showDistance && timeDistanceEta.showEtaRight)
        assertFalse(timeDistanceEta.showEtaInLeft || timeDistanceEta.showEtaStacked)
        // Critical guidance is never governed/hidden by metric choices.
        assertFalse(NavMetricsPolicy.hidesCriticalGuidance())
    }

    // ------------------------------------------------------------------ H3

    @Test
    fun h3AllMarkerStylesMeetContrastAnchorAndPersistence() {
        assertEquals(4, LocationMarkerStyle.entries.size)
        val expectedKeys = listOf("classic", "arrow_3d", "car", "walking_compass")
        assertEquals(expectedKeys, LocationMarkerStyle.entries.map { it.key })
        for (style in LocationMarkerStyle.entries) {
            assertEquals(style, LocationMarkerStyle.of(style.key))
            assertTrue(style.label(czech = false).isNotBlank() && style.label(czech = true).isNotBlank())
            for (backdrop in MarkerBackdrop.entries) {
                val spec = LocationMarkerStyles.spec(style, backdrop)
                assertEquals(style, spec.style)
                assertEquals(backdrop, spec.backdrop)
                assertTrue(spec.anchorX == 0.5f && spec.anchorY == 0.5f, "strict centre anchor")
                val fill = LocationMarkerStyles.contrastRatio(spec.fill, backdrop.color)
                val rim = LocationMarkerStyles.contrastRatio(spec.rim, backdrop.color)
                val shadow = LocationMarkerStyles.contrastRatio(spec.shadow, backdrop.color)
                val glyph = LocationMarkerStyles.contrastRatio(spec.glyph, spec.fill)
                assertTrue(fill >= 3.0, "$style fill contrast $fill against $backdrop")
                assertTrue(rim >= 3.0, "$style rim contrast $rim against $backdrop")
                assertTrue(shadow >= 3.0, "$style shadow contrast $shadow against $backdrop")
                assertTrue(glyph >= 4.5, "$style glyph contrast $glyph on fill")
                assertTrue(LocationMarkerStyles.contrastAgainst(style, backdrop) >= 3.0)
            }
        }
        // Persistence round-trip through the contract key.
        assertEquals("classic", SettingsPreferenceContract.spec("locationMarkerStyle")?.defaultValue)
        for (style in LocationMarkerStyle.entries) assertEquals(style, LocationMarkerStyle.of(style.key))
        assertEquals(LocationMarkerStyle.ARROW_3D, LocationMarkerStyle.of(" ARROW_3D "))
        assertEquals(LocationMarkerStyle.CLASSIC, LocationMarkerStyle.of("bogus"))
    }

    // ------------------------------------------------------------------ H4

    @Test
    fun h4ShortcutsPinUnpinReorderAndResetRoundTrip() {
        val start = QuickShortcuts.parseConfig(null)
        assertEquals(QuickShortcuts.DEFAULT_ORDER, start.order)
        assertTrue(start.hidden.isEmpty())
        assertTrue(start.isDefault)
        // Pin/unpin round-trip.
        val hidden = QuickShortcuts.hide(start, QuickShortcutId.FUEL)
        assertFalse(hidden.isVisible(QuickShortcutId.FUEL))
        assertTrue(hidden.isVisible(QuickShortcutId.HOME))
        val stored = QuickShortcuts.serializeConfig(hidden)
        val parsed = QuickShortcuts.parseConfig(stored)
        assertFalse(parsed.isVisible(QuickShortcutId.FUEL))
        assertEquals(hidden.order, parsed.order)
        assertEquals(hidden.hidden, parsed.hidden)
        val shown = QuickShortcuts.show(parsed, QuickShortcutId.FUEL)
        assertTrue(shown.isVisible(QuickShortcutId.FUEL))
        assertTrue(shown.hidden.isEmpty())
        // MORE stays available and cannot be hidden.
        assertEquals(start, QuickShortcuts.hide(start, QuickShortcutId.MORE))
        // Reorder up/down.
        val moved = QuickShortcuts.move(start, QuickShortcutId.PARKING, -1)
        assertEquals(
            listOf(QuickShortcutId.HOME, QuickShortcutId.PARKING, QuickShortcutId.WORK, QuickShortcutId.FUEL, QuickShortcutId.FOOD, QuickShortcutId.MORE),
            moved.order,
        )
        assertEquals(moved.order, QuickShortcuts.parseConfig(QuickShortcuts.serializeConfig(moved)).order)
        // Hiding every pinnable shortcut leaves a clean MORE-only strip.
        var allHidden = start
        for (id in listOf(QuickShortcutId.HOME, QuickShortcutId.WORK, QuickShortcutId.PARKING, QuickShortcutId.FUEL, QuickShortcutId.FOOD)) {
            allHidden = QuickShortcuts.hide(allHidden, id)
        }
        assertEquals(listOf(QuickShortcutId.MORE), allHidden.order)
        assertEquals(5, allHidden.hidden.size)
        assertEquals(allHidden.hidden, QuickShortcuts.parseConfig(QuickShortcuts.serializeConfig(allHidden)).hidden)
        // Reset to default.
        assertTrue(QuickShortcuts.resetConfig().isDefault)
        assertEquals(QuickShortcuts.DEFAULT_ORDER, QuickShortcuts.resetConfig().order)
        // Historical parser/serializer stay valid.
        assertEquals("HOME,WORK,PARKING,FUEL,FOOD,MORE", QuickShortcuts.serialize(QuickShortcuts.parse("HOME,WORK,PARKING,FUEL,FOOD,MORE")))
    }

    // ------------------------------------------------------------------ H5

    @Test
    fun h5PrivateModeBlocksRecordingAndRevokesLiveSharing() {
        assertFalse(TripHistoryStore.shouldRecord(privateMode = true, simulated = false, distanceMeters = 5000.0, arrived = true))
        assertTrue(TripHistoryStore.shouldRecord(privateMode = false, simulated = false, distanceMeters = 5000.0, arrived = true))
        val session = LiveTripShareCoordinator.start(
            recipient = "Anna", destination = "Office", durationMinutes = 30,
            untilArrival = false, nowMillis = 1_000L, privateMode = false,
        )
        assertNotNull(session)
        val revoked = LiveTripShareCoordinator.applyPrivateMode(session, privateMode = true)!!
        assertFalse(revoked.active)
        assertFalse(LiveTripShareCoordinator.isEffectivelyActive(revoked, 2_000L, privateMode = true))
        assertNull(LiveTripShareCoordinator.start(
            recipient = "Anna", destination = "Office", durationMinutes = 30,
            untilArrival = false, nowMillis = 1_000L, privateMode = true,
        ))
    }

    @Test
    fun h5EveryClearActionHasLocalizedConsequencesAndPreservesUnrelatedData() {
        val full = PrivacyDataState(
            tripHistory = listOf("t1", "t2"),
            recents = listOf("q1", "q2", "q3"),
            recentPlaces = listOf("p1"),
            saved = listOf("s1", "s2", "s3", "s4"),
            collections = listOf("c1", "c2"),
            home = "h", work = "w",
            offlineRegions = listOf("r1", "r2"),
            offlineBytes = 2_000_000L,
            mapCacheEntries = 42,
            mapCacheBytes = 12_800L,
        )
        for (action in PrivacyClearAction.entries) {
            for (czech in listOf(false, true)) {
                val title = PrivacyControlPolicy.title(action, czech)
                val summary = PrivacyControlPolicy.summary(action, full, czech)
                val consequence = PrivacyControlPolicy.consequence(action, czech)
                assertTrue(title.isNotBlank(), "$action title")
                assertTrue(summary.isNotBlank(), "$action summary")
                assertTrue(consequence.isNotBlank(), "$action consequence")
                // Every consequence explicitly states both what is removed and what is preserved.
                assertTrue(consequence.contains("zůstanou zachovány") || consequence.contains("preserved"), "$action consequence: $consequence")
                assertTrue(consequence.contains("Odstraní") || consequence.contains("Removes"), "$action consequence: $consequence")
            }
        }
        // Accurate counts/sizes.
        assertTrue(PrivacyControlPolicy.summary(PrivacyClearAction.TRIP_HISTORY, full, false).contains("2"))
        assertTrue(PrivacyControlPolicy.summary(PrivacyClearAction.RECENTS, full, false).contains("3"))
        assertTrue(PrivacyControlPolicy.summary(PrivacyClearAction.RECENTS, full, false).contains("1"))
        assertTrue(PrivacyControlPolicy.summary(PrivacyClearAction.SAVED_PLACES_AND_COLLECTIONS, full, false).contains("4"))
        assertTrue(PrivacyControlPolicy.summary(PrivacyClearAction.SAVED_PLACES_AND_COLLECTIONS, full, false).contains("2"))
        assertTrue(PrivacyControlPolicy.summary(PrivacyClearAction.MAP_AND_OFFLINE_CACHE, full, false).contains("42"))
        assertTrue(PrivacyControlPolicy.summary(PrivacyClearAction.MAP_AND_OFFLINE_CACHE, full, false).contains("2"))

        // Granular clears touch only their own data.
        val noTrips = PrivacyControlPolicy.clear(full, PrivacyClearAction.TRIP_HISTORY)
        assertTrue(noTrips.tripHistory.isEmpty())
        assertEquals(full.saved, noTrips.saved)
        assertEquals(full.recents, noTrips.recents)
        assertEquals(full.collections, noTrips.collections)
        assertEquals(full.home, noTrips.home)
        assertEquals(full.offlineRegions, noTrips.offlineRegions)

        val noRecents = PrivacyControlPolicy.clear(full, PrivacyClearAction.RECENTS)
        assertTrue(noRecents.recents.isEmpty() && noRecents.recentPlaces.isEmpty())
        assertEquals(full.tripHistory, noRecents.tripHistory)
        assertEquals(full.saved, noRecents.saved)

        val noSaved = PrivacyControlPolicy.clear(full, PrivacyClearAction.SAVED_PLACES_AND_COLLECTIONS)
        assertTrue(noSaved.saved.isEmpty() && noSaved.collections.isEmpty())
        assertEquals("h", noSaved.home)
        assertEquals("w", noSaved.work)
        assertEquals(full.tripHistory, noSaved.tripHistory)
        assertEquals(full.offlineRegions, noSaved.offlineRegions)
        val noSavedHome = PrivacyControlPolicy.clear(full, PrivacyClearAction.SAVED_PLACES_AND_COLLECTIONS, clearHomeWork = true)
        assertNull(noSavedHome.home)
        assertNull(noSavedHome.work)

        val noCache = PrivacyControlPolicy.clear(full, PrivacyClearAction.MAP_AND_OFFLINE_CACHE)
        assertTrue(noCache.offlineRegions.isEmpty())
        assertEquals(0, noCache.mapCacheEntries)
        assertEquals(full.saved, noCache.saved)
        assertEquals(full.tripHistory, noCache.tripHistory)
        assertEquals(full.home, noCache.home)
    }

    // ------------------------------------------------------------------ H6

    @Test
    fun h6ReturningUsersNeverSeeOnboardingAndStepsSkipCleanly() {
        // New install: both flags absent -> show two-step onboarding.
        assertTrue(OnboardingPolicy.shouldShowOnboarding(welcomed = false, hasReturningUserData = false))
        assertFalse(OnboardingPolicy.shouldShowOnboarding(welcomed = true, hasReturningUserData = false))
        assertFalse(OnboardingPolicy.shouldShowOnboarding(welcomed = false, hasReturningUserData = true))
        // Any returning data proves an existing user, even if the old version never saved `welcomed`.
        assertTrue(OnboardingPolicy.hasReturningUserData(savedPlaces = 1, homeSet = false, workSet = false, tripHistory = 0, recents = 0))
        assertTrue(OnboardingPolicy.hasReturningUserData(savedPlaces = 0, homeSet = true, workSet = false, tripHistory = 0, recents = 0))
        assertTrue(OnboardingPolicy.hasReturningUserData(savedPlaces = 0, homeSet = false, workSet = true, tripHistory = 0, recents = 0))
        assertTrue(OnboardingPolicy.hasReturningUserData(savedPlaces = 0, homeSet = false, workSet = false, tripHistory = 1, recents = 0))
        assertTrue(OnboardingPolicy.hasReturningUserData(savedPlaces = 0, homeSet = false, workSet = false, tripHistory = 0, recents = 1))
        assertTrue(OnboardingPolicy.hasReturningUserData(savedPlaces = 0, homeSet = false, workSet = false, tripHistory = 0, recents = 0, recentPlaces = 1))
        assertFalse(OnboardingPolicy.hasReturningUserData(0, false, false, 0, 0))
        // Upgraded returning users are auto-marked welcomed; already welcomed users are untouched.
        assertTrue(OnboardingPolicy.shouldAutoMarkWelcomed(welcomed = false, hasReturningUserData = true))
        assertFalse(OnboardingPolicy.shouldAutoMarkWelcomed(welcomed = true, hasReturningUserData = true))
        assertFalse(OnboardingPolicy.shouldAutoMarkWelcomed(welcomed = false, hasReturningUserData = false))

        // Two concise steps; skip/back on step 0 never traps.
        assertEquals(2, OnboardingPolicy.STEP_COUNT)
        assertEquals(OnboardingPolicy.STEP_SOURCE, 0)
        assertEquals(OnboardingPolicy.STEP_PERMISSIONS, 1)
        assertEquals(1, OnboardingPolicy.nextStep(0))
        assertNull(OnboardingPolicy.nextStep(1))
        assertEquals(0, OnboardingPolicy.backStep(1))
        assertNull(OnboardingPolicy.backStep(0))
        assertTrue(OnboardingPolicy.canContinueWithoutPermissions())

        // Permission-denied/skipped graceful fallback is explicit in both languages.
        for (permission in OnboardingPermission.entries) {
            for (czech in listOf(false, true)) {
                val denied = OnboardingPolicy.permissionFallbackText(permission, granted = false, czech = czech)
                val granted = OnboardingPolicy.permissionFallbackText(permission, granted = true, czech = czech)
                assertTrue(denied.isNotBlank() && granted.isNotBlank())
                assertTrue(denied != granted)
            }
        }
        assertTrue(OnboardingPolicy.permissionFallbackText(OnboardingPermission.LOCATION, false, false).contains("still"))
        assertTrue(OnboardingPolicy.permissionFallbackText(OnboardingPermission.NOTIFICATIONS, false, true).contains("aplikaci"))
        assertTrue(OnboardingPolicy.stepTitle(0, false).isNotBlank() && OnboardingPolicy.stepTitle(0, true).isNotBlank())
        assertTrue(OnboardingPolicy.stepSubtitle(1, false).isNotBlank() && OnboardingPolicy.stepSubtitle(1, true).isNotBlank())
    }

    @Test
    fun hSettingsContractAppendsOnlyNavMetricsAndMarkerStyle() {
        val keys = SettingsPreferenceContract.specs.map { it.key }
        // Stage H appended exactly these two in its own slice; V2 A1 later appended the AI
        // keys after them, so they are now the third/fourth from the end.
        assertEquals(
            listOf("navMetrics", "locationMarkerStyle", "aiEnabled", "aiEngine", "aiWifiOnly", "transitStopModes", "transitVehicleSource", "fuelGrade"),
            keys.takeLast(8),
        )
        assertEquals("default", SettingsPreferenceContract.spec("navMetrics")?.defaultValue)
        assertEquals("classic", SettingsPreferenceContract.spec("locationMarkerStyle")?.defaultValue)
        assertTrue(SettingsPreferenceContract.validate())
    }
}
