package app.kite.core

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * A point object on the road or railway that Kite draws as a map symbol.
 *
 * The four kinds stay separate on purpose: a road traffic light is not a railway crossing, a
 * pedestrian railway crossing is not a level crossing, and a railway signal is not a road signal.
 * A crossing is never inferred from two lines meeting; only the mapped OSM object creates one.
 */
enum class RoadSignalKind(
    val key: String,
    val label: String,
    /** MapLibre image and the stable kind string sent to the Apple renderer. */
    val icon: String,
    /** Draw group: road symbols stay above rail symbols. */
    val group: String,
    val colorHex: Long,
    val priority: Int,
) {
    TRAFFIC_SIGNALS("traffic_signals", "Traffic lights", "signal-traffic", "road", 0xF59E0BL, 0),
    STOP_SIGN("stop", "Stop sign", "signal-stop", "road", 0xDC2626L, 1),
    LEVEL_CROSSING("level_crossing", "Railway level crossing", "signal-level-crossing", "rail", 0xB91C1CL, 2),
    PEDESTRIAN_CROSSING("pedestrian_crossing", "Pedestrian crossing", "signal-pedestrian", "road", 0x0F766EL, 3),
    RAILWAY_CROSSING("railway_crossing", "Railway pedestrian crossing", "signal-railway-crossing", "rail", 0x0F766EL, 4),
    RAILWAY_SIGNAL("railway_signal", "Railway signal", "signal-railway", "rail", 0x475569L, 5);

    companion object {
        fun fromKey(raw: String?): RoadSignalKind? = entries.firstOrNull { it.key == raw }

        /** Only the mapped tags classify an object. Unknown `railway` values are not guessed. */
        fun fromTags(highway: String?, railway: String?): RoadSignalKind? = when {
            highway == "traffic_signals" -> TRAFFIC_SIGNALS
            highway == "stop" -> STOP_SIGN
            highway == "crossing" -> PEDESTRIAN_CROSSING
            railway == "level_crossing" -> LEVEL_CROSSING
            railway == "crossing" -> RAILWAY_CROSSING
            railway == "signal" -> RAILWAY_SIGNAL
            else -> null
        }
    }
}

/** Where a signal came from. The attribution is shown with the symbol, never hidden in a log only. */
enum class RoadSignalSource(val key: String, val attribution: String) {
    OPENSTREETMAP("osm", "© OpenStreetMap contributors"),
}

/**
 * One mapped signal with a stable identity. [id] survives a redraw, a route change and a renderer
 * switch, so the Apple host can move or replace exactly one annotation. [alongMeters] is set only
 * for a signal projected onto the active route.
 */
data class RoadSignal(
    val id: String,
    val kind: RoadSignalKind,
    val location: LatLng,
    val source: RoadSignalSource = RoadSignalSource.OPENSTREETMAP,
    /** OSM node id when known; 0 for a coordinate-only fixture. */
    val osmNodeId: Long = 0L,
    /** Metres along the active route, when this came from the route feed. */
    val alongMeters: Double? = null,
) {
    val title: String get() = kind.label
    val subtitle: String get() = source.attribution
    val revision: Long get() = Signals.revision(listOf(this))
}

/** Geographic bounds in the same shape used by both map renderers. */
data class SignalBounds(val north: Double, val east: Double, val south: Double, val west: Double) {
    /** [margin] is a fraction of the span; a symbol just outside the edge still belongs to the view. */
    fun contains(p: LatLng, margin: Double = 0.08): Boolean {
        val dLat = abs(north - south) * margin
        val dLng = abs(east - west) * margin
        val inLat = p.lat in (south - dLat)..(north + dLat)
        if (!inLat) return false
        // The antimeridian is a real possibility for a saved route, not a reason to hide everything.
        return if (west <= east) p.lng in (west - dLng)..(east + dLng)
        else p.lng >= west - dLng || p.lng <= east + dLng
    }
}

/** Counts and the set revision, useful for debug logs without printing coordinates. */
data class SignalSelection(
    val signals: List<RoadSignal>,
    val total: Int,
    val inViewport: Int,
    val dropped: Int,
    val revision: Long,
)

