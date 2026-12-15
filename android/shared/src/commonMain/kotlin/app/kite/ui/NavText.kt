package app.kite.ui

import app.kite.AppSettings
import app.kite.Fmt
import app.kite.core.AppLanguage
import app.kite.core.LaneAdvice
import app.kite.core.LaneGuidance
import app.kite.core.ManeuverType
import app.kite.core.RouteBenefit
import app.kite.core.RouteComparison
import app.kite.core.RouteEngine
import app.kite.core.RouteOption
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The Stage B strings that must exist in Czech and English. The rest of Kite's older UI is still
 * English; this object centralizes the navigation-stop and lane wording so no screen invents a
 * half-localized variant. The effective language is the same Settings choice used everywhere else.
 */
object NavText {
    private val czech: Boolean get() = AppSettings.appLanguage == AppLanguage.CS

    fun pick(cs: String, en: String): String = if (czech) cs else en

    val addStop: String get() = pick("Přidat zastávku", "Add stop")
    val addingStop: String get() = pick("Přidávám zastávku…", "Adding stop…")
    val close: String get() = pick("Zavřít", "Close")
    val stopQuestion: String get() = pick("Přidat jako zastávku na trase?", "Add this place as a stop on your route?")
    val droppedPin: String get() = pick("Vybraný bod", "Dropped pin")
    val couldNotAddStop: String get() = pick("Zastávku se nepodařilo přidat. Trasa zůstala beze změny.",
        "Couldn't add the stop. Your route is unchanged.")
    val routeChanged: String get() = pick("Trasa se mezitím změnila. Zkuste zastávku přidat znovu.",
        "The route changed. Add the stop again.")
    val positionChanged: String get() = pick(
        "Od tohoto bodu už jste dál. Trasa zůstala beze změny; zkuste to znovu z aktuální polohy.",
        "You've moved past this point. Your route is unchanged; try again from your current position.",
    )
    val continueStraight: String get() = pick("Pokračujte rovně", "Continue straight")
    val then: String get() = pick("Poté", "Then")
    fun after(distance: String): String = pick("za $distance", "after $distance")

    // Stage E's expandable upcoming instructions.
    val upcomingSteps: String get() = pick("Nadcházející kroky", "Upcoming steps")
    val upcomingStepsExpanded: String get() = pick("Nadcházející kroky rozbaleny", "Upcoming steps expanded")
    val upcomingStepsCollapsed: String get() = pick("Nadcházející kroky sbaleny", "Upcoming steps collapsed")
    val showUpcomingSteps: String get() = pick("Zobrazit nadcházející kroky", "Show upcoming steps")
    val hideUpcomingSteps: String get() = pick("Skrýt nadcházející kroky", "Hide upcoming steps")
    fun upcomingStep(distance: String, instruction: String): String =
        pick("Za $distance, $instruction", "In $distance, $instruction")

    /** Localized "Use left/right/middle lane(s)" only when [advice] is genuinely distinguishing. */
    fun useLaneAdvice(advice: LaneAdvice?): String? = LaneGuidance.useLaneText(advice, czech)

    /** Localized split instruction ("Use the two left lanes", "Keep right at the fork", …). */
    fun splitAdvice(advice: LaneAdvice?, movement: ManeuverType): String? =
        LaneGuidance.splitText(advice, movement, czech)

    /** Direction-only fork/keep cue when no lane subset is distinguished ("Keep right"). */
    fun directionOnlySplit(movement: ManeuverType): String? =
        LaneGuidance.directionOnlySplitText(movement, czech)

