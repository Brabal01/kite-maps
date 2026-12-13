package app.kite.core

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlin.math.*

/** A mapped camera from OpenStreetMap: a fixed speed camera, or a license plate reader (DeFlock). */
data class RoadCamera(
    val id: Long,
    val kind: Kind,
    val location: LatLng,
    /** Who runs a plate reader ("Flock Safety"), when mapped. */
    val operatorName: String? = null,
    /** The limit a speed camera checks, when mapped on it. */
    val maxspeedKmh: Double? = null,
    /** One of a pair or chain timing average speed (how Britain usually maps them). */
    val average: Boolean = false,
    /** The way traffic is going when this camera checks it, as compass bearings; null = both ways. */
    val directions: List<Double>? = null,
    /** Along a route: likely the other side's camera, shown without a chime or voice. */
    val quiet: Boolean = false,
    /** False when the map marks the installation as switched off or removed: kept, never warned about. */
    val active: Boolean = true,
) {
    enum class Kind { SPEED, PLATE }

    /** Whether the map says this camera checks traffic going [heading]: false only for one mapped clearly the other way. */
    fun checks(heading: Double): Boolean {
        val d = directions
        if (d.isNullOrEmpty()) return true
        return d.any { Geo.diff(it, heading) <= 100 }
    }

    companion object {
        /** OSM `direction` as compass bearings: "90", "NE", "45;225", "0-90" (its middle). Null for "both", "forward" and the like. */
        fun bearings(raw: String?): List<Double>? {
            raw ?: return null
            val points = listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")
            val out = mutableListOf<Double>()
            for (part in raw.split(';', ',')) {
                val p = part.trim().uppercase()
                if (p.isEmpty()) continue
                val i = points.indexOf(p)
                if (i >= 0) { out.add(i * 22.5); continue }
                val n = p.toDoubleOrNull()
                if (n != null) { out.add(n % 360); continue }
                // A range, "315-45": its middle.
                val ends = p.split("-").mapNotNull { it.trim().toDoubleOrNull() }
                if (ends.size != 2) return null
                val span = (ends[1] - ends[0] + 360) % 360
                out.add((ends[0] + span / 2) % 360)
            }
            return if (out.isEmpty()) null else out.map { if (it < 0) it + 360 else it }
        }
    }
}

/** A stretch of road where average speed is checked between cameras (common in Britain). */
data class AverageSpeedZone(val startMeters: Double, val endMeters: Double, val kmh: Double?)

/**
 * Speed and plate cameras from Overpass, the way Vela gets them: keyless, failing over across the
 * public mirrors. Fixed installations only; coverage is OSM's.
 */
