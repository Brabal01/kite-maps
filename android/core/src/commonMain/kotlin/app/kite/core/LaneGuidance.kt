package app.kite.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A nearer provider lane point on a straight-through approach, before the next spoken turn.
 *
 * [laneIndex] and [lanePointMeters] come from the provider's own straight maneuver/`lanesAt`; the
 * lanes are kept in provider left-to-right order. [thenManeuver] is the next spoken instruction, so
 * the banner can show "Continue straight" now and the real turn in its "Then" row.
 */
data class LaneAdvice(
    val first: Int,
    val last: Int,
    val total: Int,
    val count: Int,
)

data class LaneAhead(
    val laneIndex: Int,
    val lanePointMeters: Double,
    val distanceMeters: Double,
    val lanes: List<Lane>,
    val thenManeuver: Maneuver?,
    val thenGapMeters: Double?,
    /** The provider maneuver's OWN movement at this lane point (straight, fork right, …).
     *  Never guessed from lane count or a later turn: it is the type of the step that carries
     *  these lanes, so a fork keeps its fork-ness end to end. */
    val movement: ManeuverType = ManeuverType.STRAIGHT,
    /** True when the lane point is the next spoken maneuver's own junction (its laneIndex is
     *  the next step, or the point sits within the same-junction gap of it): one combined
     *  presentation, no second distance header. */
    val sameJunction: Boolean = false,
)

/**
 * One nearer split actually ahead of the vehicle: a lane point whose junction is NOT the next
 * spoken turn (or is that same junction), with the route's real movement there and the lanes in
 * travel order. Produced from provider evidence ([LaneGuidance.resolve]) or verified mapped
 * `turn:lanes` ([TurnLaneGuide.Crossing]) — never from road width or lane count.
 */
data class LaneSplit(
    val meters: Double,
    val lanes: List<Lane>,
    val movement: ManeuverType,
    val sameJunctionAsNext: Boolean = false,
    val mapped: Boolean = false,
) {
    /** Stable identity for one split on one route: position bucket + movement + lane evidence. */
    val key: String get() = "${(meters / 10.0).toInt()}:$movement:" +
        lanes.joinToString("|") { it.indications.joinToString("+") }
}

/** What may be cued at a split: a lane-subset [advice], or direction-only fork/keep guidance. */
data class SplitCue(
    val advice: LaneAdvice?,
    val directionOnlyMovement: ManeuverType?,
)

/**
 * Chooses the provider lane point for a straight-ahead approach. It never invents lanes: the
 * maneuver must carry its own [Maneuver.usableLanes], and the point must be ahead of the vehicle and
 * strictly before the next spoken maneuver. A regular turn, roundabout or walking route returns
 * null, leaving the standard banner untouched.
 */
object LaneGuidance {
    const val LIVE_LEAD = 350.0

    /** Maneuver types that can carry the lanes of a nearer split (movement preserved). */
    private val LANE_POINT_TYPES = setOf(
        ManeuverType.STRAIGHT,
        ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT,
        ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT,
        ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT,
        ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
    )

    fun display(step: Maneuver?, distance: Double?, mode: TravelMode, preview: Boolean): List<Lane>? {
        if (mode != TravelMode.DRIVE || step == null) return null
        if (!preview && (distance == null || distance !in 0.0..LIVE_LEAD)) return null
        return LaneGuide.strip(step)
    }

    const val MAX_AHEAD_METERS = 1_500.0

    /** Do not flash a lane state for a point already under the bumper. */
    const val MIN_DISTANCE_METERS = 8.0

    /** A lane point and the next spoken turn at the same spot are one instruction, not two cards. */
    const val MIN_GAP_TO_TURN_METERS = 15.0

    /** Keep a following turn in "Then" only while it is useful context, not an entire motorway leg. */
    const val MAX_THEN_METERS = 1_500.0

