package app.kite

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.kite.core.*
import app.kite.map.LatLngBounds
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Built once per settled transit view; pans/GPS ticks/Layers reuse the exact same list. */
private var transitOverlayCacheKey = ""
private var transitOverlayCache: List<MapPolylineItem> = emptyList()

/** J Block C3: memoized label plan + badge keys, keyed exactly like the overlay cache. */
private var transitLabelPlanCacheKey = ""
private var transitLabelPlanCache: List<TransitLineLabel> = emptyList()
private var transitBadgeKeysCache: Set<String> = emptySet()

/** F3: shift a part by a screen-space band offset, converted to metres at this zoom. */
private fun corridorOffsetPart(part: List<LatLng>, offsetPt: Double, zoom: Double): List<LatLng> {
    if (offsetPt == 0.0 || part.size < 2) return part
    val latRad = part.first().lat * kotlin.math.PI / 180.0
    // F3 review: carriageway-tight clamp (shared pure-core rule) — a band offset can
    // never displace a line onto a parallel street.
    val meters = TransitCorridorPlanner.geoOffsetMeters(offsetPt, zoom, part.first().lat)
    if (!meters.isFinite() || meters == 0.0) return part
    val cosLat = cos(latRad).coerceAtLeast(0.2)
    return part.mapIndexed { index, point ->
        val prev = part[maxOf(0, index - 1)]
        val next = part[minOf(part.lastIndex, index + 1)]
        val dx = (next.lng - prev.lng) * 111320.0 * cosLat
        val dy = (next.lat - prev.lat) * 110540.0
        val len = hypot(dx, dy)
        if (len < 1e-9) {
            point
        } else {
            val nx = -dy / len
            val ny = dx / len
            LatLng(
                point.lat + (ny * meters) / 110540.0,
                point.lng + (nx * meters) / (111320.0 * cosLat),
            )
        }
    }
}

private fun transitNetworkPolylines(
    lines: List<Transitous.Line>,
    dark: Boolean,
    cacheKey: String,
    colorMode: TransitLineColorMode,
    satellite: Boolean,
    zoom: Double,
    focusedLineKey: String?,
    enabledModes: Set<TransitFilterMode>,
    center: LatLng? = null,
): List<MapPolylineItem> {
    if (cacheKey == transitOverlayCacheKey) return transitOverlayCache
    val out = ArrayList<MapPolylineItem>()
    val street = TransitLayers.bandFor(zoom) == TransitZoomBand.STREET
    // J Block C4: Apple MapKit pays one renderer per overlay; cap the dense bus network
    // with the deterministic pure-core budget (focused > Metro > Tram > Train >
    // Trolleybus > Bus nearest the viewport centre). MapLibre is GPU-vector and keeps
    // its own fuller set through the same snapshot lines list filtering below.
    val budgetedLines = TransitOverlayBudget.selectLines(lines, focusedLineKey, center)
    val totalParts = TransitOverlayBudget.totalParts(budgetedLines)
    val denseNetwork = totalParts > TransitOverlayBudget.DENSE_THRESHOLD
    // F3: deterministic mode draw order (metro first … ferry last); merged multi-mode
    // lines expand into one band per active mode at street zoom so Bus never hides
    // under Tram, with cased emphasis below street zoom.
    for (band in TransitCorridorPlanner.bandsFor(budgetedLines, zoom, enabledModes = enabledModes)) {
        val line = band.line
        val style = TransitStyle.overviewLineStyle(line, colorMode, dark, satellite, modeOverride = band.mode)
        val key = TransitLayers.lineKey(line)
        val focused = focusedLineKey != null && key == focusedLineKey
        val alpha = when {
            focusedLineKey == null -> style.alpha
            focused -> 1.0
            else -> 0.22
        }
        val width = if (focused) style.width * 1.4 else style.width
        val offset = band.offsetPt
        // Single-mode lines carry band.mode == null; the dense-bus casing skip must still
        // recognize them through the line's primary mode.
        val effectiveMode = band.mode ?: TransitStyle.primaryMode(TransitLayers.modesOf(line), line.vehicle)
        val compositeCasing = !street && TransitLayers.modesOf(line).size > 1
        for ((partIndex, part) in TransitLayers.parts(line).withIndex()) {
            val coords = corridorOffsetPart(part, offset, zoom)
            val baseId = TransitLayers.partKey(line, partIndex, part) + "#" + (band.mode?.key ?: "line")
            // One policy for both engines: F3 overview colour/width/treatment (the native
            // host scales width by the shared RouteLineScale on zoom, so a settled view
            // never rebuilds for a pan or GPS tick).
            out += MapPolylineItem(
                id = baseId,
                coords = coords,
                colorHex = style.color,
                width = width,
                dashed = style.dashed,
                isAlternative = false,
                routeIndex = -1,
                revision = TransitLayers.partRevision(line, partIndex, part),
                alpha = alpha,
                // J Block C4: in a dense network, plain unfocused BUS parts skip the doubled
                // casing overlay (the Stage G legibility floor keeps the core readable);
                // focused lines and every non-bus mode keep their casing.
                casing = (style.casing || style.waterRoute || compositeCasing || focused) &&
                    !(denseNetwork && effectiveMode == TransitFilterMode.BUS && !focused),
                casingColorHex = style.casingColor,
                offsetPt = offset,
            )
            if (style.pairedEdge) {
                // Rail-tie accent: dashed sleeper stroke on the continuous slate core.
                out += MapPolylineItem(
                    id = "$baseId#rail",
                    coords = coords,
                    colorHex = style.casingColor,
                    width = width * 0.55,
                    dashed = true,
                    isAlternative = false,
                    routeIndex = -1,
                    revision = TransitLayers.partRevision(line, partIndex, part),
                    alpha = alpha * 0.85,
                    casing = false,
                    casingColorHex = 0L,
                    offsetPt = offset,
                )
            }
        }
    }
    transitOverlayCacheKey = cacheKey
    transitOverlayCache = out
    return out
}

/** The line roles actually drawn by both renderers. Widths are in MapKit points / MapLibre px. */
object MapLineStyle {
    /** Selected route cyan, tuned per basemap by the shared C3 policy. */
    const val ACTIVE_COLOR_LIGHT = RouteAlternativeStyle.SELECTED_LIGHT
    const val ACTIVE_COLOR_DARK = RouteAlternativeStyle.SELECTED_DARK
    const val ACTIVE_COLOR = ACTIVE_COLOR_LIGHT
    const val ACTIVE_WIDTH = RouteLineScale.NAVIGATION_CORE_WIDTH
    const val ACTIVE_ALPHA = 1.0
    /** Same core as guidance so preview → Start is one continuous stroke, never a width step. */
    const val PREVIEW_WIDTH = RouteLineScale.NAVIGATION_CORE_WIDTH
    const val DONE_COLOR = 0x64748BL
    /** Same core width as the active route: only colour/alpha marks progress, never a width step. */
    const val DONE_WIDTH = RouteLineScale.NAVIGATION_CORE_WIDTH
    const val DONE_ALPHA = 0.85
    const val ALT_WIDTH = RouteAlternativeStyle.ALT_WIDTH
    const val ALT_ALPHA = 1.0

    /** Casing paid by the native contract on top of a stroke's own width. */
    const val CASING_TOTAL = 2.2

    fun backdrop(dark: Boolean, satellite: Boolean = false): RouteBackdrop =
        RouteAlternativeStyle.backdrop(dark, satellite)

    /** First alternative violet, second contrasting blue, cycling for 3+. */
    fun alternativeColor(index: Int, backdrop: RouteBackdrop): Long =
        RouteAlternativeStyle.alternative(index, backdrop).core

    fun alternativeColor(index: Int, dark: Boolean, satellite: Boolean = false): Long =
        alternativeColor(index, backdrop(dark, satellite))

    fun alternativePreviewColor(index: Int, backdrop: RouteBackdrop): Long =
        RouteAlternativeStyle.alternativePreview(index, backdrop)

    fun alternativePreviewColor(index: Int, dark: Boolean, satellite: Boolean = false): Long =
        alternativePreviewColor(index, backdrop(dark, satellite))

    /** Compatibility for callers that only know the theme; index 0 keeps the violet hue. */
    fun alternativePreviewColor(dark: Boolean, satellite: Boolean = false): Long =
        alternativePreviewColor(0, backdrop(dark, satellite))

