package app.kite.core

/** One ordered row of the live trip card: an intermediate stop or the final destination. */
data class ItineraryEntry(
    val place: Place,
    /** 1-based pending stop number; null for the final destination. */
    val stopNumber: Int?,
    /** The first row the driver reaches next. */
    val next: Boolean,
) {
    val isDestination: Boolean get() = stopNumber == null
}

/**
 * Stage D's editable itinerary. It copies only the remaining stops; a passed stop has already gone
 * from the live trip. Nothing here touches the accepted route until an explicit apply succeeds.
 */
data class ItineraryDraft(
    val stops: List<Place>,
    val destination: Place,
    val baseStops: List<Place>,
    val routeGeneration: Long,
    val requestId: Int,
) {
    val changed: Boolean get() = stops != baseStops

    val rows: List<ItineraryEntry>
        get() = stops.mapIndexed { i, place ->
            ItineraryEntry(place, i + 1, next = i == 0)
        } + ItineraryEntry(destination, stopNumber = null, next = stops.isEmpty())

    fun move(from: Int, to: Int): ItineraryDraft? =
        NavItinerary.move(stops, from, to)?.let { copy(stops = it) }

    fun remove(index: Int): ItineraryDraft? =
        NavItinerary.remove(stops, index)?.let { copy(stops = it) }

    /** A late answer may only apply to the same draft, generation and still-untouched live trip. */
    fun isCurrent(
        currentRequestId: Int,
        currentGeneration: Long,
        currentStops: List<Place>,
        stopped: Boolean,
        arrived: Boolean,
    ): Boolean = !stopped && !arrived && currentRequestId == requestId &&
        currentGeneration == routeGeneration && currentStops == baseStops
}

object NavItinerary {
    /** Move one pending stop; the final destination is not in this list and can never move. */
    fun move(stops: List<Place>, from: Int, to: Int): List<Place>? {
        if (from !in stops.indices || to !in stops.indices || from == to) return null
        val out = stops.toMutableList()
        out.add(to, out.removeAt(from))
        return out
    }

    /** Remove one pending stop. The destination stays a separate, immutable part of the trip. */
    fun remove(stops: List<Place>, index: Int): List<Place>? {
        if (index !in stops.indices) return null
        return stops.filterIndexed { i, _ -> i != index }
    }

    /**
     * The one provider route an itinerary edit may adopt. A first answer that still touches an
     * avoided road is only usable when the explicit avoiding retry returned a genuinely clear line;
     * otherwise the edit is rejected and the accepted navigation stays authoritative.
     */
    fun routeFor(routes: List<Route>, avoid: List<LatLng>, avoided: Route?): Route? {
        val first = routes.firstOrNull() ?: return null
        if (avoid.isEmpty() || !Directions.touches(first.polyline, avoid)) return first
        return avoided?.takeIf { !Directions.touches(it.polyline, avoid) }
    }
}