    val lastKnownTitle: String get() = pick("Poslední známá poloha", "Last known location")
    fun lastKnownDetail(waiting: Boolean): String {
        val base = pick("Používám poslední známou polohu, ne živý fix. Klepněte na Lokalizovat pro nový.",
            "Using your last known fix, not a live position. Tap Locate for a fresh one.")
        return if (waiting) "$base ${pick("Hledám novější fix.", "Still looking for a fresh one.")}" else base
    }
    val uncertainTitle: String get() = pick("Poloha je nejistá", "Location is uncertain")
    fun uncertainDetail(accuracyMeters: Int, waiting: Boolean): String {
        val base = pick(
            "Přesnost GPS je přibližně $accuracyMeters m. Mapa zůstává na posledním zobrazení, dokud nepřijde spolehlivější fix.",
            "GPS accuracy is about $accuracyMeters m. The map stays at its current view until a reliable fix arrives.",
        )
        return if (waiting) "$base ${pick("Hledám novější fix.", "Still looking for a fresh one.")}" else base
    }
    val waitingTitle: String get() = pick("Čekám na polohu", "Waiting for your location")
    val waitingDetail: String get() = pick("Mapa zatím nezobrazuje vaši polohu.", "The map isn't showing your position yet.")
    val preciseOffTitle: String get() = pick("Přesná poloha je vypnutá", "Precise location is off")
    val preciseOffDetail: String get() = pick("Povolte přesnou polohu pro Kite v Nastavení.",
        "Allow precise location for Kite in Settings to improve your position.")
    val offTitle: String get() = pick("Poloha je vypnutá", "Location is off")
    val offDetail: String get() = pick("Kite ji potřebuje, aby ukázal, kde jste, a vedl vás.",
        "Kite needs it to show where you are and to guide you.")
    val turnOn: String get() = pick("Zapnout", "Turn on")
    val settings: String get() = pick("Nastavení", "Settings")
    val openSettings: String get() = pick("Otevřít nastavení", "Open Settings")
    val voiceDenied: String get() = pick(
        "Hlasové hledání je zablokované. Povolte Kitu Mikrofon a Rozpoznávání řeči v Nastavení, nebo místo toho pište.",
        "Voice search is blocked. Allow Microphone and Speech Recognition for Kite in Settings, or type instead.",
    )
    val voiceRestricted: String get() = pick(
        "Hlasové hledání je na tomto telefonu omezené. Cíl můžete napsat.",
        "Voice search is restricted on this phone. You can still type where you're going.",
    )
    val voiceUnavailable: String get() = pick(
        "Hlasové hledání teď není dostupné. Napište cíl místo toho.",
        "Voice search isn't available right now. Type where you're going instead.",
    )
    val voiceFailed: String get() = pick(
        "Hlasové hledání se nepovedlo. Zkuste to znovu, nebo cíl napište.",
        "Voice search didn't work. Try again, or type where you're going.",
    )
    val locate: String get() = pick("Lokalizovat", "Locate")
    val noGpsEstimated: String get() = pick("Bez GPS · odhad", "No GPS · estimated")
    val gpsSignalLost: String get() = pick("Signál GPS ztracen", "GPS signal lost")
    val chooseOnMap: String get() = pick("Vybrat na mapě", "Choose on map")
    val useAsStart: String get() = pick("Použít jako start", "Use as start")
    val useAsDestination: String get() = pick("Použít jako cíl", "Use as destination")
    val cancel: String get() = pick("Zrušit", "Cancel")
    val pickOnMapHint: String get() = pick("Klepněte nebo posuňte mapu pod špendlík.", "Tap or pan the map under the pin.")
    fun lastKnownNav(waiting: Boolean): String = if (waiting) {
        pick("Poslední známá poloha · hledám nový fix…", "Last known location · finding a fresh fix…")
    } else {
        pick("Poslední známá poloha", "Last known location")
    }
    fun uncertainNav(accuracyMeters: Int, waiting: Boolean): String {
        val base = pick("Poloha je nejistá · přesnost $accuracyMeters m", "Location is uncertain · accuracy $accuracyMeters m")
        return if (waiting) "$base · ${pick("hledám nový fix…", "finding a fresh fix…")}" else base
    }
    val navWaiting: String get() = pick("Čekám na nový fix GPS…", "Waiting for a fresh GPS fix…")

    /** C4: a delta against the selected route, neutral inside the same-time band. */
    /** D1: delta from the same minute-rounded durations the cards display (never raw seconds). */
    fun comparisonDeltaMinutes(minutes: Int): String = when {
        minutes < 0 -> "$minutes min"
        minutes > 0 -> "+$minutes min"
        else -> pick("Stejný čas", "Same time")
    }

