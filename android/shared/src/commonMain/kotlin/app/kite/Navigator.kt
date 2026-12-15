package app.kite

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.core.*
import kotlinx.coroutines.*
import kotlin.math.*

data class CameraAlert(val kind: RoadCamera.Kind, val meters: Double, val startMeters: Double, val limitKmh: Double?)
data class WazeAhead(val alert: WazeAlert, val meters: Double, val startMeters: Double)
data class AverageCheck(val limitKmh: Double?, val averageKmh: Double, val metersLeft: Double)
/** An alternative found mid-route: how it compares, which road it takes, and when the card expires. */
class FasterOffer(
    val minutes: Int, val via: String?, val untilMillis: Long,
    /** How much further the new way is than what's left of yours (less than 0 when it's shorter). */
    val extraMeters: Double = 0.0,
    /** Pay-later road charges on the new way that yours didn't have, like the Dartford Crossing. */
    val newCharges: List<String> = emptyList(),
    /** Which of [newCharges] are clean air zones (shown with a leaf, not a £). */
    val newZones: Set<String> = emptySet(),
    /** Same speed, about the same, or a real saving. The card never takes it by itself. */
    val kind: FasterKind = FasterKind.FASTER,
    val savingSeconds: Double = minutes * 60.0,
    /** Stable identity of the candidate, so a rejected one is not shown again immediately. */
    val signature: String = "",
)

/** A lower speed limit coming up: what it is, and how far. */
data class LimitDrop(val kmh: Double, val meters: Double)

/** Why an explicit Add stop or itinerary edit did not change the route. */
enum class StopAddError { ROUTE_CHANGED, ROUTING_FAILED, POSITION_CHANGED, LAST_TARGET_BLOCKED }

/** How long the alternative card stays before it expires without changing the route. */
const val FASTER_WAIT_MS = 20_000L

/** The speaker button's three choices, like Waze. */
enum class VoiceMode(val title: String, val detail: String) {
    ALL("Voice on", "Turns and warnings"),
    ALERTS("Alerts only", "Cameras and police, no turns"),
    OFF("Voice off", "Nothing spoken");

    val next: VoiceMode get() = when (this) { ALL -> ALERTS; ALERTS -> OFF; OFF -> ALL }
}

data class AircraftNear(val aircraft: PoliceAircraft, val meters: Double)

private fun now() = nowMillis()
private fun since(t: Long) = (now() - t) / 1000.0
/**
 * "Turn left" becomes "turn left" after "In 600 yards, ", but a street name that starts the line stays
 * as it is ("Fazeley St turns slightly left", not "fazeley St").
 */
private val instructionWords = setOf("turn", "keep", "continue", "take", "head", "at", "merge", "exit", "use", "go", "make",
    "slight", "sharp", "bear", "enter", "leave", "drive", "walk", "cycle", "cross", "follow", "stay", "you", "your", "the",
    "then", "straight", "join", "arrive", "destination", "in", "on", "onto", "towards", "toward", "ride", "get", "board")
private fun String.lowercasedFirst(): String {
    if (isEmpty()) return this
    val first = substringBefore(' ').trimEnd(',', '.').lowercase()
    return if (first in instructionWords) substring(0, 1).lowercase() + substring(1) else this
}

/**
 * One drive, walk or ride: follows the user along the route, speaks the turns, and reroutes
 * when they leave it. The same rules as the iPhone app, line for line.
 */
class Navigator(route0: Route, destination0: Place, stops0: List<Place>, private val scope: CoroutineScope, private val quiet: Boolean = false, stopDwells0: Map<String, Int> = emptyMap(), val simulated: Boolean = false) {
    /** G20: simulated drives never call live providers or write WazeHistory. */
    private val simulationIsolated: Boolean get() = SimulationIsolationPolicy.blocksNavigatorLiveProbes(simulated)
    /**
     * D9: the live destination. It only ever changes in [setDestination] after a confirmed
     * entrance/parking reroute succeeds — never silently, never mid-flight without a token.
     */
    var destination by mutableStateOf(destination0); private set
    var route by mutableStateOf(route0); private set
    /**
     * Monotonic identity of the adopted route object. A reroute can keep the same public route id
     * while replacing geometry and maneuvers, so an old instruction preview must key on this too.
     */
    var routeGeneration by mutableStateOf(0L); private set
    var progress by mutableStateOf<RouteTracker.Progress?>(null); private set
    var rerouting by mutableStateOf(false); private set
    private var tracedNext: Int? = -2
    var arrived by mutableStateOf(false); private set
    private var voiceState = mutableStateOf(
        if (!AppSettings.voice) VoiceMode.OFF else if (AppSettings.voiceAlertsOnly) VoiceMode.ALERTS else VoiceMode.ALL)
    /** What the voice says: everything, only warnings (cameras, police, hazards), or nothing. */
    var voiceMode: VoiceMode
        get() = voiceState.value
        set(v) {
            voiceState.value = v
            if (v == VoiceMode.OFF || (v == VoiceMode.ALERTS && !speakingAlert)) Voice.stop()
            // Remembered, so the next trip starts on the same choice instead of full voice again.
            AppSettings.voice = v != VoiceMode.OFF
            AppSettings.voiceAlertsOnly = v == VoiceMode.ALERTS
        }
    val muted: Boolean get() = voiceMode == VoiceMode.OFF

    /** D10/H-settings: honor a mid-drive Voice & Sound settings change immediately. */
    fun syncVoiceFromSettings() {
        val next = when {
            !AppSettings.voice -> VoiceMode.OFF
            AppSettings.voiceAlertsOnly -> VoiceMode.ALERTS
            else -> VoiceMode.ALL
        }
        if (voiceMode == next) return
        voiceState.value = next
        if (next == VoiceMode.OFF || (next == VoiceMode.ALERTS && !speakingAlert)) Voice.stop()
    }
    /** D10: exact-prompt deduplication across preview/interruption/reroute/resume. */
    private val promptDedup = PromptDeduplicator()
    /** D11: posted-limit state with explicit unknown (never a stale road's number). */
    private val speedLimitTracker = SpeedLimitTracker()
    /** D11/D12: whether the newest fix actually carries a speed. */
    var speedKnownNow by mutableStateOf(false); private set
    private var lastWalkingDeg: Double? = null

    /**
     * D12: the walking heading — STORED state refreshed only in [refreshWalkingHeading]
     * from [handle] (an explicit fix transition), never mutated inside a getter during
     * composition. Confident device compass when its stated accuracy allows, otherwise
     * movement/route bearing (or the last known heading) under an honest low-confidence
     * flag instead of wild spinning.
     */
    var walkingHeading by mutableStateOf(WalkingHeading(null, CompassSource.LAST_KNOWN, true))
        private set

    /**
     * Re-resolve the walking heading from the latest compass sample. Called from [handle]
     * per fix AND from `NavGlide.step` per frame while walking, so the arrow rotates in
     * real time between GPS fixes when a stationary pedestrian turns the phone. Unchanged
     * resolutions never write state (no needless Compose churn at frame rate).
     */
    fun refreshWalkingHeading() {
        if (route.mode != TravelMode.WALK) {
            val reset = WalkingHeading(null, CompassSource.LAST_KNOWN, true)
            if (walkingHeading != reset) walkingHeading = reset
            return
        }
        val device = LocationService.heading
        val resolved = WalkingCompassPolicy.resolve(
            deviceHeadingDeg = device?.degrees,
            accuracyDegrees = device?.accuracyDegrees,
            movementBearingDeg = lastFix?.let { heading(it) },
            routeBearingDeg = progress?.routeBearing,
            lastKnownDeg = lastWalkingDeg,
        )
        if (resolved.source == CompassSource.DEVICE && resolved.headingDeg != null) {
            lastWalkingDeg = resolved.headingDeg
        }
        if (resolved != walkingHeading) walkingHeading = resolved
    }

    /** D12: the next mapped crossing / pedestrian-path cue ahead while walking. */
    val nextPedestrianCue: PedestrianCue?
        get() = if (route.mode == TravelMode.WALK) {
            WalkingCompassPolicy.cuesAhead(route.maneuvers, routeSignals, progress?.alongMeters ?: 0.0).firstOrNull()
        } else null
    /**
     * E1: last computed traffic coverage (stored state). Refreshed on flow fetch, expiry,
     * route adoption and traffic toggle — never computed inside composition getters.
     */
    var trafficCoverage by mutableStateOf(
        RouteTrafficCoverage(TrafficCoverageStatus.UNAVAILABLE, null, null, 0)
    )
        private set
    private var lastTrafficFetch: TrafficFlowFetch? = null

    /**
     * J1/J2: monotonic paint ticket bumped on EVERY traffic state change (fetch, expiry,
     * clear, adoption) so both renderers repaint even at a stationary GPS fix with
     * unchanged geometry. Observed by Apple snapshotFlow and MapLibre's route key.
     */
    var trafficPaintVersion by mutableStateOf(0L)
        private set

    /** J1: opt-in bounded redacted diagnostics (default off; no coordinates/keys ever). */
    val trafficDiagnostics = TrafficPaintDiagnostics()

    private fun refreshTrafficCoverage() {
        trafficCoverage = RouteTraffic.coverage(
            route, lastTrafficFetch, now(), trafficOn = AppSettings.traffic,
        )
        trafficPaintVersion++
        if (trafficDiagnostics.enabled) {
            val intervals = RouteTraffic.intervals(route, progress?.alongMeters ?: 0.0, AppSettings.traffic)
            trafficDiagnostics.record(
                TrafficPaintDiagnostics.entryFromPaint(
                    route = route,
                    routeGeneration = routeGeneration,
                    nowMillis = now(),
                    intervals = intervals,
                    paintKey = RouteTraffic.paintKey(route, progress?.alongMeters ?: 0.0, AppSettings.traffic),
                ),
            )
        }
    }

    /** D6: guidance pause gate — prompts and automatic rerouting stop; the trip keeps running. */
    val pauseGate = GuidancePause()
    var guidancePaused by mutableStateOf(false); private set
    /** D9: a confirmed destination change is being routed; errors keep the old destination. */
    var destChanging by mutableStateOf(false); private set
    var destinationError by mutableStateOf<String?>(null); private set
    private var destRequest = 0
    /** Whether what's being said now is a warning, so switching to "Alerts only" doesn't cut it off. */
    private var speakingAlert = false
    /** The camera follows the user until they pan the map. */
    var following by mutableStateOf(true)
    var speedMps by mutableStateOf(0.0); private set
    /** The newest fix accepted into this route session; [progress] is its snapped route state. */
    var lastFix by mutableStateOf<Fix?>(null); private set
    /** False for a single unconfirmed route jump; the puck must not coast from its raw speed. */
    var routeFixAccepted by mutableStateOf(true); private set
    /** No GPS fix for a while (a tunnel, a car park): the screen says so instead of looking live. */
    var gpsLost by mutableStateOf(false); private set
    /** A stop is being added; the current route/voice/progress stay untouched until it succeeds. */
    var stopAdding by mutableStateOf(false); private set
    var stopError by mutableStateOf<StopAddError?>(null); private set
    /** Called only after a stop request succeeded and [route] was replaced transactionally. */
    var onStopAdded: (() -> Unit)? = null
    private var stopRequest = 0
    /**
     * GPS has gone (a tunnel) and Kite is carrying on along the route at the speed the car went in,
     * like Waze and Google do, so the arrow, the distance and the voice don't freeze.
     */
    var estimating by mutableStateOf(false); private set
    /** When the last real GPS fix came in, by the phone's running timer. */
    private var realFixMs = elapsedRealtime()
    /** Where along the route, how fast and when the estimate started from (the last real fix). */
    private class EstimateFrom(val along: Double, val speed: Double, val atMs: Long)
    private var estimateFrom: EstimateFrom? = null
    /** Recent real samples show active braking; never extrapolate the car through a junction. */
    private var lastRealSpeedMps = 0.0
    private var lastRealFixAt = 0L
    private var recentlyDecelerating = false
    /** An estimated position for the app to show, in place of the fix GPS didn't send. */
    var onEstimate: ((Fix) -> Unit)? = null
    /** A clearly faster way found on the way, offered on a card before it's taken. */
    var fasterOffer by mutableStateOf<FasterOffer?>(null); private set
    /** E2: automatic-offer rate limiting (rejection + global cooldowns). */
    private val fasterLimiter = FasterOfferLimiter()
    /** E6: last time signal evidence actually landed (for the data-status control). */
    private var lastSignalsAtMs: Long? = null

    /** E6: honest aggregated data-status snapshot for the expanded trip details. */
    val dataStatus: DataStatusSnapshot
        get() = DataStatus.build(
            traffic = trafficCoverage,
            signalsStatus = RouteSignalPrefetch.status,
            signalsUpdatedAtMs = lastSignalsAtMs ?: RouteSignalPrefetch.lastUpdatedAtMs,
            incidentsState = when {
                !AppSettings.wazeOn -> DataSourceState.OFF
                wazeLoading -> DataSourceState.LOADING
                routeWaze.isEmpty() -> {
                    // E6: a recent successful fetch with no reports is CLEAR, not unavailable.
                    val ws = Waze.lastStatus
                    if (ws != null && ws.code == 200 && now() - ws.atMillis in 0..300_000L) {
                        DataSourceState.CLEAR
                    } else DataSourceState.UNAVAILABLE
                }
                routeWaze.any { now() - it.alert.reportedAtMillis in 0..300_000L } -> DataSourceState.LIVE
                else -> DataSourceState.STALE
            },
            incidentsUpdatedAtMs = routeWaze.maxOfOrNull { it.alert.reportedAtMillis }
                ?: Waze.lastStatus?.atMillis,
            incidentsReason = null,
            routingAvailable = route.polyline.size >= 2,
            routingAttribution = when (route.source) {
                "google" -> "Google Maps"
                "apple" -> "Apple Maps"
                else -> "OpenStreetMap"
            },
            nowMillis = now(),
        )

    /** E3: credible delay summary for the accepted route right now (pure read). */
    val trafficDelaySummary: TrafficDelaySummary
        get() = TrafficDelayPlanner.summarize(
            route,
            RouteTraffic.intervals(route, progress?.alongMeters ?: 0.0),
            routeWaze,
            now(),
        )
    private var fasterRoute: Route? = null
    /** Less prominent geometry of the optional route, for both renderers while the card is up. */
    val fasterGeometry: List<LatLng>? get() = fasterRoute?.polyline

    /** Stage F: the explicit alternatives panel, opened only by the driver. */
    var alternativesOpen by mutableStateOf(false); private set
    var alternativeLoading by mutableStateOf(false); private set
    var alternativeCandidates by mutableStateOf<List<AlternativeRoute>>(emptyList()); private set
    var alternativeError by mutableStateOf<String?>(null); private set
    /** The accepted route's remaining values at the tap, the same reference used by each delta. */
    var alternativeReferenceSeconds by mutableStateOf<Double?>(null); private set
    var alternativeReferenceMeters by mutableStateOf<Double?>(null); private set
    /** A row the driver is inspecting; guidance is unchanged until [confirmAlternative]. */
    var alternativePreviewIndex by mutableStateOf<Int?>(null); private set
    private var alternativeRequest = 0
    private var activeAlternative: AlternativeRequest? = null
    /** Stage D: the ordered itinerary being viewed/edited without touching the live route. */
    var itinerary by mutableStateOf<ItineraryDraft?>(null); private set
    var itineraryApplying by mutableStateOf(false); private set
    var itineraryError by mutableStateOf<StopAddError?>(null); private set
    private var itineraryRequest = 0
    /** Dwell minutes by stop id, kept across itinerary openings and successful applies. */
    private var stopDwells by mutableStateOf(stopDwells0)
    /** Stage F polish: stable per-visit ids parallel to [stops] (dwells key by visit, not place). */
    private var stopVisitIds by mutableStateOf(
        stops0.mapIndexed { i, p -> "visit-$i-${p.id}" },
    )
    var cameraAhead by mutableStateOf<CameraAlert?>(null); private set
    /** How far along the route the card's camera is. */
    private var cameraAheadAt = 0.0
    var wazeAhead by mutableStateOf<WazeAhead?>(null); private set
    var wazeWarned by mutableIntStateOf(0); private set
    var policeRisk by mutableStateOf<Int?>(null); private set
    var aircraftNear by mutableStateOf<AircraftNear?>(null); private set
    var averageCheck by mutableStateOf<AverageCheck?>(null); private set
    /** Traffic lights on the route, one per junction, drawn on the map like Waze. */
    private var lastSignalBatch: List<RoadSignal>? = null
    var routeSignals by mutableStateOf<List<RoadSignal>>(emptyList()); private set
    /** A quiet transit ride keeps the tunnel estimator but shows no road-object guidance. */
    val signalsActive: Boolean get() = !quiet
    /** Stops still ahead, in trip order; each is dropped once reached. */
    var stops by mutableStateOf(stops0); private set
    /** Drivers' reports from Waze's app servers, asked every 90 seconds. */
    var liveAlerts by mutableStateOf<List<WazeAlert>>(emptyList()); private set
    /** Bumped when the route's cameras change, so the map redraws them. */
    var camerasTick by mutableIntStateOf(0); private set

