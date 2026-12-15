package app.kite.core

/**
 * A2 (KITE_NEON_MUSE_V2): the editable proposal model behind the natural-language chips.
 *
 * A validated [TripAssistantResult] is only a proposal. This file turns it into resolved,
 * user-editable state — Home/Work resolved locally from saved places, text places resolved
 * through real provider candidates supplied by the caller — and makes confirmation the single,
 * explicit path that produces a planner application. Before confirmation nothing touches the
 * active trip or planner; [TripAssistantProposal.applyRequest] returns null until confirmed.
 */

/** One editable chip in the proposal UI. */
enum class TripAssistantChipKind { ORIGIN, DESTINATION, VIA, MODE, SCHEDULE, AVOID, CATEGORY, UNRESOLVED }

data class TripAssistantChip(val kind: TripAssistantChipKind, val label: String)

/** The outcome of resolving one symbolic/textual place reference against local + provider data. */
sealed interface TripAssistantPlaceResolution {
    /** A concrete place (saved Home/Work, or the single/best provider candidate). */
    data class Resolved(val place: Place) : TripAssistantPlaceResolution

    /** Several provider candidates: the UI must let the user pick before applying. */
    data class NeedsChoice(val choices: List<Place>) : TripAssistantPlaceResolution

    /** Home/Work was referenced but is not set locally — prompt, never invent coordinates. */
    data class MissingSymbol(val symbol: SymbolicPlace) : TripAssistantPlaceResolution

    /** Text reference with no provider candidate at all. */
    data class NotFound(val text: String) : TripAssistantPlaceResolution

    /** "Current location" — deliberately not a Place; the planner's origin stays implicit. */
    data object CurrentLocation : TripAssistantPlaceResolution
}

object TripAssistantPlaceResolutionPolicy {

    fun resolve(
        text: String?,
        symbol: SymbolicPlace?,
        home: Place?,
        work: Place?,
        candidates: List<Place>,
    ): TripAssistantPlaceResolution? {
        if (symbol != null) {
            return when (symbol) {
                SymbolicPlace.HOME -> home?.let { TripAssistantPlaceResolution.Resolved(it) }
                    ?: TripAssistantPlaceResolution.MissingSymbol(SymbolicPlace.HOME)
                SymbolicPlace.WORK -> work?.let { TripAssistantPlaceResolution.Resolved(it) }
                    ?: TripAssistantPlaceResolution.MissingSymbol(SymbolicPlace.WORK)
                SymbolicPlace.CURRENT_LOCATION -> TripAssistantPlaceResolution.CurrentLocation
            }
        }
        val query = text?.trim().orEmpty()
        if (query.isEmpty()) return null
        if (candidates.isEmpty()) return TripAssistantPlaceResolution.NotFound(query)
        if (candidates.size == 1) return TripAssistantPlaceResolution.Resolved(candidates.single())
        // An exact folded-name match wins outright; otherwise the user disambiguates.
        val exact = candidates.filter { SearchText.same(it.name, query) }
        if (exact.size == 1) return TripAssistantPlaceResolution.Resolved(exact.single())
        return TripAssistantPlaceResolution.NeedsChoice(candidates.take(5))
    }
}

/** A fully user-confirmed planner application. Produced only after explicit confirmation. */
data class TripAssistantApplyRequest(
    val destination: Place,
    val origin: Place?,
    val via: List<Place>,
    val mode: TripAssistantMode?,
    val scheduleKind: TripScheduleKind,
    val scheduleAtMillis: Long?,
    val options: RouteOptions,
    val avoidHighways: Boolean,
    val avoidTolls: Boolean,
    val avoidFerries: Boolean,
) {
    fun toTripSchedule(timeZoneId: String): TripSchedule = when (scheduleKind) {
        TripScheduleKind.LEAVE_NOW -> TripSchedule.leaveNow(timeZoneId)
        TripScheduleKind.DEPART_AT -> TripSchedule.departAt(
            scheduleAtMillis ?: error("DEPART_AT without an instant"), timeZoneId,
        )
        TripScheduleKind.ARRIVE_BY -> TripSchedule.arriveBy(
            scheduleAtMillis ?: error("ARRIVE_BY without an instant"), timeZoneId,
        )
    }
}

