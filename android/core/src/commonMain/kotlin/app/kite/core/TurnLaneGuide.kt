package app.kite.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Mapped `turn:lanes` enrichment for driving routes that carry no lane payload.
 *
 * OSM turn-lane values are ordered in travel direction. `/forward` and `/backward` are resolved
 * from the way's node orientation, and `oneway=-1` means travel runs against that orientation.
 * A way is attached only when the route's approach and the way agree in position and direction,
 * the way actually ends at the maneuver, and at least one lane explicitly serves that maneuver.
 * Apple's own shape and instructions are never changed; only [Maneuver.lanes]/[Maneuver.lanesAt]
 * are filled.
 */
object TurnLaneGuide {
    private const val MAX_SPOTS = 40
    private const val WAY_RADIUS_METERS = 35.0
    private const val MAX_APPROACH_OFFSET_METERS = 12.0
    private const val MAX_HEADING_DELTA = 45.0
    private const val MAX_WAY_TAIL_METERS = 60.0
    private const val MAX_JUNCTION_OFFSET_METERS = 45.0
    private const val CACHE_MS = 120_000L
    private const val CACHE_ENTRIES = 3

    private class Cached(val key: String, val at: Long, val ways: List<Roundabouts.Way>)

    private val cacheLock = KLock()
    private val cache = ArrayDeque<Cached>()
    private val gate = Mutex()

    /** Fetch and apply mapped lanes; null when nothing was found or the route is not eligible. */
    suspend fun enrich(route: Route, fromMeters: Double = 0.0): Route? {
        if (route.mode != TravelMode.DRIVE) return null
        val spots = spots(route, fromMeters)
        if (spots.isEmpty()) return null
        val ways = waysFor(spots) ?: return null
        return withContext(Dispatchers.Default) { apply(route, ways) }
    }

    /**
     * Same preview/Start maneuvers reuse a bounded parsed-way cache instead of asking Overpass
     * again. Different approaches get their own key.
     */
    suspend fun waysFor(spots: List<LatLng>, now: Long = nowMillis()): List<Roundabouts.Way>? {
        if (spots.isEmpty()) return null
        val key = spots.joinToString(";") { fmt("%.5f,%.5f", it.lat, it.lng) }
        // Coalesce preview and Start asking for the same Apple maneuvers.
        return gate.withLock {
            cacheLock.locked {
                val hit = cache.firstOrNull { it.key == key && now - it.at in 0..CACHE_MS }
                if (hit != null) return@withLock hit.ways
            }
            val data = fetch(spots) ?: return@withLock null
            val ways = withContext(Dispatchers.Default) { parse(data) }
            cacheLock.locked {
                cache.removeAll { it.key == key }
                cache.addLast(Cached(key, now, ways))
                while (cache.size > CACHE_ENTRIES) cache.removeFirst()
            }
            ways
        }
    }

    fun clearCacheForTests() {
        cacheLock.locked { cache.clear() }
    }

    fun needsMapping(step: Maneuver): Boolean =
        (step.lanes.isEmpty() || step.lanes.all { it.synthetic }) && supported(step.type) && !step.silent

    fun spots(route: Route, fromMeters: Double = 0.0): List<LatLng> = route.maneuvers.asSequence()
        .filter { it.alongMeters >= fromMeters && needsMapping(it) }
        .map { it.location }
        .take(MAX_SPOTS).toList()

    suspend fun fetch(spots: List<LatLng>): ByteArray? {
        if (spots.isEmpty()) return null
        val around = spots.joinToString("") { p ->
            fun clause(key: String) = "way[\"$key\"](around:$WAY_RADIUS_METERS,${p.lat.plain()},${p.lng.plain()});"
            clause("turn:lanes") + clause("turn:lanes:forward") + clause("turn:lanes:backward")
        }
        val q = "[out:json][timeout:25];($around);out body geom 8000;"
        return Overpass.query(q)
    }

    fun parse(data: ByteArray): List<Roundabouts.Way> = Roundabouts.parse(data)

    /** Pure enrichment over an already fetched way set. Null when no maneuver gained lanes. */
    fun apply(route: Route, ways: List<Roundabouts.Way>): Route? {
        if (route.mode != TravelMode.DRIVE || ways.isEmpty()) return null
        val out = route.deep()
        val cum = Geo.cumulative(route.polyline)
        var changed = false
        for (m in out.maneuvers) {
            if (!needsMapping(m)) continue
            val lanes = lanesFor(route.polyline, cum, m, ways) ?: continue
            m.lanes = lanes
            m.lanesAt = m.alongMeters
            changed = true
        }
        return if (changed) out else null
    }

    /**
     * A mapped nearer junction. [movement] is the route's real movement there: crossings()
     * only accepts junctions the route passes with bearing continuity (<= 25 degrees), so
     * STRAIGHT is measured evidence for this path, not an assumption. Lane evidence and
     * travel order are preserved end to end into the split cue.
     */
    data class Crossing(
        val meters: Double,
        val lanes: List<Lane>,
        val movement: ManeuverType = ManeuverType.STRAIGHT,
    )