    private var tracker = RouteTracker(route0)
    private var rerouteSpokenAt = 0L
    private var toldNoSignal = false
    /** G5: deterministic offline guidance state (mirrored for Compose). */
    val offlineTracker = OfflineGuidanceTracker().also {
        // G3 review: a drive starting offline must show offline state from frame one.
        if (!Connectivity.online) it.onConnectivity(false)
    }
    var offlineGuidance by mutableStateOf(offlineTracker.state); private set
    var offlineReroutePending by mutableStateOf(false); private set
    private var spokenStage = mutableMapOf<Int, Int>()
    private var stoppedNearEnd: Long? = null
    private var trafficScale = 1.0
    private var trafficAt = now()
    private var trafficLoading = false
    private var trafficRequest = 0
    /** Measured-flow refresh is separate from the provider ETA comparison. */
    private var flowLoading = false
    private var flowAt = 0L
    private var flowRequest = 0
    /** Last periodic foreground tick that asked for a flow refresh (C follow-up). */
    private var flowPeriodicAt = 0L
    /** Signature of the last alternative the user kept their route against: don't show it again immediately. */
    private var rejectedAlternative: String? = null
    private var cameraSpokenAt = 0L
    private var cameraSpokenLimit: Double? = null
    private var joinedRoute = false

    private var matchedLimits = false
    private var fullRoadData = false
    private var matchedWays: List<Overpass.LimitWay> = emptyList()
    /** Merges on this route that are really a lane gain (where along the route), said nothing. */
    private var quietMerges: Set<Double> = emptySet()
    /** The road matcher's lane counts into each roundabout on this route. */
    private var entryLanes: List<RoundaboutEntry> = emptyList()
    /** Mapped turn-lane enrichment runs once per accepted Apple route, then on approach refreshes. */
    private var turnLaneJob: Job? = null
    private var turnLaneAt = 0L
    private var crossingJob: Job? = null
    private var crossingAt = 0L
    private var coveredFrom = -2000.0
    private var crossings by mutableStateOf(emptyList<TurnLaneGuide.Crossing>())
    /** Called after arrival; a transit phase uses [onArrived] for an immediate transition. */
    var onFinished: (() -> Unit)? = null
    var onArrived: (() -> Unit)? = null
    /** Called after a reroute or an accepted alternative replaces the route identity. */
    var onRouteChanged: (() -> Unit)? = null
    /** The planning overview follows the comparison state, never a second navigation session. */
    var onAlternativesChanged: (() -> Unit)? = null
    /** Opening, editing, applying or closing the itinerary moves the shared camera. */
    var onItineraryChanged: (() -> Unit)? = null
    private var toldContinue = mutableSetOf<Int>()
    private val reroutePolicy = ReroutePolicy()
    private var rerouteRequest = 0
    /** The new route is being applied to the last fix; never start a second request from that replay. */
    private var adoptingRoute = false
    private var stopped = false
    /** Roads tapped away on the plan (a point on each): reroutes and faster ways keep off them too. */
    var avoid: List<LatLng> = emptyList()
    private val routeOptions = RouteOptions(
        avoidHighways = AppSettings.avoidHighways,
        avoidTolls = AppSettings.avoidTolls,
        avoidFerries = AppSettings.avoidFerries,
        avoidUnpaved = AppSettings.avoidUnpaved,
        avoidStairs = AppSettings.avoidStairs,
        preference = AppSettings.routePreference,
    )
    /** Apple's driving route is automatic only while the Apple basemap is actually visible. */
    private val appleBasemap: Boolean
        get() = appleMapsAvailable && AppSettings.mapEngine == MapEngineKind.APPLE

    var routeCameras: List<PlacedCamera> = emptyList(); private set
    private val spokenCameras = mutableSetOf<Long>()
    private var zones: List<AverageSpeedZone> = emptyList()
    /** The average speed check being driven through: its stretch of the route, and when and where it began. */
    private data class ZoneEntry(val start: Double, val end: Double, val time: Long, val along: Double, val kmh: Double?)
    private var zoneEntry: ZoneEntry? = null
    /**
     * Rerouted (or a faster way taken) inside an average speed check: when it began, how far was
     * driven in it, and the rest of its road from the old route, so the same check carries on on
     * the new route instead of starting again from nothing. Dropped once the car leaves that road.
     */
    private data class ZoneCarry(val time: Long, val driven: Double, val rest: List<LatLng>, val at: Long, val kmh: Double?)
    private var zoneCarry: ZoneCarry? = null
    private val speeding = SpeedingAlerts()
    private var routeWaze: List<PlacedAlert> = emptyList()
    private val spokenWaze = mutableSetOf<String>()
    private var wazeAt = 0L
    private var wazeLoading = false
    private var liveAt = 0L
    private var closureAlerts: List<WazeAlert> = emptyList()
    private var riskAt = 0L
    private var riskPast: List<PoliceRisk.Report>? = null
    private var riskSpokenAt = 0L
    private var aircraftAt = 0L
    /** When the aircraft service last answered: an old sighting isn't "nearby" for long. */
    private var aircraftSeenAt = 0L
    private var aircraftLoading = false
    private val spokenAircraft = mutableSetOf<String>()
    private var tracedAt = 0L
    private val recentFixes = mutableListOf<Fix>()

    /** "left" or "right": which side of the road the place is, at the end of the route. */
    private val destinationSide: String? get() = if (route.mode == TravelMode.DRIVE) Geo.sideAtEnd(destination.location, route.polyline) else null

    private fun onOurSide(cams: List<PlacedCamera>): List<PlacedCamera> {
        if (matchedWays.isEmpty()) return cams
        return cams.filter { c -> matchedWays.any { w -> w.line.size >= 2 && Geo.project(c.camera.location, w.line).offset < 15 } }
    }

    private val gpsWatch = scope.launch {
        while (true) {
            delay(1_000)
            // C follow-up: measured-flow refresh must not depend on GPS fixes arriving
            // (quiet GPS / at rest). This bounded foreground tick asks at most once a
            // minute through the same gate as the fix-driven path; refreshMeasuredFlow
            // itself enforces consent (traffic on), DRIVE mode, quiet/stopped/arrived
            // and the in-flight/60 s gate, and stop() cancels this loop with gpsWatch.
            if (TrafficRefreshPolicy.due(flowPeriodicAt, now(), flowLoading)) {
                flowPeriodicAt = now()
                refreshMeasuredFlow()
            }
            if (lastFix == null || demoAlerts) continue
            val gap = (elapsedRealtime() - realFixMs) / 1000.0
            val lost = gap > 8
            estimate(gap)
            if (lost != gpsLost) gpsLost = lost
            // D11: GPS-loss/estimation transitions clear the posted limit (explicit unknown).
            refreshSpeedLimit()
            // E1: handle() stops firing in a tunnel/offline, so expiry must run here too —
            // stale congestion clears to neutral cyan instead of freezing on screen.
            expireTrafficIfStale()
            // GPS lost or estimating from dead reckoning: the split cue's evidence is gone.
            // Retire it here — handle() may not run again for a while (tunnel), and a stale
            // laneAhead must never stay on screen.
            if (gpsLost || estimating) retireLaneSplit()
        }
    }

    /**
     * No fix for a few seconds while driving on the route: carry on along it at the speed the car
     * had, once a second, for up to three minutes (the longest road tunnels in Britain take about
     * two). Not near the end of the route, where stopping matters, and never off the route.
     */
    private fun estimate(gap: Double) {
        val p = progress ?: return
        val last = lastFix ?: return
        if (arrived || stopped || route.mode != TravelMode.DRIVE || gap <= 3 || rerouting) return
        if (recentlyDecelerating) {
            estimateFrom = null
            if (estimating) estimating = false
            return
        }
        if (estimateFrom == null) {
            if (p.offRoute || p.offsetMeters >= 30 || speedMps < 5 || p.remainingMeters <= 400) return
            // Started again after a new route was taken mid-tunnel: from where the estimate had got to, now.
            estimateFrom = EstimateFrom(p.alongMeters, speedMps, if (estimating) elapsedRealtime() else realFixMs)
        }
        val e = estimateFrom ?: return
        val t = (elapsedRealtime() - e.atMs) / 1000.0
        val nextTurn = RouteEstimation.nextTurn(route.maneuvers, p.alongMeters)
        val along = RouteEstimation.along(
            startAlong = e.along,
            speedMps = e.speed,
            elapsedSeconds = t,
            nextTurnAlong = nextTurn,
            decelerating = recentlyDecelerating,
        ) ?: run {
            // Braking or a turn boundary: stop guessing progress here. The puck's own boundary
            // clamp keeps the arrow before the junction until a real fix arrives.
            estimateFrom = null
            if (estimating) estimating = false
            return
        }
        if (t >= 180 || along >= Geo.length(route.polyline) - 300) {
            // Too long without GPS to keep guessing: stop, and the screen says the signal is lost.
            if (estimating) estimating = false
            return
        }
        val at = Geo.point(route.polyline, along)
        val ahead = Geo.point(route.polyline, along + 15)
        val fix = Fix(at.lat, at.lng, accuracy = 10.0, speed = e.speed, course = if (at == ahead) max(last.course, 0.0) else Geo.bearing(at, ahead),
            altitude = last.altitude, timeMillis = now())
        if (!estimating) estimating = true
        onEstimate?.invoke(fix)
    }

    init {
        // E6: frame 0 coverage reflects route0's actual spans/fetch state immediately.
        refreshTrafficCoverage()
        Voice.warmUp()
        if (quiet) {
            // A transit ride follows the provider geometry without turn voice or driving alerts.
            voiceState.value = VoiceMode.OFF
        } else {
            loadCameras()
            loadWaze()
            loadRoundabouts()
            val first = route0.maneuvers.firstOrNull { it.type != ManeuverType.DEPART } ?: route0.maneuvers.firstOrNull()
            // The first step with how far it is ("In 300 yards, turn left"), so a turn a little way off
            // doesn't sound like it's right here.
            val firstWords = first?.let { f ->
                if (f.alongMeters < 40 || f.type == ManeuverType.ARRIVE) "${f.spokenWords}."
                else "In ${Fmt.spokenDistance(f.alongMeters)}, ${f.spokenWords.lowercasedFirst()}."
            } ?: ""
            speak("Starting route to ${destination.name}. $firstWords")
            // That was the heads-up for the first step: not again a moment later, but still the turn itself.
            if (first != null && first.alongMeters < 1500) {
                val i = route0.maneuvers.indexOf(first)
                if (i >= 0) spokenStage[i] = if (first.alongMeters < 40) 3 else if (first.alongMeters < 300) 2 else 1
            }
            if (route0.mode == TravelMode.DRIVE) {
                refreshMeasuredFlow(force = route0.measuredTrafficSpans.isEmpty())
                refreshCrossings(reset = true)
                loadTurnLanes()
            }
        }
    }

    fun stop() {
        RouteSignalPrefetch.invalidate()
        retireLaneSplit()
        speedLimitTracker.reset()
        speedLimitKmh = null
        lastTrafficFetch = null
        trafficCoverage = RouteTrafficCoverage(TrafficCoverageStatus.UNAVAILABLE, null, null, 0)
        walkingHeading = WalkingHeading(null, CompassSource.LAST_KNOWN, true)
        lastWalkingDeg = null
        stopped = true
        clearAlternatives()
        itineraryRequest++
        itinerary = null
        itineraryApplying = false
        itineraryError = null
        crossingJob?.cancel()
        turnLaneJob?.cancel()
        gpsWatch.cancel()
        Voice.stop()
    }

    /**
     * D11: the posted limit where the user is now, in km/h — STORED state, refreshed only
     * at explicit transitions ([handle], the GPS watchdog, [adopt], [setLimits], [stop]).
     * No mutable tracker updates happen inside getters during composition. A road/
     * direction change, off-route deviation, GPS loss/estimation or reroute reads as
     * explicit unknown (null) until a verified limit for the new road arrives. Never stale.
     */
    var speedLimitKmh by mutableStateOf<Double?>(null)
        private set

    private fun refreshSpeedLimit() {
        if (demoAlerts && demoLimitKmh != null) {
            speedLimitKmh = demoLimitKmh
            return
        }
        val p = progress
        val course = lastFix?.takeIf { it.course >= 0 }?.course
        val wrongWay = speedKnownNow && speedMps >= 2.0 && course != null && p != null &&
            abs(Geo.signedGap(course, p.routeBearing)) > 90.0
        val verified = p != null && !p.offRoute && !gpsLost && !estimating && routeFixAccepted && !wrongWay
        if (!verified) {
            speedLimitTracker.invalidate()
            speedLimitKmh = null
            return
        }
        val along = p.alongMeters
        val road = route.maneuvers.lastOrNull { !it.silent && it.alongMeters <= along + 1 }?.road
        val dirBucket = kotlin.math.round(p.routeBearing / 45.0).toInt().mod(8)
        val key = "${route.id}:${road ?: "-"}:$dirBucket"
        speedLimitKmh = speedLimitTracker.update(route.speedLimit(along), key, routeGeneration, verified = true)
    }

    /**
     * A lower limit coming up, about 15 seconds ahead at your speed: shown small above the speed sign
     * so there's time to ease off. Only from the map's own limits, never guessed; gone once it starts.
     */
    val limitDropAhead: LimitDrop?
        get() {
            demoLimitDrop?.let { return it }
            val p = progress ?: return null
            if (route.mode != TravelMode.DRIVE || arrived || p.offRoute) return null
            val next = route.nextLimitDrop(p.alongMeters, NavZoom.limitHeadsUp(speedMps)) ?: return null
            val kmh = next.kmh ?: return null
            val meters = next.startMeters - p.alongMeters
            return if (meters > 15) LimitDrop(kmh, meters) else null
        }

    /**
     * The next confirmed limit change in either direction. The current sign stays primary; this
     * only supplies the smaller preview above it, so an increase is as useful as a drop.
     */
    val limitChangeAhead: LimitDrop?
        get() {
            demoLimitDrop?.let { return it }
            val p = progress ?: return null
            if (route.mode != TravelMode.DRIVE || arrived || p.offRoute) return null
            val next = route.nextLimitChange(p.alongMeters, NavZoom.limitHeadsUp(speedMps)) ?: return null
            val kmh = next.kmh ?: return null
            val meters = next.startMeters - p.alongMeters
            return if (meters > 15) LimitDrop(kmh, meters) else null
        }

    val nextManeuver: Maneuver?
        get() {
            demoManeuver?.let { return it }
            val i = progress?.nextIndex
            if (i == null || i >= route.maneuvers.size) return route.maneuvers.firstOrNull()
            return route.maneuvers[i]
        }

    val reliableForLanes: Boolean
        get() = !arrived && !gpsLost && !estimating && routeFixAccepted && progress?.offRoute == false

    /**
     * The stabilized nearer split worth showing right now, or null. Fed once per accepted fix
     * through [laneSplitTracker] (speed-aware approach window, frozen while stopped, retired
     * on passage/reroute/GPS loss). The movement is the route's real movement at that junction
     * — never flattened to STRAIGHT for a fork.
     */
    var laneAhead by mutableStateOf<LaneSplit?>(null); private set
    private val laneSplitTracker = LaneSplitTracker()
    /** Maneuver preview is active (AppModel-owned): split voice stays silent during preview. */
    var previewing = false

