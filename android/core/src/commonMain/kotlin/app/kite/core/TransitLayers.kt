package app.kite.core

import kotlin.math.max

/**
 * The real transit modes the map filter exposes. [TransitLeg.Vehicle] stays the paint/icon kind;
 * this split additionally keeps a coach distinct from a city bus, as the provider tags it.
 */
enum class TransitFilterMode(val key: String, val label: String) {
    TRAM("tram", "Tram"),
    BUS("bus", "Bus"),
    TROLLEYBUS("trolleybus", "Trolleybus"),
    METRO("metro", "Metro"),
    TRAIN("train", "Train"),
    COACH("coach", "Coach"),
    FERRY("ferry", "Ferry");

    companion object {
        fun fromRaw(mode: String?, routeType: Int? = null): TransitFilterMode? {
            // GTFS route_type 3 covers both city buses and coaches. An explicit COACH provider
            // tag must win, otherwise FlixBus/long-distance services disappear from the coach
            // filter and are drawn as local buses.
            when (mode?.uppercase()) {
                "COACH", "LONG_DISTANCE_BUS" -> return COACH
                "TROLLEYBUS", "TROLLEY_BUS" -> return TROLLEYBUS
                "FERRY", "SHIP" -> return FERRY
            }
            when (routeType) {
                0, 5 -> return TRAM
                1 -> return METRO
                2, 12 -> return TRAIN
                3 -> return BUS
                4 -> return FERRY
                11 -> return TROLLEYBUS
            }
            return when (mode?.uppercase()) {
                "TRAM", "CABLE_CAR", "FUNICULAR", "AERIAL_LIFT" -> TRAM
                "BUS", "FLEX", "ODM" -> BUS
                "SUBWAY", "METRO" -> METRO
                "REGIONAL_RAIL", "NIGHT_RAIL", "HIGHSPEED_RAIL", "LONG_DISTANCE", "SUBURBAN",
                "RAIL", "TRAIN" -> TRAIN
                else -> null
            }
        }

        fun fromVehicle(v: TransitLeg.Vehicle): TransitFilterMode? = when (v) {
            TransitLeg.Vehicle.TRAM -> TRAM
            TransitLeg.Vehicle.BUS -> BUS
            TransitLeg.Vehicle.TROLLEYBUS -> TROLLEYBUS
            TransitLeg.Vehicle.METRO -> METRO
            TransitLeg.Vehicle.TRAIN -> TRAIN
            TransitLeg.Vehicle.FERRY -> FERRY
            TransitLeg.Vehicle.WALK, TransitLeg.Vehicle.OTHER -> null
        }

        fun setOfModes(raw: Iterable<String?>): Set<TransitFilterMode> =
            raw.mapNotNull { fromRaw(it) }.toSet()

        fun ofKeys(keys: Iterable<String>): Set<TransitFilterMode> =
            keys.mapNotNull { key -> entries.firstOrNull { it.key == key } }.toSet()
    }
}

/** One compact map marker per physical stop, chosen from its provider modes. */
enum class TransitStopGlyph(val key: String, val color: Long) {
    TRAM("transit-stop-tram", 0xC2410CL),
    BUS("transit-stop-bus", 0x1F6FEBL),
    TROLLEYBUS("transit-stop-trolleybus", 0x7C3AEDL),
    METRO("transit-stop-metro", 0x0F766EL),
    TRAIN("transit-stop-train", 0x475569L),
    COACH("transit-stop-coach", 0x0369A1L),
    FERRY("transit-stop-ferry", 0x0369A1L),
    /** Two or more provider modes share this parent station. */
    MIXED("transit-stop-mixed", 0x0F766EL),
    /** The provider gave no mode Kite knows; the marker stays a generic transit symbol. */
    UNKNOWN("transit-stop-other", 0x0F766EL),
}

