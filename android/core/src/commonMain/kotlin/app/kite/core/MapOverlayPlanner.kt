package app.kite.core

/**
 * Draw role of one owned map line. [rank] is the complete draw order inside both native renderers:
 * base network lines sit at the bottom, alternatives stay below the one active route, and the
 * maneuver highlight sits above the route and its traffic spans. Foreign overlays are never part
 * of this plan and keep their own position.
 */
enum class MapOverlayRole(val rank: Int) {
    /** Wide contrast casing under a background line, so the core stays a native vector stroke. */
    BASE_CASING(-10),
    /** Transit lines/legs and any other background line that belongs under the route. */
    BASE(0),
    /** Planned alternatives and the dashed faster-route offer. */
    ALTERNATIVE(10),
    /** Wide contrast casing immediately under the driven part. */
    DRIVEN_CASING(19),
    /** The already driven part of the active route. */
    DRIVEN(20),
    /** Wide contrast casing immediately under the one active route. */
    ACTIVE_ROUTE_CASING(29),
    /** Exactly one active route. */
    ACTIVE_ROUTE(30),
    /** Wide contrast casing immediately under traffic spans (E1), still above the active route. */
    TRAFFIC_CASING(39),
    /** Traffic spans painted over the active route (and over its casing). */
    TRAFFIC(40),
    /** Wide contrast casing immediately under the previewed maneuver. */
    MANEUVER_CASING(49),
    /** Previewed junction/maneuver. */
    MANEUVER(50),
    /** Browse-only two-point measurement. */
    MEASURE(60),
}

/**
 * Renderer-neutral view of one owned overlay line. Geometry is never carried here: only the
 * identity needed to plan a differential update. Keeping this in core lets the JVM tests exercise
 * the same ordering rules that the iOS host mirrors in Swift.
 */
data class MapOverlayLine(
    val id: String,
    val role: MapOverlayRole,
    val revision: Long = 0L,
    val pointCount: Int = 0,
    /** False when a coordinate is NaN/infinite or the caller already rejected the geometry. */
    val geometryValid: Boolean = true,
) {
    val drawable: Boolean get() = id.isNotBlank() && geometryValid && pointCount >= 2
}

/** One overlay currently attached by the host, in its real insertion order. */
data class MapOverlayRendered(
    val id: String,
    val revision: Long,
    val pointCount: Int,
)

/**
 * Deterministic differential plan for the native overlay host.
 *
 * [ordered] is the complete desired draw order. [added], [changed] and [removed] enumerate only the
 * objects the host has to touch; [orderChanged] is true when recreating/adding those objects would
 * leave the owned overlays in a different relative order, so the host must reconcile the order with
 * object-based MapKit APIs. Unchanged overlays are never recreated for a GPS tick.
 */
data class MapOverlayPlan(
    val ordered: List<MapOverlayLine>,
    val added: List<String>,
    val changed: List<String>,
    val removed: List<String>,
    val orderChanged: Boolean,
) {
    val mutationCount: Int
        get() = added.size + changed.size + removed.size + if (orderChanged) 1 else 0

    val ids: List<String> get() = ordered.map { it.id }
}

/**
 * Snapshot normalization + overlay reconciliation shared by both map renderers.
 *
 * Rules (the Swift host mirrors them one-to-one):
 * 1. A blank id, an invalid coordinate or fewer than two points is not a drawable overlay.
 * 2. Duplicate ids collapse to the highest revision; on an equal revision the later snapshot
 *    entry wins. This makes a malformed snapshot deterministic instead of order-dependent.
 * 3. At most one active route (`route-main-*`) survives; the highest revision wins, then the
 *    later entry. A single route is a product invariant, not a renderer accident.
 * 4. The remaining lines sort by [MapOverlayRole.rank] and keep their relative snapshot order
 *    inside a role. No index is ever exchanged across the whole map; the host only orders its
 *    own objects against each other.
 */
object MapOverlayPlanner {
    fun roleOf(id: String): MapOverlayRole = when {
        id.startsWith("casing:route-main-") -> MapOverlayRole.ACTIVE_ROUTE_CASING
        id == "casing:route-done" -> MapOverlayRole.DRIVEN_CASING
        id == "casing:preview-highlight" -> MapOverlayRole.MANEUVER_CASING
        id.startsWith("casing:traffic-") -> MapOverlayRole.TRAFFIC_CASING
        id.startsWith("casing:") -> MapOverlayRole.BASE_CASING
        id.startsWith("route-main-") -> MapOverlayRole.ACTIVE_ROUTE
        id == "preview-highlight" -> MapOverlayRole.MANEUVER
        id.startsWith("traffic-") -> MapOverlayRole.TRAFFIC
        id == "route-done" -> MapOverlayRole.DRIVEN
        id.startsWith("alt-") || id == "faster-offer" -> MapOverlayRole.ALTERNATIVE
        id == "measure-line" -> MapOverlayRole.MEASURE
        else -> MapOverlayRole.BASE
    }

