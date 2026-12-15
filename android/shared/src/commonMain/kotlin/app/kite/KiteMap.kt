package app.kite

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.core.*
import app.kite.map.*
import app.kite.map.Expression.Companion.any
import app.kite.map.Expression.Companion.coalesce
import app.kite.map.Expression.Companion.color
import app.kite.map.Expression.Companion.eq
import app.kite.map.Expression.Companion.get
import app.kite.map.Expression.Companion.has
import app.kite.map.Expression.Companion.interpolate
import app.kite.map.Expression.Companion.lineProgress
import app.kite.map.Expression.Companion.linear
import app.kite.map.Expression.Companion.literal
import app.kite.map.Expression.Companion.not
import app.kite.map.Expression.Companion.step
import app.kite.map.Expression.Companion.stop
import app.kite.map.Expression.Companion.switchCase
import app.kite.map.Expression.Companion.toColor
import app.kite.map.Expression.Companion.zoom
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.maplibre.compose.map.MapState
import org.maplibre.compose.style.BaseStyle
import kotlin.math.*

/**
 * The full-screen map: OpenFreeMap Liberty painted in Kite's colors, plus Kite's own layers
 * (result pins, routes with traffic, the navigation puck, live traffic, satellite). The same
 * layers, in the same order, on both phones.
 */
class KiteMap(private val model: AppModel) {
    companion object {
        const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
        /** How see-through cameras and reports off your route are while driving. */
        const val OFF_ROUTE_OPACITY = 0.3
        /** Reports that always keep their own icon, never joining a numbered bubble. */
        val NEVER_GROUPED = setOf(WazeAlert.Kind.POLICE, WazeAlert.Kind.ACCIDENT)
        private fun c(hex: Long, a: Float = 1f) = Color.argb((a * 255).toInt(), ((hex shr 16) and 0xFF).toInt(), ((hex shr 8) and 0xFF).toInt(), (hex and 0xFF).toInt())
        private fun hex(l: Long) = fmt("#%06X", l and 0xFFFFFF)
    }

    var dark = true
        private set
    private var map: MapLibreHandle? = null
    private var style: Style? = null
    /** The style the map loads: empty until Kite's is ready, then Kite's (built once per launch). */
    private val emptyStyle = BaseStyle.Json("{\"version\":8,\"sources\":{},\"layers\":[]}")
    var baseStyle by mutableStateOf<BaseStyle>(emptyStyle)
        private set
    private var building: Job? = null
    private val scope get() = model.scope
    private var styleReady = false
    private var movedToUser = false
    private var movedToLastKnown = false
    private val pressGate = MapPressGate()
    private val originalLabels = mutableMapOf<String, Triple<PropertyValue<*>, PropertyValue<*>, PropertyValue<*>>>()
    private var roadQuery: Job? = null
    private var lastResultsKey = ""
    private var lastRouteKey = ""
    private var lastRouteLabelKey = ""
    private var lastFuelLabelKey = ""
    /** Diverged stretches by alternative route id; route ids are unique per plan/geometry. */
    private var divergenceKey = ""
    private var divergenceByRoute = emptyMap<String, List<List<LatLng>>>()
    /** Stage C: same traveled-boundary hold+quantum as the Apple contract (was raw progress). */
    private val routeProgressHold = RouteProgressHold(quantumMeters = 5.0)
    private var routeHoldCacheId = ""
    private var routeHoldCacheHash = 0L
    private var routeHoldCacheTotal = 0.0
    private var trafficDimmed: Boolean? = null
    private var lastMineKey = ""
    private var lastPuckKey = ""
    private var lastHeadKey = ""
    private var lastNextRoadKey = ""
    private var lastRoadNameKey = ""
    private var styledDriving: Boolean? = null
    private var lastCameraKey = ""
    private var lastTransitLineKey = ""
    private var lastTransitStopKey = ""
    private var lastTransitVehicleKey = ""
    private var lastSignalsKey = ""
    private var lastMeasureKey = ""
    /** Stage G debug evidence: cheap counters, never part of rendering. */
    var renderPasses = 0; private set
    var lastRenderMillis = 0L; private set
    private val cameras = mutableMapOf<Long, RoadCamera>()
    private val cameraCells = mutableSetOf<String>()
    private var cameraFetch: Job? = null
    private var cameraRetryAt = 0L
    /** Monotonic id of the current viewport request; a late answer from an older one is ignored. */
    private var cameraRequest = 0
    /** Bumped whenever the shared camera store changes, so the Apple snapshot redraws. */
    var cameraVersion by mutableIntStateOf(0); private set
    /** Legacy viewport store kept empty: signals are active-guidance route evidence in Navigator. */
    private val viewportSignals = SignalViewportStore()
    /** Read by both renderer snapshot flows when guidance signal evidence changes. */
    var signalVersion by mutableIntStateOf(0); private set
    /** Bumped whenever viewport Waze alerts change, so the Apple snapshot redraws. */
    var wazeVersion by mutableIntStateOf(0); private set
    private var wazeCameraFetch: Job? = null
    private var surveillanceFetch: Job? = null
    private var surveillanceWasOn = false
    private val surveillanceCells = mutableSetOf<String>()
    private val surveillance = mutableMapOf<Long, SurveillanceCamera>()
    private var railFetch: Job? = null
    private var railFetchWindow: TransitLineWindow? = null
    private var railRetryJob: Job? = null
    private val railGate = TransitResponseGate()
    private val railCache = TransitLineWindowCache(4)
    private val railBackoff = TransitLineBackoff(8)
    /** Last settled (viewport, mode, zoom) line view; never rebuilt for repeated frames. */
    private var lineViewKey = ""
    private var lineView: List<Transitous.Line> = emptyList()
    /** Shared transit geometry for MapLibre and the Apple overlay snapshot. */
    var transitLines by mutableStateOf<List<Transitous.Line>>(emptyList()); private set
    var transitLinesVersion by mutableIntStateOf(0); private set
    /** What the Lines layer is doing for the current view; localized by Layers. */
    var transitLineStatus by mutableStateOf(TransitLineFeedStatus()); private set
    private var transitStopFetch: Job? = null
    private var transitStopRetryJob: Job? = null
    private val transitStopGate = TransitResponseGate()
    private var transitStopRetryAt = 0L
    private var transitStopRetryBox: Box? = null
    private var transitStopBox: Box? = null
    private var transitStopAt = 0L
    private var transitStopProvider: TransitProvider? = null
    private var transitStopSupplementCoach = false
    var transitStops by mutableStateOf<List<TransitStopPlace>>(emptyList()); private set
    var transitStopsVersion by mutableIntStateOf(0); private set
    /** Stops fetched from route-details for the selected Lines filter; never the standalone switch. */
    var transitLineStops by mutableStateOf<List<TransitStopPlace>>(emptyList()); private set
    var transitLineStopsVersion by mutableIntStateOf(0); private set
    /** Real route identity of each owned stop: pinId -> line keys from its own route-details. */
    private var transitLineStopOwners: Map<String, Set<String>> = emptyMap()
    /** Settled-view caches: stop marking runs on version/bounds changes, never per frame. */
    private var dotCacheKey = ""
    private var dotCache: List<TransitStopMarker> = emptyList()
    private var stopRankCacheKey = ""
    private var stopRankCache: List<TransitStopPlace> = emptyList()
    private var ownedRankCacheKey = ""
    private var ownedRankCache: List<TransitStopPlace> = emptyList()
    private var lastTransitDotKey = ""
    private var lineStopFetch: Job? = null
    private var lineStopKey = ""
    /** VoiceOver/tap detail: the origin is always the provider named on the pin. */
    var transitVehicleNote by mutableStateOf<String?>(null); private set
    /** Per-cell retry windows, so a rejected cell cannot block or repeatedly retry the others. */
    private val transitVehicleBackoff = mutableMapOf<String, VehicleCellBackoff>()
    private var transitVehicleCells = 0
    var transitVehicles by mutableStateOf<List<TransitVehicle>>(emptyList()); private set

    // B3 genuine feed inputs for the transit control status line (real store state, no guessing).
    val transitVehicleLiveCount: Int get() = transitVehicles.count { it.isLive }
    val transitVehicleStaleCount: Int get() = transitVehicles.count { it.stale }
    val transitVehicleLoading: Boolean get() =
        transitVehicleFetch != null || transitVehicleTick != null
    /** Age of the freshest upstream fix currently held, or null when no vehicle carries a time. */
    val transitVehicleFreshestAgeMs: Long?
        get() = transitVehicles.mapNotNull { it.positionAt ?: it.lastSeen }.maxOrNull()
            ?.let { (nowMillis() - it).coerceAtLeast(0L) }
    private var transitVehicleFetch: Job? = null
    private val transitVehicleGate = TransitResponseGate()
    private var transitVehicleRetryAt = 0L
    private var transitVehicleTick: Job? = null
    var transitVehicleVersion by mutableIntStateOf(0); private set
    private var wazeAlerts: List<WazeAlert> = emptyList()
    /** Screenshot runs only: made-up reports stay put instead of being replaced by live ones. */
    private var fakeWaze = false

    fun showDemoWaze(list: List<WazeAlert>) {
        fakeWaze = true
        wazeAlerts = list
        wazeAt = now()
        wazeVersion++
        model.wazeLiveCount = list.size
        model.updateAreaRisk(list)
        lastWazeKey = ""
        render()
    }
    private var wazeBox: Box? = null
    private var wazeAt = 0L
    private var wazeFetch: Job? = null
    private var wazeFailedAt = 0L
    private var wazeAskedAt = 0L
    private var wazeRetryQueued = false
    private var lastWazeKey = ""
    private var railBox: TransitLineWindow? = null
    private fun now() = nowMillis()

    /**
     * Builds Kite's style once: Liberty (fresh, or the copy saved last time when offline) with
     * Kite's layers and colours, then hands it to the map to load.
     */
    fun buildStyle() {
        if (building != null || style != null) return
        building = scope.launch {
            val cache = cacheDir() + "/liberty-style.json"
            var base: Map<String, Any?>? = null
            for (attempt in 0 until 20) {
                val fresh = withContext(Dispatchers.Default) {
                    runCatching { Http.get(STYLE_URL).takeIf { it.code == 200 }?.body }.getOrNull()
                }
                base = fresh?.let { Json.obj(it) }?.also { Disk.write(cache, fresh) }
                    ?: Disk.read(cache)?.let { Json.obj(it) }
                if (base != null) break
                delay(min(30_000L, 2_000L * (attempt + 1)))
            }
            val b = base ?: return@launch
            val st = Style(b)
            for (l in st.layers) if (l.isSymbol) originalLabels[l.id] = Triple(l.textColor, l.textHaloColor, l.textHaloWidth)
            MapStyler.reset()
            MapIcons.register(st, dark, AppSettings.locationMarkerStyle, AppSettings.satellite)
            addVelaLayers(st)
            style = st
            styleReady = false
            repaint(force = true)
            baseStyle = BaseStyle.Json(st.json())
        }
    }

    /** Whether [b] is Kite's own style (built), not the empty one shown while it's fetched. */
    fun isKiteStyle(b: BaseStyle) = style != null && b === baseStyle && b !== emptyStyle

    /** The map on screen has started (or come back): keep a handle to it for the camera and the style. */
    fun attach(state: MapState, mapScope: CoroutineScope) {
        val m = MapLibreHandle(state, mapScope)
        map = m
        model.map = m
        model.glide.frames = mapScope
        if (model.nav != null) model.glide.restart()
        m.style = style
        val savedCam = model.lastCamera
        if (savedCam != null) {
            movedToUser = true
            m.moveCamera(CameraUpdateFactory.newCameraPosition(savedCam))
        } else if (!movedToUser) {
            state.setCameraPosition(CameraPosition(LatLng(51.5074, -0.1278), 11.0).let {
                org.maplibre.compose.camera.CameraPosition(org.maplibre.spatialk.geojson.Position(it.target.lng, it.target.lat), it.zoom)
            })
        }
        WazeHistory.onChange = { render() }
        LiveCamStore.onChange = { render() }
        LocationService.last?.let { moveToUserOnce(it) }
    }

    fun detach() {
        map?.let { model.lastCamera = it.cameraPosition }
        style?.detach()
        styleReady = false
        map = null
        model.map = null
        pressGate.reset()
    }

    /** The map has loaded Kite's style: changes go to it from now on. */
    fun styleLoaded() {
        val m = map ?: return
        val st = style ?: return
        st.goLive(m.state)
        m.style = st
        styleReady = true
        styledDriving = null
        trafficDimmed = null; lastResultsKey = ""; lastRouteKey = ""; lastRouteLabelKey = ""; lastFuelLabelKey = ""; lastMineKey = ""; lastPuckKey = ""; lastHeadKey = ""; lastNextRoadKey = ""; lastCameraKey = ""; lastSignalsKey = ""; lastWazeKey = ""; lastLiveKey = ""; lastMeKey = ""; lastMarkerStyleKey = ""
        LocationService.last?.let { pushFix(it) }
        render()
        loadCameras(m); loadWazeCameras(m); loadWaze(m); loadLiveCams(m)
        loadRail(m); loadTransitStops(m); loadTransitVehicles(m)
        // Style is now live on MapLibre too: flush cold-start Siri/widget commands here,
        // not only from Apple Maps' camera-idle callback.
        model.onMapReady()
    }

    /** The camera stopped moving: fetch what the new view needs and redraw. */
    fun cameraIdle() {
        model.onPlanningViewportChanged()
        val m = map ?: return
        loadCameras(m); loadWazeCameras(m); loadSurveillance(m); loadWaze(m); loadLiveCams(m)
        render(); loadRail(m); loadTransitStops(m); loadTransitVehicles(m); noteHeading(m)
    }

    fun cameraMoved() { map?.let { noteHeading(it) } }

    /** Dragging or turning the map by hand. */
    @Suppress("UNUSED_PARAMETER")
    fun gestureStarted(pan: Boolean) {
        if (model.nav?.following == true) model.nav?.following = false
        if (model.nav == null && model.browseFollowing) model.browseFollowing = false
        // F3: a manual pan/pinch is the immediate vehicle-follow exit (via noteBrowsePan).
        if (model.nav == null) model.noteBrowsePan()
        model.onPreviewGesture()
        model.onPlanningGesture()
    }

    /** Any move of the map by hand while navigating stops following the car. */
    fun gestureMove() {
        model.nav?.let { if (it.following) it.following = false }
        if (model.nav == null) model.noteBrowsePan()
        model.onPreviewGesture()
        model.onPlanningGesture()
    }

    private var lastMeKey = ""
    private var lastMarkerStyleKey = ""

    /** Your blue dot (off a route; while navigating the car arrow shows instead). */
    fun pushFix(f: Fix) {
        val st = style ?: return
        moveToUserOnce(f)
        val show = model.nav == null && LocationService.authorized
        // The dot and the status card must agree: cached at once, a stationary live browse fix
        // only after the browse age-out, and the strict limit while driving without a route.
        val stale = GpsStatusRules.fixStale(
            f.ageMs, f.fromGps, browsing = model.nav == null && model.cruise == null,
        )
        val heading = LocationService.heading?.takeIf { it.usable && !stale }
        val key = if (show) fmt("%.6f,%.6f,%.0f,%.0f,%s,%.0f,%.2f", f.lat, f.lng, f.accuracy,
            if (f.courseKnown) f.course else -1.0, if (stale) "last" else "now",
            heading?.degrees ?: -1.0, heading?.opacity?.toDouble() ?: 0.0) else ""
        if (key == lastMeKey) return
        lastMeKey = key
        if (!show) { setShape(st, "vela-me", emptyList()); return }
        // Metres to screen points at zoom 0, so the map can grow the accuracy ring with the zoom.
        val r0 = f.accuracy * 512 / (40_075_016.686 * cos(f.lat * PI / 180))
        setShape(st, "vela-me", listOf(point(f.coord, mapOf(
            "r0" to r0,
            "stale" to if (stale) 1 else 0,
            "bearing" to if (!stale && f.courseKnown && f.speed > 0.5) f.course else null,
            "cone" to heading?.degrees,
            "coneOp" to heading?.opacity,
        ))))
    }

    /** A PNG of the map as it is on screen (for "Share diagnostics"), or null if it can't be made within a few seconds. */
    suspend fun picture(): ByteArray? {
        val m = map ?: return null
        val st = style ?: return null
        val cam = m.state.cameraPosition
        return withTimeoutOrNull(8000) {
            runCatching {
                val shot = org.maplibre.compose.map.DefaultMapRuntime.instance.createSnapshotter(BaseStyle.Json(st.json()))
                try {
                    val img = shot.capture(androidx.compose.ui.unit.DpSize(model.mapWidthDp.dp, model.mapHeightDp.dp)) {
                        cameraPosition = cam
                        density = androidx.compose.ui.unit.Density(MapIcons.density)
                    }
                    val px = IntArray(img.width * img.height).also { img.readPixels(it) }
                    withContext(Dispatchers.Default) { Png.encode(px, img.width, img.height) }
                } finally { shot.close() }
            }.getOrNull()
        }
    }

    /** Screenshot runs: the demo has put the map somewhere, so the first fix mustn't move it back. */
    fun keepCamera() { movedToUser = true }