    fun comparisonDelta(seconds: Double): String {
        if (!seconds.isFinite()) return pick("Čas nedostupný", "Time unavailable")
        if (abs(seconds) <= RouteComparison.SAME_TIME_SECONDS) return pick("Stejný čas", "Same time")
        val minutes = (seconds / 60.0).roundToInt()
        return when {
            minutes < 0 -> "$minutes min"
            minutes > 0 -> "+$minutes min"
            else -> pick("Stejný čas", "Same time")
        }
    }

    /** C4: distance delta, or null when the difference is within map noise. */
    fun comparisonDistanceDelta(meters: Double): String? {
        if (!meters.isFinite() || abs(meters) < RouteComparison.SAME_DISTANCE_METERS) return null
        val d = Fmt.distance(abs(meters))
        return if (meters > 0) "+$d" else "-$d"
    }

    /** C4: only factual benefits enter this list; toll-free requires confirmed evidence. */
    fun benefit(benefit: RouteBenefit): String = when (benefit) {
        RouteBenefit.FASTEST -> pick("Nejrychlejší", "Fastest")
        RouteBenefit.SHORTEST -> pick("Nejkratší", "Shortest")
        RouteBenefit.LESS_DELAY -> pick("Méně zdržení", "Less delay")
        RouteBenefit.AVOIDS_TOLLS -> pick("Vyhýbá se mýtnému", "Avoids tolls")
        RouteBenefit.TOLL_FREE -> pick("Bez mýtného", "No tolls")
        RouteBenefit.USES_TOLLS -> pick("Mýtné", "Tolls")
    }

    /** "Avoids tolls" already implies no tolls; the two toll statuses are not shown side by side. */
    fun displayBenefits(benefits: List<RouteBenefit>): List<RouteBenefit> =
        benefits.filter {
            !(it == RouteBenefit.TOLL_FREE && RouteBenefit.AVOIDS_TOLLS in benefits)
        }

    // C5 provider options and honest fallback reporting.

    val avoidTolls: String get() = pick("Vyhnout se mýtnému", "Avoid tolls")
    val avoidHighways: String get() = pick("Vyhnout se dálnicím", "Avoid motorways")
    val avoidFerries: String get() = pick("Vyhnout se trajektům", "Avoid ferries")
    val avoidUnpaved: String get() = pick("Vyhnout se nezpevněným cestám", "Avoid unpaved roads")
    val avoidStairs: String get() = pick("Vyhnout se schodům", "Avoid stairs")
    val routePreference: String get() = pick("Preference trasy", "Route preference")
    val fastest: String get() = pick("Nejrychlejší", "Fastest")
    val shortest: String get() = pick("Nejkratší", "Shortest")

    fun routeOption(option: RouteOption): String = when (option) {
        RouteOption.HIGHWAYS -> avoidHighways
        RouteOption.TOLLS -> avoidTolls
        RouteOption.FERRIES -> avoidFerries
        RouteOption.UNPAVED -> avoidUnpaved
        RouteOption.STAIRS -> avoidStairs
        RouteOption.SHORTEST -> shortest
    }

    fun routeEngine(engine: RouteEngine): String = when (engine) {
        RouteEngine.VALHALLA -> "Valhalla"
        RouteEngine.GOOGLE -> "Google"
        RouteEngine.OSRM -> "OSRM"
        RouteEngine.APPLE -> "Apple Maps"
    }

    /** The one honest options notice: names the engine and every option it could not enforce. */
    fun routeOptionsNotApplied(engine: RouteEngine, unsupported: List<RouteOption>): String? {
        if (unsupported.isEmpty()) return null
        val names = unsupported.joinToString(", ") { routeOption(it).lowercase() }
        return pick(
            "${routeEngine(engine)} neumí použít: $names. Trasa tuto volbu nerespektuje.",
            "${routeEngine(engine)} can't apply: $names. The route doesn't honour this choice.",
        )
    }

    // C6 itinerary timing and optimization.

