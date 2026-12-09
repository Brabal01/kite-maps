package app.kite.core

/** What a transit source is being asked for; Automatic combines them by capability. */
enum class TransitCapability { PLANNING, STOPS, BOARDS, LIVE_VEHICLES, ENRICHMENT }

/**
 * Stage G: capability-based selection for the English/Czech source row.
 *
 * Automatic inside Czechia uses Oběhy for stops, departure boards, live positions and exact-trip
 * enrichment, while A→B planning always stays with Transitous. Outside Czechia it uses Transitous.
 * Manual choices keep their existing semantics and are never silently migrated.
 */
object TransitSourcePolicy {
    fun providerAt(setting: TransitProvider, point: LatLng?, capability: TransitCapability): TransitProvider =
        when (setting) {
            TransitProvider.TRANSITOUS -> TransitProvider.TRANSITOUS
            TransitProvider.OBEHY ->
                if (capability != TransitCapability.PLANNING && point != null && Geo.inCzechia(point))
                    TransitProvider.OBEHY
                else TransitProvider.TRANSITOUS
            TransitProvider.AUTO ->
                if (capability != TransitCapability.PLANNING && point != null && Geo.inCzechia(point))
                    TransitProvider.OBEHY
                else TransitProvider.TRANSITOUS
        }

    /**
     * Automatic may supplement Oběhy with Transitous for boards/stops when Oběhy has no data.
     * Live vehicles have no Transitous counterpart, so a failed live request must keep the cache
     * and never be replaced by a timetable guess.
     */
    fun fallbackFor(
        setting: TransitProvider,
        point: LatLng?,
        capability: TransitCapability,
        primary: TransitProvider,
    ): TransitProvider? {
        if (setting != TransitProvider.AUTO) return null
        if (primary != TransitProvider.OBEHY) return null
        if (capability != TransitCapability.BOARDS && capability != TransitCapability.STOPS) return null
        return if (point != null && Geo.inCzechia(point)) TransitProvider.TRANSITOUS else null
    }

    /** The provider named by a concrete stop pin wins over the generic setting. */
    fun boardPrimary(setting: TransitProvider, point: LatLng?, placeSource: String?): TransitProvider =
        when (placeSource) {
            TransitProvider.OBEHY.key -> TransitProvider.OBEHY
            TransitProvider.TRANSITOUS.key -> TransitProvider.TRANSITOUS
            else -> providerAt(setting, point, TransitCapability.BOARDS)
        }

    fun boardFallback(
        setting: TransitProvider,
        point: LatLng?,
        placeSource: String?,
        primary: TransitProvider,
    ): TransitProvider? {
        if (placeSource == TransitProvider.OBEHY.key || placeSource == TransitProvider.TRANSITOUS.key) return null
        return fallbackFor(setting, point, TransitCapability.BOARDS, primary)
    }

    /**
     * A valid non-empty primary wins when only one source was fetched. When both sources answer,
     * merge exact provider/service/trip rows, keep unpaired services (FlixBus), and sort by time.
     * A line number alone is never an identity.
     */
    fun chooseBoard(
        primary: Transitous.Board?,
        fallback: Transitous.Board?,
    ): Transitous.Board? = when {
        primary != null && primary.departures.isNotEmpty() -> primary
        fallback != null -> fallback
        else -> primary
    }

    fun mergeBoards(primary: Transitous.Board?, fallback: Transitous.Board?): Transitous.Board? {
        if (primary == null) return fallback
        if (fallback == null) return primary
        val ordered = (primary.departures + fallback.departures).sortedBy { it.time }
        val rows = mutableListOf<Transitous.Departure>()
        for (row in ordered) {
            val key = departureKey(row)
            val compatible = rows.withIndex().firstOrNull { (_, existing) ->
                departureKey(existing) == key && !platformsConflict(existing, row)
            }
            if (compatible == null) {
                // A new identity, or the same service at a different concrete platform.
                rows += row
                continue
            }
            // Confirmed identity: a real-time observation beats a scheduled row. Otherwise keep
            // the primary-provider row (first in the merged order) rather than inventing data.
            if (row.realtime && !compatible.value.realtime) rows[compatible.index] = row
        }
        if (rows.isEmpty()) return primary
        val providers = rows.map { it.provider }.distinct()
        return primary.copy(
            departures = rows.sortedBy { it.time },
            provider = if (providers.size == 1) providers.single() else TransitProvider.AUTO,
        )
    }

