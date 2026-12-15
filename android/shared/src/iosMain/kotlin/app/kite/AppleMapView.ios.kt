package app.kite

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import app.kite.core.*
import app.kite.map.*
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import platform.UIKit.UIView
import kotlin.math.abs

/** Camera position exchanged cleanly between Swift MKMapView and Kotlin. */
data class AppleCameraState(
    val lat: Double,
    val lng: Double,
    val zoom: Double,
    val bearing: Double,
    val tilt: Double,
)

/** Visible geographic bounds exchanged between Swift MKMapView and Kotlin. */
data class AppleBoundsState(
    val north: Double,
    val east: Double,
    val south: Double,
    val west: Double,
)

/** Screen coordinates exchanged between Swift MKMapView and Kotlin. */
data class AppleScreenPoint(val x: Double, val y: Double)

/** Events emitted by the native Swift MKMapView host back into Kite's single AppModel. */
interface AppleMapCallbacks {
    fun onCameraChanged(camera: AppleCameraState)
    fun onCameraIdle(camera: AppleCameraState)
    fun onGestureStarted()
    fun onPinTapped(pinId: String)
    fun onRouteTapped(routeIndex: Int, isAlternative: Boolean, lat: Double, lng: Double)
    fun onMapTapped(lat: Double, lng: Double)
    fun onMapLongPressed(lat: Double, lng: Double)
    /** A real Apple Maps POI resolved through MKMapItemRequest; details are the item's own. */
    fun onApplePlaceSelected(
        id: String?,
        name: String,
        lat: Double,
        lng: Double,
        category: String?,
        address: String?,
        phone: String?,
        website: String?,
    )
    /** Two fingers held still on two separate places: renderer already projected both to coordinates. */
    fun onMeasurePoints(aLat: Double, aLng: Double, bLat: Double, bLng: Double)
}

/** Long-lived native MKMapView controller implemented in Swift (`App/Sources/AppleMapHost.swift`). */
interface AppleMapController {
    val view: UIView
    fun render(snapshot: MapRenderSnapshot)
    fun moveCamera(lat: Double, lng: Double, zoom: Double, bearing: Double, tilt: Double, topPad: Double, bottomPad: Double)
    fun animateCamera(lat: Double, lng: Double, zoom: Double, bearing: Double, tilt: Double, topPad: Double, bottomPad: Double, durationMs: Int)
    fun cameraForBounds(north: Double, east: Double, south: Double, west: Double, leftPad: Double, topPad: Double, rightPad: Double, bottomPad: Double): AppleCameraState?
    /** Apply a route/junction fit natively: the real MKMapView computes it with these insets once. */
    fun fitBounds(north: Double, east: Double, south: Double, west: Double, leftPad: Double, topPad: Double, rightPad: Double, bottomPad: Double, animated: Boolean)
    fun getCameraPosition(): AppleCameraState
    fun getVisibleBounds(): AppleBoundsState?
    fun toScreenPoint(lat: Double, lng: Double): AppleScreenPoint?
    fun fromScreenPoint(x: Double, y: Double): LatLng?
    fun setNavPuck(lat: Double, lng: Double, bearing: Double, visible: Boolean)
    /** The native view is on screen with a non-zero size: a camera command can be applied. */
    fun isReady(): Boolean
    /** Sequential measurement is waiting for B: an annotation tap becomes that point, not a place. */
    fun setMeasureMode(active: Boolean)
    fun destroy()
}

/** Factory registered by Swift at launch (`KiteApp.swift`). */
interface AppleMapBridge {
    fun createController(callbacks: AppleMapCallbacks): AppleMapController
}

object AppleMaps {
    var bridge: AppleMapBridge? = null
}

/** Implements Kite's [MapHandle] over the native Swift [AppleMapController]. */
private class AppleMapHandle(private val ctrl: AppleMapController) : MapHandle {
    override val style: Style? = null
    override val drawsOwnNavPuck: Boolean get() = true
    override val isReady: Boolean get() = ctrl.isReady()