data class SignalDiff(
    val added: List<RoadSignal>,
    val removed: List<RoadSignal>,
    val updated: List<RoadSignal>,
) {
    val changedIds: Set<String> get() = (added + removed + updated).map { it.id }.toSet()
}

/**
 * The one typed signal set both renderers use.
 *
 * Route and viewport findings are merged by stable id (the route form wins because it carries the
 * projected position), filtered to the visible bounds *before* the cap, then ordered by kind
 * priority and distance from the view centre. MapLibre and Apple therefore show the same points
 * for the same route, viewport and zoom.
 */
object Signals {
    /** Viewport/browse symbols appear from this zoom (legacy selection path). */
    const val MIN_ZOOM = 14.0

    /**
     * Active-guidance floor. Follow framing legitimately widens past zoom 14 on long
     * fast straights (FAR band up to 1800 m across, ×1.4 with the Wider zoom setting
     * ≈ zoom 12.9 at Czech latitudes): route-attached signals ahead must not vanish
     * there. Guidance density stays bounded by the lookahead window, the viewport
     * filter and [guidanceLimitForZoom], so the lower floor adds no clutter.
     */
    const val GUIDANCE_MIN_ZOOM = 12.5
    const val MAX_MARKERS = 120
    const val ROUTE_JUNCTION_METERS = 60.0
    const val ROUTE_OFFSET_METERS = 16.0
    /** Passed signals are dropped in active guidance with this much tolerance for projection noise. */
    const val PASSED_TOLERANCE_METERS = 12.0
    /** Keep only the next stretch of the active route; crossings far behind the current leg are noise. */
    const val ROUTE_LOOKAHEAD_METERS = 2_500.0

    /**
     * Railway crossings are navigation-only; pedestrian crossings and pedestrian rail crossings
     * are walking/cycling context. A road STOP sign belongs to driving approaches, not a footpath.
     */
    fun allowedForMode(kind: RoadSignalKind, mode: TravelMode?): Boolean = when (kind) {
        RoadSignalKind.STOP_SIGN -> mode == null || mode == TravelMode.DRIVE
        RoadSignalKind.LEVEL_CROSSING -> mode != null
        RoadSignalKind.PEDESTRIAN_CROSSING -> mode == TravelMode.WALK || mode == TravelMode.BIKE
        RoadSignalKind.RAILWAY_CROSSING -> mode == TravelMode.WALK || mode == TravelMode.BIKE
        else -> true
    }

    fun forMode(signals: List<RoadSignal>, mode: TravelMode?): List<RoadSignal> {
        // A railway mast is supplemental context only when an actual crossing relevant to this
        // mode is present on the same route stretch. An unrelated train-facing signal beside a
        // parallel track, or a pedestrian rail crossing during a drive, never summons one.
        val crossings = signals.filter {
            (it.kind == RoadSignalKind.LEVEL_CROSSING || it.kind == RoadSignalKind.RAILWAY_CROSSING) &&
                allowedForMode(it.kind, mode)
        }
        return signals.filter { s ->
            if (s.kind == RoadSignalKind.RAILWAY_SIGNAL) {
                crossings.any { c -> sameCrossingArea(s, c) }
            } else {
                allowedForMode(s.kind, mode)
            }
        }
    }

    private fun sameCrossingArea(a: RoadSignal, b: RoadSignal): Boolean {
        val alongA = a.alongMeters
        val alongB = b.alongMeters
        if (alongA != null && alongB != null && abs(alongA - alongB) <= 100.0) return true
        return a.location.distanceTo(b.location) <= 100.0
    }

    /**
     * A controlled density by zoom: a city-wide view shows fewer context symbols than a junction
     * approach, and zooming in reveals more instead of adding random points. The viewport filter
     * and the stable distance ordering run before this cap, so every change stays explainable.
     */
    fun limitForZoom(zoom: Double): Int = when {
        zoom < MIN_ZOOM -> 0
        zoom < 14.5 -> 60
        zoom < 15.5 -> 90
        else -> MAX_MARKERS
    }

    /** Guidance density by zoom, including the wide follow framings below [MIN_ZOOM]. */
    fun guidanceLimitForZoom(zoom: Double): Int = when {
        zoom < GUIDANCE_MIN_ZOOM -> 0
        zoom < 13.5 -> 30
        zoom < 14.5 -> 60
        zoom < 15.5 -> 90
        else -> MAX_MARKERS
    }

