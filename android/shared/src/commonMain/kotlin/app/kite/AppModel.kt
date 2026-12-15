package app.kite

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import app.kite.core.*
import app.kite.ui.NavText
import app.kite.ui.SettingsText
import kotlinx.coroutines.*
import app.kite.map.*
import kotlin.math.*

/** Bilingual copy for app-level notices/alerts using the one effective app language. */
private fun uiText(cs: String, en: String): String = SettingsText.pick(cs, en, AppLanguageChoice.language)

/** The dock's pages. */
enum class AppTab { MAP, SAVED, SETTINGS }

/** Which of your places the "pick a place" sheet is choosing. */
enum class PickKind { HOME, WORK }

enum class SheetDetent { MINIMUM, PEEK, HALF, FULL }

enum class SortMode(val label: String) { RELEVANCE("Relevance"), DISTANCE("Distance"), RATING("Rating") }

/** What a home-screen shortcut asked the app to do once it's open. */
enum class LaunchKind { HOME, WORK, CAR, FAVORITES, DEPARTURES }

data class Category(val label: String, val icon: ImageVector, val query: String) {
    companion object {
        /** British words where units are British: petrol, supermarkets, chemists, cash machines. */
        val all: List<Category> get() = if (Fmt.yards) british else american

        val british = listOf(
            Category("Restaurants", Icons.Filled.Restaurant, "restaurants"),
            Category("Coffee", Icons.Filled.LocalCafe, "coffee"),
            Category("Petrol", Icons.Filled.LocalGasStation, "petrol station"),
            Category("Supermarkets", Icons.Filled.ShoppingCart, "supermarket"),
            Category("Pubs", Icons.Filled.SportsBar, "pub"),
            Category("Hotels", Icons.Filled.Hotel, "hotels"),
            Category("Parking", Icons.Filled.LocalParking, "car park"),
            Category("EV charging", Icons.Filled.EvStation, "ev charging station"),
            Category("Chemists", Icons.Filled.LocalPharmacy, "pharmacy"),
            Category("Cash machines", Icons.Filled.LocalAtm, "atm"),
        )
        val american = listOf(
            Category("Restaurants", Icons.Filled.Restaurant, "restaurants"),
            Category("Coffee", Icons.Filled.LocalCafe, "coffee"),
            Category("Gas", Icons.Filled.LocalGasStation, "gas stations"),
            Category("Groceries", Icons.Filled.ShoppingCart, "grocery stores"),
            Category("Hotels", Icons.Filled.Hotel, "hotels"),
            Category("Parking", Icons.Filled.LocalParking, "parking"),
            Category("Pharmacies", Icons.Filled.LocalPharmacy, "pharmacy"),
            Category("ATMs", Icons.Filled.LocalAtm, "atm"),
        )
    }
}

/** Directions to one place: routes for every mode, the one picked, and where from. */
data class DirectionsState(
    val destination: Place,
    /** True when the trip goes from the place back to you. */
    val reversed: Boolean = false,
    val mode: TravelMode,
    val routes: Map<TravelMode, List<Route>> = emptyMap(),
    val loading: Set<TravelMode> = emptySet(),
    val errors: Map<TravelMode, String> = emptyMap(),
    val selected: Int = 0,
    /** Places to stop at on the way, in order. */
    val stops: List<Place> = emptyList(),
    /** C6: dwell minutes by stop id; metadata only, carried into guidance unchanged. */
    val dwells: Map<String, Int> = emptyMap(),
    /** C6: a previewed optimal stop order; never applied until an explicit Apply order. */
    val optimization: StopOptimization? = null,
    /** The Transit tab is showing (its trips come from Transitous, not the road routers). */
    val transit: Boolean = false,
    val trips: List<TransitTrip>? = null,
    val tripsError: String? = null,
    /** Null for "leave now". */
    val transitTime: Long? = null,
    val arriveBy: Boolean = false,
    /**
     * C7 unified trip schedule for road modes and transit alike. [transitTime]/[arriveBy]
     * above stay as its legacy mirror so the existing transit loader keeps working; every
     * setter writes both together.
     */
    val schedule: TripSchedule = TripSchedule.leaveNow(),
    /** E1: explicit traffic coverage for the selected driving route (honest, never invented). */
    val trafficCoverage: RouteTrafficCoverage =
        RouteTrafficCoverage(TrafficCoverageStatus.UNAVAILABLE, null, null, 0),
    /** E1: last real regional fetch behind [trafficCoverage]; null until one completes. */
    val trafficFetch: TrafficFlowFetch? = null,
    val trip: Int = 0,
    /** Somewhere else to start from instead of where you are (GitHub #55): to look at a trip, not drive it. */
    val origin: Place? = null,
    /** Spots on roads tapped to avoid, with the roads' names. */
    val avoid: List<LatLng> = emptyList(),
    val avoidNames: List<String> = emptyList(),
    /** The driving routes from before avoiding a road, for Undo. */
    val beforeAvoid: List<Route>? = null,
    /** The place as first picked, while the trip goes to its main entrance or a car park instead. */
    val original: Place? = null,
    /** What the trip ends at instead of the place itself: "Main entrance", or the car park's name. */
    val endNote: String? = null,
    /** H1: v6 paging cursors + page status/freshness for the transit comparison. */
    val transitNextCursor: String? = null,
    val transitPrevCursor: String? = null,
    val transitFetchedAtMillis: Long? = null,
    val transitPageStatus: TransitPlanPageStatus = TransitPlanPageStatus.OK,
) {
    /** Just looking: the trip doesn't start where you are, so there's no Go. */
    val previewOnly: Boolean get() = reversed || origin != null
    val current: List<Route> get() = if (transit) emptyList() else routes[mode] ?: emptyList()
    val route: Route? get() = current.getOrNull(selected) ?: current.firstOrNull()
    val pickedTrip: TransitTrip? get() = if (transit) trips?.let { it.getOrNull(trip) ?: it.firstOrNull() } else null
    /** C6 dwell propagated into C7 schedule math, in seconds. */
    val totalDwellSeconds: Double get() = dwells.values.sum().toDouble() * 60.0
}

/** A road tapped on the planned route, waiting for "Avoid" or "Cancel". */
data class AvoidAsk(val point: LatLng, val road: String?)

/** Which endpoint the map picker is editing. */
enum class EndpointPickTarget { ORIGIN, DESTINATION }

/** A place picked during active navigation, waiting for an explicit "Add stop" or dismiss. */
data class NavPlaceSelection(val place: Place, val droppedPin: Boolean = false)

/** The whole app's state; the map and every sheet read it. */
class AppModel {
    val settings = AppSettings
    val location = LocationService
    val scope = MainScope()

    /** C5: the one snapshot every planner/reroute/provider call uses. */
    val routeOptions: RouteOptions get() = RouteOptions(
        avoidHighways = settings.avoidHighways,
        avoidTolls = settings.avoidTolls,
        avoidFerries = settings.avoidFerries,
        avoidUnpaved = settings.avoidUnpaved,
        avoidStairs = settings.avoidStairs,
        preference = settings.routePreference,
    )

    var query by mutableStateOf("")
    /** Whether the home search bar is currently focused (also triggered by bottom Search tab). */
    var searchFocused by mutableStateOf(false)
    /** Preserved scroll position of search results when returning from Place Detail. */
    var resultsScrollIndex by mutableIntStateOf(0)
    var resultsScrollOffset by mutableIntStateOf(0)
    /** Last known camera position, carried across MapLibre <-> Apple Maps renderer switches. */
    var lastCamera: CameraPosition? = null
    /** Autocomplete while typing: Google's, or OpenStreetMap's without Google. */
    var suggestions by mutableStateOf(SuggestParser.Result())
        private set
    /** The folded query [suggestions] belongs to; a reply for any other text is never shown. */
    var suggestionsQuery by mutableStateOf("")
        private set
    /** C1 unified rows: saved, recent, category, provider places and provider queries, ranked. */
    var mergedSuggestions by mutableStateOf<List<SearchSuggestion>>(emptyList())
        private set
    private var suggestTask: Job? = null
    private val suggestGate = SuggestionGate()
    /** Voice search stopped for a permission/system reason; the search bar offers Settings. */
    var voiceIssue by mutableStateOf<VoiceIssue?>(null)
    /** D6: Navigation settings open over live guidance; closing returns straight back to it. */
    var showNavSettings by mutableStateOf(false)
    /** D6: the Add-stop picker opened from the navigation sheet (results become a nav stop). */
    var addingNavStop by mutableStateOf(false)
    /**
     * Real provider toll evidence by route id. Absent means UNKNOWN: the comparison and the toll
     * row never turn missing data into "no tolls". Kept outside [Route] so equality/hashCode stay
     * the geometry identity.
     */
    var tollInfoById by mutableStateOf<Map<String, RouteTollInfo>>(emptyMap())
        private set

    fun tollInfoFor(routeId: String): RouteTollInfo = tollInfoById[routeId] ?: RouteTollInfo()

    fun setTollInfo(routeId: String, info: RouteTollInfo) {
        if (tollInfoById[routeId] == info) return
        tollInfoById = tollInfoById + (routeId to info)
    }
    var results by mutableStateOf<List<Place>>(emptyList())
    var resultsTitle by mutableStateOf("")
    /** Semantic marker key of the committed category chip, or null for an ordinary text search. */
    var resultsCategoryKey by mutableStateOf<String?>(null)
        private set

    // Stage I CP2: shared fuel state for every surface (search enrichment, station detail,
    // along-route sheet, AI proposals, map bubbles). Fetches happen ONLY on targeted fuel
    // actions below — never passively while the map moves.
    val fuelCredentials: FuelCredentialProvider =
        fuelCredentialBridge as? FuelCredentialProvider ?: NoFuelCredentials
    val fuelService = FuelPriceService(credentials = fuelCredentials)
    var fuelByPlaceId by mutableStateOf<Map<String, FuelStationQuote>>(emptyMap())
        private set
    var fuelQuotes by mutableStateOf<List<FuelStationQuote>>(emptyList())
        private set
    var fuelSortMode by mutableStateOf(FuelSortMode.NEAREST_AHEAD)
    /** On-map fuel bubbles from the shared planner (Apple + MapLibre read the same list). */
    var fuelMapLabels by mutableStateOf<List<FuelMapLabel>>(emptyList())
        private set
    /** CP2 review: bubble tapped on the map (drives AlongRouteSheet preview during navigation). */
    var selectedFuelLabelId by mutableStateOf<String?>(null)
        private set
    /** Places behind current fuel labels (along-route candidates are not search results). */
    var fuelLabelPlaces by mutableStateOf<Map<String, Place>>(emptyMap())
        private set
    private var fuelGeneration = 0L

    fun fuelTtl(providerId: String): Long =
        FuelProviderRegistry.default.descriptor(providerId)?.ttlMillis ?: 24L * 3600 * 1000

    fun fuelQuoteFor(place: Place): FuelStationQuote? = fuelByPlaceId[place.id]

    fun resultsContainFuel(): Boolean =
        results.any { FuelStationClassifier.isFuelStation(it, resultsCategoryKey) }

    fun setFuelGrade(grade: FuelGrade) {
        if (settings.fuelGrade == grade) return
        settings.fuelGrade = grade
        mapTick++
        val sel = selected
        if (sel != null && FuelStationClassifier.isFuelStation(sel, resultsCategoryKey)) {
            fuelByPlaceId = fuelByPlaceId - sel.id
            ensureFuelForPlace(sel, force = true)
        }
        if (resultsContainFuel()) maybeEnrichFuelResults(results, confirmedQuery, force = true)
    }

    fun setFuelSortMode(mode: FuelSortMode) {
        fuelSortMode = mode
        mapTick++
    }

    /** MapaPump quota check for Settings (GET /me/usage is itself free of quota). */
    suspend fun verifyMapaPumpUsage(): MapaPumpUsageResult =
        CzechMapaPumpAdapter.fetchUsage(fuelCredentials)

    private fun isFuelSearch(places: List<Place>, queryText: String): Boolean =
        resultsCategoryKey == PoiCategory.GAS ||
            (places.isNotEmpty() &&
                FuelStationClassifier.isFuelStation(Place("", queryText, places.first().location, "test"), resultsCategoryKey)) ||
            places.any { FuelStationClassifier.isFuelStation(it, resultsCategoryKey) }

    private fun maybeEnrichFuelResults(places: List<Place>, queryText: String, force: Boolean = false) {
        if (places.isEmpty()) return
        if (!force && !isFuelSearch(places, queryText)) return
        val generation = ++fuelGeneration
        val grade = settings.fuelGrade
        scope.launch {
            val center = places.first().location
            val radius = places.maxOf { center.distanceTo(it.location) }.coerceIn(2_000.0, 50_000.0)
            val result = fuelService.nearby(center, radius, grade, limit = 25)
            if (generation != fuelGeneration) return@launch
            fuelQuotes = result.quotes
            val matched = LinkedHashMap<String, FuelStationQuote>()
            places.forEach { p ->
                FuelStationMatcher.match(p, result.quotes)?.let { matched[p.id] = it.quote }
            }
            fuelByPlaceId = matched
            publishFuelRows(
                places.map { p ->
                    FuelPresentationRow(place = p, quote = matched[p.id], distanceMeters = p.distanceMeters)
                },
                selectedPlaceId = selected?.id,
            )
        }
    }

    /** Targeted station-detail fetch; called when a fuel station's sheet opens (and on grade change). */
    fun ensureFuelForPlace(place: Place, force: Boolean = false) {
        if (!FuelStationClassifier.isFuelStation(place, resultsCategoryKey)) return
        if (!force && fuelByPlaceId.containsKey(place.id)) {
            publishFuelRows(
                listOf(FuelPresentationRow(place = place, quote = fuelByPlaceId[place.id], distanceMeters = place.distanceMeters)),
                selectedPlaceId = place.id,
            )
            return
        }
        val generation = ++fuelGeneration
        val grade = settings.fuelGrade
        scope.launch {
            val result = fuelService.station(place, grade)
            if (generation != fuelGeneration) return@launch
            result.matches.firstOrNull()?.let { match ->
                fuelByPlaceId = fuelByPlaceId + (place.id to match.quote)
                if (fuelQuotes.none { it.identityKey == match.quote.identityKey }) {
                    fuelQuotes = fuelQuotes + match.quote
                }
            }
            publishFuelRows(
                listOf(FuelPresentationRow(place = place, quote = fuelByPlaceId[place.id], distanceMeters = place.distanceMeters)),
                selectedPlaceId = place.id,
            )
        }
    }

    /** Along-route fuel fetch through the service (windows follow the remaining geometry). */
    suspend fun fuelAlongRoute(remaining: List<LatLng>, stops: List<Place>, revision: Long): FuelRouteResult =
        fuelService.alongRoute(remaining, stops, settings.fuelGrade, revision)

    /** Highlights the tapped bubble (same identity as its row) without rebuilding the plan. */
    fun selectFuelLabel(placeId: String) {
        selectedFuelLabelId = placeId
        fuelMapLabels = fuelMapLabels.map { label ->
            label.copy(selected = label.placeId == placeId)
        }
        mapTick++
    }

    /** CP2 review: stale white price bubbles must never survive their surface. */
    fun clearFuelLabels() {
        fuelMapLabels = emptyList()
        fuelLabelPlaces = emptyMap()
        selectedFuelLabelId = null
        mapTick++
    }

    /** Publishes presentation rows into shared fuel state + planned map labels (both engines). */
    fun publishFuelRows(rows: List<FuelPresentationRow>, selectedPlaceId: String? = null) {
        val matched = rows.mapNotNull { row -> row.quote?.let { row.place.id to it } }.toMap()
        if (matched.isNotEmpty()) fuelByPlaceId = fuelByPlaceId + matched
        fuelLabelPlaces = fuelLabelPlaces + rows.associate { it.place.id to it.place }
        val czech = AppLanguageChoice.language == AppLanguage.CS
        fuelMapLabels = FuelMapLabelPlanner.plan(
            rows = rows,
            grade = settings.fuelGrade,
            nowMillis = nowMillis(),
            ttlForProvider = ::fuelTtl,
            czech = czech,
            selectedPlaceId = selectedPlaceId ?: selected?.id,
            zoom = map?.cameraPosition?.zoom ?: 14.0,
        )
        mapTick++
    }
    var selected by mutableStateOf<Place?>(null)
    var searching by mutableStateOf(false)
    /** A confirmed search can be re-run for the current viewport without changing the query. */
    var searchHere by mutableStateOf(false); private set
    private var confirmedQuery = ""
    private var searchAnchor: LatLng? = null
    private var searchAnchorSpan: Double? = null
    private var searchHereJob: Job? = null
    /** Search hides distracting map layers only while browsing, never during active navigation. */
    val searchActive: Boolean get() = nav == null && directions == null &&
        (searchFocused || searching)
    var notice by mutableStateOf<String?>(null)
    /** Goes up each time the Settings tab is tapped while already on it: the page goes back to its main list. */
    var settingsHome by mutableStateOf(0)
    /** How the last trip was made (drive, bike or walk), for the time on a place card. Not saved: the default stays as set. */
    var lastMode by mutableStateOf<TravelMode?>(null)
    var detent by mutableStateOf(SheetDetent.HALF)
    var openNowOnly by mutableStateOf(false)
    var rating4Only by mutableStateOf(false)
    var sort by mutableStateOf(SortMode.RELEVANCE)
    var directions by mutableStateOf<DirectionsState?>(null)
    var nav by mutableStateOf<Navigator?>(null)
    /** V2 A2: on-device AI coordinator + the editable-proposal UI state it drives. */
    val kiteAiCoordinator = KiteAiCoordinator()
    val kiteAi = KiteAiUiState()
    /** Instruction preview opened by swiping the navigation banner; null = live guidance. */
    var previewIndex by mutableStateOf<Int?>(null); private set
    var previewRouteId by mutableStateOf<String?>(null); private set
    /** The adopted route generation the preview belongs to; a reroute voids an old step index. */
    var previewRouteGeneration by mutableStateOf(0L); private set
    /** A hand-moved preview stays put until the next explicit step swipe or "Recentre preview". */
    var previewManual by mutableStateOf(false); private set
    /**
     * C8 planner junction preview — separate from the navigation [previewIndex] above and
     * never opened while [nav] runs, so planner inspection cannot corrupt active guidance.
     * The session owns the restore snapshot (selection + detent + camera).
     */
    private val plannerPreviewSession = PlannerPreviewSession()
    var plannerPreviewIndex by mutableStateOf<Int?>(null); private set
    /**
     * Measured height (dp, capped at [PLANNER_PREVIEW_CARD_MAX_DP]) of the floating junction
     * preview card. Framing reserves sheet + this height + gap so the framed junction sits
     * in genuinely unobscured map space. Reset to the cap on every preview open/step: the
     * next card (e.g. gaining a lane strip) may be taller than the last measured one.
     */
    var plannerPreviewCardHeightDp by mutableStateOf(PLANNER_PREVIEW_CARD_MAX_DP); private set

    fun measurePlannerPreviewCard(heightDp: Float) {
        val clean = heightDp.coerceIn(0f, PLANNER_PREVIEW_CARD_MAX_DP)
        if (abs(clean - plannerPreviewCardHeightDp) > 1f) plannerPreviewCardHeightDp = clean
    }
    /** C8 walking/cycling elevation for the planner route; null = not fetched / unavailable. */
    var routeElevation by mutableStateOf<ElevationSummary?>(null); private set
    var routeElevationLoading by mutableStateOf(false); private set
    /** Route id the current elevation (or its loading/unavailable answer) belongs to. */
    var elevationRouteId by mutableStateOf<String?>(null); private set
    private var elevationJob: Job? = null
    private val elevationCache = ElevationCache()
    /** Multi-point distance measurement (browse map), independent of routing and GPS. */
    var measure by mutableStateOf<MapMeasure?>(null)
    /** Sequential measurement: the latest point, waiting for the next tap to extend the path. */
    var measureFirst by mutableStateOf<LatLng?>(null); private set
    /** Exact long-pressed coordinate awaiting its action menu; camera moves never rewrite it. */
    var pressedPoint by mutableStateOf<PressedPoint?>(null)
    /** Bump on every manual browse-map pan: Browse chrome auto-hide listens to this. */
    var browsePanTick by mutableStateOf(0); private set

    /** B2 review: bump on a bare-map tap in browse mode — Browse restores pan-hidden chrome from it. */
    var browseTapTick by mutableStateOf(0); private set

    fun noteBrowseTap() {
        browseTapTick++
    }

    /** F6: Home refresh pauses offscreen/background; Kite foreground/background drives this. */
    var appVisible by mutableStateOf(true); private set

    fun setAppVisible(visible: Boolean) {
        if (appVisible != visible) appVisible = visible
    }

    fun noteBrowsePan() {
        browsePanTick++
        cancelVehicleEase()
        // F3: any manual pan/pinch exits vehicle-follow immediately (selection stays).
        if (followingVehicle) {
            vehicleFollow = VehicleFollowPolicy.onManualPan(vehicleFollow)
            followingVehicle = false
        }
    }

    private fun cancelVehicleEase() {
        vehicleEaseToken++
        vehicleEaseJob?.cancel()
        vehicleEaseJob = null
    }

    /** F3: tap a vehicle pin to inspect it; following starts only from the explicit toggle. */
    fun selectVehicle(vehicle: TransitVehicle) {
        cancelVehicleEase()
        vehicleFollow = VehicleFollowPolicy.select(vehicle.id)
        selectedVehicle = vehicle
        followingVehicle = false
        previousVehicleSample = VehicleInterpolator.sample(vehicle)
        mapTick++
    }

    fun clearSelectedVehicle() {
        cancelVehicleEase()
        vehicleFollow = VehicleFollowPolicy.clear()
        selectedVehicle = null
        followingVehicle = false
        previousVehicleSample = null
        mapTick++
    }

    fun toggleFollowVehicle() {
        vehicleFollow = VehicleFollowPolicy.toggleFollow(vehicleFollow)
        followingVehicle = vehicleFollow.following
        if (followingVehicle) followSelectedVehicle()
        mapTick++
    }

    /** Keep the inspected row fresh from the vehicle store; a vanished vehicle clears follow. */
    fun syncSelectedVehicle(vehicles: List<TransitVehicle>) {
        val current = selectedVehicle ?: return
        val fresh = vehicles.firstOrNull { it.provider == current.provider && it.id == current.id }
        vehicleFollow = VehicleFollowPolicy.onVehicleUpdated(vehicleFollow, fresh)
        followingVehicle = vehicleFollow.following
        if (fresh == null) {
            cancelVehicleEase()
            selectedVehicle = null
            previousVehicleSample = null
        } else {
            // F3: a fresh sample inside the staleness band eases smoothly from the previous
            // observation to the new one over a short bounded transition (still never past
            // the newest fix); anything else snaps/froze at the newest observation.
            val older = previousVehicleSample
            val sample = VehicleInterpolator.sample(fresh)
            previousVehicleSample = sample ?: older
            val canEase = older != null && sample != null && sample.atMillis > older.atMillis &&
                older.location != sample.location &&
                nowMillis() - sample.atMillis <= VehicleInterpolator.STALE_THRESHOLD_MS
            if (canEase) {
                startVehicleEase(older, sample, fresh)
            } else {
                cancelVehicleEase()
                selectedVehicle = fresh
            }
        }
        if (fresh != null && followingVehicle) followSelectedVehicle()
        mapTick++
    }

    /**
     * Bounded ease between two real observations: steps t 0→1 through
     * [VehicleInterpolator.interpolate] over ~700 ms. Cancelled at once by a newer sample,
     * staleness, a manual pan, or clearing the selection; never extrapolates past [newer].
     */
    private fun startVehicleEase(older: VehicleSample, newer: VehicleSample, fresh: TransitVehicle) {
        cancelVehicleEase()
        val token = vehicleEaseToken
        val span = (newer.atMillis - older.atMillis).coerceAtLeast(1L)
        selectedVehicle = fresh.copy(location = older.location)
        vehicleEaseJob = scope.launch {
            val steps = 14
            var step = 0
            while (step < steps) {
                if (token != vehicleEaseToken) return@launch
                val shown = selectedVehicle ?: return@launch
                if (shown.provider != fresh.provider || shown.id != fresh.id) return@launch
                if (nowMillis() - newer.atMillis > VehicleInterpolator.STALE_THRESHOLD_MS) {
                    cancelVehicleEase()
                    selectedVehicle = fresh.copy(location = newer.location)
                    if (followingVehicle) followSelectedVehicle()
                    mapTick++
                    return@launch
                }
                step++
                val t = step.toDouble() / steps.toDouble()
                val at = older.atMillis + (span * t).toLong()
                val interp = VehicleInterpolator.interpolate(older, newer, at)
                if (interp != null) {
                    selectedVehicle = fresh.copy(location = interp.location)
                    if (followingVehicle) followSelectedVehicle()
                    mapTick++
                }
                if (step < steps) delay(50)
            }
            if (token == vehicleEaseToken && selectedVehicle?.id == fresh.id) {
                selectedVehicle = fresh.copy(location = newer.location)
                mapTick++
            }
        }
    }

    private fun followSelectedVehicle() {
        if (!followingVehicle) return
        val m = map ?: return
        val target = selectedVehicle?.location ?: return
        val zoom = maxOf(m.cameraPosition.zoom, 15.0)
        MapCam.animate(
            m,
            CameraPosition.Builder(m.cameraPosition).target(target).zoom(zoom).tilt(0.0).bearing(0.0).build(),
            ms = 500,
        )
    }

    /** F4: pin/unpin this exact directional line (identity key, never the bare number). */
    fun toggleFavoriteLine(identity: TransitLineIdentity) {
        AppSettings.favoriteTransitLines = TransitLinePolicy.toggleFavorite(AppSettings.favoriteTransitLines, identity)
        mapTick++
    }

    fun openPressedMenu(at: LatLng) { pressedPoint = PressedPoint(at) }

    /** B7 "Search nearby": centre that exact pressed point, then search the new viewport. */
    fun searchNearPoint(point: LatLng) {
        pressedPoint = null
        frame(listOf(point))
        scope.launch {
            delay(700)
            searchCurrentArea()
        }
    }
    /** One-shot camera request waiting for a fresh fix: separate from GPS, routes and style. */
    private val recenterIntent = RecenterIntent()
    /** The full-service detail opened from a transit leg, line chip or departure. */
    var transitLine by mutableStateOf<TransitLineState?>(null)
    private var transitLineJob: Job? = null
    /** F2: monotonic exact-trip request; only the newest request may apply its reply. */
    private var transitLineRequest = 0L
    /** F2: true once the user pans/pinches during trip inspection; auto-refits stop pulling. */
    var transitLineManualCamera by mutableStateOf(false); private set
    /** F2: measured compact TransitLineSheet height (dp) reserved by exact-trip framing. */
    var transitLineSheetHeightDp by mutableStateOf(160f); private set

    fun setTransitLineSheetHeight(heightDp: Float) {
        val clean = heightDp.coerceIn(0f, 600f)
        if (abs(clean - transitLineSheetHeightDp) > 1f) transitLineSheetHeightDp = clean
    }

    /** F2 review: measured status-bar top inset (dp) for exact-trip framing from a stop board. */
    var statusTopInsetDp by mutableStateOf(47f); private set

    fun setStatusTopInset(heightDp: Float) {
        val clean = heightDp.coerceIn(0f, 120f)
        if (abs(clean - statusTopInsetDp) > 0.5f) statusTopInsetDp = clean
    }

    /**
     * F2 review: stop-board UI state survives exact-trip inspection because it lives here,
     * not in the (disposed) board composition. Cleared only by [closePlace].
     */
    private val stopBoardStates = mutableMapOf<String, StopBoardUiState>()

    fun stopBoardState(placeId: String): StopBoardUiState = stopBoardStates[placeId] ?: StopBoardUiState()

    fun saveStopBoardState(placeId: String, state: StopBoardUiState) {
        if (stopBoardStates[placeId] != state) stopBoardStates[placeId] = state
    }

    fun clearStopBoardState(placeId: String) {
        stopBoardStates.remove(placeId)
    }

    /** F3: overview Lines palette. Local repaint only — no network reload is triggered. */
    fun setTransitLineColorMode(mode: TransitLineColorMode) {
        if (AppSettings.transitLineColorMode != mode) {
            AppSettings.transitLineColorMode = mode
            mapTick++
        }
    }

    /** F3 quick isolation state (the exact pre-isolation mode set is kept for one-tap restore). */
    var transitModesBeforeIsolation by mutableStateOf<Set<TransitFilterMode>?>(null); private set
    var transitIsolatedMode by mutableStateOf<TransitFilterMode?>(null); private set

    fun isolateTransitMode(mode: TransitFilterMode) {
        val selection = TransitModeSelection(
            AppSettings.transitFilterModes, transitModesBeforeIsolation, transitIsolatedMode,
        ).isolating(mode)
        transitModesBeforeIsolation = selection.beforeIsolation
        transitIsolatedMode = selection.isolatedMode
        AppSettings.transitFilterModes = selection.current
        mapTick++
    }

    fun restoreTransitModes() {
        val selection = TransitModeSelection(
            AppSettings.transitFilterModes, transitModesBeforeIsolation, transitIsolatedMode,
        ).restored()
        transitModesBeforeIsolation = selection.beforeIsolation
        transitIsolatedMode = selection.isolatedMode
        AppSettings.transitFilterModes = selection.current
        mapTick++
    }

    /**
     * F3 review: every manual Lines-filter edit goes through here so isolation state can
     * never go stale — the bookmark clears, and a focused line whose mode was disabled
     * loses focus instead of staying dimmed forever.
     */
    fun setTransitFilterModes(modes: Set<TransitFilterMode>) {
        val selection = TransitModeSelection(
            AppSettings.transitFilterModes, transitModesBeforeIsolation, transitIsolatedMode,
        ).manuallyEdited(modes)
        transitModesBeforeIsolation = selection.beforeIsolation
        transitIsolatedMode = selection.isolatedMode
        AppSettings.transitFilterModes = selection.current
        val focusedKey = transitFocusedLineKey
        if (focusedKey != null) {
            val focused = runCatching { kiteMap?.transitLineItems().orEmpty() }
                .getOrDefault(emptyList())
                .firstOrNull { TransitLayers.lineKey(it) == focusedKey }
            val focusedMode = focused?.let { TransitCorridorPlanner.primaryMode(it) }
            if (focused == null || (focusedMode != null && focusedMode !in modes)) {
                transitFocusedLineKey = null
            }
        }
        mapTick++
    }

    /** F3 line focus: the focused network line is emphasized, unrelated lines dimmed. */
    var transitFocusedLineKey by mutableStateOf<String?>(null); private set
    /** F3 corridor tap chooser candidates; empty = no chooser on screen. */
    var transitCorridorChoices by mutableStateOf<List<Transitous.Line>>(emptyList()); private set

    fun showCorridorChoices(lines: List<Transitous.Line>) {
        transitCorridorChoices = lines
        mapTick++
    }

    fun dismissCorridorChoices() {
        if (transitCorridorChoices.isNotEmpty()) {
            transitCorridorChoices = emptyList()
            mapTick++
        }
    }

    fun focusTransitLine(line: Transitous.Line) {
        transitFocusedLineKey = TransitLayers.lineKey(line)
        transitCorridorChoices = emptyList()
        mapTick++
    }

