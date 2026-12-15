package app.kite.core

/** One deep-search result: the target section and the matching setting-item hints. */
data class SettingsSearchMatch(
    val section: SettingsSection,
    val groupTitle: LocalizedText,
    val title: LocalizedText,
    val detail: String,
    val matchedItems: List<LocalizedText>,
)

/**
 * H1 deep Settings search. Indexes all ten groups, every section (including About's
 * Diagnostics/Credits children) and individual setting items in both EN and CZ. Matching is
 * accent-folded, so "uloziste" finds "Úložiště" and "sipka" finds "Šipka".
 */
object SettingsSearchIndex {
    private data class Entry(
        val section: SettingsSection,
        val groupIndex: Int,
        val items: List<LocalizedText>,
        val keywords: List<LocalizedText> = emptyList(),
    )

    private fun t(cs: String, en: String) = LocalizedText(cs, en)

    private val entries: List<Entry> = listOf(
        Entry(
            SettingsSection.APPEARANCE, 0,
            listOf(
                t("Motiv", "Theme"),
                t("Kontrastní navigace ve dne", "High-contrast navigation in daytime"),
                t("Jazyk aplikace", "App language"),
                t("Jednotky vzdálenosti", "Distance units"),
                t("Cestovní režim", "Travel mode"),
                t("Rychlé zkratky", "Quick shortcuts"),
                t("Připnout zkratku", "Pin shortcut"),
                t("Pořadí zkratek", "Shortcut order"),
                t("Obnovit výchozí zkratky", "Reset shortcuts to default"),
            ),
            listOf(t("vzhled", "appearance"), t("téma", "theme"), t("kontrast", "contrast"),
                t("jazyk", "language"), t("jednotky", "units"), t("zkratky", "shortcuts"),
                t("připnout", "pin"), t("pořadí", "reorder"), t("reset", "reset")),
        ),
        Entry(
            SettingsSection.MAP, 1,
            listOf(
                t("Vykreslování mapy", "Map engine"),
                t("Místa na mapě", "Places on the map"),
                t("Apple Places", "Apple Places"),
                t("Satelitní / hybridní mapa", "Satellite / Hybrid map"),
                t("Terén", "Terrain"),
                t("3D a 2D mapa", "3D and 2D map"),
                t("Přiblížení mapy při jízdě", "Map zoom while driving"),
                t("Tlačítko parkování na mapě", "Parking button on the map"),
                t("Styl značky polohy", "Location marker style"),
                t("Klasická šipka", "Classic arrow"),
                t("3D šipka", "3D arrow"),
                t("Auto", "Car"),
                t("Pěší kompas", "Walking compass"),
            ),
            listOf(t("mapa", "map"), t("vrstvy", "layers"), t("satelit", "satellite"),
                t("terén", "terrain"), t("zoom", "zoom"), t("parkování", "parking"),
                t("značka", "marker"), t("šipka", "arrow"), t("auto", "car"),
                t("kompas", "compass")),
        ),
        Entry(
            SettingsSection.PLACES, 1,
            listOf(t("Domov", "Home"), t("Práce", "Work")),
            listOf(t("domov", "home"), t("práce", "work"), t("místo", "place")),
        ),
        Entry(
            SettingsSection.DRIVING, 2,
            listOf(
                t("Výchozí způsob dopravy", "Default travel mode"),
                t("Vyhnout se mýtnému", "Avoid tolls"),
                t("Vyhnout se dálnicím", "Avoid motorways"),
                t("Vyhnout se trajektům", "Avoid ferries"),
                t("Vyhnout se nezpevněným cestám", "Avoid unpaved roads"),
                t("Vyhnout se schodům", "Avoid stairs"),
                t("Preference trasy", "Route preference"),
                t("Nízkoemisní zóny", "Clean air zones"),
                t("Poskytovatel tras", "Route provider"),
                t("Jízdní režim při rozjezdu", "Driving view when I set off"),
                t("Profil elektromobilu", "EV profile"),
                t("Nabíjení a dojezd", "Charging and range"),
                t("Navigační metriky", "Navigation metrics"),
                t("Zbývající čas", "Remaining time"),
                t("Zbývající vzdálenost", "Remaining distance"),
                t("Aktuální rychlost", "Current speed"),
                t("Nejbližší rychlostní limit", "Next speed limit"),
                t("Převýšení", "Elevation gain"),
            ),
            listOf(t("navigace", "navigation"), t("trasy", "routes"), t("mýtné", "tolls"),
                t("dálnice", "motorways"), t("trajekt", "ferries"), t("schody", "stairs"),
                t("nejkratší", "shortest"), t("čistá zóna", "clean air"), t("poskytovatel", "provider"),
                t("metriky", "metrics"), t("rychlost", "speed"), t("limit", "limit"),
                t("převýšení", "elevation"), t("ev", "ev"), t("elektromobil", "electric"),
                t("nabíjení", "charging")),
        ),
        Entry(
            SettingsSection.TRIP_HISTORY, 2,
            listOf(t("Historie cest a statistiky", "Trip history & statistics")),
            listOf(t("historie", "history"), t("cesty", "trips"), t("statistiky", "statistics")),
        ),
        Entry(
            SettingsSection.FUEL_PRICES, 2,
            listOf(
                t("Druh paliva", "Fuel grade"),
                t("Ceny paliv", "Fuel prices"),
                t("API klíč MapaPump", "MapaPump API key"),
                t("Ověřit klíč a kvótu", "Verify key and quota"),
                t("Licencované klíče HERE a TomTom", "Licensed HERE and TomTom keys"),
            ),
            listOf(t("palivo", "fuel"), t("ceny", "prices"), t("benzín", "petrol"), t("nafta", "diesel"),
                t("mapapump", "mapapump"), t("klíč", "key"), t("kvóta", "quota")),
        ),
        Entry(
            SettingsSection.VOICE_SOUND, 3,
            listOf(
                t("Hlasová navigace", "Voice guidance"),
                t("Režim pouze upozornění", "Alerts-only mode"),
                t("Četnost hlasu", "Voice frequency"),
                t("Hlasitost", "Volume"),
                t("Hlasová upozornění Waze", "Waze voice alerts"),
            ),
            listOf(t("hlas", "voice"), t("zvuk", "sound"), t("hlasitost", "volume"),
                t("četnost", "frequency"), t("upozornění", "alerts")),
        ),
        Entry(
            SettingsSection.CAMERAS, 4,
            listOf(
                t("Rychlostní radary", "Speed cameras"),
                t("Kamery na registrační značky", "License plate cameras"),
                t("Dohledové kamery", "Surveillance cameras"),
                t("Upozornění na radary", "Camera warnings"),
                t("Upozornění na překročení rychlosti", "Speeding alert"),
            ),
            listOf(t("radary", "cameras"), t("kamery", "cameras"), t("rychlost", "speed"),
                t("značky", "plates"), t("dohled", "surveillance")),
        ),
        Entry(
            SettingsSection.WAZE, 4,
            listOf(
                t("Živá dopravní hlášení", "Live road alerts"),
                t("Druhy hlášení", "Report kinds"),
                t("Stáří hlášení", "Report age"),
                t("Policejní riziko", "Police risk"),
                t("Policejní letadla", "Police aircraft"),
                t("Hlášení na mapě", "Reports on the map"),
            ),
            listOf(t("waze", "waze"), t("hlášení", "reports"), t("provoz", "traffic"),
                t("policie", "police"), t("nehody", "crashes"), t("uzávěrky", "closures")),
        ),
        Entry(
            SettingsSection.LIVECAMS, 4,
            listOf(
                t("Živé kamery", "Live cameras"),
                t("Silniční kamery", "Road cameras"),
                t("Scénické webkamery", "Scenic webcams"),
                t("Kamery na trase", "Cameras on your route"),
            ),
            listOf(t("kamery", "cameras"), t("webkamery", "webcams"), t("živé", "live")),
        ),
        Entry(
            SettingsSection.TRANSIT, 5,
            listOf(
                t("Veřejná doprava", "Public transport"),
                t("Zdroj v Česku", "Source in Czechia"),
                t("Oběhy", "Oběhy"),
                t("Transitous", "Transitous"),
                t("Linky MHD", "Transit lines"),
                t("Zastávky MHD", "Transit stops"),
                t("Živá vozidla MHD", "Live transit vehicles"),
            ),
            listOf(t("mhd", "transit"), t("doprava", "transport"), t("autobus", "bus"),
                t("vlak", "train"), t("tramvaj", "tram"), t("linky", "lines"),
                t("zastávky", "stops")),
        ),
        Entry(
            SettingsSection.OFFLINE_STORAGE, 6,
            listOf(
                t("Offline oblasti", "Offline regions"),
                t("Stažené mapy", "Downloaded maps"),
                t("Využití úložiště", "Storage usage"),
                t("Licencovaná data OpenStreetMap", "Licensed OpenStreetMap data"),
            ),
            listOf(t("offline", "offline"), t("úložiště", "storage"), t("oblasti", "regions"),
                t("cache", "cache"), t("mapy", "maps")),
        ),
        Entry(
            SettingsSection.PRIVACY, 7,
            listOf(
                t("Používat pouze otevřená data (bez Google)", "Use open data only (without Google)"),
                t("Soukromý režim", "Private mode"),
                t("Využití polohy", "Location usage"),
                t("Oprávnění k poloze", "Location permission"),
                t("Smazat historii cest", "Clear trip history"),
                t("Smazat nedávná hledání a místa", "Clear recent searches & places"),
                t("Smazat uložená místa a sbírky", "Clear saved places & collections"),
                t("Smazat mapovou a offline cache", "Clear map & offline cache"),
            ),
            listOf(t("soukromí", "privacy"), t("google", "google"), t("otevřená data", "open data"),
                t("soukromý", "private"), t("poloha", "location"), t("oprávnění", "permission"),
                t("smazat", "clear"), t("vymazat", "delete"), t("cache", "cache")),
        ),
        Entry(
            SettingsSection.KITE_AI, 8,
            listOf(
                t("Kite AI", "Kite AI"),
                t("Umělá inteligence na zařízení", "On-device artificial intelligence"),
                t("Model na zařízení", "On-device model"),
                t("Stáhnout model", "Download model"),
                t("Odstranit model", "Remove model"),
                t("Pouze Wi-Fi", "Wi-Fi only"),
                t("Poskytovatel AI", "AI engine"),
                t("Automaticky na zařízení", "Auto local"),
                t("Stažený model", "Downloaded model"),
                t("Apple na zařízení", "Apple on-device"),
                t("Soukromí AI", "AI privacy"),
            ),
            listOf(
                t("umělá inteligence", "artificial intelligence"),
                t("model", "model"),
                t("na zařízení", "on-device"),
                t("stáhnout", "download"),
                t("soukromí", "privacy"),
                t("wifi", "wifi"),
                t("offline", "offline"),
            ),
        ),
        Entry(
            SettingsSection.ABOUT, 9,
            listOf(t("Verze aplikace", "App version"), t("Diagnostika", "Diagnostics"),
                t("Zdroje a licence", "Credits and licences")),
            listOf(t("o aplikaci", "about"), t("verze", "version")),
        ),
        Entry(
            SettingsSection.DIAGNOSTICS, 9,
            listOf(t("Sestavit diagnostický soubor", "Build a diagnostics file"),
                t("Hlášení chyby", "Bug report")),
            listOf(t("diagnostika", "diagnostics"), t("chyba", "bug"), t("log", "log")),
        ),
        Entry(
            SettingsSection.CREDITS, 9,
            listOf(t("Mapová data", "Map data"), t("Zdroje", "Credits"), t("Licence", "Licences")),
            listOf(t("licence", "licence"), t("zdroje", "credits"), t("open source", "open source")),
        ),
    )