    fun id(osmNodeId: Long, kind: RoadSignalKind, at: LatLng): String =
        if (osmNodeId != 0L) "osm:node:$osmNodeId"
        else "osm:${kind.key}:${key(at.lat)}:${key(at.lng)}"

    fun fromNode(node: Overpass.SignalNode): RoadSignal =
        RoadSignal(id(node.id, node.kind, node.at), node.kind, node.at, osmNodeId = node.id)

    /**
     * Merge a newer answer into an early one by stable node id. A later partial route reply may
     * cover only the far end; it must not erase an already-proven near-term signal. A newer object
     * with the same id replaces the earlier projection, and passed objects stay for the selection
     * filter to drop by kilometrage.
     */
    fun mergeSignals(existing: List<RoadSignal>, incoming: List<RoadSignal>): List<RoadSignal> {
        if (incoming.isEmpty()) return existing
        if (existing.isEmpty()) return incoming.sortedBy { it.alongMeters ?: 0.0 }
        val merged = LinkedHashMap<String, RoadSignal>()
        for (signal in existing) merged[signal.id] = signal
        for (signal in incoming) merged[signal.id] = signal
        return merged.values.sortedBy { it.alongMeters ?: 0.0 }
    }

    fun revision(signal: RoadSignal): Long = revision(listOf(signal))

    /** Order-independent revision of the whole set. Empty means 0, never a made-up id. */
    fun revision(signals: List<RoadSignal>): Long {
        if (signals.isEmpty()) return 0L
        var h = -0x340d631b9c28d2b7L
        for (s in signals.sortedBy { it.id }) {
            h = mix(h, s.id)
            h = mix(h, s.kind.key)
            h = mix(h, s.location.lat.toRawBits())
            h = mix(h, s.location.lng.toRawBits())
            h = mix(h, s.source.key)
        }
        return h
    }

    fun selection(
        route: List<RoadSignal>,
        viewport: List<RoadSignal>,
        bounds: SignalBounds?,
        zoom: Double,
        center: LatLng? = null,
        traveledMeters: Double? = null,
        limit: Int = MAX_MARKERS,
        lookaheadMeters: Double = ROUTE_LOOKAHEAD_METERS,
    ): SignalSelection {
        val merged = linkedMapOf<String, RoadSignal>()
        if (traveledMeters != null) {
            // Active guidance: only the route feed, only the part still ahead. Viewport copies
            // would bring back a passed junction without a kilometrage, and a parallel street's
            // crossings or lights are not what the traveller is approaching. The forward window
            // keeps distant crossings from an unrelated later leg out of the current viewport.
            val passed = route.filter { s ->
                s.alongMeters?.let { it < traveledMeters - PASSED_TOLERANCE_METERS } == true
            }.mapTo(HashSet()) { it.id }
            val tooFar = route.filter { s ->
                s.alongMeters?.let { it > traveledMeters + lookaheadMeters } == true
            }.mapTo(HashSet()) { it.id }
            for (s in route) if (s.id !in passed && s.id !in tooFar && !merged.containsKey(s.id)) merged[s.id] = s
        } else {
            for (s in route) if (!merged.containsKey(s.id)) merged[s.id] = s
            for (s in viewport) if (!merged.containsKey(s.id)) merged[s.id] = s
        }
        val total = merged.size
        // Active guidance (traveledMeters set) follows the camera's own wide framings;
        // the legacy viewport path keeps the stricter MIN_ZOOM floor.
        val guidance = traveledMeters != null
        if (zoom < if (guidance) GUIDANCE_MIN_ZOOM else MIN_ZOOM) {
            return SignalSelection(emptyList(), total, 0, 0, 0L)
        }
        val inView = if (bounds == null) merged.values.toList()
        else merged.values.filter { bounds.contains(it.location) }
        val sorted = inView.sortedWith(
            compareBy<RoadSignal>({ it.kind.priority }, { s -> center?.let { it.distanceTo(s.location) } ?: 0.0 }, { it.id }),
        )
        val cap = min(limit, if (guidance) guidanceLimitForZoom(zoom) else limitForZoom(zoom))
        val shown = if (cap <= 0) emptyList() else sorted.take(cap)
        return SignalSelection(shown, total, inView.size, inView.size - shown.size, revision(shown))
    }