    fun resolve(
        maneuvers: List<Maneuver>,
        traveledMeters: Double,
        nextSpokenIndex: Int?,
        mode: TravelMode,
        maxAheadMeters: Double = MAX_AHEAD_METERS,
    ): LaneAhead? {
        if (mode != TravelMode.DRIVE) return null
        val nextIndex = nextSpokenIndex?.takeIf { it in maneuvers.indices } ?: return null
        val nextSpoken = maneuvers[nextIndex]

        var bestIndex = -1
        var bestPoint = Double.MAX_VALUE
        for (i in maneuvers.indices) {
            val m = maneuvers[i]
            // A nearer lane point can belong to a straight-through step OR to the route's own
            // fork/keep/ramp/slight movement at a split. The movement is preserved, never
            // flattened to STRAIGHT: "keep right at the fork" must survive to the banner.
            if (m.type !in LANE_POINT_TYPES) continue
            val lanes = m.usableLanes
            if (lanes.isEmpty() || lanes.any { it.synthetic }) continue
            val at = m.lanesAt ?: m.alongMeters
            if (!at.isFinite()) continue
            val distance = at - traveledMeters
            if (distance < MIN_DISTANCE_METERS || distance > maxAheadMeters) continue
            // Relevant when it is before the next spoken instruction, when it IS that
            // instruction, or when its lane point sits at that same junction (within the
            // same-junction gap): the last case collapses into one combined presentation.
            val beforeNext = at < nextSpoken.alongMeters - MIN_GAP_TO_TURN_METERS
            val atSameJunction = abs(at - nextSpoken.alongMeters) <= MIN_GAP_TO_TURN_METERS
            if (!beforeNext && i != nextIndex && !atSameJunction) continue
            if (at < bestPoint) {
                bestPoint = at
                bestIndex = i
            }
        }
        if (bestIndex < 0) return null

        val lane = maneuvers[bestIndex]
        val then = nextDirectionalTurn(maneuvers, bestIndex)
            ?.takeIf { it.alongMeters > bestPoint && it.alongMeters - bestPoint <= MAX_THEN_METERS }
        return LaneAhead(
            laneIndex = bestIndex,
            lanePointMeters = bestPoint,
            distanceMeters = max(0.0, bestPoint - traveledMeters),
            lanes = lane.usableLanes,
            thenManeuver = then,
            thenGapMeters = then?.let { max(0.0, it.alongMeters - bestPoint) },
            movement = lane.type,
            sameJunction = bestIndex == nextIndex ||
                abs(bestPoint - nextSpoken.alongMeters) <= MIN_GAP_TO_TURN_METERS,
        )
    }

    /**
     * The provider lanes only when they genuinely distinguish a recommendation. All-valid lanes
     * with no provider-active lane are not a recommendation and return null; lane count alone can
     * never manufacture advice.
     */
    fun advice(lanes: List<Lane>): LaneAdvice? {
        if (lanes.isEmpty() || lanes.any { it.synthetic || !it.known }) return null
        val active = lanes.any { it.active }
        val valid = lanes.indices.filter {
            val lane = lanes[it]
            if (active) lane.active else lane.recommendedDirections?.isNotEmpty() ?: lane.valid
        }
        val first = valid.firstOrNull() ?: return null
        if (!active && valid.size >= lanes.size) return null
        // Contiguity guard: disjoint valid lanes (0 and 2, middle invalid) must NEVER be
        // advised as a range — that would tell the driver to use the invalid lane between
        // them. Honest per-lane arrows still render; only the recommendation is withheld.
        if (valid.zipWithNext().any { (a, b) -> b - a != 1 }) return null
        return LaneAdvice(first = first, last = valid.last(), total = lanes.size, count = valid.size)
    }

    /** Direction tokens that serve [movement], in provider/OSM indication vocabulary. */
    private fun movementTokens(movement: ManeuverType): Set<String> = when (movement) {
        ManeuverType.STRAIGHT -> setOf("straight", "through")
        ManeuverType.FORK_RIGHT, ManeuverType.KEEP_RIGHT, ManeuverType.RAMP_RIGHT,
        ManeuverType.SLIGHT_RIGHT -> setOf("slight right", "right", "merge right")

        ManeuverType.FORK_LEFT, ManeuverType.KEEP_LEFT, ManeuverType.RAMP_LEFT,
        ManeuverType.SLIGHT_LEFT -> setOf("slight left", "left", "merge left")

        ManeuverType.TURN_RIGHT -> setOf("right", "sharp right")
        ManeuverType.TURN_LEFT -> setOf("left", "sharp left")
        ManeuverType.SHARP_RIGHT -> setOf("sharp right", "right")
        ManeuverType.SHARP_LEFT -> setOf("sharp left", "left")
        else -> setOf("straight", "through")
    }

