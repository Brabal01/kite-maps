package app.kite.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow

/** One shared-corridor group: every network line whose geometry runs together here. */
data class TransitCorridorGroup(
    val lineKeys: Set<String>,
    val modes: Set<TransitFilterMode>,
)

/**
 * F3 pure mode-selection state for quick isolation: isolating one mode stashes the exact
 * previous set so one tap restores it verbatim.
 */
data class TransitModeSelection(
    val current: Set<TransitFilterMode>,
    val beforeIsolation: Set<TransitFilterMode>? = null,
    val isolatedMode: TransitFilterMode? = null,
) {
    val isIsolated: Boolean get() = isolatedMode != null

    fun isolating(mode: TransitFilterMode): TransitModeSelection = copy(
        beforeIsolation = if (isolatedMode == null) current else beforeIsolation,
        current = setOf(mode),
        isolatedMode = mode,
    )

    fun restored(): TransitModeSelection = copy(
        current = beforeIsolation ?: current,
        beforeIsolation = null,
        isolatedMode = null,
    )

    /** A manual filter edit supersedes isolation: no stale restore state may survive it. */
    fun manuallyEdited(newCurrent: Set<TransitFilterMode>): TransitModeSelection = copy(
        current = newCurrent,
        beforeIsolation = null,
        isolatedMode = null,
    )
}

/**
 * F3 shared-corridor planning. Deterministic and global: geometry is never mutated and
 * lines are never displaced onto a parallel street in the data — street-scale separation
 * is a few screen points applied by the renderers on top of the true geometry.
 */
object TransitCorridorPlanner {
    /** Stable draw/offset order: the last-drawn mode never hides an earlier one. */
    val MODE_ORDER: List<TransitFilterMode> = listOf(
        TransitFilterMode.METRO,
        TransitFilterMode.TRAIN,
        TransitFilterMode.TRAM,
        TransitFilterMode.TROLLEYBUS,
        TransitFilterMode.BUS,
        TransitFilterMode.COACH,
        TransitFilterMode.FERRY,
    )

    const val CORRIDOR_TOLERANCE_METERS = 30.0
    /** Minimum along-line span of matched samples for a real shared stretch. */
    const val SHARED_STRETCH_MIN_METERS = 40.0
    const val BAND_STEP_PT = 3.0
    const val MAX_BAND_OFFSET_PT = 6.0
    /** Hard carriageway clamp for geo-shifted band offsets (Apple): never onto a parallel street. */
    const val MAX_GEO_OFFSET_METERS = 4.5

    /** Screen points → metres at a zoom/latitude, tightly clamped to carriageway bounds. */
    fun geoOffsetMeters(offsetPt: Double, zoom: Double, lat: Double): Double {
        val metersPerPoint = 156543.03392 * cos(lat * PI / 180.0) / 2.0.pow(zoom)
        return (offsetPt * metersPerPoint).coerceIn(-MAX_GEO_OFFSET_METERS, MAX_GEO_OFFSET_METERS)
    }

    /**
     * MapLibre line-offset in screen points, clamped proportionally to zoom/latitude so the
     * rendered band stays within the same <= [MAX_GEO_OFFSET_METERS] carriageway bound as the
     * Apple geo-shifted stroke instead of displacing lines onto a parallel street.
     */
    fun mapLibreOffsetPoints(offsetPt: Double, zoom: Double, lat: Double): Double {
        if (offsetPt == 0.0) return 0.0
        val metersPerPoint = 156543.03392 * cos(lat * PI / 180.0) / 2.0.pow(zoom)
        if (metersPerPoint <= 0.0 || !metersPerPoint.isFinite()) return 0.0
        val maxPoints = MAX_GEO_OFFSET_METERS / metersPerPoint
        return offsetPt.coerceIn(-maxPoints, maxPoints)
    }

    /** One drawable band: a line (or one active mode of a merged multi-mode line) at an offset. */
    data class CorridorBand(
        val line: Transitous.Line,
        val mode: TransitFilterMode?,
        val offsetPt: Double,
    )

    fun primaryMode(line: Transitous.Line): TransitFilterMode? = TransitStyle.overviewMode(line)

    fun modeRank(mode: TransitFilterMode?): Int =
        mode?.let { MODE_ORDER.indexOf(it).takeIf { rank -> rank >= 0 } ?: MODE_ORDER.size } ?: MODE_ORDER.size

    /** Draw order (metro first … ferry last) with a deterministic tiebreak on line key. */
    fun drawOrder(lines: List<Transitous.Line>): List<Transitous.Line> =
        lines.sortedWith(compareBy<Transitous.Line> { modeRank(primaryMode(it)) }.thenBy { TransitLayers.lineKey(it) })

