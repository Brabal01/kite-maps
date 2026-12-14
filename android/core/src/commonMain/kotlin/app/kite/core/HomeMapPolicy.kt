package app.kite.core

import kotlin.math.max

/**
 * B2 — reorderable pinned home shortcuts. The stored order is a comma-separated list of enum
 * names under the optional `quickShortcutOrder` key; parsing is forgiving (unknown/duplicate
 * entries dropped, missing shortcuts appended in default order) so old/new saved orders always
 * yield the complete set exactly once. Home/Work/Parking addresses themselves are untouched.
 */
enum class QuickShortcutId { HOME, WORK, PARKING, FUEL, FOOD, MORE }

object QuickShortcuts {
    val DEFAULT_ORDER: List<QuickShortcutId> = QuickShortcutId.entries

    fun parse(stored: String?): List<QuickShortcutId> {
        if (stored.isNullOrBlank()) return DEFAULT_ORDER
        val parsed = stored.split(",").mapNotNull { token ->
            QuickShortcutId.entries.firstOrNull { it.name == token.trim().uppercase() }
        }.distinct()
        return parsed + DEFAULT_ORDER.filter { it !in parsed }
    }

    fun serialize(order: List<QuickShortcutId>): String = order.joinToString(",") { it.name }

    /** Move one shortcut by [direction] (−1 earlier, +1 later), clamped at the edges. */
    fun move(order: List<QuickShortcutId>, id: QuickShortcutId, direction: Int): List<QuickShortcutId> {
        val from = order.indexOf(id)
        if (from < 0 || direction == 0) return order
        val to = (from + direction).coerceIn(order.indices)
        if (to == from) return order
        val next = order.toMutableList()
        next.add(to, next.removeAt(from))
        return next
    }

    fun reset(): List<QuickShortcutId> = DEFAULT_ORDER
}

/**
 * B3 — transit control status, kept distinct so loading / unavailable / stale / zero are never
 * conflated in the UI. Providers and filters are unchanged; this only labels their real state.
 */
enum class TransitControlStatus { OFF, LOADING, LIVE, STALE, EMPTY, UNAVAILABLE, NO_FEED, ZOOM_IN }

object TransitControl {
    /**
     * @param staleOnly every held vehicle is stale (fresh count is zero but stale rows remain)
     * @param hasUsableSource a real feed exists for this place (false = Transitous/no coverage)
     * @param zoomTooLow viewport below the live-cell zoom floor (distinct from EMPTY/NO_FEED)
     */
    fun resolve(
        enabled: Boolean,
        loading: Boolean,
        liveCount: Int,
        staleOnly: Boolean,
        hasUsableSource: Boolean,
        failed: Boolean,
        zoomTooLow: Boolean = false,
    ): TransitControlStatus = when {
        !enabled -> TransitControlStatus.OFF
        loading -> TransitControlStatus.LOADING
        !hasUsableSource -> TransitControlStatus.NO_FEED
        failed -> TransitControlStatus.UNAVAILABLE
        zoomTooLow -> TransitControlStatus.ZOOM_IN
        staleOnly -> TransitControlStatus.STALE
        liveCount > 0 -> TransitControlStatus.LIVE
        else -> TransitControlStatus.EMPTY
    }
}

/** B4 — secondary browse chrome auto-hides only on the plain exploration map. */
object ChromePolicy {
    fun shouldAutoHide(hasSheet: Boolean, focused: Boolean, navigating: Boolean): Boolean =
        !hasSheet && !focused && !navigating
}

/**
 * B5 — one place that defines the default layer switches a Reset restores. Keys mirror the
 * existing Settings keys exactly; applying them never touches engine, theme or saved places.
 */
object LayerReset {
    val defaults: Map<String, Boolean> = mapOf(
        "satellite" to false,
        "satelliteLabels" to true,
        "terrain" to false,
        "appleTerrain" to true,
        "applePointsOfInterest" to true,
        "mutedBasemap" to false,
        "traffic" to true,
        "speedCameras" to true,
        "plateCameras" to true,
        "surveillanceCameras" to false,
        "liveCams" to true,
        "liveRoadCams" to true,
        "liveWebcams" to true,
        "transitLines" to false,
        "transitStops" to false,
        "transitVehicles" to false,
    )
}

/**
 * B6 — annotation collision/z-priority. Higher rank wins: selected and route markers always
 * outrank guidance-context objects (signals, cameras), which outrank stops/live vehicles,
 * which outrank saved places and passive POIs. Renderers stable-sort ascending by rank so the
 * winners are drawn last (on top) and never lose to passive clutter.
 */
