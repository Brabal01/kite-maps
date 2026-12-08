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
                "TROLLEYBUS", "TROLLEY_BUS" -> TROLLEYBUS
                "SUBWAY", "METRO" -> METRO
                "REGIONAL_RAIL", "NIGHT_RAIL", "HIGHSPEED_RAIL", "LONG_DISTANCE", "SUBURBAN",
                "RAIL", "TRAIN" -> TRAIN
                "COACH", "LONG_DISTANCE_BUS" -> COACH
                "FERRY", "SHIP" -> FERRY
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

/**
 * Pure filtering, density and geometry rules shared by the Layers sheet, MapLibre and MapKit.
 * A mode selection is a filter only when at least one chip is active; an empty selection means
 * "no filter", which is what the default all-off strip shows.
 */
object TransitLayers {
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

    fun matches(selected: Set<TransitFilterMode>, modes: Set<TransitFilterMode>): Boolean =
        selected.isEmpty() || modes.any { it in selected }

    fun filterLines(lines: List<Transitous.Line>, selected: Set<TransitFilterMode>): List<Transitous.Line> =
        lines.filter { matches(selected, modesOf(it)) }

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

    /** Cull to the viewport, keep a predictable density cap and local lines above long-distance ones. */
    fun visibleLines(
        lines: List<Transitous.Line>,
        zoom: Double,
        selected: Set<TransitFilterMode>,
        bounds: SignalBounds? = null,
    ): List<Transitous.Line> {
        if (zoom < 10.0) return emptyList()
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
        linesOn && !stopsOn && selected.isNotEmpty() && zoom >= 14.0

    fun maxLineParts(lines: List<Transitous.Line>, limit: Int = 12): List<Transitous.Line> =
        lines.sortedWith(compareBy<Transitous.Line> { importance(it) }.thenBy { lineKey(it) }).take(max(0, limit))
}
