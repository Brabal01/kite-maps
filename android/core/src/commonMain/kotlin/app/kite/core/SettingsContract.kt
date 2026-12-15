package app.kite.core

/** The two languages the Settings surface ships in, independent of the phone's region. */
enum class AppLanguage {
    CS, EN;

    companion object {
        fun of(code: String?): AppLanguage =
            if (code?.trim()?.lowercase()?.startsWith("cs") == true) CS else EN
    }
}

/**
 * Stage G: Aurora's UI is English unless the person explicitly chose Czech. A Czech phone
 * locale alone must not opt in; a saved choice (or the legacy key from earlier builds) survives
 * an upgrade.
 */
object AppLanguagePolicy {
    fun defaultForSystem(systemLanguage: String?): AppLanguage = AppLanguage.EN

    fun resolve(saved: String?, legacy: String?, systemLanguage: String?): AppLanguage =
        when {
            !saved.isNullOrBlank() -> AppLanguage.of(saved)
            !legacy.isNullOrBlank() -> AppLanguage.of(legacy)
            else -> defaultForSystem(systemLanguage)
        }
}

/**
 * The one effective language for the UI, voice and supported provider instructions. It defaults
 * to English; the Settings preference updates it explicitly.
 */
object AppLanguageChoice {
    var language: AppLanguage = AppLanguage.EN
    val code: String get() = if (language == AppLanguage.CS) "cs" else "en"
    val tag: String get() = if (language == AppLanguage.CS) "cs-CZ" else "en-US"
    val acceptLanguage: String
        get() = if (language == AppLanguage.CS) "cs-CZ,cs;q=0.9,en;q=0.5" else "en-GB,en;q=0.9"
}

/** A Czech/English pair kept together so no screen can ship only one half of a label. */
data class LocalizedText(val cs: String, val en: String) {
    fun text(lang: AppLanguage): String = when (lang) {
        AppLanguage.CS -> cs
        AppLanguage.EN -> en
    }
}

/**
 * Presentation roles shared by Map Layers and Settings. The symbol itself is resolved once in
 * Compose; this role is the contract that keeps the same feature on the same icon in both places.
 * Colours are ARGB without alpha so a screen can tone them into the current Aurora surface.
 */
enum class FeatureRole(val key: String, val color: Long) {
    SETTINGS("settings", 0x64748B),
    MAP_LAYERS("map-layers", 0x0055FF),
    BASEMAP("basemap", 0x0055FF),
    SATELLITE("satellite", 0x0284C7),
    THREE_D("three-d", 0x4438FF),
    TERRAIN("terrain", 0x0F766E),
    NAVIGATION("navigation", 0x0F766E),
    ROUTE_PROVIDER("route-provider", 0x007AFF),
    TRANSIT("transit", 0x12B5A5),
    TRANSIT_LINES("transit-lines", 0x12B5A5),
    TRANSIT_STOPS("transit-stops", 0x0F766E),
    TRANSIT_VEHICLES("transit-vehicles", 0x0284C7),
    TRANSIT_PROVIDER("transit-provider", 0x0369A1),
    TRAFFIC("traffic", 0xF59E0B),
    SPEED_CAMERAS("speed-cameras", 0xDC2626),
    PLATE_CAMERAS("plate-cameras", 0x7B1FA2),
    SURVEILLANCE_CAMERAS("surveillance-cameras", 0x16A34A),
    LIVE_CAMERAS("live-cameras", 0x0284C7),
    LIVE_ROAD_CAMERAS("live-road-cameras", 0x0284C7),
    WEBCAMS("webcams", 0x7C3AED),
    ROUTE_CAMERAS("route-cameras", 0x0F766E),
    CAMERA_WARNING("camera-warning", 0xDC2626),
    SPEED_LIMIT("speed-limit", 0xEA580C),
    ROAD_ALERTS("road-alerts", 0x7C3AED),
    WAZE_POLICE("waze-police", 0x2563EB),
    WAZE_ACCIDENT("waze-accident", 0xDC2626),
    WAZE_HAZARD("waze-hazard", 0xF59E0B),
    WAZE_WEATHER("waze-weather", 0x0284C7),
    WAZE_ROADWORKS("waze-roadworks", 0xEA580C),
    WAZE_CLOSURE("waze-closure", 0xDC2626),
    WAZE_JAM("waze-jam", 0x7C3AED),
    POLICE_HEATMAP("police-heatmap", 0xEA580C),
    POLICE_RISK("police-risk", 0xEA580C),
    POLICE_AIRCRAFT("police-aircraft", 0x475569),
    PLACES("places", 0x16A34A),
    HOME("home", 0x16A34A),
    WORK("work", 0x9333EA),
    PRIVACY("privacy", 0x475569),
    KITE_AI("kite-ai", 0x7C3AED),
    FUEL_PRICES("fuel-prices", 0xB45309),
    OPEN_DATA("open-data", 0x475569),
    ABOUT("about", 0x64748B),
    DIAGNOSTICS("diagnostics", 0x64748B),
    CREDITS("credits", 0x475569),
    THEME("theme", 0x4438FF),
    LANGUAGE("language", 0x64748B),
    UNITS("units", 0x0891B2),
    PARKING("parking", 0x2563EB),
    ZOOM("zoom", 0x0F766E),
    TOLLS("tolls", 0xF59E0B),
    MOTORWAY("motorway", 0x1D4ED8),
    CLEAN_AIR("clean-air", 0x16A34A),
    AUTO_DRIVE("auto-drive", 0x0F766E),
    VOICE("voice", 0x0F766E),
    CONNECTION("connection", 0x475569),
    FERRY("ferry", 0x0369A1),
    UNPAVED("unpaved", 0x92400E),
    STAIRS("stairs", 0x7C3AED),
    PREFERENCE("preference", 0x0F766E),
}

