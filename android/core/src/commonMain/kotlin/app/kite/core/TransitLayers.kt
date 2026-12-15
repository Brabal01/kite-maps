package app.kite.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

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
            // Provider tags are not one enum: Oběhy sends lower-case "rail", Transitous sends
            // LONG_DISTANCE / REGIONAL_RAIL / SUBURBAN, and FlixBus is sometimes only a GTFS
            // route_type 3. Normalise punctuation/case once so a known mode can never fall out
            // of the filter because a provider spells it differently.
            val raw = mode?.trim()?.uppercase()?.replace('-', '_')?.replace(' ', '_')
            when (raw) {
                "COACH", "LONG_DISTANCE_BUS", "INTERCITY_BUS", "INTERCITY_COACH" -> return COACH
                "TROLLEYBUS", "TROLLEY_BUS", "TROLEJBUS" -> return TROLLEYBUS
                "FERRY", "SHIP", "FERRY_BOAT", "WATERBUS" -> return FERRY
            }
            when (routeType) {
                0, 5 -> return TRAM
                1 -> return METRO
                2, 12 -> return TRAIN
                3 -> return BUS
                4 -> return FERRY
                11 -> return TROLLEYBUS
            }
            return when (raw) {
                "TRAM", "TRAMVAJ", "CABLE_CAR", "CABLE_TRAM", "FUNICULAR", "AERIAL_LIFT" -> TRAM
                "BUS", "AUTOBUS", "FLEX", "ODM" -> BUS
                "SUBWAY", "METRO", "UNDERGROUND" -> METRO
                "REGIONAL_RAIL", "NIGHT_RAIL", "HIGHSPEED_RAIL", "LONG_DISTANCE", "SUBURBAN",
                "RAIL", "VLAK", "TRAIN", "HEAVY_RAIL", "LIGHT_RAIL", "COMMUTER_RAIL", "INTERCITY_RAIL" -> TRAIN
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

/** Zoom bands of the one transit-map policy: city overview, district, street. */
enum class TransitZoomBand { CITY, DISTRICT, STREET }

/**
 * One stop classified against the visible network. [ownedLineKeys] is real route-details
 * identity; [onLine] also accepts measured shape proximity. Nothing here invents a stop:
 * markers are only ever built from provider stops the caller already holds.
 */
data class TransitStopMarker(
    val stop: TransitStopPlace,
    val ownedLineKeys: Set<String> = emptySet(),
    val nearbyLineCount: Int = 0,
    val onLine: Boolean = false,
    val interchange: Boolean = false,
    val endpoint: Boolean = false,
    /** Key of the most specific line serving this stop, for its dot/line colour. */
    val primaryLineKey: String? = null,
) {
    val pinId: String get() = stop.pinId
    val isPriority: Boolean get() = interchange || endpoint
}

/** One numbered line label on its own line, anchored by arc length on the longest part. */
data class TransitLineLabel(
    val line: Transitous.Line,
    val name: String,
    val anchor: LatLng,
    /** 1 = trunk label allowed at city zoom; 2 = label only from [TransitLayers.LINE_LABEL_ZOOM]. */
    val tier: Int,
)

/**
 * Pure filtering, density and geometry rules shared by the Layers sheet, MapLibre and MapKit.
 * Lines are explicitly opt-in: an empty mode selection shows no lines and no mode chip selected.
 * Stops remain independent, so an empty selection still shows all stops when that layer is on.
 */
object TransitLayers {
    /** Background network parts are one native stroke; casing is reserved for active rides. */
    const val BACKGROUND_LINE_CASING = false
    /** Stops are useful from neighbourhood/city zoom, not only at the old zoom-14 cutoff. */
    const val STOP_MIN_ZOOM = 12.5
    const val STOP_LABEL_ZOOM = 14.5
    const val LINE_OWNED_STOP_MIN_ZOOM = 13.0

    // --- Stage A: one zoom-aware styling/visibility policy for both engines. ---
    // Widths below are reference-zoom (14) bases; each engine scales them by the shared
    // RouteLineScale curve itself (MapLibre zoom expression, MapKit renderer width), so a
    // zoom change never rebuilds geometry/overlays in either renderer.
    /** Trunk labels (metro/tram/train) become orderly at city overview. */
    const val TRUNK_LABEL_ZOOM = 11.0
    /** Every labelled line may carry a name from here (the long-standing street threshold). */
    const val LINE_LABEL_ZOOM = 13.0
    /** High-priority station dots are a city-overview device, below the glyph threshold. */
    const val CITY_DOT_ZOOM = 11.0
    const val CITY_TRUNK_LABEL_LIMIT = 24
    const val LINE_LABEL_LIMIT = 48
    const val CITY_DOT_LIMIT = 24
    /** One alpha for the whole background network in every band; width carries the zoom change. */
    const val BACKGROUND_LINE_ALPHA = 0.88
    /** A stop this far from a drawn shape is on that line for dot/label purposes. */
    const val STOP_ON_LINE_METERS = 60.0
    /** A stop this far from a line's first/last drawn point is that line's endpoint stop. */
    const val STOP_ENDPOINT_METERS = 80.0

    fun bandFor(zoom: Double): TransitZoomBand = when {
        zoom < STOP_MIN_ZOOM -> TransitZoomBand.CITY
        zoom < STOP_LABEL_ZOOM -> TransitZoomBand.DISTRICT
        else -> TransitZoomBand.STREET
    }

    /** Metro/tram/train form the labelled trunk network at city overview; bus/coach stay local. */
    fun isTrunk(line: Transitous.Line): Boolean {
        val modes = modesOf(line)
        return TransitFilterMode.METRO in modes || TransitFilterMode.TRAM in modes ||
            TransitFilterMode.TRAIN in modes
    }

    /** Thin, consistent reference width by the line's most specific mode. */
    fun lineBaseWidth(line: Transitous.Line): Double = when (TransitStyle.primaryMode(modesOf(line), line.vehicle)) {
        TransitFilterMode.METRO -> 2.6
        TransitFilterMode.TRAM -> 2.5
        TransitFilterMode.TRAIN -> 2.3
        TransitFilterMode.TROLLEYBUS -> 2.1
        TransitFilterMode.BUS -> 2.0
        TransitFilterMode.COACH, TransitFilterMode.FERRY -> 1.8
        null -> 2.0
    }

    /** Screen width at [zoom] under the shared curve — the value both engines converge on. */
    fun lineWidthAt(line: Transitous.Line, zoom: Double): Double =
        RouteLineScale.width(lineBaseWidth(line), zoom)

    /** City dots replace glyphs only in the city band; street keeps the existing type glyphs. */
    fun dotsAllowed(zoom: Double, linesOn: Boolean): Boolean =
        linesOn && zoom >= CITY_DOT_ZOOM && zoom < STOP_MIN_ZOOM

    /** Minimum on-screen separation between labels of *different* lines, in pixels. */
    const val LABEL_MIN_PX = 48.0

    /** [LABEL_MIN_PX] at [zoom] expressed in metres at latitude [lat] (Web-Mercator scale). */
    fun labelSeparationMeters(zoom: Double, lat: Double): Double =
        LABEL_MIN_PX * 156543.03392 * cos(lat * PI / 180.0) / 2.0.pow(zoom)

    /**
     * The labels both engines may draw at [zoom], in draw order. Trunks are numbered from
     * [TRUNK_LABEL_ZOOM] (capped at [CITY_TRUNK_LABEL_LIMIT]); all lines join at
     * [LINE_LABEL_ZOOM] under the shared [LINE_LABEL_LIMIT]. A shared corridor emits one
     * label per real name (max three) spread along its longest part, so no service is hidden
     * behind another's number. Anchors are by arc length, never vertex index. Labels of
     * different lines additionally keep [LABEL_MIN_PX] of screen separation (Stage D):
     * importance order places trunks first, later lines stagger along their own part to
     * the first fraction that clears already-placed labels, and a line with no clear
     * fraction stays unlabelled rather than stacking badges on its neighbour.
     */
    fun lineLabelPlan(lines: List<Transitous.Line>, zoom: Double): List<TransitLineLabel> {
        if (zoom < TRUNK_LABEL_ZOOM) return emptyList()
        val ordered = lines.sortedWith(compareBy<Transitous.Line> { importance(it) }.thenBy { lineKey(it) })
        val out = mutableListOf<TransitLineLabel>()
        var trunkLabels = 0
        for (line in ordered) {
            if (out.size >= LINE_LABEL_LIMIT) break
            val names = line.names.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(3)
            if (names.isEmpty()) continue
            val part = parts(line).maxByOrNull { Geo.length(it) } ?: continue
            // Trunks past the city cap still earn their name at street zoom, as tier 2.
            var tier = if (isTrunk(line)) 1 else 2
            if (tier == 1 && trunkLabels >= CITY_TRUNK_LABEL_LIMIT) tier = 2
            if (tier == 2 && zoom < LINE_LABEL_ZOOM) continue
            val fractions = when (names.size) {
                1 -> listOf(0.5)
                2 -> listOf(0.38, 0.62)
                else -> listOf(0.3, 0.5, 0.7)
            }
            for ((i, name) in names.withIndex()) {
                if (out.size >= LINE_LABEL_LIMIT) break
                if (tier == 1 && trunkLabels >= CITY_TRUNK_LABEL_LIMIT) break
                val total = Geo.length(part)
                // Own names keep their spread fractions; other lines' labels must clear
                // screen separation — stagger along this part before giving up the name.
                val tries = (listOf(fractions[i]) + STAGGER_FRACTIONS).distinct()
                var placed: TransitLineLabel? = null
                for (fraction in tries) {
                    val anchor = Geo.point(part, total * fraction)
                    val separation = labelSeparationMeters(zoom, anchor.lat)
                    val blocked = out.any { other ->
                        lineKey(other.line) != lineKey(line) &&
                            other.anchor.distanceTo(anchor) < separation
                    }
                    if (!blocked) {
                        placed = TransitLineLabel(line, name, anchor, tier)
                        break
                    }
                }
                if (placed != null) {
                    out += placed
                    if (tier == 1) trunkLabels++
                }
            }
        }
        return out
    }

    /**
     * Classify held provider stops against the visible lines. Route-details ownership
     * ([ownedLineKeysByPin], pinId -> line keys) is identity; shape proximity within
     * [STOP_ON_LINE_METERS] is evidence a standalone stop sits on a line. Endpoints are
     * measured only to a line's overall first/last drawn points, never to a split gap.
     */
    fun markStops(
        stops: List<TransitStopPlace>,
        lines: List<Transitous.Line>,
        ownedLineKeysByPin: Map<String, Set<String>> = emptyMap(),
        maxOffsetMeters: Double = STOP_ON_LINE_METERS,
        endpointMeters: Double = STOP_ENDPOINT_METERS,
    ): List<TransitStopMarker> {
        if (stops.isEmpty()) return emptyList()
        val prepared = lines.mapNotNull { line ->
            val lineParts = parts(line)
            if (lineParts.isEmpty()) null else Triple(
                line,
                lineParts.map { part -> part to Geo.cumulative(part) },
                listOfNotNull(lineParts.first().firstOrNull(), lineParts.last().lastOrNull()),
            )
        }
        val byKey = prepared.associateBy { lineKey(it.first) }
        return stops.map { stop ->
            val at = stop.location
            val dLat = maxOffsetMeters / 110_540.0
            val dLng = maxOffsetMeters / (111_320.0 * cos(at.lat * PI / 180.0)).coerceAtLeast(1.0)
            var nearbyCount = 0
            var primary: Transitous.Line? = null
            for ((line, lineParts, _) in prepared) {
                val b = line.bounds ?: continue
                if (at.lat !in (b.south - dLat)..(b.north + dLat) || at.lng !in (b.west - dLng)..(b.east + dLng)) {
                    continue
                }
                if (lineParts.any { (part, cum) -> Geo.project(at, part, cum).offset <= maxOffsetMeters }) {
                    nearbyCount++
                    if (primary == null || importance(line) < importance(primary)) primary = line
                }
            }
            val ownedKeys = ownedLineKeysByPin[stop.pinId].orEmpty()
            if (ownedKeys.isNotEmpty()) {
                val ownedPrimary = ownedKeys.mapNotNull { byKey[it]?.first }
                    .minWithOrNull(compareBy<Transitous.Line> { importance(it) }.thenBy { lineKey(it) })
                if (ownedPrimary != null) primary = ownedPrimary
            }
            val endpoint = prepared.any { (_, _, ends) -> ends.any { at.distanceTo(it) <= endpointMeters } }
            TransitStopMarker(
                stop = stop,
                ownedLineKeys = ownedKeys,
                nearbyLineCount = nearbyCount,
                onLine = nearbyCount > 0 || ownedKeys.isNotEmpty(),
                interchange = ownedKeys.size >= 2 || nearbyCount >= 2 || modesOf(stop).size >= 2,
                endpoint = endpoint,
                primaryLineKey = primary?.let { lineKey(it) },
            )
        }
    }

    /**
     * Dense-view order shared by glyph caps and label selection: interchange, then endpoint,
     * then on-line, then most modes, then nearest, then stable pin id. Deterministic always.
     */
    fun rankStops(markers: List<TransitStopMarker>, center: LatLng? = null): List<TransitStopMarker> =
        markers.sortedWith(
            compareByDescending<TransitStopMarker> { it.interchange }
                .thenByDescending { it.endpoint }
                .thenByDescending { it.onLine }
                .thenByDescending { modesOf(it.stop).size }
                .thenBy { center?.let { c -> it.stop.location.distanceTo(c) } ?: 0.0 }
                .thenBy { it.pinId },
        )

    /**
     * High-priority stations as city dots: interchange/endpoint stops that really sit on a
     * visible line (by ownership or proximity), ranked, capped. Never invents a stop and
     * never promotes a far-off standalone pin into a line station.
     */
    fun dotPlan(
        stops: List<TransitStopPlace>,
        lines: List<Transitous.Line>,
        ownedLineKeysByPin: Map<String, Set<String>> = emptyMap(),
        limit: Int = CITY_DOT_LIMIT,
    ): List<TransitStopMarker> {
        if (limit <= 0 || lines.isEmpty() || stops.isEmpty()) return emptyList()
        return rankStops(markStops(stops, lines, ownedLineKeysByPin))
            .filter { it.isPriority && it.onLine }
            .take(limit)
    }

    private val STAGGER_FRACTIONS = listOf(0.5, 0.38, 0.62, 0.3, 0.7, 0.44, 0.56)

    /** Human mode list for a tapped background line, from its real provider modes. */
    fun lineModesLabel(line: Transitous.Line): String {
        val known = modesOf(line).sortedBy { it.ordinal }
        return if (known.isEmpty()) line.vehicle.label else known.joinToString(", ") { it.label }
    }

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

    /** A typed stop mode, using GTFS route_type only as the provider's documented fallback. */
    fun stopGlyphForMode(mode: String?, routeType: Int? = null): TransitStopGlyph =
        stopGlyph(listOfNotNull(TransitFilterMode.fromRaw(mode, routeType)?.key))

    /** Stop mode inferred from the exact ride legs that own a line or inspected trip. */
    fun stopGlyphForLegs(legs: Iterable<TransitLeg>): TransitStopGlyph =
        stopGlyph(legs.mapNotNull { TransitFilterMode.fromRaw(it.mode, it.routeType)?.key })

    /** Live vehicles use the same verified mode vocabulary as stops, with a neutral fallback. */
    fun vehicleKind(mode: String): String =
        stopGlyphForMode(mode).key.removePrefix("transit-stop-").ifBlank { "other" }

    /** True for every Aurora stop symbol, including the adjacent text label marker. */
    fun isTransitStopKind(kind: String): Boolean =
        kind == "transit-stop-label" || TransitStopGlyph.entries.any { it.key == kind }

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
            val shape = minOf(line.shapeRevision, line.reverseShapeRevision)
            seen.add("$name:${line.modes.sortedBy { it.ordinal }}:$shape")
        }
    }

    fun filterStops(stops: List<TransitStopPlace>, selected: Set<TransitFilterMode>): List<TransitStopPlace> =
        stops.filter { matches(selected, modesOf(it)) }

    /** A late stop answer may never leave pins from the previous city on the current viewport. */
    fun stopsInView(stops: List<TransitStopPlace>, bounds: SignalBounds?): List<TransitStopPlace> =
        if (bounds == null) stops else stops.filter { bounds.contains(it.location) }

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
        val modes = modesOf(line)
        val railBound = modes.any { it == TransitFilterMode.TRAM || it == TransitFilterMode.METRO }
        val urban = modes.any {
            it == TransitFilterMode.TRAM || it == TransitFilterMode.BUS ||
                it == TransitFilterMode.TROLLEYBUS || it == TransitFilterMode.METRO
        }
        // NONE means there is no provider geometry at all. TIMETABLE bus-only chords would
        // recreate the Photo 2 spiderweb, but a segment shared with a tram/metro is the provider's
        // documented stop-to-stop map shape and must not be hidden by its bus sibling. Keep those
        // bounded segments; the hard split below still refuses an implausible long jump.
        if (source == "NONE") return emptyList()
        if (source == "TIMETABLE" && !railBound) return emptyList()
        val maxSegment = when {
            // A rail segment is a stop-to-stop map piece; long urban tram stop spacing must not
            // turn it into two single-point parts. The 2 km bound still refuses an implausible
            // gap, and 5 km+ chords remain split/dropped.
            railBound -> 2_000.0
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
        // sparse stop-to-stop chords even when each hop is under the hard split. Rail-bound
        // segments are the documented map shape and keep their bounded stop-to-stop pieces.
        if (!railBound && source != "ROUTED" && urban) {
            out.removeAll { part ->
                part.size >= 2 && Geo.length(part) / (part.size - 1) > 250.0
            }
        }
        return out
    }

    fun parts(line: Transitous.Line): List<List<LatLng>> =
        line.parts.ifEmpty { splitParts(line) }.filter { it.size >= 2 }

    /**
     * Deterministic Douglas-Peucker with a metre tolerance. Endpoints and every bend farther than
     * the tolerance are kept; this is background network context, not the active ride geometry.
     */
    fun simplifyPart(points: List<LatLng>, toleranceMeters: Double = 9.0): List<LatLng> {
        if (points.size <= 2 || toleranceMeters <= 0.0) return points
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.lastIndex] = true
        val pending = mutableListOf(0 to points.lastIndex)
        while (pending.isNotEmpty()) {
            val (first, last) = pending.removeAt(pending.lastIndex)
            if (last <= first + 1) continue
            var farthest = -1
            var distance = 0.0
            for (i in first + 1 until last) {
                val d = pointSegmentMeters(points[i], points[first], points[last])
                if (d > distance) {
                    distance = d
                    farthest = i
                }
            }
            if (farthest >= 0 && distance > toleranceMeters) {
                keep[farthest] = true
                pending += first to farthest
                pending += farthest to last
            }
        }
        return points.indices.filter { keep[it] }.map { points[it] }
    }

    private fun pointSegmentMeters(p: LatLng, a: LatLng, b: LatLng): Double {
        val k = cos(p.lat * PI / 180.0) * 111_320.0
        val ax = (a.lng - p.lng) * k
        val ay = (a.lat - p.lat) * 110_540.0
        val bx = (b.lng - p.lng) * k
        val by = (b.lat - p.lat) * 110_540.0
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 > 0.0) {
            max(0.0, kotlin.math.min(1.0, -(ax * dx + ay * dy) / len2))
        } else 0.0
        val x = ax + t * dx
        val y = ay + t * dy
        return sqrt(x * x + y * y)
    }

    /** Stable identity of one provider line part; never an index in the current viewport. */
    fun lineKey(line: Transitous.Line, fallback: String = "line"): String =
        line.key.ifBlank {
            val route = line.routeId ?: line.names.firstOrNull() ?: line.vehicle.name.lowercase()
            "transitous:$route:${line.routeIdx ?: 0}:${Geo.revision(line.points)}"
        }.ifBlank { "transitous:$fallback:${Geo.revision(line.points)}" }

    /** Precomputed by the parser; direct/test lines fall back to one local revision. */
    fun partRevision(line: Transitous.Line, partIndex: Int, part: List<LatLng>): Long =
        line.partRevisions.getOrNull(partIndex) ?: Geo.revision(part)

    fun partKey(line: Transitous.Line, partIndex: Int, part: List<LatLng>): String =
        line.partKeys.getOrNull(partIndex)
            ?: "${lineKey(line)}:part:$partIndex:${partRevision(line, partIndex, part)}"

    fun lineStopPin(stop: TransitStopPlace): String = stop.pinId

    /** Fill a route-details stop's missing modes from the exact selected line, never overriding it. */
    fun withLineModes(stop: TransitStopPlace, line: Transitous.Line): TransitStopPlace {
        val modes = line.modes.ifEmpty {
            setOfNotNull(TransitFilterMode.fromVehicle(line.vehicle))
        }
        return if (stop.modes.isEmpty() && modes.isNotEmpty()) {
            stop.copy(modes = modes.map { it.key })
        } else stop
    }

    /**
     * Provider identity of one stop/call while inspecting a run. A loop revisit keeps the same
     * base key; see [TransitStopVisit] / [stopVisitKey] for the per-visit occurrence identity.
     */
    fun tripStopKey(stop: TransitStop): String = stop.id ?: "${stop.name}:${stop.sequence}"

    /** One ordered call plus how many times that same stop identity was visited before it. */
    data class TransitStopVisit(val stop: TransitStop, val occurrenceIndex: Int) {
        val key: String get() = stopVisitKey(stop, occurrenceIndex)
    }

    fun stopVisitKey(stop: TransitStop, occurrenceIndex: Int): String =
        "${tripStopKey(stop)}#$occurrenceIndex"

    /** Occurrence index per raw ordered call, counting repeats of the same provider identity. */
    fun stopVisits(stops: List<TransitStop>): List<TransitStopVisit> {
        val counts = mutableMapOf<String, Int>()
        return stops.map { stop ->
            val base = tripStopKey(stop)
            val occurrence = counts[base] ?: 0
            counts[base] = occurrence + 1
            TransitStopVisit(stop, occurrence)
        }
    }

    /**
     * Ordered calls of the inspected run with duplicate provider rows (same identity AND same
     * sequence) collapsed, while a loop's second visit to the same stop id is preserved with its
     * own occurrence index. Never leaks another trip.
     */
    fun tripStopVisits(trip: TransitTrip?, limit: Int = 80): List<TransitStopVisit> {
        if (trip == null || limit <= 0) return emptyList()
        val counts = mutableMapOf<String, Int>()
        val seenCalls = mutableSetOf<String>()
        val out = mutableListOf<TransitStopVisit>()
        for (stop in trip.rides.flatMap { it.stopTimes }) {
            val base = tripStopKey(stop)
            if (!seenCalls.add("$base#${stop.sequence}")) continue
            val occurrence = counts[base] ?: 0
            counts[base] = occurrence + 1
            out += TransitStopVisit(stop, occurrence)
            if (out.size >= limit) break
        }
        return out
    }

    /** Exactly the inspected run's ordered calls, deduplicated only by call identity, never another trip. */
    fun tripStops(trip: TransitTrip?, limit: Int = 80): List<TransitStop> =
        tripStopVisits(trip, limit).map { it.stop }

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
            boundsIntersects(line, bounds)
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

    private fun boundsIntersects(line: Transitous.Line, b: SignalBounds): Boolean {
        val box = line.bounds ?: return false
        return box.north >= b.south && box.south <= b.north &&
            box.east >= b.west && box.west <= b.east
    }

    /** Stops for the Lines layer when standalone Stops is off, only at a useful city zoom. */
    fun lineOwnedStopsAllowed(zoom: Double, linesOn: Boolean, stopsOn: Boolean, selected: Set<TransitFilterMode>): Boolean =
        linesOn && !stopsOn && selected.isNotEmpty() && zoom >= LINE_OWNED_STOP_MIN_ZOOM

    fun maxLineParts(lines: List<Transitous.Line>, limit: Int = 12): List<Transitous.Line> =
        lines.sortedWith(compareBy<Transitous.Line> { importance(it) }.thenBy { lineKey(it) }).take(max(0, limit))

    /** Bounded set of distinct provider routes for line-owned stop lookups. */
    fun maxLineRoutes(lines: List<Transitous.Line>, limit: Int = 12): List<Transitous.Line> =
        lines.sortedWith(compareBy<Transitous.Line> { importance(it) }.thenBy { lineKey(it) })
            .distinctBy { it.routeIdx?.toString() ?: it.routeId ?: lineKey(it) }
            .take(max(0, limit))
}