/**
 * Resolved, editable proposal state. [confirmed] flips only via [confirm]; [applyRequest] is
 * null before that, which is the mechanical guarantee that proposing never disturbs the
 * planner or an active trip.
 */
class TripAssistantProposal(
    val result: TripAssistantResult,
    val destination: TripAssistantPlaceResolution?,
    val origin: TripAssistantPlaceResolution?,
    val viaPlaces: List<Place>,
    private val planOverride: TripAssistantPlan? = null,
) {
    var confirmed: Boolean = false
        private set

    /** The plan as currently edited by chip taps; starts as the validated result's plan. */
    val plan: TripAssistantPlan? get() = planOverride ?: result.plan

    /** A2 polish: a copy with an edited plan (editing always requires re-confirmation). */
    fun edited(transform: (TripAssistantPlan) -> TripAssistantPlan): TripAssistantProposal {
        val current = plan ?: return this
        val updated = transform(current)
        return TripAssistantProposal(
            result = result.copy(plan = updated),
            destination = destination,
            origin = origin,
            viaPlaces = viaPlaces,
            planOverride = updated,
        )
    }

    /** Mode chip tap: DRIVE → BIKE → WALK → TRANSIT → DRIVE (unset starts at DRIVE). */
    fun cycleMode(): TripAssistantProposal = edited { p ->
        p.copy(mode = when (p.mode) {
            null, TripAssistantMode.TRANSIT -> TripAssistantMode.DRIVE
            TripAssistantMode.DRIVE -> TripAssistantMode.BIKE
            TripAssistantMode.BIKE -> TripAssistantMode.WALK
            TripAssistantMode.WALK -> TripAssistantMode.TRANSIT
        })
    }

    /** Avoidance chip tap toggles that avoidance off (the chip only exists while on). */
    fun clearAvoidance(label: String): TripAssistantProposal = edited { p ->
        when (label) {
            "tolls" -> p.copy(avoidTolls = false)
            "highways" -> p.copy(avoidHighways = false)
            "ferries" -> p.copy(avoidFerries = false)
            else -> p
        }
    }

    /** Via chip tap removes that via point (text reference and/or resolved place). */
    fun removeVia(label: String): TripAssistantProposal {
        val current = plan ?: return this
        val copy = TripAssistantProposal(
            result = result,
            destination = destination,
            origin = origin,
            viaPlaces = viaPlaces.filter { it.name != label },
            planOverride = current.copy(viaTexts = current.viaTexts.filter { it != label }),
        )
        return copy
    }

    /**
     * Schedule chip tap cycles LEAVE_NOW → DEPART_AT → ARRIVE_BY → LEAVE_NOW (clearing the
     * instant), preserving the instant when one exists; without an instant it simply clears.
     */
    fun cycleSchedule(): TripAssistantProposal = edited { p ->
        val millis = p.scheduleAtMillis
        when {
            millis == null -> p.copy(scheduleKind = TripScheduleKind.LEAVE_NOW, scheduleAtMillis = null)
            p.scheduleKind == TripScheduleKind.LEAVE_NOW ->
                p.copy(scheduleKind = TripScheduleKind.DEPART_AT)
            p.scheduleKind == TripScheduleKind.DEPART_AT ->
                p.copy(scheduleKind = TripScheduleKind.ARRIVE_BY)
            else -> p.copy(scheduleKind = TripScheduleKind.LEAVE_NOW, scheduleAtMillis = null)
        }
    }

    /** Honest provenance: rules/template answers are never labeled an active AI model. */
    val provenanceLabel: String get() = result.provenanceLabel

    val destinationPlace: Place?
        get() = (destination as? TripAssistantPlaceResolution.Resolved)?.place

    val originPlace: Place?
        get() = (origin as? TripAssistantPlaceResolution.Resolved)?.place

    val destinationChoices: List<Place>
        get() = (destination as? TripAssistantPlaceResolution.NeedsChoice)?.choices ?: emptyList()

    val needsDisambiguation: Boolean get() = destinationChoices.isNotEmpty()

    /** The symbolic place the UI should prompt the user to set, if any is missing. */
    val missingSymbol: SymbolicPlace?
        get() = listOfNotNull(
            (destination as? TripAssistantPlaceResolution.MissingSymbol)?.symbol,
            (origin as? TripAssistantPlaceResolution.MissingSymbol)?.symbol,
        ).firstOrNull()

    fun confirm() {
        confirmed = true
    }

    /** After disambiguation the user picks a candidate; that pick also confirms intent to apply. */
    fun withChosenDestination(place: Place): TripAssistantProposal {
        val copy = TripAssistantProposal(
            result = result,
            destination = TripAssistantPlaceResolution.Resolved(place),
            origin = origin,
            viaPlaces = viaPlaces,
            planOverride = planOverride,
        )
        copy.confirmed = confirmed
        return copy
    }

    /** The editable chips, derived purely from the plan + resolutions (labels are display text). */
    fun chips(): List<TripAssistantChip> = buildList {
        val p = plan ?: return@buildList
        p.originSymbol?.let { add(TripAssistantChip(TripAssistantChipKind.ORIGIN, it.key)) }
        p.originText?.let { add(TripAssistantChip(TripAssistantChipKind.ORIGIN, it)) }
        val resolvedName = (destination as? TripAssistantPlaceResolution.Resolved)?.place?.name
        if (resolvedName != null) {
            add(TripAssistantChip(TripAssistantChipKind.DESTINATION, resolvedName))
        } else if (p.destinationSymbol != null) {
            add(TripAssistantChip(TripAssistantChipKind.DESTINATION, p.destinationSymbol.key))
        } else if (p.destinationText != null) {
            add(TripAssistantChip(TripAssistantChipKind.DESTINATION, p.destinationText))
        }
        p.viaTexts.forEach { add(TripAssistantChip(TripAssistantChipKind.VIA, it)) }
        viaPlaces.forEach { add(TripAssistantChip(TripAssistantChipKind.VIA, it.name)) }
        p.mode?.let { add(TripAssistantChip(TripAssistantChipKind.MODE, it.key)) }
        when (p.scheduleKind) {
            TripScheduleKind.LEAVE_NOW ->
                add(TripAssistantChip(TripAssistantChipKind.SCHEDULE, "leave_now"))
            TripScheduleKind.DEPART_AT ->
                add(TripAssistantChip(TripAssistantChipKind.SCHEDULE, "depart_at:${p.scheduleAtMillis ?: ""}"))
            TripScheduleKind.ARRIVE_BY ->
                add(TripAssistantChip(TripAssistantChipKind.SCHEDULE, "arrive_by:${p.scheduleAtMillis ?: ""}"))
        }
        if (p.avoidTolls) add(TripAssistantChip(TripAssistantChipKind.AVOID, "tolls"))
        if (p.avoidHighways) add(TripAssistantChip(TripAssistantChipKind.AVOID, "highways"))
        if (p.avoidFerries) add(TripAssistantChip(TripAssistantChipKind.AVOID, "ferries"))
        p.category?.let { add(TripAssistantChip(TripAssistantChipKind.CATEGORY, it.name)) }
        p.unresolvedTerms.forEach { add(TripAssistantChip(TripAssistantChipKind.UNRESOLVED, it)) }
    }

    /**
     * The confirmed planner application, or null while unconfirmed/unresolved. This is the
     * only bridge from proposal to planner mutation, and it stays inert until [confirm].
     */
    fun applyRequest(): TripAssistantApplyRequest? {
        if (!confirmed) return null
        val p = plan ?: return null
        val dest = destinationPlace ?: return null
        return TripAssistantApplyRequest(
            destination = dest,
            origin = originPlace,
            via = viaPlaces,
            mode = p.mode,
            scheduleKind = p.scheduleKind,
            scheduleAtMillis = p.scheduleAtMillis,
            options = p.toRouteOptions(),
            avoidHighways = p.avoidHighways,
            avoidTolls = p.avoidTolls,
            avoidFerries = p.avoidFerries,
        )
    }
}