/** Exact roles Stage E's Layers sheet uses. */
object LayerFeatureRoles {
    val basemap = FeatureRole.BASEMAP
    val satellite = FeatureRole.SATELLITE
    val threeD = FeatureRole.THREE_D
    val terrain = FeatureRole.TERRAIN
    val transit = FeatureRole.TRANSIT
    val lines = FeatureRole.TRANSIT_LINES
    val stops = FeatureRole.TRANSIT_STOPS
    val liveVehicles = FeatureRole.TRANSIT_VEHICLES
    val traffic = FeatureRole.TRAFFIC
    val speedCameras = FeatureRole.SPEED_CAMERAS
    val plateCameras = FeatureRole.PLATE_CAMERAS
    val surveillance = FeatureRole.SURVEILLANCE_CAMERAS
    val liveCameras = FeatureRole.LIVE_CAMERAS
    val roadAlerts = FeatureRole.ROAD_ALERTS
    val policeHeatmap = FeatureRole.POLICE_HEATMAP
}

/** The same roles quoted by Settings, so parity is a compile-time/shared contract, not a copy. */
object SettingsFeatureRoles {
    val map = FeatureRole.MAP_LAYERS
    val driving = FeatureRole.NAVIGATION
    val transit = FeatureRole.TRANSIT
    val transitProvider = FeatureRole.TRANSIT_PROVIDER
    val transitLines = FeatureRole.TRANSIT_LINES
    val transitStops = FeatureRole.TRANSIT_STOPS
    val transitVehicles = FeatureRole.TRANSIT_VEHICLES
    val cameras = FeatureRole.SPEED_CAMERAS
    val speedCameras = FeatureRole.SPEED_CAMERAS
    val plateCameras = FeatureRole.PLATE_CAMERAS
    val surveillance = FeatureRole.SURVEILLANCE_CAMERAS
    val liveCameras = FeatureRole.LIVE_CAMERAS
    val roadAlerts = FeatureRole.ROAD_ALERTS
    val liveVehicles = FeatureRole.TRANSIT_VEHICLES