/** One requested transit-line viewport, including the provider's zoom bucket. */
data class TransitLineWindow(
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
    val zoom: Int,
) {
    fun contains(other: TransitLineWindow): Boolean =
        other.south >= south && other.west >= west && other.north <= north && other.east <= east

    /** A wider request window keeps a small pan reusable without repeated heavy fetches. */
    fun expanded(fraction: Double): TransitLineWindow {
        val dLat = (north - south) * fraction
        val dLng = (east - west) * fraction
        return copy(south = south - dLat, west = west - dLng, north = north + dLat, east = east + dLng)
    }

    val key: String get() = fmt("%.3f,%.3f,%.3f,%.3f:%d", south, west, north, east, zoom)
}

/** Bounded LRU of parsed line windows; returning to a recent city is cheap and drawable. */
class TransitLineWindowCache(private val maxEntries: Int = 4) {
    data class Hit(val window: TransitLineWindow, val lines: List<Transitous.Line>)
    private val entries = LinkedHashMap<String, Hit>()

    fun find(view: TransitLineWindow): Hit? {
        val found = entries.values.firstOrNull { e ->
            e.window.contains(view) && kotlin.math.abs(e.window.zoom - view.zoom) <= 2
        } ?: return null
        // Touch the hit so the four most recently visited cities survive a fast jump chain.
        entries.remove(found.window.key)
        entries[found.window.key] = found
        return found
    }

