package app.kite.core

/**
 * Throttles repeated reroute requests for one unresolved deviation without delaying a genuinely
 * new off-route after the previous route was adopted or the user rejoined it.
 *
 * The Navigator still owns the in-flight `rerouting` flag and request generations; this object
 * only answers the cooldown question. A provider failure keeps the deviation unresolved, so the
 * next attempt for it waits [cooldownMs]. A successful adoption (or rejoining the route) resolves
 * it immediately.
 */
class ReroutePolicy(private val cooldownMs: Long = 8_000L) {
    private var lastDispatchMs = Long.MIN_VALUE / 2
    private var unresolved = false

    val hasUnresolvedDeviation: Boolean get() = unresolved

    /** May a reroute be dispatched now, for the current deviation? */
    fun canRequest(nowMillis: Long, inFlight: Boolean): Boolean {
        if (inFlight) return false
        if (!unresolved) return true
        return nowMillis - lastDispatchMs >= cooldownMs
    }

    /** The request is now on the wire. Even a slow provider keeps every other request out. */
    fun dispatched(nowMillis: Long) {
        unresolved = true
        lastDispatchMs = nowMillis
    }

    /** A new route was adopted, or the fix rejoined the active route: the old deviation is over. */
    fun resolved() {
        unresolved = false
        lastDispatchMs = Long.MIN_VALUE / 2
    }
}