    /**
     * Retire the shown split immediately (GPS lost/estimating, outlier fix, arrival, route
     * adoption, session stop): laneAhead is stored state, so every transition that removes
     * its evidence must clear it explicitly — handle() alone cannot be trusted to re-run.
     */
    private fun retireLaneSplit() {
        laneAhead = null
        laneSplitTracker.update(
            null, progress?.alongMeters ?: 0.0, speedMps, reliable = false,
            routeGeneration, urgentTurnImminent = false, voiceEligible = false,
        )
    }

    /** Nearest split candidate before the spoken step. Prefer provider evidence at the same junction. */
    private fun laneSplitCandidate(p: RouteTracker.Progress): LaneSplit? {
        if (route.mode != TravelMode.DRIVE || !reliableForLanes) return null
        val next = p.nextIndex ?: return null
        val step = route.maneuvers.getOrNull(next) ?: return null
        // One speed-aware approach window for BOTH evidence paths: at highway speed the split
        // cue must be able to appear 400-500m out, not stop at the old fixed 350m lead.
        val lead = laneSplitTracker.approachWindowMeters(speedMps)
        val native = LaneGuidance.resolve(route.maneuvers, p.alongMeters, next, route.mode, maxAheadMeters = lead)
            ?.takeIf { it.laneIndex != next && it.lanes.size >= 2 }
        val mapped = crossings.firstOrNull {
            it.meters - p.alongMeters in LaneGuidance.MIN_DISTANCE_METERS..lead &&
                it.meters < step.alongMeters - 30.0
        }
        val nativeSplit = native?.let {
            LaneSplit(
                meters = it.lanePointMeters, lanes = it.lanes, movement = it.movement,
                sameJunctionAsNext = it.sameJunction, mapped = false,
            )
        }
        val mappedSplit = mapped?.let {
            LaneSplit(
                meters = it.meters, lanes = it.lanes, movement = it.movement,
                sameJunctionAsNext = false, mapped = true,
            )
        }
        return LaneGuidance.chooseSplit(nativeSplit, mappedSplit)
    }

    /**
     * Advance the lane-split state machine for this fix and speak at most one timely cue per
     * split: only for a meaningful split, deferred while a turn is imminent, silent in
     * preview/quiet/on-call, and never for walking/cycling (no candidate outside DRIVE).
     */
    private fun updateLaneSplit(p: RouteTracker.Progress) {
        if (route.mode != TravelMode.DRIVE || quiet) {
            if (laneAhead != null) laneAhead = null
            return
        }
        val candidate = laneSplitCandidate(p)
        val urgent = p.distanceToNext != null && p.distanceToNext < 150.0 &&
            candidate != null && !candidate.sameJunctionAsNext
        val voiceEligible = voiceMode == VoiceMode.ALL && !previewing && !Voice.onCall && !stopped && !arrived
        val result = laneSplitTracker.update(
            candidate, p.alongMeters, speedMps, reliableForLanes, routeGeneration, urgent, voiceEligible,
        )
        laneAhead = result.shown
        if (!result.speak) return
        val shown = result.shown ?: return
        // Fully localized phrasing in core: a cs-CZ voice hears Czech units and grammar
        // ("Za 250 metrů, použijte 2 levé pruhy"), never a mixed-language sentence.
        val czech = AppLanguageChoice.language == AppLanguage.CS
        val distance = shown.meters - p.alongMeters
        val phrase = LaneGuidance.splitSpokenText(
            shown.lanes, shown.movement, distance, czech, Fmt.spokenDistance(distance),
        ) ?: return
        speak(phrase)
    }

    /** The road being driven now, for the name under the arrow. */
    val currentRoad: String?
        get() {
            val along = progress?.alongMeters ?: return null
            val i = route.maneuvers.indexOfLast { it.alongMeters <= along + 8 }
            if (i < 0) return null
            return route.maneuvers[i].road?.trim()?.ifEmpty { null }
        }

    /**
     * ", then turn right onto King Street" when the step after [i] comes so soon after it (70 m)
     * there's no time to be told on its own, the way Waze says both together. Not for leaving a
     * roundabout (said with the roundabout) or arriving.
     */
    private fun thenWords(i: Int): String {
        if (route.mode != TravelMode.DRIVE || i >= route.maneuvers.size) return ""
        val j = (i + 1 until route.maneuvers.size).firstOrNull { !route.maneuvers[it].silent } ?: return ""
        val a = route.maneuvers[i]; val b = route.maneuvers[j]
        if (b.leavesRoundabout || b.type == ManeuverType.ARRIVE || b.alongMeters - a.alongMeters >= 70) return ""
        return if (AppLanguageChoice.language == AppLanguage.CS) {
            ", potom ${b.spokenWords.lowercasedFirst()}"
        } else {
            ", then ${b.spokenWords.lowercasedFirst()}"
        }
    }

    /** The one after next, for the "Then" line when two turns come close together. */
    val thenManeuver: Maneuver?
        get() {
            val i = progress?.nextIndex ?: return null
            if (i >= route.maneuvers.size) return null
            val j = (i + 1 until route.maneuvers.size).firstOrNull { !route.maneuvers[it].silent } ?: return null
            val a = route.maneuvers[i]; val b = route.maneuvers[j]
            if (b.leavesRoundabout || b.type == ManeuverType.ARRIVE) return null
            val gap = b.alongMeters - a.alongMeters
            // A straight-through approach with provider lanes keeps the real turn visible in "Then",
            // even when it is farther than the old 300 m two-turns-close rule.
            val straightWithLanes = a.type == ManeuverType.STRAIGHT && a.usableLanes.isNotEmpty()
            return if (gap < 300 || (straightWithLanes && gap < 1_500)) b else null
        }

    /** How far after the next turn the "Then" one comes, for "Then ↰ after 40 yds". */
    val thenGap: Double?
        get() {
            val b = thenManeuver ?: return null
            val a = nextManeuver ?: return null
            val gap = b.alongMeters - a.alongMeters
            return if (gap > 0) gap else null
        }

    private fun update(fix: Fix, heading: Double? = null): RouteTracker.Progress {
        val p = tracker.update(
            fix.coord,
            max(fix.accuracy, 5.0),
            heading,
            fix.elapsedMs,
            speedMps = if (fix.speedKnown) fix.speed else null,
        )
        return p.copy(remainingSeconds = p.remainingSeconds * trafficScale)
    }

    /** [estimated]: a position worked out along the route while GPS is gone, not a real fix. */
    fun handle(loc: Fix, estimated: Boolean = false) {
        if (arrived) return
        val course = heading(loc)
        val p = update(loc, course)
        // One wild GPS sample is diagnostic only. It must not move the watchdog, speed/braking,
        // stopped-near-end timer, arrival, reroute state or any confirmed navigation transition.
        routeFixAccepted = NavFixPolicy.accepts(p.outlier)
        progress = p
        if (!routeFixAccepted) {
            // Single unconfirmed jump: no reliable evidence for the split cue either.
            retireLaneSplit()
            refreshSpeedLimit()
            return
        }
        if (!estimated) {
            realFixMs = elapsedRealtime()
            estimateFrom = null
            if (estimating) estimating = false
            if (loc.speedKnown && lastRealFixAt > 0L && loc.elapsedMs > lastRealFixAt) {
                val dt = (loc.elapsedMs - lastRealFixAt) / 1000.0
                val drop = lastRealSpeedMps - loc.speed
                recentlyDecelerating = dt in 0.0..5.0 && drop >= 2.0 && (dt == 0.0 || drop / dt >= 1.0)
            }
            lastRealSpeedMps = if (loc.speedKnown) max(0.0, loc.speed) else 0.0
            lastRealFixAt = loc.elapsedMs
        }
        if (!demoAlerts) speedMps = max(0.0, loc.speed)
        speedKnownNow = loc.speedKnown
        lastFix = loc
        refreshWalkingHeading()
        if (!estimated) {
            noteFix(loc)
            // A fresh accepted fix is here now, even if the one-second watchdog has not run.
            if (gpsLost) gpsLost = false
        }
        val toPin = loc.coord.distanceTo(destination.location)
        // The shared pure decision is exercised by the B.2.1 DRIVE/WALK/MHD tests. Estimated
        // positions may move the arrow and speak, but never confirm arrival or resolve a deviation.
        val trusted = !estimated
        val arrival = if (trusted) ArrivalPolicy.decide(
            ArrivalPolicy.Input(
                mode = route.mode,
                progress = p,
                toPinMeters = toPin,
                stopsEmpty = stops.isEmpty(),
                speedKnown = loc.speedKnown,
                speedMps = loc.speed,
                nowMillis = loc.timeMillis,
                stoppedNearEndSince = stoppedNearEnd,
            ),
        ) else null
        if (arrival != null) stoppedNearEnd = arrival.stoppedNearEndSince
        if (arrival?.arrived == true) {
            arrived = true
            retireLaneSplit()
            fasterOffer = null
            fasterRoute = null
            clearAlternatives()
            itineraryRequest++
            itinerary = null
            itineraryApplying = false
            itineraryError = null
            estimating = false
            if (!quiet) {
                val arrivedText = if (AppLanguageChoice.language == AppLanguage.CS) {
                    "Dorazili jste do ${destination.name}" + when (destinationSide) {
                        "left" -> ", po levé straně."
                        "right" -> ", po pravé straně."
                        else -> "."
                    }
                } else {
                    "You have arrived at ${destination.name}" + (destinationSide?.let { ", on the $it." } ?: ".")
                }
                speak(arrivedText)
            }
            onArrived?.invoke()
            scope.launch {
                delay(180_000)
                if (arrived && !stopped) onFinished?.invoke()
            }
            return
        }
        if (trusted && ReturnToRoutePolicy.confirmed(route.mode, p, loc.accuracy)) {
            joinedRoute = true
            // Back on the active route: the old deviation is resolved, so a later genuine
            // departure may be dispatched immediately instead of inheriting this cooldown.
            reroutePolicy.resolved()
            // G5: rejoining while still offline clears the pending reroute cleanly.
            if (!Connectivity.online) {
                offlineTracker.onRejoinedRoute()
                offlineGuidance = offlineTracker.state
                offlineReroutePending = false
            }
        }
        val nearPin = arrival?.nearPin ?: (p.remainingMeters < 400 && stops.isEmpty())
        if (trusted && !quiet && p.offRoute && !rerouting && !adoptingRoute && (toPin > 150 || !nearPin) &&
            (joinedRoute || p.offsetMeters > 400) && reroutePolicy.canRequest(now(), inFlight = rerouting)
        ) {
            if (!Connectivity.online) {
                offlineTracker.onOffRoute()
                offlineGuidance = offlineTracker.state
            }
            reroute(loc)
            return
        }
        if (DemoScript.active && p.nextIndex != tracedNext) {
            tracedNext = p.nextIndex
            val m = p.nextIndex?.let { route.maneuvers.getOrNull(it) }
            klog("KiteTrace", "banner: ${app.kite.ui.Banner.headline(m)} | type ${m?.type} road ${m?.road} exit ${m?.exit} lanes ${m?.lanes?.size ?: 0} hint ${m?.laneHint} in ${p.distanceToNext.toInt()} m")
        }
        if (since(tracedAt) >= 3) {
            tracedAt = now()
            klog("KiteTrace", fmt("at %.5f,%.5f along %d off %d next %d in %d offRoute %b speed %d",
                loc.lat, loc.lng, p.alongMeters.toInt(), p.offsetMeters.toInt(), p.nextIndex ?: -1, p.distanceToNext.toInt(), p.offRoute, speedMps.toInt()))
        }
        announce(p)
        updateLaneSplit(p)
        // E1: expire stale measured spans proactively on every fix, so congestion clears
        // cleanly to neutral cyan even in a tunnel/offline where no refresh succeeds.
        expireTrafficIfStale()
        refreshMeasuredFlow()
        if (!p.offRoute && !adoptingRoute) refreshCrossings()
        maybeLoadTurnLanes()
        rollSignalCoverage(p)
        checkTraffic(p, loc)
        checkCameras(p)
        checkWaze(p)
        checkRisk(p)
        checkAircraft(loc)
        checkZones(p)
        if (trusted) checkStops(p)
        refreshSpeedLimit()
        if (route.mode == TravelMode.DRIVE && AppSettings.speedingAlert) {
            speeding.toleranceKmh = SpeedLimitTracker.toleranceKmh(imperial = !Fmt.metric)
            if (speeding.update(if (loc.speedKnown) loc.speed * 3.6 else null, speedLimitKmh, loc.timeMillis / 1000.0)) {
                speak(
                    if (AppLanguageChoice.language == AppLanguage.CS) "Překračujete povolenou rychlost."
                    else "You're over the speed limit.",
                    alert = true,
                )
            }
        }
    }

    /**
     * Add a stop during navigation. The current route, voice state and progress are untouched until
     * the provider returns a usable new route. Existing stops keep their order behind the new one.
     * A newer request, an ended drive or any route change invalidates this answer.
     */
    fun addStop(p: Place) {
        if (stopped || simulationIsolated) return
        // A stop must be routed from the real current position, not a two-minute-old cache.
        val originFix = lastFix?.takeIf { it.ageMs <= 15_000 }
        val from = originFix?.coord ?: progress?.snapped ?: route.polyline.firstOrNull() ?: return
        val proposed = listOf(p) + stops
        val startStops = stops
        stopRequest++
        val req = stopRequest
        val startGeneration = routeGeneration
        stopAdding = true
        stopError = null
        val mode = route.mode
        val course = originFix?.let { if (mode == TravelMode.DRIVE) heading(it) else null }
        val avoid = if (mode == TravelMode.DRIVE) this.avoid else emptyList()
        scope.launch {
            var r = runCatching {
                Directions.routes(
                    from, destination.location, mode, routeOptions.avoidHighways, routeOptions.avoidTolls, !AppSettings.noGoogle,
                    proposed.map { it.location }, course, router = AppSettings.routeProvider,
                    preferApple = mode == TravelMode.DRIVE && AppSettings.routeProvider == RouterChoice.AUTO && appleBasemap,
                    allowApple = appleBasemap,
                    options = routeOptions,
                )
            }.getOrNull()
            val first = r?.routes?.firstOrNull()
            if (avoid.isNotEmpty() && first != null && Directions.touches(first.polyline, avoid) && req == stopRequest) {
                runCatching {
                    Directions.avoiding(from, destination.location, proposed.map { it.location }, avoid)
                }.getOrNull()?.let { r = r?.copy(routes = listOf(it)) }
            }
            if (stopped || req != stopRequest) return@launch
            stopAdding = false
            // A reroute/faster-route adoption happened while this request was in flight. Its route
            // is newer than the one this stop answer was computed against.
            if (routeGeneration != startGeneration) {
                stopError = StopAddError.ROUTE_CHANGED
                return@launch
            }
            // A reached/removed stop or another waypoint edit while the answer was in flight.
            if (stops != startStops) {
                stopError = StopAddError.ROUTE_CHANGED
                return@launch
            }
            val fresh = r?.routes?.firstOrNull()
            if (fresh == null) {
                stopError = StopAddError.ROUTING_FAILED
                speak("Couldn't add a stop at ${p.name}. Your route is unchanged.")
                return@launch
            }
            stops = proposed
            stopVisitIds = listOf("visit-add-$req-${p.id}") + stopVisitIds
            stopError = null
            adopt(fresh)
            onStopAdded?.invoke()
            // Stage D: after Add stop the ordered itinerary is visible immediately, with the new
            // stop first and the final destination retained. The route is already committed here.
            itineraryRequest++
            itinerary = ItineraryDraft(
                stops = stops,
                destination = destination,
                baseStops = stops,
                routeGeneration = routeGeneration,
                requestId = itineraryRequest,
                dwells = stops.mapIndexedNotNull { i, s ->
                    stopDwells[stopVisitIds.getOrNull(i)]?.let { (stopVisitIds[i]) to it }
                }.toMap(),
                baseDestination = destination,
                visitIds = stopVisitIds,
            )
            onItineraryChanged?.invoke()
            speak("Added a stop at ${p.name}. Continuing to ${stops.drop(1).firstOrNull()?.name ?: destination.name}.")
        }
    }