object Overpass {
    val endpoints = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
    )

    private val client = Http.client(45)
    private const val UA = "Kite-Maps-Android (https://github.com/matteofx1/kite-maps)"

    /** A mapped road with a posted limit (OSM `maxspeed`), in km/h, and its shape. */
    data class LimitWay(val id: Long = 0, val kmh: Double?, val line: List<LatLng>)

    data class SignalNode(
        val id: Long,
        val at: LatLng,
        val kind: RoadSignalKind = RoadSignalKind.TRAFFIC_SIGNALS,
        /** Compass facing of a signal mapped beside the road (`direction=90`); null when unknown. */
        val facing: Double? = null,
        /** `traffic_signals:direction`/`railway:signal:direction`/`direction` relative to its OSM way. */
        val directionTag: String? = null,
        /** OSM `stop=all`: an explicitly mapped all-way stop, applying to this approach too. */
        val stopAll: Boolean = false,
    )

    data class Roadside(val cameras: List<RoadCamera>, val signals: List<SignalNode>)

    data class AlongRoute(val cameras: List<RoadCamera>, val ways: List<LimitWay>, val zones: List<AverageSpeedZone>, val signals: List<RoadSignal>)

    /** Cameras in a box. Null when every mirror failed, so the caller can retry later. */
    suspend fun cameras(south: Double, west: Double, north: Double, east: Double, speed: Boolean, plate: Boolean): List<RoadCamera>? {
        val box = fmt("(%.5f,%.5f,%.5f,%.5f)", south, west, north, east)
        return camerasFilter(box, speed, plate)
    }

    /**
     * Cameras, posted speed limits and traffic lights along a route in one query. [limits] false leaves
     * the roads' limits out: the question is then far lighter. Null when every mirror failed.
     */
    suspend fun alongRoute(line: List<LatLng>, speed: Boolean, plate: Boolean, limits: Boolean = true): AlongRoute? = coroutineScope {
        // Waze's map is asked at the same time: it holds cameras OpenStreetMap doesn't.
        val waze = async { if (speed) WazeCameras.along(line) else null }
        val mapped = alongRouteMapped(line, speed, plate, limits)
        val extra = waze.await() ?: emptyList()
        mapped?.copy(cameras = WazeCameras.merge(mapped.cameras, extra))
    }

    private suspend fun alongRouteMapped(line: List<LatLng>, speed: Boolean, plate: Boolean, limits: Boolean): AlongRoute? {
        if (line.size < 2) return AlongRoute(emptyList(), emptyList(), emptyList(), emptyList())
        val cams = LinkedHashMap<Long, RoadCamera>()
        val ways = mutableListOf<LimitWay>()
        val zones = mutableListOf<AverageSpeedZone>()
        val signals = mutableListOf<SignalNode>()
        val wayBearings = mutableMapOf<Long, List<Double>>()
        val wayLines = mutableMapOf<Long, List<List<LatLng>>>()
        var answered = false
        for (piece in pieces(line, 40_000.0)) {
            val data = alongQuery(piece, speed, plate, limits) ?: continue
            answered = true
            val found = parse(data) ?: emptyList()
            val w = parseWays(data)
            val lights = parseSignalNodes(data)
            val localBearings = signalWayBearings(data)
            val localLines = signalWayLines(data)
            for (c in found) cams[c.id] = c
            ways += w
            zones += averageZones(data, line)
            signals += lights
            for ((node, bearings) in localBearings) wayBearings[node] = bearings
            for ((node, lines) in localLines) {
                wayLines[node] = wayLines[node].orEmpty() + lines
            }
            RoadCache.shared.add(w, found, lights, localBearings, localLines)
            // This stretch's answer is the whole truth about its cameras: one the map has dropped goes.
            RoadCache.shared.forgetCameras(piece, found.map { it.id }.toSet(), speed, plate)
        }
        if (!answered) return null
        return AlongRoute(cams.values.toList(), ways, CameraAlerts.merge(zones, emptyList()), signalsOnRoute(signals, line, wayBearings, wayLines))
    }

    /** Windows asked in one batch/generation step: near coverage first, never the whole route at once. */
    const val SIGNAL_BATCH_WINDOWS = 4

    /**
     * Bounded exact-route signal evidence for one batch: null means no window was answered at
     * all (source failure); a non-null result with fewer cleanly answered than total windows
     * is partial (failed or remark-bearing windows included), [coveredUntilMeters] is the end
     * of the contiguous clean prefix, and [exhausted] means nothing remains beyond it.
     */
    data class RouteSignalsResult(
        val signals: List<RoadSignal>,
        val answeredWindows: Int,
        val totalWindows: Int,
        val coveredUntilMeters: Double = 0.0,
        val totalMeters: Double = 0.0,
        val partialWindows: Int = 0,
    ) {
        /** This batch answered completely (every batch window clean). */
        val complete: Boolean get() = totalWindows > 0 && answeredWindows >= totalWindows
        /** No fetchable window remains beyond [coveredUntilMeters]. */
        val exhausted: Boolean get() = totalMeters <= 0.0 || coveredUntilMeters >= totalMeters - 1.0
    }

    /**
     * Near-first windows of [line] as (start metres along the whole route, slice), contiguous
     * with no gaps. A route crossing the antimeridian is windowed per unwrapped run of
     * vertices (haversine cumulative stays correct across the jump; raw longitude
     * interpolation inside a slice never spans it), so no slice is ever near-worldwide.
     */
    fun signalWindows(line: List<LatLng>): List<Pair<Double, List<LatLng>>> {
        if (line.size < 2) return emptyList()
        val cum = Geo.cumulative(line)
        val total = cum.last()
        val window = if (total <= 20_000.0) 2_000.0 else 5_000.0
        val out = mutableListOf<Pair<Double, List<LatLng>>>()
        // Vertex runs split at antimeridian jumps (|dlng| > 180): (first index, line run).
        val runs = mutableListOf<Pair<Int, List<LatLng>>>()
        var runStart = 0
        for (i in 1 until line.size) {
            if (abs(line[i].lng - line[i - 1].lng) > 180.0) {
                runs += runStart to line.subList(runStart, i)
                runStart = i
            }
        }
        runs += runStart to line.subList(runStart, line.size)
        for ((index, run) in runs) {
            if (run.size < 2) continue
            val base = cum[index]
            val runCum = DoubleArray(run.size) { cum[index + it] - base }
            var from = 0.0
            while (from < runCum.last()) {
                val to = min(runCum.last(), from + window)
                val slice = Geo.slice(run, from, to, runCum)
                if (slice.size >= 2) out += (base + from) to slice
                from = to
            }
        }
        return out
    }

    /** The next bounded batch of windows at or after [fromMeters]: at most [maxWindows], never refetched. */
    fun signalBatchWindows(
        line: List<LatLng>,
        fromMeters: Double,
        maxWindows: Int = SIGNAL_BATCH_WINDOWS,
    ): List<Pair<Double, List<LatLng>>> =
        signalWindows(line).filter { it.first >= fromMeters - 1.0 }.take(maxWindows.coerceAtLeast(0))

    data class SignalBox(val south: Double, val west: Double, val north: Double, val east: Double)

    /**
     * Query boxes for one window slice: per unwrapped run, padded ~150 m, clamped at the
     * antimeridian with a twin box on the other edge when the pad crosses it. A wrapped
     * slice therefore yields small edge boxes, never a near-worldwide min/max box.
     */
    fun signalWindowBoxes(slice: List<LatLng>): List<SignalBox> {
        if (slice.isEmpty()) return emptyList()
        val pad = 0.0015
        val boxes = mutableListOf<SignalBox>()
        fun addRun(run: List<LatLng>) {
            val south = run.minOf { it.lat } - pad
            val north = run.maxOf { it.lat } + pad
            val west = run.minOf { it.lng } - pad
            val east = run.maxOf { it.lng } + pad
            when {
                east > 180.0 -> {
                    boxes += SignalBox(south, west, north, 180.0)
                    boxes += SignalBox(south, -180.0, north, east - 360.0)
                }
                west < -180.0 -> {
                    boxes += SignalBox(south, -180.0, north, east)
                    boxes += SignalBox(south, west + 360.0, north, 180.0)
                }
                else -> boxes += SignalBox(south, west, north, east)
            }
        }
        var runStart = 0
        for (i in 1 until slice.size) {
            if (abs(slice[i].lng - slice[i - 1].lng) > 180.0) {
                addRun(slice.subList(runStart, i))
                runStart = i
            }
        }
        addRun(slice.subList(runStart, slice.size))
        return boxes
    }

    /** Any Overpass `remark` at all: the answer may be partial even when it carries elements. */
    fun hasRemark(data: ByteArray): Boolean =
        (Json.obj(data)?.get("remark") as? String)?.isNotBlank() == true

    /**
     * A window answer counts only when it is complete data with no remark: HTTP-200
     * error/remark bodies (timeout remarks sometimes ride along partial elements)
     * are classified out, never served as a finished window.
     */
    fun windowAnswered(data: ByteArray?): Boolean =
        data != null && parse(data) != null && !timedOut(data) && !hasRemark(data)

    /** One bounded window question: signal nodes in the box plus every highway way through them. */
    fun signalsWindowQuery(south: Double, west: Double, north: Double, east: Double): String {
        val box = fmt("(%.5f,%.5f,%.5f,%.5f)", south, west, north, east)
        return "[out:json][timeout:25];(" + signalParts(box).joinToString("") + ")->.kiteSignals;" +
            "(.kiteSignals;way(bn.kiteSignals)[\"highway\"];);out body geom 12000;"
    }

    /**
     * Signals for one bounded batch of a route, fetched window by window nearest-first so
     * planning and Start see the near stretch without waiting for the far end (or for one
     * route-wide question to time out). Each call asks at most [maxWindows] windows.
     * Each window is validated against its own slice, offset back onto the whole route,
     * merged by stable id, remembered in the road cache with its parent-way topology, and
     * reported through [onWindow] before the next window starts. Windows answered only
     * partially (a missing box, or an HTTP-200 remark body rejected by [windowAnswered])
     * still contribute their usable evidence but do not advance [RouteSignalsResult.coveredUntilMeters]
     * past the first such window, so a later batch retries exactly there.
     */
    suspend fun signalsAlongRoute(
        line: List<LatLng>,
        onWindow: suspend (List<RoadSignal>) -> Unit = {},
        fromMeters: Double = 0.0,
        maxWindows: Int = SIGNAL_BATCH_WINDOWS,
        planned: List<Pair<Double, List<LatLng>>>? = null,
        onAnswered: (Double) -> Unit = {},
    ): RouteSignalsResult? {
        val total = if (line.size >= 2) Geo.cumulative(line).last() else 0.0
        val windows = planned?.take(maxWindows.coerceAtLeast(0))
            ?: signalBatchWindows(line, fromMeters, maxWindows)
        if (windows.isEmpty()) {
            // Nothing fetchable at/after fromMeters (route end, or only single-point
            // antimeridian runs remain): the covered stretch is everything there is.
            return RouteSignalsResult(emptyList(), 0, 0, coveredUntilMeters = total, totalMeters = total)
        }
        var merged: List<RoadSignal> = emptyList()
        var answered = 0
        var partial = 0
        var sawUsableData = false
        var coveredUntil = fromMeters
        var prefixBroken = false
        for ((start, slice) in windows) {
            val boxes = signalWindowBoxes(slice)
            val datas = boxes.map { box ->
                firstAnswer(signalsWindowQuery(box.south, box.west, box.north, box.east)) { windowAnswered(it) }
            }
            val clean = datas.all { it != null }
            val usable = datas.filterNotNull()
            if (clean) {
                answered++
                onAnswered(start)
                if (!prefixBroken) coveredUntil = start + Geo.length(slice)
            } else {
                partial++
                prefixBroken = true
            }
            if (usable.isEmpty()) continue
            sawUsableData = true
            val nodes = usable.flatMap { parseSignalNodes(it) }
            val bearings = mutableMapOf<Long, List<Double>>()
            val lines = mutableMapOf<Long, List<List<LatLng>>>()
            for (data in usable) {
                for ((node, b) in signalWayBearings(data)) bearings[node] = b
                for ((node, l) in signalWayLines(data)) lines[node] = lines[node].orEmpty() + l
            }
            RoadCache.shared.add(emptyList(), emptyList(), nodes, bearings, lines)
            val local = signalsOnRoute(nodes, slice, bearings, lines).map { s ->
                if (start > 0.0) s.copy(alongMeters = s.alongMeters?.plus(start)) else s
            }
            merged = Signals.mergeSignals(merged, local)
            onWindow(local)
        }
        if (answered == 0 && !sawUsableData) return null
        return RouteSignalsResult(
            signals = merged,
            answeredWindows = answered,
            totalWindows = windows.size,
            coveredUntilMeters = coveredUntil,
            totalMeters = total,
            partialWindows = partial,
        )
    }

    /** [line] cut into runs of about [meters], each sharing its first point with the last run's end. */
    fun pieces(line: List<LatLng>, meters: Double): List<List<LatLng>> {
        val out = mutableListOf<List<LatLng>>()
        var cur = mutableListOf(line[0])
        var len = 0.0
        for (p in line.drop(1)) {
            len += cur.last().distanceTo(p)
            cur.add(p)
            if (len >= meters) {
                out.add(cur)
                cur = mutableListOf(p)
                len = 0.0
            }
        }
        if (cur.size >= 2) out.add(cur)
        return out
    }

    /** At most [maxPts] points spread evenly along [line], first and last kept. */
    fun thinTo(line: List<LatLng>, maxPts: Int): List<LatLng> =
        if (line.size <= maxPts) line
        else (0 until maxPts).map { line[min(line.size - 1, ((it.toDouble() * (line.size - 1) / (maxPts - 1))).roundToInt())] }

    private fun coords(pts: List<LatLng>) = pts.joinToString(",") { fmt("%.5f,%.5f", it.lat, it.lng) }

    private suspend fun alongQuery(line: List<LatLng>, speed: Boolean, plate: Boolean, limits: Boolean): ByteArray? {
        val c = coords(thinTo(line, 400))
        val extra = mutableListOf<String>()
        if (speed) extra.addAll(speedCameraParts("(around:150,$c)"))
        if (plate) extra.add("node[\"surveillance:type\"=\"ALPR\"](around:150,$c);")
        if (limits) extra.add("way[\"highway\"][\"maxspeed\"](around:12,$c);")
        if (speed) extra.add("relation[\"enforcement\"=\"average_speed\"](around:200,$c);")
        // The signal itself carries the direction tag, but forward/backward is relative to its
        // OSM way. Ask for the ways that contain every signal node: the direction can then be
        // resolved instead of guessed, and a crossing is accepted only when its own road really
        // runs along the route (a side branch or an overpass cannot pass that test). The set is
        // assigned before the output union, so both the nodes and their ways come back together.
        val signals = "(node[\"highway\"=\"traffic_signals\"](around:50,$c);" +
            "node[\"highway\"=\"stop\"](around:50,$c);" +
            "node[\"highway\"=\"crossing\"](around:50,$c);" +
            "node[\"railway\"=\"level_crossing\"](around:50,$c);" +
            "node[\"railway\"=\"crossing\"](around:50,$c);" +
            "node[\"railway\"=\"signal\"](around:50,$c);)->.kiteSignals;"
        val q = "[out:json][timeout:40];" + signals +
            "(.kiteSignals;way(bn.kiteSignals)[\"highway\"];" + extra.joinToString("") + ");" +
            "out body geom 12000;"
        return firstAnswer(q) { parse(it) != null }
    }

    /**
     * Cameras and mapped signals for one viewport, in one request. The caller fetches each 0.1°
     * cell once, so the Apple and MapLibre renderers share the answer instead of asking twice.
     */
    suspend fun roadside(south: Double, west: Double, north: Double, east: Double, speed: Boolean, plate: Boolean, signals: Boolean): Roadside? {
        val box = fmt("(%.5f,%.5f,%.5f,%.5f)", south, west, north, east)
        val q = query(box, speed, plate, signals)
        val data = firstAnswer(q) { parse(it) != null } ?: return null
        return Roadside(parse(data).orEmpty(), parseSignalNodes(data))
    }

    /** The mapped signal clauses, shared by the route query and the viewport query. */
    private fun signalParts(filter: String): List<String> = listOf(
        "node[\"highway\"=\"traffic_signals\"]$filter;",
        "node[\"highway\"=\"stop\"]$filter;",
        "node[\"highway\"=\"crossing\"]$filter;",
        "node[\"railway\"=\"level_crossing\"]$filter;",
        "node[\"railway\"=\"crossing\"]$filter;",
        "node[\"railway\"=\"signal\"]$filter;",
    )

    /**
     * Asks the mirrors one after another, but without waiting out a slow one: each next mirror is
     * asked [stagger] seconds after the last, and the first good answer wins.
     */
    suspend fun firstAnswer(q: String, stagger: Double = 8.0, valid: (ByteArray) -> Boolean): ByteArray? = coroutineScope {
        val results = Channel<ByteArray?>(endpoints.size)
        val jobs = endpoints.mapIndexed { i, ep ->
            launch {
                if (i > 0) delay((i * stagger * 1000).toLong())
                val r = fetch(ep, q)
                results.send(if (r != null && r.second == 200 && !timedOut(r.first) && valid(r.first)) r.first else null)
            }
        }
        var answer: ByteArray? = null
        repeat(endpoints.size) {
            val r = results.receive()
            if (r != null && answer == null) {
                answer = r
                jobs.forEach { it.cancel() }
                return@coroutineScope r
            }
        }
        answer
    }

    /** Average speed check zones along [line] from enforcement relations whose points lie on the route. */
    fun averageZones(data: ByteArray, line: List<LatLng>): List<AverageSpeedZone> {
        if (line.size < 2) return emptyList()
        val elements = Json.obj(data)?.get("elements").asMaps() ?: return emptyList()
        val cum = Geo.cumulative(line)
        val out = mutableListOf<AverageSpeedZone>()
        for (e in elements) {
            if (e["type"] != "relation") continue
            val tags = e.tags()
            if (tags["enforcement"] != "average_speed") continue
            val pts = mutableListOf<LatLng>()
            for (m in e["members"].asMaps() ?: emptyList()) {
                val lat = m["lat"].num()
                val lon = m["lon"].num()
                if (lat != null && lon != null) pts.add(LatLng(lat, lon))
                for (g in m["geometry"].asMaps() ?: emptyList()) {
                    val a = g["lat"].num()
                    val b = g["lon"].num()
                    if (a != null && b != null) pts.add(LatLng(a, b))
                }
            }
            val along = pts.map { Geo.project(it, line, cum) }.filter { it.offset < 60 }.map { it.along }
            val a = along.minOrNull() ?: continue
            val b = along.maxOrNull() ?: continue
            if (b - a <= 300) continue
            out.add(AverageSpeedZone(a, b, maxspeedKmh(tags["maxspeed"])))
        }
        return out.sortedBy { it.startMeters }
    }

    fun parseSignalNodes(data: ByteArray): List<SignalNode> {
        val elements = Json.obj(data)?.get("elements").asMaps() ?: return emptyList()
        return elements.mapNotNull { e ->
            if (e["type"] != null && e["type"] != "node") return@mapNotNull null
            val tags = e.tags()
            val kind = RoadSignalKind.fromTags(tags["highway"], tags["railway"]) ?: return@mapNotNull null
            val lat = e["lat"].num() ?: return@mapNotNull null
            val lon = e["lon"].num() ?: return@mapNotNull null
            val direction = tags["direction"]?.lowercase()
            // `direction=90` is a compass facing for a signal mapped beside the road. The
            // namespaced forward/backward tags are relative to the OSM way and are resolved later.
            val facing = RoadCamera.bearings(tags["direction"])?.firstOrNull()
            val relative = tags["traffic_signals:direction"]
                ?: tags["railway:signal:direction"]
                ?: direction?.takeIf { it == "forward" || it == "backward" || it == "both" }
            val stopAll = tags["stop"]?.lowercase() == "all"
            SignalNode(e["id"].long() ?: 0, LatLng(lat, lon), kind, facing, relative, stopAll)
        }
    }

    /**
     * The bearing of the OSM way through each signal node, so `traffic_signals:direction=forward`
     * and `backward` can be resolved. The route query asks for the ways containing those nodes; a
     * node in more than one way keeps every bearing and is only accepted when one matches.
     */
    fun signalWayBearings(data: ByteArray): Map<Long, List<Double>> {
        val elements = Json.obj(data)?.get("elements").asMaps() ?: return emptyMap()
        val out = mutableMapOf<Long, MutableList<Double>>()
        for (e in elements) {
            if (e["type"] != "way") continue
            val ids = (e["nodes"] as? List<*>)?.mapNotNull { it.long() } ?: continue
            val geometry = e["geometry"].asMaps() ?: continue
            if (geometry.size != ids.size) continue
            val pts = geometry.mapNotNull { g ->
                val lat = g["lat"].num()
                val lon = g["lon"].num()
                if (lat != null && lon != null) LatLng(lat, lon) else null
            }
            if (pts.size != ids.size) continue
            for (i in ids.indices) {
                val a = pts[max(0, i - 1)]
                val b = pts[min(pts.size - 1, i + 1)]
                if (a.distanceTo(b) < 1.0) continue
                val bearing = Geo.bearing(a, b)
                val list = out.getOrPut(ids[i]) { mutableListOf() }
                if (list.none { Geo.diff(it, bearing) < 1.0 }) list.add(bearing)
            }
        }
        return out
    }

    /**
     * The geometry of the OSM ways through each signal node. It lets active guidance check that
     * the signal's own road runs along the route for a stretch, not merely that a side street or
     * a parallel carriageway passes within a few metres of it.
     */
    fun signalWayLines(data: ByteArray): Map<Long, List<List<LatLng>>> {
        val elements = Json.obj(data)?.get("elements").asMaps() ?: return emptyMap()
        val out = mutableMapOf<Long, MutableList<List<LatLng>>>()
        for (e in elements) {
            if (e["type"] != "way") continue
            val ids = (e["nodes"] as? List<*>)?.mapNotNull { it.long() } ?: continue
            val geometry = e["geometry"].asMaps() ?: continue
            if (geometry.size != ids.size) continue
            val line = geometry.mapNotNull { g ->
                val lat = g["lat"].num()
                val lon = g["lon"].num()
                if (lat != null && lon != null) LatLng(lat, lon) else null
            }
            if (line.size != ids.size || line.size < 2) continue
            for (id in ids) out.getOrPut(id) { mutableListOf() }.add(line)
        }
        return out
    }

    /**
     * The mapped signals for your own way through each junction, one road-light object per
     * junction. A junction is mapped once per approach (ours, the side roads', the oncoming
     * side's). Only an object on this route, with a directional tag that agrees with the local
     * route bearing or no directional claim at all, is accepted. A point that is equally close to
     * another branch of the route (a parallel carriageway, a bridge or a self-crossing) is left
     * out: distance from the line alone cannot say which approach it belongs to.
     */
    fun signalsOnRoute(
        signals: List<SignalNode>,
        line: List<LatLng>,
        wayBearings: Map<Long, List<Double>> = emptyMap(),
        wayLines: Map<Long, List<List<LatLng>>> = emptyMap(),
    ): List<RoadSignal> {
        if (line.size < 2) return emptyList()
        val cum = Geo.cumulative(line)
        data class Hit(val along: Double, val offset: Double, val node: SignalNode)
        val hits = signals.mapNotNull { s ->
            val parents = wayLines[s.id].orEmpty()
            // A traffic light is often mapped on the stop line several metres from the route's
            // lane centreline. Allow that wider band only when the signal's own parent way proves
            // it belongs to this road; without topology the strict corridor remains.
            val maxOffset = if (s.kind == RoadSignalKind.TRAFFIC_SIGNALS && parents.isNotEmpty()) {
                24.0
            } else {
                Signals.ROUTE_OFFSET_METERS
            }
            val branches = Geo.projectBranches(s.at, line, cum, maxOffset)
            val nearest = branches.minByOrNull { it.offset } ?: return@mapNotNull null
            if (nearest.offset >= maxOffset) return@mapNotNull null
            // What matters is the approach into the stop line, not a bearing averaged across the
            // turn itself: a signal at a sharp corner still belongs to the road coming in.
            val heading = approachHeading(line, nearest.along, cum)
            if (!controlsOurWay(s, heading, wayBearings)) return@mapNotNull null
            // A road light, STOP sign or crossing must belong to a road that actually runs along
            // this route, not a side street, a bridge above it or a parallel carriageway that
            // merely touches the line. Topology is used when the provider returned the parent
            // ways; with no way data the route projection above is the only evidence available.
            var topologyProven = false
            if (s.kind == RoadSignalKind.TRAFFIC_SIGNALS ||
                s.kind == RoadSignalKind.STOP_SIGN ||
                s.kind == RoadSignalKind.LEVEL_CROSSING ||
                s.kind == RoadSignalKind.PEDESTRIAN_CROSSING ||
                s.kind == RoadSignalKind.RAILWAY_CROSSING
            ) {
                if (parents.isNotEmpty() && parents.none { roadAlongRoute(it, line, cum, nearest.along, s.at, heading) }) {
                    return@mapNotNull null
                }
                topologyProven = parents.any { roadAlongRoute(it, line, cum, nearest.along, s.at, heading) }
            }
            // Another distinct branch just as close: parallel road, bridge or self-crossing. This
            // applies to railway crossings too, not only traffic lights. But a second branch at a
            // junction corner (the departing arm a few metres past the stop line) or on the same
            // dual carriageway is not ambiguity once the approach itself is proven: a directional
            // tag/facing that agreed with the nearest branch's heading above, or the signal's own
            // parent way running along the route there. Without either proof the second branch
            // still wins the argument and the object is left out rather than guessed.
            val provenApproach = topologyProven || directionProof(s, heading, wayBearings)
            val ambiguous = !provenApproach && branches.any { b ->
                b !== nearest &&
                    (abs(b.along - nearest.along) > 40.0 || abs(b.offset - nearest.offset) > 5.0)
            }
            if (ambiguous) return@mapNotNull null
            Hit(nearest.along, nearest.offset, s)
        }
        val out = mutableListOf<RoadSignal>()
        val seen = mutableSetOf<String>()
        fun add(h: Hit): Boolean {
            val id = Signals.id(h.node.id, h.node.kind, h.node.at)
            if (!seen.add(id)) return false
            out += RoadSignal(
                id = id,
                kind = h.node.kind,
                location = Geo.point(line, h.along, cum),
                osmNodeId = h.node.id,
                alongMeters = h.along,
            )
            return true
        }
        // Road lights at one junction are mapped once per approach. The first one reached is the
        // stop line; never merge a railway object into that road-light group.
        val road = hits.filter { it.node.kind == RoadSignalKind.TRAFFIC_SIGNALS }.sortedWith(compareBy({ it.along }, { it.offset }))
        var i = 0
        while (i < road.size) {
            val first = road[i]
            var j = i + 1
            while (j < road.size && road[j].along - first.along < Signals.ROUTE_JUNCTION_METERS) j++
            add(first)
            i = j
        }
        // A STOP sign, level crossing, pedestrian crossing and railway signal are separate
        // mapped objects; none of them is merged into another junction's light.
        for (h in hits.filter { it.node.kind != RoadSignalKind.TRAFFIC_SIGNALS }.sortedWith(compareBy({ it.along }, { it.offset }))) {
            add(h)
        }
        return out.sortedBy { it.alongMeters ?: 0.0 }
    }

    /** The route's local travel bearing at a signal, short enough not to average a whole turn. */
    private fun approachHeading(line: List<LatLng>, along: Double, cum: DoubleArray): Double {
        val total = cum.last()
        val a = Geo.point(line, max(0.0, along - 8.0), cum)
        val b = Geo.point(line, min(total, along + 8.0), cum)
        return if (a.distanceTo(b) > 2.0) Geo.bearing(a, b) else CameraAlerts.heading(line, along, cum)
    }

    /**
     * Whether [road] runs along this route around [nearAlong], not just touches it at a junction.
     * A side street shares one node and leaves; a parallel road stays at its own offset; an
     * overpass crosses at one point. Requiring a real stretch of the parent way within 8 m of the
     * route is local road geometry, not proximity of the signal to the puck.
     */
    private fun roadAlongRoute(
        road: List<LatLng>,
        route: List<LatLng>,
        cum: DoubleArray,
        nearAlong: Double,
        at: LatLng,
        heading: Double,
    ): Boolean {
        if (road.size < 2) return false
        val roadCum = Geo.cumulative(road)
        val total = roadCum.last()
        val onRoad = Geo.project(at, road, roadCum)
        val a = Geo.point(road, max(0.0, onRoad.along - 20.0), roadCum)
        val b = Geo.point(road, min(total, onRoad.along + 20.0), roadCum)
        if (a.distanceTo(b) < 2.0) return false
        val wayHeading = Geo.bearing(a, b)
        // A cross street at right angles is not our road even when its node and a few metres
        // of its geometry sit inside the corridor.
        if (min(Geo.diff(wayHeading, heading), Geo.diff(wayHeading + 180.0, heading)) > 50.0) return false
        val from = max(0.0, onRoad.along - 130.0)
        val to = min(total, onRoad.along + 130.0)
        val pts = mutableListOf<LatLng>()
        var m = from
        while (m <= to) {
            pts.add(Geo.point(road, m, roadCum))
            m += 10.0
        }
        val near = pts.map { Geo.project(it, route, cum) }
            .filter { abs(it.along - nearAlong) <= 80.0 && it.offset <= 8.0 }
            .map { it.along }
        if (near.isEmpty()) return false
        return (near.max() - near.min()) >= 8.0
    }

    /**
     * Whether the signal's directional evidence matches this route's local heading. A compass
     * facing is the direction the head looks (opposite the traffic it controls). `forward` and
     * `backward` are relative to the OSM way, so without a way bearing they are not proof and the
     * object is skipped in active guidance rather than shown for the wrong approach. Any other
     * directional value is ambiguous and is skipped too. A STOP sign is stricter: an undirected
     * node gives no evidence which approach it governs, so it is omitted unless `stop=all`, a
     * matching facing, or an explicit directional tag proves it applies to us.
     */
    /**
     * Positive directional evidence that this object governs travel at [heading]: an explicit
     * all-way STOP, a compass facing that looks back at us, or a forward/backward/both tag that
     * the [controlsOurWay] check resolved against the parent way. An object with no directional
     * claim at all has no proof here, however well placed it is.
     */
    private fun directionProof(s: SignalNode, heading: Double, wayBearings: Map<Long, List<Double>>): Boolean {
        if (s.kind == RoadSignalKind.STOP_SIGN && s.stopAll) return true
        s.facing?.let { return Geo.diff(heading, it + 180.0) <= 80.0 }
        return when (s.directionTag?.lowercase()) {
            "both" -> true
            "forward" -> wayBearings[s.id].orEmpty().any { Geo.diff(it, heading) <= 80.0 }
            "backward" -> wayBearings[s.id].orEmpty().any { Geo.diff(it + 180.0, heading) <= 80.0 }
            else -> false
        }
    }

    private fun controlsOurWay(s: SignalNode, heading: Double, wayBearings: Map<Long, List<Double>>): Boolean {
        // An explicitly mapped all-way stop governs this approach as well; it still has to pass
        // the route/parent-way checks above, so a stop on a side street cannot leak in.
        if (s.kind == RoadSignalKind.STOP_SIGN && s.stopAll) return true
        s.facing?.let { if (Geo.diff(heading, it + 180.0) > 80.0) return false }
        val tag = s.directionTag?.lowercase()
        if (s.kind == RoadSignalKind.STOP_SIGN && tag.isNullOrBlank()) {
            // No direction tag: only a compass-facing sign on our approach is positive evidence.
            return s.facing != null
        }
        return when (tag) {
            null, "", "both" -> true
            "forward" -> wayBearings[s.id].orEmpty().any { Geo.diff(it, heading) <= 80.0 }
            "backward" -> wayBearings[s.id].orEmpty().any { Geo.diff(it + 180.0, heading) <= 80.0 }
            else -> false
        }
    }

    /** Compatibility for the original traffic-light-only callers and tests. */
    fun signalsOnRoutePoints(signals: List<LatLng>, line: List<LatLng>): List<LatLng> =
        signalsOnRoute(signals.map { SignalNode(0, it) }, line).map { it.location }

    fun parseWays(data: ByteArray): List<LimitWay> {
        val elements = Json.obj(data)?.get("elements").asMaps() ?: return emptyList()
        return elements.mapNotNull { e ->
            if (e["type"] != "way") return@mapNotNull null
            val geom = e["geometry"].asMaps() ?: return@mapNotNull null
            val tags = e.tags()
            // The route query also asks for the ways that contain signal nodes; those are not
            // speed-limit evidence unless they actually carry maxspeed.
            if (!tags.containsKey("maxspeed")) return@mapNotNull null
            val line = geom.mapNotNull { g ->
                val lat = g["lat"].num()
                val lon = g["lon"].num()
                if (lat != null && lon != null) LatLng(lat, lon) else null
            }
            if (line.size >= 2) LimitWay(e["id"].long() ?: 0, britishLimit(maxspeedKmh(tags["maxspeed"]), line[0]), line) else null
        }
    }

    /**
     * In Great Britain limits are signed in mph, but some roads are mapped "maxspeed=30" with no unit
     * (which by the map's rules is km/h). No British limit is a round 10 to 70 km/h, so there those
     * are read as the mph the sign says.
     */
    fun britishLimit(kmh: Double?, p: LatLng): Double? {
        if (kmh == null || !inGreatBritain(p)) return kmh
        val n = kotlin.math.round(kmh)
        return if (abs(kmh - n) < 0.01 && n.toInt() % 10 == 0 && n in 10.0..70.0) n * 1.609344 else kmh
    }

    /** England, Wales and Scotland, roughly (Ireland, north and south, left out). */
    fun inGreatBritain(p: LatLng): Boolean =
        p.lat in 49.8..61.0 && p.lng in -8.0..2.0 && !(p.lat < 55.4 && p.lng < -5.4)

    /** OSM `maxspeed` to km/h: "50", "30 mph", "50 km/h", Britain's "national"; null for "none", "DE:urban" and the like. */
    fun maxspeedKmh(raw: String?): Double? {
        val s = raw?.trim()?.lowercase() ?: return null
        if (s.isEmpty()) return null
        if (s == "walk") return 7.0
        when (s) {
            "national", "gb:nsl_single", "uk:nsl_single" -> return 60 * 1.609344
            "gb:nsl_dual", "uk:nsl_dual", "gb:motorway", "uk:motorway" -> return 70 * 1.609344
            "gb:nsl_restricted", "uk:nsl_restricted", "gb:urban" -> return 30 * 1.609344
        }
        val m = Regex("^\\d+(\\.\\d+)?").find(s) ?: return null
        val n = m.value.toDoubleOrNull() ?: return null
        val kmh = if (s.contains("mph")) n * 1.609344 else n
        return if (kmh in 1.0..200.0) kmh else null
    }

    /** Turn the roads into limit changes along [line]; a crossing street touching at one point is skipped. */
    fun speedLimits(ways: List<LimitWay>, line: List<LatLng>): List<SpeedLimit> {
        if (line.size < 2) return emptyList()
        val cum = Geo.cumulative(line)
        data class Span(val from: Double, val to: Double, val kmh: Double?)
        val spans = mutableListOf<Span>()
        for (w in ways) {
            val hits = w.line.map { Geo.project(it, line, cum) }.filter { it.offset < 12 }.map { it.along }
            val lo = hits.minOrNull() ?: continue
            val hi = hits.maxOrNull() ?: continue
            if (hi - lo <= 20) continue
            spans.add(Span(lo, hi, britishLimit(w.kmh, w.line[0])))
        }
        if (spans.isEmpty()) return emptyList()
        val out = mutableListOf<SpeedLimit>()
        val total = cum.last()
        var m = 0.0
        while (m <= total) {
            val here = spans.filter { it.from - 15 <= m && m <= it.to + 15 }.minByOrNull { it.to - it.from }
            val kmh = here?.kmh
            if (out.lastOrNull()?.let { it.kmh != kmh } != false) out.add(SpeedLimit(m, kmh))
            m += 25
        }
        return out
    }

    /**
     * Positive speed-camera evidence only. A coordinate and "not an ALPR" is not enough: traffic
     * lights, railway signals, crossings and ordinary maxspeed ways all answer the old union query
     * and must never become a camera.
     */
    private fun speedCameraParts(filter: String): List<String> = listOf(
        "node[\"highway\"=\"speed_camera\"]$filter;",
        "node[\"speed_camera\"=\"yes\"]$filter;",
        "node[\"enforcement\"=\"speed\"]$filter;",
        "node[\"enforcement\"=\"maxspeed\"]$filter;",
        "node[\"camera:type\"=\"speed_camera\"]$filter;",
    )

    fun query(filter: String, speed: Boolean, plate: Boolean, signals: Boolean = false): String {
        val parts = mutableListOf<String>()
        if (speed) parts.addAll(speedCameraParts(filter))
        if (plate) parts.add("node[\"surveillance:type\"=\"ALPR\"]$filter;")
        if (signals) parts.addAll(signalParts(filter))
        return "[out:json][timeout:25];(" + parts.joinToString("") + ");out body 4000;"
    }

    private suspend fun camerasFilter(filter: String, speed: Boolean, plate: Boolean): List<RoadCamera>? {
        if (!speed && !plate) return emptyList()
        return firstAnswer(query(filter, speed, plate)) { parse(it) != null }?.let { parse(it) }
    }

    /** One request to one mirror. A POST, since a route's query is too long for a URL. Null on a network error. */
    suspend fun fetch(endpoint: String, query: String): Pair<ByteArray, Int>? = try {
        val r = Http.post(endpoint, ("data=" + urlEnc(query)).encodeToByteArray(), "application/x-www-form-urlencoded",
            mapOf("User-Agent" to UA), client)
        r.body to r.code
    } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    /** Any query, failing over across the mirrors; null when none answered with data. */
    suspend fun query(q: String): ByteArray? = firstAnswer(q) { Json.parse(it) != null }

    /** A busy server can answer 200 with a "remark" that the query ran out of time, and no data. */
    fun timedOut(data: ByteArray): Boolean {
        val remark = Json.obj(data)?.get("remark") as? String ?: return false
        return remark.contains("runtime error") || remark.contains("timed out") || remark.contains("out of memory")
    }

    /**
     * A speed camera the map itself says isn't working: `active=no`, `disused=yes` and the like
     * (five on the M27 around Southampton were still warned about).
     */
    fun notWorking(tags: Map<String, String>): Boolean {
        fun no(k: String) = tags[k]?.lowercase() in setOf("no", "false")
        fun yes(k: String) = tags[k]?.lowercase() in setOf("yes", "true")
        if (no("active") || no("operational") || no("working")) return true
        if (yes("disused") || yes("abandoned") || yes("removed") || yes("demolished") || yes("dummy")) return true
        return tags["operational_status"]?.lowercase() in
            setOf("closed", "disused", "abandoned", "decommissioned", "removed", "inactive", "non-operational")
    }

    /**
     * Cameras from one Overpass answer. Only a node with positive evidence of measuring speed, or
     * an explicit ALPR, is a camera. Traffic lights, railway signals, crossings, give-way nodes and
     * maxspeed ways share the same answer but are signal/road objects, never cameras.
     */
    fun parse(data: ByteArray): List<RoadCamera>? {
        val elements = Json.obj(data)?.get("elements").asMaps() ?: return null
        val out = LinkedHashMap<Long, RoadCamera>()
        for (e in elements) {
            // A way can carry maxspeed and tags but is not a point camera, even if a malformed
            // answer gives it coordinates.
            if (e["type"] != null && e["type"] != "node") continue
            val lat = e["lat"].num() ?: continue
            val lon = e["lon"].num() ?: continue
            val tags = e.tags()
            val id = e["id"].long() ?: continue
            val speed = speedCameraProof(tags)
            val plate = tags["surveillance:type"]?.uppercase() == "ALPR"
            val rail = tags["railway"]?.lowercase()
            val signalObject = tags["highway"] in setOf("traffic_signals", "stop", "crossing") ||
                rail == "signal" || rail == "level_crossing" || rail == "crossing"
            // A combined speed/plate installation is a speed camera for warnings; plain ALPR is
            // a plate one. A traffic light, railway signal or crossing never becomes a camera just
            // because another surveillance tag sits on the same node.
            val kind = when {
                speed -> RoadCamera.Kind.SPEED
                signalObject -> continue
                plate -> RoadCamera.Kind.PLATE
                else -> continue
            }
            val at = LatLng(lat, lon)
            val camera = RoadCamera(
                id = id, kind = kind, location = at,
                operatorName = if (kind == RoadCamera.Kind.PLATE) (tags["operator"] ?: tags["manufacturer"]) else null,
                maxspeedKmh = if (kind == RoadCamera.Kind.PLATE) null else britishLimit(maxspeedKmh(tags["maxspeed"]), at),
                average = kind == RoadCamera.Kind.SPEED && tags["enforcement"] == "average_speed",
                directions = if (kind == RoadCamera.Kind.PLATE) null else RoadCamera.bearings(tags["direction"]),
                // Switched off or removed: keep the mapped object, never warn about it.
                active = !notWorking(tags),
            )
            // Provider identity is the OSM element id. Opposite-direction cameras have their own
            // ids and both survive; only a repeated element is folded into one.
            val old = out[id]
            if (old == null || (old.kind == RoadCamera.Kind.PLATE && camera.kind == RoadCamera.Kind.SPEED)) out[id] = camera
        }
        return out.values.toList()
    }

    /** Positive tags that mean this node really measures speed. */
    private fun speedCameraProof(tags: Map<String, String>): Boolean {
        if (tags["highway"]?.lowercase() == "speed_camera") return true
        if (tags["speed_camera"]?.lowercase() in setOf("yes", "true")) return true
        if (tags["enforcement"]?.lowercase() in setOf("speed", "maxspeed")) return true
        // A "traffic enforcement camera" can be a red-light camera; only an explicit speed type
        // is proof of speed measurement.
        return tags["camera:type"]?.lowercase() == "speed_camera"
    }
}