    const val HIGHLIGHT_COLOR = 0x009FF5L
    const val HIGHLIGHT_WIDTH = 8.6

    fun activeColor(backdrop: RouteBackdrop): Long = RouteAlternativeStyle.selected(backdrop).core
    fun activeColor(dark: Boolean, satellite: Boolean = false): Long = activeColor(backdrop(dark, satellite))

    fun selectedCasing(backdrop: RouteBackdrop): Long = RouteAlternativeStyle.selectedCasing(backdrop)
    fun selectedCasing(dark: Boolean, satellite: Boolean = false): Long = selectedCasing(backdrop(dark, satellite))

    fun alternativeCasing(backdrop: RouteBackdrop): Long = RouteAlternativeStyle.alternativeCasing(backdrop)
    fun alternativeCasing(dark: Boolean, satellite: Boolean = false): Long = alternativeCasing(backdrop(dark, satellite))

    fun divergedWidth(index: Int, backdrop: RouteBackdrop): Double =
        RouteAlternativeStyle.divergedWidth(index, backdrop)

    fun selectedWidth(backdrop: RouteBackdrop): Double = RouteAlternativeStyle.selected(backdrop).coreWidth
    fun alternativeWidth(backdrop: RouteBackdrop): Double = RouteAlternativeStyle.alternative(0, backdrop).coreWidth

    /** The casing width paired with [width] for this basemap. */
    fun casingWidth(width: Double, backdrop: RouteBackdrop): Double =
        width + RouteAlternativeStyle.casingExtra(backdrop)
}

/** Narrow pin descriptor shared between Kite's AppModel and native map renderers (Apple Maps / MapLibre). */
data class MapPinItem(
    val id: String,
    val lat: Double,
    val lng: Double,
    val title: String,
    val subtitle: String,
    val kind: String,
    val colorHex: Long,
    val selected: Boolean,
    /** A stale live vehicle is visually distinct and never labelled live. */
    val stale: Boolean = false,
)

/**
 * One symbol from the typed signal set. Apple keeps these in their own annotation dictionary, so a
 * Places switch, a camera refresh or a new search cannot remove or repaint them by accident.
 */
data class MapSignalItem(
    val id: String,
    val lat: Double,
    val lng: Double,
    /** Stable kind string: signal-traffic, signal-level-crossing, signal-railway-crossing, signal-railway. */
    val kind: String,
    val title: String,
    val subtitle: String,
    val colorHex: Long,
    val priority: Int,
    val revision: Long,
)

/** Narrow polyline descriptor for routes, alternatives and transit legs. */
data class MapPolylineItem(
    val id: String,
    val coords: List<LatLng>,
    val colorHex: Long,
    val width: Double,
    val dashed: Boolean,
    /** Planned walking legs use true round dots; approximate rides keep normal dashes. */
    val dotted: Boolean = false,
    val isAlternative: Boolean,
    val routeIndex: Int,
    /**
     * Geometry identity, independent of progress. Equal id and point count
     * may still describe a new road after a reroute.
     */
    val revision: Long = 0L,
    /** Paint opacity for this role (driven part faded, alternative dimmed, active line opaque). */
    val alpha: Double = 1.0,
    /** Draw a thin contrast casing under the core. */
    val casing: Boolean = false,
    /** Casing paint; 0 keeps the route renderer's dark default. Transit uses a light casing on dark. */
    val casingColorHex: Long = 0L,
    /** Fractional vertex positions, independent of geometry identity. Negative end = entire line. */
    val startVertex: Double = 0.0,
    val endVertex: Double = -1.0,
    /**
     * E1 geometry-only identity, separate from paint [revision]: when this is unchanged the
     * native host may repaint in place (severity color/alpha) without detaching the polyline.
     * 0 = not tracked (ordinary replacement rules apply).
     */
    val geometryRevision: Long = 0L,
    /**
     * F3 screen-space band offset in points applied by the contract when building the
     * item (MapKit strokes have no native line-offset; the shared contract geo-shifts by
     * the equivalent metres at the settled zoom, keeping lines on their street).
     */
    val offsetPt: Double = 0.0,
)

/** Geometry cache: cumulative distances and a cheap full-geometry hash for one route revision. */
private class RouteGeometry(val routeId: String, val count: Int, val cum: DoubleArray, val hash: Long) {
    val total: Double get() = if (cum.isEmpty()) 0.0 else cum[cum.size - 1]
}

private var timeLabelKey = ""
private var timeLabelPoints = emptyMap<String, LatLng>()
/** Diverged stretches by alternative route id; route ids are unique per plan/geometry. */
private var divergenceKey = ""
private var divergenceByRoute = emptyMap<String, List<List<LatLng>>>()
private var geometryCache: RouteGeometry? = null
/**
 * One stable traveled boundary across progress noise; reset by route/geometry identity.
 * Stage C: the rendered cut is quantized (5 m, the same quantum MapLibre uses), so a
 * progress-only tick never changes either slice's revision identity between crossings.
 */
private val traveledProgressHold = RouteProgressHold(quantumMeters = 5.0)
private var lastFeedLog: String? = null
private var lastRouteLog: String? = null
private var lastSignalLog: String? = null

private fun inside(b: LatLngBounds?, p: LatLng, margin: Double = 0.08): Boolean {
    if (b == null) return true
    val dLat = (b.latitudeNorth - b.latitudeSouth) * margin
    val dLng = (b.longitudeEast - b.longitudeWest) * margin
    return p.lat in (b.latitudeSouth - dLat)..(b.latitudeNorth + dLat) &&
        p.lng in (b.longitudeWest - dLng)..(b.longitudeEast + dLng)
}

private fun geometryFor(route: Route): RouteGeometry {
    val revision = Geo.revision(route.polyline)
    val cached = geometryCache
    if (cached != null && cached.routeId == route.id && cached.count == route.polyline.size && cached.hash == revision) return cached
    val g = RouteGeometry(route.id, route.polyline.size, Geo.cumulative(route.polyline), revision)
    geometryCache = g
    return g
}

/** Revision of a sliced part of [g]: identifies the source route, the driven offset and the cut. */
private fun sliceRevision(g: RouteGeometry, from: Double, to: Double) = Geo.sliceRevision(g.hash, from, to)

/** Renderer-neutral role/revision view of a polyline for the shared overlay planner. */
private fun MapPolylineItem.overlayLine(): MapOverlayLine = MapOverlayLine(
    id = id,
    role = MapOverlayPlanner.roleOf(id),
    revision = revision,
    pointCount = coords.size,
    geometryValid = coords.all { it.lat.isFinite() && it.lng.isFinite() },
)

/**
 * Normalize ids, dead geometry and the draw-order roles once in shared code. The native Apple host
 * mirrors these rules so a malformed/late snapshot cannot reach an index-based overlay operation:
 * alternatives stay below the one active route, traffic above it, maneuver highlight on top.
 */
/**
 * Casings are separate native polylines, never a custom raster draw pass. MapKit can therefore
 * keep its Metal vector renderer and a 3D-pitched bend has one uniform width at every tile LOD.
 */
private fun withNativeCasings(items: List<MapPolylineItem>, casingExtra: Double = MapLineStyle.CASING_TOTAL): List<MapPolylineItem> {
    val out = ArrayList<MapPolylineItem>(items.size + 4)
    for (item in items) {
        if (item.casing && !item.dashed && item.coords.size >= 2) {
            out += item.copy(
                id = MapOverlayPlanner.casingId(item.id),
                colorHex = item.casingColorHex.takeIf { it != 0L } ?: 0x050505L,
                width = item.width + casingExtra,
                // Keep the intended translucent native border instead of a solid black edge.
                alpha = item.alpha * (if (item.casingColorHex != 0L) 0.72 else 0.52),
                isAlternative = false,
                routeIndex = -1,
                casing = false,
                casingColorHex = 0L,
            )
        }
        out += item.copy(casing = false, casingColorHex = 0L)
    }
    return out
}

private fun normalizeOverlayPolylines(items: List<MapPolylineItem>): List<MapPolylineItem> {
    if (items.isEmpty()) return items
    // overlayLine() performs the single finite-coordinate scan through geometryValid.
    val drawable = items.filter { item -> item.id.isNotBlank() && item.coords.size >= 2 }
    if (drawable.isEmpty()) return emptyList()
    // Key matches the planner's identity: id + revision + point count. Equal keys keep the later
    // snapshot entry, exactly like the planner's deterministic duplicate rule.
    val byKey = drawable.associateBy { Triple(it.id, it.revision, it.coords.size) }
    return MapOverlayPlanner.normalize(drawable.map { it.overlayLine() }).mapNotNull { spec ->
        byKey[Triple(spec.id, spec.revision, spec.pointCount)]
    }
}

