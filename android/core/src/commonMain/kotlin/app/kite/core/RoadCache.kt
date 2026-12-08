package app.kite.core

import kotlin.concurrent.Volatile
import kotlin.math.floor

/**
 * Every speed limit, camera and traffic light Kite has been told about, kept on the phone. The
 * public Overpass servers can take a minute or more to answer, so without this a drive starts, and
 * every reroute restarts, with no speed limit on screen.
 */
class RoadCache(private val file: String? = defaultFile) {
    private class Store {
        val ways = LinkedHashMap<Long, Overpass.LimitWay>()
        val cameras = LinkedHashMap<Long, RoadCamera>()
        val signals = LinkedHashMap<Long, RoadSignal>()
    }

    private val lock = KLock()
    private var store: Store? = null
    private var saving = false

    companion object {
        /** Set by the app at launch to its cache folder. */
        @Volatile var defaultFile: String? = null
        val shared: RoadCache by lazy { RoadCache() }

        /** About a county's worth of roads; past that the oldest-added half goes. */
        const val maxWays = 40_000

        /**
         * Camera records before this version were classified by "has coordinates and is not a
         * traffic light", so railway signals and crossings were stored as speed cameras. The
         * schema is part of the file, and an older camera list is discarded on load: it cannot be
         * reclassified from its saved fields, so the next viewport/route request loads it again.
         * Ways and signals have their own identity and are kept.
         */
        const val cameraSchema = 2
    }

    private fun loaded(): Store {
        store?.let { return it }
        val s = Store()
        try {
            val f = file
            val bytes = f?.let { Disk.read(it) }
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
                // dropping it forces a fresh viewport/route answer. Ways and signals stay.
                for (g in root?.get("signals").asMaps() ?: emptyList()) {
                    val id = g["id"].long() ?: continue
                    val lat = g["lat"].num() ?: continue
                    val lng = g["lng"].num() ?: continue
                    // Older caches knew only traffic lights; an unknown kind stays that, never a guess.
                    val kind = RoadSignalKind.fromKey(g["kind"].text()) ?: RoadSignalKind.TRAFFIC_SIGNALS
                    val at = LatLng(lat, lng)
                    s.signals[id] = RoadSignal(Signals.id(id, kind, at), kind, at, osmNodeId = id)
                }
            }
        } catch (e: Exception) {
            // A damaged file starts the cache over.
        }
        store = s
        // The old file is not rewritten here: a concurrent save could race the first new answer.
        // It is overwritten by the next normal add/flush, while this load already hides the old
        // unverifiable camera list.
        return s
    }

    /** Remembers one Overpass answer. */
    fun add(ways: List<Overpass.LimitWay>, cameras: List<RoadCamera>, signals: List<Overpass.SignalNode>) {
        var start: Boolean
        lock.locked {
            val s = loaded()
            for (w in ways) if (w.id != 0L) s.ways[w.id] = w
            for (c in cameras) if (c.id != 0L) s.cameras[c.id] = c.copy(quiet = false)
            for (g in signals) if (g.id != 0L) s.signals[g.id] = Signals.fromNode(g)
            if (s.ways.size > maxWays) {
                // The map keeps the order roads were first remembered in: the oldest half goes.
                for (id in s.ways.keys.take(s.ways.size - maxWays / 2)) s.ways.remove(id)
            }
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

    /**
     * A live viewport answer is the whole truth inside its box: a signal the map no longer holds
     * must not come back from the cache on the next launch. Only the answered box is touched.
     */
    fun forgetSignals(south: Double, west: Double, north: Double, east: Double, kept: Set<Long>) {
        var start: Boolean
        lock.locked {
            val s = loaded()
            val gone = s.signals.filter { (id, g) ->
                id !in kept && g.location.lat in south..north && g.location.lng in west..east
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
                "ways" to s.ways.values.map { mapOf("id" to it.id, "kmh" to it.kmh, "line" to it.line.map { p -> listOf(p.lat, p.lng) }) },
                "cameras" to s.cameras.values.map {
                    mapOf("id" to it.id, "kind" to if (it.kind == RoadCamera.Kind.PLATE) "plate" else "speed",
                        "lat" to it.location.lat, "lng" to it.location.lng, "operator" to it.operatorName,
                        "kmh" to it.maxspeedKmh, "average" to it.average, "directions" to it.directions,
                        "active" to it.active)
                },
                "signals" to s.signals.map { (id, g) ->
                    mapOf("id" to id, "kind" to g.kind.key, "lat" to g.location.lat, "lng" to g.location.lng)
                },
            ))
        }
        val f = file ?: return
        Disk.write(f, text.encodeToByteArray())
    }

    data class Known(val cameras: List<RoadCamera>, val ways: List<Overpass.LimitWay>, val signals: List<RoadSignal>)

    /** Signals remembered inside a viewport, used to draw the map before a fresh answer arrives. */
    fun signalsIn(south: Double, west: Double, north: Double, east: Double, limit: Int = 500): List<RoadSignal> {
        val all = lock.locked { loaded().signals.values.toList() }
        return all.filter { it.location.lat in south..north && it.location.lng in west..east }.take(limit)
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
        return Known(WazeCameras.merge(cams0.filter { near(it.location) }, waze), ways0.filter { w -> w.line.any { near(it) } },
            Overpass.signalsOnRoute(sig0.filter { near(it.location) }.map { Overpass.SignalNode(it.osmNodeId, it.location, it.kind) }, line))
    }
}