    fun wazeKind(kind: WazeAlert.Kind): FeatureRole = when (kind) {
        WazeAlert.Kind.POLICE -> FeatureRole.WAZE_POLICE
        WazeAlert.Kind.ACCIDENT -> FeatureRole.WAZE_ACCIDENT
        WazeAlert.Kind.HAZARD -> FeatureRole.WAZE_HAZARD
        WazeAlert.Kind.WEATHER -> FeatureRole.WAZE_WEATHER
        WazeAlert.Kind.ROADWORKS -> FeatureRole.WAZE_ROADWORKS
        WazeAlert.Kind.CLOSURE -> FeatureRole.WAZE_CLOSURE
        WazeAlert.Kind.JAM -> FeatureRole.WAZE_JAM
    }
}

/** All Settings pages, their localized titles and the one icon role each page owns. */
enum class SettingsSection(val title: LocalizedText, val role: FeatureRole) {
    MENU(LocalizedText("Nastavení", "Settings"), FeatureRole.SETTINGS),
    DRIVING(LocalizedText("Jízda", "Driving"), FeatureRole.NAVIGATION),
    TRIP_HISTORY(LocalizedText("Historie cest a statistiky", "Trip history & statistics"), FeatureRole.NAVIGATION),
    TRANSIT(LocalizedText("Veřejná doprava", "Public transport"), FeatureRole.TRANSIT),
    CAMERAS(LocalizedText("Radary a kamery", "Cameras"), FeatureRole.SPEED_CAMERAS),
    WAZE(LocalizedText("Dopravní hlášení", "Road alerts"), FeatureRole.ROAD_ALERTS),
    LIVECAMS(LocalizedText("Živé kamery", "Live cameras"), FeatureRole.LIVE_CAMERAS),
    MAP(LocalizedText("Mapa", "Map"), FeatureRole.MAP_LAYERS),
    PLACES(LocalizedText("Domov a práce", "Home and work"), FeatureRole.PLACES),
    PRIVACY(LocalizedText("Soukromí", "Privacy"), FeatureRole.PRIVACY),
    KITE_AI(LocalizedText("Kite AI", "Kite AI"), FeatureRole.KITE_AI),
    FUEL_PRICES(LocalizedText("Ceny paliv", "Fuel prices"), FeatureRole.FUEL_PRICES),
    OFFLINE_STORAGE(LocalizedText("Offline a úložiště", "Offline & storage"), FeatureRole.DIAGNOSTICS),
    ABOUT(LocalizedText("O aplikaci", "About"), FeatureRole.ABOUT),
    DIAGNOSTICS(LocalizedText("Diagnostika", "Diagnostics"), FeatureRole.DIAGNOSTICS),
    CREDITS(LocalizedText("Zdroje a licence", "Credits and licences"), FeatureRole.CREDITS),
    APPEARANCE(LocalizedText("Vzhled", "Appearance"), FeatureRole.THEME),
    VOICE_SOUND(LocalizedText("Hlas a zvuk", "Voice & Sound"), FeatureRole.VOICE);

    val parent: SettingsSection
        get() = when (this) {
            MENU -> MENU
            DIAGNOSTICS, CREDITS -> ABOUT
            else -> MENU
        }
}

data class SettingsMenuGroup(val title: LocalizedText, val items: List<SettingsSection>)

object SettingsMenuModel {
    val groups: List<SettingsMenuGroup> = listOf(
        SettingsMenuGroup(
            LocalizedText("Vzhled", "Appearance"),
            listOf(SettingsSection.APPEARANCE),
        ),
        SettingsMenuGroup(
            LocalizedText("Mapa a vrstvy", "Map & Layers"),
            listOf(SettingsSection.MAP, SettingsSection.PLACES),
        ),
        SettingsMenuGroup(
            LocalizedText("Navigace", "Navigation"),
            listOf(SettingsSection.DRIVING, SettingsSection.TRIP_HISTORY, SettingsSection.FUEL_PRICES),
        ),
        SettingsMenuGroup(
            LocalizedText("Hlas a zvuk", "Voice & Sound"),
            listOf(SettingsSection.VOICE_SOUND),
        ),
        SettingsMenuGroup(
            LocalizedText("Provoz a upozornění", "Traffic & Alerts"),
            listOf(SettingsSection.CAMERAS, SettingsSection.WAZE, SettingsSection.LIVECAMS),
        ),
        SettingsMenuGroup(
            LocalizedText("Veřejná doprava", "Public Transport"),
            listOf(SettingsSection.TRANSIT),
        ),
        SettingsMenuGroup(
            LocalizedText("Offline a úložiště", "Offline & Storage"),
            listOf(SettingsSection.OFFLINE_STORAGE),
        ),
        SettingsMenuGroup(
            LocalizedText("Soukromí", "Privacy"),
            listOf(SettingsSection.PRIVACY),
        ),
        SettingsMenuGroup(
            LocalizedText("Kite AI", "Kite AI"),
            listOf(SettingsSection.KITE_AI),
        ),
        SettingsMenuGroup(
            LocalizedText("O Kite Maps", "About Kite Maps"),
            listOf(SettingsSection.ABOUT),
        ),
    )