    val optimizeOrder: String get() = pick("Optimalizovat pořadí", "Optimize order")
    val stops: String get() = pick("Zastávky", "Stops")
    val moveStopUp: String get() = pick("Posunout zastávku výš", "Move stop up")
    val moveStopDown: String get() = pick("Posunout zastávku níž", "Move stop down")
    val removeStop: String get() = pick("Odebrat zastávku", "Remove stop")
    val currentOrder: String get() = pick("Nynější pořadí", "Current order")
    val suggestedOrder: String get() = pick("Navržené pořadí", "Suggested order")
    val alreadyOptimal: String get() = pick("Zastávky už jsou v nejlepším pořadí.", "The stops are already in the best order.")
    val applyOrder: String get() = pick("Použít pořadí", "Apply order")
    val dwell: String get() = pick("Pobyt", "Dwell")
    fun minutes(value: Int): String = pick("$value min", "$value min")
    fun savingsMeters(value: Double, formatted: String): String =
        pick("Odhadovaná úspora $formatted", "Estimated saving $formatted")
    fun arrivalTime(value: String): String = pick("Příjezd $value", "Arrive $value")
    fun departureTime(value: String): String = pick("Odjezd $value", "Depart $value")
    fun estimatedArrival(value: String): String = pick("Odhadovaný příjezd $value", "Estimated arrival $value")

    // C7 trip schedule (road modes and transit share these controls).
    val leaveNow: String get() = pick("Teď", "Now")
    val departAt: String get() = pick("Odjezd v", "Depart at")
    val arriveBy: String get() = pick("Příjezd do", "Arrive by")
    val scheduleTime: String get() = pick("Čas", "Time")
    val scheduleNextDay: String get() = pick("(+1 den)", "(next day)")
    fun scheduleTimes(departure: String, arrival: String, nextDay: Boolean): String =
        pick(
            "Odjezd $departure · Příjezd $arrival${if (nextDay) " (+1 den)" else ""}",
            "Depart $departure · Arrive $arrival${if (nextDay) " (next day)" else ""}",
        )
    fun scheduleEngine(engine: app.kite.core.ScheduleProvider): String = when (engine) {
        app.kite.core.ScheduleProvider.TRANSIT -> pick("Veřejná doprava", "Transit")
        app.kite.core.ScheduleProvider.VALHALLA -> "Valhalla"
        app.kite.core.ScheduleProvider.APPLE -> "Apple Maps"
        app.kite.core.ScheduleProvider.OSRM -> "OSRM"
        app.kite.core.ScheduleProvider.GOOGLE -> "Google"
    }
    /** Honest notice: the actual provider was given no departure/arrival schedule. */
    fun scheduleNotApplied(engine: app.kite.core.ScheduleProvider): String = pick(
        "${scheduleEngine(engine)} neumí plánovat podle času odjezdu/příjezdu. Zobrazené časy platí pro odjezd teď.",
        "${scheduleEngine(engine)} can't plan by departure/arrival time. Times shown are for leaving now.",
    )

