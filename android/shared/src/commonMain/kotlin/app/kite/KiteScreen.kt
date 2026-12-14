package app.kite

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withTimeoutOrNull
import app.kite.core.GpsStatusRules
import app.kite.core.KeyValue
import app.kite.core.LatLng
import app.kite.core.OnboardingPolicy
import app.kite.core.Place
import app.kite.core.RoadCache
import app.kite.core.TransitLineFeedStatus
import app.kite.core.WazeCameraStore
import org.maplibre.compose.map.DefaultMapRuntime
import app.kite.ui.*
import org.maplibre.compose.camera.CameraMoveReason
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.overlay.AttributionDefaults
import org.maplibre.compose.overlay.AttributionLinks
import org.maplibre.compose.overlay.attributions
import org.maplibre.compose.map.LocalMapState
import org.maplibre.compose.map.StyleLoadState
import org.maplibre.spatialk.geojson.Position

/** Kite's start-up, the same on both phones; each phone's own shell calls [start] first thing. */
object Kite {
    /** One model for the app's life, so turning the phone or switching apps keeps everything as it was. */
    val model by lazy { AppModel() }
    private var started = false

    /** Hands the engine its storage and starts the background helpers, once per launch. */
    fun start() {
        if (started) return
        started = true
        KeyValue.store = SavedValues
        RoadCache.defaultFile = cacheDir() + "/roads.json"
        WazeCameraStore.defaultFile = cacheDir() + "/waze-cameras.json"
        // The heat map's tiles come from Kite itself (see HighwayHeat), so the map must know before it starts.
        runCatching { DefaultMapRuntime.configure { resourceProvider = HighwayHeat.provider } }
        Connectivity.start()
        LocationService.refreshPermission()
        Voice.warmUp()
        WazeWeb.install()
    }

    /** Kite is on screen again. */
    fun foreground() {
        model.setAppVisible(true)
        LocationService.visible = true
        LocationService.refreshPermission()
        Fmt.h24 = LocalFormat.is24Hour
        // A stationary app can return from the background without another camera-idle callback.
        // Ask for the current viewport now; the settled cache makes an unchanged city free.
        model.map?.let { m ->
            model.kiteMap?.let { km ->
                km.loadRail(m)
                km.loadTransitLineStops(m)
            }
        }
    }

    /** Out of sight and not driving: GPS off to save the battery (back on when Kite is opened again). */
    fun background() {
        model.setAppVisible(false)
        LocationService.visible = false
        LocationService.stop()
    }
}

/** The engine's small saved values, kept with the app's settings under "core.". */
object SavedValues : KeyValue {
    private val store by lazy { PrefStore("kite") }
    override fun getString(key: String): String? = store.getString("core.$key")
    override fun putString(key: String, value: String?) = store.putString("core.$key", value)
}

