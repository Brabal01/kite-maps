package app.kite.core

import kotlin.concurrent.Volatile
import kotlin.math.floor

/**
 * Every speed limit, camera and traffic light Kite has been told about, kept on the phone. The
 * public Overpass servers can take a minute or more to answer, so without this a drive starts, and
 * every reroute restarts, with no speed limit on screen.
 */
class RoadCache(private val file: String? = defaultFile) {
    /** A signal keeps its direction/facing and the parent-way evidence used to validate it. */
    private data class SignalRecord(
        val node: Overpass.SignalNode,
        val wayBearings: List<Double> = emptyList(),
        val wayLines: List<List<LatLng>> = emptyList(),
        /** When the source answer was fetched; 0 = unknown age (pre-expiry files), treated as expired. */
        val fetchedAt: Long = 0L,
    )

    private class Store {
        val ways = LinkedHashMap<Long, Overpass.LimitWay>()
        val cameras = LinkedHashMap<Long, RoadCamera>()
        val signals = LinkedHashMap<Long, SignalRecord>()
    }

    private val lock = KLock()
    private var store: Store? = null
    private var saving = false
    /** H5: on-disk size, kept in memory so the privacy UI never reads the file on UI-thread recomposition. */
    private var lastKnownBytes: Long = 0L

    companion object {
        /** Set by the app at launch to its cache folder. */
        @Volatile var defaultFile: String? = null
        val shared: RoadCache by lazy { RoadCache() }

        /** Legacy name; hard cap is now [CacheLimits.MAX_WAYS]. */
        const val maxWays = CacheLimits.MAX_WAYS
        const val maxCameras = CacheLimits.MAX_CAMERAS
        const val maxSignals = CacheLimits.MAX_SIGNALS

        /**
         * Camera records before this version were classified by "has coordinates and is not a
         * traffic light", so railway signals and crossings were stored as speed cameras. The
         * schema is part of the file, and an older camera list is discarded on load: it cannot be
         * reclassified from its saved fields, so the next viewport/route request loads it again.
         * Ways and signals have their own identity and are kept.
         */
        const val cameraSchema = 2

        /**
         * Signals v2 retain facing, the namespaced direction tag and parent-way geometry. A v1
         * record cannot prove which approach it controls, so it is discarded and refreshed instead
         * of letting a warm cache disagree with the live direction checks.
         */
        const val signalSchema = 2

        /** Signal evidence older than this is dropped on load and never served: the map moves on. */
        const val signalTtlMs = 90L * 24 * 60 * 60 * 1000
    }

