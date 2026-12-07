package app.kite.core

/**
 * The one place that decides which GPS samples become the session's accepted fix.
 *
 * Both cold-start cache seeding and live fixes go through the same [GpsFilter]. Any accepted sample
 * is returned to the caller exactly once, so the platform layer can publish it to the observers
 * (the map dot, the pending plan, "centre on me", the navigation puck).
 *
 * Generic over the phone layer's fix type: the core only needs its [GpsSample] view and the
 * monotonic clock used to judge the sample's age.
 */
class LocationIntake<T>(
    private val sampleOf: (T) -> GpsSample,
    private val nowElapsedMs: () -> Long,
    private val maxAgeMs: Long = 120_000L,
) {
    /** The last accepted sample for this session. */
    var last: T? = null
        private set

    /**
     * Cold start: the phone may already have a cached fix before the first delegate callback.
     * It is accepted only when it is the first sample, fresh enough, valid and plausible.
     * Returns the sample that must be delivered, or null when nothing may be published.
     */
    fun seedKnown(cached: T?): T? {
        if (cached == null || last != null) return null
        val s = sampleOf(cached)
        val age = nowElapsedMs() - s.elapsedMs
        if (age !in 0..maxAgeMs) return null
        if (!GpsFilter.accept(null, s, fromGps = false)) return null
        last = cached
        return cached
    }

    /** A live fix. Returns the accepted sample once, or null when the filter rejects it. */
    fun offer(f: T, fromGps: Boolean): T? {
        val prev = last?.let(sampleOf)
        if (!GpsFilter.accept(prev, sampleOf(f), fromGps)) return null
        last = f
        return f
    }

    /** GPS stopped (Kite went to the background or a drive ended): the old position is not "here". */
    fun clear() {
        last = null
    }

    /** A test drive injected a known position: keep the acceptance chain consistent afterwards. */
    fun adopt(f: T) {
        last = f
    }
}