    /** Dismissing the stop panel invalidates an in-flight add without touching the active route. */
    fun cancelStopAdd() {
        stopRequest++
        stopAdding = false
        stopError = null
    }

    /**
     * D6 Pause/Resume guidance. Pausing stops spoken prompts (including alerts) and
     * automatic rerouting/faster offers, and invalidates any in-flight reroute — while
     * fixes, progress tracking and arrival detection keep the trip alive. Resuming
     * re-arms prompts from the current position, marking already-due stages as spoken
     * so nothing stale is re-read; future stages speak normally.
     */
    fun setGuidancePaused(value: Boolean) {
        if (value == pauseGate.paused) {
            guidancePaused = value
            return
        }
        if (value) {
            pauseGate.pause()
            rerouteRequest++
            rerouting = false
            fasterOffer = null
            fasterRoute = null
            Voice.stop()
        } else {
            if (pauseGate.resume()) rearmSpokenStages()
        }
        guidancePaused = pauseGate.paused
    }

    fun toggleGuidancePaused() = setGuidancePaused(!pauseGate.paused)

    private fun rearmSpokenStages() {
        val p = progress ?: return
        val i = p.nextIndex ?: return
        if (i !in route.maneuvers.indices) return
        val drive = route.mode == TravelMode.DRIVE
        val nowD = if (drive) max(40.0, speedMps * 4) else 15.0
        val near = if (drive) max(250.0, speedMps * 12) else 60.0
        val far = if (drive) max(1000.0, speedMps * 40) else 250.0
        val d = p.distanceToNext
        val due = when {
            d <= nowD -> 3
            d <= near -> 2
            d <= far -> 1
            else -> 0
        }
        if (due > 0) {
            spokenStage[i] = maxOf(spokenStage[i] ?: 0, due)
            // Keep the deduplicator in sync: stages marked due here must never re-speak.
            val duePrompt = when (due) {
                3 -> PromptStage.NOW
                2 -> PromptStage.NEAR
                else -> PromptStage.FAR
            }
            promptDedup.tryMark(routeGeneration, i, duePrompt)
        }
    }

    /**
     * D9 confirmed destination change (entrance / car park) or the confirmed final walk.
     * The old destination and route stay live until routing succeeds; a stale answer, a
     * changed route generation or a routing failure leaves both untouched and reports
     * [destinationError]. Explicit user confirmation is the only caller — never automatic.
     */
    fun setDestination(p: Place, walkMode: Boolean = false) {
        if (stopped || arrived || simulationIsolated) return
        val from = lastFix?.takeIf { it.ageMs <= 15_000 }?.coord ?: progress?.snapped ?: return
        val mode = if (walkMode) TravelMode.WALK else route.mode
        val course = if (mode == TravelMode.DRIVE) lastFix?.let { heading(it) } else null
        // The final walk goes straight to the destination; a drive keeps remaining stops.
        val via = if (walkMode) emptyList() else stops.map { it.location }
        val startGeneration = routeGeneration
        destRequest++
        val req = destRequest
        destChanging = true
        destinationError = null
        scope.launch {
            val r = runCatching {
                Directions.routes(
                    from, p.location, mode, routeOptions.avoidHighways, routeOptions.avoidTolls,
                    !AppSettings.noGoogle, via = via, heading = course,
                    router = AppSettings.routeProvider,
                    preferApple = mode == TravelMode.DRIVE && AppSettings.routeProvider == RouterChoice.AUTO && appleBasemap,
                    allowApple = appleBasemap,
                    options = routeOptions,
                )
            }.getOrNull()
            if (stopped || req != destRequest) return@launch
            destChanging = false
            if (routeGeneration != startGeneration) {
                destinationError = if (AppLanguageChoice.language == AppLanguage.CS) {
                    "Trasa se mezitím změnila. Cíl nebyl aktualizován."
                } else {
                    "Your route changed. The destination was not updated."
                }
                return@launch
            }
            val fresh = r?.routes?.firstOrNull()
            if (fresh == null) {
                destinationError = if (AppLanguageChoice.language == AppLanguage.CS) {
                    "Trasu se nepodařilo aktualizovat. Současné navádění zůstává."
                } else {
                    "Couldn't update the route. Your current guidance is unchanged."
                }
                return@launch
            }
            destination = p
            destinationError = null
            adopt(fresh)
        }
    }

    /** Cancelling the confirmation (or the routing) invalidates the in-flight change. */
    fun cancelDestinationChange() {
        destRequest++
        destChanging = false
    }

    fun clearDestinationError() {
        destinationError = null
    }

    private fun checkStops(p: RouteTracker.Progress) {
        val next = stops.firstOrNull() ?: return
        val at = Geo.project(next.location, route.polyline)
        if (at.offset >= 150 || p.alongMeters < at.along - 40) return
        stops = stops.drop(1)
        stopVisitIds.firstOrNull()?.let { passedId ->
            stopVisitIds = stopVisitIds.drop(1)
            stopDwells = stopDwells - passedId
        }
        // A stop passed while its itinerary was open invalidates that draft instead of silently
        // dropping the edit or applying it to a trip that has moved on.
        if (itinerary != null && !itineraryApplying) {
            itineraryRequest++
            itinerary = null
            itineraryError = null
            onItineraryChanged?.invoke()
        }
        speak("You've reached ${next.name}. Continuing to ${stops.firstOrNull()?.name ?: destination.name}.")
    }

    /** The real shape of each roundabout ahead, for the picture in the banner. */
    private fun loadRoundabouts() {
        if (route.mode == TravelMode.WALK || simulationIsolated) return
        val start = route
        quietMerges = emptySet()
        // "Merge onto…" only where a lane really ends: a slip road that becomes a lane of its own is said nothing.
        if (route.mode == TravelMode.DRIVE && start.maneuvers.any { it.type == ManeuverType.MERGE && !it.silent }) {
            scope.launch {
                val gains = Merges.laneGains(start.maneuvers.map { it.copy() }, start.polyline) ?: return@launch
                if (route.id != start.id) return@launch
                quietMerges = gains
                useSteps(route.maneuvers)
            }
        }
        scope.launch {
            var r = start
            // OpenStreetMap's server can be busy: ask again a little later rather than drive on with
            // mini-roundabouts missing (a test drive lost two in Southampton that way).
            suspend fun <T> retried(ask: suspend () -> Pair<T?, Boolean>): T? {
                for (wait in listOf(0L, 15_000L, 45_000L)) {
                    if (wait > 0) { delay(wait); if (route.id != r.id) return null }
                    val (found, failed) = ask()
                    if (found != null || !failed) return found
                }
                return null
            }
            retried { Roundabouts.addMinisOrFail(r.deep()) }?.let { withMinis ->
                if (route.id == r.id) { useSteps(withMinis.maneuvers); r = route }
            }
            if (r.maneuvers.none { it.type == ManeuverType.ROUNDABOUT }) return@launch
            val drawn = retried { Roundabouts.applyOrFail(r.deep()) } ?: return@launch
            if (route.id != r.id || route.maneuvers.size != drawn.maneuvers.size) return@launch
            val steps = route.maneuvers.mapIndexed { i, m -> m.copy(roundabout = drawn.maneuvers[i].roundabout) }.toMutableList()
            // Only the pictures change, not the steps: the tracker keeps its place on the route,
            // like the iPhone's (a new one could snap to the wrong part of a route that loops back).
            route = route.copy(maneuvers = steps)
            // The road matcher's lane counts, where OpenStreetMap's layout came without them.
            Roundabouts.withEntryLanes(route.maneuvers, entryLanes)?.let { route = route.copy(maneuvers = it) }
        }
    }

    /**
     * Fill missing driving lanes from verified OSM turn:lanes, preserving
     * every provider instruction, shape and maneuver identity.
     */
    private fun refreshCrossings(reset: Boolean = false) {
        if (reset) {
            crossingJob?.cancel()
            coveredFrom = -2000.0
            crossings = emptyList()
        }
        if (stopped || arrived || route.mode != TravelMode.DRIVE || simulationIsolated) return
        val from = progress?.alongMeters ?: 0.0
        if (!reset && (crossingJob?.isActive == true || since(crossingAt) < 20 ||
                from - coveredFrom in 0.0..950.0)) return
        crossingAt = now()
        val generation = routeGeneration
        val start = route.deep()
        crossingJob = scope.launch {
            val ways = TurnLaneGuide.corridor(start, from) ?: return@launch
            val found = withContext(Dispatchers.Default) { TurnLaneGuide.crossings(start, from, ways) }
            if (stopped || arrived || generation != routeGeneration || start.id != route.id) return@launch
            coveredFrom = from
            crossings = found
        }
    }

    /** A swipe can jump beyond the initial batch of turns. Resolve that approach on demand. */
    suspend fun loadPreviewLanes(index: Int) {
        if (simulationIsolated) return
        val generation = routeGeneration
        val start = route
        val step = start.maneuvers.getOrNull(index) ?: return
        if (start.mode != TravelMode.DRIVE || !TurnLaneGuide.needsMapping(step)) return
        // Let rapid swipes settle. An in-flight batch may already have filled this step.
        delay(300)
        if (generation != routeGeneration || stopped || arrived ||
            route.maneuvers.getOrNull(index)?.let(TurnLaneGuide::needsMapping) != true) return
        val ways = TurnLaneGuide.waysFor(listOf(step.location)) ?: return
        val single = start.copy(maneuvers = mutableListOf(step.copy()))
        val enriched = withContext(Dispatchers.Default) { TurnLaneGuide.apply(single, ways) } ?: return
        if (generation != routeGeneration || stopped || arrived || start.id != route.id) return
        val current = route.maneuvers.getOrNull(index) ?: return
        if (current.type != step.type || current.alongMeters != step.alongMeters ||
            !TurnLaneGuide.needsMapping(current)) return
        val steps = route.maneuvers.toMutableList()
        steps[index] = current.copy(lanes = enriched.maneuvers.single().lanes, lanesAt = current.alongMeters)
        route = route.copy(maneuvers = steps)
    }

    /** A later batch may not have covered this approach yet; refresh only when it matters. */
    private fun maybeLoadTurnLanes() {
        if (route.mode != TravelMode.DRIVE || simulationIsolated) return
        val next = progress?.nextIndex?.let { route.maneuvers.getOrNull(it) } ?: return
        if (!TurnLaneGuide.needsMapping(next) || turnLaneJob?.isActive == true) return
        if (since(turnLaneAt) < 20) return
        loadTurnLanes()
    }

    private fun loadTurnLanes() {
        if (route.mode != TravelMode.DRIVE || simulationIsolated) return
        if (route.maneuvers.none(TurnLaneGuide::needsMapping)) return
        turnLaneJob?.cancel()
        turnLaneAt = now()
        val generation = routeGeneration
        val start = route
        turnLaneJob = scope.launch {
            val enriched = TurnLaneGuide.enrich(start.deep(), progress?.alongMeters ?: 0.0) ?: return@launch
            if (stopped || arrived || generation != routeGeneration || route.id != start.id || route.maneuvers.size != enriched.maneuvers.size) return@launch
            val steps = route.maneuvers.mapIndexed { i, m ->
                val e = enriched.maneuvers[i]
                if (TurnLaneGuide.needsMapping(m) && e.lanes.isNotEmpty() && e.lanes.all { it.mapped } &&
                    m.type == e.type && m.alongMeters == e.alongMeters &&
                    e.lanesAt == e.alongMeters
                ) {
                    m.copy(lanes = e.lanes, lanesAt = e.lanesAt)
                } else m
            }
            route = route.copy(maneuvers = steps.toMutableList())
        }
    }

    /** New steps on the same route line: what was already said stays said, step by step. */
    private fun useSteps(steps0: List<Maneuver>) {
        val steps = steps0.map { if (it.type == ManeuverType.MERGE && it.alongMeters in quietMerges) it.copy(silent = true) else it }
        val old = route.maneuvers
        fun moved(i: Int): Int? {
            if (i >= old.size) return null
            return steps.indexOfFirst { it.alongMeters == old[i].alongMeters }.takeIf { it >= 0 }
        }
        val stages = mutableMapOf<Int, Int>()
        spokenStage.forEach { (k, v) -> moved(k)?.let { stages[it] = max(stages[it] ?: 0, v) } }
        spokenStage = stages
        toldContinue = toldContinue.mapNotNull { moved(it) }.toMutableSet()
        route = route.copy(maneuvers = steps.toMutableList())
        tracker = RouteTracker(route)
        lastFix?.let { progress = update(it) }
    }

    private fun setLimits(l: List<SpeedLimit>) {
        route = route.copy(speedLimits = l)
        refreshSpeedLimit()
    }

    /** Keep an early near-term signal when a later partial route reply knows only its far end. */
    private fun mergeSignals(incoming: List<RoadSignal>) {
        if (incoming.isEmpty()) return
        val merged = Signals.mergeSignals(routeSignals, incoming)
        if (merged != routeSignals) {
            routeSignals = merged
            lastSignalsAtMs = now()
            camerasTick++
        }
    }

    private fun loadCameras() {
        routeCameras = emptyList()
        cameraAhead = null
        zones = emptyList()
        zoneEntry = null
        averageCheck = null
        routeSignals = emptyList()
        camerasTick++
        val line = route.polyline
        val id = route.id
        // A quiet transit ride is not road guidance: no lights, STOP signs, crossings or cameras.
        // A simulated drive is likewise isolated from all live road probes.
        if (quiet || simulationIsolated) return
        if (route.mode != TravelMode.DRIVE) {
            subscribeToSignals(id)
            return
        }
        val s = AppSettings
        val speed = s.speedCameras; val plate = s.plateCameras
        // Waze's speed cameras too, while Waze is switched on.
        WazeCameras.enabled = s.wazeOn
        fullRoadData = false
        matchedLimits = false
        matchedWays = emptyList()
        entryLanes = emptyList()
        val matcher = scope.async {
            val found = Valhalla.speedLimits(line) { partial ->
                withContext(Dispatchers.Main) {
                    if (route.id == id && partial.isNotEmpty()) { matchedLimits = true; setLimits(partial) }
                }
            }
            if (found == null || route.id != id || found.limits.isEmpty()) {
                // A long drive's later miles didn't come back (the server timed out on one piece): the
                // first miles were already shown, but the rest must still come from the road data below,
                // or the sign stays blank past the first 25 km for the whole drive.
                if (route.id == id) matchedLimits = false
                return@async false
            }
            matchedLimits = true
            setLimits(found.limits)
            matchedWays = found.ways
            // How many lanes go into each roundabout, in case OpenStreetMap's own answer doesn't come.
            entryLanes = found.entries
            Roundabouts.withEntryLanes(route.maneuvers, found.entries)?.let { route = route.copy(maneuvers = it) }
            routeCameras = onOurSide(routeCameras)
            camerasTick++
            withContext(Dispatchers.IO) { RoadCache.shared.add(found.ways.filter { it.kmh != null }, emptyList(), emptyList()) }
            true
        }
        suspend fun useKnown() {
            val known = withContext(Dispatchers.Default) {
                val k = RoadCache.shared.along(line)
                val cams = CameraAlerts.project(k.cameras.filter { if (it.kind == RoadCamera.Kind.SPEED) speed else plate }, line)
                Triple(
                    cams,
                    if (k.ways.isEmpty()) emptyList() else Overpass.speedLimits(k.ways, line),
                    k.signals,
                )
            }
            if (route.id != id) return
            if (!fullRoadData) {
                if (known.second.isNotEmpty() && !matchedLimits) setLimits(known.second)
                routeCameras = onOurSide(known.first)
                zones = CameraAlerts.averageZones(known.first)
            }
            // Exact cached signals still merge after a partial full-route reply; the saved
            // records keep the same facing/direction/parent-way evidence the live answer had.
            mergeSignals(known.third)
            camerasTick++
        }
        scope.launch { useKnown() }
        // Signals/STOP/crossings must not wait for the Valhalla speed-limit matcher. Reuse the
        // exact-route evidence warmed by the route preview (or join its in-flight request); only
        // with no such evidence start the bounded signals-only route query. The full route answer
        // below then refreshes the same set. A replaced route id invalidates the prefetch.
        subscribeToSignals(id)
        scope.launch {
            val limits = !matcher.await()
            var result = Overpass.alongRoute(line, speed, plate, limits)
            repeat(2) {
                if (result == null && route.id == id) {
                    delay(20_000)
                    result = Overpass.alongRoute(line, speed, plate, limits)
                }
            }
            // OpenStreetMap never answered: Waze's cameras, read in the meantime, still show.
            val found = result ?: run { if (route.id == id) useKnown(); return@launch }
            if (route.id != id) return@launch
            fullRoadData = true
            routeCameras = onOurSide(CameraAlerts.project(found.cameras, line))
            if (!matchedLimits) setLimits(Overpass.speedLimits(found.ways, line))
            zones = CameraAlerts.merge(found.zones, CameraAlerts.averageZones(routeCameras))
            mergeSignals(found.signals)
            camerasTick++
        }
    }

