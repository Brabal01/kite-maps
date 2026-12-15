package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stage F: Settings hierarchy, shared icon roles, CZ/EN copy, live summaries and preference guardrails. */
class AuroraStageFSettingsTests {
    private val full = SettingsSummaryInput(
        defaultModeLabel = "Drive",
        themeLabel = "Dark",
        mapEngineLabel = "Apple Maps",
        unitsLabel = "Kilometers",
        transitProviderLabel = "Oběhy",
        version = "1.45.0",
        homeSet = true,
        workSet = true,
        transitLines = true,
        transitStops = false,
        transitVehicles = true,
        speedCameras = true,
        plateCameras = true,
        surveillanceCameras = false,
        wazeOn = true,
        liveCams = true,
        noGoogle = false,
    )

    @Test
    fun everySettingsPageBelongsToOneMenuOrAboutEntry() {
        val menu = SettingsMenuModel.menuSections
        val children = SettingsMenuModel.aboutChildren
        assertEquals(menu.size, menu.toSet().size, "a menu page must not be listed twice")
        assertEquals(children.size, children.toSet().size)
        assertEquals(
            SettingsSection.entries.toSet() - setOf(SettingsSection.MENU),
            (menu + children).toSet(),
            "every subpage must be reachable from the main menu or About",
        )
        assertFalse(SettingsSection.MENU in menu)
        assertTrue(SettingsSection.DIAGNOSTICS !in menu && SettingsSection.CREDITS !in menu)
        assertEquals(SettingsSection.ABOUT, SettingsSection.DIAGNOSTICS.parent)
        assertEquals(SettingsSection.ABOUT, SettingsSection.CREDITS.parent)
        for (section in SettingsSection.entries - SettingsSection.MENU) {
            assertTrue(section.title.cs.isNotBlank())
            assertTrue(section.title.en.isNotBlank())
            assertNotNull(section.role)
        }
    }

    @Test
    fun layersAndSettingsShareTheSameFeatureRoles() {
        assertEquals(LayerFeatureRoles.transit, SettingsFeatureRoles.transit)
        assertEquals(LayerFeatureRoles.lines, SettingsFeatureRoles.transitLines)
        assertEquals(LayerFeatureRoles.stops, SettingsFeatureRoles.transitStops)
        assertEquals(LayerFeatureRoles.liveVehicles, SettingsFeatureRoles.transitVehicles)
        assertEquals(LayerFeatureRoles.speedCameras, SettingsFeatureRoles.speedCameras)
        assertEquals(LayerFeatureRoles.plateCameras, SettingsFeatureRoles.plateCameras)
        assertEquals(LayerFeatureRoles.surveillance, SettingsFeatureRoles.surveillance)
        assertEquals(LayerFeatureRoles.liveCameras, SettingsFeatureRoles.liveCameras)
        assertEquals(LayerFeatureRoles.roadAlerts, SettingsFeatureRoles.roadAlerts)
        assertEquals(FeatureRole.MAP_LAYERS, SettingsSection.MAP.role)
        assertEquals(FeatureRole.BASEMAP, LayerFeatureRoles.basemap)
        assertEquals(FeatureRole.SATELLITE, LayerFeatureRoles.satellite)
        assertEquals(FeatureRole.TERRAIN, LayerFeatureRoles.terrain)
        // The features the brief calls out stay distinguishable without relying on colour alone.
        val distinct = setOf(
            FeatureRole.MAP_LAYERS, FeatureRole.SPEED_CAMERAS, FeatureRole.ROAD_ALERTS,
            FeatureRole.TRANSIT_VEHICLES, FeatureRole.TRANSIT_PROVIDER, FeatureRole.LIVE_CAMERAS,
        )
        assertEquals(6, distinct.map { it.key }.toSet().size)
        assertEquals(FeatureRole.entries.size, FeatureRole.entries.map { it.key }.toSet().size)
        val wazeRoles = WazeAlert.Kind.entries.map { SettingsFeatureRoles.wazeKind(it) }
        assertEquals(WazeAlert.Kind.entries.size, wazeRoles.toSet().size, "each report kind needs its own vector role")
    }