object TripAssistantProposals {

    /**
     * Builds resolved proposal state from a validated result. Provider candidates are supplied
     * by the caller (real searches already performed); Home/Work come only from local saved
     * places. Nothing here invents a coordinate.
     */
    fun build(
        result: TripAssistantResult,
        home: Place?,
        work: Place?,
        destinationCandidates: List<Place> = emptyList(),
        originCandidates: List<Place> = emptyList(),
        viaPlaces: List<Place> = emptyList(),
    ): TripAssistantProposal {
        val plan = result.plan
        val destination = plan?.let {
            TripAssistantPlaceResolutionPolicy.resolve(
                text = it.destinationText,
                symbol = it.destinationSymbol,
                home = home,
                work = work,
                candidates = destinationCandidates,
            )
        }
        val origin = plan?.let {
            TripAssistantPlaceResolutionPolicy.resolve(
                text = it.originText,
                symbol = it.originSymbol,
                home = home,
                work = work,
                candidates = originCandidates,
            )
        }
        return TripAssistantProposal(result, destination, origin, viaPlaces)
    }
}

// --------------------------------------------------------------------------- explain

/** A code-computed explanation pinned to the route revision it was computed from. */
data class RouteExplanationSnapshot(
    val revision: Long,
    val text: String,
    val provenance: String,
)