    fun remember(window: TransitLineWindow, lines: List<Transitous.Line>) {
        entries.remove(window.key)
        entries[window.key] = Hit(window, lines)
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
    }

    fun clear() = entries.clear()
    fun size(): Int = entries.size
}

/** Failure windows are local to the requested box; city A cannot block city B. */
class TransitLineBackoff(private val maxEntries: Int = 8) {
    private val untilByKey = LinkedHashMap<String, Pair<TransitLineWindow, Long>>()

    fun blocked(view: TransitLineWindow, now: Long): Boolean {
        val expired = untilByKey.filterValues { it.second <= now }.keys
        for (key in expired) untilByKey.remove(key)
        return untilByKey.values.any { (window, until) ->
            until > now && window.contains(view) && kotlin.math.abs(window.zoom - view.zoom) <= 2
        }
    }

    fun fail(window: TransitLineWindow, now: Long, until: Long) {
        untilByKey.remove(window.key)
        untilByKey[window.key] = window to until
        while (untilByKey.size > maxEntries) untilByKey.remove(untilByKey.keys.first())
    }

    fun clear() = untilByKey.clear()
}

/**
 * A provider answer is publishable only for the viewport that is still on screen. Kept pure so
 * the Apple and MapLibre paths can never disagree about a late city's answer.
 */