    @Test
    fun menuSummariesUseLiveValuesAndBothLanguages() {
        assertEquals("Apple Maps · Dark", SettingsSummaries.menuValue(SettingsSection.MAP, full, AppLanguage.EN))
        assertEquals("Apple Maps · Dark", SettingsSummaries.menuValue(SettingsSection.MAP, full, AppLanguage.CS))
        assertEquals("Drive", SettingsSummaries.menuValue(SettingsSection.DRIVING, full, AppLanguage.EN))
        assertEquals("Oběhy", SettingsSummaries.menuValue(SettingsSection.TRANSIT, full, AppLanguage.EN))
        assertEquals("2 on", SettingsSummaries.menuValue(SettingsSection.CAMERAS, full, AppLanguage.EN))
        assertEquals("2 zapnuté", SettingsSummaries.menuValue(SettingsSection.CAMERAS, full, AppLanguage.CS))
        assertEquals("On", SettingsSummaries.menuValue(SettingsSection.WAZE, full, AppLanguage.EN))
        assertEquals("Zapnuto", SettingsSummaries.menuValue(SettingsSection.LIVECAMS, full, AppLanguage.CS))
        assertEquals("Google allowed", SettingsSummaries.menuValue(SettingsSection.PRIVACY, full, AppLanguage.EN))
        assertEquals("Domov + práce", SettingsSummaries.menuValue(SettingsSection.PLACES, full, AppLanguage.CS))
        assertEquals("1.45.0", SettingsSummaries.menuValue(SettingsSection.ABOUT, full, AppLanguage.EN))
        assertEquals("Připraveno", SettingsSummaries.menuValue(SettingsSection.DIAGNOSTICS, full, AppLanguage.CS))
        assertEquals("GPL-3.0", SettingsSummaries.menuValue(SettingsSection.CREDITS, full, AppLanguage.EN))
        assertEquals("2 on", SettingsSummaries.transitLayers(full, AppLanguage.EN))
        assertEquals("2 zapnuté", SettingsSummaries.transitLayers(full, AppLanguage.CS))

        val private = full.copy(noGoogle = true)
        assertEquals("Open data only", SettingsSummaries.menuValue(SettingsSection.PRIVACY, private, AppLanguage.EN))
        assertEquals("Pouze otevřená data", SettingsSummaries.menuValue(SettingsSection.PRIVACY, private, AppLanguage.CS))
        val empty = SettingsSummaryInput()
        assertEquals("Off", SettingsSummaries.menuValue(SettingsSection.CAMERAS, empty, AppLanguage.EN))
        assertEquals("Not set", SettingsSummaries.menuValue(SettingsSection.PLACES, empty, AppLanguage.EN))
    }

    @Test
    fun everyMenuEntryHasAConcreteValueInBothLanguages() {
        for (section in SettingsMenuModel.menuSections + SettingsMenuModel.aboutChildren) {
            for (lang in AppLanguage.entries) {
                assertTrue(
                    SettingsSummaries.menuValue(section, full, lang).isNotBlank(),
                    "missing $lang menu value for $section",
                )
                assertTrue(SettingsCopy.detail(section, lang).isNotBlank(), "missing $lang detail for $section")
            }
        }
        for (group in SettingsMenuModel.groups) {
            assertTrue(group.title.cs.isNotBlank() && group.title.en.isNotBlank())
            assertTrue(group.items.isNotEmpty())
        }
    }

    @Test
    fun czechAndEnglishCopySelectTheRightLanguage() {
        assertEquals(AppLanguage.CS, AppLanguage.of("cs-CZ"))
        assertEquals(AppLanguage.CS, AppLanguage.of("CS"))
        assertEquals(AppLanguage.EN, AppLanguage.of("en-GB"))
        assertEquals(AppLanguage.EN, AppLanguage.of(null))
        assertEquals("Nastavení", SettingsCopy.title.text(AppLanguage.CS))
        assertEquals("Settings", SettingsCopy.title.text(AppLanguage.EN))
        assertEquals("Zpět", SettingsCopy.back.text(AppLanguage.CS))
        assertEquals("Back", SettingsCopy.back.text(AppLanguage.EN))
        assertTrue(SettingsCopy.subtitle.cs.isNotBlank() && SettingsCopy.subtitle.en.isNotBlank())
        assertEquals("Mapa", SettingsSection.MAP.title.text(AppLanguage.CS))
        assertEquals("Map", SettingsSection.MAP.title.text(AppLanguage.EN))
    }