/** A camera placed along a route. */
data class PlacedCamera(val camera: RoadCamera, val along: Double)

/**
 * When to warn about a camera ahead (ported from Vela's CameraAlerts): about twelve seconds out,
 * once per camera, never for one already passed and never while stopped.
 */
object CameraAlerts {
    const val leadSeconds = 12.0
    const val minLead = 150.0
    const val maxLead = 600.0
    const val movingFloor = 2.0

    fun leadDistance(speedMps: Double): Double = min(max(speedMps * leadSeconds, minLead), maxLead)

    /**
     * Cameras that may produce a card or voice warning. A camera the map marks as switched off
     * stays in the camera list and on the map, but never triggers guidance.
     */
    fun warnable(cams: List<PlacedCamera>): List<PlacedCamera> = cams.filter { it.camera.active }

    /** The index of the camera to announce now, or null. [cameraMeters] are along the route. */
    fun due(cameraMeters: List<Double>, traveled: Double, speedMps: Double, spoken: Set<Int>): Int? {
        if (speedMps < movingFloor) return null
        val lead = leadDistance(speedMps)
        var best: Int? = null
        var bestAhead = Double.MAX_VALUE
        for ((i, m) in cameraMeters.withIndex()) {
            if (i in spoken) continue
            val ahead = m - traveled
            if (ahead <= 0 || ahead > lead) continue
            if (ahead < bestAhead) { bestAhead = ahead; best = i }
        }
        return best
    }

