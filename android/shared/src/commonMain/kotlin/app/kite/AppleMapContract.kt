package app.kite

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.kite.core.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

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
)

/** Narrow polyline descriptor for routes, alternatives and transit legs. */
data class MapPolylineItem(
    val id: String,
    val coords: List<LatLng>,
    val colorHex: Long,
    val width: Double,
    val dashed: Boolean,
    val isAlternative: Boolean,
    val routeIndex: Int,
    /**
     * Changes whenever the geometry, the accepted route or the driven part of it changes.
     * Native renderers must treat this as the identity of the shape: two snapshots can have the
     * same id and point count and still describe different roads (re-routes, progress slicing).
     */
    val revision: Long = 0L,
)

/** Geometry cache: cumulative distances and a cheap full-geometry hash for one route revision. */
private class RouteGeometry(val routeId: String, val count: Int, val cum: DoubleArray, val hash: Long) {
    val total: Double get() = if (cum.isEmpty()) 0.0 else cum[cum.size - 1]
}

private var geometryCache: RouteGeometry? = null

private fun geometryFor(route: Route): RouteGeometry {
    val cached = geometryCache
    if (cached != null && cached.routeId == route.id && cached.count == route.polyline.size) return cached
    val g = RouteGeometry(route.id, route.polyline.size, Geo.cumulative(route.polyline), Geo.revision(route.polyline))
    geometryCache = g
    return g
}

/** Revision of a sliced part of [g]: identifies the source route, the driven offset and the cut. */
private fun sliceRevision(g: RouteGeometry, from: Double, to: Double) = Geo.sliceRevision(g.hash, from, to)

/** Immutable snapshot rendered by the native iOS Apple Maps host from the single AppModel state. */
data class MapRenderSnapshot(
    val dark: Boolean,
    val satellite: Boolean,
    val showTraffic: Boolean,
    val hasUserLocation: Boolean,
    val userLat: Double,
    val userLng: Double,
    val hasUserHeading: Boolean,
    val userHeading: Double,
    val navigating: Boolean,
    val polylines: List<MapPolylineItem>,
    val pins: List<MapPinItem>,
)