    @Test
    fun existingPreferenceKeysAndDefaultsAreFrozen() {
        assertTrue(SettingsPreferenceContract.validate())
        assertEquals(SettingsPreferenceContract.specs.size, SettingsPreferenceContract.keys.size)
        val required = setOf(
            "theme", "appLanguage", "mapEngine", "mapPlaces", "units", "voice", "voiceAlertsOnly", "traffic", "satellite",
            "terrain", "transitLines", "transitStops", "transitVehicles", "transitFilterModes",
            "transitVehicleModes", "transitSource",
            "avoidTolls", "avoidHighways", "routeProvider", "noGoogle", "speedCameras", "surveillanceCameras",
            "plateCameras", "cameraWarnings", "speedingAlert", "mapZoom", "driveLook", "waze", "wazeAsked",
            "wazeKinds", "wazeOnMap", "wazeVoice", "wazeMaxAge", "wazeHeatmap", "policeRisk", "policeAircraft",
            "parkingButton", "autoDrive", "cleanCar", "trip", "liveCams", "liveRoadCams", "liveWebcams",
            "liveCamsOnRoute", "home", "work", "parking", "welcomed", "defaultMode", "saved", "recents", "recentPlaces",
            // Stage A-1 optional addition (default off; every historical key/default above unchanged).
            "highContrastDayNav",
            // Stage A-2/B optional addition (default order; historical keys/defaults unchanged).
            "quickShortcutOrder",
            // Stage C-2a optional additions (defaults keep the historical route).
            "avoidFerries", "avoidUnpaved", "avoidStairs", "routePreference",
            // Stage D-2b optional additions (historical keys/defaults above unchanged).
            "voiceFrequency", "voiceVolume",
            // Stage F-1 optional addition (default empty; historical keys/defaults unchanged).
            "favoriteTransitLines",
            // Stage F-3 optional addition (default by_mode; historical keys/defaults unchanged).
            "transitLineColorMode",
            // Stage G-3 optional addition (default empty; historical keys/defaults unchanged).
            "offlineRegions",
            // Stage G-4 optional additions (defaults keep recording/timers off).
            "privateMode", "tripHistory", "parkingTimer", "parkingNote", "evProfile",
            "placeCollections", "travelMode",
            // Stage H optional additions (defaults preserve the classic trip row/marker).
            "navMetrics", "locationMarkerStyle",
            // V2 A1 optional additions (AI off until explicit opt-in; historical keys unchanged).
            "aiEnabled", "aiEngine", "aiWifiOnly",
            // V2 B2 optional addition (Stops' own mode filter; historical keys unchanged).
            "transitStopModes",
            // V2 C3 optional addition (vehicle-only source; historical keys unchanged).
            "transitVehicleSource",
            // Stage I optional addition (persisted fuel grade; historical keys unchanged).
            "fuelGrade",
        )
        assertEquals(required, SettingsPreferenceContract.keys)
        assertEquals("SYSTEM", SettingsPreferenceContract.spec("theme")?.defaultValue)
        assertEquals("EN", SettingsPreferenceContract.spec("appLanguage")?.defaultValue)
        assertEquals("AUTO", SettingsPreferenceContract.spec("transitSource")?.defaultValue)
        assertEquals("empty", SettingsPreferenceContract.spec("transitFilterModes")?.defaultValue)
        assertEquals("all", SettingsPreferenceContract.spec("transitVehicleModes")?.defaultValue)
        assertEquals("120", SettingsPreferenceContract.spec("wazeMaxAge")?.defaultValue)
        assertEquals("POLICE,ACCIDENT,HAZARD,WEATHER", SettingsPreferenceContract.spec("wazeKinds")?.defaultValue)
        assertEquals("platform-default", SettingsPreferenceContract.spec("mapEngine")?.defaultValue)
        assertEquals("false", SettingsPreferenceContract.spec("avoidFerries")?.defaultValue)
        assertEquals("false", SettingsPreferenceContract.spec("avoidUnpaved")?.defaultValue)
        assertEquals("false", SettingsPreferenceContract.spec("avoidStairs")?.defaultValue)
        assertEquals("fastest", SettingsPreferenceContract.spec("routePreference")?.defaultValue)
        assertEquals("normal", SettingsPreferenceContract.spec("voiceFrequency")?.defaultValue)
        assertEquals("normal", SettingsPreferenceContract.spec("voiceVolume")?.defaultValue)
        assertEquals("empty", SettingsPreferenceContract.spec("favoriteTransitLines")?.defaultValue)
        assertEquals("by_mode", SettingsPreferenceContract.spec("transitLineColorMode")?.defaultValue)
        assertEquals("[]", SettingsPreferenceContract.spec("offlineRegions")?.defaultValue)
        assertEquals("false", SettingsPreferenceContract.spec("privateMode")?.defaultValue)
        assertEquals("[]", SettingsPreferenceContract.spec("tripHistory")?.defaultValue)
        assertEquals("null", SettingsPreferenceContract.spec("parkingTimer")?.defaultValue)
        assertEquals("", SettingsPreferenceContract.spec("parkingNote")?.defaultValue)
        assertEquals("null", SettingsPreferenceContract.spec("evProfile")?.defaultValue)
        assertEquals("[]", SettingsPreferenceContract.spec("placeCollections")?.defaultValue)
        assertEquals("off", SettingsPreferenceContract.spec("travelMode")?.defaultValue)
        assertEquals("default", SettingsPreferenceContract.spec("navMetrics")?.defaultValue)
        assertEquals("classic", SettingsPreferenceContract.spec("locationMarkerStyle")?.defaultValue)
        assertEquals("false", SettingsPreferenceContract.spec("aiEnabled")?.defaultValue)
        assertEquals("AUTO_LOCAL", SettingsPreferenceContract.spec("aiEngine")?.defaultValue)
        assertEquals("true", SettingsPreferenceContract.spec("aiWifiOnly")?.defaultValue)
        assertEquals("all", SettingsPreferenceContract.spec("transitStopModes")?.defaultValue)
        assertEquals("AUTO", SettingsPreferenceContract.spec("transitVehicleSource")?.defaultValue)
        assertEquals("UNLEADED_95_E10", SettingsPreferenceContract.spec("fuelGrade")?.defaultValue)
        // The historical speeding toggle stays the one canonical key (default off).
        assertEquals("false", SettingsPreferenceContract.spec("speedingAlert")?.defaultValue)
        assertNull(SettingsPreferenceContract.spec("speedLimitAlert"))
    }