    /** Average speed checks from the cameras themselves: a run of average cameras within [maxGap] of each other. */
    fun averageZones(cams: List<PlacedCamera>, maxGap: Double = 15_000.0): List<AverageSpeedZone> {
        val out = mutableListOf<AverageSpeedZone>()
        var run = mutableListOf<PlacedCamera>()
        fun close() {
            val a = run.firstOrNull()
            val b = run.lastOrNull()
            if (a != null && b != null && b.along - a.along > 300) {
                out.add(AverageSpeedZone(a.along, b.along, run.mapNotNull { it.camera.maxspeedKmh }.firstOrNull()))
            }
            run = mutableListOf()
        }
        for (c in cams) {
            if (!c.camera.average || c.camera.quiet || !c.camera.active) continue
            val last = run.lastOrNull()
            if (last != null && c.along - last.along > maxGap) close()
            run.add(c)
        }
        close()
        return out
    }

    /** Zones from both sources, merging any that overlap. */
    fun merge(a: List<AverageSpeedZone>, b: List<AverageSpeedZone>): List<AverageSpeedZone> {
        val out = mutableListOf<AverageSpeedZone>()
        for (z in (a + b).sortedBy { it.startMeters }) {
            val last = out.lastOrNull()
            if (last != null && z.startMeters <= last.endMeters) {
                out[out.size - 1] = last.copy(endMeters = max(last.endMeters, z.endMeters), kmh = last.kmh ?: z.kmh)
            } else out.add(z)
        }
        return out
    }