    // C8 route overview, restrictions, elevation and junction preview.
    val routeOverview: String get() = pick("Přehled trasy", "Route overview")
    val restrictions: String get() = pick("Omezení na trase", "Restrictions on this route")
    val complexJunction: String get() = pick("Složité křižení", "Junction")
    val previewJunction: String get() = pick("Náhled křižení", "Junction preview")
    val previousStep: String get() = pick("Předchozí krok", "Previous step")
    val nextStep: String get() = pick("Další krok", "Next step")
    fun tollsOnRoute(names: String): String = pick("Mýtné: $names", "Tolls: $names")
    fun cleanAirZoneOnRoute(name: String): String = pick("Čistá zóna: $name", "Clean air zone: $name")
    fun chargeOnRoute(name: String): String = pick("Poplatek: $name", "Charge: $name")
    val tollsConfirmedNone: String get() = pick("Bez mýtného (potvrzeno)", "No tolls (confirmed)")
    fun avoidedRoads(names: String): String = pick("Vyhýbáním se: $names", "Avoiding: $names")
    fun requestedAvoidances(names: String): String = pick("Vyhnout se: $names", "Avoid: $names")
    val ferryOnRoute: String get() = pick("Trajekt na trase", "Ferry on this route")
    val stairsOnRoute: String get() = pick("Schody na trase", "Stairs on this route")
    val unpavedOnRoute: String get() = pick("Nezpevněná cesta na trase", "Unpaved road on this route")
    val elevation: String get() = pick("Převýšení", "Elevation")
    val elevationLoading: String get() = pick("Zjišťuji převýšení…", "Loading elevation…")
    val elevationUnavailable: String get() = pick("Převýšení není dostupné", "Elevation unavailable")
    fun elevationSummary(ascent: String, descent: String, range: String): String =
        pick("Stoupání $ascent · Klesání $descent · $range", "Ascent $ascent · Descent $descent · $range")
    // D6 expanded navigation actions + pause/resume.
    val tripStopsItinerary: String get() = pick("Zastávky a itinerář", "Stops & itinerary")
    val addStopAction: String get() = pick("Přidat zastávku", "Add stop")
    val repeatInstructionAction: String get() = pick("Zopakovat pokyn", "Repeat instruction")
    val otherRoutes: String get() = pick("Jiné trasy", "Other routes")
    val pauseGuidance: String get() = pick("Pozastavit navádění", "Pause guidance")
    val resumeGuidance: String get() = pick("Pokračovat v navádění", "Resume guidance")
    val guidancePaused: String get() = pick("Navádění pozastaveno", "Guidance paused")
    val navigationSettings: String get() = pick("Nastavení navigace", "Navigation settings")
    val searchAlongRoute: String get() = pick("Hledat na trase", "Search along route")
    val allSteps: String get() = pick("Všechny kroky", "All steps")
    val shareEta: String get() = pick("Sdílet příjezd", "Share ETA")
    val previewTurn: String get() = pick("Náhled odbočky", "Preview turn")
    val followRoute: String get() = pick("Následovat trasu", "Follow route")
    val endNavigation: String get() = pick("Ukončit navigaci", "End navigation")
    val mapLayersAction: String get() = pick("Vrstvy mapy", "Map layers")
    val routeOverviewAction: String get() = pick("Přehled trasy", "Route overview")

    // D8 along-route categories + detour honesty.
    fun alongCategory(category: app.kite.core.AlongRouteCategory): String = when (category) {
        app.kite.core.AlongRouteCategory.FUEL -> pick("Čerpací stanice", if (Fmt.yards) "Petrol" else "Fuel")
        app.kite.core.AlongRouteCategory.CHARGING -> pick("Nabíjení", "EV charging")
        app.kite.core.AlongRouteCategory.FOOD -> pick("Jídlo", "Food")
        app.kite.core.AlongRouteCategory.COFFEE -> pick("Káva", "Coffee")
        app.kite.core.AlongRouteCategory.GROCERIES -> pick("Potraviny", if (Fmt.yards) "Supermarket" else "Groceries")
        app.kite.core.AlongRouteCategory.PARKING -> pick("Parkování", "Parking")
        app.kite.core.AlongRouteCategory.TOILETS -> pick("WC", if (Fmt.yards) "Toilets" else "Restrooms")
        app.kite.core.AlongRouteCategory.REST_STOP -> pick("Odpočívadla", "Rest stops")
        app.kite.core.AlongRouteCategory.PHARMACY -> pick("Lékárna", "Pharmacy")
    }
    fun detourRouted(extra: String): String = pick("Navíc $extra (podle trasy)", "+$extra (routed)")
    /** Straight-line fallback: a distance hint, never presented as routed detour time. */
    fun detourHint(distance: String): String =
        pick("Asi $distance z trasy (odhad)", "About $distance off your route (estimate)")
    val detourPreviewTitle: String get() = pick("Zastávka na trase", "Stop on your route")
    val backToResults: String get() = pick("Zpět na výsledky", "Back to results")