/** Immutable snapshot rendered by the native iOS Apple Maps host from the single AppModel state. */
data class MapRenderSnapshot(
    val dark: Boolean,
    val satellite: Boolean,
    /** H3: non-null key shared with MapLibre: classic, arrow_3d, car or walking_compass. */
    val locationMarkerStyle: String,
    val satelliteLabels: Boolean,
    val realisticTerrain: Boolean,
    val mutedBasemap: Boolean,
    val showTraffic: Boolean,
    val hasUserLocation: Boolean,
    val userLat: Double,
    val userLng: Double,
    val hasUserHeading: Boolean,
    val userHeading: Double,
    /** A cached/last-known dot must never look like a live "here now" position. */
    val userStale: Boolean,
    /** Compass cone for ordinary browsing; absent during navigation and with a poor compass. */
    val hasUserCone: Boolean,
    val userConeHeading: Double,
    val userConeOpacity: Double,
    /** Passive Apple POIs, independent of explicitly selected results and transit layers. */
    val showApplePoi: Boolean,
    /**
     * Reserved for a future authoritative native-stop replacement. The public MapKit API cannot
     * prove completeness, so production keeps native transit POIs visible (possible duplicates).
     */
    val hideAppleTransitPoi: Boolean = false,
    val navigating: Boolean,
    val polylines: List<MapPolylineItem>,
    val pins: List<MapPinItem>,
    /** Typed road/rail signals, kept apart from ordinary pins so their lifecycle is independent. */
    val signals: List<MapSignalItem> = emptyList(),
    /** Identity of the complete rendered signal set, independent of count and first point. */
    val signalsRevision: Long = 0L,
    /**
     * Monotonic snapshot ticket assigned by [app.kite.AppleMapView]. A native host may reject a
     * late/out-of-order snapshot; 0 means "unspecified" for tests and pure callers.
     */
    val generation: Long = 0L,
)