    /** Where each camera sits along [line], dropping any farther than [maxOffset] from it. */
    fun project(cams: List<RoadCamera>, line: List<LatLng>, maxOffset: Double = 35.0): List<PlacedCamera> {
        if (line.size < 2) return emptyList()
        val cum = Geo.cumulative(line)
        val out = mutableListOf<PlacedCamera>()
        for (c in cams) {
            val p = Geo.project(c.location, line, cum)
            if (p.offset > maxOffset) continue
            out.add(PlacedCamera(c.copy(quiet = otherWay(c, p.along, p.offset, line, cum)), p.along))
        }
        return out.sortedBy { it.along }
    }

    /**
     * Likely a camera for the traffic coming the other way: the map says it checks the other way AND
     * it stands on the far side of the road. Such a camera is shown quietly rather than left out.
     */
    fun otherWay(c: RoadCamera, along: Double, offset: Double, line: List<LatLng>, cum: DoubleArray): Boolean {
        val h = heading(line, along, cum)
        if (c.checks(h) || offset < farSideMeters) return false
        val at = Geo.point(line, along, cum)
        val rel = ((Geo.bearing(at, c.location) - h + 540) % 360) - 180
        val onLeft = rel < 0
        return if (Geo.drivesOnLeft(at)) !onLeft else onLeft
    }