    // D9 arrival offers (always confirmed before anything changes).
    val arrivalEntrance: String get() = pick("Hlavní vchod", "Main entrance")
    val arrivalParking: String get() = pick("Parkování u cíle", "Parking near destination")
    val finalWalk: String get() = pick("Poslední úsek pěšky", "Final walk")
    fun arrivalConfirm(kind: app.kite.core.ArrivalOfferKind, label: String): String = when (kind) {
        app.kite.core.ArrivalOfferKind.ENTRANCE -> pick("Navigovat k hlavnímu vchodu: $label?", "Route to the main entrance: $label?")
        app.kite.core.ArrivalOfferKind.PARKING -> pick("Navigovat na parkoviště: $label?", "Route to parking: $label?")
        app.kite.core.ArrivalOfferKind.FINAL_WALK -> pick("Pokračovat pěšky do cíle?", "Continue on foot to the destination?")
    }
    val confirmAction: String get() = pick("Potvrdit", "Confirm")
    val savedCarKept: String get() = pick(
        "Uložené místo auta zůstává — tato zastávka ho nezměnila.",
        "Your saved car spot is kept — this stop didn't move it.",
    )

    // E1 traffic coverage: explicit, honest status (never invented from ETA).
    fun trafficCoverage(status: app.kite.core.TrafficCoverageStatus): String = when (status) {
        app.kite.core.TrafficCoverageStatus.LIVE_CONGESTED -> pick("Živý provoz · kolona před vámi", "Live traffic · congestion ahead")
        app.kite.core.TrafficCoverageStatus.LIVE_CLEAR -> pick("Provoz bez kolon", "Traffic clear")
        app.kite.core.TrafficCoverageStatus.PARTIAL -> pick("Částečná dopravní data", "Partial traffic data")
        app.kite.core.TrafficCoverageStatus.UNAVAILABLE -> pick("Dopravní data nejsou dostupná", "Traffic unavailable")
        app.kite.core.TrafficCoverageStatus.STALE -> pick("Dopravní data jsou zastaralá", "Traffic outdated")
        app.kite.core.TrafficCoverageStatus.DISABLED -> pick("Doprava vypnuta", "Traffic off")
    }

    // E6 data-status control source/state labels.
    fun dataSourceLabel(id: String): String = when (id) {
        "routing" -> pick("Trasy", "Routing")
        "traffic" -> pick("Doprava", "Live traffic")
        "signals" -> pick("Světla a kamery", "Signals & cameras")
        "incidents" -> pick("Hlášení", "Road incidents")
        else -> id
    }
    fun dataSourceReason(reason: app.kite.core.DataSourceReason): String = when (reason) {
        app.kite.core.DataSourceReason.OUTDATED -> pick("Zastaralé", "Outdated")
        app.kite.core.DataSourceReason.UNAVAILABLE -> pick("Nedostupné", "Unavailable")
        app.kite.core.DataSourceReason.OFF -> pick("Vypnuto", "Off")
        app.kite.core.DataSourceReason.INCOMPLETE -> pick("Neúplné pokrytí", "Incomplete coverage")
        app.kite.core.DataSourceReason.NO_ROUTE -> pick("Žádná trasa", "No route")
    }
    fun dataSourceState(state: app.kite.core.DataSourceState): String = when (state) {
        app.kite.core.DataSourceState.LIVE -> pick("Živě", "Live")
        app.kite.core.DataSourceState.CLEAR -> pick("Aktuální", "Clear")
        app.kite.core.DataSourceState.PARTIAL -> pick("Částečné", "Partial")
        app.kite.core.DataSourceState.CACHED -> pick("Z mezipaměti", "Cached")
        app.kite.core.DataSourceState.STALE -> pick("Zastaralé", "Stale")
        app.kite.core.DataSourceState.LOADING -> pick("Načítání", "Loading")
        app.kite.core.DataSourceState.UNAVAILABLE -> pick("Nedostupné", "Unavailable")
        app.kite.core.DataSourceState.OFF -> pick("Vypnuto", "Off")
    }
    val lastUpdate: String get() = pick("Poslední aktualizace", "Last update")
    val trafficEventAhead: String get() = pick("Událost na trase", "Traffic event ahead")
    fun trafficDelay(delay: String?, affected: String): String = if (delay != null) {
        pick("Zpoždění $delay · ovlivněno $affected", "Delay $delay · $affected affected")
    } else {
        pick("Ovlivněno $affected", "$affected affected")
    }