    /** Provider-ranked lane indices: explicit `active` first, else explicit `recommendedDirections`. */
    private fun rankedIndices(lanes: List<Lane>): List<Int>? {
        val active = lanes.indices.filter { lanes[it].active }
        if (active.isNotEmpty()) return active
        val recommended = lanes.indices.filter { lanes[it].recommendedDirections?.isNotEmpty() == true }
        return recommended.ifEmpty { null }
    }

    private fun contiguous(indices: List<Int>): Boolean =
        indices.zipWithNext().all { (a, b) -> b - a == 1 }

    /**
     * The lanes that genuinely serve the route's movement at a split, as a contiguous advice
     * range — or null when there is no reliable, meaningful recommendation (all lanes serve
     * it = ordinary intersection, disjoint servers, conflicting or unknown/synthetic evidence).
     * Null keeps neutral arrows and omits both the cue text and any voice cue; it never
     * invents a range.
     *
     * Explicit provider flags are respected FIRST: `active`/`recommendedDirections` subsets
     * win when they are contiguous and do not contradict the movement's direction tokens
     * (a ranked lane that cannot serve the movement is a conflict → null, never a guess).
     * Unranked lanes fall back to indication matching, refined by explicit `valid = false`
     * (a lane the provider calls unusable is never advised, whatever its arrows say).
     */
    fun splitAdvice(lanes: List<Lane>, movement: ManeuverType): LaneAdvice? {
        if (lanes.size < 2) return null
        if (lanes.any { it.synthetic || !it.known || it.indications.isEmpty() }) return null
        val tokens = movementTokens(movement)
        fun serves(i: Int) = lanes[i].indications.any { ind -> ind in tokens }

        val ranked = rankedIndices(lanes)
        if (ranked != null) {
            if (ranked.any { i -> !serves(i) }) return null
            if (ranked.size >= lanes.size || !contiguous(ranked)) return null
            return LaneAdvice(first = ranked.first(), last = ranked.last(), total = lanes.size, count = ranked.size)
        }

        val serving = lanes.indices.filter { serves(it) && lanes[it].valid }
        if (serving.isEmpty() || serving.size >= lanes.size) return null
        if (!contiguous(serving)) return null
        return LaneAdvice(first = serving.first(), last = serving.last(), total = lanes.size, count = serving.size)
    }

    /** True when provider-ranked lanes contradict the movement (evidence conflict → silent). */
    private fun hasProviderConflict(lanes: List<Lane>, movement: ManeuverType): Boolean {
        val ranked = rankedIndices(lanes) ?: return false
        val tokens = movementTokens(movement)
        return ranked.any { i -> lanes[i].indications.none { ind -> ind in tokens } }
    }

    /** Direction-only guidance exists only for verified fork/keep movements. */
    private fun isForkOrKeep(movement: ManeuverType): Boolean = movement == ManeuverType.FORK_LEFT ||
        movement == ManeuverType.FORK_RIGHT || movement == ManeuverType.KEEP_LEFT ||
        movement == ManeuverType.KEEP_RIGHT

    /** "Keep right at the fork" without naming lanes — used when no lane subset is distinguished. */
    fun directionOnlySplitText(movement: ManeuverType, czech: Boolean): String? = when (movement) {
        ManeuverType.FORK_RIGHT -> if (czech) "Držte se vpravo na rozvětvení" else "Keep right at the fork"
        ManeuverType.FORK_LEFT -> if (czech) "Držte se vlevo na rozvětvení" else "Keep left at the fork"
        ManeuverType.KEEP_RIGHT -> if (czech) "Držte se vpravo" else "Keep right"
        ManeuverType.KEEP_LEFT -> if (czech) "Držte se vlevo" else "Keep left"
        else -> null
    }

    /**
     * What, if anything, may be cued at a split: a lane-subset [advice], or direction-only
     * guidance for a verified fork/keep with no distinguished subset. Conflicting provider
     * evidence and absent/unknown data yield null (silent, neutral arrows).
     */
    fun splitCue(lanes: List<Lane>, movement: ManeuverType): SplitCue? {
        if (lanes.size < 2) return null
        if (lanes.any { it.synthetic || !it.known || it.indications.isEmpty() }) return null
        splitAdvice(lanes, movement)?.let { return SplitCue(advice = it, directionOnlyMovement = null) }
        if (hasProviderConflict(lanes, movement)) return null
        if (isForkOrKeep(movement)) return SplitCue(advice = null, directionOnlyMovement = movement)
        return null
    }