/** Projects Kite's single [AppModel] + [AppSettings] + [LocationService] state into a renderer-neutral snapshot. */
fun buildMapRenderSnapshot(model: AppModel, dark: Boolean, fix: Fix?): MapRenderSnapshot {
    PerformanceProfiler.recordSnapshotBuilt()
    val s = model.settings
    val nav = model.nav
    val dir = model.directions
    val navigating = nav != null
    val polylines = mutableListOf<MapPolylineItem>()
    val pins = mutableListOf<MapPinItem>()
    val signalItems = mutableListOf<MapSignalItem>()
    var signalsRevision = 0L
    var routeTrafficIntervals: List<RouteTrafficInterval> = emptyList()

    // C3: the selected route is cyan; alternatives alternate violet / contrasting blue. Every
    // core is paired with a casing tuned for the actual basemap, including satellite imagery.
    val backdrop = MapLineStyle.backdrop(dark, s.satellite)
    val routeColor = MapLineStyle.activeColor(backdrop)
    val cameraZoom = model.map?.cameraPosition?.zoom ?: 0.0
    val viewport = model.map?.visibleBounds
    val center = model.map?.cameraPosition?.target

    // 0. Shared transit geometry under everything else. It is the same provider feed MapLibre
    // draws, not a separately fetched Apple layer; no line joins two branches into one connector.
    if (s.transitLines && cameraZoom >= 10.0 && (nav == null || model.transitJourney != null)) {
        val lines = model.kiteMap?.transitLineItems().orEmpty()
        // The settled view key is produced by KiteMap; cached MapPolylineItems make pans, GPS
        // ticks and Layers opens allocation-free instead of rebuilding/hashing every part.
        // F3: palette/theme/satellite/zoom-band/focus/suppression all invalidate the cache
        // immediately; GPS ticks and same-band pans over the same settled lines do not.
        val cacheKey = "${model.kiteMap?.transitLinesVersion ?: 0}:" +
            "${model.kiteMap?.transitLineViewKey().orEmpty()}:${lines.size}:" +
            TransitCorridorPlanner.cacheKey(
                lines, s.transitLineColorMode, dark, s.satellite, cameraZoom,
                focusedLineKey = model.transitFocusedLineKey,
                suppressed = model.transitLine != null,
            // J Block C3: coarse STREET zoom bucket (2x steps) so pinch zoom z14-z18 does
            // not invalidate/rebuild the whole bus network cache per integer zoom.
            ) + ":" + if (TransitLayers.bandFor(cameraZoom) == TransitZoomBand.STREET) (cameraZoom / 2.0).toInt() else 0
        polylines += transitNetworkPolylines(
            lines, dark, cacheKey,
            colorMode = s.transitLineColorMode,
            satellite = s.satellite,
            zoom = cameraZoom,
            focusedLineKey = model.transitFocusedLineKey,
            enabledModes = s.transitFilterModes,
            center = center,
        )
        // Line names from the one policy: trunk labels at city overview, every capped label
        // from street zoom, one pin per real name on a shared corridor, anchored by arc length.
        // The plan is a pure function of the settled line list + zoom band, so pans reuse it.
        // F3 city scale additionally reduces repetitive corridor badges to one per mode.
        // J Block C3: memoized with the same settled-view key as the overlay cache —
        // pans/GPS ticks at unchanged zoom reuse the identical plan (no per-snapshot work).
        if (cacheKey != transitLabelPlanCacheKey) {
            transitLabelPlanCacheKey = cacheKey
            transitLabelPlanCache = TransitLayers.lineLabelPlan(lines, cameraZoom)
            transitBadgeKeysCache = TransitCorridorPlanner.visibleBadgeKeys(lines, cameraZoom)
        }
        val badgeKeys = transitBadgeKeysCache
        for (label in transitLabelPlanCache) {
            val line = label.line
            if (TransitLayers.lineKey(line) !in badgeKeys) continue
            pins += MapPinItem(
                id = "transit-line-label:${TransitLayers.lineKey(line)}:${label.name}",
                lat = label.anchor.lat, lng = label.anchor.lng,
                title = label.name.take(24),
                subtitle = TransitLayers.lineModesLabel(line),
                kind = "transit-line-label",
                colorHex = TransitStyle.overviewLineStyle(line, s.transitLineColorMode, dark, s.satellite).color,
                selected = false,
            )
        }
        // City overview: high-priority stations (interchange/endpoint on a drawn line) as small
        // dots on their own lines, from stops already held (route-owned identity first). The
        // native host renders these as plain dots; tapping one opens the same stop board.
        if (TransitLayers.dotsAllowed(cameraZoom, s.transitLines)) {
            val byKey = lines.associateBy { TransitLayers.lineKey(it) }
            model.kiteMap?.lineDotItems().orEmpty()
                .filter { inside(viewport, it.stop.location) }
                .forEach { marker ->
                    val stop = marker.stop
                    val color = marker.primaryLineKey?.let { byKey[it] }
                        ?.let { TransitStyle.overviewLineStyle(it, s.transitLineColorMode, dark, s.satellite).color }
                        ?: TransitLayers.stopGlyph(stop.modes).color
                    pins += MapPinItem(
                        id = stop.pinId,
                        lat = stop.location.lat, lng = stop.location.lng,
                        title = stop.name,
                        subtitle = listOf(stop.provider.label, TransitLayers.stopModesLabel(stop.modes)).joinToString(" · "),
                        kind = "transit-stop-dot",
                        colorHex = color,
                        selected = false,
                    )
                }
        }
        // Exact line-owned stops are part of Lines when the standalone Stops switch is off.
        if (!s.transitStops && model.transitLine == null) {
            val stops = if (s.transitFilterModes.isEmpty()) emptyList() else
                model.kiteMap?.lineOwnedStopItems().orEmpty().filter { inside(viewport, it.location) }
            val labelLimit = TransitLayers.stopLabelLimitForZoom(cameraZoom)
            for ((index, stop) in stops.withIndex()) {
                val glyph = TransitLayers.stopGlyph(stop.modes)
                pins += MapPinItem(
                    id = stop.pinId,
                    lat = stop.location.lat, lng = stop.location.lng,
                    title = stop.name,
                    subtitle = listOf(stop.provider.label, TransitLayers.stopModesLabel(stop.modes)).joinToString(" · "),
                    kind = glyph.key,
                    colorHex = glyph.color,
                    selected = false,
                )
                if (index < labelLimit) {
                    pins += MapPinItem(
                        id = "transit-stop-label:${stop.provider.key}:${stop.id}",
                        lat = stop.location.lat, lng = stop.location.lng,
                        title = stop.name, subtitle = "",
                        kind = "transit-stop-label",
                        colorHex = glyph.color,
                        selected = false,
                    )
                }
            }
        }
    }

    // 0b. G16 GPX preview: dashed purple segments (breaks preserved, route-only `<rte>` included)
    // + waypoint pins.
    model.gpxPreview?.let { doc ->
        doc.drawableSegments.forEachIndexed { index, segment ->
            if (segment.size >= 2) {
                polylines += MapPolylineItem(
                    id = "gpx-preview-$index",
                    coords = segment.map { it.point },
                    colorHex = 0x9333EAL,
                    width = 3.0,
                    dashed = true,
                    isAlternative = false,
                    routeIndex = -1,
                    revision = Geo.revision(segment.map { it.point }),
                    alpha = 0.95,
                )
            }
        }
        doc.waypoints.forEachIndexed { index, waypoint ->
            pins += MapPinItem(
                id = "gpx-wpt-$index",
                lat = waypoint.point.lat,
                lng = waypoint.point.lng,
                title = waypoint.name.orEmpty(),
                subtitle = "",
                kind = "transit-stop-dot",
                colorHex = 0x9333EAL,
                selected = false,
            )
        }
    }

    // 1. Routes (full transit line detail, active navigation, route preview alternatives, or transit trip legs).
    val lineTrip = if (nav == null) model.transitLine?.shownTrip else null
    val pickedTrip = if (nav == null && lineTrip == null) dir?.pickedTrip else null
    fun addTransitTrip(trip: TransitTrip, prefix: String, context: Boolean) {
        trip.legs.forEachIndexed { idx, leg ->
            val path = TransitGeometry.mapPath(leg) ?: return@forEachIndexed
            val approximate = TransitGeometry.isApproximate(leg)
            polylines += MapPolylineItem(
                id = "$prefix-$idx",
                coords = path,
                colorHex = if (leg.isWalk) TransitStyle.mapColor(null, TransitLeg.Vehicle.WALK, dark)
                    else TransitStyle.mapColor(leg, dark),
                width = TransitStyle.width(context, leg.isWalk, approximate),
                dashed = TransitStyle.dashed(leg.isWalk, approximate),
                dotted = leg.isWalk,
                isAlternative = false,
                routeIndex = -1,
                revision = Geo.revision(path),
                alpha = TransitStyle.alpha(leg.isWalk, approximate),
            )
        }
    }
    if (pickedTrip != null) {
        addTransitTrip(pickedTrip, "transit", context = false)
    } else if (lineTrip != null) {
        // F2 exact departure: quiet before-path + emphasized onward path with direction
        // chevrons (pins below); planner trips keep the ordinary whole-leg paint.
        val lineState = model.transitLine
        val split = lineState?.exactSplit?.takeIf { it.geometryAvailable }
        if (lineState?.boarding != null && split != null) {
            val boardingRide = TransitExactTripPolicy.resolveRide(lineTrip, lineState.boarding, lineState.boarding.tripId).ride
            lineTrip.legs.forEachIndexed { idx, leg ->
                val approximate = TransitGeometry.isApproximate(leg)
                if (boardingRide != null && leg === boardingRide) {
                    val baseWidth = TransitStyle.width(true, leg.isWalk, approximate)
                    val color = TransitStyle.mapColor(leg, dark)
                    if (!lineState.fromThisStop && split.beforePath.size >= 2) {
                        polylines += MapPolylineItem(
                            id = "line-exact-before-$idx", coords = split.beforePath, colorHex = color,
                            width = baseWidth * 0.6, dashed = approximate, isAlternative = false,
                            routeIndex = -1, revision = Geo.revision(split.beforePath),
                            alpha = TransitStyle.alpha(leg.isWalk, approximate) * 0.5,
                        )
                    }
                    if (split.onwardPath.size >= 2) {
                        polylines += MapPolylineItem(
                            id = "line-exact-onward-$idx", coords = split.onwardPath, colorHex = color,
                            width = baseWidth * 1.35, dashed = approximate, isAlternative = false,
                            routeIndex = -1, revision = Geo.revision(split.onwardPath),
                            alpha = TransitStyle.alpha(leg.isWalk, approximate),
                            casing = true,
                        )
                    }
                } else {
                    val path = TransitGeometry.mapPath(leg) ?: return@forEachIndexed
                    polylines += MapPolylineItem(
                        id = "line-$idx", coords = path,
                        colorHex = if (leg.isWalk) TransitStyle.mapColor(null, TransitLeg.Vehicle.WALK, dark)
                        else TransitStyle.mapColor(leg, dark),
                        width = TransitStyle.width(true, leg.isWalk, approximate),
                        dashed = TransitStyle.dashed(leg.isWalk, approximate),
                        dotted = leg.isWalk, isAlternative = false, routeIndex = -1,
                        revision = Geo.revision(path),
                        alpha = TransitStyle.alpha(leg.isWalk, approximate),
                    )
                }
            }
        } else {
            addTransitTrip(lineTrip, "line", context = true)
        }
    } else {
        val mainRoute = nav?.route ?: dir?.route
        data class PreviewAlternative(val index: Int, val route: Route, val color: Long, val explicit: Boolean)
        val alternatives = if (nav == null && dir != null) {
            dir.current
                .mapIndexedNotNull { idx, r -> if (r.id == mainRoute?.id) null else idx to r }
                .mapIndexed { order, (idx, r) ->
                    PreviewAlternative(idx, r, MapLineStyle.alternativeColor(order, backdrop), explicit = false)
                }
        } else {
            val preview = nav?.alternativePreviewIndex
            NavAlternatives.visibleRoutes(
                open = nav?.alternativesOpen == true,
                candidates = nav?.alternativeCandidates.orEmpty(),
            ).mapIndexed { idx, route ->
                val selected = preview == idx
                PreviewAlternative(
                    idx, route,
                    if (selected) MapLineStyle.alternativePreviewColor(idx, backdrop)
                    else MapLineStyle.alternativeColor(idx, backdrop),
                    explicit = true,
                )
            }
        }

        // The selected planning route keeps its time bubble even when there is no alternative;
        // live labels appear only alongside the alternative sheet, matching MapLibre.
        if (mainRoute != null && (nav == null || alternatives.isNotEmpty())) {
            val compared = listOfNotNull(mainRoute) + alternatives.map { it.route }
            val visible = compared.map { route ->
                if (nav != null && route.id == mainRoute.id)
                    route.copy(polyline = Geo.slice(route.polyline, nav.progress?.alongMeters ?: 0.0, Geo.length(route.polyline)))
                else route
            }.filter { it.polyline.size >= 2 }
            // C3: one shared collision-aware placement for both renderers. The cache key is
            // coarse (half-zoom, 15° angles, quarter-viewport pan) so a smooth pan/GPS tick does
            // not re-project every route at 60fps.
            val labels = visible.map { route ->
                val seconds = if (nav != null && route.id == mainRoute.id)
                    nav.progress?.remainingSeconds ?: route.durationSeconds
                else route.durationSeconds
                Fmt.duration(seconds)
            }
            val labelKey = RouteLabelCacheKey.build(
                routeIds = visible.map { it.id },
                labels = labels,
                selectedId = mainRoute.id,
                previewIndex = nav?.alternativePreviewIndex,
                center = center,
                zoom = cameraZoom,
                bearing = model.map?.cameraPosition?.bearing ?: 0.0,
                tilt = model.map?.cameraPosition?.tilt ?: 0.0,
                north = viewport?.latitudeNorth ?: 0.0,
                south = viewport?.latitudeSouth ?: 0.0,
                east = viewport?.longitudeEast ?: 0.0,
                west = viewport?.longitudeWest ?: 0.0,
                progressMeters = nav?.progress?.alongMeters ?: 0.0,
            )
            if (labelKey != timeLabelKey) {
                timeLabelKey = labelKey
                timeLabelPoints = RouteLabelPlanner.plan(
                    routes = visible,
                    selectedId = mainRoute.id,
                    project = { p ->
                        model.map?.toScreenLocation(p)?.let { it.x.toDouble() to it.y.toDouble() }
                    },
                )
            }
            compared.forEach { route ->
                val point = timeLabelPoints[route.id] ?: return@forEach
                val alt = alternatives.firstOrNull { it.route.id == route.id }
                val seconds = if (alt == null) nav?.progress?.remainingSeconds ?: route.durationSeconds else route.durationSeconds
                pins += MapPinItem("route-time:${route.id}", point.lat, point.lng,
                    Fmt.duration(seconds), "", "route-time", alt?.color ?: routeColor, alt == null)
            }
        }
        alternatives.forEach { alt ->
            val route = alt.route
            if (route.polyline.size >= 2) {
                // Emphasise only the stretch that leaves the selected route. The accepted route
                // geometry, progress slices and lanes are untouched. The split is cached for the
                // life of this route set, so a GPS tick cannot re-project thousands of vertices.
                if (mainRoute != null) {
                    val divKey = mainRoute.id + "|" + alternatives.joinToString("|") { "${it.route.id}:${it.index}" }
                    if (divKey != divergenceKey) {
                        divergenceKey = divKey
                        divergenceByRoute = alternatives.associate { a ->
                            a.route.id to RouteDivergence.segments(a.route.polyline, mainRoute.polyline)
                        }
                    }
                    divergenceByRoute[route.id].orEmpty().forEachIndexed { n, part ->
                        polylines += MapPolylineItem(
                            id = "alt-diverged-${route.id}-$n",
                            coords = part,
                            colorHex = alt.color,
                            width = MapLineStyle.divergedWidth(alt.index, backdrop),
                            dashed = false,
                            isAlternative = true,
                            routeIndex = alt.index,
                            casing = true,
                            casingColorHex = MapLineStyle.alternativeCasing(backdrop),
                            revision = Geo.revision(part),
                            alpha = 1.0,
                        )
                    }
                }
                polylines += MapPolylineItem(
                    id = if (alt.explicit) "alt-nav-${route.id}" else "alt-${route.id}",
                    coords = route.polyline,
                    colorHex = alt.color,
                    width = when {
                        alt.explicit && nav?.alternativePreviewIndex == alt.index -> MapLineStyle.ALT_WIDTH + 0.7
                        alt.explicit -> MapLineStyle.ALT_WIDTH + 0.4
                        else -> MapLineStyle.ALT_WIDTH
                    },
                    dashed = false,
                    isAlternative = true,
                    routeIndex = alt.index,
                    casing = true,
                    casingColorHex = MapLineStyle.alternativeCasing(backdrop),
                    revision = Geo.revision(route.polyline),
                    alpha = if (alt.explicit && nav?.alternativePreviewIndex == alt.index) 0.98 else MapLineStyle.ALT_ALPHA,
                )
            }
        }

        if (mainRoute != null && mainRoute.polyline.size >= 2) {
            val geo = geometryFor(mainRoute)
            val total = geo.total
            // Optional faster route: subtle dashed grey under the active blue, never confused with
            // the cyan maneuver preview or with the accepted line.
            val offered = if (nav != null && nav.fasterOffer != null) nav.fasterGeometry else null
            if (offered != null && offered.size >= 2) {
                polylines += MapPolylineItem(
                    id = "faster-offer",
                    coords = offered,
                    colorHex = if (dark) 0x94A3B8L else 0x64748BL,
                    width = 4.8,
                    dashed = true,
                    isAlternative = true,
                    routeIndex = -1,
                    revision = Geo.revision(offered),
                    alpha = 0.55,
                )
            }
            val rawFrom = nav?.progress?.alongMeters ?: 0.0
            // A stable cut means a tiny progress jitter cannot recreate both the gray done slice
            // and the blue ahead slice. A route/geometry identity change or arrival rebases the
            // anchor; both slices below consume the same value, so their join is exact.
            val arrived = nav?.arrived == true
            val from = when {
                nav == null || arrived -> {
                    traveledProgressHold.reset()
                    rawFrom.coerceIn(0.0, max(0.0, total - 0.5))
                }
                else -> traveledProgressHold.update("${mainRoute.id}:${geo.hash}", rawFrom, total)
            }
            // Keep both native vectors attached for the lifetime of the route.
            // Only their shared trim point moves. Never detach a stroke at a GPS tick.
            val cut = Geo.vertexAt(geo.cum, if (arrived) max(0.0, total - 30.0) else from)
            if (nav != null && cut > 0.0) {
                polylines += MapPolylineItem(
                    id = "route-done", coords = mainRoute.polyline,
                    colorHex = MapLineStyle.DONE_COLOR, width = MapLineStyle.DONE_WIDTH,
                    dashed = false, isAlternative = false, routeIndex = -1,
                    revision = geo.hash, alpha = MapLineStyle.DONE_ALPHA,
                    casing = true, endVertex = cut,
                )
            }
            // Solid Aurora blue core for both driving and walking (R03/R08/R09). Width is in MapKit
            // points, not MapLibre pixels: 6.7 pt plus the coherent native casing matches the
            // reference line at the same pedestrian scale on a 2x/3x phone.
            val activeWidth = when {
                mainRoute.colorHex != null -> TransitStyle.ACTIVE_RIDE_WIDTH
                navigating -> MapLineStyle.ACTIVE_WIDTH
                else -> MapLineStyle.PREVIEW_WIDTH
            }
            if (cut < mainRoute.polyline.lastIndex) {
                polylines += MapPolylineItem(
                    id = "route-main-${mainRoute.id}",
                    coords = mainRoute.polyline,
                    startVertex = cut,
                    colorHex = mainRoute.colorHex ?: routeColor,
                    width = activeWidth,
                    dashed = false,
                    isAlternative = false,
                    routeIndex = dir?.selected ?: 0,
                    revision = geo.hash,
                    alpha = MapLineStyle.ACTIVE_ALPHA,
                    casing = true,
                    casingColorHex = MapLineStyle.selectedCasing(backdrop),
                )
            }
            // Measured route traffic replaces the entire active core across its interval. The
            // shared slicer clips to the untraveled part and resolves overlaps by severity; an
            // Apple/Valhalla route without measured spans draws no invented colours.
            val intervals = if (s.traffic && mainRoute.mode == TravelMode.DRIVE && mainRoute.colorHex == null) {
                RouteTraffic.intervals(mainRoute).filter { it.endMeters > from + 1.0 }
            } else emptyList()
            routeTrafficIntervals = intervals
            val trafficRevision = RouteTraffic.trafficRevision(mainRoute)
            intervals.forEach { interval ->
                val piece = Geo.slice(mainRoute.polyline, interval.startMeters, interval.endMeters, geo.cum)
                if (piece.size >= 2) {
                    // E1: casing=true expands to a casing:traffic-* partner at rank 39 (above
                    // the active route, below this core) via withNativeCasings; geometryRevision
                    // is geometry-only so a severity-only refresh repaints in place.
                    polylines += MapPolylineItem(
                        id = "traffic-${interval.startMeters}-${interval.endMeters}",
                        startVertex = if (from <= interval.startMeters) 0.0 else
                            Geo.vertexAt(Geo.cumulative(piece), from - interval.startMeters),
                        coords = piece,
                        colorHex = RouteTraffic.colorHex(interval.level),
                        width = activeWidth,
                        dashed = false,
                        isAlternative = false,
                        routeIndex = -1,
                        revision = RouteTraffic.intervalRevision(geo.hash, trafficRevision, interval),
                        alpha = 1.0,
                        casing = true,
                        casingColorHex = MapLineStyle.selectedCasing(backdrop),
                        geometryRevision = Geo.sliceRevision(geo.hash, interval.startMeters, interval.endMeters),
                    )
                }
            }
            // Previewed junction: a short, wider cyan overlay on the actual turn geometry. Separate
            // id and layer from the live route so a swipe never changes the accepted route.
            val previewAt = model.previewIndex
                ?.takeIf {
                    nav != null && model.previewRouteId == mainRoute.id &&
                        model.previewRouteGeneration == nav.routeGeneration
                }
                ?.let { mainRoute.maneuvers.getOrNull(it) }
            if (previewAt != null) {
                val projected = Geo.projectNear(previewAt.location, mainRoute.polyline, geo.cum, previewAt.alongMeters, 90.0)
                val anchor = (if (projected.offset <= 35.0) projected.along else previewAt.alongMeters).coerceIn(0.0, total)
                val piece = Geo.slice(mainRoute.polyline, max(0.0, anchor - 45.0), min(total, anchor + 70.0), geo.cum)
                if (piece.size >= 2) {
                    polylines += MapPolylineItem(
                        id = "preview-highlight",
                        coords = piece,
                        colorHex = MapLineStyle.HIGHLIGHT_COLOR,
                        width = MapLineStyle.HIGHLIGHT_WIDTH,
                        dashed = false,
                        isAlternative = false,
                        routeIndex = -1,
                        revision = sliceRevision(geo, max(0.0, anchor - 45.0), min(total, anchor + 70.0)),
                        alpha = 0.95,
                        casing = true,
                    )
                }
            }
        }
    }

    // 1b. Every ordered stop of the full service: stable ids, platform and times stay in the model.
    if (lineTrip != null) {
        val lineState = model.transitLine
        val selectedStop = lineState?.selectedStopId
        val selectedOccurrence = lineState?.selectedStopOccurrence
        val glyph = TransitLayers.stopGlyphForLegs(lineTrip.rides)
        val split = lineState?.exactSplit
        // F2: ordered visits preserve loop occurrences; each visit gets its own key so selecting
        // the second visit never aliases the first pin.
        val visits = split?.orderedStops?.takeIf { it.isNotEmpty() }?.let(TransitLayers::stopVisits)
            ?: TransitLayers.tripStopVisits(lineTrip)
        fun sameCall(a: TransitStop, b: TransitStop): Boolean =
            a.sequence == b.sequence && (a.id == b.id || a.name == b.name)
        visits.forEachIndexed { stopIndex, visit ->
            val stop = visit.stop
            if (split != null && lineState?.fromThisStop == true && stopIndex < split.boardIndex) {
                return@forEachIndexed
            }
            val lat = stop.lat ?: return@forEachIndexed
            val lng = stop.lng ?: return@forEachIndexed
            val boarding = split != null && sameCall(stop, split.boardingStop)
            val terminus = split != null && sameCall(stop, split.terminalStop)
            val selected = boarding || terminus || (selectedStop != null && stop.id == selectedStop &&
                (selectedOccurrence == null || visit.occurrenceIndex == selectedOccurrence))
            pins += MapPinItem(
                id = "transit-stop:${visit.key}",
                lat = lat,
                lng = lng,
                title = stop.name,
                subtitle = listOfNotNull(
                    if (terminus) "Terminus" else null,
                    stop.platform?.let { "Platform $it" },
                    stop.at?.let { Fmt.time(it) },
                ).joinToString(" · "),
                kind = if (boarding) "transit-boarding-ring" else glyph.key,
                colorHex = if (selected) 0x0055FFL else glyph.color,
                selected = selected,
            )
        }
        // F2: small direction chevrons along the onward path (boarding -> terminus).
        if (split != null && split.geometryAvailable && split.onwardPath.size >= 2 && cameraZoom >= 11.0) {
            val path = split.onwardPath
            val cum = Geo.cumulative(path)
            val total = cum.lastOrNull() ?: 0.0
            if (total > 0.0) {
                val ride = TransitExactTripPolicy.resolveRide(lineTrip, lineState?.boarding, lineState?.boarding?.tripId).ride
                val color = ride?.let { TransitStyle.mapColor(it, dark) } ?: glyph.color
                val count = 5
                for (i in 1..count) {
                    val along = total * i / (count + 1)
                    val at = Geo.point(path, along, cum)
                    val before = Geo.point(path, (along - 25.0).coerceAtLeast(0.0), cum)
                    val after = Geo.point(path, (along + 25.0).coerceAtMost(total), cum)
                    val bearing = Geo.bearing(before, after).toInt()
                    pins += MapPinItem(
                        id = "transit-direction:${model.transitLine?.tripId ?: "trip"}:$i:$bearing",
                        lat = at.lat,
                        lng = at.lng,
                        title = "",
                        subtitle = bearing.toString(),
                        kind = "transit-direction",
                        colorHex = color,
                        selected = false,
                    )
                }
            }
        }
    }

    // 1b2. Active ride: current and next stop stay visible while the full-line sheet is closed.
    model.transitJourney?.takeIf { it.phase?.kind == TransitPhaseKind.RIDE }?.let { journey ->
        val status = model.transitRideStatus
        val glyph = TransitLayers.stopGlyphForMode(journey.phase?.mode, journey.phase?.routeType)
        journey.phase?.stopTimes.orEmpty()
            .filter { stop -> journeyStopMatches(stop, status) }
            .take(2)
            .forEach { stop ->
                val lat = stop.lat ?: return@forEach
                val lng = stop.lng ?: return@forEach
                val next = journeyStopIsNext(stop, status)
                pins += MapPinItem(
                    id = "journey-stop:${stop.id ?: "${stop.name}:${stop.sequence}"}",
                    lat = lat, lng = lng,
                    title = listOfNotNull(if (next) "Next" else "Now", stop.name).joinToString(" · "),
                    subtitle = stop.platform?.let { "Platform $it" } ?: "",
                    kind = glyph.key,
                    colorHex = if (next) 0x0055FFL else glyph.color,
                    selected = next,
                )
            }
    }

    // 1c. Provider stops at a city zoom: one pin per parent, with the child/provider ids in the
    // pin identity so a tap opens the same stop's board.
    if (s.transitStops && model.transitLine == null &&
        cameraZoom >= TransitLayers.STOP_MIN_ZOOM && (nav == null || model.transitJourney != null)
    ) {
        val labelLimit = TransitLayers.stopLabelLimitForZoom(cameraZoom)
        model.kiteMap?.transitStopItems().orEmpty()
            .filter { inside(viewport, it.location) }
            .forEachIndexed { index, stop ->
                val glyph = TransitLayers.stopGlyph(stop.modes)
                pins += MapPinItem(
                    id = stop.pinId,
                    lat = stop.location.lat,
                    lng = stop.location.lng,
                    title = stop.name,
                    subtitle = listOf(stop.provider.label, TransitLayers.stopModesLabel(stop.modes)).joinToString(" · "),
                    kind = glyph.key,
                    colorHex = glyph.color,
                    selected = false,
                )
                if (index < labelLimit) {
                    pins += MapPinItem(
                        id = "transit-stop-label:${stop.provider.key}:${stop.id}",
                        lat = stop.location.lat, lng = stop.location.lng,
                        title = stop.name, subtitle = "",
                        kind = "transit-stop-label",
                        colorHex = glyph.color,
                        selected = false,
                    )
                }
            }
    }

    // 1d. Live transit vehicles. Fresh and stale are visibly different; a stale row is never
    // labelled live. Transitous does not publish live positions, so this only has Oběhy rows.
    if ((s.transitVehicles || model.transitJourney != null || model.transitLine != null) &&
        cameraZoom >= 10.0 && (nav == null || model.transitJourney != null)
    ) {
        val inspected = model.transitLine
        val shownVehicles = when {
            inspected != null -> listOfNotNull(
                model.kiteMap?.matchingVehicleFor(inspected.tripId, inspected.serviceDate)?.takeIf { it.isLive }
                    ?: inspected.vehicleRun?.let { ctx ->
                        model.kiteMap?.transitVehicles?.firstOrNull { it.id == ctx.vehicleId }?.takeIf { it.isLive }
                    },
            )
            s.transitVehicles -> model.kiteMap?.transitVehicleItems().orEmpty()
            else -> listOfNotNull(model.transitLiveVehicle?.takeIf { it.isLive })
        }
        shownVehicles.filter { inside(viewport, it.location) }.take(300).forEach { v ->
            pins += MapPinItem(
                id = "transit-vehicle:${v.provider.key}:${v.id}",
                lat = v.location.lat,
                lng = v.location.lng,
                title = listOfNotNull(
                    (v.line.ifEmpty { v.mode }).take(24).takeIf { it.isNotEmpty() },
                    v.headsign?.take(36)?.let { "→ $it" },
                ).joinToString(" "),
                subtitle = listOfNotNull(
                    v.provider.label,
                    if (v.isLive) "live" else "stale",
                    v.positionAt?.let { "${((nowMillis() - it) / 1000).coerceAtLeast(0)}s old" },
                    v.state.takeIf { it.isNotEmpty() },
                ).joinToString(" · "),
                kind = "transit-vehicle-${TransitLayers.vehicleKind(v.mode)}",
                colorHex = if (v.stale) 0x94A3B8L
                else TransitStyle.mapColor(v.color, TransitLeg.Vehicle.of(v.mode.uppercase()), dark),
                selected = v.id == model.selectedVehicle?.id,
                stale = v.stale,
            )
        }
    }

    // 2. Selected / destination pin + stops + origin pin.
    val target = nav?.destination ?: dir?.destination ?: model.selected
    // While editing, the numbered pins preview the draft order immediately; guidance still uses
    // the accepted Navigator route and stops until Apply succeeds.
    val stops = nav?.itinerary?.stops ?: nav?.stops ?: dir?.stops ?: emptyList()
    val previewing = nav != null && model.previewIndex != null &&
        model.previewRouteId == nav.route.id && model.previewRouteGeneration == nav.routeGeneration

    if (target != null) {
        pins += MapPinItem(
            id = "selected:${target.id}",
            lat = target.location.lat,
            lng = target.location.lng,
            title = PreviewLayout.destinationLabel(target.name, previewing),
            subtitle = target.category ?: target.address ?: "",
            kind = "selected",
            colorHex = 0xFF1680L,
            selected = true,
        )
        stops.forEachIndexed { idx, stop ->
            pins += MapPinItem(
                id = "stop:$idx",
                lat = stop.location.lat,
                lng = stop.location.lng,
                title = stop.name,
                subtitle = "Stop ${idx + 1}",
                // The numeric suffix makes the native and MapLibre markers visibly numbered while
                // the pin keeps the stop's real name.
                kind = "stop-${idx + 1}",
                colorHex = 0x5430EBL,
                selected = false,
            )
        }
        val me = dir?.origin?.location ?: model.userLatLng
        if (dir != null && !dir.reversed && nav == null && me != null) {
            pins += MapPinItem(
                id = "origin",
                lat = me.lat,
                lng = me.lng,
                title = dir.origin?.name ?: "Your location",
                subtitle = "",
                kind = "origin",
                colorHex = 0x0055FFL,
                selected = false,
            )
        }
    }

    // 3. Search result pins when browsing/searching.
    if (dir == null && nav == null) {
        model.visibleResults.forEach { p ->
            if (p.id != target?.id) {
                // The marker kind is the shared semantic key, so the native glyph and MapLibre
                // icon agree. The selection identity stays result:${p.id} for both renderers.
                val kind = PoiCategory.resultKey(p, model.resultsCategoryKey)
                pins += MapPinItem(
                    id = "result:${p.id}",
                    lat = p.location.lat,
                    lng = p.location.lng,
                    title = p.name,
                    subtitle = p.rating?.let { fmt("%.1f ★", it) } ?: (p.category ?: ""),
                    kind = kind,
                    colorHex = MapIcons.colorFor(kind),
                    selected = false,
                )
            }
        }
    }

    // 4. Saved places (Home, Work, Parking, Saved) while browsing. Viewport filtering happens
    // before the cap; far away the same local data is a small colored dot, closer it is a pin.
    if (dir == null && nav == null) {
        val savedBounds = viewport?.let {
            PinBounds(it.latitudeNorth, it.longitudeEast, it.latitudeSouth, it.longitudeWest)
        }
        val far = cameraZoom < 11.0
        val local = SavedPins.collect(s.home, s.work, s.parking, s.saved, target)
        SavedPins.visible(local, savedBounds).forEach { pin ->
            val p = pin.place
            pins += MapPinItem(
                id = "mine:${p.id}",
                lat = p.location.lat,
                lng = p.location.lng,
                title = pin.label,
                subtitle = p.address ?: "",
                kind = if (far) "saved-dot" else when (pin.kind) {
                    "mine-home" -> "home"
                    "mine-work" -> "work"
                    "mine-parking" -> "parking"
                    else -> "saved"
                },
                colorHex = pin.color,
                selected = false,
            )
        }
    }

    // 5. Speed and plate cameras from the same shared OSM/Waze store the MapLibre renderer uses.
    // Viewport filtering happens before the cap, so an unrelated old object cannot push a camera
    // that is actually on screen out of the list.
    if (cameraZoom >= 12 && (s.speedCameras || s.plateCameras) && !model.searchActive) {
        model.kiteMap?.cameraItems().orEmpty()
            .filter { if (it.kind == RoadCamera.Kind.SPEED) s.speedCameras else s.plateCameras }
            .filter { inside(viewport, it.location) }
            .sortedBy { if (center != null) center.distanceTo(it.location) else 0.0 }
            .take(400)
            .forEach { cam ->
                pins += MapPinItem(
                    id = "camera:${cam.id}",
                    lat = cam.location.lat,
                    lng = cam.location.lng,
                    title = if (cam.kind == RoadCamera.Kind.SPEED) "Speed camera" else "Plate camera",
                    subtitle = "OpenStreetMap" + (cam.maxspeedKmh?.let { " · ${it.toInt()} km/h" } ?: "") +
                        (if (cam.active) "" else " · inactive"),
                    kind = if (cam.kind == RoadCamera.Kind.SPEED) "camera-speed" else "camera-plate",
                    colorHex = 0xF59E0BL,
                    selected = false,
                )
            }
    }

    // 6. Route, viewport and live Waze alerts when enabled. While browsing with a planned route
    // open, the viewport feed still belongs on the map (MapLibre draws it too).
    if (s.wazeOn && s.wazeOnMap && !model.searchActive) {
        val browse = if (nav == null) model.kiteMap?.browseAlerts().orEmpty() else emptyList()
        val alerts = (nav?.liveAlerts ?: if (dir != null) model.routeReports else emptyList()) + browse
        val seen = mutableSetOf<String>()
        alerts.filter { s.shows(it) && seen.add(it.id) && inside(viewport, it.location) }
            .sortedBy { if (center != null) center.distanceTo(it.location) else 0.0 }
            .take(40)
            .forEach { a ->
                pins += MapPinItem(
                    id = "waze:${a.id}",
                    lat = a.location.lat,
                    lng = a.location.lng,
                    title = a.title,
                    subtitle = a.street ?: "via Waze",
                    kind = "waze",
                    colorHex = MapIcons.wazeColor(a.kind),
                    selected = false,
                )
            }
    }

    // 7. Previewed maneuver: one highlighted junction, independent of the live next instruction.
    if (nav != null) {
        val pi = model.previewIndex?.takeIf {
            model.previewRouteId == nav.route.id && model.previewRouteGeneration == nav.routeGeneration
        }
        val pm = pi?.let { nav.route.maneuvers.getOrNull(it) }
        if (pm != null) {
            pins += MapPinItem(
                id = "preview-turn",
                lat = pm.location.lat,
                lng = pm.location.lng,
                title = "Instruction preview",
                subtitle = pm.instruction,
                kind = "preview",
                colorHex = 0x0EA5E9L,
                selected = true,
            )
        }
    }

    // 7b. Stage I CP2 fuel-price bubbles: the SAME FuelMapLabelPlanner output MapLibre draws,
    // with the row-shared place identity in the pin id (tap -> select that station).
    model.fuelMapLabels.forEach { label ->
        pins += MapPinItem(
            id = label.id,
            lat = label.location.lat,
            lng = label.location.lng,
            title = label.title,
            subtitle = label.subtitle,
            kind = "fuel-price",
            colorHex = 0x16A34AL,
            selected = label.selected,
        )
    }

    // 8. Typed road/rail signals from one shared set: route signals plus the viewport store.
    // Both renderers call Signals.guidance with the same inputs, so the same active context shows
    // the same points and every non-guidance surface stays empty. The viewport filter runs inside
    // selection before the cap.
    val signalBounds = viewport?.let {
        SignalBounds(it.latitudeNorth, it.longitudeEast, it.latitudeSouth, it.longitudeWest)
    }
    val signalSelection = if (nav != null) Signals.guidance(
        // The in-drive itinerary editor open over a running drive is still a planning
        // surface: no overlay. Retained planning state (dir) must not gate guidance:
        // Start never clears it, so dir != null was permanently hiding every signal.
        active = Signals.guidanceActive(nav.signalsActive, nav.itinerary != null),
        route = nav.routeSignals,
        viewport = model.kiteMap?.knownSignals().orEmpty(),
        bounds = signalBounds,
        zoom = cameraZoom,
        center = center,
        traveledMeters = nav.progress?.alongMeters ?: 0.0,
        overview = !nav.following,
    ) else if (dir != null) {
        // Stage C planning: only verified route-attached traffic lights from the exact-route
        // prefetch for the selected route — no viewport objects, no STOP/crossings here.
        Signals.planningLights(
            route = dir.route?.let { RouteSignalPrefetch.peek(it.id) }.orEmpty(),
            bounds = signalBounds,
            zoom = cameraZoom,
            center = center,
        )
    } else SignalSelection(emptyList(), 0, 0, 0, 0L)
    val puck = model.glide.displayedCoord
    val nextTurn = nav?.nextManeuver?.location
    val occupied = pins.filter {
        it.kind == "camera-speed" || it.kind == "camera-plate" || it.kind == "waze" || it.kind == "preview"
    }
    // The puck and the next maneuver keep the highest priority: a signal never covers them.
    // Railway crossings are navigation-only; road STOP signs are driving context, and pedestrian
    // crossings only appear on foot/bike.
    val shownSignals = if (model.searchActive) emptyList() else Signals.forMode(
        Signals.withoutNavigationOverlap(signalSelection.signals, puck, nextTurn),
        nav?.route?.mode,
    ).filter { s ->
        // A camera/Waze/preview pin may share a junction with the light or STOP that controls it;
        // the guidance object must not disappear behind an unrelated annotation.
        s.kind == RoadSignalKind.TRAFFIC_SIGNALS || s.kind == RoadSignalKind.STOP_SIGN ||
            occupied.none { LatLng(it.lat, it.lng).distanceTo(s.location) < 16.0 }
    }
    signalsRevision = Signals.revision(shownSignals)
    shownSignals.forEach { s ->
        signalItems += MapSignalItem(
            id = s.id,
            lat = s.location.lat,
            lng = s.location.lng,
            kind = s.kind.icon,
            title = s.title,
            subtitle = s.subtitle,
            colorHex = s.kind.colorHex,
            priority = s.kind.priority,
            revision = s.revision,
        )
    }

    // 9. Multi-point distance measurement (browse only): its own overlay and ids, never a route.
    if (nav == null && dir == null) {
        model.measure?.let { m ->
            val coords = m.points
            polylines += MapPolylineItem(
                id = "measure-line",
                coords = coords,
                colorHex = 0x0EA5E9L,
                width = 3.0,
                dashed = true,
                isAlternative = false,
                routeIndex = -1,
                revision = Geo.revision(coords),
            )
            coords.forEachIndexed { i, p ->
                val label = when (i) { 0 -> "A"; coords.lastIndex -> "B"; else -> "${i + 1}" }
                pins += MapPinItem("measure-$i", p.lat, p.lng, label, "Air distance", "measure-$i", 0x0EA5E9L, false)
            }
        }
        if (model.measure == null) model.measureFirst?.let { a ->
            pins += MapPinItem("measure-a", a.lat, a.lng, "A", "Tap the second point", "measure-a", 0x0EA5E9L, true)
        }
    }

    val validFix = fix?.takeIf { it.lat.isFinite() && it.lng.isFinite() && !(abs(it.lat) < 1e-7 && abs(it.lng) < 1e-7) }
    val showUser = !navigating && LocationService.authorized && validFix != null
    val userStale = showUser && GpsStatusRules.fixStale(
        validFix?.ageMs, validFix?.fromGps ?: true, browsing = nav == null && model.cruise == null,
    )
    val cone = LocationService.heading?.takeIf { it.usable && it.opacity > 0f }
    if (isDebugBuild) {
        // Counts and stable ids only: no user coordinates, addresses or keys.
        val camPins = pins.filter { it.kind.startsWith("camera-") }
        val wazePins = pins.filter { it.kind == "waze" }
        val signature = "${camPins.size}/${wazePins.size}/${camPins.take(2).joinToString(",") { it.id }}/" +
            camPins.size + "/" + wazePins.take(2).joinToString(",") { it.id }
        if (signature != lastFeedLog) {
            lastFeedLog = signature
            klog("KiteFeed", "apple viewport zoom=${fmt("%.1f", cameraZoom)} cameras=${camPins.size} " +
                "waze=${wazePins.size} ids=${(camPins.take(2) + wazePins.take(2)).joinToString(",") { it.id }}")
        }
        // The route overlay's existence and revision, not its coordinates: this is the first place
        // to look when the Apple map shows a plan/navigation with no blue line.
        val active = polylines.firstOrNull { it.id.startsWith("route-main-") }
        val routeSig = "${polylines.size}/${active?.coords?.size ?: 0}/${active?.revision ?: 0L}/${navigating}"
        if (routeSig != lastRouteLog) {
            lastRouteLog = routeSig
            klog("KiteRoute", "apple lines=${polylines.size} active=${active != null} " +
                "points=${active?.coords?.size ?: 0} revision=${active?.revision ?: 0L} navigating=$navigating")
        }
        val kinds = shownSignals.groupingBy { it.kind.key }.eachCount().entries.sortedBy { it.key }
            .joinToString(",") { "${it.key}=${it.value}" }
        val sig = "${signalSelection.total}/${signalSelection.inViewport}/${shownSignals.size}/${signalSelection.dropped}/" +
            "$signalsRevision/$kinds/${cameraZoom >= Signals.MIN_ZOOM}"
        if (sig != lastSignalLog) {
            lastSignalLog = sig
            klog("KiteSignal", "apple total=${signalSelection.total} viewport=${signalSelection.inViewport} " +
                "shown=${shownSignals.size} dropped=${signalSelection.dropped} revision=$signalsRevision zoom=${fmt("%.1f", cameraZoom)} " +
                "cap=${Signals.limitForZoom(cameraZoom)} route=${nav?.routeSignals?.size ?: 0} " +
                "traveled=${nav?.progress?.alongMeters?.toInt() ?: -1} cache=${model.kiteMap?.knownSignals()?.size ?: 0} " +
                "kinds=$kinds source=osm ${RouteSignalPrefetch.diagnostics()}")
        }
    }
    val showApplePoi = s.applePointsOfInterest && !(s.satellite && !s.satelliteLabels) && !(s.mapPlaces == MapPlaces.GOOGLE && googlePlacesMapLayerAvailable)
    // MapKit cannot hide one native POI: the category filter applies to the whole viewport.
    // The public API cannot prove that Aurora's own (cap/filter-limited) pins cover every native
    // stop, so the native category is always preserved and an overlapping stop may be drawn
    // twice. The stop layer note tells the user. A future authoritative native list may change
    // this; a successful custom fetch alone must never suppress it.
    val hideAppleTransitPoi = false
    return MapRenderSnapshot(
        dark = dark,
        satellite = s.satellite,
        locationMarkerStyle = s.locationMarkerStyle.key,
        satelliteLabels = s.satelliteLabels,
        realisticTerrain = s.appleTerrain && !navigating,
        mutedBasemap = s.mutedBasemap && !s.satellite,
        // Keep the basemap configuration stable across changes in traffic coverage.
        showTraffic = RouteTraffic.useNativeAppleTraffic(s.traffic, navigating, routeTrafficIntervals),
        hasUserLocation = showUser,
        userLat = validFix?.lat ?: 0.0,
        userLng = validFix?.lng ?: 0.0,
        hasUserHeading = showUser && (validFix?.courseKnown == true) && (validFix?.speed ?: 0.0) > 0.5,
        userHeading = validFix?.course ?: 0.0,
        userStale = userStale,
        hasUserCone = showUser && !userStale && cone != null,
        userConeHeading = cone?.degrees ?: 0.0,
        userConeOpacity = cone?.opacity?.toDouble() ?: 0.0,
        // If Google's map layer is unavailable, keep Apple's real places rather than an empty map
        // under a "Google Places" label. The preference is kept separately in Settings.
        showApplePoi = showApplePoi,
        hideAppleTransitPoi = hideAppleTransitPoi,
        navigating = navigating,
        polylines = normalizeOverlayPolylines(
            withNativeCasings(polylines, RouteAlternativeStyle.casingExtra(backdrop)),
        ),
        // B6: stable ascending priority order — selected/route markers draw last (on top),
        // passive POIs first. Core AnnotationPriority owns the ranks for both renderers.
        pins = AnnotationPriority.sortedForDisplay(pins) { AnnotationPriority.rankFor(it.kind, it.selected) },
        signals = signalItems,
        signalsRevision = signalsRevision,
    )
}

/** Native Apple Maps composable (active on iOS; no-op stub on Android which always uses MapLibre). */
@Composable
expect fun AppleMapView(model: AppModel, modifier: Modifier)