    // Include road topology along the path, even between instructions. One bounded
    // corridor per kilometre, never a request per fix or a bounding box for a whole trip.
    suspend fun corridor(route: Route, from: Double): List<Roundabouts.Way>? = withContext(Dispatchers.Default) {
        val slice = Geo.slice(route.polyline, from, from + 1600.0)
        if (slice.size < 2) return@withContext emptyList()
        val cum = Geo.cumulative(slice)
        val points = (0..(cum.last() / 30).toInt()).map { Geo.point(slice, it * 30.0, cum) } + slice.last()
        val path = points.joinToString(",") { fmt("%.6f,%.6f", it.lat, it.lng) }
        val q = """[out:json][timeout:15];way["highway"~"^(motorway|trunk|primary|secondary|tertiary|residential|unclassified|living_street|service)(_link)?$"](around:35,$path);out body geom 2000;"""
        Overpass.firstAnswer(q, stagger = 4.0) { !Overpass.hasRemark(it) && Json.obj(it)?.get("elements") is List<*> }
            ?.let(::parse)
    }

    /** Additional visual context only. Never insert an instruction into the route. */
    fun crossings(route: Route, from: Double, ways: List<Roundabouts.Way>): List<Crossing> {
        if (route.mode != TravelMode.DRIVE || ways.isEmpty()) return emptyList()
        val line = Geo.slice(route.polyline, max(0.0, from - 35.0), from + 1600.0)
        if (line.size < 2) return emptyList()
        val cum = Geo.cumulative(line)
        val roads = ways.filter { it.tags["access"] !in listOf("private", "no") && it.tags["motor_vehicle"] != "no" }
        val tagged = roads.filter { w -> w.tags.keys.any { it.startsWith("turn:lanes") } }
        if (tagged.isEmpty()) return emptyList()
        val junctions = mutableSetOf<Long>()
        val seen = mutableSetOf<Long>()
        for (road in roads) for (node in road.nodes.distinct()) if (!seen.add(node)) junctions.add(node)
        val found = mutableListOf<Crossing>()
        for (way in tagged) {
            val direction = Roundabouts.onewayDirection(way.tags)
            for (end in listOf(0, way.nodes.lastIndex)) {
                if (end == 0 && direction == 1 || end != 0 && direction == -1) continue
                if (way.nodes[end] !in junctions) continue
                val point = way.points[end]
                val p = Geo.project(point, line, cum)
                if (p.offset > 8.0 || p.along < 25 || p.along + 28 > cum.last()) continue
                val meters = max(0.0, from - 35.0) + p.along
                if (meters <= from || found.any { abs(it.meters - meters) < 10 }) continue
                if (route.maneuvers.any { abs(it.alongMeters - meters) <= 30 &&
                        (it.type != ManeuverType.STRAIGHT || it.usableLanes.isNotEmpty()) }) continue
                val before = Geo.point(line, p.along - 25.0, cum)
                val after = Geo.point(line, p.along + 28.0, cum)
                if (Geo.diff(Geo.bearing(before, point), Geo.bearing(point, after)) > 25) continue
                val step = Maneuver(ManeuverType.STRAIGHT, "", point, p.along, 0.0)
                val approaches = tagged.filter { it.nodes.first() == way.nodes[end] || it.nodes.last() == way.nodes[end] }
                val lanes = lanesFor(line, cum, step, approaches) ?: continue
                if (lanes.any { !it.known } || lanes.all { it.indications == listOf("straight") }) continue
                found += Crossing(meters, lanes, ManeuverType.STRAIGHT)
            }
        }
        return found.sortedBy { it.meters }
    }

    private fun supported(type: ManeuverType): Boolean = when (type) {
        ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT,
        ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
        ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT,
        ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT,
        ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT,
        ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT,
        ManeuverType.STRAIGHT -> true
        else -> false
    }

    private fun wanted(type: ManeuverType): Set<String> = when (type) {
        ManeuverType.TURN_LEFT -> setOf("left")
        ManeuverType.TURN_RIGHT -> setOf("right")
        ManeuverType.SLIGHT_LEFT -> setOf("slight left")
        ManeuverType.SLIGHT_RIGHT -> setOf("slight right")
        ManeuverType.SHARP_LEFT -> setOf("sharp left")
        ManeuverType.SHARP_RIGHT -> setOf("sharp right")
        ManeuverType.RAMP_LEFT, ManeuverType.KEEP_LEFT, ManeuverType.FORK_LEFT -> setOf("slight left")
        ManeuverType.RAMP_RIGHT, ManeuverType.KEEP_RIGHT, ManeuverType.FORK_RIGHT -> setOf("slight right")
        ManeuverType.STRAIGHT -> setOf("straight")
        else -> emptySet()
    }

    private fun indication(raw: String): String? = when (raw.trim().lowercase()) {
        "left" -> "left"
        "slight_left", "slight left" -> "slight left"
        "sharp_left", "sharp left" -> "sharp left"
        "through", "straight" -> "straight"
        "right" -> "right"
        "slight_right", "slight right" -> "slight right"
        "sharp_right", "sharp right" -> "sharp right"
        "reverse", "uturn", "u_turn" -> "uturn"
        "merge_to_left", "merge left" -> "merge left"
        "merge_to_right", "merge right" -> "merge right"
        else -> null
    }