/**
 * Pure filtering, density and geometry rules shared by the Layers sheet, MapLibre and MapKit.
 * Lines are explicitly opt-in: an empty mode selection shows no lines and no mode chip selected.
 * Stops remain independent, so an empty selection still shows all stops when that layer is on.
 */
object TransitLayers {
    /** Stops are useful from neighbourhood/city zoom, not only at the old zoom-14 cutoff. */
    const val STOP_MIN_ZOOM = 12.5
    const val STOP_LABEL_ZOOM = 14.5
    const val LINE_OWNED_STOP_MIN_ZOOM = 13.0

    private fun stopLimit(zoom: Double): Int = when {
        zoom < 13.0 -> 40
        zoom < 14.0 -> 70
        zoom < 15.0 -> 100
        else -> 140
    }

    fun stopLimitForZoom(zoom: Double): Int = stopLimit(zoom)

    /** Labels appear only after the marker itself is readable, and only for the nearest few. */
    fun stopLabelLimitForZoom(zoom: Double): Int = when {
        zoom < STOP_LABEL_ZOOM -> 0
        zoom < 15.5 -> 30
        else -> 60
    }

    fun stopGlyph(modes: Iterable<String>): TransitStopGlyph {
        val known = modes.mapNotNull { TransitFilterMode.fromRaw(it) }.toSet()
        if (known.isEmpty()) return TransitStopGlyph.UNKNOWN
        if (known.size > 1) return TransitStopGlyph.MIXED
        return when (known.first()) {
            TransitFilterMode.TRAM -> TransitStopGlyph.TRAM
            TransitFilterMode.BUS -> TransitStopGlyph.BUS
            TransitFilterMode.TROLLEYBUS -> TransitStopGlyph.TROLLEYBUS
            TransitFilterMode.METRO -> TransitStopGlyph.METRO
            TransitFilterMode.TRAIN -> TransitStopGlyph.TRAIN
            TransitFilterMode.COACH -> TransitStopGlyph.COACH
            TransitFilterMode.FERRY -> TransitStopGlyph.FERRY
        }
    }

    /** Accessible/provider-facing mode list, never a single guessed mode. */
    fun stopModesLabel(modes: Iterable<String>): String {
        val known = modes.mapNotNull { TransitFilterMode.fromRaw(it) }.distinct()
            .sortedBy { it.ordinal }
        return if (known.isEmpty()) "Transit stop" else known.joinToString(", ") { it.label }
    }

    /**
     * One-time upgrade from the old "empty selection means every line" behavior. A user who had
     * explicitly switched Lines on keeps seeing lines; a fresh install has Lines off, so its empty
     * set stays empty. Once the marker is written, clearing every chip really means no lines.
     */
    fun migrateModes(
        saved: Set<TransitFilterMode>,
        linesWereOn: Boolean,
        markerPresent: Boolean,
    ): Set<TransitFilterMode> =
        if (!markerPresent && linesWereOn && saved.isEmpty()) TransitFilterMode.entries.toSet() else saved

    /** One provider parent station may carry several platform/mode rows; draw it once. */
    fun dedupeStops(stops: List<TransitStopPlace>, center: LatLng? = null): List<TransitStopPlace> =
        stops.groupBy { "${it.provider.key}:${it.parentId}" }.values.mapNotNull { group ->
            val nearest = group.minByOrNull { center?.let { c -> it.location.distanceTo(c) } ?: 0.0 }
                ?: return@mapNotNull null
            val modes = group.flatMap { it.modes }.distinct()
            nearest.copy(modes = modes)
        }

    fun modesOf(line: Transitous.Line): Set<TransitFilterMode> {
        if (line.modes.isNotEmpty()) return line.modes
        val inferred = TransitFilterMode.fromVehicle(line.vehicle) ?: return emptySet()
        return setOf(inferred)
    }

    fun modesOf(stop: TransitStopPlace): Set<TransitFilterMode> =
        TransitFilterMode.setOfModes(stop.modes)

