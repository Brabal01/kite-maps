package app.kite.core

/**
 * The complete geometry one explicit "show the whole route" command must contain.
 *
 * The selected route is the identity: a different variant or transit service gets a different
 * key, so an older camera request can be recognised and dropped. Intermediate stops and the real
 * transit legs are included even when a provider path is missing or approximate.
 */
object RouteFrame {
    fun key(routeId: String?, tripId: String?, transit: Boolean, selected: Int): String =
        if (transit) "transit:${tripId ?: "-"}" else "road:${routeId ?: "-"}:$selected"

    fun drivingPoints(
        route: Route,
        origin: LatLng?,
        stops: List<LatLng>,
        destination: LatLng?,
    ): List<LatLng> {
        val out = ArrayList<LatLng>(route.polyline.size + route.maneuvers.size + stops.size + 2)
        route.polyline.forEach { add(out, it) }
        route.maneuvers.forEach { add(out, it.location) }
        add(out, origin)
        stops.forEach { add(out, it) }
        add(out, destination)
        return out
    }

    fun transitPoints(
        trip: TransitTrip,
        origin: LatLng?,
        stops: List<LatLng>,
        destination: LatLng?,
    ): List<LatLng> {
        val out = ArrayList<LatLng>()
        trip.path.forEach { add(out, it) }
        trip.legs.forEach { leg ->
            leg.path.forEach { add(out, it) }
            leg.stopTimes.forEach { stop ->
                val lat = stop.lat
                val lng = stop.lng
                if (lat != null && lng != null) add(out, LatLng(lat, lng))
            }
        }
        add(out, origin)
        stops.forEach { add(out, it) }
        add(out, destination)
        return out
    }

    private fun add(out: MutableList<LatLng>, p: LatLng?) {
        if (p == null || !p.lat.isFinite() || !p.lng.isFinite()) return
        if (p.lat < -85.0 || p.lat > 85.0 || p.lng < -180.0 || p.lng > 180.0) return
        out.add(p)
    }
}

/**
 * Identity of the last whole-route camera request. A new route/variant begins a new token, which
 * invalidates any older native fit still waiting for layout. The pure ticket keeps that rule
 * testable without a map.
 */
class RouteFrameRequest {
    var token: Long = 0L
        private set
    var routeKey: String? = null
        private set

    fun begin(key: String?): Long {
        token++
        routeKey = key
        return token
    }

    fun invalidate() {
        token++
        routeKey = null
    }

    fun accepts(token: Long, currentKey: String?): Boolean =
        token == this.token && routeKey == currentKey
}