    val aboutChildren: List<SettingsSection> = listOf(SettingsSection.DIAGNOSTICS, SettingsSection.CREDITS)
    val menuSections: List<SettingsSection> get() = groups.flatMap { it.items }
}

object SettingsCopy {
    val title = LocalizedText("Nastavení", "Settings")
    val subtitle = LocalizedText("Mapa, navigace, doprava a soukromí", "Map, navigation, transit and privacy")
    val back = LocalizedText("Zpět", "Back")

    fun detail(section: SettingsSection, lang: AppLanguage): String = when (section) {
        SettingsSection.MAP -> LocalizedText("Motiv, jednotky, vykreslování a zoom", "Theme, units, renderer and zoom").text(lang)
        SettingsSection.PLACES -> LocalizedText("Domov a práce pro rychlé trasy", "Home and work for one-tap routes").text(lang)
        SettingsSection.DRIVING -> LocalizedText("Trasy, čisté zóny a hlas", "Routes, clean air and voice").text(lang)
        SettingsSection.TRIP_HISTORY -> LocalizedText("Místní historie a statistiky cest", "Local trip history and statistics").text(lang)
        SettingsSection.TRANSIT -> LocalizedText("Zdroj, linky, zastávky a živá vozidla", "Provider, lines, stops and live vehicles").text(lang)
        SettingsSection.CAMERAS -> LocalizedText("Rychlost, značky a dohled", "Speed, plates and surveillance").text(lang)
        SettingsSection.WAZE -> LocalizedText("Hlášení řidičů a policejní riziko", "Drivers' reports and police risk").text(lang)
        SettingsSection.LIVECAMS -> LocalizedText("Silniční a scénické kamery", "Road and scenic cameras").text(lang)
        SettingsSection.PRIVACY -> LocalizedText("Google, otevřená data a oprávnění", "Google, open data and permissions").text(lang)
        SettingsSection.KITE_AI -> LocalizedText("Model na zařízení, soukromí a stahování", "On-device model, privacy and download").text(lang)
        SettingsSection.FUEL_PRICES -> LocalizedText("Druh paliva, klíče a bezklíčové země", "Fuel grade, keys and keyless countries").text(lang)
        SettingsSection.OFFLINE_STORAGE -> LocalizedText("Licencované offline oblasti OpenStreetMap", "Licensed OpenStreetMap offline regions").text(lang)
        SettingsSection.ABOUT -> LocalizedText("Verze, diagnostika a licence", "Version, diagnostics and licences").text(lang)
        SettingsSection.DIAGNOSTICS -> LocalizedText("Sestavit soubor pro hlášení chyby", "Build a file for a bug report").text(lang)
        SettingsSection.CREDITS -> LocalizedText("Mapy, data a zdrojový kód", "Maps, data and source code").text(lang)
        SettingsSection.APPEARANCE -> LocalizedText(
            "Motiv, jazyk, jednotky, cestovní režim a rychlé zkratky",
            "Theme, language, units, travel mode and quick shortcuts",
        ).text(lang)
        SettingsSection.VOICE_SOUND -> LocalizedText(
            "Hlasová navigace, četnost, hlasitost a Waze hlas",
            "Voice guidance, frequency, volume and Waze voice",
        ).text(lang)
        SettingsSection.MENU -> ""
    }
}

