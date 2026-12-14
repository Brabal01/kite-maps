package app.kite.core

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
    const val BAND_STEP_PT = 3.0
    const val MAX_BAND_OFFSET_PT = 6.0

    fun primaryMode(line: Transitous.Line): TransitFilterMode? = TransitStyle.overviewMode(line)

    fun modeRank(mode: TransitFilterMode?): Int =
        mode?.let { MODE_ORDER.indexOf(it).takeIf { rank -> rank >= 0 } ?: MODE_ORDER.size } ?: MODE_ORDER.size

    /** Draw order (metro first … ferry last) with a deterministic tiebreak on line key. */
    fun drawOrder(lines: List<Transitous.Line>): List<Transitous.Line> =
        lines.sortedWith(compareBy<Transitous.Line> { modeRank(primaryMode(it)) }.thenBy { TransitLayers.lineKey(it) })

    /**
     * Group lines whose sampled geometry runs within [CORRIDOR_TOLERANCE_METERS] of each
     * other (bounds-prefiltered, union-find). Singletons are omitted.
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
                if (minSampleDistance(samples[i], samples[j]) <= CORRIDOR_TOLERANCE_METERS) union(i, j)
            }
        }
        val byRoot = lines.indices.groupBy { find(it) }
        return byRoot.values
            .filter { it.size >= 2 }
            .map { members ->
                TransitCorridorGroup(
                    lineKeys = members.map { TransitLayers.lineKey(lines[it]) }.toSet(),
                    modes = members.mapNotNull { primaryMode(lines[it]) }.toSet(),
                )
            }
            .sortedBy { it.lineKeys.minOrNull().orEmpty() }
    }

    /**
     * Screen-space band offsets (points) per line key. Street scale only: modes sharing a
     * corridor fan out symmetrically around the true geometry, capped tight. City scale
     * and single-mode corridors stay at zero so lines remain on their street.
     */
    fun bandOffsets(lines: List<Transitous.Line>, zoom: Double): Map<String, Double> {
        val out = mutableMapOf<String, Double>()
        lines.forEach { out[TransitLayers.lineKey(it)] = 0.0 }
        if (zoom < TransitLayers.LINE_LABEL_ZOOM) return out
        val byKey = lines.associateBy { TransitLayers.lineKey(it) }
        for (group in corridorGroups(lines)) {
            if (group.modes.size < 2) continue
            val orderedModes = group.modes.sortedBy { modeRank(it) }
            val perMode = orderedModes.mapIndexed { index, _ ->
                val raw = (index - (orderedModes.size - 1) / 2.0) * BAND_STEP_PT
                raw.coerceIn(-MAX_BAND_OFFSET_PT, MAX_BAND_OFFSET_PT)
            }
            group.lineKeys.forEach { key ->
                val mode = byKey[key]?.let { primaryMode(it) } ?: return@forEach
                val index = orderedModes.indexOf(mode)
                if (index >= 0) out[key] = perMode[index]
            }
        }
        return out
    }

    /**
     * City-scale badge reduction: within a shared corridor keep one badge per enabled
     * mode (every mode stays discoverable); everywhere else keep every line's badge.
     */
    fun visibleBadgeKeys(lines: List<Transitous.Line>, zoom: Double): Set<String> {
        if (zoom >= TransitLayers.LINE_LABEL_ZOOM) {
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

    private fun minSampleDistance(a: List<LatLng>, b: List<LatLng>): Double {
        var best = Double.POSITIVE_INFINITY
        for (p in a) {
            for (q in b) {
                val d = p.distanceTo(q)
                if (d < best) best = d
                if (best <= CORRIDOR_TOLERANCE_METERS) return best
            }
        }
        return best
    }
}