    fun clearTransitLineFocus() {
        if (transitFocusedLineKey != null) {
            transitFocusedLineKey = null
            mapTick++
        }
    }
    /** The active itinerary, kept across renderer switches and returning from the background. */
    var transitJourney by mutableStateOf<TransitJourneyState?>(null); private set
    /** Live/GPS/timetable position for the current ride phase; null outside a ride. */
    var transitRideStatus by mutableStateOf<TransitRideStatus?>(null); private set
    var transitLiveVehicle by mutableStateOf<TransitVehicle?>(null); private set
    /** F5: transfer slack for the current ride; UNKNOWN outside rides / without verified arrival. */
    var transitTransferMargin by mutableStateOf(TransferMargin.UNKNOWN); private set
    /** F5: verified 1–2-stops-before-alighting reminder; never from a timetable estimate. */
    var transitAlightingReminder by mutableStateOf<AlightingReminder?>(null); private set
    var transitFindingReplacement by mutableStateOf(false); private set
    /** F3: the tapped vehicle and its follow state (manual pan exits follow at once). */
    var selectedVehicle by mutableStateOf<TransitVehicle?>(null); private set
    var followingVehicle by mutableStateOf(false); private set
    private var vehicleFollow = VehicleFollowState()
    private var previousVehicleSample: VehicleSample? = null
    private var vehicleEaseJob: Job? = null
    private var vehicleEaseToken = 0L
    /** The ride reached its alighting stop; only the rider can leave it. */
    var transitRideAtStop by mutableStateOf(false); private set
    private var transitStatusJob: Job? = null
    /** A start/phase problem shown in the transit detail or active banner. */
    var transitStartError by mutableStateOf<String?>(null)
    /** A pedestrian route is being planned for the current phase. */
    var transitPhaseLoading by mutableStateOf(false); private set
    private var transitJourneyJob: Job? = null
    /** The single waiting plan; a newer intent cancels it instead of stacking a second reload. */
    private var pendingPlanJob: Job? = null
    private var pendingPlanIntent: String? = null
    /** A route fit is allowed only for a deliberate planning action, not every late mode answer. */
    private var plannerFitAllowed = true
    /** A long-open preview must refresh its measured flow without waiting for a new route request. */
    private var previewFlowJob: Job? = null
    private var flowUpdate: Job? = null
    /** E1: monotonic plan-flow token — a late reply from a previous plan can never paint. */
    private var planFlowRequest = 0L
    /** Bounded pedestrian-geometry cache for preview walk legs; never a second planner. */
    private class CachedWalk(val at: Long, val path: List<LatLng>)
    private val walkGeometryCache = LinkedHashMap<String, CachedWalk>()
    private var walkGeometryJob: Job? = null
    private var selectedTripAt = 0L
    private var planningGestureAt = 0L
    var showLayers by mutableStateOf(false)
    /**
     * B2: the one transit layer panel owner. Enabled layers, edit target, and panel
     * visibility are independent of generic map chrome; settings booleans mirror
     * [TransitLayerPanelState.enabledLayers] on every transition (see [applyTransitPanel]).
     */
    var transitPanel by mutableStateOf(
        TransitLayerPanelPolicy.restore(settings.transitLines, settings.transitStops, settings.transitVehicles),
    )
    /** B1: live place-sheet height fraction of full (reported by BottomSheet; 0 = none). */
    var placeSheetFraction by mutableFloatStateOf(0f)

    fun applyTransitPanel(next: TransitLayerPanelState) {
        val vehiclesChanged = next.isEnabled(TransitMapLayer.LIVE_VEHICLES) !=
            transitPanel.isEnabled(TransitMapLayer.LIVE_VEHICLES)
        transitPanel = next
        settings.transitVehicles = next.isEnabled(TransitMapLayer.LIVE_VEHICLES)
        settings.transitLines = next.isEnabled(TransitMapLayer.LINES)
        settings.transitStops = next.isEnabled(TransitMapLayer.STOPS)
        if (!settings.transitVehicles) clearSelectedVehicle()
        if (vehiclesChanged) map?.let { kiteMap?.loadTransitVehicles(it) }
    }

    /** Re-reads the persisted layer toggles (e.g. after a wholesale Layers reset). */
    fun syncTransitPanelFromSettings() {
        val restored = TransitLayerPanelPolicy.restore(
            settings.transitLines, settings.transitStops, settings.transitVehicles,
        )
        transitPanel = restored.copy(panelOpen = transitPanel.panelOpen && restored.enabledLayers.isNotEmpty())
    }

    fun setTransitLayerEnabled(layer: TransitMapLayer, enabled: Boolean) = applyTransitPanel(
        if (enabled) TransitLayerPanelPolicy.enableLayer(transitPanel, layer)
        else TransitLayerPanelPolicy.disableLayer(transitPanel, layer),
    )

    fun tapTransitTab(layer: TransitMapLayer) =
        applyTransitPanel(TransitLayerPanelPolicy.tapTab(transitPanel, layer))

    fun turnOffTransitTarget() =
        applyTransitPanel(TransitLayerPanelPolicy.turnOffCurrentTarget(transitPanel))

    /** X hides ONLY the panel: layers, feeds, selected vehicle, and filters are untouched. */
    fun closeTransitPanel() {
        transitPanel = TransitLayerPanelPolicy.closePanel(transitPanel)
    }

    fun openTransitPanel(focus: TransitMapLayer? = null) {
        transitPanel = TransitLayerPanelPolicy.openPanel(transitPanel, focus)
    }

    // ------------------------------------------------------------------ C4: vehicles on one line

    /** The active scoped single-line vehicle filter (core identity), or null when unscoped. */
    var vehicleLineFilter by mutableStateOf<VehicleLineFilter?>(null)
        private set
    private var vehicleLineFilterSnapshot: VehicleLineFilterSnapshot? = null

    /**
     * Scopes live vehicles to one verified line (provider + route identity). The prior layer
     * visibility, per-layer mode filters, and camera are snapshotted once and restored
     * verbatim by [clearVehicleLineFilter] (Clear chip, Back).
     */
    fun showVehiclesOnLine(filter: VehicleLineFilter) {
        if (vehicleLineFilterSnapshot == null) {
            vehicleLineFilterSnapshot = VehicleLineFilterSnapshot(
                filter = filter,
                enabledLayers = transitPanel.enabledLayers,
                editTarget = transitPanel.editTarget,
                panelOpen = transitPanel.panelOpen,
                linesModes = settings.transitFilterModes,
                vehicleModes = settings.transitVehicleModes,
                stopModes = settings.transitStopModes,
                camera = map?.cameraPosition?.let { cam ->
                    VehicleLineCamera(cam.target.lat, cam.target.lng, cam.zoom)
                },
            )
        }
        vehicleLineFilter = filter
        if (TransitMapLayer.LIVE_VEHICLES !in transitPanel.enabledLayers) {
            setTransitLayerEnabled(TransitMapLayer.LIVE_VEHICLES, true)
        }
        map?.let { kiteMap?.loadTransitVehicles(it) }
    }

    /** Clear/Back: restores prior layers, user filters, and camera exactly as snapshotted. */
    fun clearVehicleLineFilter() {
        vehicleLineFilter = null
        val snap = vehicleLineFilterSnapshot ?: return
        vehicleLineFilterSnapshot = null
        applyTransitPanel(
            TransitLayerPanelState(snap.enabledLayers, snap.editTarget, snap.panelOpen),
        )
        settings.transitFilterModes = snap.linesModes
        settings.transitVehicleModes = snap.vehicleModes
        settings.transitStopModes = snap.stopModes
        snap.camera?.let { cam ->
            map?.let { m ->
                MapCam.animate(
                    m,
                    CameraPosition.Builder(m.cameraPosition)
                        .target(LatLng(cam.lat, cam.lng)).zoom(cam.zoom).build(),
                    ms = 350,
                )
            }
        }
    }

    /** C3: a vehicle-source switch invalidates in-flight answers and reloads at once. */
    fun onTransitVehicleSourceChanged() {
        kiteMap?.reloadTransitVehiclesForSource()
    }

    /** Honest chip status from already-loaded vehicles only — never a whole-city fetch. */
    fun vehicleLineFilterStatus(): VehicleLineFilterStatus {
        val filter = vehicleLineFilter ?: return VehicleLineFilterStatus.NONE_REPORTED
        val all = kiteMap?.transitVehicles.orEmpty()
        val matched = VehicleLineFilterPolicy.filter(all, filter)
        val bounds = map?.visibleBounds?.let {
            SignalBounds(it.latitudeSouth, it.longitudeWest, it.latitudeNorth, it.longitudeEast)
        }
        val visible = if (bounds == null) matched.size else matched.count { bounds.contains(it.location) }
        return VehicleLineFilterPolicy.status(visible, matched.size)
    }
    var tab by mutableStateOf(AppTab.MAP)
    /** Live Waze reports in view, for the "Live from Waze" chip; null until Waze answers. */
    var wazeLiveCount by mutableStateOf<Int?>(null)
    /** The police risk around you (0 to 100), for the chip on the map. */
    var areaRisk by mutableStateOf<Int?>(null)
    /** A Waze report tapped on the map, shown in a small card. */
    private var wazeInfoState by mutableStateOf<WazeAlert?>(null)
    var wazeInfo: WazeAlert?
        get() = wazeInfoState
        set(value) {
            // G20: a simulated drive must never open or act on a live incident report.
            if (value != null && incidentReportingBlocked) return
            wazeInfoState = value
        }
    /** A POI or long-pressed point picked during navigation; null = no compact stop context. */
    var navPlace by mutableStateOf<NavPlaceSelection?>(null); private set
    private var navPlaceToken = 0
    var surveillanceInfo by mutableStateOf<SurveillanceCamera?>(null)
    /** The live camera whose photo is open (tapped on the map or in a route's camera row). */
    var liveCam by mutableStateOf<LiveCam?>(null)
    /** The route's cameras in order, when the open one was picked from the route's row (for next/previous). */
    var liveCamRoute by mutableStateOf<List<LiveCam>>(emptyList())
    /** The "Add stop" search sheet. */
    var addingStop by mutableStateOf(false)
    /** Stage F: the open StopPicker is choosing an itinerary visit / a replacement destination. */
    var itineraryPickingStop by mutableStateOf(false)
    var itineraryPickingDestination by mutableStateOf(false)
    var picking by mutableStateOf<PickKind?>(null)
    var showSteps by mutableStateOf(false)
    /** "Start" on a place: begin the drive as soon as its route arrives. */
    var autoStart by mutableStateOf(false)
    /** A drive that was under way when the app last closed, offered again on the home map. */
    var resumeOffer by mutableStateOf<SavedTrip?>(null)
    private var tripSavedAt = 0L
    /** Bumped when the map should redraw overlays that don't come from a state value. */
    var mapTick by mutableIntStateOf(0)
    /** Which way the map faces, for the compass button. */
    var mapHeading by mutableStateOf(0.0)
    /**
     * The browse map's 3D, 2D or north-up button. North up is the map as it always was; 3D and 2D
     * follow you round like the driving map, without a route. Starts north up each time Kite opens.
     */
    var browseLook by mutableStateOf(MapLook.NORTH)
    /** Whether the browse map is following you in 3D or 2D; dragging the map stops it. */
    var browseFollowing by mutableStateOf(false)
    /** Street View opened from a place. */
    var streetView by mutableStateOf<StreetViewRequest?>(null)
    /** The driving view with no route, switched to by itself when you set off (null when not driving). */
    var cruise by mutableStateOf<Cruise?>(null)
    /** When fast driving with no route began, for switching to the driving view after a few seconds. */
    private var movingSince: Long? = null
    /** Closed with the ✕: stays closed until the car next stops for a while. */
    private var cruiseClosed = false
    private var cruiseClosedStill: Long? = null

    var map: MapHandle? = null
        set(v) {
            val changed = field !== v
            // A new renderer instance owns the camera now; an old async fit must not animate it.
            if (changed) {
                fitGeneration++
                cameraIntents.invalidate()
            }
            field = v
            glide.map = v
            // A request made before layout or before a renderer switch survives and is applied once
            // a real map and a fresh fix exist. It never waits for the next unrelated GPS tick.
            if (changed && v != null) tryApplyPendingRecenter()
        }
    /** The map's own drawing, once the map screen has made it. */
    var kiteMap: KiteMap? = null

    /** A PNG of the map as it is on screen, for "Share diagnostics". */
    suspend fun mapPicture(): ByteArray? = kiteMap?.picture()
    /** The map view's size in dp, for framing. */
    var mapWidthDp = 400f
    var mapHeightDp = 800f
    /** Actual measured map pixels: a non-zero native/compose view is a real layout, not a default. */
    private var mapLayoutWidth = 0
    private var mapLayoutHeight = 0
    val mapLaidOut: Boolean get() = mapLayoutWidth > 1 && mapLayoutHeight > 1
    /** Actual navigation sheet height (including the bottom safe area), written by NavigationOverlay. */
    var navPanelHeightDp by mutableStateOf(96f)

    /** Measured height of the Waze-info toast while it is up; lifts guidance controls clear of it. */
    var wazeInfoCardHeightDp by mutableStateOf(0f)
    /** Actual measured top banner height (including the status bar), for preview camera padding. */
    var navHeaderHeightDp by mutableStateOf(240f)
    /** Measured top map card and bottom planning sheet, for a full-route fit that uses free map. */
    var directionsTopInsetDp by mutableStateOf(140f)
    var directionsBottomInsetDp by mutableStateOf(300f)
    /** Target height when the sheet is collapsed to PEEK (content + bottom safe area). */
    var directionsPeekInsetDp by mutableStateOf(260f)
    /** One explicit whole-route fit waiting for a real layout. */
    private var pendingRouteFit = false
    private var pendingRouteFitExplicit = false
    /** Identity of the last route/variant camera request; a new selection invalidates the old one. */
    private val routeFrameRequest = RouteFrameRequest()
    /** Generation of the last camera fit; an older async fit must not move the map. */
    private var fitGeneration = 0
    /** Explicit owner/ticket for camera intents beyond the renderer's own animation. */
    private val cameraIntents = CameraIntentGate()
    /** The alternatives planning overview owns the camera until the panel closes. */
    private var alternativesOverview = false
    /** One explicit tap may fit even if the user had panned an earlier planning view. */
    private var alternativesFitAllowed = false
    private var itineraryFitAllowed = false
    /** Moves the nav arrow and camera every frame between GPS fixes. */
    val glide = NavGlide()
    /** Stage D adaptive follow zoom (hysteresis bands); advanced only while follow owns the camera. */
    private val driveCameraPolicy = DriveCameraPolicy()
    private val routeRequests = LatestRequest()
    private val networkDedupe = InFlightDeduplicator()
    private var transitRequest = 0
    private var transitLoadedAt = 0L
    private var searchTask: Job? = null
    private val searchRequests = LatestRequest()

    private fun workState(): WorkState = when {
        nav != null -> WorkState.ACTIVE_GUIDANCE
        appVisible -> WorkState.FOREGROUND_BROWSE
        else -> WorkState.OFFSCREEN_OR_BACKGROUND
    }

    private fun workBudget(): WorkBudget = WorkBudgetPolicy.forState(workState())

    /** I4: launch timing + deferred nonessential startup queue. */
    val coldStart = ColdStartScheduler()
    val coldStartSnapshot: ColdStartSnapshot get() = coldStart.snapshot()

    /** Called once by KiteScreen after the first usable map/search frame composes. */
    fun onFirstUsableFrame() {
        coldStart.markFirstUsableFrame()
        coldStart.runDeferred()
    }

    init {
        AppLanguageChoice.language = AppSettings.appLanguage
        // G1: no navigation is running at construction, so any Live Activity left behind
        // by a crash/force-quit is an orphan — end it immediately on (re)launch.
        DriveSession.stop()
        // G3: same orphan cleanup for the watch relay (never touches phone guidance).
        // Register the state listener and probe activation at launch so Diagnostics and
        // reconnect-flush work even before the first drive.
        CompanionSession.setWatchStateListener { connection -> onWatchConnectionChanged(connection) }
        // I4: watch activation, orphan cleanup and offline disk reconciliation are deferred until
        // the first usable map/search frame; none of them run inside AppModel.init.
        coldStart.defer("companion-watch-start") { CompanionSession.startWatch() }
        coldStart.defer("companion-watch-orphans") { CompanionSession.cleanupWatchOrphans() }
        coldStart.defer("offline-region-recovery") {
            val current = settings.offlineRegions
            scope.launch(Dispatchers.IO) {
                val recovered = OfflineRegionStore.recoverInterrupted(current)
                if (recovered != current) withContext(Dispatchers.Main) {
                    settings.offlineRegions = recovered
                    mapTick++
                }
            }
        }
        location.onUpdate = { locationChanged(it) }
        // Kite.start() may already have seeded a cached fix before this model existed. Publish a
        // genuinely current one through the same path as a live fix; an old cache must not start
        // the drive view or a stale camera. The map itself still reads LocationService.last.
        location.last?.let { if (it.usableForRoute && it.ageMs <= 10_000L) locationChanged(it) }
        // I6/H5: a drive cut short may be offered again only when its persisted state is valid and
        // fresh, never in private mode; invalid/expired/ended/simulated state is discarded atomically.
        if (settings.privateMode) {
            settings.trip = null
            resumeOffer = null
        } else settings.trip?.let { t ->
            val candidate = TripRecoveryCandidate(
                destinationName = t.destination.name,
                destinationLat = t.destination.location.lat,
                destinationLng = t.destination.location.lng,
                stops = t.stops.map { it.location.lat to it.location.lng },
                mode = t.mode,
                atMillis = t.atMillis,
                nowMillis = nowMillis(),
            )
            val decision = TripRecoveryPolicy.decide(candidate)
            if (!DemoScript.active && decision == TripRecoveryDecision.OFFER_RESUME) resumeOffer = t
            else settings.trip = null
        }
    }

    /** "Carry on": the same place, stops and way of travelling, started as soon as the route arrives. */
    fun resumeTrip() {
        val t = resumeOffer ?: return
        // Clear the offer and persisted trip before any work: double-taps are idempotent.
        resumeOffer = null
        settings.trip = null
        Voice.stop()
        DriveSession.stop()
        networkDedupe.clear()
        searchTask?.cancel(); searchTask = null
        suggestTask?.cancel()
        previewFlowJob?.cancel(); previewFlowJob = null
        flowUpdate?.cancel(); flowUpdate = null
        pendingPlanJob?.cancel(); pendingPlanJob = null
        selected = null
        results = emptyList()
        resultsCategoryKey = null
        directions = DirectionsState(destination = t.destination, mode = TravelMode.entries.firstOrNull { it.raw == t.mode } ?: TravelMode.DRIVE,
            stops = t.stops)
        detent = SheetDetent.PEEK
        autoStart = true
        loadAllModes()
    }

    fun dismissResume() {
        resumeOffer = null
        settings.trip = null
    }

    private fun rememberTrip(n: Navigator) {
        // G20/I6/H5: simulated drives and private mode never persist resumable real trips.
        if (!TripRecoveryPolicy.shouldSave(simulation.active)) return
        if (!PrivateModePolicy.allowsTripPersistence(settings.privateMode, simulation.active)) return
        tripSavedAt = nowMillis()
        settings.trip = SavedTrip(n.destination, n.stops, n.route.mode.raw, tripSavedAt)
    }

    fun edit(f: (DirectionsState) -> DirectionsState) { directions?.let { directions = f(it) } }

    val userLatLng: LatLng? get() = location.last?.coord

    /**
     * The current position as a route origin. A last-known cache may still be drawn, but a route
     * must not start from somewhere the user has already left.
     */
    val userLatLngForRoute: LatLng? get() = location.last?.takeIf { it.freshForRoute }?.coord

    /** One automatic first-fix centre, until a real map gesture says the user owns the camera. */
    var firstFixCenterAllowed = true
        private set

    // Search

    val visibleResults: List<Place>
        get() {
            var r = results
            if (openNowOnly) r = r.filter { it.openNow == true }
            if (rating4Only) r = r.filter { (it.rating ?: 0.0) >= 4 }
            val sorted = when (sort) {
                SortMode.RELEVANCE -> r
                SortMode.DISTANCE -> r.sortedBy { it.distanceMeters ?: Double.MAX_VALUE }
                SortMode.RATING -> r.sortedByDescending { it.rating ?: 0.0 }
            }
            // Stage I CP2: fuel results use the shared fuel ordering (unknowns last).
            if (sorted.any { FuelStationClassifier.isFuelStation(it, resultsCategoryKey) }) {
                val rows = sorted.map { p ->
                    FuelPresentationRow(place = p, quote = fuelByPlaceId[p.id], distanceMeters = p.distanceMeters)
                }
                val target = fuelByPlaceId.values.firstOrNull()?.prices?.firstOrNull()?.currencyCode ?: "EUR"
                return FuelPresentation.sortRows(
                    rows, fuelSortMode, settings.fuelGrade, target, emptyList(), nowMillis(), ::fuelTtl,
                ).map { it.place }
            }
            return sorted
        }

    val viewport: Pair<LatLng, Double?>
        get() {
            val m = map ?: return Pair(userLatLng ?: LatLng(51.5074, -0.1278), null)
            val c = m.cameraPosition.target
            val b = m.visibleBounds ?: return Pair(c, null)
            val span = LatLng(b.latitudeSouth, b.longitudeWest).distanceTo(LatLng(b.latitudeNorth, b.longitudeEast)) / 1.4
            return Pair(c, if (span.isFinite() && span > 0) span else null)
        }

    fun search(text: String? = null, title: String? = null, categoryKey: String? = null) {
        val q = (text ?: query).trim()
        if (q.isEmpty()) return
        if (title == null && MapLinks.looksLikeLink(q)) { openLink(q); return }
        // I2 review: compute the dedupe key BEFORE cancelling/invalidating the active request or
        // setting searching=true, so an identical double-tap lets the running request finish.
        val vp = viewport
        val dedupeKey = "search:$q:${fmt("%.4f", vp.first.lat)},${fmt("%.4f", vp.first.lng)}:${vp.second?.toInt() ?: -1}"
        if (networkDedupe.isInFlight(dedupeKey)) {
            PerformanceProfiler.recordNetworkDeduplicated()
            return
        }
        if (!networkDedupe.tryStart(dedupeKey)) return
        query = title ?: q
        confirmedQuery = q
        val resultCategory = categoryKey?.takeIf { it in PoiCategory.keys }
        searchHere = false
        settings.addRecent(title ?: q)
        searchTask?.cancel()
        val request = searchRequests.begin()
        clearSuggestionState()
        selected = null
        directions = null
        searching = true
        notice = null
        openNowOnly = false
        rating4Only = false
        sort = SortMode.RELEVANCE
        resultsScrollIndex = 0
        resultsScrollOffset = 0
        searchAnchor = vp.first
        searchAnchorSpan = vp.second
        val useGoogle = !settings.noGoogle
        val user = userLatLng
        searchTask = scope.launch {
            try {
            val r = PlaceSearch.search(q, vp.first, vp.second, useGoogle)
            // Cleared, replaced or cancelled while it was loading: leave the screen to the newer one.
            ensureActive()
            if (!searchRequests.isCurrent(request)) return@launch
            var places = r.places
            if (user != null) places = places.map { it.copy(distanceMeters = user.distanceTo(it.location)) }
            searching = false
            resultsTitle = title ?: q
            results = places
            resultsCategoryKey = resultCategory
            // Stage I CP2: targeted fuel enrichment only (fuel query / gas-station results);
            // empty or non-fuel searches clear stale bubbles from the previous surface.
            if (places.isEmpty() || !isFuelSearch(places, q)) clearFuelLabels()
            maybeEnrichFuelResults(places, q)
            if (places.isEmpty()) {
                notice = Connectivity.explain(uiText(
                    "V tomto okolí nic nenalezeno pro „$q“. Zkuste jiné slovo nebo posuňte mapu.",
                    "No results for \"$q\" here. Try another word, or move the map.",
                ))
            } else if (r.googleError != null && useGoogle) {
                notice = uiText(
                    "Google neodpověděl, takže tyto výsledky jsou z OpenStreetMap.",
                    "Google didn't answer, so these results are from OpenStreetMap.",
                )
            }
            if (places.size == 1) select(places[0]) else {
                detent = SheetDetent.HALF
                frame(nearbyToFrame(places, vp.first, vp.second))
            }
            } finally {
                networkDedupe.finish(dedupeKey)
            }
        }
    }

    /**
     * The results worth fitting on screen: the ones around here, not a chain's shops all over the country
     * (both phones the same: "Tesco" shows the nearby ones, not Oxford to Brighton). Always at least the closest three.
     */
    private fun nearbyToFrame(places: List<Place>, center: LatLng, span: Double?): List<LatLng> {
        val reach = maxOf((span ?: 5_000.0) * 1.5, 5_000.0)
        val byDistance = places.sortedBy { it.location.distanceTo(center) }
        val near = byDistance.filter { it.location.distanceTo(center) <= reach }
        return (if (near.size >= 3) near else byDistance.take(3)).map { it.location }
    }

    fun typed(text: String) {
        suggestTask?.cancel()
        voiceIssue = null
        val q = text.trim()
        // The gate is bound to this exact input: a reply for a different or cleared query is
        // rejected even if it was already in flight (C1 stale-response protection).
        val request = suggestGate.begin(q)
        suggestionsQuery = SearchText.fold(q)
        if (q.length < 2 || MapLinks.looksLikeLink(q)) {
            suggestions = SuggestParser.Result()
            mergedSuggestions = emptyList()
            return
        }
        // Saved, recent and category rows answer immediately; provider rows join when accepted.
        mergedSuggestions = merged(q, emptyList(), emptyList())
        val vp = viewport
        val useGoogle = !settings.noGoogle
        val user = userLatLng
        suggestTask = scope.launch {
            delay(250)
            var places = emptyList<Place>()
            var queries = emptyList<String>()
            if (useGoogle) {
                runCatching { GoogleClient.shared.suggest(q, vp.first, vp.second ?: 20_000.0) }.getOrNull()?.let {
                    places = it.places; queries = it.queries
                }
            }
            if (places.isEmpty() && queries.isEmpty()) Postcodes.lookup(q)?.let { places = listOf(it) }
            if (places.isEmpty() && queries.isEmpty()) places = runCatching { Photon.search(q, vp.first, 8) }.getOrDefault(emptyList())
            ensureActive()
            if (!suggestGate.accepts(request, q)) return@launch
            places = PlaceSearch.nearFirst(places, vp.first)
            // The same place listed more than once (a station and its stops, say): keep the first.
            places = places.fold(mutableListOf<Place>()) { out, p ->
                if (out.none { it.name.equals(p.name, ignoreCase = true) && it.location.distanceTo(p.location) < 500 }) out.add(p); out
            }
            if (user != null) places = places.map { it.copy(distanceMeters = user.distanceTo(it.location)) }
            val was = suggestions
            suggestions = SuggestParser.Result(
                SuggestParser.steady(places, was.places) { it.id },
                SuggestParser.steady(queries, was.queries) { it },
            )
            mergedSuggestions = merged(q, places, queries)
        }
    }

    /** C1 ranking input: everything local plus whatever the provider answered for [q]. */
    private fun merged(q: String, remotePlaces: List<Place>, remoteQueries: List<String>): List<SearchSuggestion> =
        SearchSuggestions.merge(
            SearchSuggestions.Inputs(
                query = q,
                near = userLatLng ?: viewport.first,
                favorites = settings.saved,
                historyPlaces = settings.recentPlaces,
                historyQueries = settings.recents,
                categories = Category.all.map {
                    CategorySuggestion(it.label, it.query, PoiCategory.committedKey(it.query, it.label))
                },
                remotePlaces = remotePlaces,
                remoteQueries = remoteQueries,
                limit = 10,
            ),
        )

    /** The current suggestions, but only while they still belong to the text in the field. */
    val shownMergedSuggestions: List<SearchSuggestion>
        get() = if (suggestionsQuery.isNotEmpty() && suggestionsQuery == SearchText.fold(query)) mergedSuggestions else emptyList()

    /** Cancels any in-flight suggestion and forgets what it would have shown. */
    private fun clearSuggestionState() {
        suggestTask?.cancel()
        suggestTask = null
        suggestGate.cancel()
        suggestions = SuggestParser.Result()
        suggestionsQuery = ""
        mergedSuggestions = emptyList()
    }

    /** G14: Home Screen widget deep links (kite://widget/...) route into the same actions. */
    private fun handleWidgetTarget(target: WidgetDeepLinks.Target) {
        when (target) {
            WidgetDeepLinks.Target.Home -> perform(LaunchKind.HOME)
            WidgetDeepLinks.Target.Work -> perform(LaunchKind.WORK)
            WidgetDeepLinks.Target.Car -> perform(LaunchKind.CAR)
            // G5 review: widget shortcuts ride the same cold-start queue as Siri.
            WidgetDeepLinks.Target.Favorites -> perform(LaunchKind.FAVORITES)
            WidgetDeepLinks.Target.Departures -> perform(LaunchKind.DEPARTURES)
            is WidgetDeepLinks.Target.Saved -> {
                val place = settings.saved.firstOrNull { it.id == target.id }
                    ?: settings.recentPlaces.firstOrNull { it.id == target.id }
                if (place != null) {
                    select(place)
                } else {
                    notice = if (AppLanguageChoice.language == AppLanguage.CS) {
                        "Uložené místo nebylo nalezeno."
                    } else {
                        "Saved place not found."
                    }
                    mapTick++
                }
            }
            is WidgetDeepLinks.Target.Stop -> {
                val provider = TransitProvider.entries.firstOrNull { it.key == target.provider }
                val me = userLatLng
                if (provider != null && me != null) {
                    openTransitStopPlace(
                        TransitStopPlace(provider, target.id, target.id, target.id, me),
                    )
                } else {
                    notice = if (AppLanguageChoice.language == AppLanguage.CS) {
                        "Zastávku teď nelze otevřít."
                    } else {
                        "That stop can't be opened right now."
                    }
                    mapTick++
                }
            }
        }
    }