    private fun publishSignals(id: String) {
        if (route.id != id || stopped || simulationIsolated) return
        val batch = RouteSignalPrefetch.peek(id) ?: return
        if (batch === lastSignalBatch) return
        lastSignalBatch = batch
        mergeSignals(Signals.forMode(batch, route.mode))
    }

    private fun subscribeToSignals(id: String) {
        if (route.id != id || stopped || simulationIsolated) return
        lastSignalBatch = null
        publishSignals(id)
        RouteSignalPrefetch.warm(scope, route) { publishSignals(id) }
    }

    private fun rollSignalCoverage(p: RouteTracker.Progress) {
        if (quiet || demoAlerts || simulationIsolated) return
        val id = route.id
        RouteSignalPrefetch.extend(scope, route, p.alongMeters) { publishSignals(id) }
    }

    private fun checkCameras(p: RouteTracker.Progress) {
        if (demoAlerts) return
        // Inactive installations stay on the map and in the cache, but are outside all guidance.
        val candidates = CameraAlerts.warnable(routeCameras)
        val meters = candidates.map { it.along }
        // Keep the card up, counting down, until its own camera is passed.
        cameraAhead?.let { ahead ->
            val left = cameraAheadAt - p.alongMeters
            cameraAhead = if (left > 0 && left < CameraAlerts.maxLead) ahead.copy(meters = left) else null
        }
        val spoken = candidates.indices.filter { spokenCameras.contains(candidates[it].camera.id) }.toSet()
        val i = CameraAlerts.due(meters, p.alongMeters, speedMps, spoken) ?: return
        val cam = candidates[i].camera
        // A speed camera's card stays up until it's passed: a plate camera just after it waits its turn.
        if (cam.kind != RoadCamera.Kind.SPEED && cameraAhead?.kind == RoadCamera.Kind.SPEED) return
        if (cam.quiet) spokenCameras.add(cam.id)
        // Only the same kind, though: a number plate camera just before a speed camera mustn't use up its warning.
        else meters.forEachIndexed { j, m ->
            if (m >= meters[i] && m - meters[i] < 200 && candidates[j].camera.kind == cam.kind) spokenCameras.add(candidates[j].camera.id)
        }
        val ahead = meters[i] - p.alongMeters
        val limit = if (cam.kind == RoadCamera.Kind.SPEED) (cam.maxspeedKmh ?: route.speedLimit(meters[i])) else null
        cameraAhead = CameraAlert(cam.kind, ahead, max(ahead, 1.0), limit)
        cameraAheadAt = meters[i]
        // The same posted limit, not the same figure (a camera's own 70 mph and the road's mapped 70 can differ
        // by a fraction of a km/h), so a row of M3 cameras was said 10 times in 9 minutes.
        val repeatRun = since(cameraSpokenAt) < 150 && limit?.let { Fmt.spokenSpeed(it) } == cameraSpokenLimit?.let { Fmt.spokenSpeed(it) }
        if (AppSettings.cameraWarnings && cam.kind == RoadCamera.Kind.SPEED && !cam.quiet) {
            chime()
            if (!repeatRun) {
                speak((if (cam.average) "Average speed camera ahead" else "Speed camera ahead") + (limit?.let { ", limit ${Fmt.spokenSpeed(it)}." } ?: "."), alert = true)
            }
            cameraSpokenAt = now()
            cameraSpokenLimit = limit
        }
    }

    /** Live Waze reports along the route; asked again at the existing safe guided window. */
    private fun loadWaze() {
        if (demoAlerts) return
        if (simulationIsolated) {
            routeWaze = emptyList()
            closureAlerts = emptyList()
            liveAlerts = emptyList()
            wazeAhead = null
            return
        }
        if (route.mode != TravelMode.DRIVE || !AppSettings.wazeOn || wazeLoading) return
        wazeLoading = true
        wazeAt = now()
        val line = route.polyline; val id = route.id
        val at = progress?.alongMeters ?: 0.0
        val window = Geo.slice(line, max(at - 200, 0.0), at + 60_000)
        val here = progress?.let { Geo.point(line, it.alongMeters) } ?: line[0]
        val ahead = Geo.slice(line, max(at - 200, 0.0), at + 40_000)
        scope.launch {
            val closures = async { runCatching { Waze.alongRoute(if (window.size >= 2) window else line) }.getOrNull() }
            val live = runCatching { WazeLive.shared.alongRoute(if (ahead.size >= 2) ahead else line, here) }.getOrNull()
            val found = closures.await()
            wazeLoading = false
            if (route.id != id) return@launch
            if (found != null) { WazeHistory.record(found); closureAlerts = found }
            if (live != null) {
                WazeHistory.record(live)
                liveAlerts = live
                liveAt = now()
            } else if (liveAlerts.isNotEmpty() && since(liveAt) > 300) {
                liveAlerts = emptyList()
            }
            val merged = linkedMapOf<String, WazeAlert>()
            for (a in closureAlerts + liveAlerts) merged[a.id] = a
            // E5: direction + per-kind freshness + spatial/kind dedup before anything alerts.
            routeWaze = RoadIncidentFilter.filter(Waze.project(merged.values.toList(), line), line, now())
                .map { PlacedAlert(it.alert, it.alongMeters) }
        }
    }

    private fun checkWaze(p: RouteTracker.Progress) {
        if (demoAlerts) return
        val s = AppSettings
        if (since(wazeAt) > WazeRefreshPolicy.guidedIntervalMs / 1_000L) loadWaze()
        wazeAhead?.let { ahead ->
            val hit = routeWaze.firstOrNull { it.alert.id == ahead.alert.id }
            wazeAhead = if (hit != null && hit.along > p.alongMeters - 10) {
                val a = ahead.copy(meters = max(hit.along - p.alongMeters, 0.0))
                if (a.meters > 0) a else null
            } else null
        }
        if (!s.wazeOn || speedMps < CameraAlerts.movingFloor) return
        val lead = min(max(speedMps * 20, 250.0), 1200.0)
        val next = routeWaze.firstOrNull {
            !spokenWaze.contains(it.alert.id) && s.shows(it.alert) && it.along > p.alongMeters && it.along - p.alongMeters <= lead
        } ?: return
        // A police car or a crash is never folded into a lesser report next to it, though.
        val major = setOf(WazeAlert.Kind.POLICE, WazeAlert.Kind.ACCIDENT)
        for (w in routeWaze) if ((abs(w.along - next.along) < 60 && (w.alert.kind == next.alert.kind || w.alert.kind !in major)) ||
            (w.alert.kind == next.alert.kind && abs(w.along - next.along) < 400)) spokenWaze.add(w.alert.id)
        val ahead = next.along - p.alongMeters
        wazeAhead = WazeAhead(next.alert, ahead, max(ahead, 1.0))
        wazeWarned++
        Voice.buzz()
        if (s.wazeVoice && !Voice.onCall) {
            chime()
            speak("${next.alert.spoken.dropLast(1)}, in ${Fmt.spokenDistance(ahead)}.", alert = true)
        }
    }

    /** The police risk for the next 3 km, worked out again every 20 seconds. */
    private fun checkRisk(p: RouteTracker.Progress) {
        if (demoAlerts) return
        if (simulationIsolated) { policeRisk = null; return }
        val s = AppSettings
        if (route.mode != TravelMode.DRIVE || !s.wazeOn || !s.policeRisk || !s.wazePolice) { policeRisk = null; return }
        if (since(riskAt) <= 20) return
        riskAt = now()
        if (riskPast == null) riskPast = WazeHistory.reports
        val to = p.alongMeters + 3000
        val ahead = Geo.slice(route.polyline, p.alongMeters, to)
        val live = routeWaze.count { it.alert.kind == WazeAlert.Kind.POLICE && s.shows(it.alert) && it.along > p.alongMeters && it.along < to }
        val score = PoliceRisk.score(ahead, riskPast ?: emptyList(), live)
        val was = policeRisk?.let { PoliceRisk.level(it) } ?: PoliceRisk.Level.LOW
        policeRisk = score
        if (PoliceRisk.level(score) == PoliceRisk.Level.HIGH && was != PoliceRisk.Level.HIGH && s.wazeVoice && !Voice.onCall &&
            since(riskSpokenAt) > 600 &&
            (live == 0 || PoliceRisk.level(PoliceRisk.score(ahead, riskPast ?: emptyList(), 0)) == PoliceRisk.Level.HIGH)) {
            riskSpokenAt = now()
            speak("Police hotspot ahead.", alert = true)
        }
    }

    /** Police aircraft near the user, asked every 30 seconds while driving. */
    private fun checkAircraft(loc: Fix) {
        if (demoAlerts) return
        if (simulationIsolated) { aircraftNear = null; return }
        if (route.mode != TravelMode.DRIVE || !AppSettings.policeAircraft) { aircraftNear = null; return }
        val here = loc.coord
        aircraftNear?.let {
            val d = it.aircraft.location.distanceTo(here)
            // No answer for two minutes (no signal), or 10 km past where it was: it's no longer nearby.
            aircraftNear = if (d < 10_000 && since(aircraftSeenAt) < 120) it.copy(meters = d) else null
        }
        if (aircraftLoading || since(aircraftAt) <= 30) return
        aircraftLoading = true
        aircraftAt = now()
        scope.launch {
            val found = runCatching { Aircraft.police(here, 10) }.getOrNull()
            aircraftLoading = false
            if (found == null || stopped) return@launch
            aircraftSeenAt = now()
            val me = lastFix?.coord ?: here
            val nearest = found.map { it to it.location.distanceTo(me) }.filter { it.second < 10_000 }.minByOrNull { it.second }
            aircraftNear = nearest?.let { AircraftNear(it.first, it.second) }
            val a = nearest?.first ?: return@launch
            if (spokenAircraft.add(a.id)) {
                Voice.buzz()
                chime()
                if (!Voice.onCall) speak("${a.title} nearby.", alert = true)
            }
        }
    }

    /** Average speed checks: say when one starts and ends, and keep the user's average on screen. */
    private fun checkZones(p: RouteTracker.Progress) {
        if (demoAlerts) return
        val at = p.alongMeters
        // How far along the carried check's road the car is now, while it's still on that road.
        var carried: Double? = null
        zoneCarry?.let { c ->
            val on = Geo.project(p.snapped, c.rest)
            if (c.rest.size >= 2 && on.offset < 40 && on.along < Geo.length(c.rest) - 10 && since(c.at) < 600) carried = c.driven + on.along
            // Off that road, past its end or long ago: a check from here on is a new one.
            else zoneCarry = null
        }
        val inside = zones.indexOfFirst { at >= it.startMeters && at <= it.endMeters }.takeIf { it >= 0 }
        zoneEntry?.let { entry ->
            // The list of checks is replaced as road data comes in: the same stretch of road is
            // the same check, not one ending and another starting ("ended" then "for 2 miles").
            val same = inside?.let { zones[it] }?.takeIf { it.startMeters <= entry.end && it.endMeters >= entry.start }
            if (same != null) {
                zoneEntry = entry.copy(start = same.startMeters, end = same.endMeters, kmh = same.kmh ?: entry.kmh)
            } else {
                zoneEntry = null
                averageCheck = null
                if (AppSettings.cameraWarnings) speak("Average speed check ended.", alert = true)
            }
        }
        val i = inside ?: return
        val z = zones[i]
        val limit = z.kmh ?: route.speedLimit(at)
        if (zoneEntry == null) {
            // Rerouted inside a check and still on its road: the same check, carried on quietly
            // with the average so far (every metre driven in it, the reroute included).
            val c = zoneCarry
            val driven = carried
            // A different limit is a different check, even on a road right next to it.
            val ck = c?.kmh; val zk = z.kmh
            if (c != null && driven != null && (ck == null || zk == null || abs(ck - zk) < 2)) {
                zoneEntry = ZoneEntry(z.startMeters, z.endMeters, c.time, at - driven, zk ?: ck)
            } else {
                zoneEntry = ZoneEntry(z.startMeters, z.endMeters, now(), at, zk)
                if (AppSettings.cameraWarnings) {
                    chime()
                    speak("Average speed check for ${Fmt.spokenDistance(z.endMeters - at)}" + (limit?.let { ", limit ${Fmt.spokenSpeed(it)}." } ?: "."), alert = true)
                }
            }
            zoneCarry = null
        }
        val entry = zoneEntry ?: return
        val secs = since(entry.time)
        val avg = if (secs > 5) (at - entry.along) / secs * 3.6 else speedMps * 3.6
        averageCheck = AverageCheck(limit, avg, z.endMeters - at)
    }

    /** Tapping the Waze card puts it away; the report still won't be warned about again. */
    fun dismissWaze() { wazeAhead = null }

    // For the build's screenshots only: made-up warnings, so every run shows the same thing.
    private var demoAlerts = false
    private var demoLimitKmh: Double? = null
    private var demoLimitDrop: LimitDrop? = null

    /** For the build's screenshots: 60 now, dropping to 30 in 300 yards. */
    fun showDemoLimitDrop() {
        demoLimitDrop = LimitDrop(48.3, 274.0)
        showDemoSpeed(96.6, 52.0)
    }
    var demoManeuver by mutableStateOf<Maneuver?>(null); private set

    fun showDemoRoundabout() {
        demoManeuver = Maneuver(ManeuverType.ROUNDABOUT, "At the roundabout, take the 6th exit onto M27", LatLng(50.87, -1.27), 0.0, 400.0,
            road = "M27", exit = 6, roundabout = RoundaboutShape(exits = listOf(262.0, 300.0, 338.0, 20.0, 62.0, 108.0), taken = 5,
                entriesOnly = listOf(150.0), clockwise = true, complete = true))
    }

    fun showDemoAlerts() {
        demoAlerts = true
        cameraAhead = CameraAlert(RoadCamera.Kind.SPEED, 180.0, 400.0, 48.3)
        averageCheck = AverageCheck(80.5, 77.0, 2400.0)
        // 38 in a 30, so the screenshots show the speed sign gone red.
        showDemoSpeed(48.3, 38.0)
    }

    fun showDemoSpeed(limitKmh: Double, mph: Double) {
        demoAlerts = true
        demoLimitKmh = limitKmh
        speedLimitKmh = limitKmh
        speedMps = mph / 2.23694
        speedKnownNow = true
    }

    /** For the build's screenshots: standstill traffic up the road, shown small over the trip bar. */
    fun showDemoTraffic() {
        demoAlerts = true
        val here = progress?.let { Geo.point(route.polyline, it.alongMeters + 130) } ?: route.polyline.firstOrNull() ?: LatLng(0.0, 0.0)
        val a = WazeAlert(id = "demo-jam", kind = WazeAlert.Kind.JAM, subtype = "JAM_STAND_STILL_TRAFFIC", location = here, street = "A335",
            reportedAtMillis = nowMillis() - 4 * 60_000, thumbsUp = 1, reliability = 7)
        wazeAhead = WazeAhead(a, 130.0, 600.0)
    }