/** Projects Kite's single [AppModel] + [AppSettings] + [LocationService] state into a renderer-neutral snapshot. */
fun buildMapRenderSnapshot(model: AppModel, dark: Boolean, fix: Fix?): MapRenderSnapshot {
    val s = model.settings
    val nav = model.nav
    val dir = model.directions
    val navigating = nav != null
    val polylines = mutableListOf<MapPolylineItem>()
    val pins = mutableListOf<MapPinItem>()

    val routeColor = if (dark) 0x00A8FFL else 0x0055FFL
    val altColor = if (dark) 0x64748BL else 0x8B97ADL

    // 1. Routes (active navigation, route preview alternatives, or transit trip legs).
    val pickedTrip = if (nav == null) dir?.pickedTrip else null
    if (pickedTrip != null) {
        pickedTrip.legs.forEachIndexed { idx, leg ->
            if (leg.path.size >= 2) {
                polylines += MapPolylineItem(
                    id = "transit-$idx",
                    coords = leg.path,
                    colorHex = if (leg.isWalk) 0x64748BL else (leg.color ?: 0x009FF5L),
                    width = if (leg.isWalk) 5.0 else 7.5,
                    dashed = leg.isWalk,
                    isAlternative = false,
                    routeIndex = -1,
                    revision = Geo.revision(leg.path),
                )
            }
        }
    } else {
        val mainRoute = nav?.route ?: dir?.route
        val alternatives = if (nav == null && dir != null) {
            dir.current.mapIndexedNotNull { idx, r -> if (r.id == mainRoute?.id) null else idx to r }
        } else emptyList()

        alternatives.forEach { (idx, alt) ->
            if (alt.polyline.size >= 2) {
                polylines += MapPolylineItem(
                    id = "alt-${alt.id}",
                    coords = alt.polyline,
                    colorHex = altColor,
                    width = 5.5,
                    dashed = false,
                    isAlternative = true,
                    routeIndex = idx,
                    revision = Geo.revision(alt.polyline),
                )
            }
        }

        if (mainRoute != null && mainRoute.polyline.size >= 2) {
            val geo = geometryFor(mainRoute)
            val total = geo.total
            val rawFrom = nav?.progress?.alongMeters ?: 0.0
            val from = rawFrom.coerceIn(0.0, max(0.0, total - 0.5))
            // Near the destination the slice can collapse to a single point. Keep the last few
            // metres visible instead of dropping the line: the arrival pin still needs context.
            val arrived = nav?.arrived == true
            val ahead: List<LatLng> = when {
                arrived && total > 2.0 -> Geo.slice(mainRoute.polyline, max(0.0, total - 30.0), total, geo.cum)
                from > 1.0 && total > from + 1.0 -> Geo.slice(mainRoute.polyline, from, total, geo.cum)
                else -> mainRoute.polyline
            }
            if (nav != null && from > 1.0) {
                val done = Geo.slice(mainRoute.polyline, 0.0, min(from, total), geo.cum)
                if (done.size >= 2) {
                    polylines += MapPolylineItem(
                        id = "route-done",
                        coords = done,
                        colorHex = 0x64748BL,
                        width = 6.5,
                        dashed = false,
                        isAlternative = false,
                        routeIndex = -1,
                        revision = sliceRevision(geo, 0.0, from),
                    )
                }
            }
            // Solid Aurora blue line for both driving and walking (R03/R08/R09).
            if (ahead.size >= 2) {
                polylines += MapPolylineItem(
                    id = "route-main-${mainRoute.id}",
                    coords = ahead,
                    colorHex = routeColor,
                    width = if (navigating) 8.5 else 7.5,
                    dashed = false,
                    isAlternative = false,
                    routeIndex = dir?.selected ?: 0,
                    revision = sliceRevision(geo, if (arrived) max(0.0, total - 30.0) else from, total),
                )
            }
            // Traffic slowdown spans overlaid on the route when present.
            mainRoute.trafficSpans.forEachIndexed { idx, span ->
                val a = maxOf(span.startMeters, from)
                val b = minOf(span.startMeters + span.lengthMeters, total)
                if (b > a) {
                    val piece = Geo.slice(mainRoute.polyline, a, b, geo.cum)
                    if (piece.size >= 2) {
                        val col = when (span.level) {
                            1 -> 0xF59E0BL
                            2 -> 0xEF4444L
                            else -> 0xB91C1CL
                        }
                        polylines += MapPolylineItem(
                            id = "traffic-$idx",
                            coords = piece,
                            colorHex = col,
                            width = 8.0,
                            dashed = false,
                            isAlternative = false,
                            routeIndex = -1,
                            revision = sliceRevision(geo, a, b),
                        )
                    }
                }
            }
        }
    }

    // 2. Selected / destination pin + stops + origin pin.
    val target = nav?.destination ?: dir?.destination ?: model.selected
    val stops = nav?.stops ?: dir?.stops ?: emptyList()

    if (target != null) {
        pins += MapPinItem(
            id = "selected:${target.id}",
            lat = target.location.lat,
            lng = target.location.lng,
            title = target.name,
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
                kind = "stop",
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
                val pinColor = when (MapIcons.iconName(p)) {
                    "cat-coffee" -> 0xEA7B12L
                    "cat-food" -> 0xE8453CL
                    "cat-gas", "cat-parking" -> 0x0066FFL
                    "cat-shop" -> 0x7B2FF7L
                    "cat-hotel" -> 0xE81680L
                    "cat-park" -> 0x009B72L
                    "cat-transit" -> 0x12B5A5L
                    else -> 0x0055FFL
                }
                pins += MapPinItem(
                    id = "result:${p.id}",
                    lat = p.location.lat,
                    lng = p.location.lng,
                    title = p.name,
                    subtitle = p.rating?.let { fmt("%.1f ★", it) } ?: (p.category ?: ""),
                    kind = "result",
                    colorHex = pinColor,
                    selected = false,
                )
            }
        }
    }

    // 4. Saved places (Home, Work, Parking, Saved) while browsing.
    if (dir == null && nav == null) {
        fun addMine(p: Place?, kind: String, label: String, color: Long) {
            if (p == null) return
            if (target != null && p.matchesNearby(target)) return
            if (pins.any { it.id == "mine:${p.id}" }) return
            pins += MapPinItem("mine:${p.id}", p.location.lat, p.location.lng, label, p.address ?: "", kind, color, false)
        }
        addMine(s.home, "home", "Home", 0x0055FFL)
        addMine(s.work, "work", "Work", 0x7B2FF7L)
        addMine(s.parking, "parking", "Parked car", 0x0284C7L)
        s.saved.take(40).forEach { addMine(it, "saved", it.name, 0xFF1680L) }
    }

    // 5. Speed and plate cameras from the same shared OSM/Waze store the MapLibre renderer uses.
    val cameraZoom = model.map?.cameraPosition?.zoom ?: 0.0
    if (cameraZoom >= 12 && (s.speedCameras || s.plateCameras)) {
        model.kiteMap?.cameraItems().orEmpty()
            .filter { if (it.kind == RoadCamera.Kind.SPEED) s.speedCameras else s.plateCameras }
            .take(400)
            .forEach { cam ->
                pins += MapPinItem(
                    id = "camera:${cam.id}",
                    lat = cam.location.lat,
                    lng = cam.location.lng,
                    title = if (cam.kind == RoadCamera.Kind.SPEED) "Speed camera" else "Plate camera",
                    subtitle = "OpenStreetMap" + (cam.maxspeedKmh?.let { " · ${it.toInt()} km/h" } ?: ""),
                    kind = if (cam.kind == RoadCamera.Kind.SPEED) "camera-speed" else "camera-plate",
                    colorHex = 0xF59E0BL,
                    selected = false,
                )
            }
    }

    // 6. Route, viewport and live Waze alerts when enabled.
    if (s.wazeOn && s.wazeOnMap) {
        val browse = if (nav == null && dir == null) model.kiteMap?.browseAlerts().orEmpty() else emptyList()
        val alerts = (nav?.liveAlerts ?: if (dir != null) model.routeReports else emptyList()) + browse
        val seen = mutableSetOf<String>()
        alerts.filter { s.shows(it) && seen.add(it.id) }.take(40).forEach { a ->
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
        val pi = model.previewIndex?.takeIf { model.previewRouteId == nav.route.id }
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

    // 8. Two-point distance measurement (browse only): its own overlay and ids, never a route.
    if (nav == null && dir == null) {
        model.measure?.let { m ->
            val coords = listOf(m.a, m.b)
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
            pins += MapPinItem("measure-a", m.a.lat, m.a.lng, "A", "Air distance", "measure-a", 0x0EA5E9L, false)
            pins += MapPinItem("measure-b", m.b.lat, m.b.lng, "B", "Air distance", "measure-b", 0x0EA5E9L, false)
        }
        model.measureFirst?.let { a ->
            pins += MapPinItem("measure-a", a.lat, a.lng, "A", "Tap a second point", "measure-a", 0x0EA5E9L, true)
        }
    }

    val validFix = fix?.takeIf { it.lat.isFinite() && it.lng.isFinite() && !(abs(it.lat) < 1e-7 && abs(it.lng) < 1e-7) }
    val showUser = !navigating && LocationService.authorized && validFix != null
    return MapRenderSnapshot(
        dark = dark,
        satellite = s.satellite,
        showTraffic = s.traffic && !navigating,
        hasUserLocation = showUser,
        userLat = validFix?.lat ?: 0.0,
        userLng = validFix?.lng ?: 0.0,
        hasUserHeading = showUser && (validFix?.courseKnown == true) && (validFix?.speed ?: 0.0) > 0.5,
        userHeading = validFix?.course ?: 0.0,
        navigating = navigating,
        polylines = polylines,
        pins = pins,
    )
}

/** Native Apple Maps composable (active on iOS; no-op stub on Android which always uses MapLibre). */
@Composable
expect fun AppleMapView(model: AppModel, modifier: Modifier)
