package app.kite.core

/** One clear GPS state for the map banner. Exactly one of these may be shown at a time. */
enum class GpsStatusKind {
    OK,
    OFF,
    SYSTEM_OFF,
    PRECISE_OFF,
    WAITING,
    LAST_KNOWN,
    UNCERTAIN,
}

/**
 * The single GPS status shown to the user. It is intentionally derived from the authoritative
 * permission and the one accepted fix, not from a second location stream. [lastKnown] and
 * [approximate] are presentation facts; a stale fix is never claimed as "here now".
 */
data class GpsStatus(
    val kind: GpsStatusKind,
    val ageMs: Long? = null,
    val accuracyMeters: Double? = null,
    /** A recenter/GPS wait is still armed; the same card may explain that instead of adding another. */
    val waitingForFreshFix: Boolean = false,
) {
    val visible: Boolean get() = kind != GpsStatusKind.OK

    /** Last-known or coarse: the map must not present this as a precise live position. */
    val lastKnown: Boolean get() = kind == GpsStatusKind.LAST_KNOWN
    val uncertain: Boolean get() = kind == GpsStatusKind.UNCERTAIN

    /** The fix is fresh enough and precise enough to be the "here now" point. */
    val freshAndPrecise: Boolean
        get() = kind == GpsStatusKind.OK && ageMs != null && ageMs in 0..GpsStatusRules.STALE_MS &&
            accuracyMeters != null && accuracyMeters <= GpsStatusRules.FRESH_ACCURACY_METERS

    companion object {
        val OK = GpsStatus(GpsStatusKind.OK)
    }
}

/**
 * Priorities for the one visible GPS banner. The order is deliberately decisive:
 * permission problem > precise-location choice > stale last-known > coarse/uncertain > wait.
 * A stale coarse fix is therefore "last known", never both "last known" and "uncertain".
 */
object GpsStatusRules {
    const val STALE_MS = 30_000L

    /**
     * Browsing accepts a live fix for longer than navigation: a phone standing still may go a
     * while without a new measurement, and that is not the user having left the position. The
     * iOS provider also requests continuous solutions; this is the safety margin when it cannot.
     */
    const val BROWSE_STALE_MS = 120_000L

    /** A delegate replay of an older cached measurement is not a fresh live fix. */
    const val LIVE_MEASUREMENT_MS = 10_000L

    /** Above this the map should not pretend the fix is a usable current position. */
    const val COARSE_METERS = 200.0

    /** A route may start from a fix only at or below this accuracy. */
    const val FRESH_ACCURACY_METERS = 100.0

    fun staleAfterMs(browsing: Boolean): Long = if (browsing) BROWSE_STALE_MS else STALE_MS

    /** True only for a live callback whose measurement was taken just now, not a cache replay. */
    fun liveProvenance(fromLiveCallback: Boolean, measurementAgeMs: Long): Boolean =
        fromLiveCallback && measurementAgeMs in 0..LIVE_MEASUREMENT_MS

    /**
     * The age the UI may show. A fix that arrived after the last UI clock pulse is zero seconds
     * old, never a negative age that a stale check could mistake for an old fix.
     */
    fun displayAgeMs(nowElapsedMs: Long, fixElapsedMs: Long): Long =
        (nowElapsedMs - fixElapsedMs).coerceAtLeast(0L)

    /**
     * The one staleness rule for both the map dot and the status card. A cached fix is always
     * last-known; a live browsing fix must not be called stale merely because a stationary phone
     * produced no newer measurement for half a minute. A negative age (a fix newer than the last
     * UI clock pulse) is now, never stale.
     */
    fun fixStale(ageMs: Long?, liveFix: Boolean, browsing: Boolean): Boolean {
        if (!liveFix) return true
        val age = ageMs ?: return true
        return age > staleAfterMs(browsing)
    }

    fun resolve(
        authorized: Boolean,
        denied: Boolean,
        systemOff: Boolean,
        reducedAccuracy: Boolean,
        hasFix: Boolean,
        ageMs: Long?,
        accuracyMeters: Double?,
        waitingForFreshFix: Boolean = false,
        /** Walking between buildings becomes uncertain earlier than a car on an open road. */
        coarseMeters: Double = COARSE_METERS,
        /** False for a cold-start cache or a delegate replay of an older measurement. */
        liveFix: Boolean = true,
        /** Browsing keeps a stationary live fix current longer than active navigation. */
        browsing: Boolean = false,
    ): GpsStatus {
        if (denied) return GpsStatus(GpsStatusKind.OFF)
        if (systemOff) return GpsStatus(GpsStatusKind.SYSTEM_OFF)
        if (!authorized) {
            return if (waitingForFreshFix) GpsStatus(GpsStatusKind.WAITING) else GpsStatus.OK
        }
        if (reducedAccuracy) {
            return GpsStatus(GpsStatusKind.PRECISE_OFF, ageMs, accuracyMeters, waitingForFreshFix)
        }
        if (hasFix) {
            // Never let a just-arrived fix (or a clock pulse older than it) look like a stale one.
            val age = (ageMs ?: Long.MAX_VALUE).coerceAtLeast(0L)
            val accuracy = accuracyMeters
            if (!liveFix || age > staleAfterMs(browsing)) {
                return GpsStatus(GpsStatusKind.LAST_KNOWN, age, accuracy, waitingForFreshFix)
            }
            if (accuracy != null && accuracy > coarseMeters) {
                return GpsStatus(GpsStatusKind.UNCERTAIN, age, accuracy, waitingForFreshFix)
            }
            // Fresh and precise: a waiting recenter is satisfied by this fix, even if the camera
            // intent has not been consumed yet. Never leave a second "waiting" state on screen.
            return GpsStatus(GpsStatusKind.OK, age, accuracy, waitingForFreshFix = false)
        }
        return if (waitingForFreshFix) GpsStatus(GpsStatusKind.WAITING) else GpsStatus.OK
    }
}