    fun showDemoWaze() {
        demoAlerts = true
        val here = progress?.let { Geo.point(route.polyline, it.alongMeters + 300) } ?: route.polyline.firstOrNull() ?: LatLng(0.0, 0.0)
        val a = WazeAlert(id = "demo-police", kind = WazeAlert.Kind.POLICE, subtype = "POLICE_HIDING", location = here, street = "A9",
            reportedAtMillis = nowMillis() - 7 * 60_000, thumbsUp = 3, reliability = 8)
        wazeAhead = WazeAhead(a, 260.0, 600.0)
        policeRisk = 72
        aircraftNear = AircraftNear(PoliceAircraft(id = "demo-heli", callsign = "NPAS15", location = here, altitudeFeet = 1400.0, helicopter = true), 3200.0)
    }

    private fun chime() {
        if (muted || stopped || pauseGate.paused || Voice.onCall) return
        Voice.chime()
    }

    private fun announce(p: RouteTracker.Progress) {
        if (quiet) return
        if (rerouting) return
        // D10: turn prompts never fire while paused, while another maneuver is being
        // previewed, or during a phone call. Nothing is marked in those windows, so the
        // next timely stage speaks fresh instead of a stale repeat after the window ends.
        // Urgent alerts bypass announce() entirely (gated in speak() by mode/pause only).
        if (pauseGate.paused || previewing || Voice.onCall) return
        val i = p.nextIndex ?: return
        if (i >= route.maneuvers.size) return
        val m = route.maneuvers[i]
        val d = p.distanceToNext
        val stage = spokenStage[i] ?: 0
        val drive = route.mode == TravelMode.DRIVE
        val czech = AppLanguageChoice.language == AppLanguage.CS
        val frequency = AppSettings.voiceFrequency
        fun inDistance(): String = VoicePromptPolicy.inDistance(d, czech, Fmt.spokenDistance(d))
        // D12: one buzz per walking turn stage, deduped by the stage marks below and
        // never while paused or while the user is previewing another junction.
        fun buzzTurn(stageNo: Int) {
            if (route.mode == TravelMode.WALK && WalkingCompassPolicy.turnHapticStage(stageNo) &&
                !pauseGate.paused && !previewing && !stopped
            ) Voice.buzz()
        }
        val nowD = if (drive) max(40.0, speedMps * 4) else 15.0
        val near = if (drive) max(250.0, speedMps * 12) else 60.0
        val far = if (drive) max(1000.0, speedMps * 40) else 250.0
        if (d <= nowD && stage < 3) {
            spokenStage[i] = 3
            if (m.type == ManeuverType.ARRIVE) return
            if (m.leavesRoundabout) {
                val r = route.maneuvers.subList(0, i).lastOrNull { it.type == ManeuverType.ROUNDABOUT }
                if (r != null && m.alongMeters - r.alongMeters < 150) return
            }
            // Stage 3 ("now") speaks at every frequency; the deduplicator makes a repeat
            // impossible even across preview/interruption/resume boundaries.
            if (promptDedup.tryMark(routeGeneration, i, PromptStage.NOW)) {
                buzzTurn(3)
                speak(m.spokenWords + thenWords(i), urgent = true)
            }
        } else if (m.leavesRoundabout) {
            return
        } else if (d <= near && d > nowD + 30 && stage < 2) {
            spokenStage[i] = 2
            val lane = if (czech) {
                // Never glue English lane advice onto a Czech sentence.
                if (LaneGuide.lanes(m) != null) ". Použijte doporučený jízdní pruh" else ""
            } else {
                LaneGuide.lanes(m)?.let { g ->
                    if (g.second.startsWith("Lane")) ". Use " + g.second.lowercase().replace("from left", "from the left")
                    else ". Use the ${g.second.lowercase()}"
                } ?: ""
            }
            val words = if (m.type == ManeuverType.ARRIVE) {
                if (czech) {
                    when (destinationSide) {
                        "left" -> "cíl je po levé straně"
                        "right" -> "cíl je po pravé straně"
                        else -> "cíl je před vámi"
                    }
                } else {
                    destinationSide?.let { "your destination is on the $it" } ?: "your destination is ahead"
                }
            } else m.spokenWords.lowercasedFirst()
            if (VoicePromptPolicy.stageAllowed(frequency, 2) &&
                promptDedup.tryMark(routeGeneration, i, PromptStage.NEAR)
            ) {
                buzzTurn(2)
                speak("${inDistance()}, $words${if (m.type == ManeuverType.ARRIVE) "" else thenWords(i)}$lane")
            }
        } else if (d <= far && d > near + 150 && stage < 1 && m.type != ManeuverType.ARRIVE) {
            spokenStage[i] = 1
            if (Voice.onCall) return
            if (VoicePromptPolicy.stageAllowed(frequency, 1) &&
                promptDedup.tryMark(routeGeneration, i, PromptStage.FAR)
            ) {
                speak("${inDistance()}, ${m.spokenWords.lowercasedFirst()}")
            }
        } else if (drive && d > 3000 && stage < 1 && !toldContinue.contains(i) && justPassed(p)) {
            toldContinue.add(i)
            if (!Voice.onCall && VoicePromptPolicy.stageAllowed(frequency, 1) &&
                promptDedup.tryMark(routeGeneration, i, PromptStage.CONTINUE)
            ) speak(continueWords(d))
        }
    }

    /** E1: drop measured spans whose own observation aged out; geometry/route untouched. */
    private fun expireTrafficIfStale() {
        if (route.measuredTrafficSpans.isEmpty()) return
        val expired = TrafficFlowRoute.expire(route, now())
        if (expired.measuredTrafficSpans.size != route.measuredTrafficSpans.size) {
            route = route.withFlowFrom(expired)
            refreshTrafficCoverage()
        }
    }

    /**
     * Refresh measured directional flow independently of the provider ETA check. Failure keeps
     * the last confirmed spans; after five minutes they expire instead of becoming stale colour.
     */
    fun refreshMeasuredFlow(force: Boolean = false) {
        if (quiet || stopped || arrived || route.mode != TravelMode.DRIVE || !AppSettings.traffic || simulationIsolated) return
        if (!force && !TrafficRefreshPolicy.due(flowAt, now(), flowLoading)) return
        val routeId = route.id
        val generation = routeGeneration
        flowLoading = true
        flowAt = now()
        flowRequest++
        val request = flowRequest
        scope.launch {
            try {
                // J1: at a standstill (traffic light, garage, static GPS test) freshForRoute
                // expires and the origin used to be null, so Directions traffic was never
                // fetched at all. Fall back for the traffic QUERY only (never rerouting):
                // snapped progress, then last known fixes, then the route head.
                val origin = lastFix?.takeIf { it.freshForRoute }?.coord
                    ?: LocationService.last?.takeIf { it.freshForRoute }?.coord
                    ?: progress?.snapped
                    ?: lastFix?.coord
                    ?: LocationService.last?.coord
                    ?: route.polyline.firstOrNull()
                val plan = origin?.let { RouteEndpoints(it, destination.location, stops.map { stop -> stop.location }) }
                val (decoratedRoutes, fetches) = listOf(route).withLiveFlowResult(plan)
                val decorated = decoratedRoutes.single()
                if (request != flowRequest || !AppSettings.traffic) return@launch
                if (stopped || arrived || route.id != routeId || routeGeneration != generation) return@launch
                lastTrafficFetch = fetches.firstOrNull()
                val next = TrafficFlowRoute.expire(decorated, now())
                if (next.trafficSpans != route.trafficSpans || next.measuredTrafficSpans != route.measuredTrafficSpans ||
                    next.trafficAttribution != route.trafficAttribution
                ) {
                    route = route.withFlowFrom(next)
                }
                refreshTrafficCoverage()
            } finally {
                if (request == flowRequest) flowLoading = false
            }
        }
    }

    /** Traffic OFF clears measured colour from the accepted route, keeping geometry untouched. */
    fun clearMeasuredFlow() {
        flowRequest++
        flowLoading = false
        lastTrafficFetch = null
        if (route.measuredTrafficSpans.isEmpty() && route.trafficAttribution == null) {
            refreshTrafficCoverage()
            return
        }
        route = route.copy(
            measuredTrafficSpans = emptyList(),
            trafficAttribution = null,
        )
        refreshTrafficCoverage()
    }

    /** Every few minutes, asks the already-authorised provider for another way from here. */
    private fun checkTraffic(p: RouteTracker.Progress, loc: Fix) {
        if (quiet || simulationIsolated) return
        val mode = route.mode
        val cooldown = when (mode) {
            TravelMode.DRIVE -> 240.0
            TravelMode.BIKE -> 360.0
            TravelMode.WALK -> 600.0
        }
        if (pauseGate.paused || rerouting || trafficLoading || fasterOffer != null || alternativesOpen || p.offRoute || p.distanceToNext < 60.0 ||
            p.remainingMeters <= 150.0 || since(trafficAt) <= cooldown) return
        if (loc.ageMs > 10_000 || loc.accuracy > 50.0) return
        trafficLoading = true
        trafficAt = now()
        trafficRequest++
        val request = trafficRequest
        val from = loc.coord
        val course = if (mode == TravelMode.DRIVE) heading(loc) else null
        val routeId = route.id
        val total = Geo.length(route.polyline)
        val referenceLive = route.trafficSeconds != null
        val to = destination.location
        val via = stops.map { it.location }
        scope.launch {
            val result = runCatching {
                Directions.routes(
                    from, to, mode, routeOptions.avoidHighways, routeOptions.avoidTolls, !AppSettings.noGoogle,
                    via = via, heading = course, alternatives = true, router = AppSettings.routeProvider,
                    preferApple = mode == TravelMode.DRIVE && AppSettings.routeProvider == RouterChoice.AUTO && appleBasemap,
                    allowApple = appleBasemap,
                    options = routeOptions,
                )
            }.getOrNull()
            trafficLoading = false
            if (request != trafficRequest || stopped || arrived || route.id != routeId || rerouting || alternativesOpen) return@launch
            val nowP = progress ?: return@launch
            val routes = result?.routes.orEmpty()
            // Only compare durations from the same traffic model; Valhalla has no live Google spans.
            // A candidate that goes back along a road tapped away on the plan is no offer at all.
            val comparable = routes.filter {
                (it.trafficSeconds != null) == referenceLive &&
                    (mode != TravelMode.DRIVE || avoid.isEmpty() || !Directions.touches(it.polyline, avoid))
            }
            val candidates = comparable.map {
                FasterCandidate(
                    durationSeconds = it.durationSeconds,
                    distanceMeters = it.distanceMeters,
                    polyline = it.polyline,
                    summary = it.summary,
                    hasLiveTraffic = it.trafficSeconds != null,
                )
            }
            val choice = FasterRoutes.choose(
                referenceSeconds = nowP.remainingSeconds.coerceAtLeast(1.0),
                remainingMeters = nowP.remainingMeters,
                currentPolyline = Geo.slice(route.polyline, nowP.alongMeters, Geo.length(route.polyline)),
                candidates = candidates,
                rejectedSignature = rejectedAlternative,
            )
            if (choice == null) return@launch
            // E2: only a credible saving may interrupt, and only within the offer limiter.
            // Waypoints/avoidances/route options were already preserved in the request above.
            if (!FasterOfferPolicy.isCredible(choice, nowP.remainingSeconds)) return@launch
            if (!fasterLimiter.canOffer(choice.signature, now())) return@launch
            val fresh = comparable[choice.index]
            offerFaster(fresh, choice, nowP)
        }
    }

    /**
     * Shows a real choice as a card. Nothing is adopted until the user taps **Use it**; the expiry
     * timer only dismisses the card, so an ignored same-speed offer can never change the route.
     */
    private fun offerFaster(fresh: Route, choice: FasterChoice, p: RouteTracker.Progress) {
        if (alternativesOpen || pauseGate.paused) return
        val minutes = max(1, (choice.savingSeconds / 60).roundToInt())
        val clean = AppSettings.cleanCar
        val had = (RoadCharges.on(remainingLineFor(p)) + CleanAirZones.on(remainingLineFor(p), clean)).map { it.name }.toSet()
        val charges = (RoadCharges.on(fresh.polyline) + CleanAirZones.on(fresh.polyline, clean)).filter { it.name !in had }
        fun label(c: RoadCharge) = c.name + (c.price?.let { " $it" } ?: "")
        val offer = FasterOffer(
            minutes, fresh.summary, now() + FASTER_WAIT_MS,
            fresh.distanceMeters - p.remainingMeters,
            charges.map(::label), charges.filter { it.zone }.map(::label).toSet(),
            kind = choice.kind,
            savingSeconds = choice.savingSeconds,
            signature = choice.signature,
        )
        fasterRoute = fresh
        fasterOffer = offer
        fasterLimiter.recordOffer(now())
        val czech = AppLanguageChoice.language == AppLanguage.CS
        when (choice.kind) {
            FasterKind.SAME -> speak(
                if (czech) "Jiná trasa trvá stejně dlouho. Klepnutím ji použijte."
                else "Another route takes the same time. Tap Use it to take it."
            )
            FasterKind.APPROX -> speak(
                if (czech) "Jiná trasa trvá přibližně stejně dlouho."
                else "Another route takes about the same time."
            )
            FasterKind.FASTER -> speak(
                if (czech) "Našel jsem rychlejší trasu. Ušetří $minutes min."
                else "Found a faster route. It saves $minutes minutes."
            )
        }
        scope.launch {
            delay(FASTER_WAIT_MS)
            // Expiry is not acceptance: the accepted route keeps running untouched.
            if (fasterOffer === offer) {
                fasterOffer = null
                fasterRoute = null
                fasterLimiter.recordRejection(offer.signature, now())
                trafficAt = now() + 600_000
            }
        }
    }

    private fun remainingLineFor(p: RouteTracker.Progress): List<LatLng> =
        Geo.slice(route.polyline, p.alongMeters, Geo.length(route.polyline))

    /** "Use it" on the card. Only this explicit action changes the active route. */
    fun takeFaster() {
        val fresh = fasterRoute
        fasterOffer = null
        fasterRoute = null
        if (fresh == null || stopped || arrived) return
        adopt(fresh)
    }

    /** "Stay on route": keep this route, and don't offer the same alternative again for a while. */
    fun keepRoute() {
        rejectedAlternative = fasterOffer?.signature
        fasterOffer?.signature?.let { fasterLimiter.recordRejection(it, now()) }
        fasterOffer = null
        fasterRoute = null
        trafficAt = now() + 600_000
    }

