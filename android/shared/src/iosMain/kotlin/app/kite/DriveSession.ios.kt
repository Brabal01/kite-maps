package app.kite

import app.kite.core.LiveActivityPolicy

/**
 * The lock screen's next turn on iPhone is a Live Activity, which Apple only lets Swift start. The
 * small Swift part of the iPhone app implements this and hands it to Kite at launch ([LiveTurns.bridge]).
 */
interface LiveTurnBridge {
    fun start(destination: String, state: TurnState)
    fun update(state: TurnState)
    fun end()
    /** End every activity left behind by a previous run (crash/force-quit orphans). */
    fun cleanupOrphans()
}

object LiveTurns {
    /** Set by the iPhone app's Swift side at launch. */
    var bridge: LiveTurnBridge? = null
}

actual object DriveSession {
    private var destination: String? = null
    private var started = false
    private var lastPayload: app.kite.core.LiveTurnPayload? = null
    private var lastAt = 0L

    actual fun start(destination: String) {
        this.destination = destination
        started = false
        lastPayload = null
        LiveTurns.bridge?.end()
    }

    actual fun show(state: TurnState) {
        val b = LiveTurns.bridge ?: return
        val d = destination ?: return
        val payload = LiveActivityPolicy.payload(
            symbol = state.symbol,
            distance = state.distance,
            instruction = state.instruction,
            road = state.road,
            arrival = state.arrival,
            czech = AppSettings.appLanguage == app.kite.core.AppLanguage.CS,
            rerouting = state.rerouting,
            arrived = state.arrived,
            routeRevision = state.routeRevision,
        )
        if (!started) {
            started = true
            b.start(d, state)
            lastPayload = payload; lastAt = elapsedRealtime()
            return
        }
        // G1 policy: reroutes/maneuver changes/arrivals push immediately; steady ticks
        // throttle to 2s and identical payloads never reach ActivityKit.
        if (!LiveActivityPolicy.shouldPush(lastPayload, payload, elapsedRealtime() - lastAt)) return
        lastPayload = payload; lastAt = elapsedRealtime()
        b.update(state)
    }

    actual fun stop() {
        destination = null
        started = false
        lastPayload = null
        LiveTurns.bridge?.end()
    }
}