/** The whole app: the map, and whichever screen is over it. The same on both phones. */
@Composable
fun KiteScreen(model: AppModel = Kite.model) {
    val s = AppSettings
    val kiteMap = remember { KiteMap(model).also { DemoScript.kite = it; model.kiteMap = it } }
    val dark = LocalDark.current

    // The map's own location dot follows the same fixes the drive uses.
    DisposableEffect(Unit) {
        val modelUpdate = LocationService.onUpdate
        LocationService.onUpdate = { f -> modelUpdate?.invoke(f); kiteMap.pushFix(f) }
        onDispose { LocationService.onUpdate = modelUpdate }
    }
    LaunchedEffect(dark) { kiteMap.applyDark(dark) }
    // G5: connectivity edges drive the active Navigator's single safe reconnect action.
    LaunchedEffect(Connectivity.online) { model.onConnectivityObserved() }

    val useAppleMaps = appleMapsAvailable && s.mapEngine == MapEngineKind.APPLE
    // Measured flow follows the Traffic switch in preview and active guidance.
    LaunchedEffect(s.traffic, s.noGoogle) {
        if (!s.traffic || s.noGoogle) model.clearMeasuredTraffic()
        if (s.traffic) {
            model.refreshPreviewFlow()
            model.nav?.refreshMeasuredFlow(force = true)
        }
    }

    // Redraw the MapLibre layers whenever anything they show changes (Apple Maps reacts in AppleMapView).
    LaunchedEffect(useAppleMaps) {
        if (useAppleMaps) return@LaunchedEffect
        snapshotFlow {
            listOf(model.mapTick, model.results, model.resultsCategoryKey, model.selected?.id, model.directions, model.nav, model.openNowOnly, model.rating4Only, model.sort,
                s.traffic, s.satellite, s.terrain, s.transitLines, s.transitStops, s.transitVehicles, s.transitSource,
                s.speedCameras, s.plateCameras, s.wazeOnMap, s.wazeHeatmap, s.transitFilterModes,
                s.transitVehicleModes,
                s.home, s.work, s.parking, s.saved, LocationService.authorized, model.tab,
                s.welcomed, s.noGoogle, s.surveillanceCameras,
                s.liveCams, s.liveRoadCams, s.liveWebcams, LiveCamStore.version, model.cruise, model.routeReports, model.measure,
                model.measureFirst, model.previewIndex, model.nav?.route, model.nav?.routeGeneration,
                model.nav?.progress?.alongMeters, model.nav?.fasterOffer,
                model.nav?.alternativesOpen, model.nav?.alternativeCandidates, model.nav?.alternativePreviewIndex,
                model.nav?.itinerary, model.nav?.itineraryApplying, model.nav?.stops,
                model.nav?.routeSignals, model.transitLine, model.transitLine?.selectedStopId,
                model.transitJourney, model.transitRideStatus, model.transitLiveVehicle, model.kiteMap?.signalVersion,
                LocationService.heading, model.searchActive, model.searchFocused, model.searching,
                model.kiteMap?.transitLinesVersion, model.kiteMap?.transitStopsVersion,
                model.kiteMap?.transitLineStopsVersion, model.kiteMap?.transitVehicleVersion)
        }.conflate().collect { kiteMap.render() }
    }
    // Kept on while driving; once arrived the phone goes in a pocket, so the screen may sleep.
    val screenOn = model.transitJourney != null || model.nav?.let { !it.arrived } ?: (model.cruise != null)
    LaunchedEffect(screenOn) { keepScreenOn(screenOn) }
    // A GPS stream that stops must not leave a fresh-looking blue dot: repaint once the last fix
    // crosses the shared staleness threshold (longer while browsing, strict while driving).
    // Every accepted fix restarts this, so live updates stay cheap.
    val browsing = model.nav == null && model.cruise == null
    LaunchedEffect(LocationService.last?.elapsedMs, browsing) {
        if (LocationService.last == null) return@LaunchedEffect
        while (true) {
            delay(5_000)
            val f = LocationService.last ?: break
            if (GpsStatusRules.fixStale(f.ageMs, f.fromGps, browsing)) {
                model.mapTick++
                break
            }
        }
    }
    // I4: release deferred nonessential startup work only after the first usable frame composes.
    LaunchedEffect(Unit) { model.onFirstUsableFrame() }
    // The iPhone keyboard and clock follow Kite's theme, so dark mode gets a dark keyboard.
    val darkLook = LocalDark.current
    LaunchedEffect(darkLook) { matchSystemLook(darkLook) }
    LaunchedEffect(s.wazeOn) { if (!s.wazeOn) WazeWeb.shutDown() }

    // H6: upgraded returning users are auto-marked welcomed and never see onboarding or lose data.
    val returning = model.hasReturningUserData()
    val showOnboarding = OnboardingPolicy.shouldShowOnboarding(s.welcomed, returning)
    LaunchedEffect(showOnboarding, returning) { model.reconcileOnboarding() }
    val ready = !showOnboarding && !s.needsWazeChoice
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        LocationService.refreshPermission()
        // The onboarding permission step owns the first ask (with a Continue-without path).
        // Map actions still request location contextually later.
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        model.mapWidthDp = maxWidth.value
        model.mapHeightDp = maxHeight.value
        model.glide.heightDp = maxHeight.value
        model.glide.widthDp = maxWidth.value
        LaunchedEffect(maxWidth.value, maxHeight.value) { model.onViewportChanged() }
        if (useAppleMaps) {
            AppleMapView(model, Modifier.fillMaxSize().onSizeChanged { model.onMapLaidOut(it.width, it.height) })
        } else {
            KiteMapView(model, kiteMap, Modifier.fillMaxSize().onSizeChanged { model.onMapLaidOut(it.width, it.height) })
        }
        // Satellite: a soft band at the very top, so the phone's clock and battery stay readable over
        // bright fields. Dark behind white icons, light behind dark ones.
        if (s.satellite && (model.tab == AppTab.MAP || model.nav != null || model.directions != null || model.cruise != null)) {
            val top = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() }
            if (top > 0.dp) Box(Modifier.fillMaxWidth().height(top + 18.dp).background(Brush.verticalGradient(
                if (darkLook) listOf(Color.Black.copy(alpha = 0.55f), Color.Black.copy(alpha = 0.3f), Color.Transparent)
                else listOf(Color.White.copy(alpha = 0.7f), Color.White.copy(alpha = 0.4f), Color.Transparent))))
        }

        val nav = model.nav
        val journey = model.transitJourney
        if (model.transitLine == null) {
            when {
                journey != null -> TransitJourneyOverlay(model, journey)
                nav != null -> NavigationOverlay(model, nav)
                model.cruise != null -> model.cruise?.let { CruiseOverlay(model, it) }
                model.directions != null && model.endpointPick == null -> DirectionsOverlay(model)
                model.directions == null -> when (model.tab) {
                    AppTab.MAP -> BrowseOverlay(model)
                    AppTab.SAVED -> SavedPage(model)
                    AppTab.SETTINGS -> SettingsPage(model)
                }
            }
        }
        if (model.endpointPick != null) EndpointMapPickerOverlay(model)
        val info = model.wazeInfo
        if (info != null) {
            WazeInfoToast(model, info, aboveTripBar = nav != null)
        }
        model.transitLine?.let { TransitLineSheet(model, it) }
        if (model.measureFirst != null && nav == null && model.directions == null && model.tab == AppTab.MAP) {
            MapMeasureHint(model)
        }
        if (model.measure != null && nav == null && model.directions == null && model.tab == AppTab.MAP) {
            MapMeasurePanel(model, model.measure!!)
        }
        val cam = model.liveCam
        if (cam != null && nav == null && model.tab == AppTab.MAP) {
            LiveCamCard(model, cam)
        }
    }

    model.surveillanceInfo?.let { cam ->
        val details = listOfNotNull(cam.operatorName?.let { "Operator: $it" }, cam.manufacturer?.let { "Manufacturer: $it" },
            cam.surveillance?.let { "Watches: $it" }, cam.mount?.let { "Mount: $it" }, cam.direction?.let { "Direction: $it" }).joinToString("\n")
        AlertDialog(onDismissRequest = { model.surveillanceInfo = null },
            confirmButton = { TextButton({ model.surveillanceInfo = null }) { Text("OK") } },
            title = { Text(if (cam.isALPR) "Plate reader" else "Surveillance camera") },
            text = { Text(details.ifEmpty { "Details not mapped in OpenStreetMap." }) })
    }
    // B7 long-press menu lives HERE (not in BrowseOverlay) so it also works while the route
    // planner is composed over the map. Every action uses the exact pressed coordinate
    // captured at press time, even if the camera has since moved.
    model.pressedPoint?.let { pressed ->
        val point = pressed.point
        val place = Place(
            id = "pin:${point.lat},${point.lng}", name = "Dropped pin", location = point,
            source = "osm", category = pressed.coordinateLabel,
        )
        val saved = AppSettings.isSaved(place)
        AlertDialog(
            onDismissRequest = { model.pressedPoint = null },
            title = { Text(pressed.coordinateLabel, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
            text = {
                androidx.compose.foundation.layout.Column {
                    IconRow(Icons.Filled.Navigation, "Navigate here") {
                        model.pressedPoint = null; model.openDirections(place)
                    }
                    if (model.directions != null) {
                        IconRow(Icons.Filled.Add, "Add stop") {
                            model.pressedPoint = null; model.addStop(place)
                        }
                    }
                    IconRow(
                        if (saved) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                        if (saved) "Remove saved place" else "Save place",
                    ) {
                        AppSettings.toggleSaved(place); model.pressedPoint = null
                    }
                    IconRow(Icons.Filled.Share, "Share location") {
                        model.pressedPoint = null; Phone.share(place.shareUrl)
                    }
                    IconRow(Icons.Filled.ContentCopy, "Copy coordinates") {
                        Phone.copy(pressed.coordinateLabel); model.pressedPoint = null
                    }
                    IconRow(Icons.Filled.Search, "Search nearby") { model.searchNearPoint(point) }
                    IconRow(Icons.Filled.Straighten, "Measure distance") {
                        model.pressedPoint = null; model.beginMeasureFrom(point)
                    }
                }
            },
            confirmButton = { TextButton({ model.pressedPoint = null }) { Text("Close") } },
        )
    }
    if (model.showLayers) LayersSheet(
        model,
        model.wazeLiveCount,
        model.map?.cameraPosition?.zoom,
        transitNote = model.kiteMap?.transitVehicleNote,
        transitLineStatus = model.kiteMap?.transitLineStatus ?: TransitLineFeedStatus(),
    ) { model.showLayers = false }
    if (model.addingStop) StopPicker(model)
    // D6: a stop picked here becomes a nav-place selection; only its Add stop commits.
    if (model.addingNavStop) StopPicker(model, forNavStop = true)
    // D6: Navigation settings over live guidance — closing returns straight back to it.
    if (model.showNavSettings) {
        androidx.compose.ui.backhandler.BackHandler { model.showNavSettings = false }
        SettingsPage(model)
    }
    if (model.pickingOrigin) StopPicker(model, EndpointPickTarget.ORIGIN)
    if (model.pickingDestination) StopPicker(model, EndpointPickTarget.DESTINATION)
    model.picking?.let { PlacePicker(model, it) }
    model.streetView?.let { sv -> StreetViewScreen(sv) { model.streetView = null } }
    if (showOnboarding) {
        WelcomeScreen()
    } else if (s.needsWazeChoice) {
        WazeIntroScreen()
    }
    if (DemoScript.step == "icons") DemoIcons()
}

/** The map itself: Kite's style on MapLibre, with taps, long presses and camera moves handed to [kiteMap]. */
@Composable
fun KiteMapView(model: AppModel, kiteMap: KiteMap, modifier: Modifier) {
    val density = LocalDensity.current.density
    remember(density) { MapIcons.density = density; 0 }
    LaunchedEffect(Unit) { kiteMap.buildStyle() }
    val state = rememberMapState(baseStyle = kiteMap.baseStyle,
        initialCameraPosition = CameraPosition(center = Position(-0.1278, 51.5074), zoom = 11.0))
    val scope = rememberCoroutineScope()
    DisposableEffect(state) {
        kiteMap.attach(state, scope)
        onDispose { kiteMap.detach() }
    }
    // Kite's own style has loaded (not the empty one shown while it's fetched): go live.
    LaunchedEffect(state) {
        snapshotFlow { state.style.loadState to state.style.baseStyle }.collect { (load, base) ->
            if (load == StyleLoadState.Ready && kiteMap.isKiteStyle(base)) kiteMap.styleLoaded()
        }
    }
    LaunchedEffect(state) {
        state.events.collect { e ->
            when (e) {
                is MapEvent.CameraMoveStarted -> if (state.cameraMoveReason == CameraMoveReason.Gesture) kiteMap.gestureMove()
                is MapEvent.CameraMoved -> kiteMap.cameraMoved()
                is MapEvent.CameraMoveEnded -> kiteMap.cameraIdle()
                else -> {}
            }
        }
    }
    val interactions = remember(kiteMap) {
        MapInteractions {
            callbacks {
                click { onEvent { e -> e.position?.let { kiteMap.tapped(LatLng(it.latitude, it.longitude)) }; ClickResult.Consume } }
                longClick { onEvent { e -> e.position?.let { kiteMap.pressed(LatLng(it.latitude, it.longitude)) }; ClickResult.Consume } }
            }
            camera {
                pan { onStart { kiteMap.gestureStarted(pan = true) } }
                rotate { onStart { kiteMap.gestureStarted(pan = false) } }
            }
        }
    }
    MaplibreMap(modifier.then(Modifier.pointerInput(kiteMap, density) {
        awaitTwoFingerHold { a, b -> kiteMap.measureScreenPoints(a.x, a.y, b.x, b.y, density) }
    }), state, interactions = interactions, overlay = {
        Box(Modifier.fillMaxSize().navigationBarsPadding()) {
            MapCredits(Modifier.align(Alignment.BottomStart).padding(start = 8.dp), dock = model.nav == null && model.tab == AppTab.MAP)
        }
    })
}

/**
 * Two fingers held still for about 420 ms. It only watches (never consumes): a pinch, rotate,
 * pitch or pan moves a finger and cancels, leaving MapLibre's own gesture untouched.
 */
private suspend fun PointerInputScope.awaitTwoFingerHold(onHold: (Offset, Offset) -> Unit) {
    awaitEachGesture {
        val two: Pair<Offset, Offset>? = withTimeoutOrNull(260) {
            var found: Pair<Offset, Offset>? = null
            while (found == null) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.filter { it.pressed }
                if (pressed.size == 2) found = pressed[0].position to pressed[1].position
                else if (pressed.isEmpty() || pressed.size > 2) break
            }
            found
        }
        if (two == null) return@awaitEachGesture
        val moved = withTimeoutOrNull(430) {
            var left = false
            while (!left) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.filter { it.pressed }
                if (pressed.size != 2) left = true
                else if (pressed.any { it.positionChange().getDistance() > 10f }) left = true
            }
            left
        }
        // Timeout means both fingers stayed still for the whole hold.
        if (moved == null) onHold(two.first, two.second)
    }
}

/**
 * The map's small "i" with its data credits (OpenStreetMap, Esri...). It starts folded, as the old apps
 * did, so the credits never sit over the tabs at the bottom; a tap opens them, moving the map folds them.
 */
@Composable
private fun MapCredits(modifier: Modifier, dock: Boolean) {
    val map = LocalMapState.current ?: return
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(map) {
        snapshotFlow { map.isCameraMoving && map.cameraMoveReason == CameraMoveReason.Gesture }.collect { if (it) open = false }
    }
    val credits by remember(map.style) { derivedStateOf { map.style.attributions() } }
    if (credits.isEmpty()) return
    // Opened on the map tab, the credits lift above the tab bar so they can be read.
    Row(modifier.padding(bottom = if (open && dock) 80.dp else 8.dp).background(if (open) AttributionDefaults.ContainerColor else Color.Transparent, RoundedCornerShape(24.dp))
        .pointerInput(Unit) {}, verticalAlignment = Alignment.CenterVertically) {
        AttributionDefaults.button { open = !open }
        if (open) AttributionLinks(credits, Modifier.padding(end = 16.dp, top = 8.dp, bottom = 8.dp))
    }
}