    // Stage F-1 transit: stop board, departures, vehicles, lines and journey wording.
    val done: String get() = pick("Hotovo", "Done")
    val showLines: String get() = pick("Zobrazit linky", "Show lines")
    val hideLines: String get() = pick("Skrýt linky", "Hide lines")
    val showAll: String get() = pick("Zobrazit vše", "Show all")
    val departures: String get() = pick("Odjezdy", "Departures")
    val loadingDepartures: String get() = pick("Načítám odjezdy…", "Loading departures…")
    val refreshDepartures: String get() = pick("Obnovit odjezdy", "Refresh departures")
    val retry: String get() = pick("Zkusit znovu", "Retry")
    fun noDepartures(provider: String): String =
        pick("Teď odtud ($provider) nic nejede.", "No departures from $provider at this stop right now.")
    fun noFilteredDepartures(line: String): String =
        pick("Linka $line teď odtud nejede. Filtr zůstává vybraný.", "Line $line doesn't leave this stop right now. Your filter stays selected.")
    val lastKnownTimes: String get() = pick("Posledně známé časy", "Last known times")
    val liveTimes: String get() = pick("Živé časy", "Live times")
    val timetable: String get() = pick("Jízdní řád", "Timetable")
    fun platform(name: String): String = pick("Nástupiště $name", "Platform $name")
    fun showFewerDepartures(): String = pick("Zobrazit méně", "Show fewer")
    fun showAllDepartures(count: Int): String = pick("Zobrazit všech $count odjezdů", "Show all $count departures")
    fun departureStatus(status: app.kite.core.DepartureStatus, delayMinutes: Int?): String = when (status) {
        app.kite.core.DepartureStatus.CANCELLED -> pick("Zrušeno", "Cancelled")
        app.kite.core.DepartureStatus.STALE -> pick("Zastaralé", "Last known")
        app.kite.core.DepartureStatus.ARRIVING -> pick("Přijíždí", "Arriving")
        app.kite.core.DepartureStatus.DELAYED -> delayMinutes?.let { pick("+$it min zpoždění", "+$it min late") } ?: pick("Zpožděno", "Delayed")
        app.kite.core.DepartureStatus.EARLY -> delayMinutes?.let { pick("${-it} min brzy", "${-it} min early") } ?: pick("Brzy", "Early")
        app.kite.core.DepartureStatus.LIVE -> pick("Živě", "Live")
        app.kite.core.DepartureStatus.SCHEDULED -> pick("Podle řádu", "Scheduled")
        app.kite.core.DepartureStatus.NO_SERVICE -> pick("Nejede", "No service")
    }
    fun countdownMinutes(minutes: Long): String = when {
        minutes <= 0L -> pick("Teď", "Now")
        minutes == 1L -> pick("za 1 min", "in 1 min")
        else -> pick("za $minutes min", "in $minutes min")
    }
    val followVehicle: String get() = pick("Sledovat spoj", "Follow vehicle")
    val stopFollowingVehicle: String get() = pick("Přestat sledovat", "Stop following")
    val vehicleLive: String get() = pick("Živá poloha", "Live position")
    val vehicleStale: String get() = pick("Zastaralá poloha", "Stale position")
    fun vehicleAge(seconds: Long): String = pick("poloha před $seconds s", "position ${seconds}s old")
    fun vehicleDelay(delayMinutes: Int): String =
        if (delayMinutes > 0) pick("+$delayMinutes min", "+$delayMinutes min") else pick("${-delayMinutes} min brzy", "${-delayMinutes} min early")
    val lineDetail: String get() = pick("Detail linky", "Line detail")
    val loadingLine: String get() = pick("Načítám linku…", "Loading line…")
    val favoriteLine: String get() = pick("Připnout linku", "Pin line")
    val unfavoriteLine: String get() = pick("Odepnout linku", "Unpin line")
    val transferPoint: String get() = pick("Přestupní bod", "Transfer")
    val liveVehiclesOnLine: String get() = pick("Živá vozidla na této lince", "Live vehicles on this line")
    fun stopsRemaining(count: Int): String = pick(
        "$count zastáv${if (count == 1) "ka" else if (count in 2..4) "ky" else "ek"}",
        "$count stop${if (count == 1) "" else "s"}",
    )
    fun transferMargin(margin: app.kite.core.TransferMargin): String = when (margin) {
        app.kite.core.TransferMargin.COMFORTABLE -> pick("Přestup v klidu", "Comfortable transfer")
        app.kite.core.TransferMargin.TIGHT -> pick("Těsný přestup", "Tight transfer")
        app.kite.core.TransferMargin.AT_RISK -> pick("Přestup ohrožen", "Transfer at risk")
        app.kite.core.TransferMargin.MISSED -> pick("Přestup nestíháte", "Connection missed")
        app.kite.core.TransferMargin.UNKNOWN -> pick("Přestup podle řádu", "Transfer by timetable")
    }
    fun alightingSoon(stop: String, remaining: Int): String = pick(
        "Připravte se vystoupit: $stop (${stopsRemaining(remaining)})",
        "Prepare to get off at $stop (${stopsRemaining(remaining)})",
    )
    val findReplacement: String get() = pick("Najít náhradní spoj", "Find replacement")
    val findingReplacement: String get() = pick("Hledám náhradní spoj…", "Finding a replacement…")
    val favoriteStops: String get() = pick("Oblíbené zastávky", "Favorite stops")
    val exactTripUnavailable: String get() = pick(
        "Tento spoj nemůžu otevřít — chybí přesné ID spoje.",
        "This departure can't be opened — its exact trip ID is missing.",
    )
    val fullTrip: String get() = pick("Celý spoj", "Full trip")
    val fromThisStop: String get() = pick("Od této zastávky", "From this stop")
    val fitTrip: String get() = pick("Přiblížit spoj", "Fit trip")
    val limitedGeometry: String get() = pick(
        "Zobrazené jsou pouze ověřené zastávky — přesná trasa spoje není k dispozici.",
        "Showing verified stops only — this run's exact shape isn't available.",
    )
    val favoriteStopsEmpty: String get() = pick("Žádné oblíbené zastávky.", "No favorite stops yet.")
    val noUpcomingDepartures: String get() = pick("Žádné blízké odjezdy", "No upcoming departures")
    val replacementNotFound: String get() = pick(
        "Teď jsem nenašel náhradní spoj. Současná cesta zůstává beze změny.",
        "No replacement connection found right now. Your current trip is unchanged.",
    )