    private fun lanesFor(
        line: List<LatLng>,
        cum: DoubleArray,
        m: Maneuver,
        ways: List<Roundabouts.Way>,
    ): List<Lane>? {
        data class Sample(val at: LatLng, val heading: Double)
        data class Candidate(val offset: Double, val distanceToJunction: Double, val lanes: List<Lane>)

        // Four independent approach samples: a side street or parallel road that merely touches
        // one projection cannot pass the whole coherent stretch.
        val samples = listOf(28.0, 20.0, 12.0, 6.0).mapNotNull { back ->
            val at = max(0.0, m.alongMeters - back)
            val p = Geo.point(line, at, cum)
            val ahead = Geo.point(line, min(cum.last(), at + 8.0), cum)
            if (p.distanceTo(ahead) < 2.0) null
            else Sample(p, Geo.bearing(p, ahead))
        }
        if (samples.size < 2) return null

        val candidates = mutableListOf<Candidate>()
        for (way in ways) {
            val wayCum = Geo.cumulative(way.points)
            val oneway = Roundabouts.onewayDirection(way.tags)
            val first = Geo.project(samples.first().at, way.points)
            if (first.offset > MAX_APPROACH_OFFSET_METERS) continue
            val firstA = Geo.point(way.points, max(0.0, first.along - 12.0), wayCum)
            val firstB = Geo.point(way.points, min(wayCum.last(), first.along + 12.0), wayCum)
            if (firstA.distanceTo(firstB) < 3.0) continue
            val firstWayHeading = Geo.bearing(firstA, firstB)
            val firstHeading = samples.first().heading
            val forward = when (oneway) {
                1 -> if (Geo.diff(firstWayHeading, firstHeading) > MAX_HEADING_DELTA) continue else true
                -1 -> if (Geo.diff(firstWayHeading + 180.0, firstHeading) > MAX_HEADING_DELTA) continue else false
                else -> when {
                    Geo.diff(firstWayHeading, firstHeading) <= MAX_HEADING_DELTA -> true
                    Geo.diff(firstWayHeading + 180.0, firstHeading) <= MAX_HEADING_DELTA -> false
                    else -> continue
                }
            }
            var maxOffset = 0.0
            var coherent = true
            for (sample in samples) {
                val p = Geo.project(sample.at, way.points)
                if (p.offset > MAX_APPROACH_OFFSET_METERS) {
                    coherent = false
                    break
                }
                maxOffset = max(maxOffset, p.offset)
                val a = Geo.point(way.points, max(0.0, p.along - 10.0), wayCum)
                val b = Geo.point(way.points, min(wayCum.last(), p.along + 10.0), wayCum)
                if (a.distanceTo(b) < 3.0) {
                    coherent = false
                    break
                }
                val wayHeading = Geo.bearing(a, b)
                val expected = if (forward) wayHeading else wayHeading + 180.0
                if (Geo.diff(expected, sample.heading) > MAX_HEADING_DELTA) {
                    coherent = false
                    break
                }
            }
            if (!coherent) continue
            val tail = if (forward) wayCum.last() - first.along else first.along
            if (tail > MAX_WAY_TAIL_METERS) continue
            val junction = if (forward) way.points.last() else way.points.first()
            val junctionOffset = junction.distanceTo(m.location)
            if (junctionOffset > MAX_JUNCTION_OFFSET_METERS) continue
            val directional = if (forward) "turn:lanes:forward" else "turn:lanes:backward"
            val raw = way.tags[directional] ?: way.tags["turn:lanes"]?.takeIf { oneway != 0 } ?: continue
            val lanes = parseLanes(raw, m.type) ?: continue
            candidates += Candidate(maxOffset, junctionOffset, lanes)
        }
        if (candidates.isEmpty()) return null
        val ordered = candidates.sortedWith(
            compareBy<Candidate> { it.offset }.thenBy { it.distanceToJunction },
        )
        val best = ordered.first()
        val rival = ordered.getOrNull(1)
        // Parallel/overlapping ways can both pass one projection. If two distinct layouts are a
        // near-tie, neither is proven for this approach; show no strip rather than a false one.
        if (rival != null && abs(best.offset - rival.offset) <= 5.0 &&
            best.lanes.map { it.indications } != rival.lanes.map { it.indications }
        ) {
            return null
        }
        return best.lanes
    }

    fun parseLanes(raw: String, type: ManeuverType): List<Lane>? {
        val tokens = raw.split('|').map { it.trim() }
        if (tokens.size !in 2..8) return null
        val wanted = wanted(type)
        if (wanted.isEmpty()) return null
        val lanes = tokens.map { token ->
            val values = token.split(';').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            val indications = values.mapNotNull(::indication).distinct()
            val known = indications.isNotEmpty() && values.none { it == "none" }
            Lane(
                indications = indications,
                valid = known && indications.any { it in wanted },
                mapped = true,
                known = known,
            )
        }
        if (lanes.none { it.valid }) return null
        return lanes
    }
}