    /** Czech spoken metric distance: "250 metrů", "1 kilometr", "1,2 kilometru", "5 kilometrů". */
    fun spokenDistanceCz(meters: Double): String {
        val m = meters.coerceAtLeast(0.0)
        if (m < 950) {
            val rounded = (m / 50.0).roundToInt() * 50
            return when {
                rounded == 1 -> "1 metr"
                rounded in 2..4 -> "$rounded metry"
                else -> "$rounded metrů"
            }
        }
        val km = m / 1000.0
        if (km < 1.05) return "1 kilometr"
        val formatted = fmt("%.1f", km).replace('.', ',').removeSuffix(",0")
        val whole = formatted.toDoubleOrNull()
        val word = when {
            whole != null && whole % 1.0 == 0.0 && whole.toInt() in 2..4 -> "kilometry"
            whole != null && whole % 1.0 == 0.0 -> "kilometrů"
            else -> "kilometru"
        }
        return "$formatted $word"
    }

    /**
     * Full localized spoken split phrase. English reuses the caller's units-aware formatted
     * distance (`englishDistance`, e.g. Fmt.spokenDistance); Czech computes its metric form
     * here so a cs-CZ voice never hears English units: "In 250 meters, use 2 left lanes" /
     * "Za 250 metrů, použijte 2 levé pruhy". Null when there is no honest cue.
     */
    fun splitSpokenText(
        lanes: List<Lane>,
        movement: ManeuverType,
        distanceMeters: Double,
        czech: Boolean,
        englishDistance: String,
    ): String? {
        val cue = splitCue(lanes, movement) ?: return null
        val text = cue.advice?.let { splitText(it, movement, czech) }
            ?: cue.directionOnlyMovement?.let { directionOnlySplitText(it, czech) }
            ?: return null
        fun lowercasedFirstText(s: String): String = s.replaceFirstChar { it.lowercase() }
        return if (czech) "Za ${spokenDistanceCz(distanceMeters)}, ${lowercasedFirstText(text)}"
        else "In $englishDistance, ${lowercasedFirstText(text)}"
    }

    /** Provider evidence beats mapped unless the mapped split is clearly nearer (15m slack). */
    fun chooseSplit(native: LaneSplit?, mapped: LaneSplit?): LaneSplit? =
        if (native != null && (mapped == null || native.meters <= mapped.meters + 15.0)) native else mapped

    /**
     * Short actionable split instruction for [advice] at a junction where the route moves
     * [movement]. Lane choice is never phrased as a turn: straight-through splits say which
     * lanes to use; forks/ramps say to keep to that side. Direction-only guidance is used
     * when the movement's side is verified; without a reliable [advice] there is no cue.
     */
    fun splitText(advice: LaneAdvice?, movement: ManeuverType, czech: Boolean): String? {
        if (advice == null) return null
        fun edgeText(right: Boolean): String? = when {
            right && advice.last != advice.total - 1 -> null
            !right && advice.first != 0 -> null
            movement == ManeuverType.FORK_RIGHT || movement == ManeuverType.FORK_LEFT ->
                if (czech) (if (right) "Držte se vpravo na rozvětvení" else "Držte se vlevo na rozvětvení")
                else (if (right) "Keep right at the fork" else "Keep left at the fork")
            movement == ManeuverType.KEEP_RIGHT || movement == ManeuverType.SLIGHT_RIGHT -> if (czech) "Držte se vpravo" else "Keep right"
            movement == ManeuverType.KEEP_LEFT || movement == ManeuverType.SLIGHT_LEFT -> if (czech) "Držte se vlevo" else "Keep left"
            else -> useLaneText(advice, czech)
        }
        return when (movement) {
            ManeuverType.FORK_RIGHT, ManeuverType.KEEP_RIGHT, ManeuverType.SLIGHT_RIGHT ->
                edgeText(right = true) ?: useLaneText(advice, czech)
            ManeuverType.FORK_LEFT, ManeuverType.KEEP_LEFT, ManeuverType.SLIGHT_LEFT ->
                edgeText(right = false) ?: useLaneText(advice, czech)
            else -> useLaneText(advice, czech)
        }
    }

