package app.kite.core

/** G3 phone-side view of the paired-watch link (WatchConnectivity on iOS, absent elsewhere). */
enum class WatchConnectionState(val key: String) {
    UNSUPPORTED("unsupported"),
    UNPAIRED("unpaired"),
    WATCH_APP_NOT_INSTALLED("watch_app_not_installed"),
    REACHABLE("reachable"),
    BACKGROUND_QUEUED("background_queued"),
    DISCONNECTED("disconnected");

    companion object {
        fun of(key: String?): WatchConnectionState =
            entries.firstOrNull { it.key == key } ?: DISCONNECTED
    }
}

/** G3 haptic cues the watch may play; [key] crosses the KMP bridge as a plain string. */
enum class WatchHapticCue(val key: String) {
    NONE("none"),
    TURN_APPROACHING("turn_approaching"),
    TURN_IMMINENT("turn_imminent"),
    REROUTING("rerouting"),
    ARRIVED("arrived"),
    GUIDANCE_ENDED("guidance_ended"),
}

/**
 * Deterministic haptic planner: distance thresholds plus maneuver-key deduplication, so
 * repeated GPS ticks on the same maneuver never buzz-spam the watch.
 */
object WatchHapticPlanner {
    const val APPROACHING_METERS = 300.0
    const val IMMINENT_METERS = 80.0

    fun cueFor(
        distanceMeters: Double?,
        maneuverKey: String,
        arrived: Boolean,
        rerouting: Boolean,
        previousManeuverKey: String,
        previousCue: WatchHapticCue,
    ): WatchHapticCue {
        // Each transition buzzes exactly ONCE: repeats of the same cue stay silent.
        if (arrived) return if (previousCue == WatchHapticCue.ARRIVED) WatchHapticCue.NONE else WatchHapticCue.ARRIVED
        if (rerouting) return if (previousCue == WatchHapticCue.REROUTING) WatchHapticCue.NONE else WatchHapticCue.REROUTING
        if (maneuverKey.isEmpty() || distanceMeters == null) return WatchHapticCue.NONE
        val sameManeuver = maneuverKey == previousManeuverKey
        return when {
            distanceMeters <= IMMINENT_METERS ->
                if (sameManeuver && previousCue == WatchHapticCue.TURN_IMMINENT) WatchHapticCue.NONE
                else WatchHapticCue.TURN_IMMINENT
            distanceMeters <= APPROACHING_METERS ->
                if (sameManeuver && (previousCue == WatchHapticCue.TURN_APPROACHING ||
                        previousCue == WatchHapticCue.TURN_IMMINENT)
                ) WatchHapticCue.NONE
                else WatchHapticCue.TURN_APPROACHING
            else -> WatchHapticCue.NONE
        }
    }
}

/** Immutable phone→watch guidance snapshot mirroring the real [Navigator] state. */
data class WatchGuidancePayload(
    val destination: String,
    val symbol: String,
    val distance: String,
    val instruction: String,
    val road: String?,
    val arrival: String,
    val etaLabel: String,
    val rerouting: Boolean,
    val arrived: Boolean,
    val active: Boolean,
    val hapticCue: WatchHapticCue,
    val generation: Long,
)

/** G3 handoff session: one active guidance session at most, queued while unreachable. */
data class WatchSessionState(
    val connection: WatchConnectionState = WatchConnectionState.UNSUPPORTED,
    val guidanceActive: Boolean = false,
    val generation: Long = 0L,
    val destination: String? = null,
    val queuedPayload: WatchGuidancePayload? = null,
    val lastHapticCue: WatchHapticCue = WatchHapticCue.NONE,
    val lastManeuverKey: String = "",
)

object WatchHandoffCoordinator {

    /**
     * Push now when the link can carry it: reachable immediately, or background-queued
     * (activated + paired + installed — the relay's application-context push lands
     * under exactly those conditions).
     */
    fun canPushNow(state: WatchSessionState): Boolean =
        state.connection == WatchConnectionState.REACHABLE ||
            state.connection == WatchConnectionState.BACKGROUND_QUEUED

    fun onConnectionChanged(state: WatchSessionState, connection: WatchConnectionState): WatchSessionState =
        state.copy(connection = connection)

    /** Connection loss mid-drive: guidance stays active on the phone; payloads queue. */
    fun connectionLost(state: WatchSessionState): WatchSessionState =
        state.copy(connection = WatchConnectionState.DISCONNECTED)

    /** Reachable again: the queued payload (if any) is retained for immediate resend. */
    fun reconnected(state: WatchSessionState): WatchSessionState =
        state.copy(connection = WatchConnectionState.REACHABLE)

    fun started(state: WatchSessionState, destination: String): WatchSessionState = state.copy(
        guidanceActive = true,
        generation = state.generation + 1L,
        destination = destination,
        queuedPayload = null,
        lastHapticCue = WatchHapticCue.NONE,
        lastManeuverKey = "",
    )

    /**
     * Record an applied payload: haptic dedup memory updates, and the payload queues
     * whenever the link cannot carry it right now (recovered on reconnect).
     */
    fun applied(
        state: WatchSessionState,
        payload: WatchGuidancePayload,
        maneuverKey: String = "",
    ): WatchSessionState {
        // Dedup memory: a NONE tick on the same maneuver must NOT erase the last real
        // cue (that re-armed TURN_APPROACHING every other tick). A new maneuver resets.
        val rememberedCue = when {
            maneuverKey != state.lastManeuverKey -> payload.hapticCue
            payload.hapticCue != WatchHapticCue.NONE -> payload.hapticCue
            else -> state.lastHapticCue
        }
        val base = state.copy(
            lastHapticCue = rememberedCue,
            lastManeuverKey = maneuverKey,
            queuedPayload = if (canPushNow(state)) null else payload,
        )
        return when {
            payload.arrived -> base.copy(guidanceActive = true)
            !payload.active -> base
            else -> base.copy(guidanceActive = true, destination = state.destination ?: payload.destination)
        }
    }

    /** Clean guidance-end teardown: explicit inactive end payload, session cleared. */
    fun guidanceEnded(state: WatchSessionState): WatchSessionState = state.copy(
        guidanceActive = false,
        generation = state.generation + 1L,
        destination = null,
        queuedPayload = null,
        lastHapticCue = WatchHapticCue.GUIDANCE_ENDED,
        lastManeuverKey = "",
    )

    fun endPayload(state: WatchSessionState, destination: String = ""): WatchGuidancePayload =
        WatchGuidancePayload(
            destination = destination,
            symbol = "",
            distance = "",
            instruction = "",
            road = null,
            arrival = "",
            etaLabel = "",
            rerouting = false,
            arrived = false,
            active = false,
            hapticCue = WatchHapticCue.GUIDANCE_ENDED,
            generation = state.generation + 1L,
        )
}