    /** Stops keep the independent switch: no chip selected means every stop, not none. */
    fun matches(selected: Set<TransitFilterMode>, modes: Set<TransitFilterMode>): Boolean =
        selected.isEmpty() || modes.any { it in selected }

    /** Lines are explicit opt-in: no chip selected means no line at all. */
    fun matchesLine(selected: Set<TransitFilterMode>, modes: Set<TransitFilterMode>): Boolean =
        selected.isNotEmpty() && modes.any { it in selected }

    fun filterLines(lines: List<Transitous.Line>, selected: Set<TransitFilterMode>): List<Transitous.Line> =
        lines.filter { matchesLine(selected, modesOf(it)) }

    /** The line request is allowed only when the layer is on, a chip is active and zoom is useful. */
    fun lineDataAllowed(zoom: Double, linesOn: Boolean, selected: Set<TransitFilterMode>): Boolean =
        linesOn && selected.isNotEmpty() && zoom >= 10.0

    /** A provider answer may repeat one branch in both directions; one shape is enough. */
    fun dedupeBranches(lines: List<Transitous.Line>): List<Transitous.Line> {
        val seen = HashSet<String>()
        return lines.filter { line ->
            val name = line.routeId ?: line.names.sorted().joinToString("/")
            val forward = Geo.revision(line.points)
            val backward = Geo.revision(line.points.asReversed())
            val shape = minOf(forward, backward)
            seen.add("$name:${line.modes.sortedBy { it.ordinal }}:$shape")
        }
    }

    fun filterStops(stops: List<TransitStopPlace>, selected: Set<TransitFilterMode>): List<TransitStopPlace> =
        stops.filter { matches(selected, modesOf(it)) }

    /**
     * The exact stop list belonging to one provider route. The route-details caller supplies it;
     * this only keeps the display order stable and removes duplicate platform rows.
     */
    fun lineOwnedStops(stops: List<TransitStopPlace>): List<TransitStopPlace> =
        dedupeStops(stops).sortedBy { it.name }

    /**
     * A provider polyline is split where consecutive points jump farther than a local line can
     * plausibly span. The parts are drawn independently, so a missing shape can never become a
     * long straight connector across the city (Photo 2).
     */
    fun splitParts(line: Transitous.Line): List<List<LatLng>> {
        val points = line.points
        if (points.size < 2) return emptyList()
        val source = line.pathSource.uppercase()
        // TIMETABLE/NONE means the provider supplied no street or track geometry. Drawing these
        // points would connect stops with straight chords across buildings (Photo 2).
        if (source == "TIMETABLE" || source == "NONE") return emptyList()
        val modes = modesOf(line)
        val urban = modes.any {
            it == TransitFilterMode.TRAM || it == TransitFilterMode.BUS ||
                it == TransitFilterMode.TROLLEYBUS || it == TransitFilterMode.METRO
        }
        val maxSegment = when {
            urban -> 500.0
            modes.any {
                it == TransitFilterMode.TRAIN || it == TransitFilterMode.COACH || it == TransitFilterMode.FERRY
            } -> 1_500.0
            else -> 500.0
        }
        val out = mutableListOf<List<LatLng>>()
        var current = mutableListOf(points.first())
        for (i in 1 until points.size) {
            val prev = points[i - 1]
            val next = points[i]
            if (prev.distanceTo(next) > maxSegment) {
                if (current.size >= 2) out.add(current)
                current = mutableListOf(next)
            } else current.add(next)
        }
        if (current.size >= 2) out.add(current)
        // Blank/unknown provenance is not a promise of street geometry: drop parts that are only
        // sparse stop-to-stop chords even when each hop is under the hard split.
        if (source != "ROUTED" && urban) {
            out.removeAll { part ->
                part.size >= 2 && Geo.length(part) / (part.size - 1) > 250.0
            }
        }
        return out
    }

