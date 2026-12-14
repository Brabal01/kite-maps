package app.kite.core

/** G5: capabilities that honestly stop when the network drops mid-navigation. */
enum class OfflineUnavailableCapability { TRAFFIC, MAP_TILES, REROUTING }

/** The single safe action emitted on a false→true connectivity transition. */
enum class OfflineReconnectAction { NONE, REROUTE_NOW, REFRESH_LIVE_DATA }

/**
 * G5 guidance state while offline. The downloaded route geometry, maneuvers and
 * progress keep running on the cached route; only live capabilities are unavailable.
 */
data class OfflineGuidanceState(
    val online: Boolean = true,
    val routeAvailableOffline: Boolean = true,
    val offRouteWaitingReconnect: Boolean = false,
    val unavailable: Set<OfflineUnavailableCapability> = emptySet(),
    val reconnectedNoticePending: Boolean = false,
    val toldNoSignal: Boolean = false,
) {
    val isOffline: Boolean get() = !online
}

object OfflineNavigationPolicy {

    fun unavailableFor(online: Boolean): Set<OfflineUnavailableCapability> =
        if (online) emptySet() else setOf(
            OfflineUnavailableCapability.TRAFFIC,
            OfflineUnavailableCapability.MAP_TILES,
            OfflineUnavailableCapability.REROUTING,
        )

    fun capabilityLabel(capability: OfflineUnavailableCapability, czech: Boolean): String = when (capability) {
        OfflineUnavailableCapability.TRAFFIC -> if (czech) "Provoz" else "Traffic"
        OfflineUnavailableCapability.MAP_TILES -> if (czech) "Mapové dlaždice" else "Map tiles"
        OfflineUnavailableCapability.REROUTING -> if (czech) "Přepočet trasy" else "Rerouting"
    }

    /** Banner naming what continues vs what is unavailable; null while online. */
    fun bannerText(state: OfflineGuidanceState, czech: Boolean): String? {
        if (state.online) return null
        val lost = state.unavailable.sortedBy { it.ordinal }.joinToString(", ") { capabilityLabel(it, czech) }
        return if (czech) {
            "Offline — navigace pokračuje po stažené trase. Nedostupné: $lost."
        } else {
            "Offline — navigation continues on your downloaded route. Unavailable: $lost."
        }
    }

    /** Spoken once per outage (see [OfflineGuidanceTracker.onRerouteSuppressed]). */
    fun offlineVoiceNotice(czech: Boolean): String =
        if (czech) {
            "Bez signálu. Pokračujte dál, Kite najde novou trasu, až se signál vrátí."
        } else {
            "No signal. Keep going — Kite will find a new route when signal returns."
        }

    fun reconnectedNotice(czech: Boolean): String =
        if (czech) "Zpět online. Aktualizuji provoz a trasu." else "Back online. Updating traffic and route."

    /**
     * Connectivity transition. false→true emits exactly ONE safe reconnect action:
     * [OfflineReconnectAction.REROUTE_NOW] when still off-route and waiting,
     * [OfflineReconnectAction.REFRESH_LIVE_DATA] when back on the active route.
     * Progress and voice state are never reset by a reconnect.
     */
    fun onConnectivityChanged(
        state: OfflineGuidanceState,
        online: Boolean,
    ): Pair<OfflineGuidanceState, OfflineReconnectAction> {
        if (online == state.online) return state to OfflineReconnectAction.NONE
        if (!online) {
            return state.copy(
                online = false,
                unavailable = unavailableFor(false),
                toldNoSignal = false,
            ) to OfflineReconnectAction.NONE
        }
        val waiting = state.offRouteWaitingReconnect
        val next = state.copy(
            online = true,
            unavailable = emptySet(),
            offRouteWaitingReconnect = false,
            reconnectedNoticePending = true,
            toldNoSignal = false,
        )
        return next to if (waiting) OfflineReconnectAction.REROUTE_NOW else OfflineReconnectAction.REFRESH_LIVE_DATA
    }

    fun onOffRoute(state: OfflineGuidanceState): OfflineGuidanceState =
        if (state.online) state else state.copy(offRouteWaitingReconnect = true)

    /** Rejoining the active route while still offline clears the pending reroute cleanly. */
    fun onRejoinedRoute(state: OfflineGuidanceState): OfflineGuidanceState =
        state.copy(offRouteWaitingReconnect = false)

    /**
     * A reroute attempt while offline: suppress the HTTP loop, mark waiting, and report
     * whether the localized voice notice should speak (once per outage).
     */
    fun onRerouteSuppressed(state: OfflineGuidanceState): Pair<OfflineGuidanceState, Boolean> {
        val speakOnce = !state.toldNoSignal
        return state.copy(offRouteWaitingReconnect = true, toldNoSignal = true) to speakOnce
    }

    fun onReconnectHandled(state: OfflineGuidanceState): OfflineGuidanceState =
        state.copy(reconnectedNoticePending = false)
}

/**
 * Stateful G5 tracker owned by the active Navigator: deterministic transitions for
 * online → offline → off-route → rejoin vs reconnect, with zero progress resets.
 */
class OfflineGuidanceTracker {
    var state: OfflineGuidanceState = OfflineGuidanceState()
        private set

    fun onConnectivity(online: Boolean): OfflineReconnectAction {
        val (next, action) = OfflineNavigationPolicy.onConnectivityChanged(state, online)
        state = next
        return action
    }

    fun onOffRoute() {
        state = OfflineNavigationPolicy.onOffRoute(state)
    }

    fun onRejoinedRoute() {
        state = OfflineNavigationPolicy.onRejoinedRoute(state)
    }

    /** Returns true when the localized offline voice notice should speak (once per outage). */
    fun onRerouteSuppressed(): Boolean {
        val (next, speakOnce) = OfflineNavigationPolicy.onRerouteSuppressed(state)
        state = next
        return speakOnce
    }

    fun markReconnectHandled() {
        state = OfflineNavigationPolicy.onReconnectHandled(state)
    }

    fun reset() {
        state = OfflineGuidanceState()
    }
}