    /**
     * True only when two lines run together along a real shared stretch: at least two
     * sample points on A, at least [SHARED_STRETCH_MIN_METERS] apart, each within
     * [CORRIDOR_TOLERANCE_METERS] of B — or, for a short 2-point segment, both endpoints
     * matched. A single perpendicular crossing point never forms a corridor.
     */
    fun sharesStretch(a: List<LatLng>, b: List<LatLng>): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        fun matched(points: List<LatLng>, other: List<LatLng>): List<LatLng> =
            points.filter { p -> other.any { q -> p.distanceTo(q) <= CORRIDOR_TOLERANCE_METERS } }
        if (a.size <= 2) return matched(a, b).size == a.size
        if (b.size <= 2) return matched(b, a).size == b.size
        val matchedA = matched(a, b)
        if (matchedA.size < 2) return false
        var widest = 0.0
        for (i in matchedA.indices) {
            for (j in i + 1 until matchedA.size) {
                val d = matchedA[i].distanceTo(matchedA[j])
                if (d > widest) widest = d
            }
        }
        return widest >= SHARED_STRETCH_MIN_METERS
    }

    /**
     * Group lines that genuinely share a corridor stretch (bounds-prefiltered union-find
     * over [sharesStretch] pairs only, so perpendicular crossings never chain a city
     * into one group). Singletons are omitted.
     */
    fun corridorGroups(lines: List<Transitous.Line>): List<TransitCorridorGroup> {
        if (lines.size < 2) return emptyList()
        val parent = IntArray(lines.size) { it }
        fun find(i: Int): Int {
            var root = i
            while (parent[root] != root) root = parent[root]
            var cur = i
            while (parent[cur] != root) {
                val next = parent[cur]
                parent[cur] = root
                cur = next
            }
            return root
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[maxOf(ra, rb)] = minOf(ra, rb)
        }
        val samples = lines.map { samplePoints(it) }
        val bounds = lines.map { it.bounds }
        for (i in lines.indices) {
            for (j in i + 1 until lines.size) {
                val a = bounds[i]
                val b = bounds[j]
                if (a != null && b != null && !boundsNear(a, b)) continue
                if (sharesStretch(samples[i], samples[j])) union(i, j)
            }
        }
        val byRoot = lines.indices.groupBy { find(it) }
        return byRoot.values
            .filter { it.size >= 2 }
            .map { members ->
                TransitCorridorGroup(
                    lineKeys = members.map { TransitLayers.lineKey(lines[it]) }.toSet(),
                    modes = members.flatMap { TransitLayers.modesOf(lines[it]) }.toSet(),
                )
            }
            .sortedBy { it.lineKeys.minOrNull().orEmpty() }
    }

    /** Active modes of one line under the enabled filter (all of its modes when unfiltered). */
    fun activeModes(line: Transitous.Line, enabledModes: Set<TransitFilterMode>? = null): List<TransitFilterMode> {
        val own = TransitLayers.modesOf(line)
        val filtered = if (enabledModes == null) own else own.filter { it in enabledModes }.toSet()
        val modes = filtered.ifEmpty { setOfNotNull(primaryMode(line)) }
        return modes.sortedBy { modeRank(it) }
    }

    /**
     * Drawable bands in draw order. Below STREET zoom there is one band per line at zero
     * offset. At STREET zoom each corridor fans its active modes out symmetrically
     * (capped tight), and a merged multi-mode line expands into one band per active mode
     * so no mode is ever hidden under another — geometry itself is never mutated.
     */
    fun bandsFor(
        lines: List<Transitous.Line>,
        zoom: Double,
        enabledModes: Set<TransitFilterMode>? = null,
    ): List<CorridorBand> {
        val ordered = drawOrder(lines)
        if (TransitLayers.bandFor(zoom) != TransitZoomBand.STREET) {
            return ordered.map { line ->
                CorridorBand(line, activeModes(line, enabledModes).firstOrNull() ?: primaryMode(line), 0.0)
            }
        }
        // Effective mode sets per line key, plus corridor groups (true shared stretches).
        val activeByKey = ordered.associate { TransitLayers.lineKey(it) to activeModes(it, enabledModes) }
        val groups = corridorGroups(lines)
        val groupedKeys = groups.flatMap { it.lineKeys }.toSet()
        val modeOffsets = mutableMapOf<String, Map<TransitFilterMode, Double>>()
        fun fanModes(key: String, modes: List<TransitFilterMode>) {
            if (modes.size < 2) {
                modeOffsets[key] = modes.associateWith { 0.0 }
                return
            }
            val orderedModes = modes.sortedBy { modeRank(it) }
            modeOffsets[key] = orderedModes.mapIndexed { index, mode ->
                val raw = (index - (orderedModes.size - 1) / 2.0) * BAND_STEP_PT
                mode to raw.coerceIn(-MAX_BAND_OFFSET_PT, MAX_BAND_OFFSET_PT)
            }.toMap()
        }
        for (group in groups) {
            val unionModes = group.lineKeys.flatMap { activeByKey[it].orEmpty() }.distinct()
            group.lineKeys.forEach { fanModes(it, unionModes) }
        }
        for (line in ordered) {
            val key = TransitLayers.lineKey(line)
            if (key !in groupedKeys) fanModes(key, activeByKey[key].orEmpty())
        }
        val out = mutableListOf<CorridorBand>()
        for (line in ordered) {
            val key = TransitLayers.lineKey(line)
            val offsets = modeOffsets[key].orEmpty()
            val modes = activeByKey[key].orEmpty()
            if (modes.isEmpty()) {
                out += CorridorBand(line, null, 0.0)
            } else {
                for (mode in modes) {
                    out += CorridorBand(line, mode, offsets[mode] ?: 0.0)
                }
            }
        }
        return out
    }

    /**
     * Screen-space band offsets (points) per line key, STREET band only (aligned with
     * [TransitLayers.bandFor] so it can never desync from the cache zoom band). Modes
     * sharing a corridor fan out symmetrically, capped tight; everything else stays zero.
     */
    fun bandOffsets(lines: List<Transitous.Line>, zoom: Double): Map<String, Double> {
        val out = mutableMapOf<String, Double>()
        lines.forEach { out[TransitLayers.lineKey(it)] = 0.0 }
        if (TransitLayers.bandFor(zoom) != TransitZoomBand.STREET) return out
        for (band in bandsFor(lines, zoom)) {
            val key = TransitLayers.lineKey(band.line)
            if (band.mode == primaryMode(band.line) || out[key] == 0.0) out[key] = band.offsetPt
        }
        return out
    }

    /**
     * City-scale badge reduction: within a shared corridor keep one badge per enabled
     * mode (every mode stays discoverable); everywhere else keep every line's badge.
     */
    fun visibleBadgeKeys(lines: List<Transitous.Line>, zoom: Double): Set<String> {
        if (TransitLayers.bandFor(zoom) == TransitZoomBand.STREET) {
            return lines.map { TransitLayers.lineKey(it) }.toSet()
        }
        val grouped = mutableSetOf<String>()
        val keys = mutableSetOf<String>()
        for (group in corridorGroups(lines)) {
            grouped.addAll(group.lineKeys)
            val seenModes = mutableSetOf<TransitFilterMode?>()
            for (line in drawOrder(lines.filter { TransitLayers.lineKey(it) in group.lineKeys })) {
                val mode = primaryMode(line)
                if (seenModes.add(mode)) keys.add(TransitLayers.lineKey(line))
            }
        }
        for (line in lines) {
            val key = TransitLayers.lineKey(line)
            if (key !in grouped) keys.add(key)
        }
        return keys
    }

    /**
     * Tap hit-testing for the compact corridor chooser: distinct services whose geometry
     * passes within tap tolerance of [tap], nearest first (then stable mode/key order).
     */
    fun servicesAt(tap: LatLng, lines: List<Transitous.Line>, zoom: Double): List<Transitous.Line> {
        val tolerance = when {
            zoom >= 15.0 -> 30.0
            zoom >= TransitLayers.LINE_LABEL_ZOOM -> 60.0
            else -> 120.0
        }
        return lines.mapNotNull { line ->
            val distance = minDistanceToLine(tap, line) ?: return@mapNotNull null
            if (distance <= tolerance) line to distance else null
        }.sortedWith(
            compareBy<Pair<Transitous.Line, Double>> { it.second }
                .thenBy { modeRank(primaryMode(it.first)) }
                .thenBy { TransitLayers.lineKey(it.first) },
        ).map { it.first }.distinctBy { TransitLayers.lineKey(it) }
    }

    fun minDistanceToLine(tap: LatLng, line: Transitous.Line): Double? {
        var best: Double? = null
        for (part in TransitLayers.parts(line)) {
            if (part.size < 2) continue
            val distance = Geo.project(tap, part).offset
            if (best == null || distance < best) best = distance
        }
        return best
    }

    /**
     * Renderer cache key for the transit network: palette, theme, satellite, zoom band,
     * focus and exact-departure suppression all invalidate immediately; GPS ticks and
     * same-band pans over the same settled lines produce the identical key.
     */
    fun cacheKey(
        lines: List<Transitous.Line>,
        colorMode: TransitLineColorMode,
        dark: Boolean,
        satellite: Boolean,
        zoom: Double,
        focusedLineKey: String?,
        suppressed: Boolean,
    ): String {
        val settled = lines.map { TransitLayers.lineKey(it) }.sorted().joinToString(",")
        val modes = lines.map { primaryMode(it)?.key ?: "unknown" }.sorted().joinToString(",")
        return listOf(
            colorMode.key, dark.toString(), satellite.toString(),
            TransitLayers.bandFor(zoom).name, focusedLineKey.orEmpty(), suppressed.toString(),
            settled, modes,
        ).joinToString(":")
    }

    private fun boundsNear(a: SignalBounds, b: SignalBounds): Boolean {
        val margin = 0.002
        return a.south - margin <= b.north && b.south - margin <= a.north &&
            a.west - margin <= b.east && b.west - margin <= a.east
    }

    private fun samplePoints(line: Transitous.Line): List<LatLng> {
        val all = TransitLayers.parts(line).flatten()
        if (all.size <= 40) return all
        val stride = all.size / 40
        return all.filterIndexed { index, _ -> index % stride == 0 }
    }

}
