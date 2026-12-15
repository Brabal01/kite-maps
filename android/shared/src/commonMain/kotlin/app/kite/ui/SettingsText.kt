package app.kite.ui

import app.kite.AppSettings
import app.kite.MapEngineKind
import app.kite.MapPlaces
import app.kite.ThemeMode
import app.kite.UnitsMode
import app.kite.core.AppLanguage
import app.kite.core.KiteAiEngine
import app.kite.core.MapZoom
import app.kite.core.RouterChoice
import app.kite.core.TransitProvider
import app.kite.core.TravelMode
import app.kite.core.WazeAlert

/** Settings-only localization labels; all visible Settings labels go through here. */
object SettingsText {
    val language: AppLanguage get() = AppSettings.appLanguage

    fun languageName(lang: AppLanguage): String = when (lang) {
        AppLanguage.EN -> "English"
        AppLanguage.CS -> "Čeština"
    }

    fun pick(cs: String, en: String, lang: AppLanguage = language): String =
        if (lang == AppLanguage.CS) cs else en

    fun onOff(on: Boolean, lang: AppLanguage = language): String =
        if (on) pick("Zapnuto", "On", lang) else pick("Vypnuto", "Off", lang)

    fun theme(mode: ThemeMode, lang: AppLanguage = language): String = when (mode) {
        ThemeMode.SYSTEM -> pick("Systém", "System", lang)
        ThemeMode.LIGHT -> pick("Světlý", "Light", lang)
        ThemeMode.DARK -> pick("Tmavý", "Dark", lang)
        ThemeMode.SUNRISE_SUNSET -> pick("Východ a západ slunce", "Sunrise / Sunset", lang)
    }

    fun units(mode: UnitsMode, lang: AppLanguage = language): String = when (mode) {
        UnitsMode.AUTO -> pick("Automaticky", "Automatic", lang)
        UnitsMode.METRIC -> pick("Kilometry", "Kilometers", lang)
        UnitsMode.IMPERIAL -> pick("Míle a stopy", "Miles and feet", lang)
        UnitsMode.YARDS -> pick("Míle a yardy (UK)", "Miles and yards (UK)", lang)
    }

    fun mapEngine(kind: MapEngineKind, lang: AppLanguage = language): String = when (kind) {
        MapEngineKind.APPLE -> "Apple Maps"
        MapEngineKind.MAPLIBRE -> "MapLibre"
    }

    fun mapPlaces(places: MapPlaces, lang: AppLanguage = language): String = when (places) {
        MapPlaces.APPLE -> pick("Apple Places", "Apple Places", lang)
        MapPlaces.GOOGLE -> pick("Google Places", "Google Places", lang)
    }

    fun travelMode(mode: TravelMode, lang: AppLanguage = language): String = when (mode) {
        TravelMode.DRIVE -> pick("Autem", "Drive", lang)
        TravelMode.BIKE -> pick("Na kole", "Bike", lang)
        TravelMode.WALK -> pick("Pěšky", "Walk", lang)
    }

    fun router(choice: RouterChoice, lang: AppLanguage = language): String = when (choice) {
        RouterChoice.AUTO -> pick("Automaticky", "Automatic", lang)
        RouterChoice.VALHALLA -> "Valhalla"
        RouterChoice.OSRM -> "OSRM"
        RouterChoice.APPLE -> "Apple Maps"
    }

    fun kiteAiEngine(engine: KiteAiEngine, lang: AppLanguage = language): String = when (engine) {
        KiteAiEngine.AUTO_LOCAL -> pick("Automaticky na zařízení", "Auto local", lang)
        KiteAiEngine.DOWNLOADED_LLAMA -> pick("Stažený model", "Downloaded model", lang)
        KiteAiEngine.APPLE_FOUNDATION -> pick("Apple na zařízení", "Apple on-device", lang)
        KiteAiEngine.OFF -> pick("Vypnuto", "Off", lang)
    }

    fun transitProvider(provider: TransitProvider, lang: AppLanguage = language): String = when (provider) {
        TransitProvider.AUTO -> pick("Automaticky", "Automatic", lang)
        TransitProvider.TRANSITOUS -> "Transitous"
        TransitProvider.OBEHY -> "Oběhy"
    }

    fun mapZoom(zoom: MapZoom, lang: AppLanguage = language): String = when (zoom) {
        MapZoom.CLOSER -> pick("Bližší", "Closer", lang)
        MapZoom.NORMAL -> pick("Normální", "Normal", lang)
        MapZoom.WIDER -> pick("Širší", "Wider", lang)
    }

    fun wazeKind(kind: WazeAlert.Kind, lang: AppLanguage = language): String = when (kind) {
        WazeAlert.Kind.POLICE -> pick("Policie a mobilní radary", "Police and mobile speed traps", lang)
        WazeAlert.Kind.ACCIDENT -> pick("Nehody", "Crashes", lang)
        WazeAlert.Kind.HAZARD -> pick("Nebezpečí (stojící auta, překážky, výtluky)", "Hazards (stopped cars, objects, potholes)", lang)
        WazeAlert.Kind.WEATHER -> pick("Počasí (mlha, náledí, záplavy)", "Weather (fog, ice, flooding)", lang)
        WazeAlert.Kind.ROADWORKS -> pick("Práce na silnici", "Roadworks", lang)
        WazeAlert.Kind.CLOSURE -> pick("Uzávěrky silnic", "Road closures", lang)
        WazeAlert.Kind.JAM -> pick("Dopravní zácpy hlášené řidiči", "Traffic jams reported by drivers", lang)
    }

    fun wazeAge(minutes: Int, lang: AppLanguage = language): String = when (minutes) {
        0 -> pick("Ponechat vše", "Keep them all", lang)
        30 -> pick("30 minut", "30 minutes", lang)
        60 -> pick("1 hodina", "1 hour", lang)
        120 -> pick("2 hodiny", "2 hours", lang)
        else -> pick("$minutes hodin", "$minutes hours", lang)
    }
}