    fun casingId(id: String): String = "casing:$id"

    /** Snapshot order normalized to roles and stable identities. Invalid lines are gone. */
    fun normalize(items: List<MapOverlayLine>): List<MapOverlayLine> {
        // Highest revision, then the later entry. Store the source index so the final sort is stable.
        val chosen = LinkedHashMap<String, Pair<Int, MapOverlayLine>>()
        items.forEachIndexed { index, line ->
            if (!line.drawable) return@forEachIndexed
            val previous = chosen[line.id]
            if (previous == null || line.revision > previous.second.revision ||
                (line.revision == previous.second.revision && index >= previous.first)
            ) {
                chosen[line.id] = index to line
            }
        }

        // Exactly one active route survives. A duplicated active line must never stack two blues.
        val active = chosen.values.filter { it.second.role == MapOverlayRole.ACTIVE_ROUTE }
        val keepActive = if (active.size <= 1) null else {
            active.sortedWith(
                compareByDescending<Pair<Int, MapOverlayLine>> { it.second.revision }
                    .thenByDescending { it.first }
            ).first()
        }

        return chosen.values
            .asSequence()
            .filter { keepActive == null || it.second.role != MapOverlayRole.ACTIVE_ROUTE || it.first == keepActive.first }
            .sortedWith(
                compareBy<Pair<Int, MapOverlayLine>> { it.second.role.rank }
                    .thenBy { it.first }
            )
            .map { it.second }
            .toList()
    }

    /**
     * Diff [incoming] against the objects the host currently owns. [rendered] is in the host's
     * actual insertion order.
     */
    fun plan(rendered: List<MapOverlayRendered>, incoming: List<MapOverlayLine>): MapOverlayPlan {
        val ordered = normalize(incoming)
        val desired = ordered.map { it.id }.toSet()
        val renderedById = LinkedHashMap<String, MapOverlayRendered>()
        rendered.forEach { renderedById[it.id] = it }

        val added = ordered.filter { it.id !in renderedById }.map { it.id }
        val changed = ordered.filter { line ->
            val old = renderedById[line.id]
            old != null && (old.revision != line.revision || old.pointCount != line.pointCount)
        }.map { it.id }
        val removed = rendered.map { it.id }.filter { it !in desired }

        // The native host now replaces a changed object in its old slot and inserts an added one
        // directly above its desired predecessor. Simulate that real result; only an addition with
        // no existing predecessor (it has to be appended on top) or genuinely crossed kept rows
        // requires an order reconciliation.
        val predicted = rendered.map { it.id }.filter { it in desired }.toMutableList()
        val orderedIds = ordered.map { it.id }
        for (id in orderedIds) {
            if (id !in added) continue
            val position = orderedIds.indexOf(id)
            val predecessor = orderedIds.getOrNull(position - 1)
            if (predecessor != null && predecessor in predicted) {
                predicted.add(predicted.indexOf(predecessor) + 1, id)
            } else {
                // addOverlay(level:) appends at the top when there is no valid anchor.
                predicted.add(0, id)
            }
        }
        return MapOverlayPlan(
            ordered = ordered,
            added = added,
            changed = changed,
            removed = removed,
            orderChanged = predicted != orderedIds,
        )
    }

    /**
     * True when every owned overlay is in the invariant order. Used by native hosts and tests;
     * it never looks at foreign overlays.
     */
    fun hasValidOrder(lines: List<MapOverlayLine>): Boolean {
        val usable = lines.filter { it.drawable }
        if (usable.map { it.id }.toSet().size != usable.size) return false
        if (usable.count { it.role == MapOverlayRole.ACTIVE_ROUTE } > 1) return false
        for (i in 1 until usable.size) {
            if (usable[i - 1].role.rank > usable[i].role.rank) return false
        }
        val active = usable.indexOfFirst { it.role == MapOverlayRole.ACTIVE_ROUTE }
        if (active >= 0) {
            if (usable.subList(0, active).any { it.role.rank > MapOverlayRole.ACTIVE_ROUTE.rank }) return false
            if (usable.subList(active + 1, usable.size).any { it.role.rank < MapOverlayRole.ACTIVE_ROUTE.rank }) return false
        }
        return true
    }
}