    private fun platformsConflict(a: Transitous.Departure, b: Transitous.Departure): Boolean {
        val left = a.platform?.trim()?.lowercase().orEmpty()
        val right = b.platform?.trim()?.lowercase().orEmpty()
        return left.isNotEmpty() && right.isNotEmpty() && left != right
    }

    private fun departureKey(d: Transitous.Departure): String =
        if (!d.tripId.isNullOrBlank()) {
            // An exact provider trip id + service day is a documented identity even across source
            // labels. If the IDs differ, both rows stay as separate (often unpaired) services.
            "trip:${d.serviceDate ?: ""}:${d.tripId}"
        } else {
            // No provider trip id: do not collapse different directions/branches that happen to
            // share a line number. Provider, service day, time, headsign, stop and platform all
            // remain part of the identity.
            "${d.provider.key}:${d.serviceDate ?: ""}:${d.line}:${d.headsign}:${d.time}:" +
                "${d.stopId ?: ""}:${d.platform ?: ""}"
        }
}

/**
 * Stage H follow-up: pair a provider stop with the complementary provider only when the identity
 * is trustworthy. A shared exact stop/parent/code always wins. Real Czech Oběhy stops often carry
 * no code and use a different id namespace from Transitous (`jdf:stop:...` vs `cz-DPMO_...`), so a
 * tight, unambiguous normalised-name match is also allowed: 35 m or less, compatible modes, and
 * exactly one candidate. Municipality prefixes and standard Czech abbreviations are normalised;
 * line numbers, fuzzy matches and multi-candidate guesses are never used.
 */
object TransitStopPairing {
    fun pair(primary: TransitStopPlace, candidates: List<TransitStopPlace>, maxMeters: Double = 35.0): TransitStopPlace? {
        if (primary.name.isBlank()) return null
        val pool = candidates.filter { candidate ->
            candidate.provider != primary.provider &&
                candidate.location.distanceTo(primary.location) <= maxMeters &&
                modesCompatible(primary, candidate)
        }
        if (pool.isEmpty()) return null

        // A documented cross-provider identity is top priority, but still needs the tight
        // verified match: a same-code candidate with an unrelated name is not trusted.
        val identified = pool.filter { sharesIdentity(primary, it) }
        if (identified.isNotEmpty()) {
            return identified.filter { namesMatch(primary.name, it.name) }.singleOrNull()
        }

        // No shared identity: only a tight, unique, normalised-name match is safe.
        return pool.filter { namesMatch(primary.name, it.name) }.singleOrNull()
    }

    private fun sharesIdentity(a: TransitStopPlace, b: TransitStopPlace): Boolean =
        sameNonBlank(a.code, b.code) || sameNonBlank(a.id, b.id) || sameNonBlank(a.parentId, b.parentId)

    private fun sameNonBlank(a: String?, b: String?): Boolean {
        val left = a?.trim().orEmpty()
        val right = b?.trim().orEmpty()
        return left.isNotEmpty() && left == right
    }

    private fun modesCompatible(a: TransitStopPlace, b: TransitStopPlace): Boolean {
        val left = a.modes.mapNotNull { modeKey(it) }.toSet()
        val right = b.modes.mapNotNull { modeKey(it) }.toSet()
        // An unknown mode list cannot disprove a pair; two known, disjoint lists can.
        if (left.isEmpty() || right.isEmpty()) return true
        return left.any { it in right }
    }