    override val cameraPosition: CameraPosition
        get() = ctrl.getCameraPosition().let {
            CameraPosition(LatLng(it.lat, it.lng), it.zoom, it.bearing, it.tilt)
        }

    override val visibleBounds: LatLngBounds?
        get() = ctrl.getVisibleBounds()?.let {
            LatLngBounds(it.north, it.east, it.south, it.west)
        }

    override fun moveCamera(change: CameraChange) {
        val next = change.apply(cameraPosition)
        ctrl.moveCamera(next.target.lat, next.target.lng, next.zoom, next.bearing, next.tilt, next.padding[1], next.padding[3])
    }

    override fun animateCamera(change: CameraChange, ms: Int) {
        val next = change.apply(cameraPosition)
        if (ms <= 0) {
            ctrl.moveCamera(next.target.lat, next.target.lng, next.zoom, next.bearing, next.tilt, next.padding[1], next.padding[3])
        } else {
            ctrl.animateCamera(next.target.lat, next.target.lng, next.zoom, next.bearing, next.tilt, next.padding[1], next.padding[3], ms)
        }
    }

    override suspend fun cameraFor(b: LatLngBounds, padding: IntArray): CameraPosition? =
        ctrl.cameraForBounds(
            b.latitudeNorth, b.longitudeEast, b.latitudeSouth, b.longitudeWest,
            padding[0].toDouble(), padding[1].toDouble(), padding[2].toDouble(), padding[3].toDouble(),
        )?.let { CameraPosition(LatLng(it.lat, it.lng), it.zoom, it.bearing, it.tilt) }

    override fun fitBounds(b: LatLngBounds, padding: IntArray, ms: Int): Boolean {
        ctrl.fitBounds(
            b.latitudeNorth, b.longitudeEast, b.latitudeSouth, b.longitudeWest,
            padding[0].toDouble(), padding[1].toDouble(), padding[2].toDouble(), padding[3].toDouble(),
            animated = ms > 0,
        )
        return true
    }

    override fun toScreenLocation(p: LatLng): ScreenPoint? =
        ctrl.toScreenPoint(p.lat, p.lng)?.let { ScreenPoint(it.x.toFloat(), it.y.toFloat()) }

    override fun fromScreenLocation(p: ScreenPoint): LatLng? =
        ctrl.fromScreenPoint(p.x.toDouble(), p.y.toDouble())

    override suspend fun queryRenderedFeatures(left: Float, top: Float, right: Float, bottom: Float, vararg layers: String): List<FoundFeature> =
        emptyList()

    override fun setNavPuck(coord: LatLng?, bearing: Double) {
        if (coord == null) ctrl.setNavPuck(0.0, 0.0, 0.0, false)
        else ctrl.setNavPuck(coord.lat, coord.lng, bearing, true)
    }
}

/**
 * Long-lived native Apple Maps (`MKMapView`) hosted via Compose `UIKitView`.
 * Reuses the exact same [AppModel], [LocationService], and route geometry as MapLibre.
 */