    fun parts(line: Transitous.Line): List<List<LatLng>> =
        line.parts.ifEmpty { splitParts(line) }.filter { it.size >= 2 }

    /** Stable identity of one provider line part; never an index in the current viewport. */
    fun lineKey(line: Transitous.Line, fallback: String = "line"): String =
        line.key.ifBlank {
            val route = line.routeId ?: line.names.firstOrNull() ?: line.vehicle.name.lowercase()
            "transitous:$route:${line.routeIdx ?: 0}:${Geo.revision(line.points)}"
        }.ifBlank { "transitous:$fallback:${Geo.revision(line.points)}" }

    fun partKey(line: Transitous.Line, partIndex: Int, part: List<LatLng>): String =
        "${lineKey(line)}:part:$partIndex:${Geo.revision(part)}"

    fun lineStopPin(stop: TransitStopPlace): String = stop.pinId

    /** Stable identity of one call while inspecting a run; a revisit resolves the same pin. */
    fun tripStopKey(stop: TransitStop): String = stop.id ?: "${stop.name}:${stop.sequence}"

    /** Exactly the inspected run's ordered calls, deduplicated by provider identity, never another trip. */
    fun tripStops(trip: TransitTrip?, limit: Int = 80): List<TransitStop> =
        trip?.rides?.flatMap { it.stopTimes }?.distinctBy(::tripStopKey)?.take(limit).orEmpty()

    /** Cull to the viewport, keep a predictable density cap and local lines above long-distance ones. */
    fun visibleLines(
        lines: List<Transitous.Line>,
        zoom: Double,
        selected: Set<TransitFilterMode>,
        bounds: SignalBounds? = null,
    ): List<Transitous.Line> {
        if (zoom < 10.0 || selected.isEmpty()) return emptyList()
        val cap = when {
            zoom < 11.0 -> 60
            zoom < 13.0 -> 140
            zoom < 15.0 -> 260
            else -> 420
        }
        // Unrouted stops-only shapes have no drawable parts; do not let them consume the density cap.
        val filtered = dedupeBranches(filterLines(lines, selected)).filter { parts(it).isNotEmpty() }
        val inView = if (bounds == null) filtered else filtered.filter { line ->
            boundsIntersects(line.points, bounds)
        }
        return inView.sortedWith(
            compareBy<Transitous.Line> { importance(it) }
                .thenBy { lineKey(it) },
        ).take(cap)
    }

    private fun importance(line: Transitous.Line): Int {
        val modes = modesOf(line)
        return when {
            TransitFilterMode.METRO in modes -> 0
            TransitFilterMode.TRAM in modes -> 1
            TransitFilterMode.TRAIN in modes -> 2
            TransitFilterMode.TROLLEYBUS in modes -> 3
            TransitFilterMode.BUS in modes -> 4
            TransitFilterMode.COACH in modes -> 5
            else -> 6
        }
    }

    private fun boundsIntersects(points: List<LatLng>, b: SignalBounds): Boolean {
        if (points.isEmpty()) return false
        val minLat = points.minOf { it.lat }
        val maxLat = points.maxOf { it.lat }
        val minLng = points.minOf { it.lng }
        val maxLng = points.maxOf { it.lng }
        return maxLat >= b.south && minLat <= b.north && maxLng >= b.west && minLng <= b.east
    }

    /** Stops for the Lines layer when standalone Stops is off, only at a useful city zoom. */
    fun lineOwnedStopsAllowed(zoom: Double, linesOn: Boolean, stopsOn: Boolean, selected: Set<TransitFilterMode>): Boolean =
        linesOn && !stopsOn && selected.isNotEmpty() && zoom >= LINE_OWNED_STOP_MIN_ZOOM

    fun maxLineParts(lines: List<Transitous.Line>, limit: Int = 12): List<Transitous.Line> =
        lines.sortedWith(compareBy<Transitous.Line> { importance(it) }.thenBy { lineKey(it) }).take(max(0, limit))
}