    private fun modeKey(raw: String): String? {
        val key = Place.fold(raw.trim())
        if (key.isEmpty()) return null
        return when (key) {
            "bus", "coach", "autobus" -> "bus"
            "tram", "streetcar", "tramvaj" -> "tram"
            "metro", "subway", "u" -> "metro"
            "rail", "train", "sz", "vlak", "zeleznice" -> "rail"
            "trolleybus", "trolejbus" -> "trolleybus"
            "ferry", "boat", "ship", "privoz" -> "ferry"
            "funicular", "lanovka" -> "funicular"
            "cablecar", "cable_car", "cable-car" -> "cablecar"
            else -> key
        }
    }

    private fun namesMatch(a: String, b: String): Boolean {
        val left = aliases(a)
        val right = aliases(b)
        if (left.any { it in right }) return true
        val leftMunicipality = municipality(a)
        val rightMunicipality = municipality(b)
        if (leftMunicipality.isNotEmpty() &&
            right.any { stripMunicipality(it, leftMunicipality) in left }) return true
        if (rightMunicipality.isNotEmpty() &&
            left.any { stripMunicipality(it, rightMunicipality) in right }) return true
        return false
    }

    /** Full name plus the part after a Czech municipality comma (`Olomouc,hl.nádr.`). */
    private fun aliases(name: String): Set<String> {
        val full = normalizeStopName(name)
        val out = linkedSetOf(full)
        val comma = name.indexOf(',')
        if (comma >= 0) out += normalizeStopName(name.substring(comma + 1))
        return out.filter { it.isNotEmpty() }.toSet()
    }

    private fun municipality(name: String): String {
        val comma = name.indexOf(',')
        return if (comma > 0) normalizeStopName(name.substring(0, comma)) else ""
    }

    private fun stripMunicipality(name: String, municipality: String): String =
        if (municipality.isNotEmpty() && name.startsWith("$municipality ")) {
            name.removePrefix("$municipality ").trim()
        } else ""

    /**
     * Lowercase/accent-fold, spell out common Czech stop abbreviations and drop punctuation.
     * `Olomouc,hl.nádr.`, `Hlavní nádraží` and `Olomouc hlavní nádraží` all share the core
     * `hlavni nadrazi`; unrelated names remain unrelated (no edit-distance fuzzing).
     */
    fun normalizeStopName(name: String): String {
        // Czech stop names commonly prefix the municipality: `Olomouc,hl.nádr.`. The part after
        // the comma is the stop itself; the prefix is handled separately when matching.
        val comma = name.indexOf(',')
        val core = if (comma >= 0) name.substring(comma + 1) else name
        val folded = Place.fold(core.trim())
            .replace('.', ' ')
            .replace(',', ' ')
            .replace('-', ' ')
            .replace('/', ' ')
            .replace('_', ' ')
            .replace('(', ' ')
            .replace(')', ' ')
        val raw = folded.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val tokens = raw.mapIndexed { index, token ->
            when (token) {
                "hl", "hlav" -> "hlavni"
                "n" -> if (index > 0 && (raw[index - 1] == "hl" || raw[index - 1] == "hlav")) "nadrazi" else token
                "nadr" -> "nadrazi"
                "aut" -> "autobusove"
                "zel" -> "zeleznicni"
                "st" -> "stanice"
                "nam" -> "namesti"
                "zast" -> "zastavka"
                else -> token
            }
        }
        return tokens.joinToString(" ")
    }
}

/** One bounded cell answer, kept with its cell so a failed cell cannot stop the rest. */
data class VehicleCellFetch(val cell: Obehy.VehicleCell, val answer: Obehy.VehiclesAnswer)

/** A per-cell failure record: the next allowed attempt and the attempt count that bounds it. */
data class VehicleCellBackoff(val attempts: Int, val retryAt: Long, val code: Int)

/** What one bounded multi-cell batch published, and which cells must wait before retrying. */
data class VehicleBatchOutcome(
    val published: List<Obehy.VehicleCell>,
    val backoff: Map<String, VehicleCellBackoff>,
    /** A 429's `Retry-After` deadline; the whole layer must not issue another request before it. */
    val rateLimitedUntil: Long?,
)