    fun select(
        route: List<RoadSignal>,
        viewport: List<RoadSignal>,
        bounds: SignalBounds?,
        zoom: Double,
        center: LatLng? = null,
        traveledMeters: Double? = null,
        limit: Int = MAX_MARKERS,
    ): List<RoadSignal> = selection(route, viewport, bounds, zoom, center, traveledMeters, limit).signals

    /**
     * Signal symbols are active-guidance-only. Browse, search, route editor and preview must not
     * warm their own signal layer from viewport objects; only a running Navigator route may show
     * route-validated objects.
     */
    /**
     * One shared gate for both renderers. [itineraryOpen] is the in-drive route/itinerary
     * editor actually open over the running Navigator — NOT the retained planning state:
     * `AppModel.directions` stays alive for the whole drive (Start does not clear it), so
     * gating on it hid every signal on every real drive. The planner/warm layer is owned
     * separately (`guidance()` is only called with a live Navigator; planning uses
     * [planningLights] instead).
     */
    fun guidanceActive(navigatorActive: Boolean, itineraryOpen: Boolean): Boolean =
        navigatorActive && !itineraryOpen

    fun guidance(
        active: Boolean,
        route: List<RoadSignal>,
        viewport: List<RoadSignal>,
        bounds: SignalBounds?,
        zoom: Double,
        center: LatLng? = null,
        traveledMeters: Double? = null,
        limit: Int = MAX_MARKERS,
        overview: Boolean = false,
    ): SignalSelection =
        if (!active) SignalSelection(emptyList(), 0, 0, 0, 0L)
        else if (overview && zoom < GUIDANCE_MIN_ZOOM) {
            val cutoff = (traveledMeters ?: 0.0) - PASSED_TOLERANCE_METERS
            planningLights(route.filter { (it.alongMeters ?: 0.0) >= cutoff }, bounds, zoom, center, limit)
        } else selection(route, viewport, bounds, zoom, center, traveledMeters, limit,
            // A panned map has its own spatial window. Keep the near horizon only
            // until the renderer has reported actual bounds.
            lookaheadMeters = if (bounds != null) Double.POSITIVE_INFINITY else ROUTE_LOOKAHEAD_METERS)

    /**
     * Planning route-overview zoom floor: lights stay readable on a whole-route fit.
     * A route ≳9 km fits below zoom 11 in portrait with panel insets, so the floor
     * sits at the route-line scale's own minimum (10) with a tighter cap there;
     * lights are already route-ordered and viewport-filtered before the cap.
     */
    const val PLANNING_MIN_ZOOM = 10.0

    fun planningLimitForZoom(zoom: Double): Int = when {
        zoom < PLANNING_MIN_ZOOM -> 0
        zoom < 11.0 -> 16
        zoom < 13.0 -> 24
        zoom < 14.0 -> 40
        else -> limitForZoom(zoom)
    }

    /**
     * Stage C planning visibility: only verified route-attached **traffic lights** (the
     * exact-route prefetch evidence, already same-approach/topology checked upstream).
     * No viewport objects, no traveled filtering, and no STOP/crossing kinds — those stay
     * guidance-only. Unlike guidance (floor [GUIDANCE_MIN_ZOOM], where follow cameras live),
     * planning uses route-overview zoom too: a whole-route fit is often below 14, so the
     * lights a driver is choosing around must already read there, in route order.
     */
    fun planningLights(
        route: List<RoadSignal>,
        bounds: SignalBounds?,
        zoom: Double,
        center: LatLng? = null,
        limit: Int = MAX_MARKERS,
    ): SignalSelection {
        val lights = route.filter { it.kind == RoadSignalKind.TRAFFIC_SIGNALS }
        val total = lights.size
        if (zoom < PLANNING_MIN_ZOOM) return SignalSelection(emptyList(), total, 0, 0, 0L)
        val inView = if (bounds == null) lights else lights.filter { bounds.contains(it.location) }
        val sorted = inView.sortedWith(
            compareBy<RoadSignal>({ it.alongMeters ?: Double.MAX_VALUE }, { it.id }),
        )
        val cap = min(limit, planningLimitForZoom(zoom))
        // At overview zoom distribute the budget along the entire visible route.
        val shown = when {
            cap <= 1 -> sorted.take(cap.coerceAtLeast(0))
            sorted.size <= cap -> sorted
            else -> List(cap) { sorted[it * sorted.lastIndex / (cap - 1)] }
        }
        return SignalSelection(shown, total, inView.size, inView.size - shown.size, revision(shown))
    }