object TripAssistantExplain {

    /** Geometry-free facts a model may see: indexes, durations, distances, deltas, toll evidence. */
    fun facts(rows: List<RouteComparisonRow>, selectedId: String): List<TripAssistantRouteFact> =
        rows.map { row ->
            TripAssistantRouteFact(
                routeIndex = row.index,
                durationSeconds = row.durationSeconds,
                distanceMeters = row.distanceMeters,
                deltaSeconds = row.deltaSeconds,
                deltaMeters = row.deltaMeters,
                tollEvidence = row.tollEvidence,
            )
        }

    /**
     * The deterministic explanation for exactly these rows at exactly this revision. Callers
     * recompute whenever selection or route revision changes; a snapshot whose revision no
     * longer matches must not be shown as current.
     */
    fun snapshot(
        rows: List<RouteComparisonRow>,
        selectedId: String,
        revision: Long,
        language: String?,
        provenance: String,
    ): RouteExplanationSnapshot = RouteExplanationSnapshot(
        revision = revision,
        text = TripAssistantExplanation.summarize(rows, selectedId, language ?: "en"),
        provenance = provenance,
    )
}

// --------------------------------------------------------------------------- along route

/** One along-route candidate with its honest detour verdict against the user's limit. */
data class AlongRouteCandidateView(
    val place: Place,
    val aheadMeters: Double,
    val detour: DetourEstimate,
) {
    fun constraint(maxDetourSeconds: Int?): AlongRouteConstraint =
        TripAssistantRules.evaluateConstraint(detour, maxDetourSeconds)
}

object TripAssistantAlongRoute {

    /**
     * Prepares candidates from a search-ahead list + per-place detour estimates. A missing
     * estimate stays UNKNOWN (straight-line hint with no seconds), never a routed claim.
     */
    fun prepare(
        found: List<Pair<Place, Double>>,
        detours: Map<String, DetourEstimate>,
    ): List<AlongRouteCandidateView> = found.map { (place, ahead) ->
        AlongRouteCandidateView(
            place = place,
            aheadMeters = ahead,
            detour = detours[place.id] ?: AlongRouteDetour.straightLineHint(0.0),
        )
    }

    /**
     * Limit filtering: routed over-limit candidates drop out; routed within-limit come first;
     * UNKNOWN candidates stay visible after them, labeled unknown by the UI — never silently
     * presented as within limit.
     */
    fun withinLimit(
        views: List<AlongRouteCandidateView>,
        maxDetourSeconds: Int?,
    ): List<AlongRouteCandidateView> {
        if (maxDetourSeconds == null) return views
        val (within, unknown) = views.partition {
            it.constraint(maxDetourSeconds) == AlongRouteConstraint.WITHIN_LIMIT
        }
        return within + unknown.filter {
            it.constraint(maxDetourSeconds) == AlongRouteConstraint.UNKNOWN
        }
    }
}
