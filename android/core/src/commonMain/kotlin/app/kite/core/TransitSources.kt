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

    /**
     * Combine the two boards for one verified stop. [verifiedStop] is true only when the caller
     * resolved the complementary board from the same tapped stop or a verified nearby companion
     * hub; it enables the conservative unmatched-id comparison below. Ordinary manual fallback
     * leaves it false so unrelated provider rows cannot be collapsed.
     */
    fun mergeBoards(
        primary: Transitous.Board?,
        fallback: Transitous.Board?,
        verifiedStop: Boolean = false,
    ): Transitous.Board? {
        if (primary == null) return fallback
        if (fallback == null) return primary
        // Planned time orders the calls; predicted time can move a delayed call past a later one.
        val ordered = (primary.departures + fallback.departures).sortedWith(
            compareBy({ it.scheduled ?: it.time }, { it.time }),
        )
        val rows = mutableListOf<Transitous.Departure>()
        for (row in ordered) {
            val key = departureKey(row)
            val exact = rows.withIndex().filter { (_, existing) ->
                departureKey(existing) == key && exactPlatformsCompatible(existing, row)
            }
            if (exact.isNotEmpty()) {
                // A confirmed trip/platform call: a live observation replaces a scheduled row.
                val index = exact.first().index
                rows[index] = preferObservation(rows[index], row, primary.provider)
                continue
            }
            if (verifiedStop) {
                // No shared trip id (Oběhy jdf:trip vs MOTIS cz-DPMO trip, or an unresolved
                // FlixBus row). Only one unique, fully matching scheduled call may collapse.
                val compatible = rows.withIndex().filter { (_, existing) ->
                    sameUnmatchedCall(existing, row)
                }
                if (compatible.size == 1) {
                    val index = compatible.single().index
                    rows[index] = preferObservation(rows[index], row, primary.provider)
                    continue
                }
            }
            // A new identity, an ambiguous collision, or a genuinely separate platform call.
            rows += row
        }
        if (rows.isEmpty()) return primary
        val providers = rows.map { it.provider }.distinct()
        return primary.copy(
            // Display order is the predicted departure, then the planned call as a stable tie-break.
            // A +10 min delayed 13:57 call must sit after an on-time 14:00 call, so the UI's
            // `take(8)` never drops an earlier actual departure. The merge scan above still uses
            // planned time, where delayed and scheduled observations of one call belong together.
            departures = rows.sortedWith(compareBy({ it.time }, { it.scheduled ?: it.time })),
            provider = if (providers.size == 1) providers.single() else TransitProvider.AUTO,
        )
    }

    /**
     * Exact trip ids remain the strongest identity. A platform conflict is a duplicate only when
     * one observation is scheduled and the other is live (a real platform change). Two live rows
     * at different platforms are separate calls and both stay visible.
     */
    private fun exactPlatformsCompatible(a: Transitous.Departure, b: Transitous.Departure): Boolean {
        if (!platformsConflict(a, b)) return true
        return a.realtime != b.realtime
    }

    /**
     * Unmatched provider ids may describe one physical call only when every independent fact
     * agrees: shared service day, planned call time, line/mode, direction/headsign, and no
     * conflicting concrete platform. Two candidates are always ambiguous and stay separate.
     */
    private fun sameUnmatchedCall(a: Transitous.Departure, b: Transitous.Departure): Boolean {
        if (a.provider == b.provider) return false
        if (a.scheduled == null || b.scheduled == null) return false
        if (a.scheduled != b.scheduled) return false
        val day = a.serviceDate
        if (day.isNullOrBlank() || day != b.serviceDate) return false
        if (!linesAgree(a.line, b.line)) return false
        if (!modesAgree(a, b)) return false
        if (!directionsAgree(a, b)) return false
        // Without a shared trip id, a platform difference is ambiguous: it can be a live change
        // or two genuinely separate calls. Keep both visible; only an exact trip identity may
        // collapse a confirmed platform change.
        if (platformsConflict(a, b)) return false
        return true
    }

    private fun preferObservation(
        keep: Transitous.Departure,
        other: Transitous.Departure,
        preferredProvider: TransitProvider,
    ): Transitous.Departure {
        // A live observation is authoritative for the displayed time. When both are live (or both
        // scheduled), the primary board's provider stays authoritative; the other only supplies
        // stable fields such as a verified platform, route colour or a readable headsign alias.
        val live = when {
            keep.realtime != other.realtime -> if (keep.realtime) keep else other
            keep.provider == preferredProvider -> keep
            other.provider == preferredProvider -> other
            else -> keep
        }
        val rest = if (live === keep) other else keep
        return live.copy(
            line = live.line.ifBlank { rest.line },
            mode = live.mode.ifBlank { rest.mode },
            color = live.color ?: rest.color,
            textColor = live.textColor ?: rest.textColor,
            headsign = mergedHeadsign(live.headsign, rest.headsign),
            routeId = live.routeId ?: rest.routeId,
            directionId = live.directionId ?: rest.directionId,
            stopId = live.stopId ?: rest.stopId,
            scheduled = live.scheduled ?: rest.scheduled,
            serviceDate = live.serviceDate ?: rest.serviceDate,
            cancelled = live.cancelled || rest.cancelled,
            platform = live.platform?.takeIf { it.isNotBlank() } ?: rest.platform,
            delayMinutes = if (live.realtime) live.delayMinutes ?: rest.delayMinutes else live.delayMinutes,
        )
    }

    /** Municipality-prefixed aliases are the same direction; keep the shorter readable label. */
    private fun mergedHeadsign(a: String, b: String): String {
        if (a.isBlank()) return b
        if (b.isBlank() || a == b) return a
        val left = TransitStopPairing.normalizeStopName(a)
        val right = TransitStopPairing.normalizeStopName(b)
        return if (left.isNotEmpty() && left == right) {
            if (b.length < a.length || (b.length == a.length && !b.contains(',') && a.contains(','))) b else a
        } else {
            a
        }
    }

    private fun linesAgree(a: String, b: String): Boolean {
        val left = Place.fold(a.trim())
        val right = Place.fold(b.trim())
        return left.isNotEmpty() && left == right
    }

    private fun modesAgree(a: Transitous.Departure, b: Transitous.Departure): Boolean {
        val left = modeFamily(a) ?: return false
        val right = modeFamily(b) ?: return false
        return left == right
    }

    /** A coach is still a road bus; a shared JDF/MOTIS mirror may label the same call either way. */
    private fun modeFamily(d: Transitous.Departure): String? {
        return when (val mode = TransitFilterMode.fromRaw(d.mode, d.routeType)) {
            TransitFilterMode.BUS, TransitFilterMode.COACH -> "bus"
            null -> d.mode.trim().lowercase().takeIf { it.isNotEmpty() }
            else -> mode.key
        }
    }

    /** Municipality prefixes and comma-separated headsign aliases are the same direction. */
    private fun directionsAgree(a: Transitous.Departure, b: Transitous.Departure): Boolean {
        val left = TransitStopPairing.normalizeStopName(a.headsign)
        val right = TransitStopPairing.normalizeStopName(b.headsign)
        if (left.isNotEmpty() && right.isNotEmpty()) return left == right
        val leftId = a.directionId?.trim().orEmpty()
        val rightId = b.directionId?.trim().orEmpty()
        return leftId.isNotEmpty() && leftId == rightId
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

    /**
     * Distinct nearby hubs inside one verified station complex: a coach/rail terminal often has
     * its own provider name and platform only metres from the local stop (`Praha,ÚAN Florenc` vs
     * `Prague (Central Bus Station Florenc)`). The strict [pair] above must not force those names
     * together, but their boards are still relevant. A tight, mode-compatible candidate qualifies
     * when it either shares a distinctive non-generic station token (`Florenc`) or both names are
     * unambiguously bus terminals in the same municipality (`Olomouc,aut.nádr.` vs
     * `Olomouc (bus station)`). Ordinary street stops never qualify. The caller bounds how many
     * companions it queries.
     */
    fun companionHubs(
        primary: TransitStopPlace,
        candidates: List<TransitStopPlace>,
        maxMeters: Double = 60.0,
    ): List<TransitStopPlace> {
        if (primary.name.isBlank()) return emptyList()
        val pool = candidates.filter { candidate ->
            candidate.provider != primary.provider &&
                candidate.location.distanceTo(primary.location) <= maxMeters &&
                modesCompatible(primary, candidate) &&
                !namesMatch(primary.name, candidate.name) &&
                (
                    (hasLongDistanceMode(candidate) && sharesStationToken(primary.name, candidate.name)) ||
                        busTerminalsAgree(primary.name, candidate.name)
                    )
        }
        // Several commercial feeds can describe one terminal; keep one stop per normalized name
        // and let the caller bound how many companion boards it asks for.
        return pool.groupBy { normalizeStopName(it.name) }
            .values
            .mapNotNull { group -> group.minByOrNull { it.location.distanceTo(primary.location) } }
            .sortedBy { it.location.distanceTo(primary.location) }
    }

    private fun hasLongDistanceMode(stop: TransitStopPlace): Boolean =
        stop.modes.any {
            TransitFilterMode.fromRaw(it) == TransitFilterMode.COACH ||
                TransitFilterMode.fromRaw(it) == TransitFilterMode.TRAIN
        }

    /**
     * Two bus/coach terminals in the same municipality are one station complex even when their
     * provider names share no distinctive token (`Olomouc,aut.nádr.` vs `Olomouc (bus station)`).
     * Both names must carry a terminal indicator, their available place/municipality tokens must
     * not conflict, and a shared distinctive token must not conflict either.
     */
    private fun busTerminalsAgree(a: String, b: String): Boolean {
        if (!isBusTerminal(a) || !isBusTerminal(b)) return false
        val leftPlace = terminalPlaceTokens(a)
        val rightPlace = terminalPlaceTokens(b)
        if (leftPlace.isNotEmpty() && rightPlace.isNotEmpty() && leftPlace.intersect(rightPlace).isEmpty()) {
            return false
        }
        val leftStation = stationTokens(a)
        val rightStation = stationTokens(b)
        if (leftStation.isNotEmpty() && rightStation.isNotEmpty() && leftStation.intersect(rightStation).isEmpty()) {
            return false
        }
        return true
    }

    private fun isBusTerminal(name: String): Boolean {
        val normalized = " ${normalizeStopName(name)} "
        return busTerminalIndicators.any { normalized.contains(" $it ") }
    }

    /**
     * Names of the place around a terminal, without the terminal words and abbreviations. The
     * full name is used (not only the part after the Czech comma) so an English `Olomouc (Bus
     * Station)` and a Czech `Olomouc,aut.nádr.` both retain `olomouc`.
     */
    private fun terminalPlaceTokens(name: String): Set<String> =
        normalizeFullName(name)
            .split(' ')
            .filter { it.length >= 3 && it !in terminalWords }
            .toSet()

    /** Normalize the whole name, including a municipality prefix, without dropping it. */
    private fun normalizeFullName(name: String): String =
        normalizeStopName(name.replace(',', ' '))

    private fun sharesStationToken(a: String, b: String): Boolean {
        val left = stationTokens(a)
        val right = stationTokens(b)
        return left.any { it in right }
    }

    private fun stationTokens(name: String): Set<String> {
        val normalized = normalizeStopName(name)
        return normalized.split(' ')
            .filter { it.length >= 4 && it !in genericStationWords }
            .toSet()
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

    /**
     * Words that describe a station type rather than identify a place. A shared `nádraží` or
     * `bus station` must never pair two unrelated stops; a distinctive token (`Florenc`,
     * `Pavlovičky`) may.
     */
    private val genericStationWords = setOf(
        "autobusove", "bus", "central", "hlavni", "nadrazi", "station", "terminal",
        "zastavka", "stanice", "prague", "praha", "olomouc", "brno", "ostrava", "plzen",
    )

    private val busTerminalIndicators = setOf(
        "autobusove nadrazi", "aut nadrazi", "autobusove terminal", "autobusovy terminal",
        "uan", "bus station", "bus terminal", "coach station", "coach terminal", "zob",
    )

    private val terminalWords = setOf(
        "autobusove", "autobus", "autobusova", "autobusovy", "aut", "bus", "coach",
        "central", "hl", "hlavni", "n", "nadr", "nadrazi", "podchod", "station",
        "stanice", "terminal", "uan", "zastavka", "zob",
    )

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

/**
 * Automatic map-stop coverage. Oběhy remains the primary pin source inside Czechia; Transitous
 * coach stops in the same viewport are added only when no Oběhy stop already represents them.
 * This keeps a FlixBus/coach hub discoverable with the Stops layer or Coach filter without
 * duplicating the ordinary street/station pins and without changing manual source choices.
 */
object TransitStopDiscovery {
    /**
     * Automatic stop coverage for the current viewport. A failed or empty Oběhy answer is replaced
     * by Transitous only when the source policy allows that fallback; a usable primary keeps its
     * pins and merely gains unique coach hubs. Null means no source answered at all.
     */
    fun autoStops(
        primary: List<TransitStopPlace>?,
        fallback: List<TransitStopPlace>?,
        center: LatLng? = null,
        maxCoachStops: Int = 60,
    ): List<TransitStopPlace>? = when {
        // null means "that provider did not answer"; an empty list is a successful empty view.
        primary == null -> fallback
        primary.isNotEmpty() -> autoCoachStops(primary, fallback, center, maxCoachStops)
        // The primary answered successfully but empty. Never turn that into a failure just
        // because the optional secondary failed or is unavailable.
        fallback.isNullOrEmpty() -> primary
        else -> fallback
    }

    fun autoCoachStops(
        primary: List<TransitStopPlace>,
        transitous: List<TransitStopPlace>?,
        center: LatLng? = null,
        maxCoachStops: Int = 60,
    ): List<TransitStopPlace> {
        if (transitous.isNullOrEmpty() || maxCoachStops <= 0) return primary
        val added = transitous.asSequence()
            .filter { it.provider == TransitProvider.TRANSITOUS }
            .filter { stop -> stop.modes.any { TransitFilterMode.fromRaw(it) == TransitFilterMode.COACH } }
            .distinctBy { it.pinId }
            .sortedBy { stop -> center?.let { stop.location.distanceTo(it) } ?: 0.0 }
            .take(maxCoachStops)
            .filter { candidate ->
                primary.none { existing -> TransitStopPairing.pair(existing, listOf(candidate)) != null }
            }
            .toList()
        if (added.isEmpty()) return primary
        return (primary + added).distinctBy { it.pinId }
    }
}

/**
 * The exact stop a departure board must ask for. A tapped provider pin or a stop opened from a
 * full line already carries the provider and stop id; re-running a radius search after that can
 * silently board a different stop (or lose a coach hub). Only a generic/search place without a
 * provider stop identity falls back to the provider's nearest-stop query.
 */
object TransitBoardLookup {
    fun providerOf(place: Place): TransitProvider? = when (place.source) {
        TransitProvider.OBEHY.key -> TransitProvider.OBEHY
        TransitProvider.TRANSITOUS.key -> TransitProvider.TRANSITOUS
        else -> null
    }

    fun stopIdFor(placeId: String, provider: TransitProvider): String? {
        val prefix = "${provider.key}:"
        if (!placeId.startsWith(prefix)) return null
        return placeId.removePrefix(prefix).takeIf { it.isNotBlank() }
    }

    /** A tapped pin wins; otherwise a provider-prefixed place id is enough to preserve identity. */
    fun sourceStop(place: Place, tapped: TransitStopPlace?): TransitStopPlace? {
        if (tapped != null) return tapped
        val provider = providerOf(place) ?: return null
        val id = stopIdFor(place.id, provider) ?: return null
        return TransitStopPlace(
            provider = provider,
            id = id,
            parentId = id,
            name = place.name,
            location = place.location,
        )
    }

    /**
     * When a generic search place used the provider's nearest-board query, the returned board
     * still names the exact provider stop; use that as the source for a verified supplement.
     */
    fun sourceStop(place: Place, provider: TransitProvider, board: Transitous.Board?): TransitStopPlace? {
        val id = board?.stopId?.takeIf { it.isNotBlank() } ?: return null
        return TransitStopPlace(
            provider = provider,
            id = id,
            parentId = id,
            name = board.stop.ifBlank { place.name },
            location = board.stopLocation ?: place.location,
        )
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

/**
 * Stage C: X on the main transit filter strip. Only when the live-vehicle filter is the
 * active target does X also switch the actual Live vehicles layer off (stopping its
 * polling and clearing its pins); on the lines target X merely closes the strip, as
 * before. Saved mode choices are never touched by either path.
 */
fun transitFilterCloseTurnsVehiclesOff(activeTargetIsVehicles: Boolean): Boolean =
    activeTargetIsVehicles

/**
 * Stage C: when the filter strip auto-opens. Turning a layer back on is an explicit
 * request for it; turning one off (including the strip's own X switch-off) must not
 * reopen a strip the user just closed.
 */
fun transitFilterShouldOpen(
    linesWas: Boolean,
    vehiclesWas: Boolean,
    linesNow: Boolean,
    vehiclesNow: Boolean,
): Boolean = (linesNow && !linesWas) || (vehiclesNow && !vehiclesWas)

/** Pure refresh policy for the stationary-map live-vehicle tick. */
object TransitVehicleRefresh {
    /**
     * How often the foreground tick checks a stationary visible cell. The cache revalidation
     * window is separate ([ObehyVehicleStore.revalidationMs], 25 s), so checks at 15 s produce a
     * real network refresh about every 30 s without turning the UI into a busy loop.
     */
    const val intervalMs = 15_000L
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
    fun mode(v: TransitVehicle): TransitFilterMode? = TransitFilterMode.fromRaw(v.mode, v.routeType)

    /**
     * [selectedModes] null means "no explicit filter" (all modes). An empty set is a deliberate
     * zero selection and must show no vehicle, not silently fall back to every mode.
     */
    fun visible(
        vehicles: List<TransitVehicle>,
        bounds: SignalBounds? = null,
        selectedModes: Set<TransitFilterMode>? = null,
        freshOnly: Boolean = true,
    ): List<TransitVehicle> = vehicles.filter { v ->
        ((if (freshOnly) v.isLive else (v.fresh || v.stale))) &&
            (bounds == null || bounds.contains(v.location)) &&
            (selectedModes == null || mode(v) in selectedModes)
    }

    /** Exact trip/service matching for an active ride; stale rows remain available for status. */
    fun matching(vehicles: List<TransitVehicle>, tripId: String?, serviceDate: String?): TransitVehicle? {
        if (tripId.isNullOrEmpty() || serviceDate.isNullOrEmpty()) return null
        fun matches(v: TransitVehicle) = v.tripId == tripId && v.serviceDate == serviceDate
        return vehicles.firstOrNull { matches(it) && it.isLive } ?: vehicles.firstOrNull(::matches)
    }
}

/** A displayed line number is unique only within a vehicle type at the current stop. */
data class DepartureLine(val vehicle: TransitLeg.Vehicle, val line: String)

class StopDepartures(departures: List<Transitous.Departure>, requested: DepartureLine?) {
    private fun key(d: Transitous.Departure) = DepartureLine(d.vehicle, d.line)
    val lines = departures.map(::key).distinct()
    /** The caller's requested filter, preserved even when a refresh has no rows for it (F1). */
    val requestedLine = requested
    val selected = requested?.takeIf { it in lines }
    val rows = if (selected == null) departures else departures.filter { key(it) == selected }
    /** True while the preserved filter has no matching rows in this board (F1 empty-filtered state). */
    val filteredEmpty = requested != null && departures.none { key(it) == requested }
}