    /**
     * Stage F: the driver's explicit alternatives request. The origin is snapshotted now, the
     * present route keeps running, and no candidate is adopted until [selectAlternative].
     */
    fun requestAlternatives() {
        if (quiet || simulationIsolated || !PreviewLayout.supportsAlternatives(route.mode) || arrived || stopped) return
        // The automatic card, the itinerary editor and the explicit panel must never compete.
        if (itinerary != null) {
            itineraryRequest++
            itinerary = null
            itineraryApplying = false
            itineraryError = null
            onItineraryChanged?.invoke()
        }
        fasterOffer = null
        fasterRoute = null
        trafficAt = now() + 600_000
        alternativeCandidates = emptyList()
        alternativePreviewIndex = null
        alternativeError = null
        alternativesOpen = true
        onAlternativesChanged?.invoke()
        val p = progress
        val loc = lastFix
        val origin = loc?.let { AlternativeOrigin.snapshot(it.coord, if (route.mode != TravelMode.WALK) heading(it) else null, it.accuracy, it.ageMs) }
        alternativeRequest++
        val req = alternativeRequest
        if (origin == null || p == null) {
            alternativeLoading = false
            activeAlternative = null
            alternativeReferenceSeconds = null
            alternativeReferenceMeters = null
            alternativeError = "Waiting for a current GPS fix. Try again in a moment."
            onAlternativesChanged?.invoke()
            return
        }
        val startGeneration = routeGeneration
        val stopsSnapshot = stops.toList()
        val total = Geo.length(route.polyline)
        alternativeReferenceSeconds = p.remainingSeconds
        alternativeReferenceMeters = p.remainingMeters
        val request = AlternativeRequest(
            id = req,
            routeGeneration = startGeneration,
            stops = stopsSnapshot,
            origin = origin,
            referenceSeconds = p.remainingSeconds,
            referenceMeters = p.remainingMeters,
            currentPolyline = Geo.slice(route.polyline, p.alongMeters, total),
        )
        activeAlternative = request
        alternativeLoading = true
        val mode = route.mode
        val avoidRoads = avoid
        scope.launch {
            val result = runCatching {
                Directions.routes(
                    origin.location, destination.location, mode, routeOptions.avoidHighways, routeOptions.avoidTolls,
                    !AppSettings.noGoogle, via = stopsSnapshot.map { it.location },
                    heading = origin.heading, alternatives = true, router = AppSettings.routeProvider,
                    preferApple = mode == TravelMode.DRIVE && AppSettings.routeProvider == RouterChoice.AUTO && appleBasemap,
                    allowApple = appleBasemap,
                    options = routeOptions,
                )
            }.getOrNull()
            // A newer request owns the panel; an older answer must not clear or fill it.
            if (req != alternativeRequest) return@launch
            if (!request.isCurrent(req, routeGeneration, stops, stopped, arrived)) {
                // The accepted route, waypoints or navigation session changed while waiting.
                alternativeLoading = false
                activeAlternative = null
                alternativesOpen = false
                alternativeCandidates = emptyList()
                alternativeReferenceSeconds = null
                alternativeReferenceMeters = null
                alternativePreviewIndex = null
                onAlternativesChanged?.invoke()
                return@launch
            }
            alternativeLoading = false
            if (result == null) {
                alternativeError = Connectivity.explain(
                    "Couldn't get alternative routes. Check your connection and try again.",
                )
                onAlternativesChanged?.invoke()
                return@launch
            }
            val routes = result.routes.filter { r ->
                r.mode == mode && (mode != TravelMode.DRIVE || avoidRoads.isEmpty() || !Directions.touches(r.polyline, avoidRoads))
            }
            val providerError = if (routes.isEmpty()) {
                result.reason ?: result.error?.takeIf { it.isNotBlank() && !it.startsWith("No route found") }
            } else null
            val outcome = NavAlternatives.outcome(
                routes = routes,
                currentPolyline = request.currentPolyline,
                referenceSeconds = request.referenceSeconds,
                referenceMeters = request.referenceMeters,
                error = providerError?.let(Connectivity::explain),
            )
            when (outcome) {
                is AlternativeOutcome.Ready -> alternativeCandidates = outcome.candidates
                AlternativeOutcome.NoAlternatives -> alternativeError = null
                is AlternativeOutcome.Failed -> alternativeError = outcome.message
            }
            onAlternativesChanged?.invoke()
        }
    }

    /** Close the explicit panel and invalidate any answer still in flight; the route is untouched. */
    fun dismissAlternatives() {
        clearAlternatives()
    }

    /** Tapping a comparison row only previews it; the live route, voice and progress keep running. */
    fun previewAlternative(index: Int) {
        if (!alternativesOpen || alternativeLoading) return
        if (NavAlternatives.preview(alternativeCandidates, index) == null) return
        alternativePreviewIndex = index
        onAlternativesChanged?.invoke()
    }

    /** Tapping the current route's own label/line returns the comparison to the accepted route. */
    fun clearAlternativePreview() {
        if (alternativePreviewIndex == null) return
        alternativePreviewIndex = null
        onAlternativesChanged?.invoke()
    }

    /**
     * Explicit confirmation of the previewed row. [NavAlternatives.confirm] re-checks the request,
     * route generation and waypoint sequence before the validated [adopt] path replaces the route.
     */
    fun confirmAlternative() {
        val request = activeAlternative ?: return
        val picked = NavAlternatives.confirm(
            request = request,
            currentId = alternativeRequest,
            currentGeneration = routeGeneration,
            currentStops = stops,
            stopped = stopped,
            arrived = arrived,
            candidates = alternativeCandidates,
            previewIndex = alternativePreviewIndex,
        )
        if (picked == null) {
            clearAlternatives()
            return
        }
        val fix = currentAdoptionFix()
        val expected = NavAdoption.expectedAlongMeters(
            start = request.origin.location,
            startRemainingMeters = request.referenceMeters,
            currentRemainingMeters = progress?.remainingMeters,
            fix = fix?.location,
            candidateMeters = Geo.length(picked.polyline),
        )
        if (!NavAdoption.stillOnEarlyApproach(picked, fix, expected, progress?.routeBearing)) {
            // The tap snapshot is now behind the driver (or the fix is stale). Keep the accepted
            // route and explain; a refresh must build candidates from the current position.
            alternativeLoading = false
            alternativePreviewIndex = null
            alternativeCandidates = emptyList()
            alternativeError = "You've moved past this option. Refresh alternatives from your current position."
            onAlternativesChanged?.invoke()
            return
        }
        adopt(picked)
    }

    private fun currentAdoptionFix(): AdoptionFix? = lastFix?.let {
        AdoptionFix(it.coord, heading(it), it.accuracy, it.ageMs)
    }

    /** D2: candidates the last ambiguous map tap hit (UI asks; never guessed). */
    var alternativeChoices by mutableStateOf<List<AlternativeRoute>>(emptyList())
        private set

    val currentAlternativeRequestId: Int get() = alternativeRequest

    fun clearAlternativeChoices() {
        if (alternativeChoices.isEmpty()) return
        alternativeChoices = emptyList()
        onAlternativesChanged?.invoke()
    }

    private fun expectedAlongFor(request: AlternativeRequest, candidate: AlternativeRoute): Double =
        NavAdoption.expectedAlongMeters(
            start = request.origin.location,
            startRemainingMeters = request.referenceMeters,
            currentRemainingMeters = progress?.remainingMeters,
            fix = lastFix?.coord,
            candidateMeters = Geo.length(candidate.route.polyline),
        )

    private fun applyTapDecision(decision: AlternativeTapDecision) {
        when (decision) {
            is AlternativeTapDecision.Adopt -> {
                adopt(decision.route)
                if (!quiet) sayNewRoute()
            }
            is AlternativeTapDecision.Disambiguate -> {
                alternativeChoices = decision.candidates
                onAlternativesChanged?.invoke()
            }
            AlternativeTapDecision.KeepCurrent -> {
                alternativePreviewIndex = null
                onAlternativesChanged?.invoke()
            }
            is AlternativeTapDecision.Stale -> {
                alternativeLoading = false
                alternativeError = if (decision.reason == "moved") {
                    "You've moved past this option. Refresh alternatives from your current position."
                } else {
                    "Alternatives changed. Refresh from your current position."
                }
                onAlternativesChanged?.invoke()
            }
        }
    }

    /**
     * D2: one-tap atomic adoption by stable candidate identity + request generation.
     * Never reads the mutable preview index; guards are re-checked in core policy.
     */
    fun adoptAlternative(candidateId: String, generation: Int) {
        val request = activeAlternative ?: return
        val candidate = alternativeCandidates.firstOrNull { it.candidateId == candidateId }
        val decision = NavAlternativeAdoption.resolveTap(
            request = request,
            currentId = generation,
            currentGeneration = routeGeneration,
            currentStops = stops,
            stopped = stopped,
            arrived = arrived,
            candidates = alternativeCandidates,
            tappedCandidateIds = listOf(candidateId),
            fix = currentAdoptionFix(),
            expectedAlongMeters = candidate?.let { expectedAlongFor(request, it) } ?: 0.0,
            routeBearing = progress?.routeBearing,
        )
        applyTapDecision(decision)
    }

    /** D2: map/bubble tap resolution (single hit adopts, multiple hits ask, current keeps). */
    fun resolveAlternativeTap(tappedCandidateIds: List<String>) {
        val request = activeAlternative ?: return
        val first = tappedCandidateIds
            .mapNotNull { id -> alternativeCandidates.firstOrNull { it.candidateId == id } }
            .firstOrNull()
        val decision = NavAlternativeAdoption.resolveTap(
            request = request,
            currentId = alternativeRequest,
            currentGeneration = routeGeneration,
            currentStops = stops,
            stopped = stopped,
            arrived = arrived,
            candidates = alternativeCandidates,
            tappedCandidateIds = tappedCandidateIds,
            fix = currentAdoptionFix(),
            expectedAlongMeters = first?.let { expectedAlongFor(request, it) } ?: 0.0,
            routeBearing = progress?.routeBearing,
        )
        applyTapDecision(decision)
    }

    private fun clearAlternatives() {
        val wasOpen = alternativesOpen
        alternativeRequest++
        activeAlternative = null
        alternativesOpen = false
        alternativeLoading = false
        alternativeCandidates = emptyList()
        alternativeChoices = emptyList()
        alternativePreviewIndex = null
        alternativeError = null
        alternativeReferenceSeconds = null
        alternativeReferenceMeters = null
        if (wasOpen) onAlternativesChanged?.invoke()
    }

    /**
     * Stage D: open the ordered itinerary. It is a copy of the remaining stops only; the accepted
     * route, destination and voice keep running until [applyItinerary] succeeds.
     */
    fun openItinerary() {
        if (stopped || arrived || stopAdding || itinerary != null) return
        clearAlternatives()
        itineraryRequest++
        val visitIds = if (stopVisitIds.size == stops.size) stopVisitIds
            else stops.mapIndexed { i, stop -> "visit-$i-${stop.id}" }
        val dwells = stops.mapIndexedNotNull { i, stop ->
            (stopDwells[stopVisitIds.getOrNull(i)] ?: stopDwells[stop.id])?.let { visitIds[i] to it }
        }.toMap()
        itinerary = ItineraryDraft(
            stops = stops,
            destination = destination,
            baseStops = stops,
            routeGeneration = routeGeneration,
            requestId = itineraryRequest,
            dwells = dwells,
            baseDwells = dwells,
            baseDestination = destination,
            visitIds = visitIds,
        )
        itineraryApplying = false
        itineraryError = null
        onItineraryChanged?.invoke()
    }

    /** Set a draft stop's dwell without touching the accepted route or starting a request. */
    fun setItineraryDwell(index: Int, minutes: Int) {
        if (itineraryApplying) return
        val next = itinerary?.setDwell(index, minutes) ?: return
        itinerary = next
        onItineraryChanged?.invoke()
    }

    /**
     * Stage F: build the travel-time preview from real provider costs (never straight-line
     * labeled fastest). Driving uses one OSRM table request; walk/bike fetch bounded legs.
     * Incomplete costs report missing data honestly and preserve manual editing.
     */
    fun previewItineraryOptimization() {
        if (itineraryApplying) return
        val draft = itinerary ?: return
        val from = lastFix?.takeIf { it.ageMs <= 15_000 }?.coord ?: progress?.snapped
        val pool = draft.stops + if (draft.lockFinalDestination) emptyList() else listOf(draft.destination)
        if (from == null || pool.size <= 1) {
            itinerary = draft.copy(
                optimization = StopItineraryPlanner.optimizeTravelTime(
                    stops = draft.stops,
                    destination = draft.destination,
                    lockFinal = draft.lockFinalDestination,
                    from = from,
                    dwellsByIndex = draft.visits.map { it.dwellMinutes },
                    matrix = null,
                ),
            )
            onItineraryChanged?.invoke()
            return
        }
        val req = itineraryRequest
        scope.launch {
            val points = listOf(from) + pool.map { it.location }
            val matrix: List<List<Double?>>? = when (route.mode) {
                TravelMode.DRIVE -> OSRM.travelTimeMatrix(points)
                else -> if (points.size <= 6) {
                    val m = mutableListOf<List<Double?>>()
                    var failed = false
                    for (a in points) {
                        val row = mutableListOf<Double?>()
                        for (b in points) {
                            if (a == b) {
                                row += 0.0
                            } else {
                                val secs = Directions.routes(
                                    a, b, route.mode, routeOptions.avoidHighways, routeOptions.avoidTolls,
                                    !AppSettings.noGoogle, via = emptyList(),
                                    heading = null, alternatives = false, router = AppSettings.routeProvider,
                                    preferApple = false, allowApple = false, options = routeOptions,
                                ).routes.firstOrNull()?.durationSeconds
                                if (secs == null) failed = true
                                row += secs
                            }
                        }
                        m += row
                    }
                    if (failed) null else m
                } else null
            }
            if (req != itineraryRequest) return@launch
            val current = itinerary ?: return@launch
            itinerary = current.copy(
                optimization = StopItineraryPlanner.optimizeTravelTime(
                    stops = current.stops,
                    destination = current.destination,
                    lockFinal = current.lockFinalDestination,
                    from = from,
                    dwellsByIndex = current.visits.map { it.dwellMinutes },
                    matrix = matrix,
                ),
            )
            onItineraryChanged?.invoke()
        }
    }

    /** Stage F draft edits — all stay inside the draft until Apply. */
    fun replaceItineraryDestination(place: Place) {
        if (itineraryApplying) return
        val next = itinerary?.replaceDestination(place) ?: return
        itinerary = next
        onItineraryChanged?.invoke()
    }

    fun removeItineraryDestination() {
        if (itineraryApplying) return
        val draft = itinerary ?: return
        val next = draft.removeDestination()
        if (next == null) {
            itineraryError = StopAddError.LAST_TARGET_BLOCKED
            itinerary = draft
        } else {
            itinerary = next
            itineraryError = null
        }
        onItineraryChanged?.invoke()
    }

    fun promoteItineraryStopToDestination(index: Int) {
        if (itineraryApplying) return
        val next = itinerary?.promoteToDestination(index) ?: return
        itinerary = next
        itineraryError = null
        onItineraryChanged?.invoke()
    }

    fun setItineraryLockFinal(lock: Boolean) {
        if (itineraryApplying) return
        val next = itinerary?.withLockFinalDestination(lock) ?: return
        itinerary = next
        onItineraryChanged?.invoke()
    }

    fun addItineraryVisit(place: Place) {
        if (itineraryApplying) return
        val next = itinerary?.addVisit(place) ?: return
        itinerary = next
        itineraryError = null
        onItineraryChanged?.invoke()
    }

    /** Stage F: discard the stale draft and reopen from the current live trip. */
    fun rebaseItinerary() {
        cancelItinerary()
        openItinerary()
    }

    /** Adopt the previewed order into the draft only; route recalculation still needs Apply changes. */
    fun applyItineraryOptimization() {
        if (itineraryApplying) return
        val next = itinerary?.adoptOptimization() ?: return
        itinerary = next
        onItineraryChanged?.invoke()
    }

    fun cancelItineraryOptimization() {
        val draft = itinerary ?: return
        if (draft.optimization == null) return
        itinerary = draft.copy(optimization = null)
        onItineraryChanged?.invoke()
    }

    /** Reorder a pending draft stop. No provider request is made until an explicit apply. */
    fun moveItineraryStop(from: Int, to: Int) {
        if (itineraryApplying) return
        val next = itinerary?.move(from, to) ?: return
        itinerary = next
        onItineraryChanged?.invoke()
    }

    /** Remove a pending draft stop. Passed stops are already out of this list. */
    fun removeItineraryStop(index: Int) {
        if (itineraryApplying) return
        val next = itinerary?.remove(index) ?: return
        itinerary = next
        onItineraryChanged?.invoke()
    }