    const val farSideMeters = 5.0

    /** Which way the route is going [meters] along it, from the stretch 20 m either side. */
    fun heading(line: List<LatLng>, meters: Double, cum: DoubleArray): Double {
        val total = cum.last()
        val a = Geo.point(line, max(min(meters - 20, total - 40), 0.0), cum)
        val b = Geo.point(line, min(max(meters + 20, 40.0), total), cum)
        return Geo.bearing(a, b)
    }
}

/**
 * Speed cameras while driving with no route ("just driving"): with no line to follow, a camera is
 * "ahead" when it's roughly straight in front of you, close to the road you're on, and checks your
 * way of travel. Kept narrow, so a camera on a parallel road or round a corner stays quiet.
 */
object CruiseCameras {
    /** How far ahead to warn: about 15 seconds at your speed, between 250 and 700 m. */
    fun lead(speedMps: Double): Double = kotlin.math.min(700.0, kotlin.math.max(250.0, speedMps * 15))

    /** The nearest camera ahead within [lead], and how far it is; null when none. */
    fun ahead(cameras: List<RoadCamera>, at: LatLng, heading: Double, speedMps: Double): Pair<RoadCamera, Double>? {
        val reach = lead(speedMps)
        var best: Pair<RoadCamera, Double>? = null
        for (c in cameras) {
            if (c.kind != RoadCamera.Kind.SPEED || !c.checks(heading)) continue
            val d = distanceAhead(c.location, at, heading, reach) ?: continue
            if (best == null || d < best.second) best = c to d
        }
        return best
    }

    /**
     * How far [q] is in front of you, or null when it's behind, beside the road or beyond [reach].
     * Straight ahead, give or take the bend of the road: within 25°, and never more than about 40 m
     * to the side of your line.
     */
    fun distanceAhead(q: LatLng, at: LatLng, heading: Double, reach: Double): Double? {
        val d = at.distanceTo(q)
        if (d <= 15 || d > reach) return null
        val off = Geo.diff(Geo.bearing(at, q), heading)
        if (off > 25 || d * kotlin.math.sin(((off) * kotlin.math.PI / 180)) > 40) return null
        return d
    }
}