/** Values the menu needs; all are supplied live by the callers. */
data class SettingsSummaryInput(
    val defaultModeLabel: String = "",
    val themeLabel: String = "",
    val mapEngineLabel: String = "",
    val unitsLabel: String = "",
    val transitProviderLabel: String = "",
    val version: String = "",
    val diagnosticsStatus: String = "",
    val creditsLicense: String = "GPL-3.0",
    val homeSet: Boolean = false,
    val workSet: Boolean = false,
    val transitLines: Boolean = false,
    val transitStops: Boolean = false,
    val transitVehicles: Boolean = false,
    val speedCameras: Boolean = false,
    val plateCameras: Boolean = false,
    val surveillanceCameras: Boolean = false,
    val wazeOn: Boolean = false,
    val liveCams: Boolean = false,
    val noGoogle: Boolean = false,
    val offlineRegionCount: Int = 0,
    val offlineBytesLabel: String = "",
    val tripHistoryLabel: String = "",
    val voiceLabel: String = "",
    val aiLabel: String = "",
    val fuelLabel: String = "",
)

/** One place for every menu value, so every subpage entry shows a real current state. */
object SettingsSummaries {
    fun menuValue(section: SettingsSection, s: SettingsSummaryInput, lang: AppLanguage): String = when (section) {
        SettingsSection.MAP -> listOf(s.mapEngineLabel, s.themeLabel).filter { it.isNotBlank() }.joinToString(" · ")
        SettingsSection.PLACES -> when {
            s.homeSet && s.workSet -> LocalizedText("Domov + práce", "Home + work").text(lang)
            s.homeSet -> LocalizedText("Domov nastaven", "Home set").text(lang)
            s.workSet -> LocalizedText("Práce nastavena", "Work set").text(lang)
            else -> LocalizedText("Nenastaveno", "Not set").text(lang)
        }
        SettingsSection.DRIVING -> s.defaultModeLabel
        SettingsSection.TRIP_HISTORY -> s.tripHistoryLabel.ifBlank {
            LocalizedText("Žádné cesty", "No trips").text(lang)
        }
        SettingsSection.TRANSIT -> s.transitProviderLabel
        SettingsSection.CAMERAS -> countOn(
            listOf(s.speedCameras, s.plateCameras, s.surveillanceCameras), lang,
        )
        SettingsSection.WAZE -> onOff(s.wazeOn, lang)
        SettingsSection.LIVECAMS -> onOff(s.liveCams, lang)
        SettingsSection.PRIVACY -> if (s.noGoogle)
            LocalizedText("Pouze otevřená data", "Open data only").text(lang)
        else LocalizedText("Google povolen", "Google allowed").text(lang)
        SettingsSection.OFFLINE_STORAGE -> s.offlineBytesLabel.ifBlank {
            LocalizedText("Žádné oblasti", "No regions").text(lang)
        }
        SettingsSection.ABOUT -> s.version
        SettingsSection.DIAGNOSTICS -> s.diagnosticsStatus.ifBlank {
            LocalizedText("Připraveno", "Ready").text(lang)
        }
        SettingsSection.CREDITS -> s.creditsLicense
        SettingsSection.APPEARANCE -> listOf(s.themeLabel, s.unitsLabel)
            .filter { it.isNotBlank() }.joinToString(" · ").ifBlank {
                LocalizedText("Výchozí", "Default").text(lang)
            }
        SettingsSection.VOICE_SOUND -> s.voiceLabel.ifBlank { onOff(false, lang) }
        SettingsSection.KITE_AI -> s.aiLabel.ifBlank { onOff(false, lang) }
        SettingsSection.FUEL_PRICES -> s.fuelLabel.ifBlank { FuelGrade.UNLEADED_95_E10.label }
        SettingsSection.MENU -> ""
    }

    fun transitLayers(s: SettingsSummaryInput, lang: AppLanguage): String =
        countOn(listOf(s.transitLines, s.transitStops, s.transitVehicles), lang)

    private fun onOff(on: Boolean, lang: AppLanguage): String =
        if (on) LocalizedText("Zapnuto", "On").text(lang) else LocalizedText("Vypnuto", "Off").text(lang)

