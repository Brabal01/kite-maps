package app.kite

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.core.*
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

enum class ThemeMode(val label: String) {
    SYSTEM("System"), LIGHT("Light"), DARK("Dark"), SUNRISE_SUNSET("Sunrise / Sunset")
}

enum class MapEngineKind(val label: String) { APPLE("Apple Maps"), MAPLIBRE("MapLibre") }

/** Provider of passive places on the map. Search, saved places, cameras and routing stay independent. */
enum class MapPlaces(val label: String) { APPLE("Apple Places"), GOOGLE("Google Places") }

enum class UnitsMode(val label: String) {
    AUTO("Automatic"), METRIC("Kilometers"), IMPERIAL("Miles and feet"), YARDS("Miles and yards (UK)")
}

/**
 * Everything in Settings, kept between launches. Each value is Compose state, so screens redraw
 * when it changes. Keys and defaults are frozen by `SettingsPreferenceContract`: a redesign must
 * never rename or migrate an existing preference.
 */
object AppSettings {
    init { check(SettingsPreferenceContract.validate()) { "Settings preference contract is broken" } }

    private val d: PrefStore by lazy { PrefStore("settings") }

    private class Pref<T>(
        val key: String,
        val read: (PrefStore) -> T,
        val write: (PrefStore, T) -> Unit,
        val onRead: (T) -> Unit = {},
        val onWrite: (T) -> Unit = {},
    ) : ReadWriteProperty<Any?, T> {
        private var state: androidx.compose.runtime.MutableState<T>? = null
        private fun s() = state ?: mutableStateOf(read(d)).also { state = it; onRead(it.value) }
        override fun getValue(thisRef: Any?, property: KProperty<*>): T = s().value
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
            s().value = value
            write(d, value)
            onWrite(value)
        }
    }

    private fun bool(key: String, def: () -> Boolean) =
        Pref(key, { if (it.contains(key)) it.getBoolean(key, false) else def() }, { e, v -> e.putBoolean(key, v) })
    private fun bool(key: String, def: Boolean = false) = bool(key) { def }
    private fun int(key: String, def: Int) = Pref(key, { it.getInt(key, def) }, { e, v -> e.putInt(key, v) })
    private fun place(key: String) = Pref(key, { p -> p.getString(key)?.let { PlaceCodec.decode(it) } },
        { e, v -> if (v == null) e.remove(key) else e.putString(key, PlaceCodec.encode(v)) })
    private fun places(key: String) = Pref(key, { p -> p.getString(key)?.let { PlaceCodec.decodeList(it) } ?: emptyList() },
        { e, v -> e.putString(key, PlaceCodec.encodeList(v)) })

    var theme: ThemeMode by Pref("theme", { p -> ThemeMode.entries.firstOrNull { it.name == p.getString("theme") } ?: ThemeMode.SYSTEM },
        { e, v -> e.putString("theme", v.name) })
    /** Stage A-1 optional: high-contrast (dark-palette) navigation surfaces in daytime. Default off. */
    var highContrastDayNav by bool("highContrastDayNav")
    /** Stage H4 optional: pinned order plus hidden shortcuts (same `quickShortcutOrder` key). */
    var quickShortcutOrder: QuickShortcutConfig by Pref("quickShortcutOrder",
        { p -> QuickShortcuts.parseConfig(p.getString("quickShortcutOrder")) },
        { e, v -> e.putString("quickShortcutOrder", QuickShortcuts.serializeConfig(v)) })
    /**
     * Stage G: English is the default even on a Czech phone. An explicit saved choice, including
     * the legacy `language` key, survives; the system locale is not consulted unless both are absent.
     */
    var appLanguage: AppLanguage by Pref("appLanguage",
        { p -> AppLanguagePolicy.resolve(p.getString("appLanguage"), p.getString("language"), systemLanguage()) },
        { e, v -> e.putString("appLanguage", v.name) },
        onRead = { AppLanguageChoice.language = it },
        onWrite = { AppLanguageChoice.language = it })
    var mapEngine: MapEngineKind by Pref("mapEngine", { p ->
        val saved = MapEngineKind.entries.firstOrNull { it.name == p.getString("mapEngine") }
        val def = if (isIos) MapEngineKind.APPLE else MapEngineKind.MAPLIBRE
        val picked = saved ?: def
        if (!isIos && picked == MapEngineKind.APPLE) MapEngineKind.MAPLIBRE else picked
    }, { e, v -> e.putString("mapEngine", v.name) })
    /** Passive map places. Kept separately from search provider, map renderer, cameras and alerts. */
    var mapPlaces: MapPlaces by Pref("mapPlaces",
        { p -> MapPlaces.entries.firstOrNull { it.name == p.getString("mapPlaces") } ?: MapPlaces.APPLE },
        { e, v -> e.putString("mapPlaces", v.name) })
    var units: UnitsMode by Pref("units", { p -> UnitsMode.entries.firstOrNull { it.name == p.getString("units") } ?: UnitsMode.AUTO },
        { e, v -> e.putString("units", v.name) })
    /**
     * Stage I: persisted fuel grade preference shared by every fuel surface.
     * Default UNLEADED_95_E10; US AKI grades stay distinct from EU RON grades.
     */
    var fuelGrade: FuelGrade by Pref("fuelGrade",
        { p -> FuelGrade.of(p.getString("fuelGrade")) },
        { e, v -> e.putString("fuelGrade", v.name) })
    var voice by bool("voice", true)
    /** The voice button's middle setting, "Alerts only": remembered with `voice`, so the next drive starts the same. */
    var voiceAlertsOnly by bool("voiceAlertsOnly")
    /** D10: how many turn stages guidance speaks (brief = final cue only). */
    var voiceFrequency: VoiceFrequency by Pref("voiceFrequency",
        { p -> VoiceFrequency.of(p.getString("voiceFrequency")) },
        { e, v -> e.putString("voiceFrequency", v.key) })
    /** D10: spoken volume handed to the platform speech engines. */
    var voiceVolume: VoiceVolume by Pref("voiceVolume",
        { p -> VoiceVolume.of(p.getString("voiceVolume")) },
        { e, v -> e.putString("voiceVolume", v.key) })
    var traffic by bool("traffic", true)
    var satellite by bool("satellite")
    // Existing imagery users keep their labels on upgrade.
    var satelliteLabels by bool("satelliteLabels", true)
    var appleTerrain by bool("appleTerrain", true)
    var applePointsOfInterest by bool("applePointsOfInterest", true)
    var mutedBasemap by bool("mutedBasemap")
    /** Hill shading, and transit lines in their provider colors. */
    var terrain by bool("terrain")
    var transitLines by bool("transitLines")
    /** Stops and live vehicles are separate switches; neither downloads while off. */
    var transitStops by bool("transitStops")
    var transitVehicles by bool("transitVehicles")
    /**
     * Lines are explicit opt-in. Fresh defaults are empty: no chip selected and no line fetched.
     * Existing non-empty saved choices are read unchanged; Stops and Live vehicles stay independent.
     * A one-time marker migrates the old "empty means all lines" state only for users who had
     * Lines switched on, then never overrides a deliberate clear.
     */
    var transitFilterModes: Set<TransitFilterMode> by Pref("transitFilterModes",
        { p ->
            val saved = TransitFilterMode.ofKeys(p.getStringSet("transitFilterModes").orEmpty())
            val marker = p.contains("transitModeOptIn")
            val linesOn = p.contains("transitLines") && p.getBoolean("transitLines", false)
            val migrated = TransitLayers.migrateModes(saved, linesWereOn = linesOn, markerPresent = marker)
            if (!marker) {
                p.putBoolean("transitModeOptIn", true)
                if (migrated != saved) p.putStringSet("transitFilterModes", migrated.map { it.key }.toSet())
            }
            migrated
        },
        { e, v -> e.putStringSet("transitFilterModes", v.map { it.key }.toSet()) })
    /**
     * Live vehicles have their own mode opt-in, independent of the Lines layer. Until the user
     * touches it every known mode is shown (existing behaviour); an explicit clear is stored as
     * an empty set and then really means no live vehicles.
     */
    var transitVehicleModes: Set<TransitFilterMode> by Pref("transitVehicleModes",
        { p ->
            if (!p.contains("transitVehicleModes")) TransitFilterMode.entries.toSet()
            else TransitFilterMode.ofKeys(p.getStringSet("transitVehicleModes").orEmpty())
        },
        { e, v -> e.putStringSet("transitVehicleModes", v.map { it.key }.toSet()) })
    /**
     * B2: Stops have their own mode filter, independent of the Lines filter above. Until the
     * user touches it every known mode is shown; an explicit clear really means no stops.
     */
    var transitStopModes: Set<TransitFilterMode> by Pref("transitStopModes",
        { p ->
            if (!p.contains("transitStopModes")) TransitFilterMode.entries.toSet()
            else TransitFilterMode.ofKeys(p.getStringSet("transitStopModes").orEmpty())
        },
        { e, v -> e.putStringSet("transitStopModes", v.map { it.key }.toSet()) })
    /**
     * Automatic is the default for new installs. Existing stored `obehy`/`transitous` values are
     * read unchanged and are never migrated to Automatic.
     */
    var transitSource: TransitProvider by Pref("transitSource",
        { p -> TransitProvider.entries.firstOrNull { it.key == p.getString("transitSource") } ?: TransitProvider.AUTO },
        { e, v -> e.putString("transitSource", v.key) })
    /**
     * C3: live-vehicle source preference, independent of [transitSource] (routing/boards/Lines).
     * AUTO merges trustworthy observed-GPS sources; a manual pick never silently substitutes.
     */
    var transitVehicleSource: LiveVehicleSourcePref by Pref("transitVehicleSource",
        { p -> LiveVehicleSourcePref.of(p.getString("transitVehicleSource")) ?: LiveVehicleSourcePref.AUTO },
        { e, v -> e.putString("transitVehicleSource", v.key) })
    /** F3: overview-only Lines palette (by mode default / operator colours). Local repaint only. */
    var transitLineColorMode: TransitLineColorMode by Pref("transitLineColorMode",
        { p -> TransitLineColorMode.of(p.getString("transitLineColorMode")) },
        { e, v -> e.putString("transitLineColorMode", v.key) })
    /** F4: pinned directional lines by full identity key (provider+route+direction), never by number. */
    var favoriteTransitLines: Set<String> by Pref("favoriteTransitLines",
        { p -> TransitLinePolicy.parseFavoriteKeys(p.getStringSet("favoriteTransitLines").orEmpty()) },
        { e, v -> e.putStringSet("favoriteTransitLines", v) })

    /** The concrete provider that can answer for this point and capability. */
    fun transitProviderAt(p: LatLng?, capability: TransitCapability = TransitCapability.STOPS): TransitProvider =
        TransitSourcePolicy.providerAt(transitSource, p, capability)
    var avoidTolls by bool("avoidTolls")
    var avoidHighways by bool("avoidHighways")
    /** Stage C-2a optional avoidances; absent keys keep the historical route exactly. */
    var avoidFerries by bool("avoidFerries")
    var avoidUnpaved by bool("avoidUnpaved")
    var avoidStairs by bool("avoidStairs")
    /** Fastest is the historical provider default; Shortest is only asked where supported. */
    var routePreference: RoutePreference by Pref("routePreference",
        { p -> RoutePreference.of(p.getString("routePreference")) },
        { e, v -> e.putString("routePreference", v.key) })
    /** Stage H2 optional: optional navigation metrics; "default" keeps time/distance/ETA. */
    var navMetrics: Set<NavMetric> by Pref("navMetrics",
        { p -> NavMetricsConfig.parse(p.getString("navMetrics")) },
        { e, v -> e.putString("navMetrics", NavMetricsConfig.serialize(v)) })
    /** Stage H3 optional: location marker artwork shared by both map engines. */
    var locationMarkerStyle: LocationMarkerStyle by Pref("locationMarkerStyle",
        { p -> LocationMarkerStyle.of(p.getString("locationMarkerStyle")) },
        { e, v -> e.putString("locationMarkerStyle", v.key) })
    /** Automatic tries Valhalla first, then the existing OSRM/Google path; the other two are explicit. */
    var routeProvider: RouterChoice by Pref("routeProvider",
        { p -> RouterChoice.entries.firstOrNull { it.name == p.getString("routeProvider") } ?: RouterChoice.AUTO },
        { e, v -> e.putString("routeProvider", v.name) })
    /** "Use Kite without Google": search and routes from open data only. */
    var noGoogle by bool("noGoogle")
    var speedCameras by bool("speedCameras", true)
    var surveillanceCameras by bool("surveillanceCameras")
    var plateCameras by bool("plateCameras", true)
    /** Say "Speed camera ahead" while navigating. On for new users, except where it's against the law. */
    var cameraWarnings by bool("cameraWarnings") { !camerasRestricted }
    /** Say so when driving over the posted limit. Off by default, like Vela. The one canonical toggle. */
    var speedingAlert by bool("speedingAlert")
    /** How close the driving map sits: Closer, Normal (as Kite always was) or Wider. */
    var mapZoom: MapZoom by Pref("mapZoom", { p -> MapZoom.of(p.getString("mapZoom")) }, { e, v -> e.putString("mapZoom", v.name) })
    /** The driving map's 3D, 2D or north-up choice from the map button, kept for the next drive. */
    var driveLook: MapLook by Pref("driveLook", { p -> MapLook.of(p.getString("driveLook")) }, { e, v -> e.putString("driveLook", v.name) })
    /** Live reports from Waze drivers. Off until the person says yes on the Waze screen. */
    var waze by bool("waze")
    var wazeAsked by bool("wazeAsked")
    var wazeKinds: Set<WazeAlert.Kind> by Pref("wazeKinds",
        { p -> p.getStringSet("wazeKinds")?.mapNotNull { k -> WazeAlert.Kind.entries.firstOrNull { it.key == k } }?.toSet()
            ?: setOf(WazeAlert.Kind.POLICE, WazeAlert.Kind.ACCIDENT, WazeAlert.Kind.HAZARD, WazeAlert.Kind.WEATHER) },
        { e, v -> e.putStringSet("wazeKinds", v.map { it.key }.toSet()) })
    var wazeOnMap by bool("wazeOnMap", true)
    var wazeVoice by bool("wazeVoice", true)
    /** Reports older than this are ignored, in minutes; 0 keeps everything Waze still lists. */
    var wazeMaxAge by int("wazeMaxAge", 120)
    /** The police heat map: on from the start, browsing and driving (Matteo: "heat map always on"). */
    var wazeHeatmap by bool("wazeHeatmap", true)
    var policeRisk by bool("policeRisk", true)
    var policeAircraft by bool("policeAircraft")
    var parkingButton by bool("parkingButton", true)
    /** Switch to the driving view by itself when you set off with no route (and back once parked). */
    var autoDrive by bool("autoDrive", true)
    /** "My car meets the rules": clean air zones on a route aren't flagged. */
    var cleanCar by bool("cleanCar")
    /** The drive in progress, kept so it can be offered again if the app closes halfway. */
    var trip: SavedTrip? by Pref("trip", { p -> p.getString("trip")?.let { SavedTrip.decode(it) } },
        { e, v -> if (v == null) e.remove("trip") else e.putString("trip", v.encode()) })
    /** Live camera photos (GitHub #15): camera dots on the map, and the cameras along a route before you go. */
    var liveCams by bool("liveCams", true)
    /** UK road traffic cameras (National Highways, TfL, Traffic Scotland, Traffic Wales, TrafficWatch NI). */
    var liveRoadCams by bool("liveRoadCams", true)
    /** Windy's scenic webcams, worldwide. */
    var liveWebcams by bool("liveWebcams", true)
    /** The row of camera photos along the route, before pressing Go. */
    var liveCamsOnRoute by bool("liveCamsOnRoute", true)
    var home: Place? by place("home")
    var work: Place? by place("work")
    /** Where the car is parked, with when in `statusText`. */
    var parking: Place? by place("parking")
    var welcomed by bool("welcomed")
    var defaultMode: TravelMode by Pref("defaultMode", { p -> TravelMode.entries.firstOrNull { it.raw == p.getInt("defaultMode", 0) } ?: TravelMode.DRIVE },
        { e, v -> e.putInt("defaultMode", v.raw) })
    var saved: List<Place> by places("saved")
    var recents: List<String> by Pref("recents", { p -> p.getString("recents")?.let { (Json.parse(it) as? List<*>)?.filterIsInstance<String>() } ?: emptyList() },
        { e, v -> e.putString("recents", Json.write(v)) })
    /** G18: user-defined place collections (saved places themselves stay in [saved]). */
    var placeCollections: List<PlaceCollection> by Pref("placeCollections",
        { p -> (Json.parse(p.getString("placeCollections") ?: "[]") as? List<*>)?.mapNotNull { entry ->
            @Suppress("UNCHECKED_CAST")
            (entry as? Map<String, Any?>)?.let { PlaceCollection.decode(it) }
        }?.let { PlaceCollectionStore.sorted(it) } ?: emptyList() },
        { e, v -> e.putString("placeCollections", Json.write(v.map { it.encode() })) })
    /** G19 hysteresis result (transient, not persisted): effective imperial-units flag. */
    var travelImperialOverride: Boolean? = null

    /** G19: travel-mode setting (units/clock adaptation; never touches language). */
    var travelMode: TravelModeSetting by Pref("travelMode",
        { p -> TravelModeSetting.of(p.getString("travelMode")) },
        { e, v -> e.putString("travelMode", v.key) })
    /** Places you opened lately, newest first. */
    var recentPlaces: List<Place> by places("recentPlaces")
    /** G4: private mode stops trip-history recording and live sharing immediately. */
    var privateMode by bool("privateMode")
    /**
     * V2 A1: on-device AI is off until the user explicitly opts in. Turning [aiEnabled] off
     * cancels any download and unloads the model (see KiteAiCoordinator); no model is ever
     * downloaded unsolicited, and ordinary search works whether these are on or off.
     */
    var aiEnabled by bool("aiEnabled")
    var aiEngine: KiteAiEngine by Pref("aiEngine",
        { p -> KiteAiEngine.of(p.getString("aiEngine")) ?: KiteAiEngine.AUTO_LOCAL },
        { e, v -> e.putString("aiEngine", v.name) })
    /** V2 A1: metered downloads need an explicit per-download cellular confirmation. */
    var aiWifiOnly by bool("aiWifiOnly", true)
    /** G8/G9: local trip history (never recorded while [privateMode] is on), newest first. */
    var tripHistory: List<TripHistoryEntry> by Pref("tripHistory",
        { p -> (Json.parse(p.getString("tripHistory") ?: "[]") as? List<*>)?.mapNotNull { entry ->
            @Suppress("UNCHECKED_CAST")
            (entry as? Map<String, Any?>)?.let { TripHistoryEntry.decode(it) }
        } ?: emptyList() },
        { e, v -> e.putString("tripHistory", Json.write(v.map { it.encode() })) })
    /** G11: persisted parking timer; null when no timer is running. */
    var parkingTimer: ParkingTimerState? by Pref("parkingTimer",
        { p -> (Json.parse(p.getString("parkingTimer") ?: "null") as? Map<*, *>)?.let { raw ->
            @Suppress("UNCHECKED_CAST")
            ParkingTimerState.decode(raw as Map<String, Any?>)
        } },
        { e, v -> if (v == null) e.remove("parkingTimer") else e.putString("parkingTimer", Json.write(v.encode())) })
    /** G13: EV vehicle profile for charge-stop planning; null until the user sets one. */
    var evProfile: EvVehicleProfile? by Pref("evProfile",
        { p -> (Json.parse(p.getString("evProfile") ?: "null") as? Map<*, *>)?.let { raw ->
            @Suppress("UNCHECKED_CAST")
            EvVehicleProfile.decode(raw as Map<String, Any?>)
        } },
        { e, v -> if (v == null) e.remove("evProfile") else e.putString("evProfile", Json.write(v.encode())) })
    /** G10: user note (level/zone/bay) for the saved parking spot. */
    var parkingNote: String by Pref("parkingNote",
        { p -> p.getString("parkingNote") ?: "" },
        { e, v -> e.putString("parkingNote", v) })
    /** G6: licensed offline regions (OSM road context only), JSON list; default empty. */
    var offlineRegions: List<OfflineRegion> by Pref("offlineRegions",
        { p -> (Json.parse(p.getString("offlineRegions") ?: "[]") as? List<*>)?.mapNotNull { entry ->
            @Suppress("UNCHECKED_CAST")
            (entry as? Map<String, Any?>)?.let { OfflineRegion.decode(it) }
        } ?: emptyList() },
        { e, v -> e.putString("offlineRegions", Json.write(v.map { it.encode() })) })

    /** Countries where apps may not warn of speed cameras (France, Germany, Switzerland and a few more). */
    val camerasRestricted: Boolean get() = systemCountry() in setOf("FR", "DE", "CH", "CY", "SK", "TR")

    /**
     * The Waze layer is its own source switch: turning off Kite's Google integrations must not
     * silently hide incidents the user opted into. The Waze intro still asks for consent once.
     */
    val wazeOn: Boolean get() = waze
    /** Ask about Waze once: not to someone who chose no Google, since Waze is Google's. */
    val needsWazeChoice: Boolean get() = !wazeAsked && !noGoogle
    val wazePolice: Boolean get() = Waze.shares.contains(WazeAlert.Kind.POLICE)

    /** Live camera dots on the map: road cameras, and Windy's webcams when Kite has a key. */
    val showsRoadCams: Boolean get() = liveCams && liveRoadCams
    val showsWebcams: Boolean get() = liveCams && liveWebcams && WindyKey.present

    fun wants(k: WazeAlert.Kind) = wazeOn && wazeKinds.contains(k)

    /** Whether this report should show and warn: a wanted kind, and not too old. */
    fun shows(a: WazeAlert): Boolean =
        wants(a.kind) && (wazeMaxAge == 0 || (nowMillis() - a.reportedAtMillis) <= wazeMaxAge * 60_000L)

    fun isSaved(p: Place) = saved.any { it.matchesNearby(p) }

    fun toggleSaved(p: Place) {
        saved = if (isSaved(p)) saved.filterNot { it.matchesNearby(p) } else listOf(p) + saved
    }

    fun renameSaved(id: String, name: String) {
        val n = name.trim()
        if (n.isEmpty()) return
        saved = saved.map { if (it.id == id) it.copy(name = n) else it }
    }

    fun addRecentPlace(p: Place) {
        if (!PrivateModePolicy.allowsRecentPersistence(privateMode)) return
        if (listOf("pin:", "link:", "parking", "tap:", "demo").any { p.id.startsWith(it) }) return
        val slim = p.copy(distanceMeters = null, photoUrls = p.photoUrls.take(1), about = emptyList(), featuredReview = null)
        recentPlaces = (listOf(slim) + recentPlaces.filter { it.id != p.id && it.name != p.name }).take(15)
    }

    fun addRecent(q: String) {
        if (!PrivateModePolicy.allowsRecentPersistence(privateMode)) return
        recents = (listOf(q) + recents.filterNot { it.equals(q, ignoreCase = true) }).take(12)
    }
}

