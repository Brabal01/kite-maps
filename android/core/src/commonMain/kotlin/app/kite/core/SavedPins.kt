package app.kite.core

/** A viewport in the core layer, where shared map bounds types are not available. */
data class PinBounds(
    val north: Double,
    val east: Double,
    val south: Double,
    val west: Double,
) {
    fun contains(p: LatLng): Boolean =
        p.lat in south..north && (if (west <= east) p.lng in west..east else p.lng >= west || p.lng <= east)
}

/** One of Home, Work, the parked car or a saved place, in display priority order. */
data class SavedPin(
    val place: Place,
    val kind: String,
    val label: String,
    val color: Long,
    val priority: Int,
)

/**
 * Saved pins are local data. Collect them in priority order, deduplicate the same POI, and only
 * then filter to the viewport and apply a cap. A far-away old pin must never consume the slot of
 * one that is actually on screen.
 */
object SavedPins {
    fun collect(
        home: Place?,
        work: Place?,
        parking: Place?,
        saved: List<Place>,
        selected: Place? = null,
    ): List<SavedPin> {
        val out = mutableListOf<SavedPin>()
        fun add(p: Place?, kind: String, label: String, color: Long, priority: Int) {
            if (p == null) return
            if (selected != null && p.matchesNearby(selected)) return
            if (out.any { it.place.id == p.id || it.place.matchesNearby(p) }) return
            out.add(SavedPin(p, kind, label, color, priority))
        }
        add(home, "mine-home", "Home", 0x1A73E8L, 0)
        add(work, "mine-work", "Work", 0x8D6E63L, 1)
        add(parking, "mine-parking", "Parked car", 0x1967D2L, 2)
        saved.forEach { add(it, "mine-saved", it.name, 0x0F9D58L, 3) }
        return out
    }

    fun visible(pins: List<SavedPin>, bounds: PinBounds?, limit: Int = 200): List<SavedPin> {
        val inView = if (bounds == null) pins else pins.filter { bounds.contains(it.place.location) }
        return inView.take(limit.coerceAtLeast(0))
    }
}