    // D12 walking cues + compass confidence.
    val compassWeak: String get() = pick("Slabý kompas — směr podle trasy", "Weak compass — using route heading")
    fun walkCue(kind: app.kite.core.PedestrianCueKind, distance: String): String = when (kind) {
        app.kite.core.PedestrianCueKind.CROSSING -> pick("Přechod za $distance", "Crossing in $distance")
        app.kite.core.PedestrianCueKind.FOOTWAY -> pick("Pěšina za $distance", "Footway in $distance")
        app.kite.core.PedestrianCueKind.STEPS -> pick("Schody za $distance", "Steps in $distance")
        app.kite.core.PedestrianCueKind.PATH -> pick("Cesta za $distance", "Path in $distance")
    }

    fun junctionKind(kind: app.kite.core.JunctionKind): String = when (kind) {
        app.kite.core.JunctionKind.ROUNDABOUT -> pick("Kruhový objezd", "Roundabout")
        app.kite.core.JunctionKind.RAMP -> pick("Sjezd/nájezd", "Ramp")
        app.kite.core.JunctionKind.FORK -> pick("Rozvětvení", "Fork")
        app.kite.core.JunctionKind.KEEP -> pick("Držte směr", "Keep direction")
        app.kite.core.JunctionKind.MERGE -> pick("Slévání", "Merge")
        app.kite.core.JunctionKind.LANE_GUIDED -> pick("Podle pruhů", "Lane-guided")
        app.kite.core.JunctionKind.UTURN -> pick("Otočení", "U-turn")
    }
}