    private fun loaded(): Store {
        store?.let { return it }
        val s = Store()
        try {
            val f = file
            val bytes = f?.let { Disk.read(it) }
            lastKnownBytes = bytes?.size?.toLong() ?: 0L
            if (bytes != null) {
                val root = Json.obj(bytes)
                for (w in root?.get("ways").asMaps() ?: emptyList()) {
                    val line = (w["line"].asList() ?: emptyList()).mapNotNull { p -> p.asList()?.let { LatLng(it[0].num()!!, it[1].num()!!) } }
                    val id = w["id"].long() ?: continue
                    s.ways[id] = Overpass.LimitWay(id, w["kmh"].num(), line)
                }
                // Only a camera list written with positive classification may be trusted.
                if ((root?.get("cameraSchema").int() ?: 0) >= cameraSchema) {
                    for (c in root?.get("cameras").asMaps() ?: emptyList()) {
                        val id = c["id"].long() ?: continue
                        val lat = c["lat"].num() ?: continue
                        val lng = c["lng"].num() ?: continue
                        s.cameras[id] = RoadCamera(
                            id, if (c["kind"] == "plate") RoadCamera.Kind.PLATE else RoadCamera.Kind.SPEED,
                            LatLng(lat, lng), c["operator"].text(), c["kmh"].num(),
                            c["average"] == true, c["directions"].asList()?.mapNotNull { it.num() },
                            active = c["active"] != false,
                        )
                    }
                }
                // An old camera list is simply not loaded: its ids cannot be reclassified, so
                // dropping it forces a fresh viewport/route answer. Ways stay.
                if ((root?.get("signalSchema").int() ?: 0) >= signalSchema) {
                    for (g in root?.get("signals").asMaps() ?: emptyList()) {
                        val id = g["id"].long() ?: continue
                        val lat = g["lat"].num() ?: continue
                        val lng = g["lng"].num() ?: continue
                        val kind = RoadSignalKind.fromKey(g["kind"].text())
                            ?: RoadSignalKind.TRAFFIC_SIGNALS
                        val bearings = g["bearings"].asList()
                            ?.mapNotNull { it.num() }.orEmpty()
                        val ways = g["ways"].asList().orEmpty().mapNotNull { raw ->
                            raw.asList().orEmpty().mapNotNull { p ->
                                val xy = p.asList() ?: return@mapNotNull null
                                val a = xy.getOrNull(0).num() ?: return@mapNotNull null
                                val b = xy.getOrNull(1).num() ?: return@mapNotNull null
                                LatLng(a, b)
                            }.takeIf { it.size >= 2 }
                        }
                        val node = Overpass.SignalNode(
                            id = id,
                            at = LatLng(lat, lng),
                            kind = kind,
                            facing = g["facing"].num(),
                            directionTag = g["direction"].text(),
                            stopAll = g["stopAll"] == true,
                        )
                        // No timestamp (a file written before expiry existed) or past the TTL:
                        // its age cannot be proven fresh, so it is dropped and re-fetched.
                        val fetchedAt = g["fetchedAt"].long() ?: 0L
                        if (fetchedAt <= 0L || nowMillis() - fetchedAt > signalTtlMs) continue
                        s.signals[id] = SignalRecord(node, bearings, ways, fetchedAt)
                    }
                }
            }
        } catch (e: Exception) {
            // A damaged file starts the cache over.
        }
        store = s
        // I3: even a hand-edited or legacy file cannot exceed the hard caps.
        CacheLimits.trimOldest(s.ways, maxWays)
        CacheLimits.trimOldest(s.cameras, maxCameras)
        CacheLimits.trimOldest(s.signals, maxSignals)
        // The old file is not rewritten here: a concurrent save could race the first new answer.
        // It is overwritten by the next normal add/flush, while this load already hides the old
        // unverifiable camera list.
        return s
    }

    /** Remembers one Overpass answer, including the parent-way evidence used by direction checks. */
    fun add(
        ways: List<Overpass.LimitWay>,
        cameras: List<RoadCamera>,
        signals: List<Overpass.SignalNode>,
        wayBearings: Map<Long, List<Double>> = emptyMap(),
        wayLines: Map<Long, List<List<LatLng>>> = emptyMap(),
    ) {
        var start: Boolean
        lock.locked {
            val s = loaded()
            for (w in ways) if (w.id != 0L) s.ways[w.id] = w
            for (c in cameras) if (c.id != 0L) s.cameras[c.id] = c.copy(quiet = false)
            for (g in signals) if (g.id != 0L) {
                val incomingBearings = wayBearings[g.id].orEmpty()
                val incomingLines = wayLines[g.id].orEmpty()
                val previous = s.signals[g.id]
                // A viewport answer has no parent-way topology. Never let it replace a richer
                // exact-route record with one whose direction checks can no longer be proven.
                if (previous != null && incomingBearings.isEmpty() && incomingLines.isEmpty()) {
                    val mergedNode = g.copy(
                        facing = g.facing ?: previous.node.facing,
                        directionTag = g.directionTag ?: previous.node.directionTag,
                        stopAll = g.stopAll || previous.node.stopAll,
                    )
                    // A topology-less viewport answer does not refresh the exact-route
                    // evidence's age: keep the fetched-at of the answer that proved it.
                    s.signals[g.id] = previous.copy(node = mergedNode)
                } else {
                    s.signals[g.id] = SignalRecord(g, incomingBearings, incomingLines, nowMillis())
                }
            }
            if (s.ways.size > maxWays) CacheLimits.trimOldest(s.ways, maxWays)
            if (s.cameras.size > maxCameras) CacheLimits.trimOldest(s.cameras, maxCameras)
            if (s.signals.size > maxSignals) CacheLimits.trimOldest(s.signals, maxSignals)
            start = !saving && file != null
            if (start) saving = true
        }
        // One write a few seconds later covers a burst of answers.
        if (start) background(3000) { save() }
    }