    private fun fold(text: String): String = foldAccents(text.lowercase())

    /**
     * Rank-preserving deep search. A matching group title surfaces all of its sections;
     * otherwise individual sections/items/keywords and live summary values decide.
     */
    fun search(
        query: String,
        lang: AppLanguage,
        summaries: Map<SettingsSection, String> = emptyMap(),
    ): List<SettingsSearchMatch> {
        val needle = fold(query.trim())
        if (needle.isEmpty()) return emptyList()
        val out = mutableListOf<SettingsSearchMatch>()
        for ((index, group) in SettingsMenuModel.groups.withIndex()) {
            val groupHit = fold(group.title.text(lang)).contains(needle)
            for (entry in entries.filter { it.groupIndex == index }) {
                val title = entry.section.title.text(lang)
                val detail = SettingsCopy.detail(entry.section, lang)
                val items = entry.items.filter { fold(it.text(lang)).contains(needle) }
                val keywordHit = entry.keywords.any { fold(it.text(lang)).contains(needle) }
                val sectionHit = fold(title).contains(needle) || fold(detail).contains(needle)
                val summaryHit = summaries[entry.section]?.let { fold(it).contains(needle) } == true
                if (groupHit || items.isNotEmpty() || keywordHit || sectionHit || summaryHit) {
                    out += SettingsSearchMatch(
                        section = entry.section,
                        groupTitle = group.title,
                        title = entry.section.title,
                        detail = detail,
                        matchedItems = items,
                    )
                }
            }
        }
        return out
    }
}
