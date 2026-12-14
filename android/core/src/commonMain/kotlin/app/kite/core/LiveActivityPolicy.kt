package app.kite.core

/**
 * G1 pure-core Live Activity update policy. Deterministic so every transition is
 * unit-testable without ActivityKit: identical payloads never push, steady distance
 * ticks throttle to 2s, and reroute/maneuver/arrival changes push immediately.
 */
data class LiveTurnPayload(
    val symbol: String,
    val distance: String,
    val compactDistance: String,
    val instruction: String,
    val road: String?,
    val arrival: String,
    val etaLabel: String,
    val arrivedLabel: String,
    val arrivedShort: String,
    val rerouting: Boolean,
    val arrived: Boolean,
    val staleAfterSeconds: Int,
    val routeRevision: Long,
)

object LiveActivityPolicy {
    const val THROTTLE_MS = 2_000L
    const val STALE_ACTIVE_SECONDS = 120
    const val STALE_REROUTING_SECONDS = 30
    const val STALE_ARRIVED_SECONDS = 600

    fun staleAfterSeconds(rerouting: Boolean, arrived: Boolean): Int = when {
        arrived -> STALE_ARRIVED_SECONDS
        rerouting -> STALE_REROUTING_SECONDS
        else -> STALE_ACTIVE_SECONDS
    }

    fun payload(
        symbol: String,
        distance: String,
        instruction: String,
        road: String?,
        arrival: String,
        czech: Boolean,
        rerouting: Boolean,
        arrived: Boolean,
        routeRevision: Long,
    ): LiveTurnPayload = LiveTurnPayload(
        // G1 review: while rerouting, stale guidance to the missed turn is CLEARED —
        // never shown as if still valid. Arrival keeps its own honest labels below.
        symbol = if (rerouting && !arrived) "arrow.triangle.2.circlepath" else symbol,
        distance = if (rerouting && !arrived) "" else distance,
        compactDistance = if (rerouting && !arrived) "…" else compactDistance(distance),
        instruction = if (rerouting && !arrived) reroutingLabel(czech) else instruction,
        road = if (rerouting && !arrived) null else road,
        arrival = arrival,
        etaLabel = etaLabel(arrival, czech),
        arrivedLabel = arrivedLabel(czech),
        arrivedShort = arrivedShort(czech),
        rerouting = rerouting,
        arrived = arrived,
        staleAfterSeconds = staleAfterSeconds(rerouting, arrived),
        routeRevision = routeRevision,
    )

    /**
     * First state, reroute (toggle or revision change), maneuver/instruction/symbol/road
     * change, and arrival bypass the throttle; pure distance/ETA ticks on the same
     * maneuver wait for [THROTTLE_MS]; an identical payload is always skipped.
     */
    fun shouldPush(previous: LiveTurnPayload?, next: LiveTurnPayload, elapsedMs: Long): Boolean {
        if (previous == null) return true
        if (previous == next) return false
        if (next.arrived && !previous.arrived) return true
        if (next.rerouting != previous.rerouting) return true
        if (next.routeRevision != previous.routeRevision) return true
        if (next.symbol != previous.symbol || next.instruction != previous.instruction || next.road != previous.road) {
            return true
        }
        return elapsedMs >= THROTTLE_MS
    }

    /**
     * Dynamic Island compact-trailing form: single line, unit preserved, spaces trimmed
     * ("300 yds" → "300yds", "1.2 km" → "1.2km"). Already-short strings pass through.
     */
    fun compactDistance(distance: String): String {
        val collapsed = distance.trim().replace(Regex("\\s+"), " ")
        if (collapsed.isEmpty()) return collapsed
        // Drop the space between the number and its unit; keep one inside long words.
        val tightened = collapsed.replace(Regex("([0-9.,])\\s+([a-zA-Z])"), "$1$2")
        return tightened
    }

    fun etaLabel(arrivalClock: String, czech: Boolean): String =
        if (czech) "Příjezd $arrivalClock" else "Arrive $arrivalClock"

    fun arrivedLabel(czech: Boolean): String = if (czech) "V cíli" else "Arrived"

    fun arrivedShort(czech: Boolean): String = if (czech) "Cíl" else "Here"

    fun reroutingLabel(czech: Boolean): String = if (czech) "Přepočítávám…" else "Rerouting…"
}

/**
 * G1 Live Activity lifecycle: a single-active-session state machine. Start/restart
 * replaces any prior session (generation advances, destination is replaced — never a
 * duplicate), completion/cancellation/orphan-cleanup return to ENDED.
 */
data class LiveActivityState(
    val phase: Phase = Phase.IDLE,
    val generation: Long = 0L,
    val activeDestination: String? = null,
) {
    enum class Phase { IDLE, ACTIVE, REROUTING, ARRIVED, ENDED }

    val isActive: Boolean get() = phase == Phase.ACTIVE || phase == Phase.REROUTING || phase == Phase.ARRIVED
}

object LiveActivityLifecycle {
    fun started(state: LiveActivityState = LiveActivityState(), destination: String): LiveActivityState =
        LiveActivityState(LiveActivityState.Phase.ACTIVE, state.generation + 1L, destination)

    fun updated(state: LiveActivityState, payload: LiveTurnPayload): LiveActivityState = when {
        payload.arrived -> state.copy(phase = LiveActivityState.Phase.ARRIVED)
        payload.rerouting -> state.copy(phase = LiveActivityState.Phase.REROUTING)
        state.phase == LiveActivityState.Phase.ARRIVED -> state
        else -> state.copy(phase = LiveActivityState.Phase.ACTIVE)
    }

    fun completed(state: LiveActivityState): LiveActivityState =
        LiveActivityState(LiveActivityState.Phase.ENDED, state.generation + 1L, null)

    fun cancelled(state: LiveActivityState): LiveActivityState = completed(state)

    /** Cold-launch cleanup: any still-active session is an orphan and ends immediately. */
    fun cleanupOrphans(state: LiveActivityState): LiveActivityState =
        if (state.isActive || state.phase == LiveActivityState.Phase.IDLE) {
            LiveActivityState(LiveActivityState.Phase.ENDED, state.generation + 1L, null)
        } else {
            state
        }

    /** Re-start for a new destination: the prior session ends cleanly, never duplicates. */
    fun restart(state: LiveActivityState, destination: String): LiveActivityState =
        started(state, destination)
}