    /**
     * Apply the draft with one provider request. The current route remains authoritative while it
     * loads; a failure, stale response or route/waypoint change leaves it and the voice untouched.
     */
    fun applyItinerary() {
        val draft = itinerary ?: return
        if (itineraryApplying || simulationIsolated) return
        if (!draft.changed) {
            cancelItinerary()
            return
        }
        // Dwell is itinerary metadata, not a routing constraint: apply it without a provider
        // request (and without any risk to the accepted route, progress or voice state). The
        // changed times are visible in the card, so no spoken chatter is needed for this edit.
        if (draft.stops == draft.baseStops && draft.destination == draft.baseDestination) {
            stopDwells = draft.visits.associate { it.visitId to it.dwellMinutes }
            itinerary = null
            itineraryApplying = false
            itineraryError = null
            onItineraryChanged?.invoke()
            return
        }
        val originFix = lastFix?.takeIf { it.ageMs <= 15_000 }
        val from = originFix?.coord ?: progress?.snapped ?: route.polyline.firstOrNull()
        if (from == null) {
            itineraryError = StopAddError.ROUTING_FAILED
            onItineraryChanged?.invoke()
            return
        }
        itineraryRequest++
        val req = itineraryRequest
        val requestDraft = draft.copy(requestId = req)
        itinerary = requestDraft
        itineraryApplying = true
        itineraryError = null
        onItineraryChanged?.invoke()
        val mode = route.mode
        val course = originFix?.let { if (mode == TravelMode.DRIVE) heading(it) else null }
        val avoid = if (mode == TravelMode.DRIVE) this.avoid else emptyList()
        val proposed = requestDraft.stops
        val baseStops = requestDraft.baseStops
        val startGeneration = requestDraft.routeGeneration
        val startMeters = progress?.remainingMeters
        scope.launch {
            var r = runCatching {
                Directions.routes(
                    from, requestDraft.destination.location, mode, routeOptions.avoidHighways, routeOptions.avoidTolls, !AppSettings.noGoogle,
                    proposed.map { it.location }, course, router = AppSettings.routeProvider,
                    preferApple = mode == TravelMode.DRIVE && AppSettings.routeProvider == RouterChoice.AUTO && appleBasemap,
                    allowApple = appleBasemap,
                    options = routeOptions,
                )
            }.getOrNull()
            if (req == itineraryRequest) {
                val first = r?.routes?.firstOrNull()
                val avoided = if (avoid.isNotEmpty() && first != null &&
                    Directions.touches(first.polyline, avoid)
                ) {
                    runCatching {
                        Directions.avoiding(from, requestDraft.destination.location, proposed.map { it.location }, avoid)
                    }.getOrNull()
                } else null
                // A touching first answer is only replaced by a genuinely clear avoiding route.
                // A missing retry is a rejection, never a silent fallback that adopts the avoided road.
                val chosen = NavItinerary.routeFor(r?.routes.orEmpty(), avoid, avoided)
                r = if (chosen == null) null else r?.copy(routes = listOf(chosen))
            }
            if (stopped || req != itineraryRequest || itinerary?.requestId != req) return@launch
            // A reroute or an actual stop pass while the answer was in flight makes it stale.
            if (!requestDraft.isCurrent(req, routeGeneration, stops, stopped, arrived, currentDestination = destination)) {
                itineraryApplying = false
                itineraryError = StopAddError.ROUTE_CHANGED
                onItineraryChanged?.invoke()
                return@launch
            }
            val fresh = r?.routes?.firstOrNull()
            if (fresh == null) {
                itineraryApplying = false
                itineraryError = StopAddError.ROUTING_FAILED
                speak("Couldn't update the stops. Your route is unchanged.")
                onItineraryChanged?.invoke()
                return@launch
            }
            val fix = currentAdoptionFix()
            val expected = NavAdoption.expectedAlongMeters(
                start = from,
                startRemainingMeters = startMeters,
                currentRemainingMeters = progress?.remainingMeters,
                fix = fix?.location,
                candidateMeters = Geo.length(fresh.polyline),
            )
            if (!NavAdoption.stillOnEarlyApproach(fresh, fix, expected, progress?.routeBearing)) {
                // The answer started behind the driver, or the fix is no longer credible. Keep the
                // current navigation and the editable draft; a retry uses the current position.
                itineraryApplying = false
                itineraryError = StopAddError.POSITION_CHANGED
                speak("You've moved past the point where this edit could apply. Your route is unchanged.")
                onItineraryChanged?.invoke()
                return@launch
            }
            stops = proposed
            stopVisitIds = requestDraft.visitIds
            destination = requestDraft.destination
            stopDwells = requestDraft.visits.associate { it.visitId to it.dwellMinutes }
            itinerary = null
            itineraryApplying = false
            itineraryError = null
            adopt(fresh)
            onItineraryChanged?.invoke()
            val next = stops.firstOrNull()?.name ?: destination.name
            speak("Stops updated. Next, $next.")
        }
    }

    /** Discard only the draft; the accepted route and every live waypoint stay as they were. */
    fun cancelItinerary() {
        val wasOpen = itinerary != null
        itineraryRequest++
        itinerary = null
        itineraryApplying = false
        itineraryError = null
        if (wasOpen) onItineraryChanged?.invoke()
    }

    /** For the build's screenshots: the faster route card. */
    fun showDemoFaster() {
        fasterOffer = FasterOffer(6, "A3024", now() + 12_000, 3400.0, listOf("Dartford Crossing £3.50"))
    }

    private fun justPassed(p: RouteTracker.Progress): Boolean {
        val i = p.nextIndex ?: return false
        val last = route.maneuvers.subList(0, i).lastOrNull { !it.silent }?.alongMeters ?: 0.0
        return p.alongMeters - last < 500
    }

    private fun continueWords(meters: Double): String {
        var road = currentRoad
        val p = progress
        val next = p?.nextIndex
        if (p != null && next != null && route.maneuvers.subList(0, next).any { it.alongMeters > p.alongMeters && it.road != null && it.road != road }) road = null
        if (AppLanguageChoice.language == AppLanguage.CS) {
            return "Pokračujte ${LaneGuidance.spokenDistanceCz(meters)}${road?.let { " po $it" } ?: ""}."
        }
        return "Continue " + (road?.let { "on $it " } ?: "") + "for ${Fmt.spokenDistance(meters)}."
    }

    private fun sayNewRoute() {
        val p = progress ?: return
        val i = p.nextIndex ?: return
        if (i >= route.maneuvers.size || (spokenStage[i] ?: 0) != 0 || toldContinue.contains(i)) return
        val m = route.maneuvers[i]; val d = p.distanceToNext
        val nowD = max(40.0, speedMps * 4); val near = max(250.0, speedMps * 12)
        if (d <= nowD + 30 || m.type == ManeuverType.ARRIVE) return
        val frequency = AppSettings.voiceFrequency
        val czech = AppLanguageChoice.language == AppLanguage.CS
        if (d > 3000) {
            toldContinue.add(i)
            if (VoicePromptPolicy.stageAllowed(frequency, 1) &&
                promptDedup.tryMark(routeGeneration, i, PromptStage.CONTINUE)
            ) speak(continueWords(d))
        } else {
            val stageNo = if (d <= near) 2 else 1
            spokenStage[i] = stageNo
            val promptStage = if (stageNo == 2) PromptStage.NEAR else PromptStage.FAR
            if (VoicePromptPolicy.stageAllowed(frequency, stageNo) &&
                promptDedup.tryMark(routeGeneration, i, promptStage)
            ) {
                speak("${VoicePromptPolicy.inDistance(d, czech, Fmt.spokenDistance(d))}, ${m.spokenWords.lowercasedFirst()}")
            }
        }
    }

    /** The way the phone is moving, once it's fast enough for that to be trusted. */
    private fun heading(loc: Fix): Double? {
        // A walking course belongs to displacement over several fixes, never one GPS heading.
        if (route.mode != TravelMode.WALK && loc.courseKnown && loc.speed >= 4) return loc.course
        if (loc.accuracy >= 20) return null
        val from = recentFixes.lastOrNull { loc.coord.distanceTo(it.coord) >= 20 && (loc.timeMillis - it.timeMillis) < 8000 } ?: return null
        return Geo.bearing(from.coord, loc.coord)
    }

    private fun noteFix(loc: Fix) {
        if (loc.accuracy >= 20) return
        recentFixes.add(loc)
        recentFixes.removeAll { loc.timeMillis - it.timeMillis > 20_000 }
    }

    /**
     * G5: Connectivity.online transitioned. false→true emits ONE safe action — reroute
     * now when still off-route and waiting, otherwise refresh live data — without
     * resetting progress or duplicating voice prompts.
     */
    fun onConnectivityChanged(online: Boolean) {
        if (simulationIsolated) return
        val action = offlineTracker.onConnectivity(online)
        offlineGuidance = offlineTracker.state
        toldNoSignal = offlineTracker.state.toldNoSignal
        when (action) {
            OfflineReconnectAction.REROUTE_NOW -> {
                offlineReroutePending = false
                // G3 review: live data resumes here too, not only on the on-route path.
                trafficAt = 0L
                flowAt = 0L
                wazeAt = 0
                refreshMeasuredFlow(force = true)
                loadWaze()
                offlineTracker.markReconnectHandled()
                offlineGuidance = offlineTracker.state
                lastFix?.let { reroute(it) }
            }
            OfflineReconnectAction.REFRESH_LIVE_DATA -> {
                offlineTracker.markReconnectHandled()
                offlineGuidance = offlineTracker.state
                trafficAt = 0L
                flowAt = 0L
                wazeAt = 0
                refreshMeasuredFlow(force = true)
                loadWaze()
            }
            OfflineReconnectAction.NONE -> Unit
        }
    }

    private fun reroute(loc: Fix, quiet: Boolean = false) {
        if (this.quiet || simulationIsolated || pauseGate.paused) return
        // G5: offline — never spin an HTTP reroute. The downloaded route, maneuvers,
        // progress and cached road context keep running; we wait for reconnect (or a
        // clean rejoin) and speak the localized notice exactly once per outage.
        if (!Connectivity.online) {
            val speakOnce = offlineTracker.onRerouteSuppressed()
            offlineGuidance = offlineTracker.state
            offlineReroutePending = true
            rerouting = false
            if (speakOnce && !quiet) {
                toldNoSignal = true
                speak(OfflineNavigationPolicy.offlineVoiceNotice(AppLanguageChoice.language == AppLanguage.CS))
            }
            return
        }
        clearAlternatives()
        klog("KiteTrace", "reroute from ${loc.lat},${loc.lng}")
        rerouting = true
        // The decision and dispatch happen in this same fix callback; no artificial local delay.
        reroutePolicy.dispatched(now())
        if (!quiet && since(rerouteSpokenAt) > 45 && loc.coord.distanceTo(destination.location) > 150) {
            rerouteSpokenAt = now()
            speak("Rerouting.")
        }
        val from = loc.coord
        val course = if (route.mode == TravelMode.DRIVE) heading(loc) else null
        val mode = route.mode
        val to = destination.location
        // Capture the real input this answer was computed for. A later waypoint edit, faster-route
        // adoption or ended trip makes the late answer stale even if no newer reroute was started.
        val startGeneration = routeGeneration
        val stopsSnapshot = stops.toList()
        rerouteRequest++
        val req = rerouteRequest
        val token = RerouteToken(req, startGeneration, stopsSnapshot)
        val avoid = if (mode == TravelMode.DRIVE) this.avoid else emptyList()
        val appleAllowed = appleBasemap
        scope.launch {
            var r = runCatching {
                Directions.routes(
                    from, to, mode, routeOptions.avoidHighways, routeOptions.avoidTolls, !AppSettings.noGoogle,
                    stopsSnapshot.map { it.location }, course, router = AppSettings.routeProvider,
                    preferApple = mode == TravelMode.DRIVE && AppSettings.routeProvider == RouterChoice.AUTO && appleAllowed,
                    allowApple = appleAllowed,
                    options = routeOptions,
                )
            }.getOrNull()
            // The new way goes back along a road tapped away on the plan: the way round it instead,
            // when there is one (otherwise the usual route, rather than none at all). Each fallback
            // call re-checks the same snapshot; a changed route/stops invalidates it mid-flight.
            val first = r?.routes?.firstOrNull()
            val stillCurrent = req == rerouteRequest &&
                token.isCurrent(req, routeGeneration, stops, stopped, arrived)
            if (avoid.isNotEmpty() && first != null && stillCurrent && Directions.touches(first.polyline, avoid)) {
                runCatching {
                    Directions.avoiding(from, to, stopsSnapshot.map { it.location }, avoid)
                }.getOrNull()?.let { r = r?.copy(routes = listOf(it)) }
            }
            if (req != rerouteRequest) return@launch
            // Once this request is the newest, it alone may clear the in-flight flag. A stale answer
            // must not clear a newer reroute, and an ended/changed one must not leave it stuck.
            if (!token.isCurrent(req, routeGeneration, stops, stopped, arrived)) {
                rerouting = false
                return@launch
            }
            rerouting = false
            val fresh = r?.routes?.firstOrNull()
            if (fresh == null) {
                // Keep the active route, progress and voice untouched; the next fix may try again.
                return@launch
            }
            toldNoSignal = false
            adopt(fresh)
            if (!quiet) sayNewRoute()
        }
    }

    /** Drives [fresh] from here on: a reroute, or a faster way found on the way. */
    private fun adopt(fresh: Route) {
        // The old route's split cue must not survive adoption — including the no-fresh-fix
        // path below where handle() never re-runs to recompute it.
        retireLaneSplit()
        // A reroute while the faster route card was up: that offer started from somewhere else.
        fasterOffer = null
        fasterRoute = null
        clearAlternatives()
        estimateFrom = null
        // Inside an average speed check: keep the rest of its road from the route being left.
        val e = zoneEntry; val p = progress
        // With none showing (a second reroute before the cameras came back), one already kept stays.
        if (e != null && p != null) zoneCarry = if (e.end - p.alongMeters > 20)
            ZoneCarry(e.time, max(0.0, p.alongMeters - e.along), Geo.slice(route.polyline, p.alongMeters, e.end), now(), e.kmh) else null
        route = fresh
        routeGeneration++
        // D11: the old route's limits must not survive adoption, even for one frame.
        speedLimitTracker.onRouteChanged(routeGeneration)
        speedLimitKmh = null
        // E1: coverage resets with the route; the next flow fetch re-verifies it.
        lastTrafficFetch = null
        refreshTrafficCoverage()
        fasterLimiter.reset()
        // A route adopted from here resolves the deviation that asked for it. A genuinely new
        // off-route after this point must not wait out the old 8-second cooldown.
        reroutePolicy.resolved()
        tracker = RouteTracker(fresh)
        spokenStage = mutableMapOf()
        toldContinue = mutableSetOf()
        trafficScale = 1.0
        trafficAt = now()
        loadCameras()
        loadRoundabouts()
        wazeAt = 0
        routeWaze = emptyList()
        wazeAhead = null
        loadWaze()
        adoptingRoute = true
        try {
            lastFix?.let { handle(it, estimating) }
        } finally {
            adoptingRoute = false
        }
        onRouteChanged?.invoke()
        // A preview route may already carry fresh measured flow; a reroute/candidate may not.
        refreshMeasuredFlow(force = fresh.measuredTrafficSpans.isEmpty())
        refreshCrossings(reset = true)
        loadTurnLanes()
    }

    /** Spoken once on request without changing automatic prompts or advancing guidance. */
    fun repeatInstruction() {
        val step = nextManeuver ?: return
        if (stopped || arrived || pauseGate.paused || Voice.onCall || (speakingAlert && Voice.isSpeaking)) return
        val distance = progress?.distanceToNext
        val phrase = if (distance != null && distance > 30) {
            val lead = VoicePromptPolicy.inDistance(
                distance,
                AppLanguageChoice.language == AppLanguage.CS,
                Fmt.spokenDistance(distance),
            )
            "$lead, ${step.spokenWords}"
        } else step.spokenWords
        Voice.say(phrase, urgent = true)
    }

    /** Something the app needs to tell the driver mid-drive, where a notice wouldn't be seen. */
    fun say(text: String) = speak(text)

    private fun speak(text: String, urgent: Boolean = false, alert: Boolean = false) {
        // Test drives: everything Kite would say goes in the log, even with the voice off.
        if (DemoScript.active) klog("KiteTrace", "say: $text")
        if (stopped || pauseGate.paused || !(voiceMode == VoiceMode.ALL || (voiceMode == VoiceMode.ALERTS && alert))) return
        speakingAlert = alert
        Voice.say(text, urgent)
    }
}

/**
 * What the voice says for this step: a roundabout's way off too, as the banner shows it, so it's
 * "take the 3rd exit onto West End Road" and not just "take the 3rd exit" (the open router's
 * roundabout steps often leave the road out of the words).
 */
val Maneuver.spokenWords: String
    get() {
        val r = road?.trim()
        if (type != ManeuverType.ROUNDABOUT || leavesRoundabout || r.isNullOrEmpty() || r.contains("roundabout", ignoreCase = true) || instruction.contains(" onto ") || instruction.contains(" toward")) return instruction
        return "$instruction onto $r"
    }