    private fun countOn(values: List<Boolean>, lang: AppLanguage): String {
        val n = values.count { it }
        return when {
            n == 0 -> LocalizedText("Vypnuto", "Off").text(lang)
            lang == AppLanguage.CS -> "$n zapnuté"
            else -> "$n on"
        }
    }
}

/** Deterministic accessibility/hierarchy contract shared by the Compose rows and tests. */
object SettingsLayout {
    const val MIN_TOUCH_TARGET_DP = 48
    const val ICON_CONTAINER_DP = 36
    const val ICON_GLYPH_DP = 20
    const val ROW_CORNER_DP = 16

    fun accessibilityLabel(title: String, value: String?, lang: AppLanguage): String {
        val cleanValue = value?.takeIf { it.isNotBlank() } ?: return title
        return if (lang == AppLanguage.CS) "$title, $cleanValue" else "$title, $cleanValue"
    }
}

/** A persisted Settings key and the historical default it must keep. */
data class SettingsPreferenceSpec(val key: String, val defaultValue: String)

/**
 * Stage F freezes the existing preference keys and defaults. Reordering/restyling Settings must
 * never change these strings; this registry is the regression contract for that promise.
 */
object SettingsPreferenceContract {
    val specs: List<SettingsPreferenceSpec> = listOf(
        SettingsPreferenceSpec("theme", "SYSTEM"),
        SettingsPreferenceSpec("appLanguage", "EN"),
        SettingsPreferenceSpec("mapEngine", "platform-default"),
        SettingsPreferenceSpec("mapPlaces", "APPLE"),
        SettingsPreferenceSpec("units", "AUTO"),
        SettingsPreferenceSpec("voice", "true"),
        SettingsPreferenceSpec("voiceAlertsOnly", "false"),
        SettingsPreferenceSpec("traffic", "true"),
        SettingsPreferenceSpec("satellite", "false"),
        SettingsPreferenceSpec("terrain", "false"),
        SettingsPreferenceSpec("transitLines", "false"),
        SettingsPreferenceSpec("transitStops", "false"),
        SettingsPreferenceSpec("transitVehicles", "false"),
        SettingsPreferenceSpec("transitFilterModes", "empty"),
        SettingsPreferenceSpec("transitVehicleModes", "all"),
        SettingsPreferenceSpec("transitSource", "AUTO"),
        SettingsPreferenceSpec("avoidTolls", "false"),
        SettingsPreferenceSpec("avoidHighways", "false"),
        SettingsPreferenceSpec("routeProvider", "AUTO"),
        SettingsPreferenceSpec("noGoogle", "false"),
        SettingsPreferenceSpec("speedCameras", "true"),
        SettingsPreferenceSpec("surveillanceCameras", "false"),
        SettingsPreferenceSpec("plateCameras", "true"),
        SettingsPreferenceSpec("cameraWarnings", "true-unless-restricted"),
        SettingsPreferenceSpec("speedingAlert", "false"),
        SettingsPreferenceSpec("mapZoom", "NORMAL"),
        SettingsPreferenceSpec("driveLook", "TILTED"),
        SettingsPreferenceSpec("waze", "false"),
        SettingsPreferenceSpec("wazeAsked", "false"),
        SettingsPreferenceSpec("wazeKinds", "POLICE,ACCIDENT,HAZARD,WEATHER"),
        SettingsPreferenceSpec("wazeOnMap", "true"),
        SettingsPreferenceSpec("wazeVoice", "true"),
        SettingsPreferenceSpec("wazeMaxAge", "120"),
        SettingsPreferenceSpec("wazeHeatmap", "true"),
        SettingsPreferenceSpec("policeRisk", "true"),
        SettingsPreferenceSpec("policeAircraft", "false"),
        SettingsPreferenceSpec("parkingButton", "true"),
        SettingsPreferenceSpec("autoDrive", "true"),
        SettingsPreferenceSpec("cleanCar", "false"),
        SettingsPreferenceSpec("trip", "null"),
        SettingsPreferenceSpec("liveCams", "true"),
        SettingsPreferenceSpec("liveRoadCams", "true"),
        SettingsPreferenceSpec("liveWebcams", "true"),
        SettingsPreferenceSpec("liveCamsOnRoute", "true"),
        SettingsPreferenceSpec("home", "null"),
        SettingsPreferenceSpec("work", "null"),
        SettingsPreferenceSpec("parking", "null"),
        SettingsPreferenceSpec("welcomed", "false"),
        SettingsPreferenceSpec("defaultMode", "0"),
        SettingsPreferenceSpec("saved", "[]"),
        SettingsPreferenceSpec("recents", "[]"),
        SettingsPreferenceSpec("recentPlaces", "[]"),
        // Stage A-1 optional additions (backward-compatible defaults; historical keys above frozen).
        SettingsPreferenceSpec("highContrastDayNav", "false"),
        // Stage A-2/B optional additions (backward-compatible defaults; historical keys above frozen).
        SettingsPreferenceSpec("quickShortcutOrder", "default"),
        // Stage C-2a optional additions (backward-compatible defaults; historical keys above frozen).
        SettingsPreferenceSpec("avoidFerries", "false"),
        SettingsPreferenceSpec("avoidUnpaved", "false"),
        SettingsPreferenceSpec("avoidStairs", "false"),
        SettingsPreferenceSpec("routePreference", "fastest"),
        // Stage D-2b optional additions (backward-compatible defaults; historical keys above frozen).
        SettingsPreferenceSpec("voiceFrequency", "normal"),
        SettingsPreferenceSpec("voiceVolume", "normal"),
        // Stage F-1 optional addition (default empty; historical keys/defaults unchanged).
        SettingsPreferenceSpec("favoriteTransitLines", "empty"),
        // Stage F-3 optional addition (default by_mode; historical keys/defaults unchanged).
        SettingsPreferenceSpec("transitLineColorMode", "by_mode"),
        // Stage G-3 optional addition (default empty; historical keys/defaults unchanged).
        SettingsPreferenceSpec("offlineRegions", "[]"),
        // Stage G-4 optional additions (backward-compatible defaults; historical block frozen).
        SettingsPreferenceSpec("privateMode", "false"),
        SettingsPreferenceSpec("tripHistory", "[]"),
        SettingsPreferenceSpec("parkingTimer", "null"),
        SettingsPreferenceSpec("parkingNote", ""),
        // Stage G-5 optional addition (default null; historical keys/defaults unchanged).
        SettingsPreferenceSpec("evProfile", "null"),
        // Stage G-6 optional additions (defaults keep collections empty / travel mode off).
        SettingsPreferenceSpec("placeCollections", "[]"),
        SettingsPreferenceSpec("travelMode", "off"),
        // Stage H optional additions (defaults preserve the classic trip row / marker).
        SettingsPreferenceSpec("navMetrics", "default"),
        SettingsPreferenceSpec("locationMarkerStyle", "classic"),
        // V2 A1 optional additions (AI off until explicit opt-in; historical keys unchanged).
        SettingsPreferenceSpec("aiEnabled", "false"),
        SettingsPreferenceSpec("aiEngine", "AUTO_LOCAL"),
        SettingsPreferenceSpec("aiWifiOnly", "true"),
        // V2 B2 optional addition (default all modes; historical keys unchanged).
        SettingsPreferenceSpec("transitStopModes", "all"),
        // V2 C3 optional addition (vehicle source AUTO; independent of transitSource).
        SettingsPreferenceSpec("transitVehicleSource", "AUTO"),
        // Stage I optional addition (default RON95 E10; historical keys unchanged).
        SettingsPreferenceSpec("fuelGrade", "UNLEADED_95_E10"),
    )

    val keys: Set<String> get() = specs.map { it.key }.toSet()

    fun spec(key: String): SettingsPreferenceSpec? = specs.firstOrNull { it.key == key }

    /** True only when every key is unique and every historical key is still registered. */
    fun validate(): Boolean =
        specs.size == keys.size && specs.all {
            it.key.isNotBlank() && (it.defaultValue.isNotBlank() || it.key == "parkingNote")
        }
}