@Composable
actual fun AppleMapView(model: AppModel, modifier: Modifier) {
    val bridge = AppleMaps.bridge ?: return
    val dark = LocalDark.current
    val scope = rememberCoroutineScope()
    val movedToUser = remember { mutableStateOf(false) }
    val handleBox = remember { arrayOfNulls<AppleMapHandle>(1) }
    // Monotonic across a theme/style restart of the collector: the Swift host rejects an older
    // ticket, so a late snapshot can never overwrite a newer configuration or route.
    val snapshotTicket = remember { longArrayOf(0L) }
    val disposed = remember { booleanArrayOf(false) }

    val controller = remember(bridge) {
        bridge.createController(object : AppleMapCallbacks {
            private val pressGate = MapPressGate()
            private var lastHeadingAt = 0L
            private var feedAt = 0L
            private var feedLat = Double.NaN
            private var feedLng = Double.NaN

            private fun refreshFeeds(force: Boolean) {
                val h = handleBox[0] ?: return
                val now = elapsedRealtime()
                val cam = h.cameraPosition
                if (!force && now - feedAt < 3_000) return
                val moved = if (feedLat.isNaN()) Double.MAX_VALUE else LatLng(feedLat, feedLng).distanceTo(cam.target)
                if (!force && moved < 450.0) return
                feedAt = now
                feedLat = cam.target.lat
                feedLng = cam.target.lng
                model.kiteMap?.let { km ->
                    km.loadCameras(h)
                    km.loadWazeCameras(h)
                    km.loadRail(h)
                    km.loadTransitLineStops(h)
                    km.loadTransitStops(h)
                    km.loadTransitVehicles(h)
                    if (model.nav == null) km.loadWaze(h)
                }
                // Re-project the shared pin snapshot for this viewport even when the cell cache
                // already has all the data (no cameraVersion bump in that case).
                model.mapTick++
            }

            override fun onCameraChanged(camera: AppleCameraState) {
                val h = camera.bearing
                val north = (h % 360.0).let { it < 0.5 || it > 359.5 }
                val changed = abs(h - model.mapHeading) > 2.0 || north != (model.mapHeading == 0.0)
                val now = elapsedRealtime()
                if (changed && now - lastHeadingAt > 150) {
                    lastHeadingAt = now
                    model.mapHeading = if (north) 0.0 else h
                }
                // A continuous NavGlide/pan never pauses for cameraIdle. Refresh the shared feed on
                // a meaningful viewport move, throttled, so follow and preview keep their pins.
                refreshFeeds(force = false)
            }

            override fun onCameraIdle(camera: AppleCameraState) {
                // A real, laid-out native map is now able to apply a waiting "centre on me".
                model.onMapCameraSettled()
                // While following, the camera target includes the 70% padding offset. Storing that
                // as the shared "last camera" would make a renderer switch open ~100 m ahead; keep
                // the real displayed fix as the anchor instead.
                val anchor = if (model.nav?.following == true) LocationService.last?.coord else null
                model.lastCamera = if (anchor != null) CameraPosition(anchor, camera.zoom, camera.bearing, camera.tilt)
                    else CameraPosition(LatLng(camera.lat, camera.lng), camera.zoom, camera.bearing, camera.tilt)
                onCameraChanged(camera)
                refreshFeeds(force = true)
            }

            override fun onGestureStarted() {
                if (model.nav?.following == true) model.nav?.following = false
                if (model.nav == null && model.browseFollowing) model.browseFollowing = false
                // F3: manual pan/pinch on Apple Maps exits vehicle-follow immediately too.
                if (model.nav == null) model.noteBrowsePan()
                model.onPreviewGesture()
                model.onPlanningGesture()
            }

            override fun onPinTapped(pinId: String) {
                when {
                    pinId.startsWith("route-time:") -> {
                        val id = pinId.removePrefix("route-time:")
                        val nav = model.nav
                        if (nav == null) {
                            val index = model.directions?.current?.indexOfFirst { it.id == id } ?: -1
                            if (index >= 0) { haptic(); model.selectRoute(index) }
                        } else if (nav.alternativesOpen) {
                            if (id == nav.route.id) {
                                // The current route's own label returns from any preview.
                                model.clearAlternativePreview()
                            } else {
                                val index = nav.alternativeCandidates.indexOfFirst { it.route.id == id }
                                if (index >= 0) { haptic(); model.adoptAlternativeRouteAt(index) }
                            }
                        }
                    }
                    pinId.startsWith("fuel-price:") -> {
                        // Stage I CP2: bubble id shares the row's place identity.
                        val id = pinId.removePrefix("fuel-price:")
                        val place = model.results.firstOrNull { it.id == id } ?: model.fuelLabelPlaces[id]
                        if (place != null) {
                            haptic()
                            model.selectFuelLabel(id)
                            // During navigation the bubble tap only highlights here; the
                            // AlongRouteSheet preview opens from selectedFuelLabelId. The
                            // browse place sheet must never hijack active guidance.
                            if (model.nav == null) model.select(place)
                        }
                    }
                    pinId.startsWith("result:") -> {
                        if (model.nav != null) return
                        val id = pinId.removePrefix("result:")
                        model.results.firstOrNull { it.id == id }?.let { haptic(); model.select(it) }
                    }
                    pinId.startsWith("mine:") -> {
                        if (model.nav != null) return
                        val id = pinId.removePrefix("mine:")
                        model.myPlace(id)?.let { haptic(); model.select(it) }
                    }
                    pinId.startsWith("camera:") -> {
                        val id = pinId.removePrefix("camera:").toLongOrNull()
                        val cam = model.kiteMap?.cameraItems()?.firstOrNull { it.id == id }
                        if (cam != null) haptic()
                        model.notice = when {
                            cam == null -> null
                            else -> {
                                val kind = if (cam.kind == RoadCamera.Kind.PLATE) "Plate camera" else "Speed camera"
                                kind + (cam.maxspeedKmh?.let { " · ${it.toInt()} km/h" } ?: "") +
                                    (if (cam.active) "" else " · inactive") + " · OpenStreetMap"
                            }
                        }
                    }
                    pinId.startsWith("waze:") -> {
                        // A valid incident may open its detail during navigation: the guidance keeps
                        // running, the card is informational and closing it changes nothing.
                        val id = pinId.removePrefix("waze:")
                        val list = (model.nav?.liveAlerts ?: model.routeReports) +
                            (if (model.nav == null && model.directions == null) model.kiteMap?.browseAlerts().orEmpty() else emptyList())
                        list.firstOrNull { it.id == id }?.let { haptic(); model.wazeInfo = it }
                    }
                    pinId.startsWith("transit-stop:") -> {
                        val id = pinId.removePrefix("transit-stop:")
                        val state = model.transitLine
                        val splitVisits = state?.exactSplit?.orderedStops?.takeIf { it.isNotEmpty() }
                            ?.let(TransitLayers::stopVisits)
                        val visits = splitVisits ?: TransitLayers.tripStopVisits(state?.shownTrip, limit = 500)
                        val visit = visits.firstOrNull { it.key == id }
                            ?: visits.firstOrNull { TransitLayers.tripStopKey(it.stop) == id }
                        if (visit != null) {
                            haptic()
                            model.selectTransitStop(visit.stop, visit.occurrenceIndex)
                        }
                    }
                    pinId.startsWith("transit-place:") -> {
                        model.kiteMap?.transitStopByPin(pinId)?.let { stop ->
                            haptic(); model.openTransitStopPlace(stop)
                        }
                    }
                    pinId.startsWith("transit-vehicle:") -> {
                        model.kiteMap?.transitVehicleByPin(pinId)?.let { vehicle ->
                            haptic(); model.selectVehicle(vehicle); model.notice = model.kiteMap?.transitVehicleNotice(vehicle)
                        }
                    }
                }
            }

            override fun onRouteTapped(routeIndex: Int, isAlternative: Boolean, lat: Double, lng: Double) {
                if (model.nav?.alternativesOpen == true && isAlternative && routeIndex >= 0) {
                    // D2 review: overlapping Apple strokes near the tap disambiguate like
                    // MapLibre instead of guessing; a single clear hit adopts immediately.
                    val navNow = model.nav!!
                    val at = LatLng(lat, lng)
                    val close = navNow.alternativeCandidates.mapIndexedNotNull { i, cand ->
                        val cum = Geo.cumulative(cand.route.polyline)
                        if (cum.size < 2) null else i to Geo.project(at, cand.route.polyline, cum).offset
                    }.filter { it.second <= 40.0 }.sortedBy { it.second }
                    haptic()
                    if (close.size > 1 && close[1].second <= close[0].second + 25.0) {
                        model.resolveAlternativeTap(
                            close.mapNotNull { navNow.alternativeCandidates.getOrNull(it.first)?.candidateId },
                        )
                    } else {
                        model.adoptAlternativeRouteAt(routeIndex)
                    }
                    return
                }
                if (model.nav?.alternativesOpen == true && !isAlternative) {
                    // The current route's own line is the way back from a preview.
                    model.clearAlternativePreview()
                    return
                }
                if (model.nav != null || model.directions == null) return
                if (isAlternative && routeIndex >= 0) {
                    haptic()
                    model.selectRoute(routeIndex)
                } else {
                    model.askAvoid(LatLng(lat, lng))
                }
            }

            override fun onMapTapped(lat: Double, lng: Double) {
                if (!pressGate.tap(elapsedRealtime())) return
                if (model.endpointPick != null) {
                    model.onEndpointPickMapTap(LatLng(lat, lng))
                    return
                }
                if (model.nav != null || model.directions != null) return
                if (model.completeMeasureWith(LatLng(lat, lng))) return
                // F3: corridor tap chooser (Apple parity with MapLibre). One service focuses
                // directly; several distinct services open the compact chooser.
                if (model.settings.transitLines && model.transitLine == null &&
                    model.selected == null && model.results.isEmpty()
                ) {
                    val zoom = model.map?.cameraPosition?.zoom ?: 14.0
                    val services = TransitCorridorPlanner.servicesAt(
                        LatLng(lat, lng), model.kiteMap?.transitLineItems().orEmpty(), zoom,
                    )
                    if (services.isEmpty()) {
                        model.clearTransitLineFocus()
                        model.dismissCorridorChoices()
                    } else {
                        haptic()
                        if (services.size == 1) model.focusTransitLine(services.single())
                        else model.showCorridorChoices(services)
                        return
                    }
                }
                // Truly bare-map tap (nothing consumed it above): restore pan-hidden chrome.
                model.noteBrowseTap()
                if (model.selected != null) model.closePlace()
                else if (model.results.isNotEmpty()) model.detent = SheetDetent.PEEK
            }

            override fun onMapLongPressed(lat: Double, lng: Double) {
                // During a real drive the first valid long press opens the explicit stop context.
                // In browse/planning the pressed-point menu opens (B7) with the exact coordinate.
                if (!pressGate.longPress(LatLng(lat, lng), elapsedRealtime())) return
                haptic(long = true)
                if (model.nav != null) model.openNavPlaceAt(LatLng(lat, lng))
                else model.openPressedMenu(LatLng(lat, lng))
            }

            override fun onApplePlaceSelected(
                id: String?,
                name: String,
                lat: Double,
                lng: Double,
                category: String?,
                address: String?,
                phone: String?,
                website: String?,
            ) {
                if (model.nav == null && model.directions != null) return
                if (name.isBlank() || !lat.isFinite() || !lng.isFinite()) return
                val point = LatLng(lat, lng)
                val place = Place(
                    id = id?.takeIf { it.isNotBlank() } ?: "apple:$lat,$lng",
                    name = name,
                    location = point,
                    source = "apple",
                    category = category?.takeIf { it.isNotBlank() },
                    address = address?.takeIf { it.isNotBlank() },
                    phone = phone?.takeIf { it.isNotBlank() },
                    website = website?.takeIf { it.isNotBlank() },
                    distanceMeters = model.userLatLng?.distanceTo(point),
                )
                haptic()
                if (model.nav != null) model.openNavPlace(place) else model.select(place)
            }

            override fun onMeasurePoints(aLat: Double, aLng: Double, bLat: Double, bLng: Double) {
                if (model.nav != null || model.directions != null) return
                val a = LatLng(aLat, aLng)
                val b = LatLng(bLat, bLng)
                if (a.distanceTo(b) < 1.0) return
                haptic()
                model.measure = MapMeasure(a, b)
            }
        })
    }

    val handle = remember(controller) { AppleMapHandle(controller) }
    handleBox[0] = handle

    DisposableEffect(controller) {
        disposed[0] = false
        // Move the initial camera before the map becomes authoritative. That way a pending
        // "centre on me" is applied once afterwards instead of being overwritten by the default view.
        val savedCam = model.lastCamera
        if (savedCam != null) {
            movedToUser.value = true
            handle.moveCamera(CameraUpdateFactory.newCameraPosition(savedCam))
        } else {
            val initialFix = LocationService.last
            if (initialFix != null && initialFix.freshForRoute && model.firstFixCenterAllowed) {
                movedToUser.value = true
                handle.moveCamera(CameraUpdateFactory.newLatLngZoom(initialFix.coord, 15.0))
            } else if (initialFix != null && initialFix.usableForRoute && model.firstFixCenterAllowed) {
                // A last-known cache gets a wide, honest first view; the first fresh fix still
                // centres precisely unless the user pans first.
                handle.moveCamera(CameraUpdateFactory.newLatLngZoom(initialFix.coord, 12.0))
            } else {
                // A neutral starting view. This is only the camera: it is never used as a route
                // origin, and the first genuinely fresh fix will still centre.
                handle.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(51.5074, -0.1278), 11.0))
            }
        }
        model.map = handle
        model.glide.frames = scope
        if (model.nav != null) model.glide.restart()
        onDispose {
            // Any queued snapshot after this point is stale: the native host owns a destroyed guard
            // too, but closing the Kotlin side avoids enqueuing new work at teardown.
            disposed[0] = true
            handleBox[0] = null
            // During follow the live camera target carries the padding offset. Store the real fix,
            // never that shifted target, or a renderer switch opens ~100 m ahead.
            val c = handle.cameraPosition
            val anchor = if (model.nav?.following == true) LocationService.last?.coord else null
            model.lastCamera = if (anchor != null) CameraPosition(anchor, c.zoom, c.bearing, c.tilt) else c
            if (model.map === handle) model.map = null
            controller.destroy()
        }
    }

    // Center once on the first real GPS fix if no place/route/camera was already active.
    val latestFix = LocationService.last
    LaunchedEffect(latestFix?.lat, latestFix?.lng) {
        val f = latestFix ?: return@LaunchedEffect
        if (!f.freshForRoute || !model.firstFixCenterAllowed) return@LaunchedEffect
        if (!movedToUser.value) {
            movedToUser.value = true
            if (model.recenterPending || elapsedRealtime() - model.lastCameraIntentAt < 10_000L) return@LaunchedEffect
            if (model.results.isEmpty() && model.selected == null && model.directions == null && model.nav == null) {
                handle.moveCamera(CameraUpdateFactory.newLatLngZoom(f.coord, 15.0))
            }
        }
    }

    // Push updated snapshot into the native MKMapView whenever AppModel, settings, theme or GPS change.
    LaunchedEffect(controller, dark) {
        val s = AppSettings
        var snapshotBuilds = 0
        var lastSnapshotMs = 0L
        var lastDelivered: MapRenderSnapshot? = null
        snapshotFlow {
            // Read every state value that affects map rendering.
            model.mapTick
            model.results
            model.resultsCategoryKey
            model.openNowOnly
            model.rating4Only
            model.sort
            // CP2 review: fuel bubbles must rebuild snapshots immediately on publish/select.
            model.fuelMapLabels
            model.selectedFuelLabelId
            model.selected?.id
            model.directions
            model.nav
            model.nav?.route?.id
            model.nav?.routeGeneration
            model.nav?.progress?.alongMeters
            model.nav?.routeSignals
            model.nav?.arrived
            model.nav?.fasterOffer
            model.nav?.alternativesOpen
            model.nav?.alternativeCandidates
            model.nav?.alternativePreviewIndex
            // J2: severity-only traffic changes at a stationary GPS must rebuild the
            // snapshot — read the spans/revision/version explicitly, never by route id.
            model.nav?.route?.measuredTrafficSpans
            model.nav?.route?.trafficSpans
            model.nav?.trafficCoverage
            model.nav?.trafficPaintVersion
            model.nav?.route?.let { RouteTraffic.trafficRevision(it) }
            model.directions?.route?.measuredTrafficSpans
            model.directions?.route?.trafficSpans
            model.nav?.itinerary
            model.nav?.itineraryApplying
            model.nav?.stops
            model.previewIndex
            model.previewRouteId
            model.previewRouteGeneration
            model.transitLine
            model.transitLine?.selectedStopId
            model.transitJourney
            model.transitRideStatus
            model.transitLiveVehicle
            LocationService.heading
            model.searchActive
            model.searchFocused
            model.searching
            model.openNowOnly
            model.rating4Only
            model.routeReports
            model.kiteMap?.cameraVersion
            model.kiteMap?.wazeVersion
            model.kiteMap?.signalVersion
            model.kiteMap?.transitLinesVersion
            model.kiteMap?.transitStopsVersion
            model.kiteMap?.transitLineStopsVersion
            model.kiteMap?.transitVehicleVersion
            model.measure
            model.measureFirst
            s.traffic
            s.satellite
            s.locationMarkerStyle
            s.satelliteLabels
            s.appleTerrain
            s.applePointsOfInterest
            s.mutedBasemap
            s.mapPlaces
            s.wazeOnMap
            s.speedCameras
            s.plateCameras
            s.transitLines
            s.transitStops
            s.transitVehicles
            s.transitFilterModes
            s.transitVehicleModes
            s.transitStopModes
            s.transitSource
            s.transitVehicleSource
            model.vehicleLineFilter
            s.home
            s.work
            s.parking
            s.saved
            LocationService.authorized
            val fix = LocationService.last
            val started = nowMillis()
            val built = buildMapRenderSnapshot(model, dark, fix)
            lastSnapshotMs = nowMillis() - started
            snapshotBuilds++
            built
        }.conflate().collect { snap ->
            if (disposed[0]) return@collect
            if (snap == lastDelivered) {
                PerformanceProfiler.recordSnapshotSkippedUnchanged()
                return@collect
            }
            lastDelivered = snap
            snapshotTicket[0] += 1
            if (isDebugBuild && snapshotBuilds % 30 == 0) {
                klog("KiteSnapshot", "builds=$snapshotBuilds last=${lastSnapshotMs}ms " +
                    "lines=${snap.polylines.size} pins=${snap.pins.size} signals=${snap.signals.size}")
            }
            controller.render(snap.copy(generation = snapshotTicket[0]))
        }
    }

    // Sequential measurement: the native host must treat a pin tap as point B while it is armed.
    LaunchedEffect(controller, model.measureFirst) {
        controller.setMeasureMode(model.measureFirst != null)
    }

    // Turning a layer on while the map is still: fetch for the current viewport without waiting for a pan.
    val layers = AppSettings
    LaunchedEffect(
        controller, layers.speedCameras, layers.plateCameras, layers.wazeOn, layers.wazeOnMap,
        layers.transitLines, layers.transitStops, layers.transitVehicles, layers.transitSource,
        layers.transitFilterModes, layers.transitVehicleModes, layers.transitStopModes,
        layers.transitVehicleSource, model.vehicleLineFilter,
    ) {
        val h = handleBox[0] ?: return@LaunchedEffect
        model.kiteMap?.let { km ->
            km.loadCameras(h)
            km.loadWazeCameras(h)
            km.loadRail(h)
            km.loadTransitLineStops(h)
            km.loadTransitStops(h)
            km.loadTransitVehicles(h)
            km.loadWaze(h)
        }
    }

    UIKitView(
        factory = { controller.view },
        modifier = modifier,
    )
}
