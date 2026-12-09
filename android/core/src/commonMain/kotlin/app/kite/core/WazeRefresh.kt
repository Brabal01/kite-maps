package app.kite.core

/**
 * Deterministic scheduling contract for Waze requests.
 *
 * The endpoints currently used by Kite (the live-map GeoRSS URL and the WazeLive RT protocol)
 * are not a documented, partner-authorized source. Waze's public partner GeoRSS feed is issued
 * per partner polygon through the Waze for Cities Partner Hub and is published every 2 minutes;
 * without that access there is no honest basis for polling the existing endpoint faster. These
 * constants therefore preserve the current safe windows and make the coalescing/Retry-After/
 * foreground/setting rules testable without touching an endpoint.
 */
object WazeRefreshPolicy {
    /** Existing guided-navigation window. Do not shorten without a documented eligible source. */
    const val guidedIntervalMs = 90_000L
    /** Existing same-area browse cache. */
    const val browseAreaCacheMs = 120_000L
    /** Existing minimum gap before browsing a different area is asked again. */
    const val browseReaskMs = 5_000L
    /** Existing browse failure floor. */
    const val failureFloorMs = 60_000L
    /** The documented partner feed cadence; it still requires partner credentials and a polygon. */
    const val partnerPublishMs = 120_000L
    /**
     * An authorized client must align with that two-minute publication, not the hypothetical
     * 60 s target: asking faster cannot produce a newer partner sample. Not used against the
     * current undocumented URL.
     */
    const val authorizedRefreshMs = partnerPublishMs
    const val maxRetryAfterMs = 15 * 60_000L

    fun canRequest(
        now: Long,
        lastRequestAt: Long,
        inFlight: Boolean,
        enabled: Boolean,
        foreground: Boolean,
        visible: Boolean,
        retryAt: Long,
        intervalMs: Long,
    ): Boolean = enabled && foreground && visible && !inFlight && now >= retryAt &&
        (lastRequestAt <= 0L || now - lastRequestAt >= intervalMs)

    /** `Retry-After` seconds. HTTP-date values fall back to the caller's normal failure floor. */
    fun retryAfterMs(value: String?): Long? {
        val seconds = value?.trim()?.toLongOrNull() ?: return null
        if (seconds <= 0L) return null
        return (seconds * 1_000L).coerceAtMost(maxRetryAfterMs)
    }
}

/**
 * One in-flight request slot with a generation token. Safe to share between guided, browse and
 * cruise contexts so a second caller coalesces into the active request instead of issuing a
 * duplicate. A disabled setting, a hidden surface or a background app never starts a request.
 */
class WazeRequestGate(
    private val guidedIntervalMs: Long = WazeRefreshPolicy.guidedIntervalMs,
    private val browseIntervalMs: Long = WazeRefreshPolicy.browseAreaCacheMs,
) {
    var lastRequestAt: Long = 0L
        private set
    var retryAt: Long = 0L
        private set
    var inFlight: Boolean = false
        private set
    var generation: Long = 0L
        private set

    fun intervalMs(guided: Boolean): Long = if (guided) guidedIntervalMs else browseIntervalMs

    fun due(
        now: Long,
        enabled: Boolean,
        foreground: Boolean,
        visible: Boolean,
        guided: Boolean,
    ): Boolean = WazeRefreshPolicy.canRequest(
        now = now,
        lastRequestAt = lastRequestAt,
        inFlight = inFlight,
        enabled = enabled,
        foreground = foreground,
        visible = visible,
        retryAt = retryAt,
        intervalMs = intervalMs(guided),
    )

    /** Start one request. A duplicate caller receives null and must reuse the active answer. */
    fun begin(
        now: Long,
        enabled: Boolean,
        foreground: Boolean,
        visible: Boolean,
        guided: Boolean,
    ): Long? {
        if (!due(now, enabled, foreground, visible, guided)) return null
        lastRequestAt = now
        inFlight = true
        generation += 1
        return generation
    }

    fun isCurrent(token: Long): Boolean = token == generation

    /**
     * Release the slot. A late answer from an older generation cannot clear a newer request or
     * overwrite its Retry-After deadline.
     */
    fun finish(
        token: Long,
        now: Long,
        retryAfterMs: Long? = null,
        failed: Boolean = false,
    ): Boolean {
        if (token != generation) return false
        inFlight = false
        if (retryAfterMs != null) {
            retryAt = now + retryAfterMs.coerceIn(1_000L, WazeRefreshPolicy.maxRetryAfterMs)
        } else if (failed) {
            retryAt = now + WazeRefreshPolicy.failureFloorMs
        }
        return true
    }

    /** Settings/source change: drop the in-flight claim so the next eligible caller can start. */
    fun invalidate() {
        generation += 1
        inFlight = false
    }

    fun reset() {
        generation += 1
        lastRequestAt = 0L
        retryAt = 0L
        inFlight = false
    }
}