/** The freshness dimension is independent of partial failure and emptiness. */
enum class TransitVehicleFreshness { FRESH, STALE, NONE }

/** Why a cell produced no usable answer; a rejected cell is not a temporary outage. */
enum class TransitVehicleFailure { INVALID_CELL, RATE_LIMITED, UNAVAILABLE }

/**
 * A truthful description of the layer: fresh, stale or none; complete, partial or failed; and
 * which provider failure (if any) explains the missing cells. Empty 200 stays distinct from all
 * failures because `failures` is empty and [partial] is false.
 */
data class TransitVehicleStatus(
    val freshness: TransitVehicleFreshness,
    val partial: Boolean,
    val failures: Set<TransitVehicleFailure>,
    val validCells: Int,
    val failedCells: Int,
)

/** Pure refresh policy for the stationary-map live-vehicle tick. */
object TransitVehicleRefresh {
    const val intervalMs = 30_000L
    /** One attempt per cell per tick; a retry is a later bounded window, never an inner loop. */
    const val transientRetryMs = 30_000L
    const val rateLimitRetryMs = 60_000L
    const val invalidCellRetryMs = 5 * 60_000L
    const val maxRetryMs = 15 * 60_000L

    fun shouldPoll(
        layerOn: Boolean,
        rideActive: Boolean,
        mapVisible: Boolean,
        zoom: Double,
        provider: TransitProvider,
    ): Boolean = (layerOn || rideActive) && mapVisible && zoom >= 10.0 && provider == TransitProvider.OBEHY

    /** Whether an already-running tick keeps polling. False ends the job so a fresh one can start. */
    fun tickContinues(
        layerOn: Boolean,
        rideActive: Boolean,
        mapVisible: Boolean,
        zoom: Double,
        provider: TransitProvider,
    ): Boolean = shouldPoll(layerOn, rideActive, mapVisible, zoom, provider)

    /**
     * A finished or cancelled tick must clear its job reference. The next map load then starts a
     * fresh tick, which covers zoom-out -> zoom-in and renderer switches.
     */
    fun shouldStartTick(
        jobRunning: Boolean,
        layerOn: Boolean,
        rideActive: Boolean,
        mapVisible: Boolean,
        zoom: Double,
        provider: TransitProvider,
    ): Boolean = !jobRunning && shouldPoll(layerOn, rideActive, mapVisible, zoom, provider)

    fun dueCells(
        cells: List<Obehy.VehicleCell>,
        store: ObehyVehicleStore,
        now: Long = nowMillis(),
    ): List<Obehy.VehicleCell> {
        val due = store.due(cells.map { it.key }, now).toSet()
        return cells.filter { it.key in due }
    }

    fun canStart(inFlight: Boolean, retryAt: Long, now: Long = nowMillis()): Boolean =
        !inFlight && now >= retryAt

    fun accepts(answer: Obehy.VehiclesAnswer, gate: TransitResponseGate, token: Int, active: Boolean): Boolean =
        active && gate.accepts(token) && answer.valid

    fun publish(store: ObehyVehicleStore, cellKey: String, answer: Obehy.VehiclesAnswer): Boolean {
        if (!answer.valid) return false
        store.put(cellKey, answer.vehicles)
        return true
    }

    /**
     * Bounded per-cell retry: a 422 is deterministic, so it waits five minutes (or a viewport
     * change); a 429 honours the provider's `Retry-After`; anything else backs off exponentially
     * from one tick to a capped fifteen minutes. A cell is never retried in a tight loop.
     */
    fun failureBackoff(
        answer: Obehy.VehiclesAnswer,
        attempts: Int,
        now: Long = nowMillis(),
    ): VehicleCellBackoff {
        val count = attempts.coerceAtLeast(1)
        val delay = when {
            answer.code == 422 -> invalidCellRetryMs
            answer.code == 429 -> (answer.retryAfterMs ?: rateLimitRetryMs).coerceIn(1_000L, maxRetryMs)
            else -> (transientRetryMs * (1L shl (count - 1).coerceIn(0, 5))).coerceAtMost(maxRetryMs)
        }
        return VehicleCellBackoff(count, now + delay, answer.code)
    }