    /**
     * Drops remembered cameras within [meters] of [line] that a live answer for that stretch no
     * longer holds ([kept] is what it did hold): a camera taken off the map, or marked not working,
     * used to be warned about at the start of every later drive. Only the kinds that were asked
     * for, and a little inside the 150 m the question covers.
     */
    fun forgetCameras(line: List<LatLng>, kept: Set<Long>, speed: Boolean, plate: Boolean, meters: Double = 100.0) {
        if (line.size < 2 || !(speed || plate)) return
        val pad = 0.003
        val s0 = line.minOf { it.lat } - pad
        val n0 = line.maxOf { it.lat } + pad
        val w0 = line.minOf { it.lng } - pad
        val e0 = line.maxOf { it.lng } + pad
        val cum = Geo.cumulative(line)
        var start: Boolean
        lock.locked {
            val s = loaded()
            val gone = s.cameras.values.filter { c ->
                c.id !in kept && (if (c.kind == RoadCamera.Kind.SPEED) speed else plate) &&
                    c.location.lat in s0..n0 && c.location.lng in w0..e0 &&
                    Geo.project(c.location, line, cum).offset <= meters
            }
            if (gone.isEmpty()) return
            for (c in gone) s.cameras.remove(c.id)
            start = !saving && file != null
            if (start) saving = true
        }
        if (start) background(3000) { save() }
    }

    /** Writes now, rather than a few seconds after the last answer. */
    fun flush() = save()

    /** H5: drop every cached record in memory immediately; the file deletion is a separate IO step. */
    fun clear() {
        lock.locked {
            store = Store()
            lastKnownBytes = 0L
        }
    }

    /** H5: remove the persisted file (call off the UI thread). */
    fun deleteFile() {
        file?.let { Disk.delete(it) }
    }

    /** H5 privacy summary: number of stored road/camera/signal records. */
    fun recordCount(): Int = lock.locked {
        val s = loaded()
        s.ways.size + s.cameras.size + s.signals.size
    }

    /** I3 stress/diagnostics: individual caps after insert/load. */
    fun counts(): Triple<Int, Int, Int> = lock.locked {
        val s = loaded()
        Triple(s.ways.size, s.cameras.size, s.signals.size)
    }

    /** H5 privacy summary: cached on-disk size, a pure in-memory lookup. */
    fun cachedBytes(): Long = lock.locked { lastKnownBytes }

    /**
     * A live viewport answer is the whole truth inside its box: a signal the map no longer holds
     * must not come back from the cache on the next launch. Only the answered box is touched.
     */
    fun forgetSignals(south: Double, west: Double, north: Double, east: Double, kept: Set<Long>) {
        var start: Boolean
        lock.locked {
            val s = loaded()
            val gone = s.signals.filter { (id, g) ->
                id !in kept && g.node.at.lat in south..north && g.node.at.lng in west..east
            }.keys.toList()
            if (gone.isEmpty()) return
            for (id in gone) s.signals.remove(id)
            start = !saving && file != null
            if (start) saving = true
        }
        if (start) background(3000) { save() }
    }

    private fun save() {
        val text: String
        lock.locked {
            saving = false
            val s = store ?: return
            text = Json.write(mapOf(
                "cameraSchema" to cameraSchema,
                "signalSchema" to signalSchema,
                "ways" to s.ways.values.map { mapOf("id" to it.id, "kmh" to it.kmh, "line" to it.line.map { p -> listOf(p.lat, p.lng) }) },
                "cameras" to s.cameras.values.map {
                    mapOf("id" to it.id, "kind" to if (it.kind == RoadCamera.Kind.PLATE) "plate" else "speed",
                        "lat" to it.location.lat, "lng" to it.location.lng, "operator" to it.operatorName,
                        "kmh" to it.maxspeedKmh, "average" to it.average, "directions" to it.directions,
                        "active" to it.active)
                },
                "signals" to s.signals.map { (id, record) ->
                    mapOf(
                        "id" to id, "kind" to record.node.kind.key,
                        "lat" to record.node.at.lat, "lng" to record.node.at.lng,
                        "facing" to record.node.facing,
                        "direction" to record.node.directionTag,
                        "stopAll" to record.node.stopAll,
                        "fetchedAt" to record.fetchedAt,
                        "bearings" to record.wayBearings,
                        "ways" to record.wayLines.map { line -> line.map { p -> listOf(p.lat, p.lng) } },
                    )
                },
            ))
        }
        val f = file ?: return
        val bytes = text.encodeToByteArray()
        if (Disk.write(f, bytes)) {
            lock.locked { lastKnownBytes = bytes.size.toLong() }
        }
    }

