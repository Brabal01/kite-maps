package app.kite

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.kite.core.*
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
)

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
                )
            }
        }

        if (mainRoute != null && mainRoute.polyline.size >= 2) {
            val from = nav?.progress?.alongMeters ?: 0.0
            val cum = Geo.cumulative(mainRoute.polyline)
            val total = cum.lastOrNull() ?: 0.0
            val ahead = if (from > 1.0 && total > from) Geo.slice(mainRoute.polyline, from, total, cum) else mainRoute.polyline
            if (nav != null && from > 1.0) {
                val done = Geo.slice(mainRoute.polyline, 0.0, min(from, total), cum)
                if (done.size >= 2) {
                    polylines += MapPolylineItem(
                        id = "route-done",
                        coords = done,
                        colorHex = 0x64748BL,
                        width = 6.5,
                        dashed = false,
                        isAlternative = false,
                        routeIndex = -1,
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
                )
            }
            // Traffic slowdown spans overlaid on the route when present.
            mainRoute.trafficSpans.forEachIndexed { idx, span ->
                val a = maxOf(span.startMeters, from)
                val b = minOf(span.startMeters + span.lengthMeters, total)
                if (b > a) {
                    val piece = Geo.slice(mainRoute.polyline, a, b, cum)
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

    // 5. Route/live Waze alerts when enabled.
    if (s.wazeOn && s.wazeOnMap) {
        val alerts = nav?.liveAlerts ?: if (dir != null) model.routeReports else emptyList()
        alerts.filter { s.shows(it) }.take(30).forEach { a ->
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

    val showUser = !navigating && LocationService.authorized && fix != null
    return MapRenderSnapshot(
        dark = dark,
        satellite = s.satellite,
        showTraffic = s.traffic && !navigating,
        hasUserLocation = showUser,
        userLat = fix?.lat ?: 0.0,
        userLng = fix?.lng ?: 0.0,
        hasUserHeading = showUser && (fix?.courseKnown == true) && (fix?.speed ?: 0.0) > 0.5,
        userHeading = fix?.course ?: 0.0,
        navigating = navigating,
        polylines = polylines,
        pins = pins,
    )
}

/** Native Apple Maps composable (active on iOS; no-op stub on Android which always uses MapLibre). */
@Composable
expect fun AppleMapView(model: AppModel, modifier: Modifier)