/** A drive in progress: where to, by way of where, and when it was last being driven. */
data class SavedTrip(val destination: Place, val stops: List<Place>, val mode: Int, val atMillis: Long) {
    fun encode() = Json.write(mapOf("destination" to PlaceCodec.toMap(destination), "stops" to stops.map { PlaceCodec.toMap(it) },
        "mode" to mode, "at" to atMillis))

    companion object {
        fun decode(s: String): SavedTrip? {
            val m = Json.obj(s) ?: return null
            val to = (m["destination"] as? Map<*, *>)?.let { d -> PlaceCodec.fromMap(d.entries.associate { it.key.toString() to it.value }) } ?: return null
            return SavedTrip(to, m["stops"].asMaps()?.mapNotNull { PlaceCodec.fromMap(it) } ?: emptyList(),
                m["mode"].int() ?: 0, m["at"].num()?.toLong() ?: 0)
        }
    }
}

/** Places to and from JSON for saving. */
object PlaceCodec {
    fun toMap(p: Place): Map<String, Any?> = linkedMapOf(
        "id" to p.id, "name" to p.name, "lat" to p.location.lat, "lng" to p.location.lng, "source" to p.source,
        "category" to p.category, "address" to p.address, "rating" to p.rating, "reviewCount" to p.reviewCount,
        "priceText" to p.priceText, "website" to p.website, "phone" to p.phone, "statusText" to p.statusText,
        "openNow" to p.openNow, "permanentlyClosed" to p.permanentlyClosed, "hours" to p.hours, "photoUrls" to p.photoUrls,
        "featuredReview" to p.featuredReview, "editorialSummary" to p.editorialSummary,
        "about" to p.about.map { mapOf("title" to it.title, "items" to it.items) },
        "featureId" to p.featureId, "placeId" to p.placeId, "distanceMeters" to p.distanceMeters,
    ).filterValues { it != null }