    /**
     * The compact strip shown directly under the current maneuver: provider arrows only, in the
     * same distance window used by the HUD. Advice is not part of this visibility decision.
     */
    fun hudStrip(m: Maneuver?, distanceMeters: Double?, mode: TravelMode): List<Lane>? =
        if (mode != TravelMode.DRIVE || m == null || distanceMeters == null ||
            distanceMeters < 0.0 || distanceMeters >= MAX_AHEAD_METERS
        ) {
            null
        } else LaneGuide.strip(m)

    /** The short English lane phrase used by the existing voice guidance. */
    fun adviceEnglish(advice: LaneAdvice): String {
        val many = if (advice.count > 1) "${advice.count} lanes" else "lane"
        return when {
            advice.first == 0 -> "Left $many"
            advice.last == advice.total - 1 -> "Right $many"
            advice.count == 1 && advice.total > 3 -> "Lane ${advice.first + 1} from left"
            else -> if (advice.count > 1) "Middle lanes" else "Middle lane"
        }
    }

    /**
     * Localized "Use left/right/middle lane(s)". The caller supplies only a [LaneAdvice] derived
     * from provider lanes, so lane counts or a roundabout icon alone can never create this copy.
     */
    fun useLaneText(advice: LaneAdvice?, czech: Boolean): String? {
        if (advice == null) return null
        fun czechPlural(count: Int, one: String, few: String, many: String): String = when {
            count == 1 -> "Použijte $one pruh"
            count in 2..4 -> "Použijte $count $few pruhy"
            else -> "Použijte $count $many pruhů"
        }
        if (advice.first == 0) {
            return if (czech) czechPlural(advice.count, "levý", "levé", "levých")
            else if (advice.count == 1) "Use left lane" else "Use ${advice.count} left lanes"
        }
        if (advice.last == advice.total - 1) {
            return if (czech) czechPlural(advice.count, "pravý", "pravé", "pravých")
            else if (advice.count == 1) "Use right lane" else "Use ${advice.count} right lanes"
        }
        if (advice.count == 1 && advice.total > 3) {
            return if (czech) "Použijte ${advice.first + 1}. pruh zleva"
            else "Use lane ${advice.first + 1} from left"
        }
        return if (czech) czechPlural(advice.count, "střední", "střední", "středních")
        else if (advice.count == 1) "Use middle lane" else "Use ${advice.count} middle lanes"
    }

    /** The next actual turn after the lane point; another straight is not a "Then" instruction. */
    private fun nextDirectionalTurn(maneuvers: List<Maneuver>, laneIndex: Int): Maneuver? {
        for (j in laneIndex + 1 until maneuvers.size) {
            val m = maneuvers[j]
            if (m.silent) continue
            if (m.type == ManeuverType.STRAIGHT || m.type == ManeuverType.DEPART ||
                m.type == ManeuverType.ARRIVE
            ) continue
            return m
        }
        return null
    }
}

/**
 * Which lanes to use for a step, and the words for them. Only the maneuver's own provider lanes
 * are used: a textual hint, a roundabout lane count or a renderer's synthesized step cannot
 * produce a lane recommendation on its own.
 */
object LaneGuide {
    /**
     * The visible arrow strip. Structure is enough: ≥2 provider arrows on this maneuver's own
     * approach. A preferred-lane recommendation is optional and never required to draw honest
     * ordered arrows. Synthetic merge geometry and textual hints are never lanes.
     */
    fun strip(m: Maneuver): List<Lane>? {
        val lanes = m.usableLanes
        if (lanes.size <= 1 || lanes.any { it.synthetic }) return null
        if (lanes.count { it.indications.isNotEmpty() } < 2) return null
        return lanes
    }

    /** Advice-bearing view kept for callers that need the spoken/visual recommendation. */
    fun lanes(m: Maneuver): Pair<List<Lane>, String>? {
        if (m.usableLanes.size <= 1) return null
        return named(m.usableLanes)
    }

    /** The lanes with the short English phrase for the good ones, by the edge they touch. */
    fun named(lanes: List<Lane>): Pair<List<Lane>, String>? {
        val advice = LaneGuidance.advice(lanes) ?: return null
        return lanes to LaneGuidance.adviceEnglish(advice)
    }
}