object TransitLineResponsePolicy {
    fun accepts(request: TransitLineWindow, current: TransitLineWindow?, requestZoom: Int): Boolean {
        if (current == null) return false
        if (!request.contains(current)) return false
        return kotlin.math.abs(current.zoom - requestZoom) <= 2
    }
}

/** Engine state for the Lines row; the UI supplies the EN/CZ copy. */
enum class TransitLineFeedState { IDLE, CHOOSE_MODE, ZOOM_IN, LOADING, READY, EMPTY, UNAVAILABLE }

data class TransitLineFeedStatus(
    val state: TransitLineFeedState = TransitLineFeedState.IDLE,
    /** Parsed lines in the last answer, used only as an optional ready detail. */
    val lines: Int = 0,
)

/**
 * J (Block C4): deterministic Apple MapKit overlay budget for dense transit networks.
 *
 * Hundreds of bus polylines (each with a casing partner) make MapKit's per-overlay
 * renderers the pinch-zoom bottleneck the owner reported. The contract keeps at most
 * [MAX_ITEMS] transit parts: the focused line always wins, then Metro > Tram > Train >
 * Trolleybus > Bus by mode priority, nearest to the viewport centre first. MapLibre's
 * GPU vector layers are unaffected — this budget applies only to the Apple snapshot.
 */