    private fun moveToUserOnce(f: Fix) {
        val m = map ?: return
        if (!styleReady) return
        if (movedToUser) return
        if (movedToUser) return
        if (!f.freshForRoute) {
            // A last-known cache may show the neighbourhood, but only at a wide, clearly stale
            // view. It never consumes the first fresh centre and a pan cancels that centre.
            if (movedToLastKnown || !f.usableForRoute || !model.firstFixCenterAllowed) return
            if (model.recenterPending || elapsedRealtime() - model.lastCameraIntentAt < 10_000L) return
            if (model.results.isNotEmpty() || model.selected != null || model.directions != null || model.nav != null) return
            movedToLastKnown = true
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(f.coord, 12.0))
            return
        }
        // An explicit "centre on me" (pending or just applied) owns the camera: the default
        // first-fix zoom must not overwrite it a frame later.
        if (model.recenterPending || elapsedRealtime() - model.lastCameraIntentAt < 10_000L) {
            movedToUser = true
            return
        }
        movedToUser = true
        if (model.results.isNotEmpty() || model.selected != null || model.directions != null) return
        m.moveCamera(CameraUpdateFactory.newLatLngZoom(f.coord, 15.0))
    }

    fun applyDark(d: Boolean) {
        if (dark == d) return
        dark = d
        repaint()
        // Provider colours stay exact, but the casing and any missing-colour fallback are
        // theme-aware; redraw the transit lines once after the style swap.
        render()
    }

    private fun repaint(force: Boolean = false) {
        val style = style ?: return
        if (!styleReady && !force) return
        if (!dark) {
            for (l in style.layers) if (l.isSymbol) originalLabels[l.id]?.let { l.setProperties(it.first, it.second, it.third) }
        }
        MapStyler.apply(style, dark)
        MapIcons.swapLocationMarker(style, dark, AppSettings.locationMarkerStyle, AppSettings.satellite)
        // Background transit has no casing layer in either engine (Stage A parity); legibility
        // comes from the policy colour floor instead of a second stroke.
        val text = if (dark) c(0xE8EAED) else c(0x202124)
        val halo = if (dark) c(0x0B1526) else Color.WHITE
        for (id in listOf("vela-mine", "vela-results", "vela-selected")) {
            style.getLayer(id)?.setProperties(textColor(text), textHaloColor(halo), textHaloWidth(1.5f))
        }
        lastResultsKey = ""
        lastRouteKey = ""
        lastRouteLabelKey = ""
        lastTransitLineKey = ""
    }

    private fun firstSymbolLayer(style: Style): String? = style.layers.firstOrNull { it.isSymbol }?.id

    private fun line(id: String, src: String, color: Int, width: Float) = LineLayer(id, src).withProperties(
        lineColor(color), lineWidth(width), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND))

    /**
     * One continuous camera-scale curve for every route line, shared with MapKit via [RouteLineScale].
     * It is an expression, so a zoom change never rebuilds geometry or sends a new style pass.
     */
    private fun routeWidth(base: Float): Expression = interpolate(
        linear(), zoom(),
        stop(RouteLineScale.MIN_ZOOM.toFloat(), RouteLineScale.width(base.toDouble(), RouteLineScale.MIN_ZOOM).toFloat()),
        stop(14f, RouteLineScale.width(base.toDouble(), 14.0).toFloat()),
        stop(RouteLineScale.MAX_ZOOM.toFloat(), RouteLineScale.width(base.toDouble(), RouteLineScale.MAX_ZOOM).toFloat()),
    )

    /** Icons close together join into one bubble up to zoom 13 (a whole town in view); closer in, every icon shows. */
    private fun Style.groupedSource(id: String) {
        if (getSource(id) == null) addSource(GeoJsonSource(id, emptyList(),
            GeoJsonOptions().withCluster(true).withClusterRadius(44).withClusterMaxZoom(13)))
    }

    /** The numbered bubble for a group: a dark circle with a colored ring, bigger for more. */
    private fun groupBubbles(style: Style, id: String, ring: Int, from: Float = 11f) {
        val count = get("point_count")
        style.addLayer(CircleLayer("$id-bubble", id).withProperties(
            circleColor(Color.rgb(0x0F, 0x17, 0x2A)), circleOpacity(0.92f),
            circleStrokeColor(Color.rgb(ring shr 16 and 0xFF, ring shr 8 and 0xFF, ring and 0xFF)), circleStrokeWidth(3f),
            circleRadius(step(count, literal(14f), stop(10, 17f), stop(50, 21f)))).apply { minZoom = from; setFilter(has("point_count")) })
        style.addLayer(SymbolLayer("$id-count", id).withProperties(
            textField(Expression.toString(count)), textFont(arrayOf("Noto Sans Bold")), textSize(13f),
            textColor(Color.WHITE), textAllowOverlap(true), textIgnorePlacement(true)).apply { minZoom = from; setFilter(has("point_count")) })
    }

    private fun addVelaLayers(style: Style) {
        fun grouped(id: String) = style.groupedSource(id)
        fun src(id: String, metrics: Boolean = false) {
            if (style.getSource(id) == null) style.addSource(GeoJsonSource(id, emptyList(), GeoJsonOptions().withLineMetrics(metrics)))
        }
        // Satellite (Esri World Imagery) under the roads, off unless picked in Layers.
        style.addSource(RasterSource("vela-sat", "https://services.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}",
            19, "Imagery © Esri"))
        val satLayer = RasterLayer("vela-sat", "vela-sat").withProperties(visibility(Property.NONE))
        style.layers.firstOrNull { it.id.startsWith("tunnel_") }?.let { style.addLayerBelow(satLayer, it.id) } ?: style.addLayer(satLayer)

        style.addSource(RasterSource("vela-terrain", "https://services.arcgisonline.com/ArcGIS/rest/services/Elevation/World_Hillshade/MapServer/tile/{z}/{y}/{x}",
            16, "Hillshade © Esri"))
        val hill = RasterLayer("vela-terrain", "vela-terrain").withProperties(rasterOpacity(if (dark) 0.22f else 0.32f), visibility(Property.NONE))
        style.layers.firstOrNull { it.id.startsWith("tunnel_") || it.id.startsWith("road_") }?.let { style.addLayerBelow(hill, it.id) } ?: style.addLayer(hill)

        // Google's live traffic tiles, the same keyless overlay Vela draws.
        val trafficURL = "https://www.google.com/maps/vt/pb=!1m4!1m3!1i{z}!2i{x}!3i{y}!2m9!1e2!2straffic!3i999999" +
            "!4m2!1sincidents!2s1!4m2!1sincidents_text!2s1!3m8!2sen!3sus!5e1105!12m4!1e68!2m2!1sset!2sRoadmap!4e0!5m1!1e0"
        style.addSource(RasterSource("vela-traffic", trafficURL, 16))
        val trafficLayer = RasterLayer("vela-traffic", "vela-traffic").withProperties(rasterOpacity(0.6f), rasterFadeDuration(900f), visibility(Property.NONE))
        (style.getLayer("building-3d") ?: style.getLayer("building"))?.let { style.addLayerAbove(trafficLayer, it.id) } ?: style.addLayer(trafficLayer)

        val labels = firstSymbolLayer(style)
        fun insert(l: Layer) { if (labels != null) style.addLayerBelow(l, labels) else style.addLayer(l) }
        src("vela-route-alt"); src("vela-route", metrics = true); src("vela-route-traffic"); src("vela-route-done")
        src("vela-measure")
        val measureCase = line("vela-measure-case", "vela-measure", c(0xFFFFFF), 6f).withProperties(lineOpacity(0.9f), lineDasharray(arrayOf(0.2f, 2.2f)))
        val measureLine = line("vela-measure-line", "vela-measure", c(0x0EA5E9), 3f).withProperties(lineDasharray(arrayOf(0.2f, 2.2f)))
        style.addLayer(measureCase)
        style.addLayer(measureLine)
        style.addLayer(CircleLayer("vela-measure-a", "vela-measure").withProperties(
            circleRadius(7f), circleColor(c(0x0EA5E9)), circleStrokeColor(c(0xFFFFFF)), circleStrokeWidth(3f)).apply { setFilter(eq(get("end"), literal("a"))) })
        style.addLayer(CircleLayer("vela-measure-b", "vela-measure").withProperties(
            circleRadius(7f), circleColor(c(0x0EA5E9)), circleStrokeColor(c(0xFFFFFF)), circleStrokeWidth(3f)).apply { setFilter(eq(get("end"), literal("b"))) })

        val done = line("vela-route-done", "vela-route-done", c(0x64748B), 10f)
            .withProperties(lineOpacity(0.5f), lineWidth(routeWidth(10f)))
        // C3: diverged alternatives get a slightly wider casing and core, still thinner than the
        // selected route. Both layers share this source; the casing sits under the alt edge.
        src("vela-route-alt-diverged")
        val altDivergedEdge = line("vela-route-alt-diverged-edge", "vela-route-alt-diverged", c(0x000000), 9.8f)
            .withProperties(lineWidth(routeWidth(9.8f)), lineOpacity(1f))
        val altDivergedLine = line("vela-route-alt-diverged-line", "vela-route-alt-diverged", c(0xFFFFFF), 7.2f)
            .withProperties(lineColor(toColor(get("color"))), lineWidth(routeWidth(7.2f)), lineOpacity(0.95f))
        // Routes you could take instead: violet or contrasting blue and thinner, so the picked
        // cyan one stands out. The casing is set per basemap in renderRoutes.
        val altEdge = line("vela-route-alt-edge", "vela-route-alt", c(0x334155), 9f)
            .withProperties(lineOpacity(0.9f), lineWidth(routeWidth(9f)))
        val altFill = line("vela-route-alt", "vela-route-alt", c(0x8391A5), 6f)
            .withProperties(lineWidth(routeWidth(6f)), lineColor(toColor(get("color"))))
        // The selected route is cyan; both themes keep a casing so the core stays legible.
        val edge = line("vela-route-edge", "vela-route", c(0x04262E), 12f)
            .withProperties(lineOpacity(0f), lineWidth(routeWidth(12f)))
        val fill = line("vela-route-line", "vela-route", c(MapLineStyle.activeColor(dark)), 10f)
            .withProperties(lineWidth(routeWidth(10f)))
        val chevrons = SymbolLayer("vela-route-chevrons", "vela-route").withProperties(
            symbolPlacement(Property.SYMBOL_PLACEMENT_LINE), symbolSpacing(70f), iconImage("route-chevron"),
            iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP), iconAllowOverlap(true), iconIgnorePlacement(true),
            iconKeepUpright(false), iconOpacity(0.55f), visibility(Property.NONE)).apply { minZoom = 13f }
        listOf(done, altDivergedEdge, altEdge, altDivergedLine, altFill, edge, fill, chevrons).forEach { insert(it) }

        src("vela-transit")
        val walk = line("vela-transit-walk", "vela-transit",
            c(TransitStyle.mapColor(null, TransitLeg.Vehicle.WALK, dark)), 4.5f)
            .withProperties(lineDasharray(arrayOf(0.2f, 2.0f)), lineWidth(routeWidth(4.5f)))
        walk.setFilter(eq(get("walk"), literal(1)))
        val approx = line("vela-transit-approx", "vela-transit", c(0x64748B), 4f)
            .withProperties(
                lineColor(toColor(get("color"))), lineOpacity(0.55f),
                lineDasharray(arrayOf(0.3f, 1.4f)), lineWidth(routeWidth(4f)),
            )
        approx.setFilter(eq(get("walk"), literal(2)))
        val rideEdge = line("vela-transit-edge", "vela-transit", c(0x1A1A1A, 0.55f), 10f)
        rideEdge.setFilter(eq(get("walk"), literal(0)))
        val ride = line("vela-transit-ride", "vela-transit", c(0x1F6FEB), 7f).withProperties(lineColor(toColor(get("color"))))
        ride.setFilter(eq(get("walk"), literal(0)))
        listOf(walk, approx, rideEdge, ride).forEach { insert(it) }
        // F2 exact departure: quiet pre-boarding context + emphasized onward path + chevrons.
        src("vela-transit-exact")
        val exactBeforeEdge = line("vela-transit-exact-before-edge", "vela-transit-exact", c(0x1A1A1A, 0.35f), 6.5f)
            .withProperties(lineWidth(routeWidth(6.5f)), lineOpacity(0.5f))
        exactBeforeEdge.setFilter(eq(get("part"), literal("before")))
        val exactBefore = line("vela-transit-exact-before", "vela-transit-exact", c(0x64748B), 3.5f)
            .withProperties(lineWidth(routeWidth(3.5f)), lineOpacity(0.45f), lineColor(toColor(get("color"))))
        exactBefore.setFilter(eq(get("part"), literal("before")))
        val exactOnwardEdge = line("vela-transit-exact-onward-edge", "vela-transit-exact", c(0x1A1A1A, 0.55f), 11f)
            .withProperties(lineWidth(routeWidth(11f)))
        exactOnwardEdge.setFilter(eq(get("part"), literal("onward")))
        val exactOnward = line("vela-transit-exact-onward", "vela-transit-exact", c(0x1F6FEB), 8f)
            .withProperties(lineWidth(routeWidth(8f)), lineColor(toColor(get("color"))))
        exactOnward.setFilter(eq(get("part"), literal("onward")))
        val exactChevrons = SymbolLayer("vela-transit-exact-chevrons", "vela-transit-exact").withProperties(
            symbolPlacement(Property.SYMBOL_PLACEMENT_LINE), symbolSpacing(90f), iconImage("route-chevron"),
            iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP), iconAllowOverlap(true), iconIgnorePlacement(true),
            iconKeepUpright(false), iconOpacity(0.8f), visibility(Property.NONE)).apply { minZoom = 12f }
        exactChevrons.setFilter(eq(get("part"), literal("onward")))
        listOf(exactBeforeEdge, exactBefore, exactOnwardEdge, exactOnward, exactChevrons).forEach { insert(it) }
        // E1 contrast casing sits below every traffic core (inserted first) and above the
        // cyan base line, so live traffic always reads against a dark edge and never
        // under the base paint. Levels 1..4 come from the shared RouteTraffic palette.
        val trafficCasing = line("vela-route-traffic-casing", "vela-route-traffic", c(0x0B1526), 13f)
            .withProperties(lineWidth(routeWidth(13f)), lineOpacity(0.85f))
        insert(trafficCasing)
        for (level in 1..4) {
            val l = line("vela-route-traffic-$level", "vela-route-traffic", c(RouteTraffic.colorHex(level)), 10f)
                .withProperties(lineWidth(routeWidth(10f)))
            l.setFilter(eq(get("level"), literal(level)))
            insert(l)
        }

        // G16 GPX preview: dashed purple track segments (breaks preserved) + waypoint dots.
        src("vela-gpx")
        val gpxLine = line("vela-gpx-line", "vela-gpx", c(0x9333EA), 5f)
            .withProperties(lineDasharray(arrayOf(0.5f, 1.8f)), lineWidth(routeWidth(5f)), lineOpacity(0.95f))
        insert(gpxLine)
        src("vela-gpx-wpt")
        style.addLayer(CircleLayer("vela-gpx-wpt", "vela-gpx-wpt").withProperties(
            circleRadius(6f),
            circleColor(c(0x9333EA)),
            circleStrokeColor(c(0xFFFFFF)), circleStrokeWidth(2f),
        ))

        src("vela-rail")
        // The context network stays under the selected trip/route; the active line remains on top.
        fun insertBelowRoute(l: Layer) {
            val before = style.layers.firstOrNull { it.id == "vela-route-alt-edge" }?.id
            if (before != null) style.addLayerBelow(l, before) else insert(l)
        }
        // Stage A parity with Apple Maps: ONE background stroke per part, no casing (casing
        // stays reserved for the accepted ride/route). Width is the shared RouteLineScale curve
        // times each feature's policy base width ("wb"), so zoom never rebuilds the source and
        // city/street prominence matches the native host exactly. Colour is the policy's
        // legibility-floored provider/per-mode colour, resolved when features are set.
        val rail = line("vela-rail", "vela-rail", Color.GRAY, 2.2f).withProperties(
            lineColor(toColor(get("color"))),
            lineOpacity(get("alpha")),
            lineOffset(get("off")),
            lineWidth(Expression(listOf("*", routeWidth(1f).json, get("wb").json))),
        )
        rail.minZoom = 10f; rail.setProperties(visibility(Property.NONE)); insertBelowRoute(rail)
        // F3 treatments: metro casing + ferry water stroke under the core, same source.
        val railCase = line("vela-rail-case", "vela-rail", Color.GRAY, 3.4f).withProperties(
            lineColor(toColor(get("caseColor"))),
            lineOpacity(get("alpha")),
            lineOffset(get("off")),
            lineWidth(Expression(listOf("*", routeWidth(1f).json, get("wb2").json))),
        )
        railCase.setFilter(eq(get("cased"), literal(1)))
        railCase.minZoom = 10f; railCase.setProperties(visibility(Property.NONE))
        style.addLayerBelow(railCase, "vela-rail")
        val railWater = line("vela-rail-water", "vela-rail", Color.GRAY, 3f).withProperties(
            lineColor(toColor(get("caseColor"))),
            lineOpacity(get("alpha")),
            lineOffset(get("off")),
            lineDasharray(arrayOf(0.4f, 1.6f)),
            lineWidth(Expression(listOf("*", routeWidth(1f).json, get("wb2").json))),
        )
        railWater.setFilter(eq(get("water"), literal(1)))
        railWater.minZoom = 10f; railWater.setProperties(visibility(Property.NONE))
        style.addLayerBelow(railWater, "vela-rail")
        // F3 train paired-edge sleeper ties: dashed contrast stroke under the slate core,
        // distinct from walking dots and approximate dashes (both live on other layers).
        val railPaired = line("vela-rail-paired", "vela-rail", Color.GRAY, 3f).withProperties(
            lineColor(toColor(get("caseColor"))),
            lineOpacity(get("alpha")),
            lineOffset(get("off")),
            lineDasharray(arrayOf(0.3f, 1.4f)),
            lineWidth(Expression(listOf("*", routeWidth(1f).json, get("wb2").json))),
        )
        railPaired.setFilter(eq(get("paired"), literal(1)))
        railPaired.minZoom = 10f; railPaired.setProperties(visibility(Property.NONE))
        style.addLayerBelow(railPaired, "vela-rail")
        // Label tiers are data, zoom is an expression: tier-1 trunks read at city overview,
        // tier-2 joins at LINE_LABEL_ZOOM — identical selection to the Apple pin plan.
        val railLabels = SymbolLayer("vela-rail-labels", "vela-rail").withProperties(
            symbolPlacement(Property.SYMBOL_PLACEMENT_LINE_CENTER),
            textField(switchCase(
                eq(get("tier"), literal(1)), get("label"),
                eq(get("tier"), literal(2)), step(zoom(), literal(""), stop(TransitLayers.LINE_LABEL_ZOOM.toFloat(), get("label"))),
                literal(""),
            )),
            textFont(arrayOf("Noto Sans Bold")), textSize(interpolate(linear(), zoom(), stop(13.5, 10f), stop(16, 12f))),
            textColor(c(0xFFFFFF)), textHaloColor(c(0x0F172A)), textHaloWidth(1.5f),
            textOptional(true), textAllowOverlap(true), textIgnorePlacement(true),
        ).apply {
            minZoom = TransitLayers.TRUNK_LABEL_ZOOM.toFloat()
            setProperties(visibility(Property.NONE))
        }
        insertBelowRoute(railLabels)
        // City-overview station dots on their own lines (interchange/endpoint, route-owned).
        // The layer band is declarative; glyphs take over at STOP_MIN_ZOOM/LINE_OWNED gates.
        src("vela-transit-dots")
        val dots = CircleLayer("vela-transit-dots", "vela-transit-dots").withProperties(
            circleRadius(interpolate(linear(), zoom(), stop(TransitLayers.CITY_DOT_ZOOM.toFloat(), 3.2f), stop(TransitLayers.STOP_MIN_ZOOM.toFloat(), 4.2f))),
            circleColor(toColor(get("color"))),
            circleOpacity(0.96f),
            circleStrokeColor(c(0xFFFFFF)), circleStrokeWidth(1.3f),
        ).apply {
            minZoom = TransitLayers.CITY_DOT_ZOOM.toFloat()
            maxZoom = TransitLayers.STOP_MIN_ZOOM.toFloat()
            setProperties(visibility(Property.NONE))
        }
        insertBelowRoute(dots)

        src("vela-transit-stops")
        style.addLayer(SymbolLayer("vela-transit-stops", "vela-transit-stops").withProperties(
            iconImage(get("icon")), iconAllowOverlap(true),
            iconSize(interpolate(linear(), zoom(), stop(12.5, 0.62f), stop(15, 0.82f), stop(17, 1.0f))),
            textField(get("label")), textFont(arrayOf("Noto Sans Bold")), textSize(11f),
            textAnchor(Property.TEXT_ANCHOR_TOP), textOffset(arrayOf(0f, 0.8f)), textOptional(true),
            textColor(c(0xFFFFFF)), textHaloColor(c(0x0F172A)), textHaloWidth(1.5f),
            textAllowOverlap(true), textIgnorePlacement(true),
        ).apply { minZoom = TransitLayers.STOP_MIN_ZOOM.toFloat() })
        src("vela-transit-vehicles")
        style.addLayer(CircleLayer("vela-transit-vehicles", "vela-transit-vehicles").withProperties(
            circleRadius(interpolate(linear(), zoom(), stop(10, 3.5f), stop(14, 5f), stop(17, 7f))),
            circleColor(toColor(get("color"))),
            circleOpacity(0.92f),
            circleStrokeColor(c(0xFFFFFF)), circleStrokeWidth(1.5f),
        ).apply {
            minZoom = 10f
            setFilter(eq(get("stale"), literal(0)))
        })
        style.addLayer(CircleLayer("vela-transit-vehicles-stale", "vela-transit-vehicles").withProperties(
            // G: stale vehicles differ by SHAPE too — smaller, ring-dominant, no glyph icon.
            circleRadius(interpolate(linear(), zoom(), stop(10, 2.8f), stop(14, 4f), stop(17, 5.5f))),
            circleColor(c(0x94A3B8)),
            circleOpacity(0.35f),
            circleStrokeColor(c(0xFFFFFF)), circleStrokeWidth(2.4f),
        ).apply {
            minZoom = 10f
            setFilter(eq(get("stale"), literal(1)))
        })
        // G: the selected vehicle gets an outer ring (shape, not color alone) in both states.
        style.addLayer(CircleLayer("vela-transit-vehicles-selected", "vela-transit-vehicles").withProperties(
            circleRadius(interpolate(linear(), zoom(), stop(10, 6.5f), stop(14, 9f), stop(17, 12f))),
            circleColor(c(0x000000, 0f)),
            circleStrokeColor(c(0xFFFFFF)), circleStrokeWidth(3f),
        ).apply {
            minZoom = 10f
            setFilter(eq(get("selected"), literal(1)))
        })
        style.addLayer(SymbolLayer("vela-transit-vehicles-icons", "vela-transit-vehicles").withProperties(
            iconImage(get("icon")), iconAllowOverlap(true), iconIgnorePlacement(true),
            iconSize(interpolate(linear(), zoom(), stop(10, 0.34f), stop(14, 0.52f), stop(17, 0.74f))),
        ).apply {
            minZoom = 10f
            setFilter(eq(get("stale"), literal(0)))
        })

        src("vela-signals")
        // Rail symbols sit below road signals, so a level crossing never covers a traffic light.
        style.addLayer(SymbolLayer("vela-rail-signals", "vela-signals").withProperties(
            iconImage(get("icon")), iconAllowOverlap(true), iconAnchor(Property.ICON_ANCHOR_BOTTOM),
            iconSize(interpolate(linear(), zoom(), stop(14, 0.75f), stop(17, 1.0f)))).apply {
            // Rail guidance signals follow the guidance floor (wide follow framings),
            // not the stricter viewport MIN_ZOOM.
            minZoom = Signals.GUIDANCE_MIN_ZOOM.toFloat()
            setFilter(eq(get("group"), literal("rail")))
        })
        style.addLayer(SymbolLayer("vela-signals", "vela-signals").withProperties(
            iconImage(get("icon")), iconAllowOverlap(true), iconAnchor(Property.ICON_ANCHOR_BOTTOM),
            iconSize(interpolate(linear(), zoom(), stop(14, 0.75f), stop(17, 1.0f)))).apply {
            // Planning lights are selected from PLANNING_MIN_ZOOM; guidance selection itself
            // still gates at MIN_ZOOM, so the lower layer floor only lets planning paint.
            minZoom = Signals.PLANNING_MIN_ZOOM.toFloat()
            setFilter(eq(get("group"), literal("road")))
        })

        // Live camera photos, under the speed cameras: Windy webcams from zoom 6 (a region), road
        // cameras from zoom 9 (a city). Zoomed out over a busy city (central London) they join into
        // numbered blue bubbles, like the speed cameras (Matteo, 2026-11-13).
        grouped("vela-livecams")
        style.addLayer(SymbolLayer("vela-livecams", "vela-livecams").withProperties(
            iconImage(get("icon")), iconAllowOverlap(false), iconPadding(2f),
            iconSize(interpolate(linear(), zoom(), stop(6, 0.6f), stop(9, 0.7f), stop(13, 0.9f), stop(16, 1.05f))))
            .apply { minZoom = LiveCams.WEBCAM_MIN_ZOOM.toFloat(); setFilter(not(has("point_count"))) })
        groupBubbles(style, "vela-livecams", 0x3B82F6, LiveCams.WEBCAM_MIN_ZOOM.toFloat())

        // Zoomed out over a busy city, cameras close together join into one bubble with a number.
        grouped("vela-cameras")
        val big = eq(get("big"), literal(1))
        style.addLayer(SymbolLayer("vela-cameras", "vela-cameras").withProperties(
            iconImage(get("icon")), iconAllowOverlap(true),
            iconSize(interpolate(linear(), zoom(),
                stop(11, switchCase(big, literal(1.0), literal(0.7))),
                stop(14, switchCase(big, literal(1.33), literal(0.92))),
                stop(17, switchCase(big, literal(1.65), literal(1.15))))),
            // While driving, cameras off your route fade back (see renderCameras).
            iconOpacity(coalesce(get("op"), literal(1.0)))).apply { minZoom = 11f; setFilter(not(has("point_count"))) })
        groupBubbles(style, "vela-cameras", 0xFF8A00)

        src("vela-waze-heat")
        val heat = HeatmapLayer("vela-waze-heat", "vela-waze-heat").withProperties(visibility(Property.NONE))
        style.getLayer("vela-route-alt-edge")?.let { style.addLayerBelow(heat, "vela-route-alt-edge") } ?: insert(heat)
        // Highway Radar's police heat map: tiles the map asks Kite for, coloured on the phone (see HighwayHeat).
        style.addSource(RasterSource("hr-heat", HighwayHeat.TILES, HighwayHeat.MAX_ZOOM, minZoom = HighwayHeat.MIN_ZOOM))
        style.addLayerBelow(RasterLayer("hr-heat", "hr-heat").withProperties(
            rasterOpacity(interpolate(linear(), zoom(), stop(10, 0.9f), stop(13, 0.8f), stop(16, 0.6f))),
            rasterFadeDuration(0f), visibility(Property.NONE)), "vela-waze-heat")
        src("vela-waze")
        style.addLayer(SymbolLayer("vela-waze", "vela-waze").withProperties(
            iconImage(get("icon")), iconAllowOverlap(true),
            iconSize(interpolate(linear(), zoom(), stop(11, 0.62f), stop(15, 0.95f))),
            iconOpacity(get("op"))).apply { minZoom = 11f })
        // Every other report (closures, hazards, jams) joins into numbered bubbles when zoomed
        // out, so a busy city stays readable. Police and crashes above always stay on their own.
        grouped("vela-waze-group")
        style.addLayerBelow(SymbolLayer("vela-waze-group", "vela-waze-group").withProperties(
            iconImage(get("icon")), iconAllowOverlap(true),
            iconSize(interpolate(linear(), zoom(), stop(11, 0.62f), stop(15, 0.95f))),
            iconOpacity(get("op"))).apply { minZoom = 11f; setFilter(not(has("point_count"))) }, "vela-waze")
        groupBubbles(style, "vela-waze-group", 0xEF4444)

        src("vela-mine")
        style.addLayer(SymbolLayer("vela-mine", "vela-mine").withProperties(
            iconImage(get("icon")), iconAllowOverlap(true), textField(get("label")), textFont(arrayOf("Noto Sans Bold")),
            textSize(11f), textAnchor(Property.TEXT_ANCHOR_TOP), textOffset(arrayOf(0f, 1.1f)), textOptional(true),
            textMaxWidth(8f),
            iconSize(interpolate(linear(), zoom(),
                stop(5, switchCase(eq(get("far"), literal(1)), literal(0.62f), literal(0.9f))),
                stop(11, switchCase(eq(get("far"), literal(1)), literal(0.78f), literal(0.95f))),
                stop(15, literal(1.0f)))))
            .apply { minZoom = 5f })

        src("vela-results")
        // Pins that would land on top of each other aren't piled up: the best-ranked one shows, and the
        // rest come out as you zoom in (the list has them all). With a place picked, the others fade back.
        style.addLayer(SymbolLayer("vela-results", "vela-results").withProperties(
            iconImage(get("icon")), iconAllowOverlap(false), textField(get("label")), textFont(arrayOf("Noto Sans Bold")),
            textSize(12f), textAnchor(Property.TEXT_ANCHOR_LEFT), textOffset(arrayOf(1.4f, 0f)), textOptional(true),
            textMaxWidth(8f), textJustify(Property.TEXT_JUSTIFY_LEFT), symbolSortKey(get("rank")),
            iconOpacity(get("op")), textOpacity(get("op"))))

        src("vela-selected")
        style.addLayer(SymbolLayer("vela-selected", "vela-selected").withProperties(
            iconImage(get("icon")), iconAnchor(get("anchor")), iconAllowOverlap(true), textAllowOverlap(false),
            textField(get("label")), textFont(arrayOf("Noto Sans Bold")), textSize(13f), textAnchor(Property.TEXT_ANCHOR_TOP),
            textOffset(arrayOf(0f, 0.4f)), textOptional(true)))

        src("vela-route-bubbles")
        for (selected in listOf(false, true)) {
            val b = SymbolLayer("vela-route-bubble-${if (selected) 1 else 0}", "vela-route-bubbles").withProperties(
                iconImage(if (selected) "bubble-sel" else "bubble-alt"), iconTextFit(Property.ICON_TEXT_FIT_BOTH),
                iconTextFitPadding(arrayOf(6f, 12f, 6f, 12f)), textField(get("label")), textFont(arrayOf("Noto Sans Bold")),
                textSize(if (selected) 16f else 14f), textColor(if (selected) c(0xFFFFFF) else c(0xE2E8F0)), iconAllowOverlap(true), textAllowOverlap(true))
            b.setFilter(eq(get("sel"), literal(if (selected) 1 else 0)))
            style.addLayer(b)
        }

        // Stage I CP2: fuel-price bubbles from the same FuelMapLabelPlanner as Apple Maps.
        src("vela-fuel-bubbles")
        for (selected in listOf(false, true)) {
            val b = SymbolLayer("vela-fuel-bubble-${if (selected) 1 else 0}", "vela-fuel-bubbles").withProperties(
                iconImage(if (selected) "bubble-sel" else "bubble-alt"), iconTextFit(Property.ICON_TEXT_FIT_BOTH),
                iconTextFitPadding(arrayOf(6f, 12f, 6f, 12f)), textField(get("label")), textFont(arrayOf("Noto Sans Bold")),
                textSize(if (selected) 15f else 13f), textColor(if (selected) c(0xFFFFFF) else c(0xE2E8F0)), iconAllowOverlap(true), textAllowOverlap(true))
            b.setFilter(eq(get("sel"), literal(if (selected) 1 else 0)))
            style.addLayer(b)
        }

        src("vela-turn-arrow")
        val shaft = eq(get("part"), literal("shaft"))
        val arrowShadow = line("vela-turn-arrow-shadow", "vela-turn-arrow", Color.BLACK, 22f).withProperties(
            lineOpacity(0.35f), lineBlur(4f), lineTranslate(arrayOf(0f, 2f)))
        arrowShadow.setFilter(shaft)
        // A big white arrow with an Aurora blue edge so it's clear at a glance.
        val arrowEdge = line("vela-turn-arrow-edge", "vela-turn-arrow", c(0x0055FF), 23f); arrowEdge.setFilter(shaft)
        val arrowLine = line("vela-turn-arrow", "vela-turn-arrow", Color.WHITE, 15f); arrowLine.setFilter(shaft)
        // The head has a source of its own, updated only when the turn changes: the map fades a symbol
        // in afresh each time its source changes, which would keep the head see-through.
        src("vela-turn-head")
        val head = SymbolLayer("vela-turn-arrow-head", "vela-turn-head").withProperties(
            iconImage("turn-head"), iconRotate(get("bearing")), iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            iconAllowOverlap(true), iconIgnorePlacement(true))
        listOf(arrowShadow, arrowEdge, arrowLine, head).forEach { style.addLayer(it) }

        // The name of the road you're about to turn onto, lit up in a teal pill on the road itself.
        // Its own source, updated only when the turn changes, like the head.
        src("vela-next-road")
        style.addLayer(SymbolLayer("vela-next-road", "vela-next-road").withProperties(
            iconImage("road-pill"), iconTextFit(Property.ICON_TEXT_FIT_BOTH), iconTextFitPadding(arrayOf(5f, 11f, 5f, 11f)),
            textField(get("label")), textFont(arrayOf("Noto Sans Bold")), textSize(16f), textColor(c(0xFFFFFF)),
            textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT), iconAllowOverlap(true), textAllowOverlap(true)))

        // The road you're on, written on the road just ahead of the car like a painted marking
        // (Matteo's pick over a box on the screen). Lies flat and follows the road's bends.
        // The map's own named roads, drawn too faintly to see: read back in the driving view with no
        // route, so the name follows the road you're on round its bends.
        if (style.hasSource("openmaptiles")) {
            style.addLayer(LineLayer("vela-road-query", "openmaptiles").apply {
                sourceLayer = "transportation_name"
                // Not quite 0: a layer that draws nothing at all can't be asked what's under it.
                setProperties(lineOpacity(0.01f), lineWidth(3f))
            })
        }
        src("vela-road-name")
        style.addLayer(SymbolLayer("vela-road-name", "vela-road-name").withProperties(
            textField(get("label")), symbolPlacement(Property.SYMBOL_PLACEMENT_LINE_CENTER),
            textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_MAP), textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_MAP),
            textKeepUpright(true), textFont(arrayOf("Noto Sans Bold")),
            textSize(interpolate(linear(), zoom(), stop(13, 15f), stop(15, 18f), stop(17, 22f), stop(18, 26f))),
            textLetterSpacing(0.08f), textTransform(Property.TEXT_TRANSFORM_UPPERCASE), textColor(c(0x0E3B36)),
            textHaloColor("rgba(255,255,255,0.95)"), textHaloWidth(2f), textAllowOverlap(true), textIgnorePlacement(true)))

        // Your blue dot off a route: how sure the GPS is as a soft ring, then the dot, with a pointer
        // the way you're going once you're moving.
        src("vela-me")
        val meRadius = Expression(listOf("interpolate", listOf("exponential", 2), listOf("zoom"),
            0, listOf("get", "r0"), 22, listOf("*", listOf("get", "r0"), 4_194_304)))
        style.addLayer(SymbolLayer("vela-me-cone", "vela-me").withProperties(
            iconImage("me-cone"), iconRotate(get("cone")), iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP), iconOpacity(get("coneOp")),
            iconAllowOverlap(true), iconIgnorePlacement(true)
        ).apply { setFilter(has("cone")) })
        style.addLayer(CircleLayer("vela-me-accuracy", "vela-me").withProperties(
            circleColor(c(0x0055FF)), circleOpacity(0.15f), circleRadius(meRadius)
        ).apply { setFilter(eq(get("stale"), literal(0))) })
        style.addLayer(CircleLayer("vela-me-stale-accuracy", "vela-me").withProperties(
            circleColor(c(0x64748B)), circleOpacity(0.08f), circleRadius(meRadius)
        ).apply { setFilter(eq(get("stale"), literal(1))) })
        style.addLayer(SymbolLayer("vela-me-heading", "vela-me").withProperties(
            iconImage("me-heading"), iconRotate(get("bearing")), iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP), iconAllowOverlap(true), iconIgnorePlacement(true)
        ).apply { setFilter(has("bearing")) })
        style.addLayer(SymbolLayer("vela-me", "vela-me").withProperties(
            iconImage("me-dot"), iconAllowOverlap(true), iconIgnorePlacement(true)
        ).apply { setFilter(eq(get("stale"), literal(0))) })
        // Last known is a real position, just not "here now": a dimmed dot, never a live puck.
        style.addLayer(SymbolLayer("vela-me-stale", "vela-me").withProperties(
            iconImage("me-dot"), iconOpacity(0.42f), iconAllowOverlap(true), iconIgnorePlacement(true)
        ).apply { setFilter(eq(get("stale"), literal(1))) })

        src(NavGlide.PUCK)
        style.addLayer(SymbolLayer(NavGlide.PUCK, NavGlide.PUCK).withProperties(
            iconImage("puck"), iconRotate(get("bearing")), iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP), iconAllowOverlap(true), iconIgnorePlacement(false)))
    }

    // Render

    /** The road a turn goes onto, for the pill on the map: "Stoneham Way" from "Turn left onto Stoneham Way". */
    private fun nextRoadName(m: Maneuver): String? {
        val text = SpokenText.forScreen(m.instruction)
        val at = text.lastIndexOf(" onto ")
        val road = m.road
        val name = when {
            at >= 0 -> text.substring(at + 6)
            !road.isNullOrEmpty() && text.contains(road) -> SpokenText.forScreen(road)
            else -> null
        }?.trim()?.trimEnd('.')?.trim()
        return name?.takeIf { it.isNotEmpty() && it.length <= 40 }
    }

    private fun setShape(style: Style, id: String, features: List<Feature>) {
        (style.getSource(id) as? GeoJsonSource)?.setGeoJson(features)
    }

    private fun point(p: LatLng, props: Map<String, Any?> = emptyMap()) = Feature.point(p, props)

    fun polyline(pts: List<LatLng>, props: Map<String, Any?> = emptyMap()) = Feature.line(pts, props)

    private fun visible(style: Style, id: String, on: Boolean) {
        style.getLayer(id)?.setProperties(visibility(if (on) Property.VISIBLE else Property.NONE))
    }

    fun render() {
        val m = map ?: return
        val style = style ?: return
        if (!styleReady) return
        val started = now()
        PerformanceProfiler.recordMapRenderPass()
        renderPasses++
        val s = model.settings
        val navigating = model.nav != null
        // H3: a marker-style change redraws the registered bitmaps immediately on MapLibre.
        val markerStyleKey = "${s.locationMarkerStyle.key}:$dark:${s.satellite}"
        if (markerStyleKey != lastMarkerStyleKey) {
            lastMarkerStyleKey = markerStyleKey
            MapIcons.swapLocationMarker(style, dark, s.locationMarkerStyle, s.satellite)
            lastMeKey = ""
            lastPuckKey = ""
        }
        // The driving view with no route gets the driving map too, without the route line.
        val driving = navigating || model.cruise != null
        LocationService.last?.let { pushFix(it) } ?: run { if (lastMeKey != "") { lastMeKey = ""; setShape(style, "vela-me", emptyList()) } }
        // Not before the welcome screen's choice: "Open data only" means nothing ever went to Google.
        visible(style, "vela-traffic", s.traffic && !navigating && !s.noGoogle && s.welcomed)
        // Choosing a route: the green traffic on every road is faded, so it isn't mistaken for a route.
        val choosing = model.directions != null
        if (choosing != trafficDimmed) {
            trafficDimmed = choosing
            style.getLayer("vela-traffic")?.setProperties(rasterOpacity(if (choosing) 0.25f else 0.6f))
        }
        // The Surveillance layer just switched on: fetch it now, not at the next pan (only on the
        // switch, so a failed fetch keeps its 30-second pause).
        if (s.surveillanceCameras && !surveillanceWasOn) loadSurveillance(m)
        surveillanceWasOn = s.surveillanceCameras
        visible(style, "vela-sat", s.satellite)
        visible(style, "vela-terrain", s.terrain && !s.satellite)
        val transitContext = !navigating || model.transitJourney != null
        for (id in listOf("vela-rail", "vela-rail-case", "vela-rail-water", "vela-rail-paired", "vela-rail-labels", "vela-transit-dots")) visible(style, id, s.transitLines && transitContext)
        val lineStopsOn = TransitLayers.lineOwnedStopsAllowed(
            m.cameraPosition.zoom, s.transitLines, s.transitStops, s.transitFilterModes,
        ) && transitContext
        visible(style, "vela-transit-stops", (s.transitStops || lineStopsOn) && transitContext)
        val vehiclesOn = (s.transitVehicles || model.transitJourney != null) && transitContext
        visible(style, "vela-transit-vehicles", vehiclesOn)
        visible(style, "vela-transit-vehicles-stale", vehiclesOn)
        visible(style, "vela-transit-vehicles-selected", vehiclesOn)
        visible(style, "vela-transit-vehicles-icons", vehiclesOn)
        if (styledDriving != driving) {
            MapStyler.drive(style, driving)
            styledDriving = driving
            style.getLayer("vela-route-line")?.setProperties(lineWidth(routeWidth(if (navigating) 12f else 10f)))
            style.getLayer("vela-route-edge")?.setProperties(lineWidth(routeWidth(12f)))
        }
        for (id in listOf("building", "building-3d")) visible(style, id, !s.satellite && !driving)
        renderResults(style)
        renderRoutes(style)
        renderRouteLabels(style)
        renderFuelLabels(style)
        renderPuck(style)
        renderCameras(style)
        renderLiveCams(m, style)
        renderTransitLines(style)
        renderGpx(style)
        renderTransitDots(style)
        renderTransitStops(style)
        renderTransitVehicles(style)
        renderSignals(style)
        renderMeasure(style)
        renderRoadName(style)
        renderWaze(style)
        updateHeat()
        renderMine(style)
        loadRail(m)
        loadTransitLineStops(m)
        loadTransitStops(m)
        loadTransitVehicles(m)
        lastRenderMillis = now() - started
        PerformanceProfiler.recordTickMs(lastRenderMillis.toDouble())
        if (isDebugBuild && renderPasses % 30 == 0) {
            klog("KiteRender", "passes=$renderPasses last=${lastRenderMillis}ms " +
                "mode=${model.tab} layers=${model.showLayers} nav=${model.nav != null}")
        }
    }

    /**
     * The road's name on the road ahead: 40 to 220 m along the route while navigating (left off
     * when the next turn is close, where the turn arrow and the new road's name need the room),
     * or straight ahead along your heading in the driving view with no route.
     */
    private fun renderRoadName(style: Style) {
        var line: List<LatLng> = emptyList()
        var name: String? = null
        var asked = false
        val n = model.nav
        val c = model.cruise
        if (n != null) {
            val p = n.progress
            val road = n.currentRoad
            val next = n.nextManeuver
            if (n.following && !n.arrived && p != null && road != null &&
                (next == null || next.alongMeters - p.alongMeters > 260 || next.type == ManeuverType.STRAIGHT)) {
                val cum = Geo.cumulative(n.route.polyline)
                val total = cum.last()
                val a = p.alongMeters + 40; val b = minOf(p.alongMeters + 220, total)
                if (b - a > 80) { line = Geo.slice(n.route.polyline, a, b, cum); name = road }
            }
        } else if (c != null && model.browseFollowing) {
            val f = c.fix
            val road = c.road ?: c.ref
            val m = map
            if (f != null && f.courseKnown && f.speed > 2 && road != null && m != null) {
                // Along the map's own line for the road you're on, so it stays on the road round a bend;
                // nothing when the map doesn't have it here (never floating off over a field).
                val pt = m.toScreenLocation(f.coord)
                if (pt != null) {
                    asked = true
                    if (roadQuery?.isActive != true) roadQuery = scope.launch {
                        val found = m.queryRenderedFeatures(pt.x - 300, pt.y - 450, pt.x + 300, pt.y + 250, "vela-road-query")
                        val lines = found.filter { (c.road != null && it.string("name") == c.road) || (c.ref != null && it.string("ref") == c.ref) }
                            .flatMap { it.lines }
                        roadQuery = null
                        val path = RoadAhead.path(lines, f.coord, f.course)
                        showRoadName(style, if (path != null) road else null, path ?: emptyList())
                    }
                }
            }
        }
        if (asked) return
        showRoadName(style, name, line)
    }

    private fun showRoadName(style: Style, name: String?, line: List<LatLng>) {
        val key = (name ?: "") + (line.firstOrNull()?.let { "${(it.lat * 20_000).toInt()},${(it.lng * 20_000).toInt()}" } ?: "")
        if (key == lastRoadNameKey) return
        lastRoadNameKey = key
        setShape(style, "vela-road-name", if (name != null && line.size >= 2) listOf(polyline(line, mapOf("label" to name))) else emptyList())
    }

    private fun renderMine(style: Style) {
        val s = model.settings
        val hidden = model.nav != null || model.directions != null
        val selected = model.selected
        val m = map
        val bounds = m?.visibleBounds?.let { PinBounds(it.latitudeNorth, it.longitudeEast, it.latitudeSouth, it.longitudeWest) }
        val zoom = m?.cameraPosition?.zoom ?: 0.0
        val far = zoom < 11.0
        val all = SavedPins.collect(s.home, s.work, s.parking, s.saved, selected)
        val shown = if (hidden) emptyList() else SavedPins.visible(all, bounds)
        // The label too, so a renamed place shows its new name.
        val key = shown.joinToString(",") { it.place.id + it.kind + it.label } + "|" + (selected?.id ?: "") + "|" + far
        if (key == lastMineKey) { PerformanceProfiler.recordOverlaySkippedNoOp(); return }
        lastMineKey = key
        PerformanceProfiler.recordOverlayUpdate()
        setShape(style, "vela-mine", shown.map { pin ->
            point(pin.place.location, mapOf(
                "id" to pin.place.id,
                "icon" to pin.kind,
                "label" to if (far) "" else pin.label,
                "far" to if (far) 1 else 0,
            ))
        })
    }

    /** Two distinct map touches held still: project both in the live renderer, never via GPS. */
    fun measureScreenPoints(ax: Float, ay: Float, bx: Float, by: Float, density: Float) {
        if (model.nav != null || model.directions != null || density <= 0f) return
        val m = map ?: return
        val a = m.fromScreenLocation(ScreenPoint(ax / density, ay / density)) ?: return
        val b = m.fromScreenLocation(ScreenPoint(bx / density, by / density)) ?: return
        if (a.distanceTo(b) < 1.0) return
        model.measure = MapMeasure(a, b)
    }

    /**
     * Cameras for the native Apple renderer: exactly the merged OSM + Waze set MapLibre draws,
     * filtered by the same two layer switches. One store, one viewport, one Overpass request.
     */
    fun cameraItems(): List<RoadCamera> {
        val s = model.settings
        if (!(s.speedCameras || s.plateCameras)) return emptyList()
        val mapped = cameras.values.filter { if (it.kind == RoadCamera.Kind.SPEED) s.speedCameras else s.plateCameras }
        return if (s.speedCameras && s.wazeOn) WazeCameras.merge(mapped, WazeCameras.shared.known()) else mapped
    }

    /** Viewport Waze alerts the Apple renderer should show while browsing, from the same fetch. */
    fun browseAlerts(): List<WazeAlert> = wazeAlerts

    private fun renderCameras(style: Style) {
        val s = model.settings
        val line = model.nav?.route?.polyline ?: model.directions?.route?.polyline ?: emptyList()
        val waze = s.speedCameras && s.wazeOn
        val hidden = model.searchActive
        // While driving, only what's on your way stands out: everything off the route fades back.
        val driving = model.nav?.route?.mode == TravelMode.DRIVE
        val key = "${s.speedCameras}${s.plateCameras}${s.surveillanceCameras}${surveillance.size}${cameras.size}${cameraVersion}${line.size}${line.firstOrNull()?.lat ?: 0}$waze${WazeCameras.shared.version}$driving$hidden"
        if (key == lastCameraKey) { PerformanceProfiler.recordOverlaySkippedNoOp(); return }
        lastCameraKey = key
        PerformanceProfiler.recordOverlayUpdate()
        if (hidden) { setShape(style, "vela-cameras", emptyList()); return }
        val mapped = cameras.values.filter { if (it.kind == RoadCamera.Kind.SPEED) s.speedCameras else s.plateCameras }
        // Waze's speed cameras join OpenStreetMap's; one both maps hold shows once.
        val shown = if (waze) WazeCameras.merge(mapped, WazeCameras.shared.known()) else mapped
        val cum = if (line.size >= 2) Geo.cumulative(line) else null
        val features = shown.map { cam ->
            val onRoute = cum != null && Geo.project(cam.location, line, cum).offset < 40
            point(cam.location, mapOf("icon" to if (cam.kind == RoadCamera.Kind.SPEED) "cam-speed" else "cam-plate",
                "big" to if (onRoute) 1 else 0,
                "op" to if (!cam.active) 0.35 else if (driving && !onRoute) OFF_ROUTE_OPACITY else 1.0,
                "surveillanceId" to if (cam.kind == RoadCamera.Kind.PLATE) cam.id.toString() else ""))
        }.toMutableList()
        if (s.surveillanceCameras) {
            for (camera in surveillance.values) {
                if (camera.isALPR && s.plateCameras && cameras[camera.id] != null) continue
                features.add(point(camera.location, mapOf("icon" to if (camera.isALPR) "cam-plate" else "cam-surveillance", "big" to 0,
                    "op" to if (driving) OFF_ROUTE_OPACITY else 1.0, "surveillanceId" to camera.id.toString())))
            }
        }
        setShape(style, "vela-cameras", features)
    }

    private fun renderMeasure(style: Style) {
        val m = model.measure
        val first = model.measureFirst
        val key = m?.id ?: first?.let { "a:${it.lat},${it.lng}" } ?: ""
        if (key == lastMeasureKey) return
        lastMeasureKey = key
        if ((m == null && first == null) || model.nav != null || model.directions != null) {
            setShape(style, "vela-measure", emptyList())
            return
        }
        setShape(style, "vela-measure", if (m != null) {
            // Multi-point path (B8): full polyline, A/B end circles (intermediates ride the line).
            listOf(polyline(m.points), point(m.a, mapOf("end" to "a")), point(m.b, mapOf("end" to "b")))
        } else listOf(point(first!!, mapOf("end" to "a"))))
    }

    /** G16: GPX preview segments drawn as-is (never joined across segment breaks). */
    private fun renderGpx(style: Style) {
        val doc = model.gpxPreview
        val key = doc?.let { "${it.name}:${it.segmentCount}:${it.drawableSegments.size}:${it.pointCount}" } ?: ""
        if (key == lastGpxKey) { PerformanceProfiler.recordOverlaySkippedNoOp(); return }
        lastGpxKey = key
        PerformanceProfiler.recordOverlayUpdate()
        setShape(style, "vela-gpx", doc?.drawableSegments.orEmpty()
            .filter { it.size >= 2 }
            .map { segment -> polyline(segment.map { it.point }) })
        setShape(style, "vela-gpx-wpt", doc?.waypoints.orEmpty().map { point(it.point) })
    }

    private var lastGpxKey = ""

    private fun renderTransitLines(style: Style) {
        val s = model.settings
        val lines = transitLineItems()
        val filter = s.transitFilterModes.map { it.key }.sorted().joinToString(",")
        val shown = lines.joinToString("|") { line -> TransitLayers.lineKey(line) + ":" + line.parts.size }
        // F3: palette/theme/satellite/zoom-band/focus/suppression invalidate immediately;
        // GPS ticks and same-band pans over the same settled lines keep the identical key.
        val zoom = model.map?.cameraPosition?.zoom ?: 14.0
        val cameraLat = model.map?.cameraPosition?.target?.lat ?: 50.0
        val plannerKey = TransitCorridorPlanner.cacheKey(
            lines, s.transitLineColorMode, dark, s.satellite, zoom,
            focusedLineKey = model.transitFocusedLineKey,
            suppressed = model.transitLine != null,
        )
        // MapLibre line-offset is screen-space; clamp it proportionally to zoom/latitude to the
        // same <=4.5 m carriageway bound as Apple. Quantized offset bucket invalidates the
        // cached geometry when that bound changes materially, not on every GPS tick.
        val offsetZoomBucket = kotlin.math.round(zoom * 4.0) / 4.0
        val offsetBucket = fmt(
            "%.2f",
            TransitCorridorPlanner.mapLibreOffsetPoints(
                TransitCorridorPlanner.MAX_BAND_OFFSET_PT, offsetZoomBucket, cameraLat,
            ),
        )
        val key = "${s.transitLines}:$filter:${transitLinesVersion}:$shown:$dark:$plannerKey:$offsetBucket"
        if (key == lastTransitLineKey) return
        lastTransitLineKey = key
        // One label plan (at street zoom, where every tier is known) drives the tier property;
        // the layer expression decides per-zoom visibility. A shared corridor's label joins its
        // real names (max three) on its longest part instead of hiding all but the first.
        val plan = TransitLayers.lineLabelPlan(lines, TransitLayers.LINE_LABEL_ZOOM)
        val tierByLine = mutableMapOf<String, Pair<Int, String>>()
        for (label in plan) {
            val keyOfLine = TransitLayers.lineKey(label.line)
            val existing = tierByLine[keyOfLine]
            val joined = if (existing == null) label.name else "${existing.second} · ${label.name}"
            tierByLine[keyOfLine] = label.tier to joined
        }
        val features = mutableListOf<Feature>()
        val badgeKeys = TransitCorridorPlanner.visibleBadgeKeys(lines, zoom)
        val street = TransitLayers.bandFor(zoom) == TransitZoomBand.STREET
        val labelledLines = mutableSetOf<String>()
        for (band in TransitCorridorPlanner.bandsFor(lines, zoom, s.transitFilterModes)) {
            val line = band.line
            val lineKey = TransitLayers.lineKey(line)
            val overview = TransitStyle.overviewLineStyle(
                line, s.transitLineColorMode, dark, s.satellite, modeOverride = band.mode,
            )
            val focused = model.transitFocusedLineKey != null && lineKey == model.transitFocusedLineKey
            val alpha = when {
                model.transitFocusedLineKey == null -> overview.alpha
                focused -> 1.0
                else -> 0.22
            }
            val coreWidth = if (focused) overview.width * 1.4 else overview.width
            val compositeCasing = !street && TransitLayers.modesOf(line).size > 1
            val lineParts = TransitLayers.parts(line)
            val longest = lineParts.indices.maxByOrNull { Geo.length(lineParts[it]) } ?: -1
            val firstBand = labelledLines.add(lineKey)
            val badgeTier = if (firstBand && lineKey in badgeKeys) tierByLine[lineKey] else null
            val (tier, label) = badgeTier ?: (0 to "")
            for ((index, part) in lineParts.withIndex()) {
                features += polyline(part, mapOf(
                    "id" to TransitLayers.partKey(line, index, part) + "#" + (band.mode?.key ?: "line"),
                    "color" to hex(overview.color),
                    "wb" to coreWidth,
                    "wb2" to coreWidth + 2.2,
                    "off" to TransitCorridorPlanner.mapLibreOffsetPoints(
                        band.offsetPt, zoom, part.firstOrNull()?.lat ?: cameraLat,
                    ),
                    "alpha" to alpha,
                    "cased" to if (overview.casing || overview.waterRoute || compositeCasing || focused) 1 else 0,
                    "caseColor" to hex(overview.casingColor),
                    "water" to if (overview.waterRoute) 1 else 0,
                    "paired" to if (overview.pairedEdge) 1 else 0,
                    "trunk" to if (TransitLayers.isTrunk(line)) 1 else 0,
                    "tier" to if (index == longest) tier else 0,
                    "label" to if (index == longest) label else "",
                    "names" to line.names.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(3).joinToString(" · "),
                    "routes" to line.routeIds.joinToString("+"),
                    "modes" to TransitLayers.lineModesLabel(line),
                ))
            }
        }
        setShape(style, "vela-rail", features)
    }

    /** City-band dots from route-owned stops; the layer's min/max zoom shows them, glyphs replace them. */
    private fun renderTransitDots(style: Style) {
        val s = model.settings
        val items = if (s.transitLines) lineDotItems() else emptyList()
        val linesByKey = transitLineItems().associateBy { TransitLayers.lineKey(it) }
        val key = "${s.transitLines}:${transitLinesVersion}:${transitLineStopsVersion}:$dark:" +
            items.joinToString(",") { it.pinId }
        if (key == lastTransitDotKey) return
        lastTransitDotKey = key
        setShape(style, "vela-transit-dots", items.map { marker ->
            val color = marker.primaryLineKey?.let { linesByKey[it] }
                ?.let { TransitStyle.mapLineColor(it, dark) }
                ?: TransitLayers.stopGlyph(marker.stop.modes).color
            point(marker.stop.location, mapOf(
                "id" to marker.pinId,
                "color" to hex(color),
                "label" to marker.stop.name,
            ))
        })
    }

    private fun renderTransitStops(style: Style) {
        val s = model.settings
        val zoom = map?.cameraPosition?.zoom ?: 0.0
        // Inspecting a run shows exactly that run's stops in the selected shape; no other layer
        // stop may compete with it, even with Lines and Stops both enabled.
        val standalone = if (s.transitStops && model.transitLine == null) {
            visibleTransitStops(TransitLayers.stopLimitForZoom(zoom))
        } else emptyList()
        val owned = if (s.transitStops || model.transitLine != null) emptyList() else lineOwnedStopItems()
        val shown = TransitLayers.dedupeStops(standalone + owned, map?.cameraPosition?.target)
        val filter = s.transitStopModes.map { it.key }.sorted().joinToString(",")
        val labels = TransitLayers.stopLabelLimitForZoom(zoom)
        val shownIds = shown.joinToString(",") { stop -> stop.pinId + ":" + TransitLayers.stopGlyph(stop.modes).key }
        val key = "${s.transitStops}:$filter:${transitStopsVersion}:${transitLineStopsVersion}:$shownIds:$labels"
        if (key == lastTransitStopKey) return
        lastTransitStopKey = key
        setShape(style, "vela-transit-stops", shown.mapIndexed { index, stop ->
            val glyph = TransitLayers.stopGlyph(stop.modes)
            val modes = TransitLayers.stopModesLabel(stop.modes)
            // A multi-mode parent explicitly names its modes on the capped label; single-mode
            // stops keep the compact name, with the glyph carrying the mode.
            val label = when {
                index >= labels -> ""
                glyph == TransitStopGlyph.MIXED -> "${stop.name} · $modes"
                else -> stop.name
            }
            point(stop.location, mapOf(
                "id" to stop.pinId,
                "label" to label,
                "icon" to glyph.key,
                "modes" to modes,
            ))
        })
    }

    private fun renderTransitVehicles(style: Style) {
        val s = model.settings
        // Inspecting a run keeps only that run's own fresh vehicle; an active ride still draws its
        // one matching vehicle with the layer off.
        val inspected = model.transitLine
        val shown = when {
            inspected != null -> listOfNotNull(
                matchingVehicleFor(inspected.tripId, inspected.serviceDate)?.takeIf { it.isLive }
                    // C1: the vehicle that opened this run stays marked (and live) even when
                    // its trip/service-date pair is incomplete for matchingVehicleFor.
                    ?: inspected.vehicleRun?.let { ctx ->
                        transitVehicles.firstOrNull { it.id == ctx.vehicleId }?.takeIf { it.isLive }
                    },
            )
            s.transitVehicles -> transitVehicleItems()
            else -> listOfNotNull(model.transitLiveVehicle?.takeIf { it.isLive })
        }
        val filter = s.transitFilterModes.map { it.key }.sorted().joinToString(",")
        val vehicleFilter = s.transitVehicleModes.map { it.key }.sorted().joinToString(",")
        val key = "${s.transitVehicles}:$filter:$vehicleFilter:${transitVehicleVersion}:${shown.size}:" +
            "${model.transitLiveVehicle?.id ?: ""}:${model.transitLine?.tripId ?: ""}:$dark"
        if (key == lastTransitVehicleKey) return
        lastTransitVehicleKey = key
        setShape(style, "vela-transit-vehicles", shown.map { v ->
            point(v.location, mapOf(
                "id" to "transit-vehicle:${v.provider.key}:${v.id}",
                "stale" to if (v.stale) 1 else 0,
                "selected" to if (v.id == model.selectedVehicle?.id) 1 else 0,
                "bearing" to v.bearing,
                "icon" to "vehicle-${TransitLayers.vehicleKind(v.mode)}",
                "color" to hex(TransitStyle.mapColor(v.color, TransitLeg.Vehicle.of(v.mode.uppercase()), dark)),
            ))
        })
    }

    private fun renderSignals(style: Style) {
        val m = map
        val zoom = m?.cameraPosition?.zoom ?: 0.0
        val bounds = m?.visibleBounds?.let { SignalBounds(it.latitudeNorth, it.longitudeEast, it.latitudeSouth, it.longitudeWest) }
        val nav = model.nav
        val selection = if (nav != null) Signals.guidance(
            // The in-drive itinerary editor open over a running drive is still a planning
            // surface: no overlay. Retained planning state must not gate guidance (Start
            // never clears AppModel.directions, so that hid every signal on real drives).
            active = Signals.guidanceActive(nav.signalsActive, nav.itinerary != null),
            route = nav.routeSignals,
            viewport = viewportSignals.all(),
            bounds = bounds,
            zoom = zoom,
            center = m?.cameraPosition?.target,
            traveledMeters = nav.progress?.alongMeters ?: 0.0,
            overview = !nav.following,
        ) else if (model.directions != null) {
            // Stage C planning: verified route-attached traffic lights only, same selection
            // as Apple Maps (exact-route prefetch for the selected route; no viewport set).
            Signals.planningLights(
                route = model.directions?.route?.let { RouteSignalPrefetch.peek(it.id) }.orEmpty(),
                bounds = bounds,
                zoom = zoom,
                center = m?.cameraPosition?.target,
            )
        } else SignalSelection(emptyList(), 0, 0, 0, 0L)
        val lights = if (model.searchActive) emptyList() else Signals.forMode(
            Signals.withoutNavigationOverlap(
                selection.signals, model.glide.displayedCoord, model.nav?.nextManeuver?.location,
            ),
            model.nav?.route?.mode,
        )
        // A stable revision of the whole set: size + first point missed a changed second light.
        val revision = Signals.revision(lights)
        val key = "${lights.size}:$revision:${selection.inViewport}:${model.searchActive}"
        if (key == lastSignalsKey) { PerformanceProfiler.recordOverlaySkippedNoOp(); return }
        lastSignalsKey = key
        PerformanceProfiler.recordOverlayUpdate()
        setShape(style, "vela-signals", lights.map {
            point(it.location, mapOf(
                "id" to it.id,
                "icon" to it.kind.icon,
                "group" to it.kind.group,
                "kind" to it.kind.key,
            ))
        })
        if (isDebugBuild) {
            klog("KiteSignal", "maplibre total=${selection.total} viewport=${selection.inViewport} " +
                "shown=${lights.size} dropped=${selection.dropped} revision=$revision zoom=${fmt("%.1f", zoom)} " +
                "cap=${Signals.limitForZoom(zoom)} route=${model.nav?.routeSignals?.size ?: 0} " +
                "traveled=${model.nav?.progress?.alongMeters?.toInt() ?: -1} cache=${viewportSignals.size()} " +
                RouteSignalPrefetch.diagnostics())
        }
    }

    private fun renderWaze(style: Style) {
        val s = model.settings
        val history = WazeHistory.all
        val kinds = s.wazeKinds.map { it.key }.sorted().joinToString("")
        val live = model.nav?.liveAlerts ?: (if (model.directions != null) model.routeReports else emptyList())
        // While driving, reports off your route fade back so the ones you'll meet stand out.
        val route = if (model.nav?.route?.mode == TravelMode.DRIVE) model.nav?.route?.polyline ?: emptyList() else emptyList()
        val key = "${s.wazeOn}${s.wazeOnMap}${s.wazeHeatmap}${s.wazeMaxAge}$kinds$wazeAt${history.size}${live.joinToString("") { it.id }}${route.size}${route.firstOrNull()?.lat ?: 0}${model.searchActive}"
        if (key == lastWazeKey) { PerformanceProfiler.recordOverlaySkippedNoOp(); return }
        lastWazeKey = key
        PerformanceProfiler.recordOverlayUpdate()
        if (model.searchActive) {
            setShape(style, "vela-waze", emptyList())
            setShape(style, "vela-waze-group", emptyList())
            visible(style, "vela-waze-heat", false)
            return
        }
        val ids = wazeAlerts.map { it.id }.toSet()
        val all = wazeAlerts + live.filter { !ids.contains(it.id) }
        val shown = if (s.wazeOn && s.wazeOnMap) all.filter { s.shows(it) } else emptyList()
        val cum = if (route.size >= 2) Geo.cumulative(route) else null
        fun feature(a: WazeAlert): Feature {
            val age = (now() - a.reportedAtMillis) / 1000.0
            var op = max(0.5, 1 - age / 14_400)
            if (cum != null && Geo.project(a.location, route, cum).offset > 60) op = OFF_ROUTE_OPACITY
            return point(a.location, mapOf("id" to a.id, "icon" to "waze-${a.kind.key}", "op" to op))
        }
        // Police and crashes matter most, so they never get grouped into a bubble.
        val (alone, grouped) = shown.partition { it.kind in NEVER_GROUPED }
        setShape(style, "vela-waze", alone.map(::feature))
        setShape(style, "vela-waze-group", grouped.map(::feature))
        visible(style, "vela-waze-heat", false)
    }

    /** Highway Radar's police heat map for what's on screen, when it's switched on. */
    fun updateHeat() {
        val s = model.settings
        val st = style ?: return
        visible(st, "hr-heat", styleReady && s.wazeOn && s.wazeHeatmap && s.wazePolice && !model.searchActive)
    }

    /** Live Waze reports for the view and a margin, asked again after two minutes or when the map leaves the box. */
    fun loadWaze(m: MapHandle) {
        val s = model.settings
        if (s.wazeOn && (s.wazeHeatmap || s.policeRisk)) {
            // Only around where you are: Waze is never asked about saved Home and Work.
            val places = listOfNotNull(LocationService.last?.coord)
            WazeHistory.sweepIfDue(places, scope)
        }
        if (fakeWaze || !s.wazeOn || !(s.wazeOnMap || s.wazeHeatmap) || m.cameraPosition.zoom < 10 || wazeFetch != null ||
            now() - wazeFailedAt <= WazeRefreshPolicy.failureFloorMs) return
        val waitMs = (if (model.nav != null) WazeRefreshPolicy.guidedIntervalMs else WazeRefreshPolicy.browseReaskMs) - (now() - wazeAskedAt)
        if (waitMs > 0) {
            if (!wazeRetryQueued) {
                wazeRetryQueued = true
                scope.launch { delay(waitMs + 100); wazeRetryQueued = false; loadWaze(m) }
            }
            return
        }
        val b = m.visibleBounds ?: return
        wazeBox?.let { r ->
            if (b.latitudeSouth >= r.s && b.longitudeWest >= r.w && b.latitudeNorth <= r.n && b.longitudeEast <= r.e &&
                now() - wazeAt < WazeRefreshPolicy.browseAreaCacheMs) return
        }
        val dLat = (b.latitudeNorth - b.latitudeSouth) * 0.3; val dLng = (b.longitudeEast - b.longitudeWest) * 0.3
        val box = Box(b.latitudeSouth - dLat, b.longitudeWest - dLng, b.latitudeNorth + dLat, b.longitudeEast + dLng)
        if (box.n - box.s >= 1.5 || box.e - box.w >= 2.5) return
        val mid = LatLng((b.latitudeNorth + b.latitudeSouth) / 2, (b.longitudeEast + b.longitudeWest) / 2)
        val hLat = min((box.n - box.s) / 2, 0.15); val hLng = min((box.e - box.w) / 2, 0.25)
        val liveBox = Box(mid.lat - hLat, mid.lng - hLng, mid.lat + hLat, mid.lng + hLng)
        val askLive = model.nav == null
        wazeAskedAt = now()
        wazeFetch = scope.launch {
            val closures = async { runCatching { Waze.alerts(box.s, box.w, box.n, box.e) }.getOrNull() }
            val live = if (askLive) runCatching { WazeLive.shared.alerts(listOf(liveBox), mid) }.getOrNull() else null
            val fromMap = closures.await()
            wazeFetch = null
            if (fakeWaze) return@launch
            // The map may have moved while this answer was in flight: a late result for another
            // viewport must not replace what is already on screen for the current one.
            val nowView = map?.visibleBounds
            if (nowView != null && (nowView.latitudeNorth < box.s || nowView.latitudeSouth > box.n ||
                    nowView.longitudeEast < box.w || nowView.longitudeWest > box.e)) return@launch
            if (fromMap == null && live == null) { klog("KiteTrace", "waze browse: both failed (Waze: ${Waze.lastStatus?.summary ?: "no answer"}; ${WazeWeb.note})"); wazeFailedAt = now(); return@launch }
            val merged = linkedMapOf<String, WazeAlert>()
            for (a in (fromMap ?: emptyList()) + (live ?: emptyList())) merged[a.id] = a
            val found = merged.values.toList()
            klog("KiteTrace", "waze browse: live map ${fromMap?.size ?: "failed"}, drivers' reports ${if (askLive) live?.size ?: "failed" else "not asked"}" +
                if (fromMap == null) " (Waze: ${Waze.lastStatus?.summary ?: "no answer"}; ${WazeWeb.note})" else "")
            wazeAlerts = found
            wazeBox = if (live != null) liveBox else box
            wazeAt = now()
            wazeVersion++
            WazeHistory.record(found)
            model.wazeLiveCount = found.count { model.settings.shows(it) }
            model.updateAreaRisk(found)
            render()
        }
    }

    /** Transit lines for the view and a margin around it, when the layer is on. */
    fun loadRail(m: MapHandle) {
        val s = model.settings
        val zoom = m.cameraPosition.zoom
        // No mode chip selected means no lines and no line request. Do not fetch merely because
        // the user opened Layers with the line switch on; the first chip starts the data load.
        val active = TransitLayers.lineDataAllowed(zoom, s.transitLines, s.transitFilterModes) &&
            model.transitLine == null && (model.nav == null || model.transitJourney != null)
        if (!active) {
            // A cleared mode chip or a temporary wide zoom hides geometry but must not throw the
            // cache away: returning to the same city/zoom is a cache hit, not a heavy refetch.
            val keepGeometry = s.transitLines && (s.transitFilterModes.isEmpty() || zoom < 10.0) &&
                model.transitLine == null && (model.nav == null || model.transitJourney != null)
            lineStopFetch?.cancel(); lineStopFetch = null; lineStopKey = ""
            lineViewKey = ""
            transitLineStatus = when {
                !s.transitLines || model.transitLine != null -> TransitLineFeedStatus()
                s.transitFilterModes.isEmpty() -> TransitLineFeedStatus(TransitLineFeedState.CHOOSE_MODE)
                zoom < 10.0 -> TransitLineFeedStatus(TransitLineFeedState.ZOOM_IN)
                else -> TransitLineFeedStatus()
            }
            if (transitLineStops.isNotEmpty()) {
                transitLineStops = emptyList(); transitLineStopOwners = emptyMap(); transitLineStopsVersion++
            }
            if (keepGeometry) {
                if (lastTransitLineKey.isNotEmpty()) {
                    lastTransitLineKey = ""
                    render()
                }
                return
            }
            railGate.invalidate()
            railFetch?.cancel(); railFetch = null
            railFetchWindow = null
            railRetryJob?.cancel(); railRetryJob = null
            railBox = null
            railCache.clear()
            railBackoff.clear()
            if (transitLines.isNotEmpty()) {
                transitLines = emptyList(); transitLinesVersion++; render()
            }
            return
        }
        val b = m.visibleBounds ?: return
        val z = zoom.toInt()
        val view = TransitLineWindow(b.latitudeSouth, b.longitudeWest, b.latitudeNorth, b.longitudeEast, z)
        // Already committed for this view.
        railBox?.let { r -> if (r.contains(view) && abs(z - r.zoom) <= 2) return }

        // Returning to a recently visited city: reuse the window immediately.
        railCache.find(view)?.let { hit ->
            railGate.invalidate()
            railFetch?.cancel(); railFetch = null; railFetchWindow = null
            railRetryJob?.cancel(); railRetryJob = null
            railBox = hit.window
            transitLines = hit.lines
            transitLinesVersion++
            lineViewKey = ""
            transitLineStatus = lineStatus(hit.lines)
            render()
            loadTransitLineStops(m)
            return
        }

        // A request for an old city must not hold the new camera-idle view hostage.
        if (railFetch != null) {
            val fw = railFetchWindow
            if (fw != null && fw.contains(view) && abs(z - fw.zoom) <= 2) return
            railGate.invalidate()
            railFetch?.cancel(); railFetch = null; railFetchWindow = null
        }
        if (railBackoff.blocked(view, now())) {
            scheduleRailRetry()
            return
        }
        railRetryJob?.cancel(); railRetryJob = null
        val box = view.expanded(0.5)
        val request = railGate.begin()
        railFetchWindow = box
        transitLineStatus = TransitLineFeedStatus(TransitLineFeedState.LOADING)
        railFetch = scope.launch {
            val lines = try {
                Transitous.lines(box.south, box.west, box.north, box.east, min(z, 14))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (railFetch === coroutineContext[Job]) {
                railFetch = null
                railFetchWindow = null
            }
            klog("KiteTrace", "transit lines: ${lines?.size ?: "failed"} at zoom $z (${Transitous.linesNote})")
            // A layer switch, trip selection or newer request invalidates this answer before it
            // can repopulate the map or re-enable a disabled layer.
            if (!railGate.accepts(request)) {
                if (lines != null && lines.isNotEmpty() && model.settings.transitLines) {
                    railCache.remember(box, lines)
                }
                return@launch
            }
            if (!model.settings.transitLines || model.transitLine != null) return@launch
            if (lines == null) {
                railBackoff.fail(box, now(), now() + 60_000)
                transitLineStatus = TransitLineFeedStatus(TransitLineFeedState.UNAVAILABLE)
                scheduleRailRetry()
                return@launch
            }
            // The active renderer owns the current camera. Apple Maps has no MapLibre handle,
            // so a MapLibre-only check here used to discard every valid answer on the iPhone.
            val current = model.map ?: return@launch
            val cb = current.visibleBounds ?: return@launch
            val currentView = TransitLineWindow(
                cb.latitudeSouth, cb.longitudeWest, cb.latitudeNorth, cb.longitudeEast,
                current.cameraPosition.zoom.toInt(),
            )
            if (!TransitLineResponsePolicy.accepts(box, currentView, z)) {
                // This answer belongs to the city the traveller left; keep it cached for the
                // return journey and chase the settled view they actually see now.
                if (lines.isNotEmpty()) railCache.remember(box, lines)
                loadRail(current)
                return@launch
            }
            if (lines.isNotEmpty()) railCache.remember(box, lines)
            railBox = box
            transitLines = lines
            transitLinesVersion++
            lineViewKey = ""
            transitLineStatus = lineStatus(lines)
            render()
            loadTransitLineStops(current)
            // The feed may answer the box in more than one piece; keep filling the view.
            loadRail(current)
        }
    }

    /** No extra geometry filtering here: the renderer already filters this answer. */
    private fun lineStatus(lines: List<Transitous.Line>): TransitLineFeedStatus =
        if (lines.isEmpty()) TransitLineFeedStatus(TransitLineFeedState.EMPTY)
        else TransitLineFeedStatus(TransitLineFeedState.READY, lines.size)

    /** A bounded wake-up for a failed same-window fetch; new cities are not blocked. */
    private fun scheduleRailRetry() {
        railRetryJob?.cancel()
        railRetryJob = scope.launch {
            delay(60_000)
            val current = model.map ?: return@launch
            if (model.settings.transitLines) loadRail(current)
        }
    }

    /**
     * A selected run is now the only transit content on the map. Cancel every other line/stop
     * fetch so a late answer cannot repopulate the layer behind the inspected trip.
     */
    fun enterTransitTrip() {
        railGate.invalidate()
        railFetch?.cancel(); railFetch = null
        lineStopFetch?.cancel(); lineStopFetch = null; lineStopKey = ""
        lineViewKey = ""
        transitStopGate.invalidate()
        transitStopFetch?.cancel(); transitStopFetch = null
        transitStopBox = null
        if (transitStops.isNotEmpty()) { transitStops = emptyList(); transitStopsVersion++ }
        if (transitLineStops.isNotEmpty()) { transitLineStops = emptyList(); transitLineStopOwners = emptyMap(); transitLineStopsVersion++ }
        lastTransitLineKey = ""
        lastTransitStopKey = ""
        render()
    }

    /** Closing the run returns to the saved Lines/Stops selection without changing either switch. */
    fun restoreTransitLayersAfterTrip() {
        val m = model.map ?: return
        railBox = null
        railRetryJob?.cancel(); railRetryJob = null
        railBackoff.clear()
        lineStopKey = ""
        lineViewKey = ""
        transitStopBox = null
        transitStopAt = 0L
        transitStopRetryAt = 0L
        lastTransitLineKey = ""
        lastTransitStopKey = ""
        loadRail(m)
        loadTransitLineStops(m)
        loadTransitStops(m)
        render()
    }

    /**
     * With Lines on and a mode filter active, route-details gives the exact stops of those lines.
     * They are drawn as part of Lines while standalone Stops stays off; no switch is flipped.
     */
    fun loadTransitLineStops(m: MapHandle) {
        val s = model.settings
        // Fetch identity, display separately: owned stops feed city dots from CITY_DOT_ZOOM and
        // owned glyphs from LINE_OWNED_STOP_MIN_ZOOM (lineOwnedStopsAllowed/display gates below
        // unchanged). With standalone Stops on, only the dot band needs the extra fetch.
        val zoom = m.cameraPosition.zoom
        val active = s.transitLines && s.transitFilterModes.isNotEmpty() && zoom >= TransitLayers.CITY_DOT_ZOOM &&
            (!s.transitStops || zoom < TransitLayers.STOP_MIN_ZOOM) &&
            model.transitLine == null && (model.nav == null || model.transitJourney != null)
        if (!active) {
            lineStopFetch?.cancel(); lineStopFetch = null; lineStopKey = ""
            if (transitLineStops.isNotEmpty()) {
                transitLineStops = emptyList(); transitLineStopOwners = emptyMap(); transitLineStopsVersion++; render()
            }
            return
        }
        val lines = TransitLayers.maxLineRoutes(transitLineItems(), 12)
        val key = lines.joinToString("|") { TransitLayers.lineKey(it) }
        if (key == lineStopKey) return
        lineStopKey = key
        lineStopFetch?.cancel()
        if (transitLineStops.isNotEmpty()) {
            transitLineStops = emptyList(); transitLineStopOwners = emptyMap(); transitLineStopsVersion++
        }
        lineStopFetch = scope.launch {
            val all = mutableListOf<TransitStopPlace>()
            val owners = mutableMapOf<String, MutableSet<String>>()
            // maxLineRoutes keeps several segments of one provider route from consuming the cap.
            for (line in lines) {
                if (lineStopKey != key) return@launch
                val routeIdx = line.routeIdx ?: continue
                val found = runCatching { Transitous.routeStops(routeIdx) }.getOrNull() ?: continue
                // route-details may omit stop modes. The exact selected line is verified evidence;
                // fill only missing values, never overwrite a provider-tagged stop.
                val tagged = found.map { stop -> TransitLayers.withLineModes(stop, line) }
                // Real identity for dots/ranking: this stop belongs to this exact line.
                for (stop in tagged) owners.getOrPut(stop.pinId) { mutableSetOf() } += TransitLayers.lineKey(line)
                all += tagged
            }
            if (lineStopKey != key) return@launch
            lineStopFetch = null
            val stops = TransitLayers.lineOwnedStops(all)
            if (stops != transitLineStops) {
                transitLineStops = stops
                transitLineStopOwners = owners
                transitLineStopsVersion++
                render()
            }
        }
    }

    fun transitLineItems(): List<Transitous.Line> {
        // The selected run owns the map while it is being inspected; an off switch always wins
        // over any cached or late geometry.
        if (model.transitLine != null || !model.settings.transitLines) return emptyList()
        val selected = model.settings.transitFilterModes
        // Read the active renderer, not the MapLibre-only handle: Apple Maps sets model.map too.
        val m = model.map
        val bounds = m?.visibleBounds?.let {
            SignalBounds(it.latitudeNorth, it.longitudeEast, it.latitudeSouth, it.longitudeWest)
        }
        val zoom = m?.cameraPosition?.zoom ?: 14.0
        val key = "${transitLinesVersion}:${model.settings.transitLines}:$zoom:" +
            "${bounds?.north},${bounds?.east},${bounds?.south},${bounds?.west}:" +
            selected.map { it.key }.sorted().joinToString(",")
        if (key == lineViewKey) return lineView
        lineView = TransitLayers.visibleLines(transitLines, zoom, selected, bounds)
        lineViewKey = key
        return lineView
    }

    /** Identity of the settled transit line view used by the Apple overlay cache. */
    fun transitLineViewKey(): String = lineViewKey

    /** Exact stops fetched for the selected Lines filter, or empty when the rules do not allow them. */
    fun lineOwnedStopItems(): List<TransitStopPlace> {
        if (model.transitLine != null) return emptyList()
        val m = model.map ?: return emptyList()
        val s = model.settings
        if (!TransitLayers.lineOwnedStopsAllowed(
                m.cameraPosition.zoom, s.transitLines, s.transitStops, s.transitFilterModes,
            )
        ) return emptyList()
        val bounds = m.visibleBounds?.let {
            SignalBounds(it.latitudeNorth, it.longitudeEast, it.latitudeSouth, it.longitudeWest)
        } ?: return transitLineStops.take(160)
        // A long-distance line can carry stops across the country; keep the current view first.
        // Ranking (interchange/endpoint ahead of ordinary, nearest as tiebreak) decides which
        // stops earn labels when dense — identical in both engines via this one selector.
        val center = m.cameraPosition.target
        val inView = transitLineStops.filter { bounds.contains(it.location) }
        return rankedStops(inView, center, cap = 160, owned = true)
    }

    /**
     * City-band station dots: route-owned interchange/endpoint stops on drawn lines, from the
     * one core plan. Cached on the settled view (versions + rounded centre); zoom itself is
     * handled by the engines' layer bands, so rapid zoom never recomputes this.
     */
    fun lineDotItems(): List<TransitStopMarker> {
        if (model.transitLine != null || !model.settings.transitLines) return emptyList()
        val m = model.map ?: return emptyList()
        if (!TransitLayers.dotsAllowed(m.cameraPosition.zoom, model.settings.transitLines)) return emptyList()
        if (transitLineStops.isEmpty()) return emptyList()
        val center = m.cameraPosition.target
        val key = "${transitLineStopsVersion}:${transitLinesVersion}:" +
            "${fmt("%.3f,%.3f", center.lat, center.lng)}:${model.settings.transitFilterModes.map { it.key }.sorted()}"
        if (key == dotCacheKey) return dotCache
        dotCache = TransitLayers.dotPlan(transitLineStops, transitLineItems(), transitLineStopOwners)
        dotCacheKey = key
        return dotCache
    }

    /** Priority-ranked stops with a settled-view cache shared by both stop selectors. */
    private fun rankedStops(
        stops: List<TransitStopPlace>,
        center: LatLng?,
        cap: Int,
        owned: Boolean,
    ): List<TransitStopPlace> {
        if (stops.isEmpty()) return emptyList()
        val lines = transitLineItems()
        val key = "${transitStopsVersion}:${transitLineStopsVersion}:${transitLinesVersion}:" +
            "${fmt("%.3f,%.3f", center?.lat ?: 0.0, center?.lng ?: 0.0)}:$cap:${lines.size}:" +
            model.settings.transitFilterModes.map { it.key }.sorted()
        val cachedKey = if (owned) ownedRankCacheKey else stopRankCacheKey
        val cached = if (owned) ownedRankCache else stopRankCache
        if (key == cachedKey) return cached.take(cap)
        val ranked = TransitLayers.rankStops(
            TransitLayers.markStops(stops, lines, transitLineStopOwners), center,
        ).map { it.stop }
        if (owned) { ownedRankCache = ranked; ownedRankCacheKey = key }
        else { stopRankCache = ranked; stopRankCacheKey = key }
        return ranked.take(cap)
    }

    /**
     * Stops in the current viewport. Only the provider selected for Czechia and only at a city
     * zoom; a failed answer keeps the previous pins instead of clearing them.
     */
    fun loadTransitStops(m: MapHandle) {
        val s = model.settings
        val active = s.transitStops && m.cameraPosition.zoom >= TransitLayers.STOP_MIN_ZOOM &&
            model.nav == null && model.transitLine == null
        if (!active) {
            transitStopGate.invalidate()
            transitStopFetch?.cancel(); transitStopFetch = null
            transitStopRetryJob?.cancel(); transitStopRetryJob = null
            transitStopBox = null
            transitStopRetryBox = null
            transitStopRetryAt = 0
            if (transitStops.isNotEmpty()) {
                transitStops = emptyList(); transitStopsVersion++; render()
            }
            return
        }
        val b = m.visibleBounds ?: return
        val center = m.cameraPosition.target
        val provider = s.transitProviderAt(center)
        // Automatic inside Oběhy coverage adds Transitous coach hubs; manual sources stay exact.
        val supplementCoach = s.transitSource == TransitProvider.AUTO && provider == TransitProvider.OBEHY
        // Automatic may replace failed/empty Oběhy coverage with Transitous in the same viewport.
        val fallback = TransitSourcePolicy.fallbackFor(
            s.transitSource, center, TransitCapability.STOPS, provider,
        )
        if (transitStopProvider != null &&
            (transitStopProvider != provider || transitStopSupplementCoach != supplementCoach)
        ) {
            transitStopGate.invalidate()
            transitStopFetch?.cancel(); transitStopFetch = null
            transitStopRetryJob?.cancel(); transitStopRetryJob = null
            transitStops = emptyList(); transitStopsVersion++
            transitStopBox = null
            transitStopRetryBox = null
            transitStopRetryAt = 0
        }
        // A failed answer is retried by its own bounded job; a cached box is reused only while
        // it still contains the whole current view.
        if (transitStopFetch != null) return
        val dLat = (b.latitudeNorth - b.latitudeSouth) * 0.25; val dLng = (b.longitudeEast - b.longitudeWest) * 0.25
        val box = Box(b.latitudeSouth - dLat, b.longitudeWest - dLng, b.latitudeNorth + dLat, b.longitudeEast + dLng)
        transitStopRetryBox?.let { r ->
            if (now() < transitStopRetryAt &&
                b.latitudeSouth >= r.s && b.longitudeWest >= r.w &&
                b.latitudeNorth <= r.n && b.longitudeEast <= r.e
            ) return
        }
        transitStopBox?.let { r ->
            if (provider == transitStopProvider && supplementCoach == transitStopSupplementCoach &&
                b.latitudeSouth >= r.s && b.longitudeWest >= r.w &&
                b.latitudeNorth <= r.n && b.longitudeEast <= r.e && now() - transitStopAt < 60_000
            ) return
        }
        transitStopProvider = provider
        transitStopSupplementCoach = supplementCoach
        val request = transitStopGate.begin()
        transitStopFetch = scope.launch {
            try {
                val primary = try {
                    if (provider == TransitProvider.OBEHY) Obehy.stops(box.s, box.w, box.n, box.e)
                    else Transitous.stops(box.s, box.w, box.n, box.e)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                // A failed or empty primary is substituted only when the source policy permits it.
                // A usable primary keeps its pins and merely gains unique coach hubs.
                val secondary = if (fallback != null || supplementCoach) {
                    try {
                        Transitous.stops(box.s, box.w, box.n, box.e)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                } else null
                val found = TransitStopDiscovery.autoStops(primary, secondary, center)
                val stillSupplement = model.settings.transitSource == TransitProvider.AUTO &&
                    model.settings.transitProviderAt(m.cameraPosition.target) == TransitProvider.OBEHY
                if (!transitStopGate.accepts(request) ||
                    provider != model.settings.transitProviderAt(m.cameraPosition.target) ||
                    stillSupplement != supplementCoach
                ) return@launch
                // A late stop answer for the city the traveller left must not populate the new view.
                val current = model.map ?: return@launch
                val cb = current.visibleBounds ?: return@launch
                if (!(cb.latitudeSouth >= box.s && cb.longitudeWest >= box.w &&
                        cb.latitudeNorth <= box.n && cb.longitudeEast <= box.e)
                ) {
                    loadTransitStops(current)
                    return@launch
                }
                if (found == null) {
                    transitStopRetryAt = now() + 30_000
                    transitStopRetryBox = box
                    scheduleTransitStopRetry()
                    return@launch
                }
                transitStops = found.distinctBy { "${it.provider.key}:${it.id}" }
                transitStopBox = box
                transitStopRetryBox = null
                transitStopRetryAt = 0
                transitStopAt = now()
                transitStopsVersion++
                render()
                loadTransitStops(current)
            } finally {
                // A cancelled answer must never clear the handle owned by its newer replacement.
                if (transitStopFetch === coroutineContext[Job]) transitStopFetch = null
            }
        }
    }

    private fun scheduleTransitStopRetry() {
        transitStopRetryJob?.cancel()
        transitStopRetryJob = scope.launch {
            delay(30_000)
            val current = model.map ?: return@launch
            if (model.settings.transitStops) loadTransitStops(current)
        }
    }

    fun transitStopItems(): List<TransitStopPlace> = visibleTransitStops()

    /** One pin per provider parent with every mode merged, nearest first, capped for the zoom. */
    fun visibleTransitStops(limit: Int? = null): List<TransitStopPlace> {
        // While inspecting a run, its own ordered stop pins are the only stops on the map.
        if (model.transitLine != null) return emptyList()
        val center = model.map?.cameraPosition?.target
        val bounds = model.map?.visibleBounds?.let {
            SignalBounds(it.latitudeNorth, it.longitudeEast, it.latitudeSouth, it.longitudeWest)
        }
        val cap = limit ?: TransitLayers.stopLimitForZoom(model.map?.cameraPosition?.zoom ?: 0.0)
        val inView = TransitLayers.dedupeStops(TransitLayers.stopsInView(transitStops, bounds), center)
            // B2: Stops answer to their own mode filter, never the Lines filter.
            .filter { TransitLayers.matches(model.settings.transitStopModes, TransitLayers.modesOf(it)) }
        // Interchange/endpoint stops survive the density cap and earn labels first in both
        // engines; nearest remains the tiebreak, so uncrowded views look as before.
        return rankedStops(inView, center, cap = cap, owned = false)
    }

    fun transitStopByPin(pinId: String): TransitStopPlace? =
        (transitStops + transitLineStops).firstOrNull { it.pinId == pinId }

    /** The provider stop behind a map-selected Place, with parent/code identity intact. */
    fun transitStopForPlace(place: Place): TransitStopPlace? {
        val provider = when (place.source) {
            TransitProvider.OBEHY.key -> TransitProvider.OBEHY
            TransitProvider.TRANSITOUS.key -> TransitProvider.TRANSITOUS
            else -> return null
        }
        val prefix = "${provider.key}:"
        if (!place.id.startsWith(prefix)) return null
        val id = place.id.removePrefix(prefix)
        return transitStopByPin("transit-place:${provider.key}:$id")
    }

    /**
     * Live vehicles from Oběhy. Transitous's public API has no live vehicle feed, so the layer
     * does nothing (and says why) under that source. Only aligned cells are requested; stale
     * positions are aged out locally without another download.
     */
    /** C3: a vehicle-source switch invalidates any in-flight answer and reloads immediately. */
    fun reloadTransitVehiclesForSource() {
        transitVehicleGate.invalidate()
        transitVehicleFetch?.cancel(); transitVehicleFetch = null
        map?.let { loadTransitVehicles(it) }
    }

    fun loadTransitVehicles(m: MapHandle) {
        val s = model.settings
        val zoom = m.cameraPosition.zoom
        val provider = s.transitProviderAt(m.cameraPosition.target, TransitCapability.LIVE_VEHICLES)
        // C3: the vehicle-only source preference decides what may be drawn. Transitous (manual)
        // and outside-coverage yield zero live markers with an honest note — never Oběhy rows
        // silently substituted under a Transitous label, never timetable estimates as fixes.
        val liveResolution = LiveVehicleSourcePolicy.resolve(
            s.transitVehicleSource, Geo.inCzechia(m.cameraPosition.target),
        )
        if (!liveResolution.hasLiveSource) {
            transitVehicleGate.invalidate()
            transitVehicleFetch?.cancel(); transitVehicleFetch = null
            transitVehicleTick?.cancel(); transitVehicleTick = null
            transitVehicleBackoff.clear()
            transitVehicleCells = 0
            transitVehicleRetryAt = 0L
            if (transitVehicles.isNotEmpty()) {
                transitVehicles = emptyList(); transitVehicleVersion++
                render()
            }
            transitVehicleNote = when {
                liveResolution.timetableOnly ->
                    "Transitous shows timetable trip shapes and delays only — it publishes no observed GPS vehicle positions."
                s.transitVehicles -> "Outside Oběhy's Czech coverage; no live vehicle source is available here."
                else -> null
            }
            return
        }
        // An active transit ride asks for the provider fix around its own map even when the live
        // vehicles layer is off; only the matching fresh vehicle is drawn in that case.
        val active = TransitVehicleRefresh.shouldPoll(
            layerOn = s.transitVehicles,
            rideActive = model.transitJourney != null,
            mapVisible = true,
            zoom = zoom,
            provider = provider,
        ) && (model.nav == null || model.transitJourney != null)
        if (!active) {
            transitVehicleGate.invalidate()
            transitVehicleFetch?.cancel(); transitVehicleFetch = null
            transitVehicleTick?.cancel(); transitVehicleTick = null
            transitVehicleBackoff.clear()
            transitVehicleCells = 0
            transitVehicleRetryAt = 0L
            if (transitVehicles.isNotEmpty()) {
                transitVehicles = emptyList(); transitVehicleVersion++
                render()
            }
            transitVehicleNote = when {
                !s.transitVehicles -> null
                s.transitSource == TransitProvider.TRANSITOUS -> "Transitous publishes no live vehicle positions."
                provider != TransitProvider.OBEHY -> "Outside Oběhy's Czech coverage; no live vehicle source is available here."
                model.map?.cameraPosition?.zoom?.let { it < 10 } == true -> "Zoom in to see live transit vehicles."
                model.nav != null && model.transitJourney == null -> "Live vehicles are hidden during driving guidance."
                else -> "Live vehicles are not available for this view."
            }
            return
        }
        val b = m.visibleBounds ?: return
        val size = Obehy.cellSizeForZoom(zoom)
        val cells = Obehy.cellsForViewport(b.latitudeSouth, b.longitudeWest, b.latitudeNorth, b.longitudeEast, size)
        if (cells.isEmpty()) {
            transitVehicleGate.invalidate()
            transitVehicleFetch?.cancel(); transitVehicleFetch = null
            transitVehicleBackoff.clear()
            transitVehicleCells = 0
            transitVehicleRetryAt = 0L
            if (transitVehicles.isNotEmpty()) {
                transitVehicles = emptyList(); transitVehicleVersion++; render()
            }
            transitVehicleNote = "Zoom in for one aligned live-vehicle cell."
            return
        }
        if (TransitVehicleRefresh.shouldStartTick(
                jobRunning = transitVehicleTick != null,
                layerOn = s.transitVehicles,
                rideActive = model.transitJourney != null,
                mapVisible = true,
                zoom = zoom,
                provider = provider,
            )) {
            // Lazy start guarantees the job reference exists before its `finally` can run.
            val tick = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    while (true) {
                        delay(TransitVehicleRefresh.intervalMs)
                        // Read the current renderer each cycle: an Apple <-> MapLibre switch
                        // replaces `map`, and a captured handle would keep polling the old one.
                        val liveMap = model.map ?: break
                        if (!TransitVehicleRefresh.tickContinues(
                                layerOn = model.settings.transitVehicles,
                                rideActive = model.transitJourney != null,
                                mapVisible = true,
                                zoom = liveMap.cameraPosition.zoom,
                                provider = model.settings.transitProviderAt(
                                    liveMap.cameraPosition.target,
                                    TransitCapability.LIVE_VEHICLES,
                                ),
                            )) break
                        // A stationary map must still refetch when the cell TTL expires; the tick
                        // is not a cache-only redraw. loadTransitVehicles() also handles due/empty
                        // and never starts a second request while one is in flight.
                        loadTransitVehicles(liveMap)
                    }
                } finally {
                    // Only clear our own job; a cancelled old tick may finish after a new one
                    // has already been installed for the reactivated map.
                    if (transitVehicleTick === coroutineContext[Job]) transitVehicleTick = null
                }
            }
            transitVehicleTick = tick
            tick.start()
        }
        transitVehicleCells = cells.size
        // Retry state belongs to the current viewport: panning away and back is a new observation.
        val cellKeys = cells.mapTo(mutableSetOf()) { it.key }
        transitVehicleBackoff.keys.retainAll(cellKeys)
        val nowMs = now()
        // C2: the selected/followed vehicle's cell revalidates at the priority cadence;
        // with nothing selected the visible cells idle at the slower cadence.
        val priorityKey = model.selectedVehicle
            ?.let { Obehy.cellFor(it.location.lat, it.location.lng, size)?.key }
        val idle = model.selectedVehicle == null && !model.followingVehicle
        val due = TransitVehicleRefresh.dueCells(
            cells, ObehyVehicleStore.shared, nowMs, priorityKey = priorityKey, idle = idle,
        )
        if (due.isEmpty()) {
            refreshTransitVehicles()
            return
        }
        val pending = TransitVehicleRefresh.retryable(due, transitVehicleBackoff, nowMs)
        if (pending.isEmpty()) {
            // Every due cell is inside its bounded retry window. Keep the last known rows and
            // the truthful note; the foreground tick checks again when the window elapses.
            refreshTransitVehicles()
            return
        }
        if (!TransitVehicleRefresh.canStart(transitVehicleFetch != null, transitVehicleRetryAt, nowMs)) {
            // A global 429 pause must not freeze the viewport note after a pan.
            refreshTransitVehicles()
            return
        }
        val request = transitVehicleGate.begin()
        transitVehicleFetch = scope.launch {
            val fetched = mutableListOf<VehicleCellFetch>()
            try {
                for (cell in pending) {
                    if (!transitVehicleGate.accepts(request)) return@launch
                    val answer = Obehy.vehicles(cell)
                    if (!transitVehicleGate.accepts(request)) return@launch
                    fetched += VehicleCellFetch(cell, answer)
                    if (answer.code == 429) {
                        // Honour the provider limit: stop this batch, keep the answers already
                        // received. The per-cell backoff prevents the next tick from hammering.
                        break
                    }
                }
            } finally {
                // Only clear this request; a newer view may already own the field.
                if (transitVehicleFetch === coroutineContext[Job]) transitVehicleFetch = null
            }
            if (fetched.isEmpty() || !transitVehicleGate.accepts(request)) return@launch
            // A rejected cell is recorded and skipped; every other cell is still published.
            val outcome = TransitVehicleRefresh.applyCellAnswers(
                fetched, ObehyVehicleStore.shared, transitVehicleBackoff, now(),
            )
            transitVehicleBackoff.clear()
            transitVehicleBackoff.putAll(outcome.backoff)
            // Only a 429 pauses every cell. Non-429 failures are bounded by their own backoff;
            // a global 30 s gate here would block a new valid viewport after panning away.
            transitVehicleRetryAt = outcome.rateLimitedUntil ?: 0L
            refreshTransitVehicles()
        }
    }

    private fun refreshTransitVehicles() {
        val handle = model.map
        val viewport = handle?.visibleBounds
        if (handle != null && viewport != null) {
            // Re-derive from the live camera: a batch started before a pan could otherwise leave
            // retry state for a cell the new viewport no longer covers.
            val current = Obehy.cellsForViewport(
                viewport.latitudeSouth, viewport.longitudeWest,
                viewport.latitudeNorth, viewport.longitudeEast,
                Obehy.cellSizeForZoom(handle.cameraPosition.zoom),
            )
            transitVehicleBackoff.keys.retainAll(current.mapTo(mutableSetOf()) { it.key })
            transitVehicleCells = current.size
        }
        val bounds = viewport?.let {
            SignalBounds(it.latitudeNorth, it.longitudeEast, it.latitudeSouth, it.longitudeWest)
        }
        // The store is a shared multi-cell cache. The layer sees the current viewport and mode
        // filter only; stale rows stay in this list for the status text but never become pins.
        val snapshot = TransitVehicleSelection.visible(
            ObehyVehicleStore.shared.snapshot(),
            bounds = bounds,
            freshOnly = false,
        )
        if (snapshot != transitVehicles) {
            transitVehicles = snapshot
            transitVehicleVersion++
            // F3: the inspected vehicle follows its newest store row (or clears when gone).
            model.syncSelectedVehicle(snapshot)
            render()
        }
        val fresh = snapshot.count { it.isLive }
        val stale = snapshot.count { it.stale }
        val status = TransitVehicleRefresh.status(
            fresh = fresh,
            stale = stale,
            expectedCells = transitVehicleCells,
            backoff = transitVehicleBackoff.values,
        )
        val partialReason = when {
            TransitVehicleFailure.RATE_LIMITED in status.failures -> "some cells rate limited"
            TransitVehicleFailure.INVALID_CELL in status.failures -> "one cell was rejected"
            status.failures.isNotEmpty() -> "some cells unavailable"
            else -> null
        }
        val partial = if (status.partial && partialReason != null) " · $partialReason" else ""
        // Empty 200, stale-only, partial coverage and each hard failure keep distinct wording.
        transitVehicleNote = when {
            fresh > 0 && stale > 0 -> "Live from Oběhy · $fresh fresh, $stale stale$partial"
            fresh > 0 -> "Live from Oběhy · $fresh vehicle${if (fresh == 1) "" else "s"}$partial"
            stale > 0 -> "No fresh position now · $stale stale from Oběhy$partial"
            // Mixed empty 200 + a failed cell: partial empty, not a total outage.
            status.partial && partialReason != null -> "No live vehicles in the available cells · $partialReason."
            TransitVehicleFailure.RATE_LIMITED in status.failures -> "Live vehicles are rate limited."
            TransitVehicleFailure.INVALID_CELL in status.failures -> "Live-vehicle cell was rejected; zoom in or pan."
            status.failures.isNotEmpty() -> "Live vehicles are unavailable."
            else -> "In this viewport no live vehicles are reported right now."
        }
    }

    /** Only verified fresh positions become pins; the independent live-vehicle modes apply. */
    fun transitVehicleItems(): List<TransitVehicle> {
        // model.map is the active renderer; Apple Maps never sets the MapLibre-only handle.
        val bounds = model.map?.visibleBounds?.let {
            SignalBounds(it.latitudeNorth, it.longitudeEast, it.latitudeSouth, it.longitudeWest)
        }
        val visible = TransitVehicleSelection.visible(
            transitVehicles,
            bounds = bounds,
            selectedModes = model.settings.transitVehicleModes,
            freshOnly = true,
        )
        // C4: a scoped single-line filter narrows displayed vehicles by verified identity.
        val lineFilter = model.vehicleLineFilter
        return if (lineFilter == null) visible else VehicleLineFilterPolicy.filter(visible, lineFilter)
    }

    /**
     * The provider row for exactly this trip and service date, never a timetable guess. A fresh
     * row is preferred; a stale one is still returned so the ride status can say the feed is old.
     */
    fun matchingVehicleFor(tripId: String?, serviceDate: String?): TransitVehicle? =
        TransitVehicleSelection.matching(transitVehicles, tripId, serviceDate)

    fun transitVehicleByPin(pinId: String): TransitVehicle? =
        transitVehicles.firstOrNull { "transit-vehicle:${it.provider.key}:${it.id}" == pinId }

    fun transitVehicleNotice(v: TransitVehicle): String {
        val age = v.positionAt?.let { ((nowMillis() - it) / 1000).coerceAtLeast(0) }
        val line = v.line.ifEmpty { v.mode }
        return listOfNotNull(
            "$line → ${v.headsign ?: "transit"}",
            if (v.isLive) "Live from ${v.provider.label}" else "Stale from ${v.provider.label}",
            age?.let { "position ${it}s old" },
            v.delayMinutes?.takeIf { it != 0 }?.let { if (it > 0) "$it min late" else "${-it} min early" },
            v.state.takeIf { it.isNotEmpty() },
        ).joinToString(" · ")
    }

    private fun cells(m: MapHandle, done: Set<String>): List<Pair<Int, Int>>? {
        val b = m.visibleBounds ?: return null; val cell = 0.1
        val y0 = floor(b.latitudeSouth / cell).toInt(); val y1 = floor(b.latitudeNorth / cell).toInt()
        val x0 = floor(b.longitudeWest / cell).toInt(); val x1 = floor(b.longitudeEast / cell).toInt()
        if (y1 < y0 || x1 < x0 || (y1 - y0 + 1) * (x1 - x0 + 1) > 12) return null
        val missing = mutableListOf<Pair<Int, Int>>()
        for (y in y0..y1) for (x in x0..x1) if (!done.contains("$y,$x")) missing.add(y to x)
        return missing.ifEmpty { null }
    }

    /** Separate OSM surveillance layer, opt-in; bounded to the same cells as camera lookups. */
    fun loadSurveillance(m: MapHandle) {
        if (!model.settings.surveillanceCameras || m.cameraPosition.zoom < 12 || surveillanceFetch != null) return
        val missing = cells(m, surveillanceCells) ?: return
        val ys = missing.map { it.first }; val xs = missing.map { it.second }; val cell = 0.1
        surveillanceFetch = scope.launch {
            val found = runCatching { SurveillanceCameras.inBox(ys.min() * cell, xs.min() * cell, (ys.max() + 1) * cell, (xs.max() + 1) * cell) }.getOrNull()
            surveillanceFetch = null
            if (found == null) { delay(30_000); loadSurveillance(m); return@launch }
            missing.forEach { surveillanceCells.add("${it.first},${it.second}") }
            found.forEach { surveillance[it.id] = it }
            render(); loadSurveillance(m)
        }
    }

    /**
     * Cameras for what is on screen, a few 0.1° cells at a time, each cell once. One in-flight
     * request is shared by MapLibre and Apple. Signal objects are not fetched here at all: only
     * Navigator's exact-route evidence may draw them, so browse/search/route preview stays empty.
     */
    fun loadCameras(m: MapHandle) {
        val s = model.settings
        val zoom = m.cameraPosition.zoom
        val wantCameras = s.speedCameras || s.plateCameras
        if (!wantCameras || zoom < 12 || cameraFetch != null || now() < cameraRetryAt) return

        val missing = cells(m, cameraCells) ?: return

        val ys = missing.map { it.first }; val xs = missing.map { it.second }; val cell = 0.1
        val south = ys.min() * cell; val west = xs.min() * cell
        val north = (ys.max() + 1) * cell; val east = (xs.max() + 1) * cell
        val request = ++cameraRequest
        cameraFetch = scope.launch {
            val found = runCatching {
                Overpass.roadside(
                    south, west, north, east,
                    speed = wantCameras, plate = wantCameras, signals = false,
                )
            }.getOrNull()
            // A late answer for an older request must not touch the store the new one owns.
            if (request != cameraRequest) return@launch
            cameraFetch = null
            if (found == null) {
                cameraRetryAt = now() + 30_000
                delay(30_000)
                if (map != null || model.map === m) loadCameras(m)
                return@launch
            }
            missing.forEach { cameraCells.add("${it.first},${it.second}") }
            found.cameras.forEach { cameras[it.id] = it }
            cameraVersion++
            render()
            if (map != null || model.map === m) loadCameras(m)
        }
    }

    /** Viewport signals fetched for the current cells; route signals are added by the caller. */
    fun knownSignals(): List<RoadSignal> = viewportSignals.all()

    /** One object by stable id, for the symbol's attribution on tap. */
    fun knownSignal(id: String): RoadSignal? =
        model.nav?.routeSignals?.firstOrNull { it.id == id } ?: viewportSignals.get(id)

    /** Waze's speed cameras for what's on screen, once zoomed in to a town; each piece of its map once a week. */
    fun loadWazeCameras(m: MapHandle) {
        val s = model.settings
        WazeCameras.enabled = s.wazeOn
        if (!s.speedCameras || !s.wazeOn || m.cameraPosition.zoom < 13 || wazeCameraFetch != null) return
        val b = m.visibleBounds ?: return
        wazeCameraFetch = scope.launch {
            val fresh = runCatching { WazeCameras.load(b.latitudeSouth, b.longitudeWest, b.latitudeNorth, b.longitudeEast) }.getOrDefault(false)
            wazeCameraFetch = null
            if (fresh) { cameraVersion++; render() }
        }
    }

    private fun renderResults(style: Style) {
        val showList = model.directions == null && model.nav == null
        val list = if (showList) model.visibleResults else emptyList()
        val target = model.nav?.destination ?: model.directions?.destination ?: model.selected
        // The itinerary draft previews its numbered pins; the accepted route is unchanged.
        val stops = model.nav?.itinerary?.stops ?: model.nav?.stops ?: model.directions?.stops ?: emptyList()
        val previewing = model.nav?.let { n ->
            model.previewIndex != null && model.previewRouteId == n.route.id &&
                model.previewRouteGeneration == n.routeGeneration
        } == true
        val committedCategory = model.resultsCategoryKey
        val key = "${list.joinToString(",") { it.id + ":" + MapIcons.iconName(it, committedCategory) }}|${committedCategory ?: ""}|${target?.id ?: ""}|${model.directions?.reversed ?: false}|${model.nav == null}|${stops.joinToString(",") { it.id }}|${model.previewIndex ?: -1}|${model.transitJourney?.phaseIndex ?: -1}|${model.transitRideStatus?.currentStopId ?: model.transitRideStatus?.currentStopName}/${model.transitRideStatus?.nextStopId ?: model.transitRideStatus?.nextStopName}"
        if (key == lastResultsKey) { PerformanceProfiler.recordOverlaySkippedNoOp(); return }
        lastResultsKey = key
        PerformanceProfiler.recordOverlayUpdate()
        setShape(style, "vela-results", list.mapIndexedNotNull { i, p ->
            if (p.id == target?.id) return@mapIndexedNotNull null
            val rating = p.rating?.let { fmt("%.1f", it) }
            point(p.location, mapOf("id" to p.id, "icon" to MapIcons.iconName(p, committedCategory), "label" to listOfNotNull(p.name, rating).joinToString("\n"), "rank" to i,
                "op" to if (target != null) 0.28 else 1.0))
        })
        val sel = mutableListOf<Feature>()
        if (target != null) {
            sel.add(point(target.location, mapOf("id" to target.id, "icon" to "pin-selected", "anchor" to "bottom",
                "label" to PreviewLayout.destinationLabel(target.name, previewing))))
            stops.forEachIndexed { i, stop -> sel.add(point(stop.location, mapOf(
                "id" to "stop$i", "icon" to "pin-stop-${i + 1}", "anchor" to "center", "label" to stop.name,
            ))) }
            val d = model.directions
            val me = model.userLatLng
            if (d != null && !d.reversed && model.nav == null && me != null) sel.add(point(me, mapOf("id" to "origin", "icon" to "pin-origin", "anchor" to "center", "label" to "")))
        }
        val n = model.nav
        val pi = model.previewIndex?.takeIf {
            n != null && model.previewRouteId == n.route.id &&
                model.previewRouteGeneration == n.routeGeneration
        }
        if (n != null && pi != null) n.route.maneuvers.getOrNull(pi)?.let { m ->
            sel.add(point(m.location, mapOf("id" to "preview-turn", "icon" to "pin-selected", "anchor" to "bottom", "label" to "Preview")))
        }
        val tripGlyph = TransitLayers.stopGlyphForLegs(
            model.transitLine?.shownTrip?.rides.orEmpty(),
        )
        val exactSplit = model.transitLine?.exactSplit
        // F2 review: orderedStops from the split (tripStops dedupes loop revisits), matched
        // by (sequence, id, name); pre-boarding pins are filtered in From-this-stop mode.
        val tripPins = exactSplit?.orderedStops?.takeIf { it.isNotEmpty() }
            ?.let(TransitLayers::stopVisits)
            ?: TransitLayers.tripStopVisits(model.transitLine?.shownTrip, limit = 80)
        fun sameCall(a: TransitStop, b: TransitStop): Boolean =
            a.sequence == b.sequence && (a.id == b.id || a.name == b.name)
        val lineState = model.transitLine
        tripPins.forEachIndexed { stopIndex, visit ->
            val s = visit.stop
            if (exactSplit != null && lineState?.fromThisStop == true && stopIndex < exactSplit.boardIndex) {
                return@forEachIndexed
            }
            val lat = s.lat ?: return@forEachIndexed
            val lng = s.lng ?: return@forEachIndexed
            val selected = s.id != null && s.id == lineState?.selectedStopId &&
                (lineState?.selectedStopOccurrence == null || visit.occurrenceIndex == lineState.selectedStopOccurrence)
            val boarding = exactSplit != null && sameCall(s, exactSplit.boardingStop)
            val terminus = exactSplit != null && sameCall(s, exactSplit.terminalStop)
            sel.add(point(LatLng(lat, lng), mapOf(
                "id" to "transit-stop:${visit.key}",
                "icon" to when {
                    boarding -> "transit-boarding-ring"
                    selected -> "pin-selected"
                    else -> tripGlyph.key
                },
                "anchor" to if (boarding) "center" else "bottom",
                "sel" to if (selected || boarding || terminus) 1 else 0,
                "label" to if (terminus) "→ ${s.name}" else s.name,
            )))
        }
        // During an active ride, keep the current and next stop visible on the map even though
        // the full-line sheet is closed.
        model.transitJourney?.takeIf { it.phase?.kind == TransitPhaseKind.RIDE }?.let { journey ->
            val status = model.transitRideStatus
            journey.phase?.stopTimes.orEmpty()
                .filter { stop -> journeyStopMatches(stop, status) }
                .take(2)
                .forEachIndexed { i, s ->
                    val lat = s.lat ?: return@forEachIndexed
                    val lng = s.lng ?: return@forEachIndexed
                    val next = journeyStopIsNext(s, status)
                    val glyph = TransitLayers.stopGlyphForMode(journey.phase?.mode, journey.phase?.routeType)
                    sel.add(point(LatLng(lat, lng), mapOf(
                        "id" to "journey-stop:${s.id ?: "${s.name}:${s.sequence}"}",
                        "icon" to if (next) "pin-selected" else glyph.key,
                        "anchor" to "bottom",
                        "sel" to if (next) 1 else 0,
                        "label" to listOfNotNull(if (next) "Next" else "Now", s.name).joinToString(" · "),
                    )))
                }
        }
        setShape(style, "vela-selected", sel)
    }

    private fun renderRoutes(style: Style) {
        var alts = emptyList<Route>()
        var main: Route? = null
        var from = 0.0
        val n = model.nav
        val d = model.directions
        if (n != null) {
            main = n.route
        } else {
            routeProgressHold.reset()
            routeHoldCacheId = ""
            if (d != null) { main = d.route; alts = d.current.filter { it.id != main?.id } }
        }
        // D5 atomic revision swap (same rule as the Apple contract's geometryFor): the
        // geometry revision is recomputed every render, so a same-id geometry change —
        // reroute, accepted alternative, flow replan — rebases the hold anchor and the
        // render key together instead of repainting stale geometry with a stale cut.
        val mainRevision = main?.let { Geo.revision(it.polyline) } ?: 0L
        if (n != null) {
            val r0 = n.route
            if (r0.id != routeHoldCacheId || mainRevision != routeHoldCacheHash) {
                routeHoldCacheId = r0.id
                routeHoldCacheHash = mainRevision
                routeHoldCacheTotal = Geo.length(r0.polyline)
            }
            // Same atomic seam as Apple Maps: held+quantized cut keyed by route id and
            // geometry revision, so GPS jitter/stop-start creep cannot move the gray/active
            // boundary or rebuild the route sources between quantum crossings.
            from = routeProgressHold.update(
                "${r0.id}:$routeHoldCacheHash", n.progress?.alongMeters ?: 0.0, routeHoldCacheTotal,
            )
        }
        val lineTrip = if (n == null) model.transitLine?.shownTrip else null
        val trip = if (n == null) d?.pickedTrip ?: lineTrip else null
        // Apple Map Data belongs on the Apple map. While MapLibre is visible, an Apple route is
        // not painted; AppModel starts an independent replan instead.
        if (main != null && !RouteOwnership.canRenderOnMapLibre(main)) {
            alts = emptyList()
            for (id in listOf(
                "vela-route", "vela-route-traffic", "vela-route-bubbles", "vela-route-done",
                "vela-route-alt", "vela-route-alt-diverged", "vela-turn-arrow", "vela-turn-head", "vela-next-road",
            )) setShape(style, id, emptyList())
            lastRouteKey = "apple-on-maplibre:${main.id}"
            lastHeadKey = ""; lastNextRoadKey = ""
            return
        }
        alts = alts.filter { RouteOwnership.canRenderOnMapLibre(it) }
        val backdrop = RouteAlternativeStyle.backdrop(dark, model.settings.satellite)
        val trafficKey = main?.let { RouteTraffic.paintKey(it, from, model.settings.traffic) } ?: "none"
        val exactState = if (n == null) model.transitLine?.takeIf { it.boarding != null } else null
        val key = (if (n == null) "" else "nav") + (trip?.serviceKey ?: "") + (main?.id ?: "") + mainRevision + alts.joinToString("") { it.id } + "${(from / 5).toInt()}" +
            (exactState?.let { "${it.requestId}:${it.fromThisStop}:${it.boarding?.tripId}" } ?: "") +
            (n?.nextManeuver?.alongMeters ?: "") + trafficKey +
            (n?.fasterOffer?.signature ?: "") + (n?.fasterGeometry?.let { Geo.revision(it) } ?: 0L) +
            (if (n?.alternativesOpen == true) n.alternativeCandidates.joinToString("|") { it.signature } else "") +
            // J2: the Navigator paint ticket forces a rebuild on every traffic state
            // change (fetch/expiry/clear) even when geometry and GPS never moved.
            "tp${n?.trafficPaintVersion ?: 0L}" +
            "a${n?.alternativePreviewIndex ?: -1}c${main?.colorHex ?: 0L}b${backdrop.name}"
        if (key == lastRouteKey) { PerformanceProfiler.recordOverlaySkippedNoOp(); return }
        lastRouteKey = key
        PerformanceProfiler.recordOverlayUpdate()
        // A transit ride keeps its line colour; ordinary routes use the cyan selected token. The
        // driven part shares the exact core width so a progress slice cannot show a step at a bend.
        // Match the native Apple core's modestly wider navigation stroke; transit keeps its own
        // provider-scaled width. The casing follows the same base instead of a fixed 12 px.
        val activeBase = if (main?.colorHex != null) 8f else
            (RouteLineScale.NAVIGATION_CORE_WIDTH * 1.6).toFloat()
        style.getLayer("vela-route-line")?.setProperties(
            lineColor(c(main?.colorHex ?: MapLineStyle.activeColor(backdrop))),
            lineWidth(routeWidth(activeBase)),
        )
        style.getLayer("vela-route-done")?.setProperties(lineWidth(routeWidth(activeBase)))
        // Full-width measured traffic must occupy exactly the same core as the selected route; the
        // existing wide edge remains its casing.
        for (level in 1..4) style.getLayer("vela-route-traffic-$level")?.setProperties(lineWidth(routeWidth(activeBase)))
        // The selected route keeps a contrast edge; while choosing, the picked route is stronger.
        // Satellite imagery gets a wider casing from the shared basemap policy.
        val casingWiden = (RouteAlternativeStyle.casingExtra(backdrop) - 2.2).coerceAtLeast(0.0).toFloat()
        // E1 traffic casing matches the route edge casing on every backdrop (light/dark/satellite).
        style.getLayer("vela-route-traffic-casing")?.setProperties(
            lineColor(c(MapLineStyle.selectedCasing(backdrop))),
            lineWidth(routeWidth(activeBase + 2.6f + casingWiden)),
        )
        style.getLayer("vela-route-edge")?.setProperties(
            lineColor(c(MapLineStyle.selectedCasing(backdrop))),
            lineOpacity(if (n == null && alts.isNotEmpty()) 0.9f else 0.55f),
            lineWidth(routeWidth(activeBase + 2.6f + casingWiden)),
        )
        style.getLayer("vela-route-alt-edge")?.setProperties(
            lineColor(c(MapLineStyle.alternativeCasing(backdrop))),
            lineWidth(routeWidth(9f + casingWiden)),
        )
        style.getLayer("vela-route-alt-diverged-edge")?.setProperties(
            lineColor(c(MapLineStyle.alternativeCasing(backdrop))),
            lineWidth(routeWidth(9.8f + casingWiden)),
        )
        style.getLayer("vela-route-alt-diverged-line")?.setProperties(lineWidth(routeWidth(7.2f)))
        val optional = if (n != null && n.fasterOffer != null) n.fasterGeometry else null
        data class AltEntry(val route: Route, val selectIndex: Int, val colorIndex: Int)
        val altEntries: List<AltEntry> = if (n == null) {
            // Planning: selection is the index in `d.current`; the violet/blue cycle follows the
            // alternative order, so a selected first route cannot make both alternatives violet.
            alts.mapIndexed { pos, route ->
                AltEntry(route, d?.current?.indexOfFirst { it.id == route.id } ?: -1, pos)
            }
        } else {
            NavAlternatives.visibleRoutes(
                open = n.alternativesOpen,
                candidates = n.alternativeCandidates,
            ).mapIndexed { pos, route -> AltEntry(route, pos, pos) }
        }
        fun altColor(i: Int): Long =
            if (n?.alternativePreviewIndex == i) MapLineStyle.alternativePreviewColor(i, backdrop)
            else MapLineStyle.alternativeColor(i, backdrop)
        val previewAlts = altEntries.map { (route, selectIndex, colorIndex) ->
            polyline(route.polyline, mapOf("color" to hex(altColor(colorIndex)), "idx" to selectIndex))
        }
        setShape(style, "vela-route-alt", previewAlts +
            if (optional != null && optional.size >= 2)
                listOf(polyline(optional, mapOf("color" to hex(if (dark) 0x94A3B8L else 0x64748BL))))
            else emptyList())
        // C3: a wider casing only where each alternative genuinely leaves the selected route.
        // Cached for the life of the route set: progress alone never re-projects every vertex.
        if (main != null) {
            val divKey = main.id + "|" + altEntries.joinToString("|") { "${it.route.id}:${it.selectIndex}" }
            if (divKey != divergenceKey) {
                divergenceKey = divKey
                divergenceByRoute = altEntries.associate { it.route.id to RouteDivergence.segments(it.route.polyline, main.polyline) }
            }
        }
        setShape(style, "vela-route-alt-diverged",
            if (main == null) emptyList()
            else altEntries.flatMap { (route, selectIndex, colorIndex) ->
                divergenceByRoute[route.id].orEmpty().map { part ->
                    polyline(part, mapOf(
                        "color" to hex(altColor(colorIndex)),
                        "idx" to selectIndex,
                    ))
                }
            })
        // F2: an exact departure paints its split paths (quiet before, emphasized onward with
        // direction chevrons) instead of the whole leg; other legs keep the ordinary paint.
        val exactSplit = exactState?.exactSplit?.takeIf { it.geometryAvailable }
        val exactRide = exactSplit?.let { split ->
            val boarding = exactState.boarding
            TransitExactTripPolicy.resolveRide(lineTrip, boarding, boarding?.tripId).ride
        }
        val exactFeatures = if (exactSplit != null && exactRide != null) {
            val exactColor = hex(TransitStyle.mapColor(exactRide, dark))
            buildList {
                if (!exactState.fromThisStop && exactSplit.beforePath.size >= 2) {
                    add(polyline(exactSplit.beforePath, mapOf("part" to "before", "color" to exactColor)))
                }
                if (exactSplit.onwardPath.size >= 2) {
                    add(polyline(exactSplit.onwardPath, mapOf("part" to "onward", "color" to exactColor)))
                }
            }
        } else emptyList()
        setShape(style, "vela-transit-exact", exactFeatures)
        visible(style, "vela-transit-exact-chevrons", exactSplit != null && exactSplit.onwardPath.size >= 2)
        setShape(style, "vela-transit", trip?.legs?.mapNotNull { leg ->
            if (exactRide != null && leg === exactRide) return@mapNotNull null
            val path = TransitGeometry.mapPath(leg) ?: return@mapNotNull null
            polyline(path, mapOf(
                "walk" to if (leg.isWalk) 1 else if (TransitGeometry.isApproximate(leg)) 2 else 0,
                "color" to hex(TransitStyle.mapColor(leg, dark)),
            ))
        } ?: emptyList())
        val r = main
        if (r == null) {
            for (id in listOf("vela-route", "vela-route-traffic", "vela-route-done", "vela-turn-arrow", "vela-turn-head", "vela-next-road")) setShape(style, id, emptyList())
            lastHeadKey = ""; lastNextRoadKey = ""
            return
        }
        val cum = Geo.cumulative(r.polyline)
        val total = cum.last()
        val ahead = if (from > 1) Geo.slice(r.polyline, from, total, cum) else r.polyline
        setShape(style, "vela-route", if (ahead.size >= 2) listOf(polyline(ahead)) else emptyList())
        val driven = if (n != null && from > 1) Geo.slice(r.polyline, 0.0, from, cum) else emptyList()
        setShape(style, "vela-route-done", if (driven.size >= 2) listOf(polyline(driven)) else emptyList())
        val traffic = if (model.settings.traffic && r.mode == TravelMode.DRIVE && r.colorHex == null) {
            RouteTraffic.intervals(r, from)
        } else emptyList()
        val trafficFeatures = traffic.mapNotNull { interval ->
            val piece = Geo.slice(r.polyline, interval.startMeters, interval.endMeters, cum)
            if (piece.size >= 2) polyline(piece, mapOf("level" to interval.level)) else null
        }
        // One source write feeds both the casing layer and every level layer.
        setShape(style, "vela-route-traffic", trafficFeatures)
        // Turn arrow: 50 m of road before the next turn and 40 m into the new road.
        val m = n?.nextManeuver
        val p = n?.progress
        var arrow = emptyList<Feature>()
        var head: Pair<LatLng, Double>? = null
        var nextRoad: Pair<LatLng, String>? = null
        if (n != null && m != null && p != null && m.type != ManeuverType.ARRIVE && m.type != ManeuverType.DEPART &&
            m.type != ManeuverType.STRAIGHT && m.alongMeters - p.alongMeters < 600) {
            var end = m.alongMeters + 40
            if (m.type == ManeuverType.ROUNDABOUT) {
                n.route.maneuvers.firstOrNull { it.leavesRoundabout && it.alongMeters > m.alongMeters }?.let {
                    if (it.alongMeters - m.alongMeters < 250) end = it.alongMeters + 40
                }
            }
            val a = max(m.alongMeters - 50, from); val b = min(end, total)
            val shaft = Geo.slice(r.polyline, a, b, cum)
            if (shaft.size >= 2) {
                val tip = shaft.last(); val prev = Geo.point(r.polyline, max(a, b - 4), cum)
                arrow = listOf(polyline(shaft, mapOf("part" to "shaft")))
                head = tip to Geo.bearing(prev, tip)
            }
            // The new road's name, a little way into it, clear of the arrow head.
            nextRoadName(m)?.let { nextRoad = Geo.point(r.polyline, min(end + 55, total), cum) to it }
        }
        setShape(style, "vela-turn-arrow", arrow)
        val headKey = head?.let { (t, b) -> fmt("%.6f,%.6f,%.0f", t.lat, t.lng, b) } ?: ""
        if (headKey != lastHeadKey) {
            lastHeadKey = headKey
            setShape(style, "vela-turn-head", head?.let { (t, b) -> listOf(point(t, mapOf("bearing" to b))) } ?: emptyList())
        }
        val nextRoadKey = nextRoad?.let { (at, name) -> fmt("%.6f,%.6f,%s", at.lat, at.lng, name) } ?: ""
        if (nextRoadKey != lastNextRoadKey) {
            lastNextRoadKey = nextRoadKey
            setShape(style, "vela-next-road", nextRoad?.let { (at, name) -> listOf(point(at, mapOf("label" to name))) } ?: emptyList())
        }
    }

    /**
     * C3 time bubbles for planning and live alternatives. The placement comes from the shared
     * [RouteLabelPlanner]; this renderer only supplies the projection and the tap fields.
     */
    private fun renderRouteLabels(style: Style) {
        val n = model.nav
        val d = model.directions
        val planning = n == null && d != null && !d.transit
        val live = n != null && n.alternativesOpen
        if (!planning && !live) {
            if (lastRouteLabelKey != "") {
                lastRouteLabelKey = ""
                setShape(style, "vela-route-bubbles", emptyList())
            }
            return
        }
        val routes: List<Pair<Route, Int>>
        val selectedId: String?
        val labels: (Route, Int) -> String
        if (planning) {
            val state = d ?: return
            routes = state.current.mapIndexed { i, r -> r to i }
            selectedId = state.route?.id
            labels = { route, _ -> Fmt.duration(route.durationSeconds) }
        } else {
            val nav = n ?: return
            val visible = NavAlternatives.visibleRoutes(
                open = nav.alternativesOpen,
                candidates = nav.alternativeCandidates,
            )
            val ahead = nav.progress?.alongMeters ?: 0.0
            val mainLine = if (ahead > 1.0)
                Geo.slice(nav.route.polyline, ahead, Geo.length(nav.route.polyline))
            else nav.route.polyline
            routes = listOf(nav.route.copy(polyline = mainLine) to -1) + visible.mapIndexed { i, r -> r to i }
            selectedId = nav.route.id
            labels = { route, i ->
                if (i < 0) Fmt.duration(nav.progress?.remainingSeconds ?: route.durationSeconds)
                else Fmt.duration(route.durationSeconds)
            }
        }
        val camera = model.map?.cameraPosition
        val bounds = model.map?.visibleBounds
        val key = RouteLabelCacheKey.build(
            routeIds = routes.map { it.first.id },
            labels = routes.map { labels(it.first, it.second) },
            selectedId = selectedId,
            previewIndex = n?.alternativePreviewIndex,
            center = camera?.target,
            zoom = camera?.zoom ?: 0.0,
            bearing = camera?.bearing ?: 0.0,
            tilt = camera?.tilt ?: 0.0,
            north = bounds?.latitudeNorth ?: 0.0,
            south = bounds?.latitudeSouth ?: 0.0,
            east = bounds?.longitudeEast ?: 0.0,
            west = bounds?.longitudeWest ?: 0.0,
            progressMeters = n?.progress?.alongMeters ?: 0.0,
        )
        if (key == lastRouteLabelKey) return
        lastRouteLabelKey = key
        val points = RouteLabelPlanner.plan(
            routes = routes.map { it.first },
            selectedId = selectedId,
            project = { p -> model.map?.toScreenLocation(p)?.let { it.x.toDouble() to it.y.toDouble() } },
        )
        val selectedLive = if (live) n?.alternativePreviewIndex else null
        val bubbles = routes.mapNotNull { (route, i) ->
            val spot = points[route.id] ?: return@mapNotNull null
            val selected = when {
                live && selectedLive != null -> i == selectedLive
                live -> i < 0
                else -> route.id == selectedId
            }
            point(spot, mapOf(
                "label" to labels(route, i),
                "sel" to if (selected) 1 else 0,
                "idx" to i,
                "nav" to if (live) 1 else 0,
            ))
        }
        setShape(style, "vela-route-bubbles", bubbles)
    }

    /** Stage I CP2: fuel bubbles on MapLibre from the shared planner (Apple parity). */
    private fun renderFuelLabels(style: Style) {
        val labels = model.fuelMapLabels
        val key = labels.joinToString(",") { it.id + ":" + it.selected + ":" + it.title }
        if (key == lastFuelLabelKey) return
        lastFuelLabelKey = key
        PerformanceProfiler.recordOverlayUpdate()
        setShape(style, "vela-fuel-bubbles", labels.map { label ->
            point(label.location, mapOf(
                "id" to label.placeId,
                "label" to label.title,
                "sel" to if (label.selected) 1 else 0,
            ))
        })
    }

    private fun renderPuck(style: Style) {
        if (model.nav != null) { lastPuckKey = "nav"; return }
        if (lastPuckKey == "") return
        setShape(style, NavGlide.PUCK, emptyList())
        lastPuckKey = ""
    }

    // Gestures

    /** A box 22 dp round a tapped spot, in dp on the screen. */
    private fun box(m: MapHandle, p: LatLng): FloatArray? {
        val pt = m.toScreenLocation(p) ?: return null
        val r = 22f
        return floatArrayOf(pt.x - r, pt.y - r, pt.x + r, pt.y + r)
    }

    private suspend fun MapHandle.at(b: FloatArray, vararg layers: String) = queryRenderedFeatures(b[0], b[1], b[2], b[3], *layers)

    private var lastLiveKey = ""
    /** The box the drawn live camera dots cover, so panning inside it redraws nothing. */
    private var liveCamBox: Box? = null

    /** Live camera dots for what's on screen (plus a margin), never while driving. */
    private fun renderLiveCams(m: MapHandle, style: Style) {
        val s = model.settings
        // Road cameras only from a city's zoom (there are thousands); webcams from a region's.
        val zoom = m.cameraPosition.zoom
        val roadNow = s.showsRoadCams && zoom >= LiveCams.ROAD_MIN_ZOOM
        val webNow = s.showsWebcams && zoom >= LiveCams.WEBCAM_MIN_ZOOM
        val on = model.nav == null && (roadNow || webNow)
        val b = m.visibleBounds ?: return
        val dLat = (b.latitudeNorth - b.latitudeSouth) * 0.5
        val dLng = (b.longitudeEast - b.longitudeWest) * 0.5
        val inside = liveCamBox?.let { b.latitudeSouth >= it.s && b.latitudeNorth <= it.n && b.longitudeWest >= it.w && b.longitudeEast <= it.e } ?: false
        // Switched on from Layers or Settings: ask for the cameras now, not only after the next pan.
        if (on) loadLiveCams(m)
        val key = "$on$roadNow$webNow${LiveCamStore.version}"
        if (key == lastLiveKey && (!on || inside)) return
        lastLiveKey = key
        liveCamBox = if (on) Box(b.latitudeSouth - dLat, b.longitudeWest - dLng, b.latitudeNorth + dLat, b.longitudeEast + dLng) else null
        val lb = liveCamBox
        val features = if (lb == null) emptyList() else
            LiveCamStore.cams(lb.s, lb.w, lb.n, lb.e, roadNow, webNow).map { c ->
                point(c.location, mapOf("id" to c.id, "icon" to if (c.source.isRoad) "livecam-road" else "livecam-web"))
            }
        setShape(style, "vela-livecams", features)
    }

    /** The road camera list (once a day) and Windy's webcams around what's on screen. */
    fun loadLiveCams(m: MapHandle) {
        val s = model.settings
        if (model.nav != null || !s.liveCams) return
        if (s.showsRoadCams || s.liveCamsOnRoute) LiveCamStore.ensureLoaded()
        if (!s.showsWebcams || m.cameraPosition.zoom < LiveCams.WEBCAM_MIN_ZOOM) return
        val b = m.visibleBounds ?: return
        val c = LatLng((b.latitudeSouth + b.latitudeNorth) / 2, (b.longitudeWest + b.longitudeEast) / 2)
        val span = LatLng(b.latitudeSouth, b.longitudeWest).distanceTo(LatLng(b.latitudeNorth, b.longitudeEast)) / 1000
        LiveCamStore.loadWindy(c, span)
    }

    private fun str(f: FoundFeature, k: String): String? = f.string(k)

    /**
     * C3 unified route tap: a label selects its own route, then the shared hit policy keeps the
     * selected route on a shared corridor and lets a clearly diverged alternative win.
     */
    private suspend fun routeTap(
        m: MapHandle,
        box: FloatArray,
        at: LatLng,
        nav: Navigator?,
        d: DirectionsState?,
    ): Boolean {
        val bubble = m.at(box, "vela-route-bubble-0", "vela-route-bubble-1").firstOrNull { it.has("idx") }
        if (bubble != null) {
            val idx = bubble.number("idx")?.toInt() ?: return false
            if (bubble.number("nav") == 1.0) {
                if (idx >= 0) {
                    // D2: a deliberate time-bubble tap adopts that candidate immediately.
                    haptic(); model.adoptAlternativeRouteAt(idx)
                } else {
                    // Tapping the current route's own time bubble returns to it.
                    model.clearAlternativePreview()
                }
                return true
            }
            if (d != null && idx in d.current.indices) {
                haptic(); model.selectRoute(idx)
            }
            return true
        }
        val altHits = m.at(
            box,
            "vela-route-alt",
            "vela-route-alt-edge",
            "vela-route-alt-diverged-edge",
            "vela-route-alt-diverged-line",
        ).filter { it.has("idx") }
        val mainHit = m.at(box, "vela-route-line", "vela-route-edge").isNotEmpty()
        if (altHits.isEmpty() && !mainHit) return false
        val mainRoute = nav?.route ?: d?.route
        val selectedMeters = mainRoute?.let {
            Geo.project(at, it.polyline, Geo.cumulative(it.polyline)).offset
        } ?: Double.POSITIVE_INFINITY
        val nearestAlt = altHits.mapNotNull { f ->
            val idx = f.number("idx")?.toInt() ?: return@mapNotNull null
            val route = if (nav != null) nav.alternativeCandidates.getOrNull(idx)?.route
            else d?.current?.getOrNull(idx)
            route?.let { idx to Geo.project(at, it.polyline, Geo.cumulative(it.polyline)).offset }
        }.minByOrNull { it.second }
        if (nearestAlt != null && !RouteHitTesting.prefersSelected(selectedMeters, nearestAlt.second)) {
            if (nav != null) {
                // D2: every distinct hit candidate goes to the atomic tap policy — one hit
                // adopts, several close hits open disambiguation instead of guessing.
                haptic()
                val tappedIds = altHits.mapNotNull { f -> f.number("idx")?.toInt() }
                    .distinct()
                    .mapNotNull { i -> nav.alternativeCandidates.getOrNull(i)?.candidateId }
                model.resolveAlternativeTap(tappedIds)
            } else if (d != null && nearestAlt.first in d.current.indices) {
                haptic(); model.selectRoute(nearestAlt.first)
            }
            return true
        }
        if (nav != null) {
            // The selected route owns this tap (shared corridor or its own line): return to it.
            if (mainHit && nav.alternativePreviewIndex != null) model.clearAlternativePreview()
            return true
        }
        if (mainHit) model.askAvoid(at)
        return true
    }

    /** A tap on the map: the thing tapped opens (looked up once the map says what's there). */
    fun tapped(at: LatLng) {
        val m = map ?: return
        if (!pressGate.tap(now())) return
        if (model.endpointPick != null) {
            model.onEndpointPickMapTap(at)
            return
        }
        if (model.completeMeasureWith(at)) return
        // Browse-mode map tap: restores pan-hidden chrome (separate from the transit eye).
        if (model.nav == null && model.directions == null) model.noteBrowseTap()
        scope.launch { tapped(m, at) }
    }

    private suspend fun tapped(m: MapHandle, at: LatLng): Boolean {
        val box = box(m, at) ?: return false
        m.at(box, "vela-transit-vehicles", "vela-transit-vehicles-stale").firstOrNull()?.let { f ->
            str(f, "id")?.let { id -> transitVehicleByPin(id) }?.let { v ->
                haptic(); model.selectVehicle(v); model.notice = transitVehicleNotice(v); return true
            }
        }
        // City dots are real stops: the same board a glyph tap opens, at city zoom.
        m.at(box, "vela-transit-dots").firstOrNull()?.let { f ->
            str(f, "id")?.let { id -> transitStopByPin(id) }?.let { stop ->
                haptic(); model.openTransitStopPlace(stop); return true
            }
        }
        m.at(box, "vela-transit-stops").firstOrNull()?.let { f ->
            str(f, "id")?.let { id -> transitStopByPin(id) }?.let { stop ->
                haptic(); model.openTransitStopPlace(stop); return true
            }
        }
        // A mapped signal is its own small target. Its title and source are shown on tap; the
        // symbol never claims a live light aspect or a lowered barrier.
        m.at(box, "vela-signals", "vela-rail-signals").firstOrNull()?.let { f ->
            val s = str(f, "id")?.let { knownSignal(it) }
            if (s != null) {
                haptic()
                // The browse banner has room for the source; navigation keeps its own instruction.
                if (model.nav == null) model.notice = "${s.kind.label} · ${s.source.attribution}"
                return true
            }
        }
        // F3: a tap on a shared corridor hit-tests every distinct service under the finger;
        // one service focuses directly, several open the compact chooser. Stops above
        // already won their tap, so this never steals a stop.
        if (model.settings.transitLines && model.transitLine == null && model.directions == null && model.nav == null) {
            val zoom = map?.cameraPosition?.zoom ?: 14.0
            val services = TransitCorridorPlanner.servicesAt(at, transitLineItems(), zoom)
            if (services.isEmpty()) {
                // F3 review: blank-map tap releases focus/chooser instead of trapping dimming.
                model.clearTransitLineFocus()
                model.dismissCorridorChoices()
            }
            if (services.isNotEmpty()) {
                haptic()
                if (services.size == 1) {
                    model.focusTransitLine(services.single())
                    val names = services.single().names.joinToString(" · ")
                    val modes = TransitLayers.lineModesLabel(services.single())
                    model.notice = if (modes.isEmpty()) names else "$names · $modes"
                } else {
                    model.showCorridorChoices(services)
                }
                return true
            }
        }
        if (model.transitLine != null) {
            val hit = m.at(box, "vela-selected").firstOrNull { str(it, "id")?.startsWith("transit-stop:") == true }
            val id = hit?.let { str(it, "id") }?.removePrefix("transit-stop:")
            if (id != null) {
                val state = model.transitLine
                val splitVisits = state?.exactSplit?.orderedStops?.takeIf { it.isNotEmpty() }?.let(TransitLayers::stopVisits)
                val visits = splitVisits ?: TransitLayers.tripStopVisits(state?.shownTrip, limit = 500)
                val visit = visits.firstOrNull { it.key == id }
                    ?: visits.firstOrNull { TransitLayers.tripStopKey(it.stop) == id }
                if (visit != null) {
                    haptic()
                    model.selectTransitStop(visit.stop, visit.occurrenceIndex)
                    return true
                }
            }
        }
        val nav = model.nav
        if (nav != null) {
            // Active guidance: only the alternatives sheet can consume a route/label tap. An
            // empty-map tap stays an empty-map tap, exactly as before C3.
            if (nav.alternativesOpen && routeTap(m, box, at, nav, model.directions)) return true
            return false
        }
        if (model.directions != null) {
            routeTap(m, box, at, null, model.directions)
            return true
        }
        // Police and crashes sit on top and never join a bubble: a tap that touches one opens it,
        // even with a bubble right next to it.
        m.at(box, "vela-waze").firstOrNull()?.let { f ->
            val id = str(f, "id")
            wazeAlerts.firstOrNull { it.id == id }?.let { haptic(); model.wazeInfo = it; return true }
        }
        // A numbered bubble: zoom in until it splits into its icons.
        m.at(box, "vela-waze-group-bubble", "vela-cameras-bubble", "vela-livecams-bubble").firstOrNull()?.let { f ->
            f.point?.let { p ->
                m.animateCamera(CameraUpdateFactory.newLatLngZoom(p, min(m.cameraPosition.zoom + 2, 15.0)))
                return true
            }
        }
        m.at(box, "vela-waze-group").firstOrNull()?.let { f ->
            val id = str(f, "id")
            wazeAlerts.firstOrNull { it.id == id }?.let { haptic(); model.wazeInfo = it; return true }
        }
        m.at(box, "vela-livecams").firstOrNull()?.let { f ->
            str(f, "id")?.let { LiveCamStore.cam(it) }?.let {
                haptic()
                model.liveCamRoute = emptyList()
                model.liveCam = it
                return true
            }
        }
        m.at(box, "vela-cameras").firstOrNull()?.let { f ->
            str(f, "surveillanceId")?.toLongOrNull()?.let { id -> surveillance[id]?.let { model.surveillanceInfo = it; return true } }
        }
        m.at(box, "vela-mine").firstOrNull()?.let { f ->
            str(f, "id")?.let { model.myPlace(it) }?.let { model.select(it); return true }
        }
        // The search pin nearest the finger, not just any in reach. Then, before the map's own place
        // names get a look-in, any result pin drawn within reach (one the map hid to avoid a pile-up
        // can still be under the finger), so a tap never opens a different shop of the same name.
        m.at(box, "vela-results").mapNotNull { f -> model.results.firstOrNull { it.id == str(f, "id") } }
            .minByOrNull { it.location.distanceTo(at) }?.let { model.select(it); return true }
        // Stage I CP2 review: during navigation a bubble tap only highlights (the sheet
        // previews from selectedFuelLabelId); browsing keeps select-place behaviour.
        m.at(box, "vela-fuel-bubbles").firstOrNull()?.let { f ->
            str(f, "id")?.let { id ->
                if (model.nav != null) {
                    model.selectFuelLabel(id)
                    return true
                }
                val place = model.results.firstOrNull { it.id == id } ?: model.fuelLabelPlaces[id]
                if (place != null) {
                    model.selectFuelLabel(id)
                    model.select(place)
                    return true
                }
            }
        }
        val tapPt = m.toScreenLocation(at)
        if (tapPt != null && model.results.isNotEmpty() && model.directions == null) {
            model.visibleResults.mapNotNull { r -> m.toScreenLocation(r.location)?.let { r to hypot(it.x - tapPt.x, it.y - tapPt.y) } }
                .filter { it.second < 26f }.minByOrNull { it.second }?.let { model.select(it.first); return true }
        }
        m.at(box, "poi_r1", "poi_r7", "poi_r20", "poi_transit", "airport").firstOrNull()?.let { poi ->
            val name = str(poi, "name:en") ?: str(poi, "name")
            if (name != null) {
                model.resolveTapped(name, poi.point ?: at)
                return true
            }
        }
        if (model.selected != null) model.closePlace()
        else if (model.results.isNotEmpty()) model.detent = SheetDetent.PEEK
        return true
    }

    /** A long press opens the pressed-point menu (B7); in navigation it opens the nav place context. */
    fun pressed(at: LatLng) {
        if (!pressGate.longPress(at, now())) return
        haptic(long = true)
        if (model.nav != null) model.openNavPlaceAt(at)
        else model.openPressedMenu(at)
    }

    private fun noteHeading(m: MapHandle) {
        val h = m.cameraPosition.bearing
        val north = (h % 360) == 0.0
        if (abs(h - model.mapHeading) > 2 || north != (model.mapHeading == 0.0)) model.mapHeading = if (north) 0.0 else h
    }
}

/** True when a stop is the ride's current or next call, preferring exact ids over names. */
internal fun journeyStopMatches(stop: TransitStop, status: TransitRideStatus?): Boolean {
    if (status == null) return false
    val current = if (status.currentStopId != null && stop.id != null) {
        status.currentStopId == stop.id
    } else stop.name == status.currentStopName
    val next = journeyStopIsNext(stop, status)
    return current || next
}

/** True when the stop is the next call, preferring exact ids over names. */
internal fun journeyStopIsNext(stop: TransitStop, status: TransitRideStatus?): Boolean {
    if (status == null) return false
    return if (status.nextStopId != null && stop.id != null) status.nextStopId == stop.id
    else stop.name == status.nextStopName
}