/** Result of one [LaneSplitTracker] tick: what to show, and whether to speak it (once). */
data class LaneSplitUpdate(val shown: LaneSplit?, val speak: Boolean)

/**
 * Pure lane-split presentation/voice state machine, fed once per accepted fix by Navigator.
 *
 * Stability rules:
 *  - A split appears inside a speed-aware approach window and stays until it is passed
 *    (travelled > split + [LaneGuidance.MIN_DISTANCE_METERS]), the route generation changes
 *    (reroute), or GPS evidence becomes unreliable (!reliable clears the cue immediately).
 *  - While stopped (< 0.5 m/s) the shown split is FROZEN: GPS jitter at standstill must not
 *    flash or swap between two splits. It still retires on passage/unreliable evidence.
 *  - Two consecutive splits retire/appear in travel order without skipping the second.
 *
 * Voice (at most one cue per split per route generation): only a meaningful split
 * ([LaneGuidance.splitAdvice] non-null — never an ordinary all-valid intersection), only
 * when the caller says voice is eligible (VoiceMode.ALL, not quiet/preview/on-call), only
 * inside a timely speak window, never when an urgent turn is imminent (deferred, not lost,
 * if the split is still ahead when the turn passes), and never for a same-junction split
 * (the turn instruction itself speaks for that junction). Duplicates are suppressed by the
 * split's stable key; the spoken set survives GPS loss within a generation but resets on
 * reroute.
 */
class LaneSplitTracker {
    private var generation: Long = Long.MIN_VALUE
    private var active: LaneSplit? = null
    private val spokenKeys = mutableSetOf<String>()

    fun approachWindowMeters(speedMps: Double): Double =
        (speedMps.coerceAtLeast(0.0) * 8.0).coerceIn(150.0, 500.0)

    fun speakWindowMeters(speedMps: Double): Double =
        (speedMps.coerceAtLeast(0.0) * 12.0).coerceIn(200.0, 400.0)

    fun update(
        candidate: LaneSplit?,
        traveledMeters: Double,
        speedMps: Double,
        reliable: Boolean,
        routeGeneration: Long,
        urgentTurnImminent: Boolean,
        voiceEligible: Boolean,
    ): LaneSplitUpdate {
        if (routeGeneration != generation) {
            generation = routeGeneration
            active = null
            spokenKeys.clear()
        }
        if (!reliable) {
            active = null
            return LaneSplitUpdate(shown = null, speak = false)
        }
        val stopped = speedMps < 0.5
        // Retire on passage (with the same-junction-distance tolerance the resolver uses).
        if (active != null && traveledMeters > active!!.meters + LaneGuidance.MIN_DISTANCE_METERS) {
            active = null
        }
        val shown: LaneSplit? = when {
            candidate == null -> if (stopped) active else null
            active == null -> candidate.takeIf {
                it.meters - traveledMeters in LaneGuidance.MIN_DISTANCE_METERS..approachWindowMeters(speedMps)
            }
            candidate.key == active!!.key -> candidate
            stopped -> active
            candidate.meters < active!!.meters && candidate.meters - traveledMeters >= LaneGuidance.MIN_DISTANCE_METERS ->
                candidate
            traveledMeters <= active!!.meters -> active
            else -> candidate.takeIf {
                it.meters - traveledMeters in LaneGuidance.MIN_DISTANCE_METERS..approachWindowMeters(speedMps)
            }
        }
        active = shown
        if (shown == null || !voiceEligible || urgentTurnImminent || shown.sameJunctionAsNext) {
            return LaneSplitUpdate(shown, speak = false)
        }
        if (shown.key in spokenKeys) return LaneSplitUpdate(shown, speak = false)
        val distance = shown.meters - traveledMeters
        val timely = distance >= LaneGuidance.MIN_DISTANCE_METERS && distance <= speakWindowMeters(speedMps)
        if (!timely) return LaneSplitUpdate(shown, speak = false)
        if (LaneGuidance.splitCue(shown.lanes, shown.movement) == null) {
            return LaneSplitUpdate(shown, speak = false)
        }
        spokenKeys.add(shown.key)
        return LaneSplitUpdate(shown, speak = true)
    }
}