    data class Known(
        val cameras: List<RoadCamera>,
        val ways: List<Overpass.LimitWay>,
        val signals: List<RoadSignal>,
        /** Exact node context for the route query, so a warm cache obeys the same direction checks. */
        val signalNodes: List<Overpass.SignalNode> = emptyList(),
        val signalWayBearings: Map<Long, List<Double>> = emptyMap(),
        val signalWayLines: Map<Long, List<List<LatLng>>> = emptyMap(),
    )

    private fun fresh(record: SignalRecord): Boolean =
        record.fetchedAt > 0L && nowMillis() - record.fetchedAt <= signalTtlMs

    /** Signals remembered inside a viewport, used to draw the map before a fresh answer arrives. */
    fun signalsIn(south: Double, west: Double, north: Double, east: Double, limit: Int = 500): List<RoadSignal> {
        val all = lock.locked { loaded().signals.values.filter { fresh(it) } }
        return all.map { it.node }
            .filter { it.at.lat in south..north && it.at.lng in west..east }
            .take(limit)
            .map { Signals.fromNode(it) }
    }

    /** What's known within about 200 m of [line]: the ways, cameras and lights a live answer would hold. */
    fun along(line: List<LatLng>): Known {
        if (line.size < 2) return Known(emptyList(), emptyList(), emptyList())
        val s = lock.locked { loaded() }
        val (ways0, cams0, sig0) = lock.locked { Triple(s.ways.values.toList(), s.cameras.values.toList(), s.signals.values.toList()) }
        // Waze's cameras are remembered on their own (see [WazeCameras]) and join in here.
        val waze = if (WazeCameras.enabled) WazeCameras.shared.known(line) else emptyList()
        if (ways0.isEmpty() && cams0.isEmpty() && sig0.isEmpty()) return Known(waze, emptyList(), emptyList())
        val cell = 0.005
        val cells = HashSet<Long>()
        fun key(lat: Double, lng: Double): Long = (floor(lat / cell).toLong() shl 32) or (floor(lng / cell).toLong() and 0xFFFF_FFFFL)
        val cum = Geo.cumulative(line)
        val samples = line.toMutableList()
        var m = 0.0
        while (m <= cum.last()) { samples.add(Geo.point(line, m, cum)); m += 200 }
        for (p in samples) for (dy in listOf(-cell, 0.0, cell)) for (dx in listOf(-cell, 0.0, cell)) cells.add(key(p.lat + dy, p.lng + dx))
        fun near(p: LatLng) = key(p.lat, p.lng) in cells
        val nearSignals = sig0.filter { fresh(it) && near(it.node.at) }
        val bearings = mutableMapOf<Long, List<Double>>()
        val wayLines = mutableMapOf<Long, List<List<LatLng>>>()
        for (record in nearSignals) {
            if (record.wayBearings.isNotEmpty()) bearings[record.node.id] = record.wayBearings
            if (record.wayLines.isNotEmpty()) wayLines[record.node.id] = record.wayLines
        }
        val nodes = nearSignals.map { it.node }
        return Known(
            cameras = WazeCameras.merge(cams0.filter { near(it.location) }, waze),
            ways = ways0.filter { w -> w.line.any { near(it) } },
            signals = Overpass.signalsOnRoute(nodes, line, bearings, wayLines),
            signalNodes = nodes,
            signalWayBearings = bearings,
            signalWayLines = wayLines,
        )
    }
}