    fun fromMap(m: Map<String, Any?>): Place? {
        val lat = m["lat"].num() ?: return null
        val lng = m["lng"].num() ?: return null
        return Place(
            id = m["id"].text() ?: return null, name = m["name"].text() ?: "", location = LatLng(lat, lng),
            source = m["source"].text() ?: "osm", category = m["category"].text(), address = m["address"].text(),
            rating = m["rating"].num(), reviewCount = m["reviewCount"].int(), priceText = m["priceText"].text(),
            website = m["website"].text(), phone = m["phone"].text(), statusText = m["statusText"].text(),
            openNow = m["openNow"] as? Boolean, permanentlyClosed = m["permanentlyClosed"] as? Boolean ?: false,
            hours = m["hours"].asList()?.filterIsInstance<String>() ?: emptyList(),
            photoUrls = m["photoUrls"].asList()?.filterIsInstance<String>() ?: emptyList(),
            featuredReview = m["featuredReview"].text(), editorialSummary = m["editorialSummary"].text(),
            about = m["about"].asMaps()?.map { AboutSection(it["title"].text() ?: "", it["items"].asList()?.filterIsInstance<String>() ?: emptyList()) } ?: emptyList(),
            featureId = m["featureId"].text(), placeId = m["placeId"].text(), distanceMeters = m["distanceMeters"].num(),
        )
    }

    fun encode(p: Place) = Json.write(toMap(p))
    fun decode(s: String) = Json.obj(s)?.let { fromMap(it) }
    fun encodeList(l: List<Place>) = Json.write(l.map { toMap(it) })
    fun decodeList(s: String) = Json.parse(s).asMaps()?.mapNotNull { fromMap(it) } ?: emptyList()
}