object TransitOverlayBudget {
    const val MAX_ITEMS = 220
    const val DENSE_THRESHOLD = 80

    fun modePriority(mode: TransitFilterMode?): Int = when (mode) {
        TransitFilterMode.METRO -> 0
        TransitFilterMode.TRAM -> 1
        TransitFilterMode.TRAIN -> 2
        TransitFilterMode.TROLLEYBUS -> 3
        TransitFilterMode.BUS -> 4
        TransitFilterMode.COACH -> 5
        TransitFilterMode.FERRY -> 6
        null -> 7
    }

    fun linePriority(line: Transitous.Line): Int =
        TransitLayers.modesOf(line).minOfOrNull { modePriority(it) } ?: 7

    /**
     * Selects lines fitting the part budget: focused first, then mode priority, then
     * distance of the line's first point to [center]. Lines that would overflow the
     * budget are skipped (smaller nearer lines may still fit); the result is capped at
     * [maxItems] total parts. Deterministic for identical inputs.
     */
    fun selectLines(
        lines: List<Transitous.Line>,
        focusedKey: String?,
        center: LatLng?,
        maxItems: Int = MAX_ITEMS,
    ): List<Transitous.Line> {
        if (center == null) return lines
        fun anchor(line: Transitous.Line): LatLng? =
            TransitLayers.parts(line).firstOrNull()?.firstOrNull()
        val ordered = lines.sortedWith(
            compareBy<Transitous.Line> { line -> if (TransitLayers.lineKey(line) == focusedKey) 0 else 1 }
                .thenBy { linePriority(it) }
                .thenBy { line -> anchor(line)?.distanceTo(center) ?: Double.MAX_VALUE },
        )
        val selected = mutableListOf<Transitous.Line>()
        var parts = 0
        for (line in ordered) {
            val count = TransitLayers.parts(line).size
            if (selected.isEmpty() || parts + count <= maxItems) {
                selected += line
                parts += count
            }
        }
        return selected
    }

    /** Total drawn parts for a line set (the budget unit Apple MapKit pays per overlay). */
    fun totalParts(lines: List<Transitous.Line>): Int = lines.sumOf { TransitLayers.parts(it).size }
}