    /**
     * Publish every valid cell and record every failure. A rejected cell must not discard the
     * cells that succeeded; only the failed cell goes into backoff.
     */
    fun applyCellAnswers(
        results: List<VehicleCellFetch>,
        store: ObehyVehicleStore,
        previous: Map<String, VehicleCellBackoff> = emptyMap(),
        now: Long = nowMillis(),
    ): VehicleBatchOutcome {
        val backoff = previous.toMutableMap()
        val published = mutableListOf<Obehy.VehicleCell>()
        var limited: Long? = null
        for (result in results) {
            if (result.answer.valid) {
                store.put(result.cell.key, result.answer.vehicles, now)
                backoff.remove(result.cell.key)
                published += result.cell
            } else {
                val next = failureBackoff(result.answer, (backoff[result.cell.key]?.attempts ?: 0) + 1, now)
                backoff[result.cell.key] = next
                if (result.answer.code == 429) limited = maxOf(limited ?: 0L, next.retryAt)
            }
        }
        return VehicleBatchOutcome(published, backoff, limited)
    }

    /** The subset of [cells] whose individual backoff window has elapsed. */
    fun retryable(
        cells: List<Obehy.VehicleCell>,
        backoff: Map<String, VehicleCellBackoff>,
        now: Long = nowMillis(),
    ): List<Obehy.VehicleCell> =
        cells.filter { (backoff[it.key]?.retryAt ?: 0L) <= now }

    /** Merge the stored rows' freshness with the current cells' failures into one status. */
    fun status(
        fresh: Int,
        stale: Int,
        expectedCells: Int,
        backoff: Collection<VehicleCellBackoff>,
    ): TransitVehicleStatus {
        val failed = backoff.size
        val failures = buildSet {
            if (backoff.any { it.code == 429 }) add(TransitVehicleFailure.RATE_LIMITED)
            if (backoff.any { it.code == 422 }) add(TransitVehicleFailure.INVALID_CELL)
            if (backoff.any { it.code != 422 && it.code != 429 }) add(TransitVehicleFailure.UNAVAILABLE)
        }
        return TransitVehicleStatus(
            freshness = when {
                fresh > 0 -> TransitVehicleFreshness.FRESH
                stale > 0 -> TransitVehicleFreshness.STALE
                else -> TransitVehicleFreshness.NONE
            },
            // Some cells worked (with or without rows) while another one is backing off.
            partial = failed > 0 && (fresh + stale > 0 || expectedCells > failed),
            failures = failures,
            validCells = (expectedCells - failed).coerceAtLeast(0),
            failedCells = failed,
        )
    }
}

/** Freshness/type/viewport gate shared by MapLibre and Apple snapshots. */
object TransitVehicleSelection {
    fun mode(v: TransitVehicle): TransitFilterMode? = TransitFilterMode.fromRaw(v.mode)

    fun visible(
        vehicles: List<TransitVehicle>,
        bounds: SignalBounds? = null,
        selectedModes: Set<TransitFilterMode> = emptySet(),
        freshOnly: Boolean = true,
    ): List<TransitVehicle> = vehicles.filter { v ->
        ((if (freshOnly) v.isLive else (v.fresh || v.stale))) &&
            (bounds == null || bounds.contains(v.location)) &&
            (selectedModes.isEmpty() || mode(v) in selectedModes)
    }

    /** Exact trip/service matching for an active ride; stale rows remain available for status. */
    fun matching(vehicles: List<TransitVehicle>, tripId: String?, serviceDate: String?): TransitVehicle? {
        if (tripId.isNullOrEmpty() || serviceDate.isNullOrEmpty()) return null
        fun matches(v: TransitVehicle) = v.tripId == tripId && v.serviceDate == serviceDate
        return vehicles.firstOrNull { matches(it) && it.isLive } ?: vehicles.firstOrNull(::matches)
    }
}