    /**
     * The puck and the next maneuver win over a mapped signal. Both renderers apply this same
     * filter, so a signal that would sit on the navigation point is hidden in both.
     */
    fun withoutNavigationOverlap(
        signals: List<RoadSignal>,
        puck: LatLng?,
        nextTurn: LatLng?,
        puckMeters: Double = 16.0,
        turnMeters: Double = 20.0,
    ): List<RoadSignal> = signals.filter { s ->
        (puck == null || s.location.distanceTo(puck) >= puckMeters) &&
            (
                nextTurn == null ||
                    s.kind == RoadSignalKind.TRAFFIC_SIGNALS ||
                    s.kind == RoadSignalKind.STOP_SIGN ||
                    s.location.distanceTo(nextTurn) >= turnMeters
                )
    }

    fun diff(before: List<RoadSignal>, after: List<RoadSignal>): SignalDiff {
        val old = before.associateBy { it.id }
        val next = after.associateBy { it.id }
        return SignalDiff(
            added = next.values.filter { !old.containsKey(it.id) },
            removed = old.values.filter { !next.containsKey(it.id) },
            updated = next.values.filter { s -> old[s.id]?.let { it != s } == true },
        )
    }

    private fun key(v: Double): Long = (v * 100_000.0).roundToLong()

    private fun mix(h0: Long, v: Long): Long = (h0 xor v) * 0x100000001b3L

    private fun mix(h0: Long, s: String): Long {
        var h = h0
        for (ch in s) h = (h xor ch.code.toLong()) * 0x100000001b3L
        return h
    }
}

/**
 * The in-memory viewport signal store. A failed or backgrounded refresh never clears the last good
 * set; a route change only touches route signals because those live in [Navigator], not here.
 */
class SignalViewportStore {
    private val byId = linkedMapOf<String, RoadSignal>()

    var revision: Long = 0L
        private set

    fun all(): List<RoadSignal> = byId.values.toList()

    fun get(id: String): RoadSignal? = byId[id]

    fun size(): Int = byId.size

    /** Keeps everything already known and replaces only objects whose stable id carries new data. */
    fun merge(items: List<RoadSignal>): Boolean {
        var changed = false
        for (s in items) {
            if (byId[s.id] != s) {
                byId[s.id] = s
                changed = true
            }
        }
        if (changed) revision = Signals.revision(byId.values.toList())
        return changed
    }

    /**
     * An authoritative answer for [bounds]: objects inside it that the answer no longer holds are
     * removed, and every returned object replaces the one with the same stable id. Outside the
     * answered box nothing is touched, so a pan to a new cell cannot erase another one.
     */
    fun reconcile(bounds: SignalBounds, fetched: List<RoadSignal>): Boolean {
        val kept = fetched.mapTo(HashSet()) { it.id }
        var changed = false
        val stale = byId.values.filter { it.id !in kept && bounds.contains(it.location, margin = 0.0) }
        for (s in stale) {
            byId.remove(s.id)
            changed = true
        }
        for (s in fetched) {
            if (byId[s.id] != s) {
                byId[s.id] = s
                changed = true
            }
        }
        if (changed) revision = Signals.revision(byId.values.toList())
        return changed
    }

    fun replace(items: List<RoadSignal>): Boolean {
        val next = linkedMapOf<String, RoadSignal>()
        for (s in items) next[s.id] = s
        if (next == byId) return false
        byId.clear()
        byId.putAll(next)
        revision = Signals.revision(byId.values.toList())
        return true
    }

    fun clear() {
        if (byId.isEmpty()) return
        byId.clear()
        revision = 0L
    }
}