object AnnotationPriority {
    const val SELECTED = 100
    const val ROUTE_MARKER = 90
    const val MEASURE = 80
    const val NAV_PLACE = 70
    const val CAMERA = 60
    const val LIVE_VEHICLE = 55
    const val TRANSIT_STOP = 50
    const val SAVED_PLACE = 40
    const val SEARCH_RESULT = 30
    const val PASSIVE_POI = 10
    const val DEFAULT = 20

    fun rankFor(id: String, selected: Boolean = false): Int = when {
        selected -> SELECTED
        id.startsWith("route") || id.startsWith("maneuver") || id.startsWith("dest") -> ROUTE_MARKER
        id.startsWith("measure") -> MEASURE
        id.startsWith("navplace") || id.startsWith("nav-place") -> NAV_PLACE
        id.startsWith("cam") || id.startsWith("camera") -> CAMERA
        id.startsWith("vehicle") || id.startsWith("live") -> LIVE_VEHICLE
        id.startsWith("stop") || id.startsWith("transit-stop") -> TRANSIT_STOP
        id.startsWith("saved") || id.startsWith("home") || id.startsWith("work") || id.startsWith("parking") -> SAVED_PLACE
        id.startsWith("result") || id.startsWith("search") || id.startsWith("poi-result") -> SEARCH_RESULT
        id.startsWith("poi") -> PASSIVE_POI
        else -> DEFAULT
    }

    /** Stable ascending sort: original order kept within a rank, winners end up last (on top). */
    fun <T> sortedForDisplay(items: List<T>, rankOf: (T) -> Int): List<T> =
        items.sortedBy { rankOf(it) }
}

/**
 * B8 — multi-point distance measurement: tap adds a point (≥1m from the last, so jitter taps
 * don't create zero-length legs), Undo drops the last point, cumulative length is unit-aware
 * formatting's input (Fmt.distance handles km/m/mi/ft/yd at presentation).
 */
class MeasurePath(initial: List<LatLng> = emptyList()) {
    private val mutablePoints = initial.toMutableList()
    val points: List<LatLng> get() = mutablePoints

    val meters: Double
        get() = mutablePoints.zipWithNext().sumOf { (a, b) -> a.distanceTo(b) }

    fun addPoint(point: LatLng): Boolean {
        val last = mutablePoints.lastOrNull()
        if (last != null && last.distanceTo(point) < 1.0) return false
        mutablePoints.add(point)
        return true
    }

    fun undo(): Boolean = if (mutablePoints.isNotEmpty()) {
        mutablePoints.removeAt(mutablePoints.lastIndex)
        true
    } else false

    fun clear() = mutablePoints.clear()
}

/**
 * B9 — visible-rect bounds fit. Given measured obstructions (top chrome/card, bottom sheet or
 * keyboard, side insets), returns the padding that keeps the fitted bounds inside the actually
 * visible rectangle — or null when the camera is manually owned (pan/follow), so a fit never
 * steals the camera. Obstructions are shrunk proportionally if they would leave <25% visible.
 */
object VisibleRectFit {
    data class Padding(val left: Float, val top: Float, val right: Float, val bottom: Float)

    fun padding(
        viewportWidthDp: Float,
        viewportHeightDp: Float,
        topObstructionDp: Float,
        bottomObstructionDp: Float,
        sideInsetDp: Float,
        manualCameraOwned: Boolean,
    ): Padding? {
        if (manualCameraOwned) return null
        val w = viewportWidthDp.coerceAtLeast(0f)
        val h = viewportHeightDp.coerceAtLeast(0f)
        var top = topObstructionDp.coerceAtLeast(0f)
        var bottom = bottomObstructionDp.coerceAtLeast(0f)
        val side = sideInsetDp.coerceAtLeast(0f).coerceAtMost(max(0f, w * 0.375f))
        val usedH = top + bottom
        if (usedH > h * 0.75f && usedH > 0f) {
            val scale = (h * 0.75f) / usedH
            top *= scale
            bottom *= scale
        }
        return Padding(left = side, top = top, right = side, bottom = bottom)
    }
}

/**
 * B7 — a long-pressed coordinate, captured at press time. Camera moves afterwards never mutate
 * it: every menu action (navigate, save, share, copy, nearby, measure) uses this exact point.
 */
data class PressedPoint(val point: LatLng) {
    val coordinateLabel: String get() = fmt("%.5f, %.5f", point.lat, point.lng)
}