    @Test
    fun englishIsTheDefaultEvenOnACzechSystemAndExplicitCzechSurvives() {
        // A Czech iPhone must not switch the whole UI by itself.
        assertEquals(AppLanguage.EN, AppLanguagePolicy.defaultForSystem("cs"))
        assertEquals(AppLanguage.EN, AppLanguagePolicy.resolve(saved = null, legacy = null, systemLanguage = "cs-CZ"))
        // A deliberate choice, including the legacy key from an older build, is preserved.
        assertEquals(AppLanguage.CS, AppLanguagePolicy.resolve(saved = "CS", legacy = null, systemLanguage = "en-GB"))
        assertEquals(AppLanguage.EN, AppLanguagePolicy.resolve(saved = "EN", legacy = "CS", systemLanguage = "cs-CZ"))
        assertEquals(AppLanguage.CS, AppLanguagePolicy.resolve(saved = null, legacy = "cs", systemLanguage = "en-GB"))
        // The same effective choice drives provider/voice language codes.
        AppLanguageChoice.language = AppLanguage.EN
        assertEquals("en", AppLanguageChoice.code)
        assertEquals("en-US", AppLanguageChoice.tag)
        AppLanguageChoice.language = AppLanguage.CS
        assertEquals("cs", AppLanguageChoice.code)
        assertEquals("cs-CZ", AppLanguageChoice.tag)
        AppLanguageChoice.language = AppLanguage.EN
    }

    @Test
    fun accessibilityAndRowAnatomyContractsStayConcrete() {
        assertTrue(SettingsLayout.MIN_TOUCH_TARGET_DP >= 44)
        assertTrue(SettingsLayout.ICON_CONTAINER_DP in 34..38)
        assertTrue(SettingsLayout.ICON_GLYPH_DP in 18..22)
        assertTrue(SettingsLayout.ROW_CORNER_DP in 14..20)
        assertEquals("Home, Domov", SettingsLayout.accessibilityLabel("Home", "Domov", AppLanguage.CS))
        assertEquals("Home", SettingsLayout.accessibilityLabel("Home", "  ", AppLanguage.EN))
        for (section in SettingsMenuModel.menuSections) {
            assertTrue(section.role.key.isNotBlank())
            assertTrue(
                SettingsLayout.accessibilityLabel(
                    section.title.text(AppLanguage.EN),
                    SettingsSummaries.menuValue(section, full, AppLanguage.EN),
                    AppLanguage.EN,
                ).contains(section.title.en),
            )
        }
    }
}