    /** A pasted Google Maps, Waze or Apple Maps link (or coordinates): show the spot it points at. */
    fun openLink(text: String) {
        WidgetDeepLinks.parse(text)?.let { target ->
            handleWidgetTarget(target)
            return
        }
        searchTask?.cancel()
        suggestTask?.cancel()
        searchRequests.cancel()
        clearSuggestionState()
        cancelSearchHere()
        selected = null
        directions = null
        results = emptyList()
        resultsCategoryKey = null
        notice = null
        voiceIssue = null
        searching = true
        query = "Opening link…"
        searchTask = scope.launch {
            val target = runCatching { MapLinks.resolve(text) }.getOrNull()
            searching = false
            when (target) {
                is MapLinks.Target.Spot -> if (target.name != null) {
                    query = target.name!!
                    resolve(Place(id = "link:${target.at.lat},${target.at.lng}", name = target.name!!, location = target.at, source = "osm"))
                } else {
                    // Keep where it is in the box, not an empty "Where to?" as if nothing was found.
                    query = fmt("%.5f, %.5f", target.at.lat, target.at.lng)
                    dropPin(target.at, "Shared location")
                }
                is MapLinks.Target.Search -> {
                    target.near?.let { n -> map?.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(n.lat, n.lng), 14.0)) }
                    search(target.text)
                }
                null -> {
                    query = ""
                    notice = Connectivity.explain(uiText(
                        "V tomto odkazu se nepodařilo najít místo.",
                        "Couldn't find a location in that link.",
                    ))
                }
            }
        }
    }

    /** A place picked from the suggestions: show it now, then fill in its details from Google. */
    fun openSuggestion(place: Place) {
        suggestTask?.cancel()
        searchTask?.cancel()
        searchRequests.cancel()
        clearSuggestionState()
        cancelSearchHere()
        searching = false
        notice = null
        voiceIssue = null
        settings.addRecent(place.name)
        query = place.name
        confirmedQuery = place.name
        results = emptyList()
        resultsCategoryKey = null
        directions = null
        resolve(place)
    }

    fun clearSearch() {
        searchTask?.cancel()
        searchRequests.cancel()
        clearSuggestionState()
        cancelSearchHere()
        clearFuelLabels()
        query = ""
        results = emptyList()
        resultsTitle = ""
        resultsCategoryKey = null
        resultsScrollIndex = 0
        resultsScrollOffset = 0
        selected = null
        searching = false
        notice = null
        shareNotice = null
        placeSheetFraction = 0f
        voiceIssue = null
    }

    private fun cancelSearchHere() {
        searchHereJob?.cancel()
        searchHereJob = null
        searchHere = false
        searchAnchor = null
        searchAnchorSpan = null
        confirmedQuery = ""
    }

    /**
     * Re-run the confirmed query for the map's current viewport. The old anchor is never reused,
     * so the map stays where the user moved it instead of jumping back to the previous area.
     */
    fun searchHereNow() {
        if (!searchHere || searching) return
        val q = confirmedQuery.ifBlank { query }.trim()
        if (q.isEmpty()) return
        searchHere = false
        search(q, resultsTitle.ifBlank { query }, categoryKey = resultsCategoryKey)
    }

    /** The home sheet's "Search this area": use the confirmed query, or open the search field. */
    fun searchCurrentArea() {
        val q = confirmedQuery.ifBlank { query }.trim()
        if (q.isEmpty()) { searchFocused = true; return }
        search(q, resultsTitle.ifBlank { q }, categoryKey = resultsCategoryKey)
    }

    private fun updateSearchHere() {
        val anchor = searchAnchor
        if (anchor == null || results.isEmpty() || confirmedQuery.isBlank() ||
            nav != null || directions != null || searching) {
            searchHere = false
            return
        }
        val vp = viewport
        searchHere = SearchViewport.shouldOffer(anchor, searchAnchorSpan, vp.first, vp.second)
    }

    private fun scheduleSearchHereCheck() {
        if (searchAnchor == null) return
        searchHereJob?.cancel()
        searchHereJob = scope.launch {
            delay(450)
            updateSearchHere()
        }
    }

    fun select(place: Place, focus: Boolean = true) {
        dismissCorridorChoices()
        cancelPendingRecenter()
        shareNotice = null
        var p = place
        settings.addRecentPlace(place)
        if (p.distanceMeters == null) userLatLng?.let { p = p.copy(distanceMeters = it.distanceTo(p.location)) }
        selected = p
        detent = SheetDetent.HALF
        if (!focus) return
        val m = map ?: return
        browseFollowing = false
        browseLook = MapLook.NORTH
        val zoom = max(MapCam.zoomFor(900.0, p.location.lat, mapWidthDp), min(m.cameraPosition.zoom, 18.0).let { if (it > 16) it else 0.0 })
        MapCam.animate(m, CameraPosition.Builder().target(p.location).zoom(zoom).tilt(0.0).bearing(0.0).build(),
            padding = intArrayOf(0, 120, 0, (mapHeightDp * 0.45f).toInt()), ms = 600)
    }

    fun closePlace() {
        selected?.id?.let { clearStopBoardState(it) }
        selected = null
        if (results.isNotEmpty()) detent = SheetDetent.HALF
        // Back on the plain map: an empty box, so it doesn't look like a search is still on.
        else if (directions == null) { query = ""; resultsTitle = ""; resultsCategoryKey = null }
    }

    /** A tap on a place the basemap draws: look it up on Google by name at that spot. */
    fun resolveTapped(name: String, point: LatLng) {
        resolve(Place(id = "tap:${point.lat},${point.lng}", name = name, location = point, source = "osm"))
    }

    /** Show [placeholder] right away, then swap in Google's full place found at the same spot. */
    private fun resolve(placeholder0: Place) {
        val point = placeholder0.location
        val placeholder = placeholder0.copy(distanceMeters = userLatLng?.distanceTo(point))
        select(placeholder, focus = !placeholder.id.startsWith("tap:"))
        if (settings.noGoogle) return
        val q = listOfNotNull(placeholder.name, placeholder.address).joinToString(" ")
        val pid = placeholder.id
        scope.launch {
            val found = runCatching { GoogleClient.shared.search(q, point, 1_000.0, pages = 1) }.getOrDefault(emptyList())
            if (selected?.id != pid) return@launch
            // The same place by name too, not just the nearest: a café next door mustn't take its place.
            val best = found.filter { it.location.distanceTo(point) < 150 && similarNames(it.name, placeholder.name) }
                .minByOrNull { it.location.distanceTo(point) } ?: return@launch
            var b = best
            if (pid.startsWith("tap:")) b = b.copy(location = point)
            b = b.copy(distanceMeters = userLatLng?.distanceTo(b.location))
            selected = b
            settings.addRecentPlace(b)
        }
    }

    /**
     * A saved place: its "Open · Closes 10 pm" was true the day it was saved, not now. Show it
     * without that, then fill in today's from Google (left out with no internet).
     */
    fun openSaved(saved: Place) {
        val p = saved.copy(statusText = null, openNow = null)
        select(p)
        if (settings.noGoogle || p.isTransitStopSheet) return
        val q = listOfNotNull(p.name, p.address).joinToString(" ")
        scope.launch {
            val found = runCatching { GoogleClient.shared.search(q, p.location, 1_000.0, pages = 1) }.getOrDefault(emptyList())
            val fresh = found.firstOrNull { it.location.distanceTo(p.location) < 150 && similarNames(it.name, p.name) } ?: return@launch
            if (selected?.id == p.id) selected = selected?.copy(statusText = fresh.statusText, openNow = fresh.openNow,
                hours = fresh.hours, permanentlyClosed = fresh.permanentlyClosed)
        }
    }

    /** "Costa" and "Costa Coffee", "St Mary's Church" and "St. Mary's": every word of one name is in the other. */
    private fun similarNames(a: String, b: String): Boolean {
        fun words(s: String) = foldAccents(s.lowercase()).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        val x = words(a); val y = words(b)
        if (x.isEmpty() || y.isEmpty()) return false
        // Whole words, so "Costa" isn't "Costas" and "Royal Hotel" isn't "Royal Cafe".
        return y.containsAll(x) || x.containsAll(y)
    }

    // My places

    /** G15 cold-start queue: shortcuts fired before the map is ready run exactly once. */
    private val siriQueue = SiriLaunchQueue()

    /** A home-screen shortcut: directions home or to work, or back to the car. */
    fun perform(kind: LaunchKind) {
        val command = SiriShortcutPolicy.fromKindName(kind.name) ?: return
        if (map != null) siriQueue.markReady()?.let { executePerform(it) }
        siriQueue.enqueue(command)?.let { executePerform(it) }
    }

    private fun flushPendingMapCommands() {
        siriQueue.markReady()?.let { executePerform(it) }
    }

    /** Both map engines report their style/map ready; flush the cold-start Siri/widget queue once. */
    fun onMapReady() {
        flushPendingMapCommands()
    }

    private fun executePerform(command: SiriCommand) {
        if (command == SiriCommand.FAVORITES) {
            tab = AppTab.SAVED
            mapTick++
            return
        }
        if (command == SiriCommand.DEPARTURES) {
            openNearbyDepartures()
            return
        }
        scope.launch {
            repeat(20) { if (userLatLng == null) delay(250) }
            val target = when (command) {
                SiriCommand.HOME -> settings.home
                SiriCommand.WORK -> settings.work
                SiriCommand.CAR -> settings.parking
                SiriCommand.FAVORITES, SiriCommand.DEPARTURES -> null
            }
            if (target == null) {
                val czech = AppLanguageChoice.language == AppLanguage.CS
                if (nav != null) {
                    // Mid-drive: localized voice alert, guidance keeps running.
                    SiriShortcutPolicy.missingMessage(command, czech, midDrive = true)?.let { nav?.say(it) }
                } else if (command == SiriCommand.CAR) {
                    notice = SiriShortcutPolicy.missingMessage(command, czech, midDrive = false)
                } else {
                    picking = if (command == SiriCommand.HOME) PickKind.HOME else PickKind.WORK
                    notice = SiriShortcutPolicy.missingNotice(command, czech)
                }
                return@launch
            }
            // Only now that there's somewhere to go does the current drive end.
            if (nav != null) endNavigation()
            openDirections(target)
            if (command == SiriCommand.CAR) edit { it.copy(mode = TravelMode.WALK) }
        }
    }

    /** G15: nearest transit stop board near the rider (honest empty state, never invented). */
    fun openNearbyDepartures() {
        val cached = kiteMap?.transitStops?.firstOrNull() ?: kiteMap?.transitLineStops?.firstOrNull()
        if (cached != null) {
            openTransitStopPlace(cached)
            return
        }
        val me = userLatLng
        if (me == null) {
            notice = if (AppLanguageChoice.language == AppLanguage.CS) {
                "Nejprve otevřete mapu u zastávky."
            } else {
                "Open the map near a stop first."
            }
            mapTick++
            return
        }
        scope.launch {
            val dLat = 300.0 / 111_320.0
            val dLng = 300.0 / (111_320.0 * kotlin.math.cos(me.lat * kotlin.math.PI / 180.0))
            val stops = runCatching {
                Transitous.stops(me.lat - dLat, me.lng - dLng, me.lat + dLat, me.lng + dLng, limit = 5)
            }.getOrNull().orEmpty()
            val nearest = stops.minByOrNull { it.location.distanceTo(me) }
            if (nearest != null) {
                openTransitStopPlace(nearest)
            } else {
                notice = if (AppLanguageChoice.language == AppLanguage.CS) {
                    "V okolí 300 m není žádná zastávka."
                } else {
                    "No transit stop within 300 m."
                }
                mapTick++
            }
        }
    }

    /** Home, work, the parked car or a saved place, by id, for a tap on its map icon. */
    fun myPlace(id: String): Place? =
        listOfNotNull(settings.home, settings.work, settings.parking).firstOrNull { it.id == id } ?: settings.saved.firstOrNull { it.id == id }

    fun setHome(p: Place?) {
        settings.home = p?.copy(distanceMeters = null)
        if (p != null) notice = uiText("Uloženo jako domov.", "Saved as your home.")
    }

    fun setWork(p: Place?) {
        settings.work = p?.copy(distanceMeters = null)
        if (p != null) notice = uiText("Uloženo jako práce.", "Saved as your work.")
    }

    /** Remember where the car is: here, now, with the street name when one is found. */
    fun saveParking(context: ParkingSaveContext = ParkingSaveContext.EXPLICIT_USER) {
        // G20 isolation: simulated arrival never saves/offers a parking spot.
        if (SimulationIsolationPolicy.blocksParkingSave(simulation.active)) {
            notice = if (AppLanguageChoice.language == AppLanguage.CS) {
                "Během simulace se parkování neukládá."
            } else {
                "Parking isn't saved while simulating."
            }
            return
        }
        val me = userLatLngForRoute ?: run {
            notice = if (location.denied) uiText(
                "Poloha je pro Kite vypnutá. Zapněte ji v Nastavení, aby se uložilo místo parkování.",
                "Location is off for Kite. Turn it on in Settings to save where you parked.",
            ) else uiText(
                "Ještě hledám vaši polohu. Zkuste to za chvíli znovu.",
                "Still finding your location. Try again in a moment.",
            )
            return
        }
        // D9: a brief intermediate stop must never overwrite a saved car parked elsewhere.
        // While guidance is running with stops still ahead, any non-arrival save is treated
        // as that brief stop (ArrivedCard's FINAL_ARRIVAL remains the confirmed exception).
        val activeNav = nav
        val effectiveContext = when {
            context == ParkingSaveContext.FINAL_ARRIVAL -> ParkingSaveContext.FINAL_ARRIVAL
            activeNav != null && !activeNav.arrived && activeNav.stops.isNotEmpty() -> ParkingSaveContext.INTERMEDIATE_STOP
            else -> context
        }
        if (!ArrivalOffers.maySaveParking(effectiveContext, settings.parking, me)) {
            notice = if (AppLanguageChoice.language == AppLanguage.CS) {
                "Uložené místo auta zůstává — tato zastávka ho nezměnila."
            } else {
                "Your saved car spot is kept — this stop didn't move it."
            }
            return
        }
        val p = Place(id = "parking:${nowMillis() / 1000}", name = "Parked car", location = me, source = "osm",
            category = "Parked at ${Fmt.time(nowMillis())}")
        settings.parking = p
        notice = uiText(
            "Parkování uloženo. Klepněte na tlačítko P a najděte své auto.",
            "Parking spot saved. Tap the P button to find your car.",
        )
        scope.launch {
            val found = Photon.reverse(me) ?: return@launch
            if (settings.parking?.id != p.id) return@launch
            settings.parking = settings.parking?.copy(address = listOfNotNull(found.name, found.address).joinToString(", "))
        }
    }

    fun clearParking() {
        if (selected?.id == settings.parking?.id) selected = null
        if (notice?.startsWith("Parking spot saved") == true || notice?.startsWith("Parkování") == true) notice = null
        // G10/G11: clearing the spot also cancels the timer + pending notification.
        cancelParkingTimer()
        settings.parking = null
        settings.parkingNote = ""
        mapTick++
    }

    /** G10: edit the parking note (level/zone/bay) and optionally rename the spot. */
    fun updateParkingNote(note: String, rename: String? = null) {
        settings.parkingNote = note
        if (!rename.isNullOrBlank()) {
            settings.parking = settings.parking?.copy(name = rename.trim())
        }
        settings.parkingTimer?.let { timer ->
            val updated = timer.copy(note = note)
            settings.parkingTimer = updated
            ParkingReminder.schedule(updated) { status ->
                // A late callback from a cancelled/replaced timer must never mutate the newer one.
                if (settings.parkingTimer?.createdAtMillis == updated.createdAtMillis) {
                    settings.parkingTimer = settings.parkingTimer?.copy(notificationStatus = status)
                    mapTick++
                }
            }
        }
        mapTick++
    }

    /** G10: one-tap walking directions back to the parked car (same path as FindMyCarIntent). */
    fun directionsToParkedCar() = perform(LaunchKind.CAR)

    /** G11: set/replace the parking timer (permission requested only now, by the bridge). */
    fun setParkingTimer(durationMinutes: Int) {
        val state = ParkingTimerPolicy.create(
            nowMillis = nowMillis(),
            durationMinutes = durationMinutes,
            note = settings.parkingNote,
        )
        settings.parkingTimer = state
        ParkingReminder.schedule(state) { status ->
            if (settings.parkingTimer?.createdAtMillis == state.createdAtMillis) {
                settings.parkingTimer = settings.parkingTimer?.copy(notificationStatus = status)
                mapTick++
            }
        }
        mapTick++
    }

    fun cancelParkingTimer() {
        settings.parkingTimer = null
        ParkingReminder.cancel()
        mapTick++
    }

    /** Long press: a dropped pin with the address there. */
    fun dropPin(point: LatLng, name: String = "Dropped pin") {
        val pin = Place(id = "pin:${point.lat},${point.lng}", name = name, location = point, source = "osm",
            category = fmt("%.5f, %.5f", point.lat, point.lng))
        select(pin)
        scope.launch {
            val found = Photon.reverse(point) ?: return@launch
            if (selected?.id != pin.id) return@launch
            selected = pin.copy(address = listOfNotNull(found.name, found.address).joinToString(", "))
        }
    }

    // A place picked while the drive is running: explicit Add stop, never a silent route change.

    /** A native Apple POI tapped during navigation. Opening this context changes nothing yet. */
    fun openNavPlace(place: Place) {
        if (nav == null) {
            select(place)
            return
        }
        showNavPlace(NavPlaceSelection(place))
    }

    /** A long press on the live map during navigation: a real point, reverse-geocoded in place. */
    fun openNavPlaceAt(point: LatLng) {
        val n = nav
        if (n == null) {
            dropPin(point)
            return
        }
        val candidate = Place(
            id = "pin:${point.lat},${point.lng}",
            name = "Dropped pin",
            location = point,
            source = "osm",
            category = fmt("%.5f, %.5f", point.lat, point.lng),
        )
        showNavPlace(NavPlaceSelection(candidate, droppedPin = true))
        val token = navPlaceToken
        scope.launch {
            val found = Photon.reverse(point) ?: return@launch
            if (token != navPlaceToken || nav !== n) return@launch
            val current = navPlace ?: return@launch
            if (current.place.location != point) return@launch
            val address = listOfNotNull(found.name, found.address).joinToString(", ")
            navPlace = current.copy(place = current.place.copy(
                address = address.ifBlank { current.place.address },
            ))
        }
    }

    private fun showNavPlace(selection: NavPlaceSelection) {
        val n = nav ?: return
        // A newer selection replaces an older in-flight add; the old answer may not commit.
        n.cancelStopAdd()
        navPlaceToken++
        navPlace = selection
    }

    /** Dismissing the stop context never cancels navigation or changes the destination. */
    fun closeNavPlace() {
        nav?.cancelStopAdd()
        navPlaceToken++
        navPlace = null
    }

    /**
     * D9: apply one explicitly confirmed arrival offer. Entrance/parking reroute the live
     * guidance to that point; the final walk first reroutes on foot to the destination.
     * Nothing changes until routing succeeds inside [Navigator.setDestination].
     */
    fun confirmArrivalOffer(offer: ArrivalOffer) {
        val n = nav ?: return
        when (offer.kind) {
            ArrivalOfferKind.FINAL_WALK -> n.setDestination(n.destination, walkMode = true)
            ArrivalOfferKind.ENTRANCE -> offer.location?.let { loc ->
                n.setDestination(
                    Place(id = "entrance:${loc.lat},${loc.lng}", name = "Main entrance", location = loc, source = "osm")
                )
            }
            ArrivalOfferKind.PARKING -> offer.location?.let { loc ->
                n.setDestination(
                    Place(
                        id = "arrival-parking:${loc.lat},${loc.lng}",
                        name = offer.label ?: "Car park",
                        location = loc,
                        source = "osm",
                    )
                )
            }
        }
    }

    /** Explicit "Add stop": the navigator commits the new waypoint only after routing succeeds. */
    fun addNavStop() {
        val n = nav ?: return
        val selection = navPlace ?: return
        if (n.stopAdding) return
        // The successful add opens the ordered itinerary; that explicit action may fit even after
        // the user had moved the map while choosing the stop.
        itineraryFitAllowed = true
        n.addStop(selection.place)
    }

    // Directions

    fun openDirections(place: Place) {
        if (resumeOffer != null) dismissResume()
        dismissCorridorChoices()
        clearSelectedVehicle()
        closeTransitLine()
        cancelPendingRecenter()
        endpointPick = null
        endpointPickToken++
        pickingOrigin = false
        pickingDestination = false
        autoStart = false
        directions = DirectionsState(destination = place, mode = settings.defaultMode)
        cancelRouteFrameIntent()
        directionsTopInsetDp = 140f
        directionsBottomInsetDp = 300f
        directionsPeekInsetDp = 260f
        plannerFitAllowed = true
        // Map first (Matteo, 2026-11-22): the panel starts small, showing just the picked route and Go.
        detent = SheetDetent.PEEK
        loadAllModes()
    }

    fun closeDirections() {
        discardPlannerJunctionPreview()
        flowUpdate?.cancel()
        if (nav == null) RouteSignalPrefetch.invalidate()
        closeTransitLine()
        cancelPendingRecenter()
        cancelRouteFrameIntent()
        endpointPick = null
        endpointPickToken++
        pickingOrigin = false
        pickingDestination = false
        autoStart = false
        directions = null
        showSteps = false
        walkGeometryJob?.cancel()
        walkGeometryJob = null
        pendingPlanJob?.cancel()
        pendingPlanJob = null
        pendingPlanIntent = null
        selected?.let { select(it) }
    }

    fun reverseDirections() {
        cancelRouteFrameIntent()
        val d = directions ?: return
        val o = d.origin
        edit {
            if (o != null) {
                // Manual A -> B becomes B -> A; reverse the waypoint order so the corridor remains.
                it.copy(
                    origin = d.destination, destination = o, reversed = false,
                    stops = it.stops.reversed(), optimization = null,
                    original = null, endNote = null,
                    routes = emptyMap(), selected = 0, trips = null, trip = 0,
                    avoid = emptyList(), avoidNames = emptyList(), beforeAvoid = null,
                )
            } else {
                it.copy(reversed = !it.reversed, optimization = null, original = null, endNote = null,
                    routes = emptyMap(), selected = 0, trips = null, trip = 0,
                    avoid = emptyList(), avoidNames = emptyList(), beforeAvoid = null)
            }
        }
        resetStalePlannerDetent()
        plannerFitAllowed = true
        loadAllModes()
    }

    fun setMode(m: TravelMode) {
        // C8: a junction preview belongs to the old mode's route — never float it over the new one.
        discardPlannerJunctionPreview()
        // For this trip only: the default stays as set in Settings (Matteo, 2026-11-22).
        val enteringDrive = m == TravelMode.DRIVE && (directions?.mode != m || directions?.transit == true)
        if (directions?.transit == true) detent = SheetDetent.PEEK
        cancelRouteFrameIntent()
        edit { it.copy(transit = false, mode = m, selected = 0) }
        resetStalePlannerDetent()
        if (enteringDrive) refreshPreviewFlow()
        if (m != TravelMode.DRIVE) flowUpdate?.cancel()
        directions?.route?.let { RouteSignalPrefetch.warm(scope, it) { mapTick++ } }
        plannerFitAllowed = true
        frameRoute()
    }

    fun addStop(p: Place) {
        val d = directions ?: return
        if (d.stops.size >= 8) return
        edit { it.copy(stops = it.stops + p, optimization = null) }
        plannerFitAllowed = true
        reloadRoutes()
    }

    fun removeStop(i: Int) {
        val d = directions ?: return
        val stop = d.stops.getOrNull(i) ?: return
        edit {
            it.copy(
                stops = it.stops.filterIndexed { j, _ -> j != i },
                dwells = it.dwells - stop.id,
                optimization = null,
            )
        }
        plannerFitAllowed = true
        reloadRoutes()
    }

    /**
     * C6 planner: reorder one intermediate stop. The origin and destination are outside
     * [DirectionsState.stops], so neither can move or be dropped here.
     */
    fun moveStop(from: Int, to: Int) {
        val d = directions ?: return
        val moved = NavItinerary.move(d.stops, from, to) ?: return
        edit { it.copy(stops = moved, optimization = null) }
        plannerFitAllowed = true
        reloadRoutes()
    }

    /** C6 planner: dwell is metadata, so it never needs a provider request or a route reload. */
    fun setStopDwell(i: Int, minutes: Int) {
        val d = directions ?: return
        val stop = d.stops.getOrNull(i) ?: return
        val clean = minutes.coerceIn(0, 24 * 60)
        val next = if (clean == 0) d.dwells - stop.id else d.dwells + (stop.id to clean)
        edit { it.copy(dwells = next) }
    }

    /** The endpoints the planner uses right now, or null while a start position is missing. */
    fun plannedEndpoints(): RouteEndpoints? {
        val d = directions ?: return null
        val me = d.origin?.location ?: userLatLngForRoute ?: return null
        return RoutePlanning.endpoints(
            origin = d.origin?.location,
            destination = d.destination.location,
            current = me.takeIf { d.origin == null },
            reversed = d.reversed,
            stops = d.stops.map { it.location },
        )
    }

    /** C6 planner: preview the exact optimal order; the visible stops are untouched. */
    fun previewStopOptimization() {
        val d = directions ?: return
        val plan = plannedEndpoints() ?: return
        val travel = if (d.reversed) d.stops.reversed() else d.stops
        if (travel.size <= 1) return
        val preview = StopItineraryPlanner.optimize(
            stops = travel,
            from = plan.from,
            destination = Place("planner-destination", "", plan.to, "internal"),
        )
        // The planner lists stops in the same order the endpoints card shows; a reversed trip
        // reverses only the request, so translate the travel-order preview back for display/apply.
        val shown = if (d.reversed) {
            preview.copy(current = d.stops, proposed = preview.proposed.reversed())
        } else preview
        edit { it.copy(optimization = shown) }
    }

    /** C6 planner: adopt the previewed order and reload the route with that exact waypoint list. */
    fun applyStopOptimization() {
        val d = directions ?: return
        val preview = d.optimization ?: return
        if (!preview.improved) return
        edit { it.copy(stops = preview.proposed, optimization = null) }
        plannerFitAllowed = true
        reloadRoutes()
    }

    fun cancelStopOptimization() {
        val d = directions ?: return
        if (d.optimization == null) return
        edit { it.copy(optimization = null) }
    }

    /** 0 leave now, 1 depart at, 2 arrive by. Transit-only reload, as before C7. */
    fun setTransitTime(kind: Int, atMillis: Long) {
        cancelRouteFrameIntent()
        val zone = directions?.schedule?.timeZoneId ?: TripSchedule.leaveNow().timeZoneId
        val schedule = when (kind) {
            1 -> TripSchedule.departAt(atMillis, zone)
            2 -> TripSchedule.arriveBy(atMillis, zone)
            else -> TripSchedule.leaveNow(zone)
        }
        edit {
            it.copy(
                schedule = schedule,
                transitTime = schedule.toTransitTime(),
                arriveBy = schedule.arriveBy,
            )
        }
        loadTransit()
    }

    /**
     * C7: set the unified schedule for road modes and transit. A past picked instant rolls
     * forward by local days (overnight/DST-correct, via [ScheduleSupport]) so "today 09:00"
     * picked after 09:00 means tomorrow 09:00 local. Road modes replan through the normal
     * request-token path (a stale answer can never land); transit keeps its own loader.
     */
    fun setTripSchedule(schedule: TripSchedule) {
        cancelRouteFrameIntent()
        discardPlannerJunctionPreview()
        val resolved = ScheduleSupport.resolve(schedule, nowMillis())
        edit {
            it.copy(
                schedule = resolved,
                transitTime = resolved.toTransitTime(),
                arriveBy = resolved.arriveBy,
            )
        }
        if (directions?.transit == true) loadTransit() else reloadRoutes()
    }

    // ------------------------------------------------------------------ V2 A2: Kite AI actions

    /**
     * Action 1 (plan in natural language) entry from SearchBar/planner. Runs the coordinator
     * asynchronously; the typed query and any active trip stay untouched. A PLAN answer is
     * resolved against real provider searches + local Home/Work into an editable proposal —
     * applied only when the user confirms it in the UI.
     */
    fun askKiteAiPlan(rawQuery: String) {
        val q = rawQuery.trim()
        if (q.isEmpty()) return
        kiteAiCoordinator.cancelCurrent()
        kiteAi.busy = true
        kiteAi.notice = null
        kiteAi.proposal = null
        kiteAiCoordinator.ask(
            query = q,
            language = systemLanguage(),
            hasActiveTrip = nav != null,
            nowMillis = nowMillis(),
        ) { result ->
            kiteAi.busy = false
            kiteAi.result = result
            when (result.intent) {
                TripAssistantIntent.PLAN_TRIP -> scope.launch {
                    kiteAi.proposal = buildKiteAiProposal(result)
                }
                TripAssistantIntent.CLARIFY -> {
                    kiteAi.notice = result.plan?.clarificationQuestion
                        ?: uiText("Potřebuji upřesnění.", "I need a bit more detail.")
                }
                TripAssistantIntent.FIND_ALONG_ROUTE -> {
                    kiteAi.alongCategory = result.plan?.category
                    kiteAi.alongMaxDetourSeconds = result.plan?.maxDetourSeconds
                    kiteAi.notice = uiText(
                        "Zastávka po cestě: otevřete hledání na trase v navigaci.",
                        "Stop along your route: open Search along route in navigation.",
                    )
                }
                TripAssistantIntent.EXPLAIN_ALTERNATIVE -> {
                    kiteAi.notice = uiText(
                        "Vysvětlení najdete tlačítkem „Proč jet tudy?“ u porovnání tras.",
                        "Use “Why this route?” next to the route comparison for the explanation.",
                    )
                }
                TripAssistantIntent.FALLBACK -> {
                    kiteAi.notice = uiText(
                        "AI není teď k dispozici — můžete hledat normálně.",
                        "AI is unavailable right now — you can search normally.",
                    )
                }
            }
        }
    }

    /** Resolves a plan proposal through real provider search; Home/Work stay local-only. */
    private suspend fun buildKiteAiProposal(result: TripAssistantResult): TripAssistantProposal {
        val plan = result.plan
            ?: return TripAssistantProposal(result, destination = null, origin = null, viaPlaces = emptyList())
        suspend fun searchPlaces(text: String): List<Place> = runCatching {
            PlaceSearch.search(text, viewport.first, viewport.second, !settings.noGoogle).places
        }.getOrDefault(emptyList())
        val destinationCandidates = plan.destinationText?.let { searchPlaces(it).take(5) } ?: emptyList()
        val originCandidates = plan.originText?.let { searchPlaces(it).take(5) } ?: emptyList()
        val viaPlaces = plan.viaTexts.mapNotNull { searchPlaces(it).firstOrNull() }
        return TripAssistantProposals.build(
            result = result,
            home = settings.home,
            work = settings.work,
            destinationCandidates = destinationCandidates,
            originCandidates = originCandidates,
            viaPlaces = viaPlaces,
        )
    }

    fun pickKiteAiDestination(place: Place) {
        val current = kiteAi.proposal ?: return
        kiteAi.proposal = current.withChosenDestination(place)
    }

    /** A2 polish: tapping a proposal chip edits it (mode cycles, avoidance clears, via removes, schedule cycles). */
    fun editKiteAiChip(chip: TripAssistantChip) {
        val current = kiteAi.proposal ?: return
        kiteAi.proposal = when (chip.kind) {
            TripAssistantChipKind.MODE -> current.cycleMode()
            TripAssistantChipKind.AVOID -> current.clearAvoidance(chip.label)
            TripAssistantChipKind.VIA -> current.removeVia(chip.label)
            TripAssistantChipKind.SCHEDULE -> current.cycleSchedule()
            else -> current
        }
    }

    /**
     * Applies a confirmed proposal into the planner (never into live guidance). Until this
     * explicit tap, [kiteAi] proposals leave the planner, the active trip, and navigation
     * completely untouched.
     */
    fun confirmKiteAiProposal() {
        val proposal = kiteAi.proposal ?: return
        proposal.confirm()
        val request = proposal.applyRequest()
        if (request == null) {
            kiteAi.notice = when (proposal.missingSymbol) {
                SymbolicPlace.HOME -> uiText(
                    "Nejdřív prosím nastavte Domov v Nastavení → Domov a práce.",
                    "Please set Home first in Settings → Home and work.",
                )
                SymbolicPlace.WORK -> uiText(
                    "Nejdřív prosím nastavte Práci v Nastavení → Domov a práce.",
                    "Please set Work first in Settings → Home and work.",
                )
                else -> uiText(
                    "Nejdřív vyberte přesné místo z návrhů.",
                    "Please pick the exact place from the choices first.",
                )
            }
            return
        }
        if (nav != null) {
            kiteAi.notice = uiText(
                "Probíhající navigace zůstává nedotčená. Tento plán použijte v plánovači po ukončení cesty.",
                "Active guidance stays untouched. Apply this plan in the planner after the trip ends.",
            )
            return
        }
        openDirections(request.destination)
        request.origin?.let { setOrigin(it) }
        request.mode?.toTravelMode()?.let { setMode(it) }
        if (request.avoidTolls) AppSettings.avoidTolls = true
        if (request.avoidHighways) AppSettings.avoidHighways = true
        if (request.avoidFerries) AppSettings.avoidFerries = true
        request.via.forEach { addStop(it) }
        val zoneId = directions?.schedule?.timeZoneId ?: TripSchedule.leaveNow().timeZoneId
        setTripSchedule(request.toTripSchedule(zoneId))
        kiteAi.proposal = null
        kiteAi.result = null
        kiteAi.notice = uiText("Plán byl použit v plánovači.", "Plan applied in the planner.")
    }

    fun cancelKiteAi() {
        kiteAiCoordinator.cancelCurrent()
        kiteAi.clear()
    }

    /**
     * Action 2 (explain alternatives): the text is always computed in code from the real
     * comparison rows (deterministic, works with AI off). When the model is enabled it may
     * only *validate* the intent against the same bounded facts — numbers never come from
     * the model, and no delay cause is ever invented.
     */
    fun explainAlternatives(rows: List<RouteComparisonRow>, selectedId: String, revision: Long) {
        val snapshot = TripAssistantExplain.snapshot(
            rows = rows,
            selectedId = selectedId,
            revision = revision,
            language = systemLanguage(),
            provenance = TripAssistantProvenance.RULES_LABEL,
        )
        kiteAi.explanation = snapshot
        if (!AppSettings.aiEnabled) return
        kiteAiCoordinator.ask(
            query = "Why this route?",
            language = systemLanguage(),
            routeFacts = TripAssistantExplain.facts(rows, selectedId),
            hasActiveTrip = nav != null,
            nowMillis = nowMillis(),
        ) { result ->
            if (result.intent == TripAssistantIntent.EXPLAIN_ALTERNATIVE &&
                result.source == TripAssistantSource.MODEL &&
                kiteAi.explanation?.revision == revision
            ) {
                kiteAi.explanation = snapshot.copy(provenance = result.provenanceLabel)
            }
        }
    }

    /** Live-navigation revision token: accepted route identity + candidates + traffic state. */
    fun alternativesRevision(n: Navigator): Long =
        (n.route.id + "|" + n.alternativeCandidates.joinToString(",") { it.route.id } + "|" +
            RouteTraffic.trafficRevision(n.route)).hashCode().toLong()

    /** Action 2 entry from the live alternatives card. */
    fun explainCurrentAlternatives() {
        val n = nav ?: return
        val currentSeconds = n.alternativeReferenceSeconds ?: n.progress?.remainingSeconds ?: n.route.durationSeconds
        val currentMeters = n.alternativeReferenceMeters ?: n.progress?.remainingMeters ?: n.route.distanceMeters
        val rows = RouteComparison.rows(
            candidates = buildList {
                add(RouteComparison.Candidate(n.route, index = -1, durationSeconds = currentSeconds, distanceMeters = currentMeters))
                n.alternativeCandidates.forEachIndexed { i, alt ->
                    add(
                        RouteComparison.Candidate(
                            alt.route, i,
                            tollEvidence = tollInfoFor(alt.route.id).evidence,
                        ),
                    )
                }
            },
            selectedId = n.route.id,
            nowMillis = nowMillis(),
        )
        explainAlternatives(rows, n.route.id, alternativesRevision(n))
    }

    /** Action 3 (find along route) from the search-along-route sheet. */
    fun askKiteAiAlongRoute(query: String, completion: (AlongRouteCategory?, Int?) -> Unit) {
        kiteAi.busy = true
        kiteAiCoordinator.ask(
            query = query,
            language = systemLanguage(),
            hasActiveTrip = nav != null,
            nowMillis = nowMillis(),
        ) { result ->
            kiteAi.busy = false
            kiteAi.result = result
            val plan = result.plan
            if (result.intent == TripAssistantIntent.FIND_ALONG_ROUTE && plan?.category != null) {
                kiteAi.alongCategory = plan.category
                kiteAi.alongMaxDetourSeconds = plan.maxDetourSeconds
                completion(plan.category, plan.maxDetourSeconds)
            } else {
                completion(null, null)
            }
        }
    }

    fun showTransit() {
        // C8: transit has no road-junction preview — clear any planner preview first.
        discardPlannerJunctionPreview()
        flowUpdate?.cancel()
        if (nav == null) RouteSignalPrefetch.invalidate()
        cancelRouteFrameIntent()
        edit { it.copy(transit = true) }
        plannerFitAllowed = true
        // Trains and buses come as a list to pick from, so the panel opens up to show it.
        detent = SheetDetent.HALF
        // "Leave now" times found a while ago may have left already: look again.
        if (directions?.transitTime == null && nowMillis() - transitLoadedAt > 120_000) loadTransit()
        frameRoute()
    }

    fun selectTrip(i: Int) {
        cancelRouteFrameIntent()
        edit { it.copy(trip = i) }
        selectedTripAt = elapsedRealtime()
        plannerFitAllowed = true
        ensureSelectedTripWalkGeometry()
        frameRoute()
    }

    fun selectRoute(i: Int) {
        // C8 route-change dismissal: a junction preview ends when the route changes. The
        // snapshot is handed back (detent restored below); the explicit new selection then
        // wins and frames normally — selection restore from the snapshot is the Close/Back
        // contract in closePlannerJunctionPreview, never a veto over a deliberate tap.
        if (plannerPreviewSession.active) {
            val snapshot = plannerPreviewSession.onRouteChanged()
            plannerPreviewIndex = null
            snapshot?.let { runCatching { SheetDetent.valueOf(it.detentName) }.getOrNull()?.let { detent = it } }
        }
        cancelRouteFrameIntent()
        edit { it.copy(selected = i) }
        directions?.route?.let { RouteSignalPrefetch.warm(scope, it) { mapTick++ } }
        plannerFitAllowed = true
        frameRoute()
    }

    fun reloadRoutes(fit: Boolean = true) {
        if (directions == null) return
        edit { it.copy(routes = emptyMap(), errors = emptyMap(), selected = 0, avoid = emptyList(), avoidNames = emptyList(), beforeAvoid = null) }
        if (fit) plannerFitAllowed = true
        loadAllModes()
    }

    fun refreshPreviewFlow() {
        val d = directions ?: return
        if (workState() != WorkState.FOREGROUND_BROWSE) return
        if (!settings.traffic || nav != null || d.mode != TravelMode.DRIVE || d.transit) return
        val plan = RoutePlanning.endpoints(d.origin?.location, d.destination.location,
            userLatLngForRoute, d.reversed, d.stops.map { it.location })
        updatePlanFlow(d.current, plan)
    }

    private fun updatePlanFlow(routes: List<Route>, plan: RouteEndpoints?) {
        flowUpdate?.cancel()
        if (!settings.traffic || routes.isEmpty() || nav != null) return
        // E1: token + route-id + geometry-revision guard. A late traffic reply computed
        // for a previous trip/plan (or for geometry a same-id route no longer has) is
        // dropped whole instead of painting congestion onto the new route.
        val req = ++planFlowRequest
        val expectedIds = routes.map { it.id }
        val expectedRevisions = routes.associate { it.id to Geo.revision(it.polyline) }
        flowUpdate = scope.launch {
            val (decorated, fetches) = routes.withLiveFlowResult(plan)
            val result = decorated.associateBy { it.id }
            if (!settings.traffic || nav != null || !isActive || req != planFlowRequest) return@launch
            edit { state ->
                val current = state.routes[TravelMode.DRIVE].orEmpty()
                if (current.map { it.id } != expectedIds) return@edit state
                if (current.any { Geo.revision(it.polyline) != expectedRevisions[it.id] }) return@edit state
                val updated = current.map { route ->
                    result[route.id]?.let { route.withFlowFrom(it) } ?: route
                }
                val selected = updated.getOrNull(state.selected) ?: updated.firstOrNull()
                val fetch = selected?.let { sel -> fetches[routes.indexOfFirst { it.id == sel.id }.coerceAtLeast(0)] }
                state.copy(
                    routes = state.routes + (TravelMode.DRIVE to updated),
                    trafficFetch = fetch,
                    trafficCoverage = selected?.let {
                        RouteTraffic.coverage(it, fetch, nowMillis(), trafficOn = settings.traffic)
                    } ?: state.trafficCoverage,
                )
            }
            mapTick++
        }
    }

    /** Traffic OFF must clear painted flow, not leave the last measured colour behind. */
    fun clearMeasuredTraffic() {
        flowUpdate?.cancel()
        nav?.clearMeasuredFlow()
        val d = directions ?: return
        val cleared = d.routes.mapValues { (_, routes) ->
            routes.map {
                if (it.measuredTrafficSpans.isEmpty() && it.trafficAttribution == null) it
                else it.copy(
                    measuredTrafficSpans = emptyList(),
                    trafficAttribution = null,
                )
            }
        }
        edit { state ->
            val selected = cleared[TravelMode.DRIVE].orEmpty().getOrNull(state.selected)
                ?: cleared[TravelMode.DRIVE].orEmpty().firstOrNull()
            state.copy(
                routes = cleared,
                trafficFetch = null,
                trafficCoverage = selected?.let {
                    RouteTraffic.coverage(it, null, nowMillis(), trafficOn = settings.traffic)
                } ?: RouteTrafficCoverage(TrafficCoverageStatus.DISABLED, null, null, 0),
            )
        }
        mapTick++
    }

    /**
     * E1: expire stale measured spans on planning routes even when offline (the refresh
     * loop's network fetch may keep failing) and refresh the coverage status to match.
     */
    private fun expirePlanningTraffic() {
        val d = directions ?: return
        var changed = false
        val cleared = d.routes.mapValues { (_, routes) ->
            routes.map { route ->
                if (route.measuredTrafficSpans.isEmpty()) route else {
                    val expired = TrafficFlowRoute.expire(route, nowMillis())
                    if (expired.measuredTrafficSpans.size != route.measuredTrafficSpans.size) {
                        changed = true
                        route.withFlowFrom(expired)
                    } else route
                }
            }
        }
        if (!changed) return
        edit { state ->
            val selected = cleared[TravelMode.DRIVE].orEmpty().getOrNull(state.selected)
                ?: cleared[TravelMode.DRIVE].orEmpty().firstOrNull()
            state.copy(
                routes = cleared,
                trafficCoverage = selected?.let {
                    RouteTraffic.coverage(it, state.trafficFetch, nowMillis(), trafficOn = settings.traffic)
                } ?: state.trafficCoverage,
            )
        }
        mapTick++
    }

    private fun startPreviewFlowRefresh() {
        previewFlowJob?.cancel()
        previewFlowJob = scope.launch {
            while (isActive) {
                delay(60_000)
                val d = directions ?: break
                // E1: expiry runs even offline / before any network refresh succeeds.
                expirePlanningTraffic()
                if (nav != null || !settings.traffic || d.current.isEmpty()) continue
                refreshPreviewFlow()
            }
        }
    }

    /**
     * Apple Map Data is licensed only for the Apple map. A renderer switch is refused while an
     * Apple route is previewed or driven: the accepted geometry and guidance stay visible instead
     * of being silently replaced by a background replan.
     */
    fun selectMapEngine(kind: MapEngineKind) {
        if (kind == settings.mapEngine) return
        val appleRoute = nav?.route?.source == "apple" || directions?.route?.source == "apple"
        if (kind == MapEngineKind.MAPLIBRE && appleRoute) {
            notice = uiText(
                "Geometrie Apple Maps zůstává na mapě Apple. Dokončete tuto trasu, nebo před přepnutím na MapLibre změňte poskytovatele trasy.",
                "Apple Maps geometry stays on the Apple map. Finish this route or change the route provider before switching to MapLibre.",
            )
            return
        }
        settings.mapEngine = kind
    }

    /**
     * End the trip at [p] instead of the place picked (its main entrance, or a car park near it),
     * with [note] saying so; null goes back to the place itself.
     */
    fun endAt(p: LatLng?, note: String?) {
        val d = directions ?: return
        val place = d.original ?: d.destination
        if (p != null) {
            val dest = place.copy(location = p, name = if (note != null && note != "Main entrance") note else place.name)
            edit { it.copy(original = place, destination = dest, endNote = note, optimization = null) }
        } else {
            edit { it.copy(destination = place, original = null, endNote = null, optimization = null) }
        }
        reloadRoutes()
    }

    /**
     * AppModel owns the planner's intentional starting detent (openDirections PEEK, showTransit
     * HALF, select HALF). A destination/origin/mode transition is a new panel context, so a
     * stale FULL/MINIMUM left by dragging the previous context must not be inherited — reset it
     * to the appropriate resting detent. PEEK/HALF in progress are left untouched.
     */
    private fun resetStalePlannerDetent() {
        if (detent == SheetDetent.FULL || detent == SheetDetent.MINIMUM) {
            detent = if (directions?.transit == true) SheetDetent.HALF else SheetDetent.PEEK
        }
    }

    /** Start the trip from [p] instead of here; null goes back to your location. */
    fun setOrigin(p: Place?) {
        if (directions == null) return
        // A manual start always means a normal origin -> destination plan.
        edit { it.copy(origin = p, reversed = false, optimization = null) }
        resetStalePlannerDetent()
        reloadRoutes()
    }

    /** Change the destination without touching the origin, waypoints, mode or route options. */
    fun setDestination(p: Place) {
        val d = directions ?: return
        edit {
            it.copy(
                destination = p,
                reversed = false,
                optimization = null,
                original = null,
                endNote = null,
                routes = emptyMap(),
                errors = emptyMap(),
                selected = 0,
                avoid = emptyList(),
                avoidNames = emptyList(),
                beforeAvoid = null,
            )
        }
        resetStalePlannerDetent()
        plannerFitAllowed = true
        loadAllModes()
    }

    /** An explicit "navigate from where I am" choice for an A -> B preview. */
    fun navigateFromCurrentLocation() {
        val d = directions ?: return
        if (d.reversed) return
        edit { it.copy(origin = null, routes = emptyMap(), selected = 0) }
        resetStalePlannerDetent()
        plannerFitAllowed = true
        loadAllModes()
    }

    fun startEndpointPick(target: EndpointPickTarget) {
        if (directions == null) return
        pickingOrigin = false
        pickingDestination = false
        addingStop = false
        endpointPickToken++
        endpointPick = target
        mapTick++
    }

    fun cancelEndpointPick() {
        endpointPickToken++
        endpointPick = null
        mapTick++
    }

    /** A tap while the endpoint picker is open moves the map under the fixed centre pin. */
    fun onEndpointPickMapTap(point: LatLng) {
        if (endpointPick == null) return
        val m = map ?: return
        MapCam.animate(
            m,
            CameraPosition.Builder().target(point).zoom(max(m.cameraPosition.zoom, 15.5)).tilt(0.0).bearing(0.0).build(),
            ms = 300,
        )
        mapTick++
    }

    /** Confirmed coordinates are authoritative; the reverse-geocoded name is only a label. */
    fun confirmEndpointPick() {
        val target = endpointPick ?: return
        val point = map?.cameraPosition?.target ?: return
        endpointPickToken++
        val token = endpointPickToken
        endpointPick = null
        val provisional = Place(
            id = "map:${point.lat},${point.lng}",
            name = if (target == EndpointPickTarget.ORIGIN) "Map start" else "Map destination",
            location = point,
            source = "map",
            category = fmt("%.5f, %.5f", point.lat, point.lng),
        )
        if (target == EndpointPickTarget.ORIGIN) setOrigin(provisional) else setDestination(provisional)
        scope.launch {
            val found = Photon.reverse(point) ?: return@launch
            if (token != endpointPickToken) return@launch
            val name = found.name?.takeIf { it.isNotBlank() }
            val address = listOfNotNull(found.name, found.address).joinToString(", ").ifBlank { null }
            val d = directions ?: return@launch
            if (target == EndpointPickTarget.ORIGIN) {
                val current = d.origin ?: return@launch
                if (current.id != provisional.id) return@launch
                edit { it.copy(origin = current.copy(name = name ?: current.name, address = address ?: current.address)) }
            } else {
                if (d.destination.id != provisional.id) return@launch
                edit { it.copy(destination = d.destination.copy(name = name ?: d.destination.name, address = address ?: d.destination.address)) }
            }
        }
    }

    /** "Avoid Bassett Avenue?" after tapping the planned route. */
    var avoidAsk by mutableStateOf<AvoidAsk?>(null)
    var avoidBusy by mutableStateOf(false)
    var pickingOrigin by mutableStateOf(false)
    /** Waze reports found along the route being planned, shown as icons on it before you go. */
    var routeReports by mutableStateOf<List<WazeAlert>>(emptyList())
    /** The place whose Reviews tab to open (its stars were tapped). */
    var showReviews by mutableStateOf<String?>(null)
    var pickingDestination by mutableStateOf(false)
    /** The map is showing a centre pin; confirm applies this endpoint, cancel changes nothing. */
    var endpointPick by mutableStateOf<EndpointPickTarget?>(null); private set
    private var endpointPickToken = 0

    /** The road under a tap on the planned route, to ask whether to avoid it. */
    fun askAvoid(tap: LatLng) {
        val d = directions ?: return
        if (d.transit || d.mode != TravelMode.DRIVE) return
        val r = d.route ?: return
        val hit = Geo.project(tap, r.polyline)
        if (hit.offset >= 60) return
        val total = Geo.length(r.polyline)
        // Not the very start or end: the trip has to begin and finish somewhere.
        if (hit.along <= 150 || hit.along >= total - 150) return
        val at = Geo.point(r.polyline, hit.along)
        val road = r.maneuvers.lastOrNull { it.alongMeters <= hit.along + 1 }?.road
        avoidAsk = AvoidAsk(at, road)
    }

    /** A way round the road just tapped: the road map's router kept off it, with turn-by-turn from the open router. */
    fun avoidRoad() {
        val ask = avoidAsk ?: return
        avoidAsk = null
        val d = directions ?: return
        val r = d.route ?: return
        if (r.polyline.size < 2) return
        val name = ask.road ?: "that road"
        val points = d.avoid + ask.point
        val via = (if (d.reversed) d.stops.reversed() else d.stops).map { it.location }
        val from = r.polyline.first(); val to = r.polyline.last()
        val destId = d.destination.id
        avoidBusy = true
        scope.launch {
            val found = Directions.avoiding(from, to, via, points)
            avoidBusy = false
            if (directions?.destination?.id != destId) return@launch
            if (found == null) {
                notice = uiText("Nepodařilo se najít objížďku kolem $name.", "Couldn't find a way round $name.")
                return@launch
            }
            if (directions?.mode != TravelMode.DRIVE) return@launch
            edit { it.copy(beforeAvoid = it.beforeAvoid ?: it.routes[TravelMode.DRIVE], avoid = points, avoidNames = it.avoidNames + name,
                routes = it.routes + (TravelMode.DRIVE to listOf(found)), selected = 0) }
            directions?.route?.let { RouteSignalPrefetch.warm(scope, it) { mapTick++ } }
            plannerFitAllowed = true
            frameRoute()
        }
    }

    /** Back to the routes from before any road was avoided. */
    fun undoAvoid() {
        val before = directions?.beforeAvoid ?: return
        edit { it.copy(routes = it.routes + (TravelMode.DRIVE to before), avoid = emptyList(), avoidNames = emptyList(), beforeAvoid = null, selected = 0) }
        directions?.route?.let { RouteSignalPrefetch.warm(scope, it) { mapTick++ } }
        plannerFitAllowed = true
        frameRoute()
    }

    /** What the user is planning: a delayed GPS fix may only resume this exact intent. */
    private fun planIntent(d: DirectionsState) = listOf(
        d.destination.id, d.mode.name, d.reversed, d.origin?.id ?: "-",
        d.stops.joinToString(",") { it.id }, d.transit,
        // C7: a resumed location-wait must replan with the schedule the user picked.
        d.schedule.kind.name, d.schedule.atMillis?.toString() ?: "-", d.schedule.timeZoneId,
    ).joinToString("|")

    private fun appleBasemap(): Boolean = appleMapsAvailable && settings.mapEngine == MapEngineKind.APPLE

    private fun loadAllModes() {
        // C8: replanning ends any planner junction preview — its snapshot pointed at the
        // old route list, and a stale preview pin must never survive a replan.
        discardPlannerJunctionPreview()
        flowUpdate?.cancel()
        if (nav == null) RouteSignalPrefetch.invalidate()
        val d = directions ?: return
        val me = d.origin?.location ?: location.last?.takeIf { it.freshForRoute }?.coord
        if (me == null) {
            val why = when {
                location.denied -> LOCATION_OFF_TEXT
                location.systemOff -> uiText(
                    "Poloha je na tomto telefonu vypnutá. Zapněte ji v Nastavení, abyste mohli naplánovat trasu odsud.",
                    "Location is off on this phone. Turn it on in Settings to get directions from where you are.",
                )
                location.hardwareError != null -> location.hardwareError!!
                location.last != null -> uiText("Ještě hledám vaši aktuální polohu…", "Still finding your current location…")
                else -> uiText("Čekám na vaši polohu…", "Waiting for your location…")
            }
            edit { it.copy(errors = TravelMode.entries.associateWith { why }, tripsError = why, trips = emptyList()) }
            if (!location.denied && !location.systemOff) {
                // One relevant use may ask once; afterwards only a real fix or the user's manual start moves on.
                location.requestFresh()
                val intent = planIntent(d)
                if (pendingPlanJob?.isActive == true && pendingPlanIntent == intent) return
                pendingPlanJob?.cancel()
                pendingPlanIntent = intent
                pendingPlanJob = scope.launch {
                    // Up to 20 s, then a concrete next step instead of an endless spinner.
                    var waited = 0
                    while (waited < 80 && location.last?.takeIf { it.freshForRoute } == null) {
                        if (planIntent(directions ?: return@launch) != intent) return@launch
                        delay(250)
                        waited++
                    }
                    val now = directions ?: return@launch
                    if (planIntent(now) != intent) return@launch
                    if (location.last?.takeIf { it.freshForRoute } != null) {
                        pendingPlanJob = null
                        pendingPlanIntent = null
                        // Re-enter the normal path exactly once, with the fix now present.
                        // A user who panned during the wait keeps their view; no late fit.
                        reloadRoutes(fit = plannerFitAllowed)
                    } else {
                        val next = when {
                            location.denied -> LOCATION_OFF_TEXT
                            location.systemOff -> uiText(
                                "Poloha je na tomto telefonu vypnutá. Zapněte ji v Nastavení, nebo zadejte začátek ručně.",
                                "Location is off on this phone. Turn it on in Settings, or set a start manually.",
                            )
                            else -> uiText(
                                "Stále čekám na signál GPS. Zadejte začátek ručně, nebo naplánujte později.",
                                "Still waiting for a GPS fix. Set a start manually to plan now.",
                            )
                        }
                        edit { it.copy(errors = TravelMode.entries.associateWith { next }, tripsError = next) }
                    }
                }
            }
            return
        }
        pendingPlanJob?.cancel()
        pendingPlanJob = null
        pendingPlanIntent = null
        val plan = RoutePlanning.endpoints(
            origin = d.origin?.location,
            destination = d.destination.location,
            current = me.takeIf { d.origin == null },
            reversed = d.reversed,
            stops = d.stops.map { it.location },
        ) ?: return
        val from = plan.from
        val to = plan.to
        val via = plan.via
        val req = routeRequests.begin()
        val hw = settings.avoidHighways; val tolls = settings.avoidTolls; val google = !settings.noGoogle
        val appleAllowed = appleBasemap()
        // Already driving (asked at a red light, say): no route that starts with a U-turn.
        val moving = location.last?.let { l -> if (l.speed >= 4 && l.courseKnown) l.course else null }
        val heading = if (d.previewOnly) null else moving
        for (m in TravelMode.entries) {
            edit { it.copy(loading = it.loading + m) }
            scope.launch {
                val r = runCatching {
                    Directions.routes(
                        from, to, m, hw, tolls, google, via,
                        if (m == TravelMode.DRIVE) heading else null,
                        alternatives = true,
                        router = settings.routeProvider,
                        preferApple = settings.routeProvider == RouterChoice.AUTO && m == TravelMode.DRIVE && appleAllowed,
                        allowApple = appleAllowed,
                        options = routeOptions,
                        schedule = d.schedule,
                    )
                }.getOrElse { Directions.Result(emptyList(), it.message) }
                if (directions?.destination?.id != d.destination.id || !routeRequests.isCurrent(req)) return@launch
                val sorted = r.routes.sortedBy { x -> x.durationSeconds }
                edit {
                    var e = it.errors
                    // Why, when Kite can tell (too far, no road all the way, offline); otherwise the plain words.
                    if (r.routes.isEmpty()) e = e + (m to Connectivity.explain(r.reason
                        ?: if (r.error == "No route found.") uiText("Trasa nenalezena.", "No route found.")
                        else uiText("Trasu se teď nepodařilo získat. Zkuste to za chvíli znovu.", "Couldn't get a route just now. Try again in a moment.")))
                    // The fastest first, so it's the one picked (a bike route marked "Slower route" was picked
                    // while one 5 min faster sat below it).
                    it.copy(loading = it.loading - m, routes = it.routes + (m to sorted), errors = e)
                }
                if (m == TravelMode.DRIVE && sorted.isNotEmpty()) {
                    if (directions?.mode == m && directions?.transit == false) updatePlanFlow(sorted, plan)
                    if (sorted.any { it.source == "apple" }) scope.launch {
                        val enriched = sorted.map { if (it.source == "apple") TurnLaneGuide.enrich(it) ?: it else it }
                        if (directions?.destination?.id != d.destination.id || !routeRequests.isCurrent(req)) return@launch
                        val byId = enriched.associateBy { it.id }
                        edit { state ->
                            val current = state.routes[m].orEmpty()
                            state.copy(routes = state.routes + (m to current.map { cur ->
                                byId[cur.id]?.takeIf { it.maneuvers.size == cur.maneuvers.size }?.let { e ->
                                    cur.copy(maneuvers = e.maneuvers)
                                } ?: cur
                            }))
                        }
                        mapTick++
                    }
                }
                if (m == directions?.mode && nav == null) {
                    // Display route lights now and share the same generation with guidance.
                    directions?.route?.let { RouteSignalPrefetch.warm(scope, it) { mapTick++ } }
                    frameRoute()
                    if (autoStart && r.routes.isNotEmpty()) {
                        autoStart = false
                        startNavigation()
                    }
                }
            }
        }
        startPreviewFlowRefresh()
        loadTransit()
    }

    /** Transit trips for the current trip, leaving now or at the picked time. */
    fun loadTransit() {
        val d = directions ?: return
        if (!workBudget().allows(PollKind.TRANSIT)) return
        val me = d.origin?.location ?: userLatLngForRoute ?: run {
            location.requestFresh()
            edit { it.copy(trips = null, tripsError = uiText("Ještě hledám vaši aktuální polohu…", "Still finding your current location…"), trip = 0) }
            return
        }
        val plan = RoutePlanning.endpoints(
            origin = d.origin?.location,
            destination = d.destination.location,
            current = me.takeIf { d.origin == null },
            reversed = d.reversed,
            stops = emptyList(),
        ) ?: return
        val from = plan.from
        val to = plan.to
        val destId = d.destination.id
        // The planner can't go via stops: rather say so than show trains for a different trip.
        if (d.stops.isNotEmpty()) {
            transitLoadedAt = nowMillis()
            transitRequest++
            walkGeometryJob?.cancel()
            walkGeometryJob = null
            edit { it.copy(trips = emptyList(), tripsError = uiText("MHD nemůže jet přes mezizastávky. Odeberte zastávky, abyste viděli vlaky a autobusy.", "Public transport can't go via stops. Remove the stops to see trains and buses.")) }
            return
        }
        // I2 review: check/acquire dedupe before invalidating the in-flight request or clearing trips.
        val dedupeKey = "transit:${d.destination.id}:${d.origin?.id}:${d.transitTime}:${d.arriveBy}:${d.reversed}:" +
            "${fmt("%.4f", from.lat)},${fmt("%.4f", from.lng)}-${fmt("%.4f", to.lat)},${fmt("%.4f", to.lng)}"
        if (!networkDedupe.tryStart(dedupeKey)) return
        transitLoadedAt = nowMillis()
        // A new request either way, so one still loading can't put back trips without the stops.
        transitRequest++
        walkGeometryJob?.cancel()
        walkGeometryJob = null
        val req = transitRequest
        // H-review: capture the trips on screen BEFORE clearing them, so an offline
        // failure can restore them as OFFLINE_CACHE for the same destination/origin.
        // (Reading directions inside the catch saw only the just-cleared null state.)
        val previousTrips = d.trips?.takeIf { it.isNotEmpty() }
        val previousOriginId = d.origin?.id
        val previousReversed = d.reversed
        edit { it.copy(trips = null, tripsError = null, trip = 0) }
        scope.launch {
            try {
                // H1: versioned v6 page (cursors retained for Earlier/Later; never auto-looped).
                val page = Transitous.planPage(from, to, d.transitTime, d.arriveBy)
                    ?: throw IllegalStateException("provider failure")
                // Oběhy has no public A→B planner. Keep Transitous's plan and enrich only legs
                // whose exact MOTIS tripId resolves; a line name is never used as identity.
                // A→B planning always stays with Transitous. Oběhy may enrich only its exact
                // tripIds; a failure leaves the Transitous plan untouched.
                val useObehy = settings.transitProviderAt(from, TransitCapability.ENRICHMENT) == TransitProvider.OBEHY ||
                    settings.transitProviderAt(to, TransitCapability.ENRICHMENT) == TransitProvider.OBEHY
                val trips = if (useObehy && page.trips.isNotEmpty()) {
                    try { Obehy.enrich(page.trips) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { page.trips }
                } else page.trips
                if (directions?.destination?.id != destId || transitRequest != req) return@launch
                // H1: first results render immediately; walk-geometry completion for the first
                // trip lands afterwards in place and never blocks the comparison.
                val status = when {
                    trips.isEmpty() -> TransitPlanPageStatus.NO_SERVICE
                    trips.size == 1 -> TransitPlanPageStatus.ONE_ITINERARY
                    else -> TransitPlanPageStatus.OK
                }
                edit {
                    it.copy(
                        trips = trips,
                        tripsError = if (trips.isEmpty()) uiText("Zde nebyly nalezeny žádné spoje MHD.", "No transit trips found here.") else null,
                        transitNextCursor = page.nextPageCursor,
                        transitPrevCursor = page.previousPageCursor,
                        transitFetchedAtMillis = page.fetchedAtMillis,
                        transitPageStatus = status,
                    )
                }
                trips.firstOrNull()?.let { first ->
                    scope.launch {
                        val completed = withWalkGeometry(first)
                        if (directions?.destination?.id == destId && transitRequest == req) {
                            edit { state ->
                                state.copy(trips = state.trips?.map { if (it.id == completed.id) completed else it })
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (directions?.destination?.id != destId || transitRequest != req) return@launch
                // Offline with previously loaded trips keeps them, labeled as cache —
                // but only when the planner still targets the same destination/origin.
                val kept = previousTrips?.takeIf {
                    directions?.destination?.id == destId &&
                        directions?.origin?.id == previousOriginId &&
                        directions?.reversed == previousReversed
                }
                edit {
                    it.copy(
                        trips = kept ?: emptyList(),
                        tripsError = Connectivity.explain(uiText("Nepodařilo se spojit s plánovačem MHD.", "Couldn't reach the transit planner.")),
                        transitPageStatus = if (kept == null) TransitPlanPageStatus.PROVIDER_FAILURE
                            else TransitPlanPageStatus.OFFLINE_CACHE,
                    )
                }
            } finally {
                networkDedupe.finish(dedupeKey)
            }
            if (directions?.transit == true) frameRoute()
        }
    }

    /**
     * H1: fetch the next/previous v6 page and merge by verified identity, retaining the picked
     * trip (index recomputed) and list position. Never auto-loops; explicit taps only.
     */
    fun loadTransitPage(cursor: String, later: Boolean) {
        val d = directions ?: return
        if (cursor.isBlank()) return
        val me = d.origin?.location ?: userLatLngForRoute ?: return
        val plan = RoutePlanning.endpoints(
            origin = d.origin?.location,
            destination = d.destination.location,
            current = me.takeIf { d.origin == null },
            reversed = d.reversed,
            stops = emptyList(),
        ) ?: return
        val from = plan.from
        val to = plan.to
        val destId = d.destination.id
        val dedupeKey = "transit-page:${d.destination.id}:${d.origin?.id}:${d.transitTime}:${d.arriveBy}:$cursor"
        if (!networkDedupe.tryStart(dedupeKey)) return
        transitRequest++
        val req = transitRequest
        scope.launch {
            try {
                val page = Transitous.planPage(from, to, d.transitTime, d.arriveBy, pageCursor = cursor)
                if (directions?.destination?.id != destId || transitRequest != req) return@launch
                if (page == null) {
                    edit { it.copy(transitPageStatus = TransitPlanPageStatus.PROVIDER_FAILURE) }
                    return@launch
                }
                // Same exact-trip Oběhy enrichment as loadTransit; a failure leaves the
                // fetched page untouched and never blocks paging.
                val useObehy = settings.transitProviderAt(from, TransitCapability.ENRICHMENT) == TransitProvider.OBEHY ||
                    settings.transitProviderAt(to, TransitCapability.ENRICHMENT) == TransitProvider.OBEHY
                val pageTrips = if (useObehy && page.trips.isNotEmpty()) {
                    try { Obehy.enrich(page.trips) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { page.trips }
                } else page.trips
                val current = directions ?: return@launch
                val keepId = current.pickedTrip?.id
                val merged = TransitItineraryIdentity.dedupe(
                    if (later) current.trips.orEmpty() + pageTrips else pageTrips + current.trips.orEmpty(),
                )
                val keepIndex = merged.indexOfFirst { it.id == keepId }.takeIf { it >= 0 } ?: 0
                val status = when {
                    merged.isEmpty() -> TransitPlanPageStatus.NO_SERVICE
                    merged.size == 1 -> TransitPlanPageStatus.ONE_ITINERARY
                    else -> TransitPlanPageStatus.OK
                }
                // H-review: refresh only the paged direction's cursor; keep the opposite
                // one so Earlier stays reachable after paging Later (and vice versa).
                val cursors = TransitPaging.mergedCursors(
                    later = later,
                    currentNext = current.transitNextCursor,
                    currentPrevious = current.transitPrevCursor,
                    pageNext = page.nextPageCursor,
                    pagePrevious = page.previousPageCursor,
                )
                edit {
                    it.copy(
                        trips = merged,
                        trip = keepIndex,
                        transitNextCursor = cursors.next,
                        transitPrevCursor = cursors.previous,
                        transitFetchedAtMillis = page.fetchedAtMillis,
                        transitPageStatus = status,
                    )
                }
                if (directions?.transit == true) frameRoute()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (directions?.destination?.id == destId && transitRequest == req) {
                    edit { it.copy(transitPageStatus = TransitPlanPageStatus.PROVIDER_FAILURE) }
                }
            } finally {
                networkDedupe.finish(dedupeKey)
            }
        }
    }

    /**
     * Fill only genuinely missing walk geometry through the same pedestrian router the active walk
     * uses. Provider shapes, real stop polylines and fetched routes are left untouched. Requests are
     * bounded per trip, cached for ten minutes and rejected when the picked itinerary changed.
     */
    private suspend fun withWalkGeometry(trip: TransitTrip): TransitTrip {
        var changed = false
        val legs = trip.legs.map { leg ->
            if (!TransitGeometry.needsWalkGeometry(leg)) return@map leg
            val endpoints = TransitGeometry.walkEndpoints(leg) ?: return@map leg
            val key = "walk:${fmt("%.5f,%.5f", endpoints.first.lat, endpoints.first.lng)}:" +
                fmt("%.5f,%.5f", endpoints.second.lat, endpoints.second.lng)
            val now = nowMillis()
            val cached = walkGeometryCache[key]
            val path = (if (cached != null && now - cached.at in 0..600_000L) cached.path else {
                val route = try {
                    withTimeoutOrNull(8_000) {
                        Directions.routes(
                            endpoints.first, endpoints.second, TravelMode.WALK,
                            useGoogle = !settings.noGoogle, alternatives = false,
                            router = settings.routeProvider, allowApple = appleBasemap(),
                            options = routeOptions,
                        ).routes.firstOrNull()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                route?.polyline?.takeIf { it.size >= 2 }?.also { fetched ->
                    if (walkGeometryCache.size >= 32) {
                        walkGeometryCache.entries.minByOrNull { it.value.at }?.let { walkGeometryCache.remove(it.key) }
                    }
                    walkGeometryCache[key] = CachedWalk(now, fetched)
                }
            }) ?: return@map leg
            changed = true
            leg.copy(path = path, shapeKind = "routing", distanceMeters = Geo.length(path))
        }
        return if (changed) trip.copy(legs = legs) else trip
    }

    /** The initial plan is fitted complete; later trip picks complete their own walk geometry. */
    private fun ensureSelectedTripWalkGeometry() {
        val d = directions ?: return
        val trip = d.pickedTrip ?: return
        if (trip.legs.none { TransitGeometry.needsWalkGeometry(it) }) return
        val req = transitRequest
        val selectedAt = selectedTripAt
        walkGeometryJob?.cancel()
        walkGeometryJob = scope.launch {
            val updated = withWalkGeometry(trip)
            if (directions?.pickedTrip?.id != trip.id || transitRequest != req) return@launch
            if (updated === trip) return@launch
            edit { state -> state.copy(trips = state.trips?.map { if (it.id == updated.id) updated else it }) }
            // Manual camera ownership wins; an untouched selection gets one complete fit.
            if (planningGestureAt <= selectedAt) {
                plannerFitAllowed = true
                frameRoute()
            }
            mapTick++
        }
    }

    /**
     * Open the whole service for one verified provider trip id. The plan's own leg remains visible
     * as a fallback while `/api/v1/trip` loads; a failure never invents a different service.
     */
    fun openTransitLine(
        tripId: String?,
        fallback: TransitTrip? = directions?.pickedTrip,
        boarding: TransitBoarding? = null,
        vehicleRun: VehicleRunContext? = null,
    ) {
        val id = tripId?.trim().orEmpty()
        if (id.isEmpty() || nav != null || transitJourney != null) return
        dismissCorridorChoices()
        // C1: a vehicle-opened run has no boarding stop; identity comes from the vehicle
        // (provider + trip id + service date + route/headsign), never from a line number.
        val vehicleBoarding = vehicleRun?.let { ctx ->
            TransitBoarding(
                tripId = id, line = ctx.line, directionId = null, headsign = ctx.headsign,
                routeId = ctx.routeId, stopId = null, stopName = "", depart = null, serviceAt = null,
                provider = ctx.provider, serviceDate = ctx.serviceDate, platform = null,
                stopSequence = null, mode = "", routeType = null, color = null, textColor = null,
            )
        }
        val exactBoarding = (boarding ?: vehicleBoarding ?: boardingOf(fallback, id))?.copy(requestId = transitLineRequest + 1L)
        val rawFallback = fallback?.takeIf { t -> t.serviceKey == id || t.rides.any { it.tripId == id } }
        // Never keep a fallback section that contradicts the board's direction/terminus/sequence.
        val safeFallback = rawFallback?.takeIf { t ->
            exactBoarding == null || TransitExactTripPolicy.resolveRide(t, exactBoarding, id).matched
        }
        val requestId = TransitExactTripRequests.next(transitLineRequest)
        transitLineRequest = requestId
        val exactBoard = exactBoarding?.copy(requestId = requestId)
        val provider = exactBoard?.provider ?: safeFallback?.provider ?: TransitProvider.TRANSITOUS
        val serviceDate = exactBoard?.serviceDate ?: safeFallback?.serviceDate
        transitLineJob?.cancel()
        transitLineManualCamera = false
        transitLine = TransitLineState(
            id, safeFallback, mine = safeFallback, boarding = exactBoard, loading = true,
            previousCamera = map?.cameraPosition, provider = provider, serviceDate = serviceDate,
            requestId = requestId, vehicleRun = vehicleRun,
        )
        // The inspected run owns the transit map until it closes: cancel other line/stop fetches
        // so a late layer answer cannot repopulate under the trip. This works with the Lines
        // layer off: enterTransitTrip only suppresses background fetches, never this run.
        kiteMap?.enterTransitTrip()
        transitLineJob = scope.launch {
            val full = if (provider == TransitProvider.OBEHY && serviceDate.isNullOrEmpty()) null else runCatching {
                if (provider == TransitProvider.OBEHY) Obehy.trip(id, serviceDate!!)
                else Transitous.trip(id)
            }.getOrNull()
            // F2: guard by the monotonic request id (not the bare trip id), so rapid taps,
            // dismissal, or a reused trip id can never apply a stale late reply.
            if (!TransitExactTripRequests.accepts(requestId, transitLine?.requestId ?: 0L)) return@launch
            var vehicleResolutionLabel: String? = null
            var boardingForState = exactBoard
            val match = full?.let { f ->
                if (vehicleRun != null) {
                    when (val resolved = VehicleRunPolicy.resolveVehicleRun(vehicleRun.asVehicle(), f)) {
                        is VehicleRunResolution.Exact -> {
                            vehicleResolutionLabel = "exact"
                            boardingForState = vehicleBoardingAtProgress(exactBoard, resolved.ride, vehicleRun)
                            ExactRideMatch(resolved.ride, ExactRideResolution.MATCHED)
                        }
                        is VehicleRunResolution.LineVariant -> {
                            vehicleResolutionLabel = "line_variant"
                            boardingForState = vehicleBoardingAtProgress(exactBoard, resolved.ride, vehicleRun)
                            ExactRideMatch(resolved.ride, ExactRideResolution.MATCHED)
                        }
                        is VehicleRunResolution.Unavailable -> ExactRideMatch(
                            null,
                            if (resolved.reason == "trip-id-mismatch") ExactRideResolution.DIRECTION_MISMATCH
                            else ExactRideResolution.UNIDENTIFIED,
                        )
                    }
                } else {
                    exactBoard?.let { b -> TransitExactTripPolicy.resolveRide(f, b, id) }
                }
            }
            val verifiedFull = full?.takeIf { exactBoard == null || match?.matched == true }
            val resolutionError = when {
                full == null || exactBoard == null -> null
                match?.resolution == ExactRideResolution.DIRECTION_MISMATCH ->
                    uiText(
                        "Dopravce vrátil pro tento spoj opačný směr. Vyberte jiný odjezd.",
                        "The provider returned the opposite direction for this service. Choose another departure.",
                    )
                match?.resolution == ExactRideResolution.UNIDENTIFIED ->
                    uiText(
                        "Tento spoj se nepodařilo spolehlivě ověřit. Vyberte jiný odjezd.",
                        "This service could not be verified. Choose another departure.",
                    )
                else -> null
            }
            val chosenTrip = verifiedFull ?: safeFallback
            transitLine = transitLine?.copy(
                trip = chosenTrip,
                loading = false,
                boarding = boardingForState,
                vehicleRunResolution = vehicleResolutionLabel,
                provider = chosenTrip?.provider ?: provider,
                serviceDate = chosenTrip?.serviceDate ?: serviceDate,
                error = resolutionError ?: when {
                    full != null -> null
                    safeFallback != null -> uiText("Celý spoj není dostupný. Zobrazuji váš úsek.", "Full line unavailable. Showing your section.")
                    else -> Connectivity.explain(uiText("Celý spoj není dostupný.", "Full line unavailable."))
                },
            )
            fitTransitLineTrip()
        }
    }

    /**
     * C1: opens the tapped vehicle's actual run. Without a trip identity there is no honest
     * geometry to show — say so instead of guessing by line number.
     */
    fun showVehicleRoute(vehicle: TransitVehicle) {
        val tripId = vehicle.tripId?.trim().orEmpty()
        if (tripId.isEmpty()) {
            notice = uiText(
                "Toto vozidlo nemá identifikátor spoje, jeho přesnou trasu nelze zobrazit.",
                "This vehicle has no trip identity, so its exact route cannot be shown.",
            )
            mapTick++
            return
        }
        openTransitLine(tripId, fallback = null, boarding = null, vehicleRun = VehicleRunContext.of(vehicle))
    }

    /**
     * C1: when the vehicle's fix is trustworthy on the run's path, anchor the exact split at
     * the nearest stop so passed (quiet) vs remaining (emphasized) portions are honest.
     * Otherwise the boarding stays stop-less and the full path renders uniformly.
     */
    private fun vehicleBoardingAtProgress(
        boarding: TransitBoarding?,
        ride: TransitLeg,
        ctx: VehicleRunContext,
    ): TransitBoarding? {
        val board = boarding ?: return null
        val path = TransitGeometry.mapPath(ride) ?: ride.path
        val progress = VehicleRunProgressPolicy.progress(path, ctx.asVehicle(), nowMillis())
            ?: return board
        if (!progress.trustworthy) return board
        val here = LatLng(ctx.lat, ctx.lng)
        val nearest = ride.stopTimes
            .filter { it.lat != null && it.lng != null }
            .minByOrNull { LatLng(it.lat!!, it.lng!!).distanceTo(here) }
            ?: return board
        return board.copy(stopId = nearest.id, stopName = nearest.name, stopSequence = nearest.sequence)
    }

    private fun boardingOf(trip: TransitTrip?, tripId: String): TransitBoarding? {
        // No blind firstOrNull() fallback: an unmatched trip id must surface honestly instead
        // of showing another run (often the opposite direction) under this service's id.
        val ride = trip?.rides?.firstOrNull { it.tripId == tripId } ?: return null
        return TransitBoarding(
            tripId = ride.tripId ?: tripId,
            line = ride.line,
            directionId = ride.directionId,
            headsign = ride.headsign,
            routeId = ride.routeId,
            stopId = ride.fromStopId,
            stopName = ride.fromName,
            depart = ride.depart,
            serviceAt = trip?.depart,
            provider = ride.provider,
            serviceDate = ride.serviceDate ?: trip?.serviceDate,
            platform = ride.fromPlatform,
            stopSequence = ride.stopTimes.firstOrNull { it.id == ride.fromStopId || it.name == ride.fromName }?.sequence,
            mode = ride.mode,
            routeType = ride.routeType,
            color = ride.color,
            textColor = ride.textColor,
        )
    }

    fun selectTransitStop(stop: TransitStop, occurrenceIndex: Int? = null) {
        val state = transitLine ?: return
        val all = state.exactSplit?.orderedStops?.takeIf { it.isNotEmpty() }
            ?: state.shownTrip?.rides?.flatMap { it.stopTimes }.orEmpty()
        val stopIndex = all.indices.firstOrNull {
            all[it].sequence == stop.sequence && (stop.id == null || all[it].id == stop.id || all[it].name == stop.name)
        } ?: all.indexOf(stop)
        val visits = TransitLayers.stopVisits(all)
        val resolvedOccurrence = if (stopIndex in all.indices) visits[stopIndex].occurrenceIndex
            else occurrenceIndex ?: 0
        // Opened from a departure board: stops before the verified boarding occurrence are
        // context, never a valid alighting choice (loop visits resolve by occurrence/time).
        if (state.mine == null && state.boarding != null) {
            val split = state.exactSplit
            if (split != null && stopIndex >= 0 && !split.isSelectableAlighting(stopIndex)) return
            if (split == null && state.fullService) {
                val boardIndex = TransitExactTripPolicy.resolveBoardIndex(all, state.boarding)
                if (boardIndex != null && stopIndex in 0 until boardIndex) return
            }
        }
        transitLine = state.copy(selectedStopId = stop.id, selectedStopOccurrence = resolvedOccurrence)
        val lat = stop.lat ?: return
        val lng = stop.lng ?: return
        val m = map ?: return
        val now = m.cameraPosition
        MapCam.animate(m, CameraPosition.Builder(now).target(LatLng(lat, lng)).zoom(maxOf(now.zoom, 16.5)).build(), ms = 350)
    }

    fun setTransitLineFull(full: Boolean) {
        val state = transitLine ?: return
        if (state.mine == null || state.trip == null) return
        transitLine = state.copy(showFull = full, selectedStopId = null, selectedStopOccurrence = null)
        fitTransitLineTrip()
        mapTick++
    }

    /** F2 exact-departure toggle (separate from the planner Whole service/My section toggle). */
    fun setTransitLineFromThisStop(fromThisStop: Boolean) {
        val state = transitLine ?: return
        if (state.boarding == null || state.mine != null) return
        transitLine = state.copy(fromThisStop = fromThisStop, selectedStopId = null, selectedStopOccurrence = null)
        fitTransitLineTrip()
        mapTick++
    }

    /**
     * F2 closest complete view of the selected run: fit coordinates come strictly from the
     * run's geometry plus boarding/terminal markers (never GPS or the network), inside the
     * measured unobscured rectangle (top controls + measured sheet height + label margin).
     * Keeps the current camera when the run already fits closely; never pulls back after a
     * manual pan/pinch unless [force] (the explicit Fit trip button).
     */
    fun fitTransitLineTrip(force: Boolean = false) {
        val state = transitLine ?: return
        if (nav != null || transitJourney != null) return
        if (transitLineManualCamera && !force) return
        // Explicit Fit trip tap: the manual lockout clears and the tight fit always animates.
        if (force) transitLineManualCamera = false
        val trip = state.shownTrip ?: return
        // From a stop board there is no Directions header measuring directionsTopInsetDp
        // (it can be 0 or stale from an earlier session) — use the real status-bar inset.
        val rawTop = if (directions != null) directionsTopInsetDp + 24f
            else maxOf(64f, statusTopInsetDp + 16f)
        val top = rawTop.toInt()
            .coerceIn(64, (mapHeightDp * 0.45f).toInt().coerceAtLeast(64))
        // Respect the measured expanded sheet cover up to the 0.85 safe bound while keeping a
        // minimum positive map strip for the run and its markers.
        val minMapStripDp = 72f
        val maxBottomDp = minOf(
            mapHeightDp * 0.85f,
            (mapHeightDp - top - minMapStripDp).coerceAtLeast(minMapStripDp),
        )
        val minBottomDp = minOf(140f, maxBottomDp)
        val bottom = (transitLineSheetHeightDp + 36f).coerceIn(minBottomDp, maxBottomDp).toInt()
        val side = 36
        val split = state.exactSplit
        val points = if (split != null) {
            ExactTripFramePolicy.fitPoints(split, fromBoardingOnly = state.fromThisStop && state.mine == null)
        } else {
            trip.path
        }
        if (points.isEmpty()) return
        val runBounds = ExactTripFramePolicy.bounds(points) ?: return
        // Already framed closely inside the unobscured rect? Keep the camera exactly as is.
        val visible = map?.visibleBounds
        if (!force && visible != null && !runBounds.crossesDateLine) {
            val latSpan = (visible.latitudeNorth - visible.latitudeSouth).coerceAtLeast(0.0)
            val lngSpan = (visible.longitudeEast - visible.longitudeWest).coerceAtLeast(0.0)
            if (latSpan > 0.0 && lngSpan > 0.0) {
                val topFrac = top.toDouble() / mapHeightDp.toDouble().coerceAtLeast(1.0)
                val bottomFrac = bottom.toDouble() / mapHeightDp.toDouble().coerceAtLeast(1.0)
                val sideFrac = side.toDouble() / mapWidthDp.toDouble().coerceAtLeast(1.0)
                val unobscuredSouth = visible.latitudeSouth + latSpan * bottomFrac
                val unobscuredNorth = visible.latitudeNorth - latSpan * topFrac
                val unobscuredWest = visible.longitudeWest + lngSpan * sideFrac
                val unobscuredEast = visible.longitudeEast - lngSpan * sideFrac
                if (ExactTripFramePolicy.alreadyFitsClosely(
                        runBounds, unobscuredSouth, unobscuredWest, unobscuredNorth, unobscuredEast,
                    )
                ) {
                    return
                }
            }
        }
        plannerFitAllowed = true
        if (runBounds.crossesDateLine) {
            // Antimeridian-safe: centre on the wrapped bounds and fit both spans inside the
            // actual unobscured viewport width/height after sheet/top/side padding - never a
            // longitude-span-only guess or a world-spanning fit to the city.
            val m = map ?: return
            val center = runBounds.centerLatLng()
            val zoom = ExactTripFramePolicy.fitZoom(
                runBounds,
                viewportWidthDp = mapWidthDp,
                viewportHeightDp = mapHeightDp,
                leftDp = side.toFloat(),
                topDp = top.toFloat(),
                rightDp = side.toFloat(),
                bottomDp = bottom.toFloat(),
            )
            MapCam.animate(
                m,
                CameraPosition.Builder(m.cameraPosition).target(center).zoom(zoom).tilt(0.0).bearing(0.0).build(),
                padding = intArrayOf(side, top, side, bottom),
                ms = 600,
            )
            return
        }
        frame(points, top = top, bottom = bottom, left = side, right = side)
    }

    fun closeTransitLine(restoreCamera: Boolean = true) {
        val hadLine = transitLine != null
        val back = transitLine?.previousCamera
        transitLineRequest++
        transitLineJob?.cancel()
        transitLineJob = null
        transitLine = null
        transitLineManualCamera = false
        if (restoreCamera) back?.let { map?.let { m -> MapCam.animate(m, CameraPosition.Builder(back).build(), ms = 400) } }
        // The saved Lines/Stops switches were never changed; reload what they asked for.
        if (hadLine) kiteMap?.restoreTransitLayersAfterTrip()
        mapTick++
    }

    /** From a full-line stop to its real departure board, with the provider stop id preserved. */
    fun openStopDepartures(stop: TransitStop) {
        val id = stop.id?.takeUnless { it.startsWith("fallback:") } ?: return
        val lat = stop.lat ?: return
        val lng = stop.lng ?: return
        val provider = transitLine?.provider ?: TransitProvider.TRANSITOUS
        closeTransitLine()
        pendingPlanJob?.cancel()
        pendingPlanJob = null
        pendingPlanIntent = null
        directions = null
        showSteps = false
        browseFollowing = false
        browseLook = MapLook.NORTH
        selected = Place(
            id = "${provider.key}:$id",
            name = stop.name,
            location = LatLng(lat, lng),
            source = provider.key,
            category = Place.TRANSIT_STOP_CATEGORY,
            address = stop.platform?.let { "Platform $it" },
        )
        detent = SheetDetent.HALF
        map?.let { m ->
            MapCam.animate(m, CameraPosition.Builder(m.cameraPosition).target(LatLng(lat, lng))
                .zoom(maxOf(m.cameraPosition.zoom, 16.0)).tilt(0.0).bearing(0.0).build(), ms = 400)
        }
        mapTick++
    }

    /** A provider stop pin opens the same compact place sheet as a searched stop, with its board. */
    fun openTransitStopPlace(stop: TransitStopPlace) {
        if (nav != null || transitJourney != null) return
        closeTransitLine(restoreCamera = false)
        pendingPlanJob?.cancel()
        pendingPlanJob = null
        pendingPlanIntent = null
        directions = null
        showSteps = false
        browseFollowing = false
        browseLook = MapLook.NORTH
        selected = Place(
            id = "${stop.provider.key}:${stop.id}",
            name = stop.name,
            location = stop.location,
            source = stop.provider.key,
            category = Place.TRANSIT_STOP_CATEGORY,
            address = listOfNotNull(
                stop.provider.label,
                TransitLayers.stopModesLabel(stop.modes).takeIf { it != "Transit stop" },
            ).joinToString(" · "),
        )
        detent = SheetDetent.HALF
        map?.let { m ->
            MapCam.animate(m, CameraPosition.Builder(m.cameraPosition).target(stop.location)
                .zoom(maxOf(m.cameraPosition.zoom, 16.0)).tilt(0.0).bearing(0.0).build(), ms = 400)
        }
        mapTick++
    }

    /**
     * C8: open the planner junction preview on [maneuverIndex] (an index into the selected
     * route's maneuvers). The first entry snapshots the selected route index, sheet detent
     * and exact camera; later taps while previewing only move the maneuver. Refused during
     * active navigation and for transit, so guidance state/camera can never be corrupted.
     */
    fun openPlannerJunctionPreview(maneuverIndex: Int) {
        if (nav != null) return
        val d = directions ?: return
        if (d.transit) return
        val r = d.route ?: return
        if (maneuverIndex !in r.maneuvers.indices) return
        if (!plannerPreviewSession.active) {
            val cam = map?.cameraPosition ?: lastCamera
            val camera = cam?.let {
                CameraSnapshot(it.target, it.zoom, it.bearing, it.tilt, it.padding.toList())
            }
            val entered = plannerPreviewSession.enter(
                PlannerPreviewSnapshot(
                    selectedRouteIndex = d.selected,
                    detentName = detent.name,
                    camera = camera,
                ),
                routeId = r.id,
                maneuverIndex = maneuverIndex,
            )
            if (!entered) return
            detent = SheetDetent.PEEK
        } else {
            if (plannerPreviewSession.routeId != r.id) return
            plannerPreviewSession.moveTo(maneuverIndex)
        }
        plannerPreviewIndex = maneuverIndex
        plannerFitAllowed = false
        // Reserve the full card cap for this frame (see plannerPreviewCardHeightDp).
        plannerPreviewCardHeightDp = PLANNER_PREVIEW_CARD_MAX_DP
        framePlannerJunctionPreview(r, maneuverIndex)
        mapTick++
    }

    /** Prev/next through the overview rows (silent steps already folded, as on screen). */
    fun plannerPreviewStep(delta: Int) {
        val idx = plannerPreviewIndex ?: return
        val r = directions?.route ?: return
        val steps = RouteOverview.steps(r)
        val pos = steps.indexOfFirst { it.originalIndex == idx }
        if (pos < 0 || steps.isEmpty()) return
        val next = (pos + delta).coerceIn(0, steps.lastIndex)
        openPlannerJunctionPreview(steps[next].originalIndex)
    }

    /** 1-based position of the previewed maneuver among overview rows, for "3 / 12". */
    fun plannerPreviewPosition(route: Route): Pair<Int, Int>? {
        val idx = plannerPreviewIndex ?: return null
        val steps = RouteOverview.steps(route)
        val pos = steps.indexOfFirst { it.originalIndex == idx }
        if (pos < 0) return null
        return (pos + 1) to steps.size
    }

    /**
     * C8 Close/Back restore contract: put back the exact selected route index, sheet
     * detent and camera captured when preview opened, and clear the preview pin/state.
     * The restored explicit view owns the camera afterwards (`plannerFitAllowed` stays
     * off), so no late fit can pull the map away from it.
     */
    fun closePlannerJunctionPreview() {
        val snapshot = plannerPreviewSession.dismiss()
        plannerPreviewIndex = null
        if (snapshot == null) return
        val d = directions
        if (d != null && !d.transit && snapshot.selectedRouteIndex != d.selected &&
            snapshot.selectedRouteIndex in d.current.indices
        ) {
            edit { it.copy(selected = snapshot.selectedRouteIndex) }
        }
        runCatching { SheetDetent.valueOf(snapshot.detentName) }.getOrNull()?.let { detent = it }
        snapshot.camera?.let { cam ->
            map?.let { m ->
                MapCam.animate(
                    m,
                    CameraPosition.Builder()
                        .target(cam.target)
                        .zoom(cam.zoom)
                        .bearing(cam.bearing)
                        .tilt(cam.tilt)
                        .padding(
                            cam.padding.getOrElse(0) { 0.0 }, cam.padding.getOrElse(1) { 0.0 },
                            cam.padding.getOrElse(2) { 0.0 }, cam.padding.getOrElse(3) { 0.0 },
                        )
                        .build(),
                    ms = if (reduceMotionEnabled()) 0 else 400,
                )
            }
        }
        plannerFitAllowed = false
        mapTick++
    }

    /** End any planner preview without restoring (replan, route change, planner closing). */
    fun discardPlannerJunctionPreview() {
        if (!plannerPreviewSession.active && plannerPreviewIndex == null) return
        plannerPreviewSession.clear()
        plannerPreviewIndex = null
    }

    /**
     * Same [PreviewCamera] framing as navigation preview, fitted to the planner insets.
     * The bottom obstruction is sheet + preview card + 12dp gap, so the framed junction
     * always lands in the unobscured strip between the endpoints card and the preview
     * card — never underneath either on compact screens.
     */
    private fun framePlannerJunctionPreview(route: Route, maneuverIndex: Int) {
        val m = map ?: return
        val top = directionsTopInsetDp.toInt()
            .coerceIn(96, (mapHeightDp * 0.45f).toInt().coerceAtLeast(96))
        val sheetBottom = (if (detent == SheetDetent.PEEK) directionsPeekInsetDp else directionsBottomInsetDp)
            .toInt().coerceIn(150, (mapHeightDp * 0.62f).toInt().coerceAtLeast(150))
        val cardReserve = plannerPreviewCardHeightDp.toInt()
            .coerceIn(0, PLANNER_PREVIEW_CARD_MAX_DP.toInt())
        val bottom = (sheetBottom + cardReserve + 12)
            .coerceAtMost((mapHeightDp - top - 160f).toInt().coerceAtLeast(sheetBottom))
        val freeHeight = (mapHeightDp - top - bottom).coerceAtLeast(160f)
        val frame = RouteOverview.previewFrame(route, maneuverIndex, mapWidthDp, freeHeight) ?: return
        fitGeneration++
        cameraIntents.request(CameraOwner.PREVIEW)
        MapCam.animate(
            m,
            CameraPosition.Builder()
                .target(frame.target)
                .zoom(frame.zoom)
                .bearing(frame.bearing)
                .tilt(0.0)
                .build(),
            padding = intArrayOf(0, top, 0, bottom),
            ms = if (reduceMotionEnabled()) 0 else 450,
        )
    }

    /**
     * C8 elevation for a walk/bike planner route: cached by route id + geometry revision,
     * fetched once with a hard timeout, and honestly unavailable (null) on any failure —
     * numbers are never fabricated. Cancellation propagates and cancels the load.
     */
    fun loadRouteElevation(route: Route) {
        if (route.mode != TravelMode.WALK && route.mode != TravelMode.BIKE) return
        val key = elevationCache.key(route.id, route.polyline)
        elevationCache.get(key)?.let { cached ->
            routeElevation = cached
            routeElevationLoading = false
            elevationRouteId = route.id
            return
        }
        if (elevationRouteId == route.id && (routeElevationLoading || routeElevation != null)) return
        elevationJob?.cancel()
        elevationRouteId = route.id
        routeElevation = null
        routeElevationLoading = true
        elevationJob = scope.launch {
            val summary = try {
                withTimeoutOrNull(8_000) { ValhallaHeight.fetch(route.polyline) }
            } catch (e: CancellationException) {
                throw e
            }
            // A superseded job for an older route must not touch the new route's loading
            // state: guard BEFORE clearing it, or route B flashes "unavailable".
            if (elevationRouteId != route.id) return@launch
            routeElevationLoading = false
            if (summary != null) {
                elevationCache.put(key, summary)
                routeElevation = summary
            }
        }
    }

    /** Explicit "show the whole plan" after the user has looked around. */
    fun fitPlannedRoute() {
        if (directions == null) return
        // The whole selected route needs the map, not the expanded sheet. Collapse first, then fit
        // with the target PEEK inset so the animation cannot hide one end of the route.
        if (detent != SheetDetent.PEEK) detent = SheetDetent.PEEK
        plannerFitAllowed = true
        pendingRouteFit = true
        pendingRouteFitExplicit = true
        flushPendingRouteFit()
        // Explicit view owns the camera: a late mode/route answer must not fit over it.
        plannerFitAllowed = false
    }

    fun frameRoute() {
        val d = directions ?: run { mapTick++; return }
        if (d.pickedTrip == null && d.route == null) { mapTick++; return }
        // G12: ETA weather for the selected route (freshness-guarded inside).
        d.route?.let { maybeFetchRouteWeather(it, d.transitTime ?: nowMillis()) }
        // A late mode answer, GPS tick or panel resize must not pull a map the user is inspecting.
        if (!plannerFitAllowed) { mapTick++; return }
        plannerFitAllowed = false
        pendingRouteFit = true
        pendingRouteFitExplicit = false
        flushPendingRouteFit()
    }

    /** Apply a whole-route request once a real map/layout exists. Never consumes a newer route. */
    private fun flushPendingRouteFit() {
        if (!pendingRouteFit) return
        if (!mapReadyForCamera()) { mapTick++; return }
        val d = directions
        if (d == null) {
            pendingRouteFit = false
            pendingRouteFitExplicit = false
            mapTick++
            return
        }
        val explicit = pendingRouteFitExplicit
        pendingRouteFit = false
        pendingRouteFitExplicit = false
        frameSelectedRoute(d, explicit)
    }

    /** A loaded route can add a second card after the initial fit. Correct that
     * fit with the measured height, unless the user has since moved the map. */
    fun measurePlanPeek(height: Float) {
        val changed = abs(directionsPeekInsetDp - height) > 4f
        directionsPeekInsetDp = height
        val d = directions ?: return
        if (!changed || nav != null || detent != SheetDetent.PEEK || d.route == null ||
            cameraIntents.owner != CameraOwner.OVERVIEW || routeFrameRequest.routeKey != selectedRouteKey(d)) return
        frameSelectedRoute(d, explicit = true)
    }

    private fun frameSelectedRoute(d: DirectionsState, explicit: Boolean) {
        val trip = d.pickedTrip
        val route = d.route
        if (trip == null && route == null) { mapTick++; return }
        val key = selectedRouteKey(d) ?: return
        val token = routeFrameRequest.begin(key)
        val origin = d.origin?.location
        val stops = d.stops.map { it.location }
        val destination = d.destination.location
        val points = if (trip != null) {
            RouteFrame.transitPoints(trip, origin, stops, destination)
        } else {
            val r = route ?: return
            RouteFrame.drivingPoints(r, origin ?: r.polyline.firstOrNull(), stops, destination) +
                d.current.filter { it.id != r.id }.flatMap { it.polyline }
        }
        if (points.size < 2) { mapTick++; return }
        val top = directionsTopInsetDp.toInt()
            .coerceIn(96, (mapHeightDp * 0.45f).toInt().coerceAtLeast(96))
        val maxBottom = (mapHeightDp * 0.62f).toInt().coerceAtLeast(150)
        val bottom = (if (explicit || detent == SheetDetent.PEEK) directionsPeekInsetDp else directionsBottomInsetDp)
            .toInt().coerceIn(150, maxBottom)
            .coerceAtMost((mapHeightDp.toInt() - top - 120).coerceAtLeast(120))
        frame(points, top = top, bottom = bottom, left = 24, right = 24,
            routeKey = key, routeToken = token)
    }

    private fun selectedRouteKey(d: DirectionsState?): String? = d?.let {
        RouteFrame.key(it.route?.id, it.pickedTrip?.id, it.transit, if (it.transit) it.trip else it.selected)
    }

    private fun cancelRouteFrameIntent() {
        routeFrameRequest.invalidate()
        pendingRouteFit = false
        pendingRouteFitExplicit = false
    }

    /** Police risk within about a kilometre of you, from remembered and live Waze police reports. */
    fun updateAreaRisk(live: List<WazeAlert>) {
        val fix = location.last
        if (!settings.wazeOn || !settings.policeRisk || !settings.wazePolice || location.reducedAccuracy || fix == null ||
            fix.accuracy > 200 || fix.ageMs > 120_000) { areaRisk = null; return }
        val here = fix.coord
        val d = 0.0096 / max(cos(here.lat * PI / 180), 0.2) * 0.62
        val line = listOf(LatLng(here.lat, here.lng - d), LatLng(here.lat, here.lng + d))
        val near = live.count { it.kind == WazeAlert.Kind.POLICE && it.location.distanceTo(here) < 1_500 }
        areaRisk = PoliceRisk.score(line, WazeHistory.reports, near, radius = 900.0)
    }

    // Navigation

    /**
     * Start the whole itinerary of one verified transit trip. The trip, direction and boarding
     * stop are kept; nothing is reconstructed from a line number. A departure-board start needs an
     * explicit alighting stop before this is called.
     */
    fun startTransitNavigation(
        trip: TransitTrip? = directions?.pickedTrip ?: transitLine?.shownTrip,
        boarding: TransitBoarding? = transitLine?.boarding,
        alightStopId: String? = transitLine?.selectedStopId,
        alightStopOccurrence: Int? = transitLine?.selectedStopOccurrence,
    ) {
        val t = trip ?: return
        transitStartError = null
        val d = directions
        if (d?.previewOnly == true) {
            transitStartError = uiText(
                "Toto je náhled. Pro spuštění navigace naplánujte cestu ze své polohy.",
                "This is a preview. Plan the trip from your location to start guidance.",
            )
            return
        }
        val exactDeparture = boarding != null && transitLine?.mine == null
        val exactMatch = if (boarding != null) {
            TransitExactTripPolicy.resolveRide(t, boarding, boarding.tripId)
        } else null
        if (boarding != null && exactMatch?.matched != true) {
            transitStartError = when (exactMatch?.resolution) {
                ExactRideResolution.DIRECTION_MISMATCH -> uiText(
                    "Dopravce vrátil pro tento spoj opačný směr. Vyberte jiný odjezd.",
                    "The provider returned the opposite direction for this service. Choose another departure.",
                )
                else -> uiText(
                    "Tento spoj se nepodařilo spolehlivě ověřit. Vyberte jiný odjezd.",
                    "This service could not be verified. Choose another departure.",
                )
            }
            return
        }
        val mineRide = transitLine?.mine?.rides?.firstOrNull { it.tripId == boarding?.tripId }
            ?: transitLine?.mine?.rides?.firstOrNull()
        val ride = exactMatch?.ride ?: mineRide ?: t.rides.firstOrNull()
        val alight = alightStopId ?: if (exactDeparture) null else ride?.toStopId
        if (boarding != null && alight == null) {
            transitStartError = uiText("Nejprve zvolte, kde vystoupíte.", "Choose where you get off first.")
            return
        }
        // A reversed plan travels from the selected place to the rider, so its final walk belongs
        // at the rider's location, not back at the place the trip started from.
        val finalDestination = if (d?.reversed == true) {
            d.origin ?: userLatLng?.let { Place("transit-final", "Your location", it, source = "transit") }
        } else d?.destination
        val plan = TransitPhases.build(t, boarding, alight, finalDestination, alightStopOccurrence)
        if (plan == null) {
            transitStartError = uiText(
                "Tento spoj nemá použitelnou trasu pro navigaci. Vyberte jiný spoj.",
                "This service has no usable route for guidance. Choose another trip.",
            )
            return
        }
        val problem = TransitPhases.startProblem(plan, nowMillis())
        if (problem != null) {
            transitStartError = problem
            return
        }
        val prepared = addWalkToBoarding(plan)
        stopTransitNavigation()
        closeTransitLine(restoreCamera = false)
        endCruise()
        clearPreview()
        measure = null
        measureFirst = null
        transitJourney = TransitJourneyState(prepared, startedAt = nowMillis())
        location.setNavigating(true)
        DriveSession.start(prepared.destination?.name ?: prepared.rides.lastOrNull()?.toName ?: "Transit")
        startTransitPhase(transitJourney!!)
    }

    /** A departure-board journey still begins with the real walk to its boarding stop when needed. */
    private fun addWalkToBoarding(plan: TransitJourneyPlan): TransitJourneyPlan {
        val first = plan.phases.firstOrNull() ?: return plan
        if (first.kind != TransitPhaseKind.WAIT) return plan
        val stop = first.from ?: return plan
        val here = location.last?.takeIf { it.freshForRoute }?.coord ?: return plan
        val meters = here.distanceTo(stop)
        if (meters <= 80.0) return plan
        val seconds = meters / 1.35
        val walk = TransitPhase(
            kind = TransitPhaseKind.WALK,
            legIndex = first.legIndex,
            fromName = "Your location",
            toName = first.fromName,
            from = here,
            to = stop,
            depart = nowMillis(),
            arrive = first.depart,
            durationSeconds = seconds,
            path = emptyList(),
            shapeKind = "routing",
            serviceDate = first.serviceDate,
        )
        return plan.copy(phases = listOf(walk) + plan.phases, totalSeconds = plan.totalSeconds + seconds)
    }

    /**
     * Manual "I'm on board". From WAIT it enters the ride; from the walk straight to that stop it
     * skips the walk and its WAIT fence in one guarded transition. A repeated tap sees RIDE and
     * does nothing, so it cannot advance twice.
     */
    fun boardTransit() {
        val s = transitJourney ?: return
        if (s.phase?.kind != TransitPhaseKind.WAIT && !s.canBoardFromWalk) return
        val next = s.board()
        if (next.phaseIndex == s.phaseIndex) return
        transitStartError = null
        transitRideAtStop = false
        transitJourney = next
        if (next.done) endTransitJourney() else startTransitPhase(next)
    }

    /**
     * Manual "I got off". At the planned alighting call it just continues. During RIDE it is an
     * early exit: the rider's current position is routed on foot to the next transfer stop, or to
     * the original destination when there is no transfer. No location means no false confirmation.
     */
    fun alightTransit(early: Boolean = false) {
        val s = transitJourney ?: return
        if (early && s.phase?.kind == TransitPhaseKind.RIDE) {
            earlyAlight(s)
            return
        }
        // Reaching the planned stop is not the same as leaving early: continue the itinerary
        // without inserting a second walk to the same place.
        if (s.phase?.kind == TransitPhaseKind.RIDE && transitRideAtStop) {
            var next = s.advance()
            if (next.phase?.kind == TransitPhaseKind.ALIGHT) next = next.advance()
            transitJourney = next
            transitRideAtStop = false
            if (next.done) endTransitJourney() else startTransitPhase(next)
            return
        }
        if (s.phase?.kind != TransitPhaseKind.ALIGHT) return
        val next = s.alight()
        if (next.phaseIndex == s.phaseIndex) return
        transitJourney = next
        transitRideAtStop = false
        if (next.done) endTransitJourney() else startTransitPhase(next)
    }

    private fun earlyAlight(s: TransitJourneyState) {
        val here = location.last?.takeIf { it.freshForRoute }?.coord
        if (here == null) {
            transitStartError = uiText("Před dřívějším výstupem čekám na vaši polohu.", "Waiting for your location before an early exit.")
            mapTick++
            return
        }
        val plan = TransitPhases.earlyExit(s.plan, s.phaseIndex, here, nowMillis())
        if (plan == null) {
            transitStartError = uiText("Pro dřívější výstup není dostupný žádný pěší cíl.", "No walking target is available for an early exit.")
            mapTick++
            return
        }
        val next = s.copy(plan = plan, phaseIndex = s.phaseIndex + 1)
        transitStartError = null
        transitRideAtStop = false
        notice = uiText(
            "Vystoupili jste dříve · pěšky na ${next.phase?.toName ?: "další zastávku"}",
            "Left early · walking to ${next.phase?.toName ?: "the next stop"}",
        )
        transitJourney = next
        if (next.done) endTransitJourney() else startTransitPhase(next)
    }

    /** End the transit itinerary; the planning sheet stays available for another trip. */
    fun endTransitJourney() {
        val finished = transitJourney ?: return
        // G8: only a completed transit journey is recorded (cancelled rides are not trips).
        if (finished.done) recordCompletedTransitTrip(finished)
        stopTransitNavigation()
        transitJourney = null
        transitStartError = null
        location.setNavigating(false)
        DriveSession.stop()
        mapTick++
    }

    private fun stopTransitNavigation() {
        transitJourneyJob?.cancel()
        transitJourneyJob = null
        transitStatusJob?.cancel()
        transitStatusJob = null
        nav?.cancelStopAdd()
        navPlace = null
        navPlaceToken++
        nav?.stop()
        nav = null
        glide.stop()
        transitPhaseLoading = false
        transitRideStatus = null
        transitLiveVehicle = null
        transitTransferMargin = TransferMargin.UNKNOWN
        transitAlightingReminder = null
        transitFindingReplacement = false
        transitRideAtStop = false
        mapTick++
    }

    private fun startTransitPhase(state: TransitJourneyState) {
        stopTransitNavigation()
        transitStartError = null
        val phase = state.phase ?: return
        transitRideAtStop = false
        when (phase.kind) {
            TransitPhaseKind.WALK -> planTransitWalk(state, phase)
            TransitPhaseKind.WAIT -> {
                refreshTransitRideStatus()
                showTransitPoint(phase.from ?: phase.to, 16.2)
            }
            TransitPhaseKind.RIDE -> {
                startTransitRide(state, phase)
                startTransitStatusTicker()
            }
            TransitPhaseKind.ALIGHT -> showTransitPoint(phase.to ?: phase.from, 16.4)
        }
    }

    private fun startTransitStatusTicker() {
        transitStatusJob?.cancel()
        transitStatusJob = scope.launch {
            while (true) {
                delay(2_000)
                if (transitJourney?.phase?.kind != TransitPhaseKind.RIDE) break
                map?.let { kiteMap?.loadTransitVehicles(it) }
                refreshTransitRideStatus()
            }
        }
    }

    private fun refreshTransitRideStatus() {
        val s = transitJourney ?: return
        val phase = s.phase
        if (phase?.kind != TransitPhaseKind.RIDE) {
            if (transitRideStatus != null) {
                transitRideStatus = null
                transitLiveVehicle = null
                transitTransferMargin = TransferMargin.UNKNOWN
                transitAlightingReminder = null
                mapTick++
            }
            return
        }
        val live = kiteMap?.matchingVehicleFor(phase.tripId, phase.serviceDate)
        val user = location.last?.takeIf { it.usableForRoute && it.ageMs <= 30_000 }?.coord
        val status = TransitRides.status(
            phase = phase,
            now = nowMillis(),
            vehicle = live,
            user = user,
            gpsLost = nav?.gpsLost == true,
        )
        // F5: margin only from a verified (live/GPS/realtime) arrival; a timetable-only
        // estimate stays UNKNOWN instead of claiming a comfortable or missed transfer.
        val verifiedArrival = status.source == TransitPositionSource.LIVE ||
            status.source == TransitPositionSource.GPS || phase.realtime
        // F5: a live vehicle that slips mid-ride shifts the expected arrival by its delay
        // beyond the planned delay — a +8 min slip can turn COMFORTABLE into MISSED.
        val plannedArrival = phase.arrive ?: status.nextStopAt
        val arrival = if (verifiedArrival) {
            TransferMarginPolicy.effectiveArrival(plannedArrival, phase.delayMinutes, status.delayMinutes)
        } else null
        val margin = TransferMarginPolicy.evaluate(arrival, nextTransitDepartureAfterRide(s)).margin
        val reminder = AlightingReminderPolicy.evaluate(phase, status)
        val changed = status != transitRideStatus || live?.id != transitLiveVehicle?.id ||
            margin != transitTransferMargin || reminder != transitAlightingReminder
        transitRideStatus = status
        transitLiveVehicle = live
        transitTransferMargin = margin
        transitAlightingReminder = reminder
        if (changed) mapTick++
    }

    /** The next boarding departure after the current ride (walking legs in between are skipped). */
    private fun nextTransitDepartureAfterRide(state: TransitJourneyState): Long? {
        val phases = state.plan.phases
        for (index in (state.phaseIndex + 1) until phases.size) {
            val p = phases[index]
            if (p.kind != TransitPhaseKind.WAIT && p.kind != TransitPhaseKind.RIDE) continue
            return p.depart ?: p.stopTimes.firstOrNull { it.at != null }?.at
        }
        return null
    }

    /**
     * F5 explicit replacement: re-plan transit from the rider's current position (or the next
     * reachable stop) to the journey destination. On failure the current itinerary — walking
     * legs included — is left untouched and the rider keeps their started plan.
     */
    /**
     * H2: missed-connection recovery from ANY phase (walk/wait/ride): replans from the current
     * position to the journey destination and swaps the plan only on a genuine provider answer.
     * The old journey keeps running until the replacement actually lands.
     */
    fun offerReplacementTransitJourneys() {
        val s = transitJourney ?: return
        if (transitFindingReplacement) return
        val phase = s.phase ?: return
        val from = location.last?.takeIf { it.usableForRoute }?.coord ?: phase.from ?: return
        val destination = s.plan.destination
        val to = destination?.location ?: phase.to ?: return
        transitFindingReplacement = true
        transitStartError = null
        mapTick++
        scope.launch {
            val page = runCatching { Transitous.planPage(from, to, nowMillis()) }.getOrNull()
            val trips = page?.trips.orEmpty()
            val useObehy = settings.transitProviderAt(from, TransitCapability.ENRICHMENT) == TransitProvider.OBEHY ||
                settings.transitProviderAt(to, TransitCapability.ENRICHMENT) == TransitProvider.OBEHY
            val enriched = if (useObehy && trips.isNotEmpty()) {
                try { Obehy.enrich(trips) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { trips }
            } else trips
            transitFindingReplacement = false
            val current = transitJourney ?: return@launch
            if (current.startedAt != s.startedAt || current.phaseIndex != s.phaseIndex) return@launch
            val trip = enriched.firstOrNull { it.rides.isNotEmpty() }
            val plan = trip?.let { TransitPhases.build(it, destination = destination) }
            if (trip == null || plan == null) {
                transitStartError = NavText.replacementNotFound
                mapTick++
                return@launch
            }
            transitTransferMargin = TransferMargin.UNKNOWN
            transitAlightingReminder = null
            transitJourney = TransitJourneyState(plan, startedAt = s.startedAt)
            startTransitPhase(transitJourney!!)
        }
    }

    fun findTransitReplacement() {
        val s = transitJourney ?: return
        val phase = s.phase ?: return
        if (phase.kind != TransitPhaseKind.RIDE || transitFindingReplacement) return
        if (!TransferMarginPolicy.needsReplacement(transitTransferMargin)) return
        val nextStop = transitRideStatus?.nextStopIndex?.let { phase.stopTimes.getOrNull(it) }
            ?.let { stop -> stop.lat?.let { lat -> stop.lng?.let { lng -> LatLng(lat, lng) } } }
        val from = location.last?.takeIf { it.usableForRoute }?.coord ?: nextStop ?: phase.from ?: return
        val destination = s.plan.destination
        val to = destination?.location ?: phase.to ?: return
        transitFindingReplacement = true
        transitStartError = null
        mapTick++
        scope.launch {
            val planned = runCatching { Transitous.plan(from, to, nowMillis()) }.getOrNull().orEmpty()
            // F5: keep Oběhy enrichment in Czechia, exactly as loadTransit does; a failure
            // leaves the Transitous plan untouched.
            val useObehy = settings.transitProviderAt(from, TransitCapability.ENRICHMENT) == TransitProvider.OBEHY ||
                settings.transitProviderAt(to, TransitCapability.ENRICHMENT) == TransitProvider.OBEHY
            val trips = if (useObehy && planned.isNotEmpty()) {
                try { Obehy.enrich(planned) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { planned }
            } else planned
            transitFindingReplacement = false
            val current = transitJourney ?: return@launch
            if (current.startedAt != s.startedAt || current.phaseIndex != s.phaseIndex) return@launch
            val trip = trips.firstOrNull { it.rides.isNotEmpty() }
            val plan = trip?.let { TransitPhases.build(it, destination = destination) }
            if (trip == null || plan == null) {
                transitStartError = NavText.replacementNotFound
                mapTick++
                return@launch
            }
            transitTransferMargin = TransferMargin.UNKNOWN
            transitAlightingReminder = null
            transitJourney = TransitJourneyState(plan, startedAt = s.startedAt)
            startTransitPhase(transitJourney!!)
        }
    }

    /** The walk uses the real pedestrian router; the provider walk shape is only a fallback. */
    private fun planTransitWalk(state: TransitJourneyState, phase: TransitPhase) {
        val from = phase.from
        val to = phase.to
        transitPhaseLoading = true
        transitJourneyJob = scope.launch {
            val fetched = if (from != null && to != null) {
                runCatching {
                    Directions.routes(
                        from, to, TravelMode.WALK,
                        useGoogle = !settings.noGoogle, alternatives = false,
                        router = settings.routeProvider, allowApple = appleBasemap(),
                        options = routeOptions,
                    ).routes.firstOrNull()
                }.getOrNull()
            } else null
            transitJourneyJob = null
            val current = transitJourney ?: return@launch
            if (current.plan.trip.id != state.plan.trip.id || current.phaseIndex != state.phaseIndex ||
                current.startedAt != state.startedAt) return@launch
            transitPhaseLoading = false
            val fallbackPath = phase.path
            val route = fetched ?: if (fallbackPath.size >= 2) {
                transitRoute(fallbackPath, TravelMode.WALK, phase.durationSeconds, null, phase)
            } else null
            if (route == null) {
                transitStartError = uiText(
                    "Nepodařilo se naplánovat pěší přesun na ${phase.toName.ifBlank { "zastávku" }}. Zkuste to znovu, nebo vyberte jiný spoj.",
                    "Couldn't plan the walk to ${phase.toName.ifBlank { "the stop" }}. Try again or choose another trip.",
                )
                mapTick++
                return@launch
            }
            RouteSignalPrefetch.warm(scope, route) { mapTick++ }
            startTransitNavigator(state, phase, route, quiet = false)
        }
    }

    private fun startTransitRide(state: TransitJourneyState, phase: TransitPhase) {
        val path = phase.path
        if (path.size < 2) {
            transitStartError = uiText(
                "Tento spoj nemá použitelnou trasu pro navigaci. Vyberte jiný spoj.",
                "This service has no usable shape for guidance. Choose another trip.",
            )
            mapTick++
            return
        }
        // Boarding switches the map to the selected service. With a fix the follow camera takes
        // over at once; without one, show the whole ride so the line and stops are still visible.
        if (location.last?.takeIf { it.usableForRoute } == null) frame(path, bottomFraction = 0.34f, top = 170)
        val color = TransitStyle.baseColor(phase.color, phase.vehicle)
        // DRIVE mode gives the tunnel estimator and a stable follow camera; quiet mode suppresses
        // turn voice, rerouting and every driving alert. The map line keeps the transit colour.
        val route = transitRoute(path, TravelMode.DRIVE, phase.durationSeconds, color, phase)
        startTransitNavigator(state, phase, route, quiet = true)
        map?.let { kiteMap?.loadTransitVehicles(it) }
        refreshTransitRideStatus()
    }

    private fun transitRoute(
        path: List<LatLng>,
        mode: TravelMode,
        seconds: Double,
        color: Long?,
        phase: TransitPhase,
    ): Route {
        val total = Geo.length(path)
        val maneuvers = mutableListOf(
            Maneuver(ManeuverType.DEPART, "Head out", path.first(), 0.0, total),
            Maneuver(ManeuverType.ARRIVE, "You have arrived", path.last(), total, 0.0),
        )
        val duration = seconds.takeIf { it > 0 } ?: when (mode) {
            TravelMode.WALK -> total / 1.35
            else -> total / 8.0
        }
        return Route(
            mode = mode,
            polyline = path,
            distanceMeters = total,
            typicalSeconds = duration,
            trafficSeconds = null,
            summary = phase.line.ifEmpty { phase.toName },
            maneuvers = maneuvers,
            source = "transit",
            colorHex = color,
        )
    }

    private fun startTransitNavigator(
        state: TransitJourneyState,
        phase: TransitPhase,
        route: Route,
        quiet: Boolean,
    ) {
        val point = phase.to ?: route.polyline.last()
        val dest = Place(
            id = "transit-phase-${state.phaseIndex}-${phase.kind.name.lowercase()}",
            name = phase.toName.ifBlank { if (phase.kind == TransitPhaseKind.WALK) "Destination" else "Stop" },
            location = point,
            source = "transit",
            category = "transit",
        )
        val n = Navigator(route, dest, emptyList(), scope, quiet = quiet)
        nav = n
        n.onArrived = {
            val current = transitJourney
            if (nav === n && current != null && current.plan.trip.id == state.plan.trip.id &&
                current.phaseIndex == state.phaseIndex && current.startedAt == state.startedAt) {
                // A ride reaching its end is an arrival at the stop, never an automatic alight:
                // the rider confirms "I got off". A scheduled estimate can therefore never exit.
                if (current.phase?.kind == TransitPhaseKind.RIDE) {
                    transitRideAtStop = true
                    refreshTransitRideStatus()
                    mapTick++
                } else {
                    val next = current.advance()
                    transitJourney = next
                    if (next.done) endTransitJourney() else startTransitPhase(next)
                }
            }
        }
        n.onRouteChanged = { if (nav === n) driveNote(n); mapTick++ }
        n.onEstimate = { f ->
            val current = transitJourney
            if (nav === n && current != null && current.plan.trip.id == state.plan.trip.id &&
                current.phaseIndex == state.phaseIndex && current.startedAt == state.startedAt) {
                n.handle(f, estimated = true)
                if (nav === n && transitJourney != null) followCamera(n, f, animated = true)
                mapTick++
            }
        }
        location.last?.let { f ->
            n.handle(f)
            followCamera(n, f, animated = false)
        }
        mapTick++
    }

    private fun showTransitPoint(point: LatLng?, zoom: Double) {
        val p = point ?: return
        val m = map ?: return
        val top = (navHeaderHeightDp + 12f).toDouble()
        val bottom = (navPanelHeightDp + 62f).toDouble()
        MapCam.animate(
            m,
            CameraPosition.Builder(m.cameraPosition).target(p).zoom(maxOf(m.cameraPosition.zoom, zoom))
                .tilt(0.0).bearing(0.0).padding(0.0, top, 0.0, bottom).build(),
            ms = 400,
        )
        mapTick++
    }

    fun startNavigation() {
        val d = directions ?: return
        val route = d.route ?: return
        if (d.previewOnly) return
        // I3: route changes must not leave stale planner/search/flow jobs running.
        searchTask?.cancel(); searchTask = null
        suggestTask?.cancel()
        previewFlowJob?.cancel(); previewFlowJob = null
        flowUpdate?.cancel(); flowUpdate = null
        networkDedupe.clear()
        if (route.source == "apple" && !appleBasemap()) {
            notice = uiText(
                "Navigace Apple Maps potřebuje mapový podklad Apple. Přepněte vykreslování zpět na Apple Maps.",
                "Apple Maps guidance needs the Apple basemap. Switch the renderer back to Apple Maps.",
            )
            return
        }
        if (transitJourney != null) endTransitJourney()
        clearSelectedVehicle()
        closeTransitLine()
        cancelPendingRecenter()
        navPlace = null
        navPlaceToken++
        endpointPick = null
        endpointPickToken++
        if (!d.transit) lastMode = d.mode
        endCruise()
        // Guidance owns the map from here: a planner junction preview must not linger.
        discardPlannerJunctionPreview()
        clearPreview()
        measure = null
        measureFirst = null
        val n = Navigator(route, d.destination, d.stops, scope, stopDwells0 = d.dwells)
        // Roads tapped away on the plan stay avoided when the way is worked out again on the drive.
        if (d.mode == TravelMode.DRIVE) n.avoid = d.avoid
        nav = n
        alternativesOverview = false
        n.onStopAdded = {
            if (nav === n) {
                rememberTrip(n)
                navPlace = null
                navPlaceToken++
            }
        }
        n.onFinished = { if (nav === n) endNavigation() }
        // A reroute or an accepted alternative is a new route identity: drop any in-flight fit and
        // end a preview that can no longer be matched to the new geometry.
        n.onRouteChanged = {
            if (nav === n) {
                // I6/H5: immediately persist the adopted route/stops/destination for recovery.
                rememberTrip(n)
                // G1 review: an adopted reroute/alternative pushes to the Live Activity now
                // (the policy bypasses its 2s throttle on the route-revision change).
                driveNote(n)
                fitGeneration++
                // D9 Drive -> Walk (and back): keep the compass heading stream in sync with
                // the adopted route's mode so walking guidance has live headings.
                location.setNavigating(true, walking = n.route.mode == TravelMode.WALK)
                if (previewIndex != null &&
                    (previewRouteId != n.route.id || previewRouteGeneration != n.routeGeneration)
                ) clearPreview()
            }
        }
        n.onAlternativesChanged = {
            if (nav === n) {
                if (n.alternativesOpen) {
                    alternativesOverview = true
                    // The explicit tap always fits once. A later candidate answer may refit only
                    // while the user has not taken manual camera ownership.
                    if (alternativesFitAllowed) {
                        alternativesFitAllowed = false
                        fitAlternativesOverview(n)
                    } else if (cameraIntents.owner == CameraOwner.OVERVIEW) {
                        fitAlternativesOverview(n)
                    }
                } else if (alternativesOverview) {
                    alternativesOverview = false
                    recenterNav()
                }
            }
        }
        n.onItineraryChanged = {
            if (nav === n) {
                rememberTrip(n)
                if (n.itinerary != null) {
                    if (itineraryFitAllowed) {
                        itineraryFitAllowed = false
                        fitItineraryOverview(n)
                    } else if (cameraIntents.owner == CameraOwner.OVERVIEW) {
                        fitItineraryOverview(n)
                    }
                } else {
                    recenterNav()
                }
            }
        }
        // In a tunnel the Navigator carries on along the route by itself: move the arrow with it.
        n.onEstimate = { f ->
            if (nav === n) {
                n.handle(f, estimated = true)
                followCamera(n, f, animated = true)
                driveNote(n)
                mapTick++
            }
        }
        resumeOffer = null
        rememberTrip(n)
        location.setNavigating(true, walking = n.route.mode == TravelMode.WALK)
        DriveSession.start(n.destination.name)
        navigationStartedAtMs = nowMillis()
        companionStart(n.destination.name)
        location.last?.let { n.handle(it); driveNote(n); followCamera(n, it, animated = false) }
    }

    fun requestAlternativeRoutes() {
        val n = nav ?: return
        alternativesFitAllowed = true
        n.requestAlternatives()
        alternativesFitAllowed = false
    }

    /** Row tap = preview only. The accepted route keeps running until an explicit confirm. */
    fun previewAlternativeRoute(index: Int) {
        val n = nav ?: return
        alternativesFitAllowed = true
        n.previewAlternative(index)
        alternativesFitAllowed = false
    }

    fun confirmAlternativeRoute() {
        nav?.confirmAlternative()
    }

    /** D2: one-tap adoption by stable candidate identity + request generation (never index). */
    fun adoptAlternativeRouteAt(index: Int) {
        val n = nav ?: return
        val candidate = n.alternativeCandidates.getOrNull(index) ?: return
        n.adoptAlternative(candidate.candidateId, n.currentAlternativeRequestId)
    }

    /** D2: map stroke/bubble tap resolution (adopt / disambiguate / keep current). */
    fun resolveAlternativeTap(candidateIds: List<String>) {
        nav?.resolveAlternativeTap(candidateIds)
    }

    fun clearAlternativeChoices() {
        nav?.clearAlternativeChoices()
    }

    /** A main route label/line tap while previewing an alternative returns to the live route. */
    fun clearAlternativePreview() {
        nav?.clearAlternativePreview()
    }

    fun dismissAlternativeRoutes() {
        nav?.dismissAlternatives()
    }

    /** Open the ordered itinerary from the guidance card; this copies only remaining stops. */
    fun openItinerary() {
        val n = nav ?: return
        itineraryFitAllowed = true
        n.openItinerary()
        itineraryFitAllowed = false
    }

    fun moveItineraryStop(from: Int, to: Int) {
        nav?.moveItineraryStop(from, to)
    }

    fun removeItineraryStop(index: Int) {
        nav?.removeItineraryStop(index)
    }

    /** C6: dwell, order preview and its explicit confirm are draft-only until Apply changes. */
    fun setItineraryDwell(index: Int, minutes: Int) {
        nav?.setItineraryDwell(index, minutes)
    }

    fun previewItineraryOptimization() {
        nav?.previewItineraryOptimization()
    }

    fun applyItineraryOptimization() {
        nav?.applyItineraryOptimization()
    }

    fun cancelItineraryOptimization() {
        nav?.cancelItineraryOptimization()
    }

    fun applyItinerary() {
        nav?.applyItinerary()
    }

    fun rebaseItinerary() {
        nav?.rebaseItinerary()
    }

    fun replaceItineraryDestination(place: Place) {
        nav?.replaceItineraryDestination(place)
    }

    fun removeItineraryDestination() {
        nav?.removeItineraryDestination()
    }

    fun promoteItineraryStopToDestination(index: Int) {
        nav?.promoteItineraryStopToDestination(index)
    }

    fun setItineraryLockFinal(lock: Boolean) {
        nav?.setItineraryLockFinal(lock)
    }

    fun addItineraryVisit(place: Place) {
        nav?.addItineraryVisit(place)
    }

    /** Stage F: open the map-first picker to add a pending visit to the draft. */
    fun startItineraryStopPick() {
        itineraryPickingStop = true
        addingStop = true
    }

    /** Stage F: open the map-first picker to replace the draft's final destination. */
    fun startItineraryDestinationPick() {
        itineraryPickingDestination = true
        addingStop = true
    }

    fun cancelItinerary() {
        nav?.cancelItinerary()
    }

    /**
     * Re-fit once the sheet's measured expanded height is known. Skipped after a manual pan so a
     * late panel measurement or candidate answer never steals the driver's camera gesture.
     */
    fun refitPlanningOverviewAfterLayout() {
        val n = nav ?: return
        // Only the overview we opened may be refreshed. A hand pan or an explicit follow/preview
        // has taken camera ownership and must not be pulled back by a late layout measurement.
        if (cameraIntents.owner != CameraOwner.OVERVIEW) return
        when {
            n.alternativesOpen -> fitAlternativesOverview(n)
            n.itinerary != null -> fitItineraryOverview(n)
        }
    }

    /** Locate one itinerary row on the map without closing the draft or changing the route. */
    fun focusItineraryStop(index: Int) {
        val n = nav ?: return
        val place = n.itinerary?.rows?.getOrNull(index)?.place ?: return
        val m = map ?: return
        n.following = false
        cameraIntents.request(CameraOwner.OVERVIEW)
        MapCam.animate(
            m,
            CameraPosition.Builder(m.cameraPosition)
                .target(place.location)
                .zoom(maxOf(m.cameraPosition.zoom, 15.0))
                .tilt(0.0)
                .bearing(0.0)
                .padding(0.0, (navHeaderHeightDp + 12f).toDouble(), 0.0, (navPanelHeightDp + 24f).toDouble())
                .build(),
            ms = 400,
        )
        mapTick++
    }

    /** G3: the watch relay session (handoff state machine lives in core). */
    var watchSessionState by mutableStateOf(WatchSessionState()); private set
    /** G4: honest CarPlay capability projection (missing entitlement in this build). */
    var carPlaySessionState by mutableStateOf(
        CarPlaySessionState(
            capability = CompanionSession.carPlayState,
            entitlementAuthorized = CompanionSession.carPlayState != CarPlayCapabilityState.MISSING_ENTITLEMENT,
        ),
    ); private set

    /** G3 review: live connection reports update the session and flush any queued payload. */
    private fun onWatchConnectionChanged(connection: WatchConnectionState) {
        var state = watchSessionState.copy(connection = connection)
        if (connection == WatchConnectionState.DISCONNECTED) {
            state = WatchHandoffCoordinator.connectionLost(state)
        }
        watchSessionState = state
        val queued = state.queuedPayload
        if (queued != null && WatchHandoffCoordinator.canPushNow(state)) {
            watchSessionState = WatchHandoffCoordinator.applied(state, queued, state.lastManeuverKey)
            CompanionSession.sendWatch(queued)
        }
        mapTick++
    }

    private fun companionStart(destination: String) {
        watchSessionState = WatchHandoffCoordinator.started(watchSessionState, destination)
            .copy(connection = CompanionSession.watchState)
        CompanionSession.startWatch()
        mapTick++
    }

    private fun companionUpdate(n: Navigator, state: TurnState) {
        if (!watchSessionState.guidanceActive) return
        val synced = watchSessionState.copy(connection = CompanionSession.watchState)
        val maneuver = n.nextManeuver
        val maneuverKey = listOfNotNull(
            maneuver?.type?.name, maneuver?.road, maneuver?.instruction,
        ).joinToString("|")
        val payload = WatchGuidancePayload(
            destination = n.destination.name,
            symbol = state.symbol,
            distance = state.distance,
            instruction = state.instruction,
            road = state.road,
            arrival = state.arrival,
            etaLabel = state.etaLabel,
            rerouting = state.rerouting,
            arrived = state.arrived,
            active = true,
            hapticCue = WatchHapticPlanner.cueFor(
                distanceMeters = n.progress?.distanceToNext,
                maneuverKey = maneuverKey,
                arrived = state.arrived,
                rerouting = state.rerouting,
                previousManeuverKey = synced.lastManeuverKey,
                previousCue = synced.lastHapticCue,
            ),
            generation = synced.generation,
        )
        watchSessionState = WatchHandoffCoordinator.applied(synced, payload, maneuverKey)
        // Only now may anything cross: reachable+activated+paired+installed (relay-gated).
        if (WatchHandoffCoordinator.canPushNow(watchSessionState)) {
            CompanionSession.sendWatch(payload)
        }
    }

    private fun companionEnd() {
        if (!watchSessionState.guidanceActive && watchSessionState.destination == null) return
        val ended = WatchHandoffCoordinator.endPayload(watchSessionState)
        watchSessionState = WatchHandoffCoordinator.guidanceEnded(watchSessionState)
        CompanionSession.endWatch()
        // An explicit inactive context so stale guidance never lingers on the watch.
        if (WatchHandoffCoordinator.canPushNow(watchSessionState.copy(connection = CompanionSession.watchState))) {
            CompanionSession.sendWatch(ended)
        }
    }

    // ---- G6 offline regions (licensed OSM road context only) ----

    private var offlineDownloadJob: Job? = null
    private var offlineDownloadRegionId: String? = null

    fun offlineViewportBounds(): SignalBounds? = map?.visibleBounds?.let {
        SignalBounds(it.latitudeNorth, it.longitudeEast, it.latitudeSouth, it.longitudeWest)
    }

    fun saveCurrentMapAreaOffline() {
        val bounds = offlineViewportBounds() ?: return
        val czech = AppSettings.appLanguage == AppLanguage.CS
        val rejection = OfflineProviderPolicy.rejectionReason(OfflineProvider.OPENSTREETMAP, bounds, czech)
        if (rejection != null) {
            notice = rejection
            mapTick++
            return
        }
        val estimate = OfflineRegionEstimator.estimate(bounds)
        val center = LatLng((bounds.north + bounds.south) / 2.0, (bounds.east + bounds.west) / 2.0)
        val region = OfflineRegion(
            id = "offline-${nowMillis()}",
            name = fmt("%.3f, %.3f", center.lat, center.lng),
            bounds = bounds,
            estimatedBytes = estimate.estimatedBytes,
        )
        settings.offlineRegions = OfflineRegionStore.upsert(settings.offlineRegions, region)
        startOfflineDownload(region.id)
        mapTick++
    }

    fun startOfflineDownload(id: String) {
        val region = OfflineRegionStore.byId(settings.offlineRegions, id) ?: return
        val czech = AppSettings.appLanguage == AppLanguage.CS
        if (!Connectivity.online) {
            val message = if (czech) {
                "Jste offline — stahování oblastí potřebuje připojení."
            } else {
                "You're offline — region downloads need a connection."
            }
            settings.offlineRegions = OfflineRegionStore.upsert(
                settings.offlineRegions, OfflineRegionStore.failed(region, message),
            )
            mapTick++
            return
        }
        val rejection = OfflineProviderPolicy.rejectionReason(OfflineProvider.OPENSTREETMAP, region.bounds, czech)
        if (rejection != null) {
            settings.offlineRegions = OfflineRegionStore.upsert(
                settings.offlineRegions, OfflineRegionStore.failed(region, rejection),
            )
            mapTick++
            return
        }
        offlineDownloadJob?.cancel()
        settings.offlineRegions = OfflineRegionStore.upsert(
            settings.offlineRegions,
            region.copy(status = OfflineRegionStatus.DOWNLOADING, progress = 0f, errorMessage = null),
        )
        mapTick++
        val job = scope.launch {
            try {
                val cells = OfflineRegionEstimator.gridCells(region.bounds)
                val wayIds = mutableSetOf<Long>()
                val cameraIds = mutableSetOf<Long>()
                val signalIds = mutableSetOf<Long>()
                var succeededCells = 0
                cells.forEachIndexed { index, cell ->
                    ensureActive()
                    if (index > 0 && cells.size > 1) delay(250)
                    val roadside = Overpass.roadside(
                        cell.south, cell.west, cell.north, cell.east,
                        speed = true, plate = true, signals = true,
                    )
                    val box = fmt("(%.5f,%.5f,%.5f,%.5f)", cell.south, cell.west, cell.north, cell.east)
                    val query = "[out:json][timeout:40];way[\"highway\"][\"maxspeed\"]$box;out body geom 12000;"
                    val data = Overpass.firstAnswer(query) { Overpass.parseWays(it) != null }
                    val cellWays = data?.let { Overpass.parseWays(it) }.orEmpty()
                    // Overpass returns null (never throws) on offline/429/504 — count real
                    // successes so an all-failed run can never masquerade as READY.
                    if (roadside != null || data != null) succeededCells++
                    if (roadside != null || cellWays.isNotEmpty()) {
                        val addWays = cellWays
                        val addCameras = roadside?.cameras.orEmpty()
                        val addSignals = roadside?.signals.orEmpty()
                        withContext(Dispatchers.IO) {
                            RoadCache.shared.add(addWays, addCameras, addSignals)
                        }
                    }
                    cellWays.forEach { wayIds.add(it.id) }
                    roadside?.cameras?.forEach { cameraIds.add(it.id) }
                    roadside?.signals?.forEach { signalIds.add(it.id) }
                    val current = OfflineRegionStore.byId(settings.offlineRegions, id) ?: return@launch
                    settings.offlineRegions = OfflineRegionStore.upsert(
                        settings.offlineRegions,
                        current.copy(
                            progress = (index + 1).toFloat() / cells.size.coerceAtLeast(1),
                            roadWayCount = wayIds.size,
                            cameraCount = cameraIds.size,
                            signalCount = signalIds.size,
                        ),
                    )
                    mapTick++
                }
                val done = OfflineRegionStore.byId(settings.offlineRegions, id) ?: return@launch
                val failureMessage = if (czech) {
                    "Stahování se nezdařilo — server je nedostupný. Zkuste to znovu později."
                } else {
                    "Download failed — the server is unavailable. Try again later."
                }
                val finished = OfflineRegionStore.finishedDownload(
                    done, succeededCells, wayIds.size, signalIds.size, cameraIds.size,
                    nowMillis(), failureMessage,
                )
                settings.offlineRegions = OfflineRegionStore.upsert(settings.offlineRegions, finished)
                if (finished.status == OfflineRegionStatus.READY) {
                    withContext(Dispatchers.IO) { RoadCache.shared.flush() }
                }
            } catch (e: CancellationException) {
                val current = OfflineRegionStore.byId(settings.offlineRegions, id)
                if (current != null) {
                    settings.offlineRegions = OfflineRegionStore.upsert(
                        settings.offlineRegions, OfflineRegionStore.cancelled(current),
                    )
                }
                throw e
            } catch (e: Exception) {
                val current = OfflineRegionStore.byId(settings.offlineRegions, id)
                if (current != null) {
                    val message = if (AppSettings.appLanguage == AppLanguage.CS) {
                        "Stahování se nezdařilo. Zkuste to znovu, až budete online."
                    } else {
                        "Download failed. Try again when you're online."
                    }
                    settings.offlineRegions = OfflineRegionStore.upsert(
                        settings.offlineRegions, OfflineRegionStore.failed(current, message),
                    )
                }
            } finally {
                // Identity guard: a cancelled predecessor's finally must never clobber
                // the job stored for the download that replaced it.
                if (offlineDownloadJob === coroutineContext[Job]) {
                    offlineDownloadJob = null
                    offlineDownloadRegionId = null
                }
                mapTick++
            }
        }
        offlineDownloadJob = job
        offlineDownloadRegionId = id
    }

    fun cancelOfflineDownload(id: String) {
        val region = OfflineRegionStore.byId(settings.offlineRegions, id) ?: return
        if (offlineDownloadJob?.isActive == true && offlineDownloadRegionId == id) {
            offlineDownloadJob?.cancel()
        } else {
            settings.offlineRegions = OfflineRegionStore.upsert(
                settings.offlineRegions, OfflineRegionStore.cancelled(region),
            )
            mapTick++
        }
    }

    fun refreshOfflineRegion(id: String) = startOfflineDownload(id)

    fun clearAllOfflineRegions() {
        if (offlineDownloadJob?.isActive == true) offlineDownloadJob?.cancel()
        settings.offlineRegions = emptyList()
        mapTick++
    }

    fun deleteOfflineRegion(id: String) {
        if (offlineDownloadJob?.isActive == true && offlineDownloadRegionId == id) {
            offlineDownloadJob?.cancel()
        }
        settings.offlineRegions = OfflineRegionStore.remove(settings.offlineRegions, id)
        mapTick++
    }

    /** G8: when the current road navigation started (trip-history duration source). */
    private var navigationStartedAtMs = 0L

    /** G7: opt-in live trip share session (local contract only — see TripSharingPolicy). */
    var liveTripShare by mutableStateOf<LiveTripShareSession?>(null); private set

    /**
     * B1: sharing-flow notices only. Scoped to the active share flow: set by share actions,
     * cleared on revoke, navigation end, search clear, or place selection change — never
     * left floating over an unrelated place sheet.
     */
    var shareNotice by mutableStateOf<String?>(null); private set

    fun startLiveTripShare(recipient: String, durationMinutes: Int?, untilArrival: Boolean) {
        val n = nav ?: return
        if (SimulationIsolationPolicy.blocksLiveSharing(simulation.active)) {
            shareNotice = if (AppSettings.appLanguage == AppLanguage.CS) {
                "Sdílení je během simulace blokováno."
            } else {
                "Sharing is blocked while simulating."
            }
            mapTick++
            return
        }
        val session = LiveTripShareCoordinator.start(
            recipient = recipient,
            destination = n.destination.name,
            durationMinutes = durationMinutes,
            untilArrival = untilArrival,
            nowMillis = nowMillis(),
            privateMode = settings.privateMode,
            generation = (liveTripShare?.generation ?: 0L) + 1L,
        )
        if (session == null) {
            shareNotice = if (settings.privateMode) {
                LiveTripShareCoordinator.blockedInPrivateMode(AppSettings.appLanguage == AppLanguage.CS)
            } else if (AppSettings.appLanguage == AppLanguage.CS) {
                "Zadejte příjemce a dobu sdílení."
            } else {
                "Choose a recipient and a sharing duration."
            }
            mapTick++
            return
        }
        liveTripShare = session
        shareNotice = LiveTripShareCoordinator.backendExplanation(AppSettings.appLanguage == AppLanguage.CS)
        mapTick++
    }

    fun clearShareNotice() {
        shareNotice = null
    }

    fun revokeLiveTripShare() {
        liveTripShare = liveTripShare?.let { LiveTripShareCoordinator.revoke(it) }
        shareNotice = null
        mapTick++
    }

    /** G4: private mode toggle - recording stops immediately and live share revokes. */
    fun setPrivateMode(on: Boolean) {
        settings.privateMode = on
        if (on) {
            liveTripShare = LiveTripShareCoordinator.applyPrivateMode(liveTripShare, true)
            if (PrivateModePolicy.clearsResumableTrip(true)) {
                settings.trip = null
                resumeOffer = null
            }
        }
        mapTick++
    }

    // ---- H5 granular privacy clear actions ----

    fun clearTripHistory() {
        settings.tripHistory = TripHistoryStore.clearAll()
        mapTick++
    }

    fun clearRecents() {
        settings.recents = emptyList()
        settings.recentPlaces = emptyList()
        mapTick++
    }

    /** Saved places/collections only; Home/Work survive unless explicitly included. */
    fun clearSavedPlacesAndCollections(clearHomeWork: Boolean = false) {
        settings.saved = emptyList()
        settings.placeCollections = emptyList()
        if (clearHomeWork) {
            settings.home = null
            settings.work = null
        }
        mapTick++
    }

    /** Map/road cache for both renderers plus downloaded offline regions; places/history untouched. */
    fun clearMapAndOfflineCache() {
        clearAllOfflineRegions()
        RoadCache.shared.clear()
        mapTick++
        // Cached file removal is a disk operation; the in-memory cache/counts already reset above.
        scope.launch(Dispatchers.IO) { RoadCache.shared.deleteFile() }
    }

    /** The exact live counts/sizes shown in the privacy confirmations. */
    fun privacyDataState(): PrivacyDataState = PrivacyDataState(
        tripHistory = settings.tripHistory.map { it.id },
        recents = settings.recents,
        recentPlaces = settings.recentPlaces.map { it.id },
        saved = settings.saved.map { it.id },
        collections = settings.placeCollections.map { it.id },
        home = settings.home?.id,
        work = settings.work?.id,
        offlineRegions = settings.offlineRegions.map { it.id },
        offlineBytes = OfflineRegionStore.totalActualBytes(settings.offlineRegions),
        mapCacheEntries = RoadCache.shared.recordCount(),
        mapCacheBytes = RoadCache.shared.cachedBytes(),
    )

    // ---- H6 onboarding ----

    fun hasReturningUserData(): Boolean = OnboardingPolicy.hasReturningUserData(
        savedPlaces = settings.saved.size,
        homeSet = settings.home != null,
        workSet = settings.work != null,
        tripHistory = settings.tripHistory.size,
        recents = settings.recents.size,
        recentPlaces = settings.recentPlaces.size,
    )

    /** Upgraded returning users are never shown onboarding and never have data reset. */
    fun reconcileOnboarding() {
        if (OnboardingPolicy.shouldAutoMarkWelcomed(settings.welcomed, hasReturningUserData())) {
            settings.welcomed = true
            mapTick++
        }
    }

    /** G12: route weather at ETA checkpoints (Open-Meteo, CC BY 4.0). */
    var routeWeather by mutableStateOf<RouteWeather?>(null); private set
    private var weatherRouteKey: String? = null
    private var weatherFetchedAt = 0L

    fun maybeFetchRouteWeather(route: Route, departureMillis: Long) {
        val budget = workBudget()
        if (!budget.allows(PollKind.WEATHER)) return
        val key = RouteWeatherPolicy.cacheBucketKey(route.id, departureMillis)
        val freshMs = budget.weatherRefreshMs.coerceAtLeast(5 * 60_000L)
        if (weatherRouteKey == key && routeWeather != null && nowMillis() - weatherFetchedAt < freshMs) return
        val dedupeKey = "weather:$key"
        if (!networkDedupe.tryStart(dedupeKey)) return
        weatherRouteKey = key
        val points = RouteWeatherPolicy.checkpoints(route.polyline, departureMillis, route.durationSeconds)
        if (points.isEmpty()) { networkDedupe.finish(dedupeKey); return }
        scope.launch {
            try {
                val fetched = RouteWeatherClient.fetch(
                    points, czech = AppSettings.appLanguage == AppLanguage.CS,
                )
                if (weatherRouteKey == key) {
                    routeWeather = fetched.copy(routeId = route.id)
                    weatherFetchedAt = nowMillis()
                    mapTick++
                }
            } finally {
                networkDedupe.finish(dedupeKey)
            }
        }
    }

    /** G13: compatible chargers near the selected route (real Overpass fetch). */
    var evChargers by mutableStateOf<List<EvCharger>>(emptyList()); private set
    private var evChargeRouteKey: String? = null
    private var evFetchedAt = 0L

    fun setEvProfile(profile: EvVehicleProfile?) {
        settings.evProfile = profile
        mapTick++
    }

    fun refreshEvChargers(route: Route) {
        val budget = workBudget()
        if (!budget.allows(PollKind.EV)) return
        if (evChargeRouteKey == route.id && evChargers.isNotEmpty() &&
            nowMillis() - evFetchedAt < budget.evRefreshMs.coerceAtLeast(60_000L)) return
        val dedupeKey = "ev:${route.id}"
        if (!networkDedupe.tryStart(dedupeKey)) return
        evChargeRouteKey = route.id
        val bounds = SignalBounds(
            north = route.polyline.maxOf { it.lat } + 0.05,
            east = route.polyline.maxOf { it.lng } + 0.05,
            south = route.polyline.minOf { it.lat } - 0.05,
            west = route.polyline.minOf { it.lng } - 0.05,
        )
        scope.launch {
            try {
                val box = fmt("(%.5f,%.5f,%.5f,%.5f)", bounds.south, bounds.west, bounds.north, bounds.east)
                val query = "[out:json][timeout:40];" +
                    "(node[\"amenity\"=\"charging_station\"]$box;way[\"amenity\"=\"charging_station\"]$box;);" +
                    "out center tags 12000;"
                val data = runCatching {
                    Overpass.firstAnswer(query) { EvCharging.parseOverpassChargers(it, route.polyline).isNotEmpty() }
                }.getOrNull()
                if (evChargeRouteKey != route.id) return@launch
                evChargers = data?.let { EvCharging.parseOverpassChargers(it, route.polyline) }.orEmpty()
                evFetchedAt = nowMillis()
                mapTick++
            } finally {
                networkDedupe.finish(dedupeKey)
            }
        }
    }

    /** G8: record the finished road trip locally (private/simulated/short rules in core). */
    private fun recordCompletedTrip(n: Navigator) {
        // G20 isolation: simulated drives never enter history (belt-and-braces with shouldRecord).
        if (SimulationIsolationPolicy.blocksTripHistory(simulation.active, simulatedTrip = simulation.active)) return
        val endedAt = nowMillis()
        val distance = n.progress?.alongMeters ?: if (n.arrived) n.route.distanceMeters else 0.0
        if (!TripHistoryStore.shouldRecord(settings.privateMode, DemoScript.active, distance, n.arrived)) return
        val startedAt = navigationStartedAtMs.takeIf { it > 0L } ?: (endedAt - (n.route.durationSeconds * 1000).toLong())
        val origin = n.route.polyline.firstOrNull()
        val entry = TripHistoryEntry(
            id = "trip-$endedAt",
            startedAtMillis = startedAt,
            endedAtMillis = endedAt,
            mode = TripHistoryEntry.fromTravelMode(n.route.mode),
            originName = origin?.let { fmt("%.4f, %.4f", it.lat, it.lng) } ?: "",
            destinationName = n.destination.name,
            distanceMeters = distance,
            durationSeconds = ((endedAt - startedAt) / 1000.0).coerceAtLeast(0.0),
            routeSummary = n.route.summary ?: "",
            routeSample = TripHistoryStore.sampleRoute(n.route.polyline, distance),
        )
        settings.tripHistory = TripHistoryStore.record(settings.tripHistory, entry)
    }

    /** G8: record a completed transit journey (mode key TRANSIT). */
    private fun recordCompletedTransitTrip(state: TransitJourneyState) {
        val trip = state.plan.trip
        val distance = Geo.length(trip.path).takeIf { it > 0.0 }
            ?: trip.legs.sumOf { it.distanceMeters }
        if (!TripHistoryStore.shouldRecord(settings.privateMode, DemoScript.active, distance, arrived = true)) return
        val entry = TripHistoryEntry(
            id = "trip-${nowMillis()}",
            startedAtMillis = state.startedAt,
            endedAtMillis = nowMillis(),
            mode = TripHistoryEntry.TRANSIT_MODE,
            originName = state.plan.phases.firstOrNull()?.fromName ?: "",
            destinationName = state.plan.destination?.name
                ?: state.plan.phases.lastOrNull()?.toName ?: "",
            distanceMeters = distance,
            durationSeconds = state.plan.totalSeconds,
            routeSummary = state.plan.rides.joinToString("+") { it.line },
            routeSample = TripHistoryStore.sampleRoute(trip.path, distance),
        )
        settings.tripHistory = TripHistoryStore.record(settings.tripHistory, entry)
    }

    // ---- G16/G17 GPX import & export ----

    /** Imported GPX preview (track following only — never turn-by-turn guidance). */
    var gpxPreview by mutableStateOf<GpxDocument?>(null); private set

    fun importGpx(xml: String, fallbackName: String? = null) {
        when (val result = GpxParser.parse(xml)) {
            is GpxParseResult.Ok -> {
                val doc = result.document
                gpxPreview = if (fallbackName.isNullOrBlank() || !doc.name.isNullOrBlank()) {
                    doc
                } else {
                    doc.copy(name = fallbackName)
                }
                val bounds = doc.bounds
                if (bounds != null) {
                    frame(
                        listOf(
                            LatLng(bounds.north, bounds.west),
                            LatLng(bounds.south, bounds.east),
                        ),
                    )
                }
                mapTick++
            }
            is GpxParseResult.Error -> {
                notice = GpxParser.errorText(
                    result.kind, AppSettings.appLanguage == AppLanguage.CS,
                )
                mapTick++
            }
        }
    }

    fun clearGpxPreview() {
        gpxPreview = null
        mapTick++
    }

    fun routeToGpxStart() {
        val first = gpxPreview?.allPoints?.firstOrNull() ?: return
        openDirections(
            Place(
                id = "gpx-start:${first.lat},${first.lng}",
                name = gpxPreview?.name ?: "GPX",
                location = first, source = "gpx",
            ),
        )
    }

    fun exportRouteGpx(route: Route, stripSensitiveMetadata: Boolean = true) {
        shareGpxXml(GpxExporter.exportRoute(route, stripSensitiveMetadata), "kite-route.gpx")
    }

    fun exportTripGpx(entry: TripHistoryEntry, stripSensitiveMetadata: Boolean = true) {
        if (entry.routeSample.isEmpty()) {
            notice = if (AppSettings.appLanguage == AppLanguage.CS) {
                "Tato cesta nemá uloženou geometrii trasy."
            } else {
                "This trip has no recorded route geometry to export."
            }
            mapTick++
            return
        }
        shareGpxXml(GpxExporter.exportTrip(entry, stripSensitiveMetadata), "kite-trip.gpx")
    }

    private fun shareGpxXml(xml: String, fileName: String) {
        scope.launch {
            val path = cacheDir() + "/shared/$fileName"
            withContext(Dispatchers.IO) { Disk.write(path, xml.encodeToByteArray()) }
            Phone.shareFile(path, "application/gpx+xml", fileName)
        }
    }

    // ---- G18 place collections ----

    fun createPlaceCollection(name: String) {
        if (name.isBlank()) return
        settings.placeCollections = PlaceCollectionStore.create(
            settings.placeCollections, name, "col-${nowMillis()}",
        )
        mapTick++
    }

    fun renamePlaceCollection(id: String, name: String) {
        if (name.isBlank()) return
        settings.placeCollections = PlaceCollectionStore.rename(settings.placeCollections, id, name)
        mapTick++
    }

    fun movePlaceCollection(id: String, up: Boolean) {
        settings.placeCollections = if (up) {
            PlaceCollectionStore.moveUp(settings.placeCollections, id)
        } else {
            PlaceCollectionStore.moveDown(settings.placeCollections, id)
        }
        mapTick++
    }

    fun assignPlaceToCollection(placeId: String, collectionId: String?) {
        settings.placeCollections = if (collectionId == null) {
            PlaceCollectionStore.removePlace(settings.placeCollections, placeId)
        } else {
            PlaceCollectionStore.assignPlace(settings.placeCollections, placeId, collectionId)
        }
        mapTick++
    }

    /** Delete a collection; places are preserved unless [deletePlacesToo] is explicit. */
    fun deletePlaceCollection(id: String, deletePlacesToo: Boolean = false) {
        val doomed = PlaceCollectionStore.placesToDelete(settings.placeCollections, id, deletePlacesToo)
        settings.placeCollections = PlaceCollectionStore.deleteCollection(
            settings.placeCollections, id, deletePlacesToo,
        )
        if (doomed.isNotEmpty()) {
            settings.saved = settings.saved.filterNot { it.id in doomed }
        }
        mapTick++
    }

    // ---- G19 travel-mode hysteresis ----

    private val borderHysteresis = BorderHysteresisTracker()
    private var lastTravelFix: LatLng? = null

    private fun updateTravelMode(f: Fix) {
        if (AppSettings.travelMode != TravelModeSetting.AUTO) {
            AppSettings.travelImperialOverride = null
            lastTravelFix = f.coord
            return
        }
        val previous = lastTravelFix
        val moved = previous?.distanceTo(f.coord) ?: 0.0
        lastTravelFix = f.coord
        val current = AppSettings.travelImperialOverride
            ?: TravelModeResolver.isImperialCountry(systemCountry())
        val next = borderHysteresis.update(systemCountry(), moved, nowMillis(), current)
        if (AppSettings.travelImperialOverride == null || next != current) {
            AppSettings.travelImperialOverride = next
            mapTick++
        }
    }

    // ---- G20 planned-route simulation ----

    var simulation by mutableStateOf(RouteSimulationState()); private set
    private var simulationJob: Job? = null

    /** G20: live incident controls/actions are closed while a simulation owns guidance. */
    val incidentReportingBlocked: Boolean
        get() = SimulationIsolationPolicy.blocksIncidentReporting(simulation.active)

    /** Explicitly user-started from a planned route; never from live GPS. */
    fun startRouteSimulation() {
        val d = directions ?: return
        val route = d.route ?: return
        if (nav != null || simulation.active || d.transit) return
        val n = Navigator(route, d.destination, d.stops, scope, quiet = true, simulated = true)
        wazeInfo = null
        simulation = RouteSimulationEngine.started(d.destination.name, route.id)
        nav = n
        n.onFinished = { if (nav === n) stopRouteSimulation() }
        n.onRouteChanged = { mapTick++ }
        navigationStartedAtMs = nowMillis()
        location.setNavigating(true, walking = route.mode == TravelMode.WALK)
        var last = elapsedRealtime()
        simulationJob = scope.launch {
            while (isActive && simulation.active) {
                delay(100)
                val tick = elapsedRealtime()
                val delta = tick - last
                last = tick
                if (simulation.paused) continue
                val (next, step) = RouteSimulationEngine.step(
                    route.polyline, route.durationSeconds, simulation, delta,
                )
                simulation = next
                if (step != null) {
                    val synthetic = Fix(
                        lat = step.position.lat, lng = step.position.lng,
                        accuracy = 5.0, speed = step.speedMps, course = step.bearing,
                        altitude = 0.0, timeMillis = nowMillis(), elapsedMs = tick,
                    )
                    n.handle(synthetic)
                    if (nav === n) {
                        // Keep the camera on the simulated vehicle, not frozen at the route start.
                        followCamera(n, synthetic, animated = true)
                        mapTick++
                    }
                    if (step.finished) {
                        stopRouteSimulation()
                        break
                    }
                }
            }
        }
        mapTick++
    }

    fun toggleSimulationPause() {
        simulation = RouteSimulationEngine.toggledPause(simulation)
        mapTick++
    }

    fun cycleSimulationSpeed() {
        simulation = RouteSimulationEngine.cycledSpeed(simulation)
        mapTick++
    }

    /** Clean exit: ticker cancelled, simulated navigator stopped, prior state restored. */
    fun stopRouteSimulation() {
        simulationJob?.cancel()
        simulationJob = null
        simulation = RouteSimulationEngine.stopped(simulation)
        showNavSettings = false
        addingNavStop = false
        navPlace = null
        navPlaceToken++
        alternativesOverview = false
        cancelPendingRecenter()
        nav?.stop()
        nav = null
        clearPreview()
        glide.stop()
        location.setNavigating(false)
        navigationStartedAtMs = 0L
        mapTick++
    }

    fun endNavigation() {
        // G20: the standard End button must end a simulation cleanly, not leave the real GPS
        // blocked and the ticker alive. Only the simulated navigator is torn down — the planned
        // route, history, sharing and parking stay exactly as they were.
        if (simulation.active) {
            stopRouteSimulation()
            return
        }
        // D6 overlays opened over guidance must never outlive the guidance itself.
        showNavSettings = false
        addingNavStop = false
        shareNotice = null
        if (transitJourney != null) {
            endTransitJourney()
            return
        }
        cancelPendingRecenter()
        nav?.cancelStopAdd()
        navPlace = null
        navPlaceToken++
        alternativesOverview = false
        // G7/G8: record the finished trip locally, then stop any live share session.
        nav?.let { ended ->
            recordCompletedTrip(ended)
            liveTripShare = liveTripShare?.let { LiveTripShareCoordinator.onTripEnded(it) }
        }
        nav?.stop()
        glide.stop()
        nav = null
        previewFlowJob?.cancel(); previewFlowJob = null
        flowUpdate?.cancel(); flowUpdate = null
        searchTask?.cancel(); searchTask = null
        suggestTask?.cancel()
        networkDedupe.clear()
        clearPreview()
        settings.trip = null
        location.setNavigating(false)
        DriveSession.stop()
        companionEnd()
        navigationStartedAtMs = 0L
        directions = null
        showSteps = false
        browseLook = MapLook.NORTH
        browseFollowing = false
        resetCamera()
        mapTick++
    }

    /** The live instruction index among the steps the banner actually shows. */
    private fun shownSteps(n: Navigator): List<Int> = n.route.maneuvers.indices.filter {
        val m = n.route.maneuvers[it]
        !m.silent && !m.leavesRoundabout
    }

    fun previewPosition(n: Navigator, index: Int): Pair<Int, Int> {
        val steps = shownSteps(n)
        return (steps.indexOf(index) + 1) to steps.size
    }

    private fun liveStep(n: Navigator, steps: List<Int>): Int {
        val next = n.progress?.nextIndex ?: return 0
        val i = steps.indexOfFirst { it >= next }
        return if (i >= 0) i else steps.lastIndex.coerceAtLeast(0)
    }

    fun previewManeuver(step: Int) {
        val n = nav ?: return
        val steps = shownSteps(n)
        if (steps.isEmpty()) return
        val live = liveStep(n, steps)
        val current = previewIndex
            ?.takeIf { previewRouteId == n.route.id && previewRouteGeneration == n.routeGeneration }
            ?.let { steps.indexOf(it) } ?: live
        val next = (current + step).coerceIn(live, steps.lastIndex)
        if (step < 0 && current <= live) {
            if (previewIndex != null) endManeuverPreview(recenter = true)
            return
        }
        if (step > 0 && current >= steps.lastIndex) return
        if (next <= live) {
            endManeuverPreview(recenter = true)
            return
        }
        if (next == live && previewIndex == null) return
        previewIndex = steps[next]
        n.previewing = true
        previewRouteId = n.route.id
        previewRouteGeneration = n.routeGeneration
        previewManual = false
        cameraIntents.request(CameraOwner.PREVIEW)
        n.following = false
        // A step swipe is explicit: it ends a hand-rotated view and applies the new approach heading.
        framePreview(n, steps[next])
    }

    /**
     * Stage D: tap an actual upcoming-step row to focus **that** maneuver directly —
     * by its real route index, never by advancing a guessed number of rows from the
     * current preview. Stale rows (reroute/generation change, already passed, or not
     * in the shown set) are dropped without touching guidance: progress, voice and
     * alerts continue on the live route, and tapping never advances it. The existing
     * return-to-guidance paths (recenter, back past the live step, gesture) apply.
     */
    /** E3: a tap captured against an older route generation must never preview on the new route. */
    fun previewManeuverAt(index: Int, generation: Long) {
        val n = nav ?: return
        if (generation != n.routeGeneration) return
        previewManeuverAt(index)
    }

    fun previewManeuverAt(index: Int) {
        val n = nav ?: return
        if (previewRouteId != null &&
            (previewRouteId != n.route.id || previewRouteGeneration != n.routeGeneration)
        ) {
            clearPreview()
        }
        val steps = shownSteps(n)
        val live = liveStep(n, steps)
        val target = UpcomingSteps.previewTarget(steps, live, index) ?: return
        previewIndex = target
        n.previewing = true
        previewRouteId = n.route.id
        previewRouteGeneration = n.routeGeneration
        previewManual = false
        cameraIntents.request(CameraOwner.PREVIEW)
        n.following = false
        framePreview(n, target)
    }

    /** Recenter the previewed junction without leaving the preview. */
    fun recenterPreview() {
        val n = nav ?: return
        val i = previewIndex ?: return
        previewManual = false
        framePreview(n, i)
    }

    fun endManeuverPreview(recenter: Boolean) {
        fitGeneration++
        clearPreview()
        val n = nav ?: return
        if (recenter) followLatestFreshOrWait(n)
    }

    private fun clearPreview() {
        previewIndex = null
        nav?.previewing = false
        previewRouteId = null
        previewRouteGeneration = 0L
        previewManual = false
    }

    /** The user moved the map during a preview: a stale camera command must not pull it back. */
    fun onPreviewGesture() {
        if (previewIndex != null) {
            previewManual = true
            fitGeneration++
            cameraIntents.request(CameraOwner.MANUAL)
        }
    }

    /** A manual pan/pinch/rotate while planning owns the map until the next explicit planning action. */
    fun onPlanningGesture() {
        // F2: any manual camera move during exact-trip inspection locks out auto-refits
        // (late replies, refreshes and vehicle updates must not pull the camera back).
        if (transitLine != null && !transitLineManualCamera) {
            transitLineManualCamera = true
            fitGeneration++
        }
        // The user's new view supersedes an old "waiting for location" tap. This happens before any
        // list/sheet state change, so a late fix cannot pull the map back.
        planningGestureAt = elapsedRealtime()
        cameraIntents.request(CameraOwner.MANUAL)
        if (recenterIntent.waiting) recenterIntent.onManualGesture()
        if (nav == null) {
            routeFrameRequest.invalidate()
            plannerFitAllowed = false
            firstFixCenterAllowed = false
            fitGeneration++
            pendingRouteFit = false
            pendingRouteFitExplicit = false
        }
        if (searchAnchor != null) scheduleSearchHereCheck()
    }

    /**
     * Native-style preview: the direction of arrival points up, the junction sits in the centre of
     * the free viewport and the approach/exit are fitted inside the measured top/bottom insets.
     * The bearing is one camera value, applied with the padding, so a later heading change cannot
     * silently reset or double the inset.
     */
    private fun framePreview(n: Navigator, index: Int) {
        val mapHandle = map ?: return
        val m = n.route.maneuvers.getOrNull(index) ?: return
        val line = n.route.polyline
        if (line.size < 2) return
        val (anchorAlong, anchor) = previewAnchor(n, index) ?: return
        val cum = Geo.cumulative(line)
        val total = cum.last()
        // Roundabout: keep the entry, the circulating part and the requested exit in one frame.
        val exit = if (m.type == ManeuverType.ROUNDABOUT && m.leavesRoundabout.not()) {
            n.route.maneuvers.drop(index + 1).firstOrNull { it.leavesRoundabout && it.alongMeters > anchorAlong }
        } else null
        val after = when {
            exit != null -> min(total, exit.alongMeters + 45.0)
            m.type == ManeuverType.ARRIVE -> min(total, anchorAlong + 120.0)
            else -> min(total, anchorAlong + 150.0)
        }
        val piece = Geo.slice(line, max(0.0, anchorAlong - 90.0), after, cum)
        if (piece.size < 2) return
        val top = (navHeaderHeightDp + 12f).toInt()
        val bottom = (navPanelHeightDp + 62f).toInt()
        val freeHeight = (mapHeightDp - top - bottom).coerceAtLeast(160f)
        val current = mapHandle.cameraPosition
        val bearing = PreviewCamera.arrivalBearing(line, anchorAlong, m.bearingBefore) ?: current.bearing
        val frame = PreviewCamera.frame(piece, anchor, bearing, mapWidthDp, freeHeight)
        // Every explicit swipe/recentre invalidates the previous fit; a new camera animation also
        // cancels the old one inside the renderer.
        fitGeneration++
        MapCam.animate(
            mapHandle,
            CameraPosition.Builder()
                .target(frame.target)
                .zoom(frame.zoom)
                .bearing(frame.bearing)
                .tilt(0.0)
                .build(),
            padding = intArrayOf(0, top, 0, bottom),
            // Reduce Motion: the same direction-aware framing, applied without travel.
            ms = if (reduceMotionEnabled()) 0 else FollowReturn.DURATION_MS,
        )
    }

    /** The same local junction anchor for the camera and the highlighted line, never a parallel branch. */
    private fun previewAnchor(n: Navigator, index: Int): Pair<Double, LatLng>? {
        val m = n.route.maneuvers.getOrNull(index) ?: return null
        val line = n.route.polyline
        if (line.size < 2) return null
        val cum = Geo.cumulative(line)
        val total = cum.last()
        val projected = Geo.projectNear(m.location, line, cum, m.alongMeters, 90.0)
        val along = (if (projected.offset <= 35.0) projected.along else m.alongMeters).coerceIn(0.0, total)
        return along to Geo.point(line, along, cum)
    }

    fun recenterNav() {
        val n = nav ?: return
        if (previewIndex != null) {
            endManeuverPreview(recenter = true)
            return
        }
        fitGeneration++ // an in-flight overview/two-finger fit must not overwrite this tap
        followLatestFreshOrWait(n)
    }

    /**
     * Explicit "back to follow" with a visible state. An old fix is not restored as here-now: follow
     * is armed and the next fresh fix moves the camera. A manual pan clears this state.
     */
    private fun followLatestFreshOrWait(n: Navigator) {
        glide.returnToLocation(reduceMotionEnabled())
        n.following = true
        cameraIntents.request(CameraOwner.FOLLOW)
        val f = location.last?.takeIf { recenterModel(it)?.fresh == true }
        // With no fresh fix the waiting intent stays armed; the one GPS status card explains it.
        if (f != null) followCamera(n, f, animated = true)
    }

    /** Show the whole remaining trip; the camera stops following until re-centered. */
    fun overviewNav() {
        val n = nav ?: return
        clearPreview()
        n.following = false
        cameraIntents.request(CameraOwner.OVERVIEW)
        val line = n.progress?.let { Geo.slice(n.route.polyline, it.alongMeters, Geo.length(n.route.polyline)) } ?: n.route.polyline
        frame(line, bottomFraction = 0.25f, top = 200)
    }

    /**
     * Stage D planning overview: the accepted remaining line plus every viable candidate in the
     * free map area. It never adopts a route or starts another session.
     */
    private fun fitAlternativesOverview(n: Navigator) {
        if (nav !== n) return
        val total = Geo.length(n.route.polyline)
        val remaining = n.progress?.let { Geo.slice(n.route.polyline, it.alongMeters, total) } ?: n.route.polyline
        // Every viable candidate stays in the planning overview; preview only changes emphasis.
        val points = remaining + n.alternativeCandidates.flatMap { it.route.polyline }
        if (points.isEmpty()) return
        n.following = false
        frame(
            points,
            top = (navHeaderHeightDp + 12f).toInt(),
            bottom = (navPanelHeightDp + 24f).toInt(),
            left = 36,
            right = 36,
        )
    }

    /** Ordered next stops plus the retained final destination, fitted behind the itinerary card. */
    private fun fitItineraryOverview(n: Navigator) {
        val draft = n.itinerary ?: return
        val points = buildList {
            (location.last?.coord ?: n.progress?.snapped)?.let(::add)
            draft.stops.forEach { add(it.location) }
            add(draft.destination.location)
        }
        if (points.isEmpty()) return
        n.following = false
        frame(
            points,
            top = (navHeaderHeightDp + 12f).toInt(),
            bottom = (navPanelHeightDp + 24f).toInt(),
            left = 36,
            right = 36,
        )
    }

    private var lastKnownOnline = Connectivity.online

    /**
     * G5: Connectivity.online transition observer (also checked on every fix). On
     * false→true the Navigator emits its single safe reconnect action.
     */
    fun onConnectivityObserved() {
        val online = Connectivity.online
        // G20 isolation: no live-probe refresh while a simulation owns navigation.
        if (SimulationIsolationPolicy.blocksLiveProbes(simulation.active)) {
            lastKnownOnline = online
            return
        }
        if (online != lastKnownOnline) {
            lastKnownOnline = online
            nav?.onConnectivityChanged(online)
        }
        // Even without an observed edge, fixes sync the tracker to the live flag.
        nav?.let { n ->
            if (n.offlineGuidance.online != online) n.onConnectivityChanged(online)
        }
    }

    private fun locationChanged(f: Fix) {
        // G20 isolation: while a simulation owns navigation, real GPS fixes never steer it.
        if (SimulationIsolationPolicy.blocksRealGps(simulation.active)) return
        PerformanceProfiler.recordGpsAccepted()
        onConnectivityObserved()
        updateTravelMode(f)
        // An explicit "centre on me" may legitimately accept a fresh approximate fix even when the
        // route planner must not use it. Consume that intent before the route-fix gate.
        val recentered = tryApplyPendingRecenter()
        if (!f.usableForRoute) return
        if (transitJourney != null) {
            val current = nav
            current?.handle(f)
            val active = nav
            if (active != null && transitJourney != null) followCamera(active, f, animated = true)
            refreshTransitRideStatus()
            mapTick++
            return
        }
        if (location.reducedAccuracy || f.accuracy > 200) areaRisk = null
        val n = nav ?: run {
            cruiseCheck(f)
            if (!recentered) followBrowse(f, entering = false)
            debugPuck(null, f)
            return
        }
        n.handle(f)
        if (previewIndex != null &&
            (previewRouteId != n.route.id || previewRouteGeneration != n.routeGeneration)
        ) clearPreview()
        // A previewed instruction that has now been driven past: return to live guidance once.
        val pi = previewIndex
        if (pi != null && previewRouteId == n.route.id && previewRouteGeneration == n.routeGeneration) {
            val next = n.progress?.nextIndex
            if (n.arrived || (next != null && next > pi)) endManeuverPreview(recenter = true)
        }
        followCamera(n, f, animated = true)
        debugPuck(n, f)
        tripCheck(n)
        driveNote(n)
        mapTick++
    }

    /**
     * Driving with no route: after a few seconds above about 15 mph with nothing open, switch to the
     * driving view (speed, limit, cameras, road name). Opening a place or a route, or parking, ends it.
     */
    private fun cruiseCheck(f: Fix) {
        cruise?.let { c ->
            if (directions != null || selected != null || results.isNotEmpty()) { endCruise(); return }
            c.handle(f)
            mapTick++
            return
        }
        // After the ✕, wait until the car has stood still a minute before offering it again.
        if (cruiseClosed) {
            if (f.speedKnown && f.speed < 1.5) {
                val t = cruiseClosedStill ?: f.timeMillis.also { cruiseClosedStill = it }
                if (f.timeMillis - t > 60_000) cruiseClosed = false
            } else cruiseClosedStill = null
            return
        }
        if (!settings.autoDrive || tab != AppTab.MAP || directions != null || selected != null || results.isNotEmpty() || picking != null) {
            movingSince = null
            return
        }
        val (go, since) = Cruise.shouldStart(f, movingSince)
        movingSince = since
        if (go) startCruise(f)
    }

    private fun startCruise(f: Fix) {
        val c = Cruise(scope)
        cruise = c
        c.onParked = { if (cruise === c) endCruise() }
        movingSince = null
        location.setNavigating(true)
        browseLook = MapLook.TILTED
        browseFollowing = true
        showLayers = false
        c.handle(f)
        followBrowse(f, entering = true)
        mapTick++
    }

    /** Back to the map; [closed] is the ✕, which keeps it away until the next stop. */
    fun endCruise(closed: Boolean = false) {
        val c = cruise ?: return
        c.stop()
        cruise = null
        movingSince = null
        if (closed) { cruiseClosed = true; cruiseClosedStill = null }
        if (nav == null) {
            location.setNavigating(false)
            browseLook = MapLook.NORTH
            browseFollowing = false
            if (directions == null && selected == null) resetCamera()
        }
        mapTick++
    }

    fun recenterCruise() {
        if (cruise == null) return
        val f = location.last ?: return
        browseFollowing = true
        followBrowse(f, entering = true)
    }

    /** The next turn and arrival time on the lock screen: Android's drive notification, the iPhone's Live Activity. */
    private fun driveNote(n: Navigator) {
        // G20 isolation: simulated drives never reach the Lock Screen / Watch.
        if (SimulationIsolationPolicy.blocksLiveProbes(simulation.active)) return
        // G1 review: rerouting/arrival must push even before progress exists.
        if (n.progress == null && !n.rerouting && !n.arrived) return
        val state = TurnStates.of(n)
        DriveSession.show(state)
        companionUpdate(n, state)
    }

    private fun tripCheck(n: Navigator) {
        if (simulation.active) return
        if (n.arrived) {
            if (settings.trip != null) settings.trip = null
        } else if (nowMillis() - tripSavedAt > 60_000 || settings.trip?.stops?.size != n.stops.size) {
            rememberTrip(n)
        }
    }

    /**
     * The next maneuver that changes anything for the driver (turn/ramp/roundabout/U-turn),
     * from the tracker's next index. Straight-through road-name steps, departures and the
     * arrival itself are not camera actions. Returns (index, maneuver) or null.
     */
    private fun nextActionable(n: Navigator, alongMeters: Double?): Pair<Int, Maneuver>? {
        val from = n.progress?.nextIndex ?: 0
        val list = n.route.maneuvers
        for (i in from until list.size) {
            val m = list[i]
            if (m.silent) continue
            if (m.type == ManeuverType.STRAIGHT || m.type == ManeuverType.DEPART ||
                m.type == ManeuverType.ARRIVE || m.type == ManeuverType.UNKNOWN
            ) continue
            return i to m
        }
        return null
    }

    private fun followCamera(n: Navigator, f: Fix, animated: Boolean) {
        val p = n.progress
        // Stage D: while follow owns the camera, driving uses the hysteresis band policy
        // keyed by route+generation+next-action identity (a passed step or reroute
        // reclassifies cleanly; jitter inside a band cannot pump the zoom). Manual pan,
        // overview, alternatives/itinerary and maneuver preview all hold other camera
        // owners and never advance the policy — the plain NavZoom curve applies there,
        // exactly as before. Walking/cycling keep their continuous profiles.
        val followOwned = n.following && cameraIntents.owner == CameraOwner.FOLLOW &&
            previewIndex == null
        val view = if (followOwned && n.route.mode == TravelMode.DRIVE) {
            val action = nextActionable(n, p?.alongMeters)
            val policyKey = "${n.route.id}:${n.routeGeneration}:${action?.first ?: -1}:" +
                (action?.second?.alongMeters?.toInt() ?: 0)
            driveCameraPolicy.view(
                key = policyKey,
                speed = f.speed,
                toNextAction = action?.let { max(0.0, it.second.alongMeters - (p?.alongMeters ?: 0.0)) },
                nextType = action?.second?.type,
                reduceMotion = reduceMotionEnabled(),
            ).applying(settings.mapZoom, settings.driveLook)
        } else {
            // Further out on long stretches, closer in and flatter just before a turn (see NavZoom).
            // Then the zoom setting (Closer, Normal, Wider) and the 3D, 2D or north-up button.
            NavZoom.view(f.speed, p?.distanceToNext, n.nextManeuver?.type, n.route.mode)
                .applying(settings.mapZoom, settings.driveLook)
        }
        glide.look = settings.driveLook
        glide.fix(n, f, view.across, view.pitch, jump = !animated)
    }

    private var lastPuckLogAt = 0L

    /**
     * Debug only: the same fix's age, accuracy, permission, renderer source, snap distance, camera
     * offset, projected puck and the free viewport edges. Counts and metres only; no coordinates.
     */
    private fun debugPuck(n: Navigator?, f: Fix) {
        if (!isDebugBuild) return
        val now = elapsedRealtime()
        if (now - lastPuckLogAt < 2_000) return
        val m = map ?: return
        lastPuckLogAt = now
        val shown = glide.displayedCoord ?: f.coord
        val screen = m.toScreenLocation(shown)
        val top = navHeaderHeightDp.toDouble()
        val bottom = (mapHeightDp - navPanelHeightDp).toDouble()
        val safe = screen != null && screen.x in 0f..mapWidthDp && screen.y.toDouble() in top..bottom
        val snap = n?.progress?.offsetMeters?.let { fmt("%.1f", it) } ?: "none"
        val look = if (n != null) settings.driveLook.name else browseLook.name
        val xy = screen?.let { fmt("%.0f,%.0f", it.x, it.y) } ?: "none"
        val raw = location.coreLocationLast
        klog("KitePuck", "engine=${settings.mapEngine.name} look=$look source=${if (m.drawsOwnNavPuck) "native" else "compose"} " +
            "age=${fmt("%.1f", f.ageMs / 1000.0)}s acc=${fmt("%.0f", f.accuracy)}m auth=${location.authorized} " +
            "rawAge=${raw?.let { fmt("%.1f", it.ageMs / 1000.0) } ?: "-"}s rawAcc=${raw?.let { fmt("%.0f", it.accuracy) } ?: "-"}m " +
            "reduced=${location.reducedAccuracy} reject=${location.lastRejection?.name ?: "-"} " +
            "snap=${snap}m camOffset=${fmt("%.0f", m.cameraPosition.target.distanceTo(shown))}m " +
            "screen=$xy free=${fmt("%.0f..%.0f", top, bottom)} safe=$safe routePts=${n?.route?.polyline?.size ?: 0}")
    }

    /** The map button while driving: 3D, then 2D, then north up. Kept for the next drive. */
    fun cycleDriveLook() {
        settings.driveLook = settings.driveLook.next
        val n = nav ?: return
        glide.look = settings.driveLook
        // A style change must not steal a map the user moved by hand. Only an active follow applies it now.
        if (!n.following) return
        location.last?.takeIf { recenterModel(it)?.fresh == true }?.let { followCamera(n, it, animated = true) }
    }

    /**
     * The map button off a route. North up with the map turned by hand: face north first, like the
     * compass it replaces. Otherwise on to the next of 3D, 2D and north up.
     */
    /** Explicit display-mode choice from the Layers grid; never confuses a travel mode with a basemap. */
    fun setBrowseLook(look: MapLook) {
        if (look == browseLook) return
        if (recenterIntent.waiting) cancelPendingRecenter()
        if (look == MapLook.NORTH) {
            browseLook = look
            browseFollowing = false
            resetCamera()
            return
        }
        browseLook = look
        val loc = location.last
        if (loc == null) {
            if (location.denied) LocationService.openSettings() else location.start()
            return
        }
        browseFollowing = true
        followBrowse(loc, entering = true)
    }

    fun cycleBrowseLook() {
        if (recenterIntent.waiting) cancelPendingRecenter()
        if (browseLook == MapLook.NORTH && mapHeading != 0.0) {
            map?.let { m -> MapCam.animate(m, CameraPosition.Builder(m.cameraPosition).bearing(0.0).build(), ms = 300) }
            return
        }
        browseLook = browseLook.next
        if (browseLook == MapLook.NORTH) {
            browseFollowing = false
            resetCamera()
            return
        }
        val loc = location.last
        if (loc == null) {
            if (location.denied) LocationService.openSettings() else location.start()
            return
        }
        browseFollowing = true
        followBrowse(loc, entering = true)
    }

    /**
     * In 3D or 2D off a route, keeps you in the middle with the map facing the way you're going, as you
     * move. Pinching to zoom is kept; dragging the map, or opening a place, stops it until Centre on me.
     */
    private fun followBrowse(f: Fix, entering: Boolean) {
        val m = map ?: return
        if (!browseFollowing || browseLook == MapLook.NORTH || nav != null) return
        if (!entering && (selected != null || results.isNotEmpty() || directions != null)) return
        val course = if (f.courseKnown && f.speed > 2) f.course else m.cameraPosition.bearing
        val tilted = browseLook == MapLook.TILTED
        val zoom = if (entering) MapCam.zoomFor(if (tilted) 700.0 else 900.0, f.lat, mapWidthDp) else m.cameraPosition.zoom
        val tilt = if (tilted) (if (entering) 50.0 else max(m.cameraPosition.tilt, 30.0)) else 0.0
        val pos = CameraPosition.Builder().target(f.coord).zoom(zoom).tilt(tilt).bearing(course).build()
        MapCam.animate(m, pos, ms = if (entering) 600 else 900)
    }

    // Map

    /** "Measure distance" from a place: A is fixed here, the next map tap is B. */
    fun beginMeasureFrom(p: LatLng) {
        if (nav != null || directions != null) return
        measure = null
        measureFirst = p
    }

    /**
     * A map tap while measuring: adds a point to the path (B8 multi-point). Returns true when
     * the tap belonged to the measurement, including sub-metre jitter taps (ignored points).
     */
    fun completeMeasureWith(p: LatLng): Boolean {
        val current = measure
        val start = measureFirst
        if (current == null && start == null) return false
        if (nav != null || directions != null) { measureFirst = null; return false }
        if (current != null) {
            val path = MeasurePath(current.points)
            if (path.addPoint(p)) {
                measure = current.copy(points = path.points.toList())
                measureFirst = p
            }
            return true
        }
        val a = start ?: return false
        if (a.distanceTo(p) < 1.0) return true
        measure = MapMeasure(listOf(a, p))
        measureFirst = p
        return true
    }

    /** Drop the last measured point; below two points the measurement ends. */
    fun undoMeasure() {
        val current = measure
        if (current != null) {
            val path = MeasurePath(current.points)
            path.undo()
            measure = if (path.points.size >= 2) current.copy(points = path.points.toList()) else null
            measureFirst = path.points.lastOrNull()
        } else {
            measureFirst = null
        }
    }

    /** Remove every measured point (measurement session ends). */
    fun clearMeasure() {
        measure = null
        measureFirst = null
    }

    fun cancelMeasure() {
        measureFirst = null
        measure = null
    }

    fun centerOnUser() {
        if (location.denied) {
            cancelPendingRecenter()
            LocationService.openSettings()
            return
        }
        if (location.systemOff) {
            cancelPendingRecenter()
            LocationService.openSettings()
            return
        }
        val m = map
        val fix = location.last
        val allowApproximate = location.reducedAccuracy
        val canApply = recenterIntent.request(recenterModel(fix), mapReady = mapReadyForCamera(), allowApproximate = allowApproximate)
        if (canApply && m != null && fix != null) {
            applyCenterOnFix(m, fix)
            return
        }
        // No map or no fresh fix yet: keep one explicit request. The single GPS status card reads
        // the same state; a manual pan cancels it instead of being overridden by a late fix.
        location.requestFresh()
        mapTick++
    }

    /** True while "centre on me" waits for a fresh fix or a laid-out map. */
    val recenterPending: Boolean get() = recenterIntent.waiting
    /** Monotonic time of the last explicit centre action, so first-fix auto-centre cannot override it. */
    var lastCameraIntentAt: Long = 0L
        private set

    private fun recenterModel(f: Fix?): RecenterFix? =
        f?.let { RecenterFix(it.lat, it.lng, it.ageMs, it.accuracy) }

    /** Apply the explicit recenter intent once, with the exact fix the user can see. */
    private fun tryApplyPendingRecenter(): Boolean {
        if (!mapReadyForCamera()) return false
        val m = map ?: return false
        val fix = location.last ?: return false
        val model = recenterModel(fix) ?: return false
        if (!recenterIntent.onFix(model, allowApproximate = location.reducedAccuracy)) return false
        applyCenterOnFix(m, fix)
        return true
    }

    private fun applyCenterOnFix(m: MapHandle, f: Fix) {
        lastCameraIntentAt = elapsedRealtime()
        firstFixCenterAllowed = false
        val coarse = !RecenterFix(f.lat, f.lng, f.ageMs, f.accuracy).fresh
        val n = nav
        if (n != null) {
            n.following = true
            fitGeneration++
            cameraIntents.request(CameraOwner.FOLLOW)
            followCamera(n, f, animated = true)
            return
        }
        // In 3D or 2D, Centre on me picks up following again. North-up keeps a plain centre.
        if (browseLook != MapLook.NORTH && !coarse) {
            browseFollowing = true
            followBrowse(f, entering = true)
        } else {
            browseFollowing = false
            val meters = if (coarse) 4_000.0 else 1_200.0
            MapCam.animate(m, CameraPosition.Builder().target(f.coord).zoom(MapCam.zoomFor(meters, f.lat, mapWidthDp))
                .tilt(0.0).bearing(0.0).build(), ms = 500)
        }
    }

    private fun cancelPendingRecenter() {
        recenterIntent.cancel()
    }


    private fun resetCamera() {
        val m = map ?: return
        val c = m.cameraPosition
        MapCam.animate(m, CameraPosition.Builder(c).tilt(0.0).bearing(0.0).padding(0.0, 0.0, 0.0, 0.0).build(), ms = 500)
    }

    /** A spot on the map, close up (a report along the route). */
    fun showSpot(p: LatLng) {
        val m = map ?: return
        cancelPendingRecenter()
        browseFollowing = false
        MapCam.animate(m, CameraPosition.Builder().target(p).zoom(15.0).build(), ms = 500)
    }

    /** Called when the map viewport changes (rotation, window resize, keyboard): stale fits are void. */
    fun onViewportChanged() {
        fitGeneration++
        // The map may have had zero size when the user tapped: try the same request now that it is real.
        tryApplyPendingRecenter()
        flushPendingRouteFit()
    }

    /** The map surface has a real measured size (KiteScreen's onSizeChanged, both renderers). */
    fun onMapLaidOut(widthPx: Int, heightPx: Int) {
        val changed = widthPx != mapLayoutWidth || heightPx != mapLayoutHeight
        mapLayoutWidth = widthPx
        mapLayoutHeight = heightPx
        if (changed && mapLaidOut) {
            tryApplyPendingRecenter()
            flushPendingRouteFit()
        }
    }

    /** The native renderer reports that it is on screen and its camera is usable. */
    fun onMapCameraSettled() {
        onPlanningViewportChanged()
        tryApplyPendingRecenter()
        flushPendingRouteFit()
        // G15: a shortcut queued before the map existed executes exactly once, now.
        flushPendingMapCommands()
    }

    /**
     * E4: the user panned the planned/active route — tell the prefetch which windows are
     * visible so viewport-first prioritization serves them next (both renderers).
     */
    fun onPlanningViewportChanged() {
        val route = nav?.route ?: directions?.route ?: return
        val b = map?.visibleBounds ?: return
        RouteSignalPrefetch.prioritizeViewport(
            scope, route,
            SignalBounds(north = b.latitudeNorth, east = b.longitudeEast, south = b.latitudeSouth, west = b.longitudeWest),
        )
    }

    /**
     * E3: frame one affected traffic section. During guidance following stands down first
     * (Back-to-navigation/recenter owns the return); in planning the sheet insets apply.
     * Manual pan afterwards is preserved by the normal camera-ownership rules.
     */
    fun inspectTrafficSection(points: List<LatLng>) {
        if (points.isEmpty()) return
        val n = nav
        if (n != null) {
            n.following = false
            frame(
                points,
                top = (navHeaderHeightDp + 12f).toInt(),
                bottom = (navPanelHeightDp + 24f).toInt(),
                left = 36, right = 36,
            )
        } else {
            val top = directionsTopInsetDp.toInt()
                .coerceIn(96, (mapHeightDp * 0.45f).toInt().coerceAtLeast(96))
            val bottom = directionsPeekInsetDp.toInt()
                .coerceIn(150, (mapHeightDp * 0.62f).toInt().coerceAtLeast(150))
            frame(points, top = top, bottom = bottom, left = 36, right = 36)
        }
    }

    /** E6: planning data-status snapshot (routing/traffic/signals/incidents, honest states). */
    fun planningDataStatus(): DataStatusSnapshot {
        val d = directions
        val route = d?.route
        val reported = routeReports
        return DataStatus.build(
            traffic = d?.trafficCoverage
                ?: RouteTrafficCoverage(TrafficCoverageStatus.UNAVAILABLE, null, null, 0),
            signalsStatus = RouteSignalPrefetch.status,
            signalsUpdatedAtMs = RouteSignalPrefetch.lastUpdatedAtMs,
            incidentsState = when {
                !AppSettings.wazeOn -> DataSourceState.OFF
                reported.isEmpty() -> {
                    // E6: a recent successful fetch with no reports is CLEAR, not unavailable.
                    val ws = Waze.lastStatus
                    if (ws != null && ws.code == 200 && nowMillis() - ws.atMillis in 0..300_000L) {
                        DataSourceState.CLEAR
                    } else DataSourceState.UNAVAILABLE
                }
                reported.any { nowMillis() - it.reportedAtMillis in 0..300_000L } -> DataSourceState.LIVE
                else -> DataSourceState.STALE
            },
            incidentsUpdatedAtMs = reported.maxOfOrNull { it.reportedAtMillis } ?: Waze.lastStatus?.atMillis,
            incidentsReason = null,
            routingAvailable = route != null && route.polyline.size >= 2,
            routingAttribution = when (route?.source) {
                "google" -> "Google Maps"
                "apple" -> "Apple Maps"
                else -> "OpenStreetMap"
            },
            nowMillis = nowMillis(),
        )
    }

    private fun mapReadyForCamera(): Boolean = map?.let { it.isReady && mapLaidOut } == true

    fun frame(points: List<LatLng>, bottomFraction: Float = 0.45f, top: Int = 130, bottom: Int? = null,
              left: Int = 40, right: Int = 40, routeKey: String? = null, routeToken: Long? = null) {
        val m = map ?: return
        if (points.isEmpty()) return
        // Showing a place or a route: stop following, or the next fix would pull the map away.
        browseFollowing = false
        if (nav == null) browseLook = MapLook.NORTH
        val generation = ++fitGeneration
        val cameraTicket = cameraIntents.request(CameraOwner.OVERVIEW)
        if (points.size == 1) {
            MapCam.animate(m, CameraPosition.Builder().target(points[0]).zoom(MapCam.zoomFor(1200.0, points[0].lat, mapWidthDp))
                .tilt(0.0).bearing(0.0).build(), ms = 300)
            return
        }
        val b = LatLngBounds.Builder().apply { points.forEach { include(it) } }.build()
        val bottomPad = bottom ?: (mapHeightDp * bottomFraction + 20).toInt()
        // B9: fit inside the actually visible rect (measured top/bottom/side obstructions),
        // and never steal a camera the user/nav currently owns.
        val fit = VisibleRectFit.padding(
            viewportWidthDp = mapWidthDp,
            viewportHeightDp = mapHeightDp,
            topObstructionDp = top.toFloat(),
            bottomObstructionDp = bottomPad.toFloat(),
            sideInsetDp = minOf(left, right).toFloat(),
            manualCameraOwned = nav?.following == true,
        ) ?: return
        // The result is only valid for the map instance, route revision and previewed instruction
        // that asked for it. A quick swipe, reroute, renderer switch or a new selected route voids
        // the old animation before it can steal the camera.
        val expectedRouteId = nav?.route?.id
        val expectedPreview = previewIndex
        MapCam.fit(m, scope, b, intArrayOf(fit.left.toInt(), fit.top.toInt(), fit.right.toInt(), fit.bottom.toInt()), ms = 600,
            widthDp = mapWidthDp, heightDp = mapHeightDp, valid = {
                m === map && generation == fitGeneration && cameraIntents.isCurrent(cameraTicket) &&
                    nav?.following != true &&
                    nav?.route?.id == expectedRouteId && previewIndex == expectedPreview &&
                    (routeToken == null || (routeKey != null && routeFrameRequest.accepts(routeToken, selectedRouteKey(directions))))
            })
    }

    companion object {
        val LOCATION_OFF_TEXT: String
            get() = uiText(
                "Poloha je pro Kite vypnutá. Zapněte ji v Nastavení, abyste mohli naplánovat trasu odsud.",
                "Location is off for Kite. Turn it on in Settings to get directions from where you are.",
            )
        /** C8 preview card max height; framing reserves this much (plus the sheet) below. */
        const val PLANNER_PREVIEW_CARD_MAX_DP = 200f
    }
}

/** Points measured on the map and their cumulative great-circle length. Never routing/GPS/saved data. */
data class MapMeasure(val points: List<LatLng>) {
    constructor(a: LatLng, b: LatLng) : this(listOf(a, b))

    val a: LatLng get() = points.first()
    val b: LatLng get() = points.last()
    val meters: Double get() = MeasurePath(points).meters
    val id: String get() = points.joinToString(":") { "${it.lat},${it.lng}" }.let { "measure:$it" }
}

/**
 * F2 review: one stop board's UI state, owned by AppModel so it survives the board leaving
 * composition during exact-trip inspection. Cleared only when the place sheet closes.
 */
data class StopBoardUiState(
    val scrollPx: Int = 0,
    val linesOpen: Boolean = false,
    val filter: DepartureLine? = null,
    val showMore: Boolean = false,
)

/** Full-line state: fallback data from the plan stays visible while the detailed service loads. */
data class TransitLineState(
    val tripId: String,
    /** The full provider service, once loaded. */
    val trip: TransitTrip? = null,
    /** The section that belongs to the user's planned trip; kept for the "My section" toggle. */
    val mine: TransitTrip? = null,
    val showFull: Boolean = true,
    val loading: Boolean = true,
    val error: String? = null,
    val selectedStopId: String? = null,
    /** Visit occurrence index paired with selectedStopId so loop revisits stay distinct. */
    val selectedStopOccurrence: Int? = null,
    /** Exact service/boarding context when opened from a departure board. */
    val boarding: TransitBoarding? = null,
    /** Camera to return to when the non-modal detail panel closes. */
    val previousCamera: CameraPosition? = null,
    val provider: TransitProvider = TransitProvider.TRANSITOUS,
    val serviceDate: String? = null,
    /** F2 monotonic request id guarding async completion. */
    val requestId: Long = 0L,
    /** F2 exact-departure view: true trims pre-boarding stops/path (separate from [showFull]). */
    val fromThisStop: Boolean = false,
    /** C1: live-vehicle context when this run was opened from a vehicle marker. */
    val vehicleRun: VehicleRunContext? = null,
    /** C1: "exact" | "line_variant" | null (unverified/unavailable) for honest labeling. */
    val vehicleRunResolution: String? = null,
) {
    val shownTrip: TransitTrip? get() = if (showFull) trip ?: mine else mine ?: trip
    val fullService: Boolean get() = trip?.fullService == true
    /** Verified ride for the boarding's exact trip id, never a blind firstOrNull fallback. */
    val exactRide: TransitLeg?
        get() = boarding?.let { b -> TransitExactTripPolicy.resolveRide(shownTrip, b, b.tripId).ride }
            ?: shownTrip?.rides?.firstOrNull()
    /** Exact run split at the verified boarding occurrence (board-opened trips only). */
    val exactSplit: ExactTripSplit?
        get() {
            val b = boarding ?: return null
            val trip = shownTrip ?: return null
            val ride = TransitExactTripPolicy.resolveRide(trip, b, b.tripId).ride ?: return null
            return TransitExactTripPolicy.split(ride, b)
        }
    /** True when geometry is missing and only verified stops can be shown honestly. */
    val limitedGeometry: Boolean get() = exactSplit?.geometryAvailable == false
}

/** Street View asked for from a place: where, and what to call it. */
data class StreetViewRequest(val name: String, val pano: StreetView.Panorama, val heading: Double)
