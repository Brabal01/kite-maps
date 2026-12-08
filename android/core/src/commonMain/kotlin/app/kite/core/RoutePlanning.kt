package app.kite.core

/** The exact endpoints and ordered waypoints a route request should use. */
data class RouteEndpoints(
    val from: LatLng,
    val to: LatLng,
    val via: List<LatLng>,
)

/**
 * Shared endpoint semantics for the planner. A manual origin always wins; a reversed plan starts at
 * the destination and ends at the current position. Existing waypoints keep their order (reversed
 * with the rest of the trip) and are never reordered by an endpoint edit.
 */
object RoutePlanning {
    fun endpoints(
        origin: LatLng?,
        destination: LatLng,
        current: LatLng?,
        reversed: Boolean,
        stops: List<LatLng>,
    ): RouteEndpoints? {
        val via = if (reversed) stops.reversed() else stops
        if (reversed) {
            val here = current ?: return null
            return RouteEndpoints(destination, here, via)
        }
        val from = origin ?: current ?: return null
        return RouteEndpoints(from, destination, via)
    }

    /** A deliberate swap is a new request revision; the pure route stays in the same order. */
    fun swapped(
        origin: LatLng?,
        destination: LatLng,
        current: LatLng?,
        stops: List<LatLng>,
        reversed: Boolean,
    ): RouteEndpoints? {
        // Manual A -> B becomes B -> A with B as the explicit start. With no manual start, the
        // existing "destination -> my location" reverse is the true swap.
        if (origin != null) return endpoints(destination, origin, current, reversed = false, stops = stops.reversed())
        return endpoints(origin, destination, current, reversed = !reversed, stops = stops)
    }

    fun withDestination(
        origin: LatLng?,
        destination: LatLng,
        current: LatLng?,
        stops: List<LatLng>,
    ): RouteEndpoints? = endpoints(origin, destination, current, reversed = false, stops = stops)
}
